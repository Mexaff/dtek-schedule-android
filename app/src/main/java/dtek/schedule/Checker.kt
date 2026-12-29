package dtek.schedule

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

/** Одна перевірка через сервер: зміни → історія (як worker() + on_data() десктопа).
 *  Сповіщення про зміни надсилає сервер (push); сам застосунок сповіщає лише, коли push недоступний. */
object Checker {
    /** Вікно програми підписується, щоб перемалюватися; викликається з будь-якого потоку. */
    @Volatile var listener: (() -> Unit)? = null

    fun changed() = listener?.invoke()

    @Synchronized
    fun check(ctx: Context) {
        val st = Store(ctx)
        val address = st.address
        val provider = st.provider
        val place = st.place
        if (address.isBlank()) return problem(st, "Вкажіть адресу: кнопка «Змінити адресу»", "Адресу не вказано")
        if (System.currentTimeMillis() < st.rateUntil) return rateLimited(st) // Retry-After ще не минув
        st.setLast("Перевіряю…", "blue")
        changed()
        try {
            // Підписка — лише коли змінилися адреса, сервер чи токен: вона скидає серверу «що телефон уже знає»,
            // і зміна, отримана звичайним оновленням через subscribe, вже не прийшла б push-ем.
            val key = "${st.server}|$place|${st.token}" // для ДТЕК — як до появи ЦЕК, без зайвої переписки
            val subscribe = st.pushActive && st.subscribedFor != key
            val body = if (subscribe) Api.subscribe(st.server, st.token, address, provider) else Api.lookup(st.server, address, provider)
            val cur = Api.parse(body, address)
            if (st.place == place) { // інакше адресу змінили під час запиту — відповідь застаріла
                if (subscribe) st.subscribedFor = key
                onData(ctx, st, cur, body)
            }
        } catch (e: FetchError) {
            if (st.place == place) when (e.kind) {
                "site" -> offline(st)
                "rate" -> { st.rateUntil = System.currentTimeMillis() + e.retryAfterSec * 1000; rateLimited(st) }
                "address" -> problem(st, e.message ?: "", "Адресу не знайдено")
                else -> problem(st, e.message ?: "", "Перевірте налаштування сервера")
            }
        } catch (e: Exception) { // напр. несподіваний JSON
            offline(st)
        }
        st.lastCheck = System.currentTimeMillis()
        changed()
    }

    private fun problem(st: Store, msg: String, label: String) {
        if (st.problem != msg) st.addLog(msg)
        st.problem = msg
        st.setLast(label, "red")
        changed()
    }

    private fun rateLimited(st: Store) {
        st.setLast("Сервер тимчасово обмежив запити — наступна перевірка о ${hm(st.rateUntil)}", "orange")
        changed()
    }

    private fun offline(st: Store) {
        if (st.offlineSince == 0L) st.offlineSince = System.currentTimeMillis() // в історію не пишемо — лише підпис під кнопкою
        st.setLast("Немає зв'язку з ${hm(st.offlineSince)}", "red")
    }

    private fun onData(ctx: Context, st: Store, cur: State, body: String) {
        st.problem = null
        var changes = emptyList<String>()
        st.offlineSince = 0
        val old = st.state()
        if (old == null) {
            st.addLog("Завантажено графік. " + cur.days.entries.filter { !it.value.isNullOrEmpty() }
                .joinToString("; ") { "${it.key}: без світла ${hoursOff(it.value!!)}" })
        } else {
            changes = diff(old, cur)
            changes.forEach(st::addLog)
            if (!st.pushActive) localNotify(ctx, old, cur, changes)
        }
        // Сервер знайшов адресу: далі — у написанні сайту («м. Дніпро, вул. Калинова, 116»), і лише така
        // потрапляє до збережених. Підписка на сервері — на той самий будинок, тож ключ просто переписуємо.
        val canon = cur.address
        if (canon != st.address) {
            val canonPlace = placeKey(st.provider, canon)
            if (st.subscribedFor == "${st.server}|${st.place}|${st.token}") st.subscribedFor = "${st.server}|$canonPlace|${st.token}"
            st.saved = st.saved - st.place // той самий будинок у старому написанні — не дублювати
            st.address = canon
        }
        st.remember(st.place)
        st.saveData(body, canon)
        st.setLast("Перевірено о ${LocalDateTime.now().format(HMS)} — ${if (changes.isNotEmpty()) "є зміни" else "без змін"}", "green")
        Reminders.schedule(ctx)
    }

    /** Без push (немає Google Play або вимкнено): сповіщення самого застосунку, як у десктопі. */
    private fun localNotify(ctx: Context, old: State, cur: State, changes: List<String>) {
        var general = changes
        if (cur.emergency != old.emergency) {
            general = changes.filterNot { c -> EMERGENCY_LINES.any { c.startsWith(it) } }
            // причина — оголошення по місту: заголовок «По місту: …», як у push від сервера
            if (cur.emergency) {
                val byCity = cur.cityNotice?.emergency == true
                val city = cityText(cur.cityNotice).removePrefix("По місту: ")
                Notifier.show(ctx, Notifier.CITY, if (byCity) "По місту: Екстрені відключення" else "Введено екстрені відключення",
                    "Графік зараз не діє." + (if (city.isNotEmpty()) " $city" else ""))
            } else {
                Notifier.show(ctx, Notifier.CITY,
                    if (old.cityNotice?.emergency == true) "По місту: Екстрені відключення скасовано" else "Екстрені відключення скасовано",
                    "Знову діє графік відключень.")
            }
        }
        if (general.isNotEmpty()) Notifier.show(ctx, Notifier.SCHEDULE, "Графік змінився", general.joinToString("; ").take(250))
    }

    private val HMS = DateTimeFormatter.ofPattern("HH:mm:ss")
    private fun hm(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(HM)
}

object Notifier {
    // id сповіщення за видом push (data.kind): новіше того ж виду замінює старіше
    const val SCHEDULE = 1
    const val CURRENT = 2
    const val CITY = 4
    const val NOTICE = 5
    const val REMINDER = 3

    fun idFor(kind: String?) = when (kind) { "current" -> CURRENT; "city" -> CITY; "notice" -> NOTICE; else -> SCHEDULE }

    /** Канал "changes" — і для push, що показує сама система, коли застосунок закрито (див. маніфест). */
    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("changes", "Зміни графіка", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("reminders", "Нагадування", NotificationManager.IMPORTANCE_HIGH))
    }

    fun show(ctx: Context, id: Int, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        createChannels(ctx)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(id, Notification.Builder(ctx, if (id == REMINDER) "reminders" else "changes")
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}

/** Нагадування до увімкнення/вимкнення: один будильник на найближче, після спрацювання ставиться наступний. */
object Reminders {
    const val ACTION = "dtek.schedule.REMINDER"

    private fun intent(ctx: Context) = PendingIntent.getBroadcast(ctx, 0,
        Intent(ctx, Receiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** При екстрених відключеннях або аварії по дому графік не діє — нагадування за ним вводять в оману. */
    private fun active(st: Store): State? = st.state()?.takeIf { !it.emergency && !it.current.outage }

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(intent(ctx))
        val st = Store(ctx)
        val s = active(st) ?: return
        val at = nextReminderAt(s.days, LocalDateTime.now(), st.notify()) ?: return
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, intent(ctx))
        else // без дозволу на точні будильники Android може трохи зсунути час
            am.setWindow(AlarmManager.RTC_WAKEUP, ms, 60_000, intent(ctx))
    }

    fun fire(ctx: Context) {
        val st = Store(ctx)
        val s = active(st)
        if (s != null) {
            val now = LocalDateTime.now()
            val fired = st.fired.toMutableSet()
            for ((t, kind, lead) in dueReminders(s.days, now, st.notify(), fired, windowMin = 5)) {
                fired += firedKey(t, lead)
                val left = (Duration.between(now, t).seconds + 59) / 60
                val text = "Через $left хвилин ${if (kind == "on") "увімкнуть" else "вимкнуть"} світло (о ${t.format(HM)})"
                Notifier.show(ctx, Notifier.REMINDER, if (kind == "on") "Скоро увімкнення" else "Скоро вимкнення", text)
            }
            st.fired = fired
            Checker.changed()
        }
        schedule(ctx)
    }
}

/** Будильник нагадування; після перезавантаження телефона — знову ставить перевірки й нагадування. */
class Receiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Reminders.ACTION) {
            Reminders.fire(ctx)
        } else {
            CheckJob.schedule(ctx)
            Reminders.schedule(ctx)
        }
    }
}

/** Фонова перевірка, коли програма закрита. Android дозволяє періодичні задачі не частіше ніж раз на 15 хв. */
class CheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread { // оновлює дані для нагадувань; про зміни сповіщає сервер
            if (Store(this).problem == null) Checker.check(applicationContext) // помилкова адреса — чекаємо нову, як десктоп
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val ID = 1

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(ID) != null) return
            js.schedule(JobInfo.Builder(ID, ComponentName(ctx, CheckJob::class.java))
                .setPeriodic(15 * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build())
        }
    }
}
