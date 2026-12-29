package dtek.schedule

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsetsController
import android.widget.HorizontalScrollView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var st: Store
    private lateinit var pal: Pal
    private lateinit var address: TextView
    private lateinit var attention: TextView
    private lateinit var status: TextView
    private lateinit var info: TextView
    private lateinit var chart: ChartView
    private lateinit var chartScroll: HorizontalScrollView
    private var centerOnLayout: ViewTreeObserver.OnGlobalLayoutListener? = null
    private lateinit var hours: TextView
    private lateinit var checkBtn: Button

    /** Скільки секунд ще чекати до наступного ручного «Перевірити зараз» (0 — можна). */
    private fun cooldownLeft(): Long {
        if (manualAt == 0L) return 0
        val ms = manualAt + MANUAL_COOLDOWN_MS - SystemClock.elapsedRealtime()
        return if (ms <= 0) 0 else (ms + 999) / 1000
    }

    /** Щосекунди оновлює відлік на кнопці, поки діє обмеження. */
    private val cooldownTick = object : Runnable {
        override fun run() {
            render()
            if (cooldownLeft() > 0) handler.postDelayed(this, 1000)
        }
    }
    private lateinit var last: TextView
    private lateinit var log: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var checking = false
    private var again = false // налаштування змінили під час перевірки — після неї перевірити ще раз
    private val loop = Runnable { checkNow() }
    /** Годинник телефона: щохвилини (TIME_TICK) і при зміні часу чи поясу — перемалювати лінію часу та «зараз світло…». */
    private val clock = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        st = Store(this)
        val dark = when (st.theme) {
            "dark" -> true
            "light" -> false
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        pal = Pal(dark)
        setTheme(if (dark) R.style.Dark else R.style.Light) // до super.onCreate, інакше вікно бере кольори рядка стану з теми маніфесту
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        if (Build.VERSION.SDK_INT >= 30) // тема сама не перемикає колір значків рядка стану на деяких прошивках
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        address = findViewById(R.id.address)
        attention = findViewById(R.id.attention)
        status = findViewById(R.id.status)
        info = findViewById(R.id.info)
        chart = findViewById(R.id.chart)
        hours = findViewById(R.id.hours)
        checkBtn = findViewById(R.id.check)
        last = findViewById(R.id.last)
        log = findViewById(R.id.log)
        chart.pal = pal
        chartScroll = findViewById(R.id.chart_scroll)
        chartScroll.setOnScrollChangeListener { _, _, _, _, _ -> chart.invalidate() } // дата й легенда стоять на місці
        attention.setPadding(dp(12), dp(10), dp(12), dp(10))
        findViewById<View>(R.id.history).background = GradientDrawable().apply { // історія — окрема плашка
            cornerRadius = dp(10).toFloat()
            setColor(pal["chart_bg"])
            setStroke(dp(1), pal["border"])
        }
        address.setOnClickListener { editAddress() } // адресу можна змінити й натиском на неї
        address.setBackgroundResource(TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
        info.setTextColor(pal["muted"])
        findViewById<ImageButton>(R.id.theme).apply {
            setImageResource(if (dark) R.drawable.ic_sun else R.drawable.ic_moon)
            setOnClickListener { st.theme = if (pal.dark) "light" else "dark"; recreate() }
        }
        findViewById<Button>(R.id.edit_address).setOnClickListener { editAddress() }
        findViewById<Button>(R.id.edit_notify).setOnClickListener { editNotify() }
        checkBtn.setOnClickListener {
            if (cooldownLeft() > 0) return@setOnClickListener
            manualAt = SystemClock.elapsedRealtime()
            checkNow()
            handler.post(cooldownTick)
        }

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Notifier.createChannels(this) // канал для push, які показує система, поки застосунок закрито
        CheckJob.schedule(this)
        PushService.sync(this)
        if (savedInstanceState == null && st.address.isBlank()) editAddress()
        Updater.check(this)
    }

    override fun onResume() {
        super.onResume()
        Checker.listener = { runOnUiThread { render() } }
        Reminders.schedule(this) // напр. користувач щойно дозволив точні будильники
        registerReceiver(clock, IntentFilter().apply { // системні трансляції — прапорець експорту не потрібен
            addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        render()
        centerChart()
        if (cooldownLeft() > 0) handler.post(cooldownTick) // відлік на кнопці після повороту, зміни теми тощо
        val age = System.currentTimeMillis() - st.lastCheck
        when {
            st.address.isBlank() -> {}
            age >= INTERVAL_MS || st.offlineSince != 0L -> checkNow()
            st.problem == null -> handler.postDelayed(loop, INTERVAL_MS - age)
        }
    }

    override fun onPause() {
        super.onPause()
        Checker.listener = null
        unregisterReceiver(clock)
        handler.removeCallbacksAndMessages(null)
    }

    /** При відкритті — прокрутити графік так, щоб червона лінія була по центру (далі користувач гортає сам).
     *  Чекає, доки графік з даними буде розміщено на екрані: при першому запуску дані приходять пізніше. */
    private fun centerChart() {
        val vto = chartScroll.viewTreeObserver
        centerOnLayout?.let { vto.removeOnGlobalLayoutListener(it) }
        centerOnLayout = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (chart.state == null || chart.width == 0 || chartScroll.width == 0) return
                chartScroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                centerOnLayout = null
                chartScroll.scrollTo((chart.nowX() - chartScroll.width / 2).toInt(), 0)
            }
        }
        vto.addOnGlobalLayoutListener(centerOnLayout)
        chartScroll.requestLayout()
    }

    private fun checkNow() {
        if (checking) { again = true; return }
        handler.removeCallbacks(loop)
        checking = true
        again = false
        render()
        thread {
            Checker.check(applicationContext)
            runOnUiThread {
                checking = false
                if (again) return@runOnUiThread checkNow()
                render()
                scheduleNext()
            }
        }
    }

    /** Поки вікно відкрите — перевірка кожні 5 хв, без зв'язку — кожні 30 с, після 429 — щойно мине Retry-After;
     *  помилкова адреса — чекаємо нову. */
    private fun scheduleNext() {
        handler.removeCallbacks(loop)
        if (st.problem != null || st.address.isBlank()) return
        val rate = st.rateUntil - System.currentTimeMillis()
        handler.postDelayed(loop, if (rate > 0) rate + 1000 else if (st.offlineSince != 0L) RETRY_MS else INTERVAL_MS)
    }

    private fun render() {
        val d = st.state()
        val queue = d?.queueName
        address.text = (d?.address ?: st.address.ifEmpty { "Адресу не вказано" }) + (queue?.let { " · $it" } ?: "")
        val problem = st.problem
        var city = ""
        when {
            problem != null -> setStatus(problem, "red")
            d == null -> setStatus("Завантаження…", "muted")
            else -> {
                var (text, state) = currentStatus(d.days, LocalDateTime.now())
                var role = when (state) { "off" -> "red"; "maybe" -> "orange"; else -> "green" }
                if (d.current.outage) { // сайт показує відключення саме цього будинку
                    text = outageText(d.current); role = "red"
                } else if (d.emergency) {
                    text = "Екстрені відключення — графік зараз не діє"; role = "red"
                }
                setStatus(text, role)
                city = listOf(cityText(d.cityNotice, times = false), d.addressNotice ?: "").filter { it.isNotEmpty() }.joinToString("\n\n")
            }
        }
        attention.text = SpannableString(city).apply { // «По місту:» — жирним
            if (city.startsWith("По місту:")) setSpan(StyleSpan(Typeface.BOLD), 0, "По місту:".length, 0)
        }
        attention.visibility = if (city.isEmpty()) View.GONE else View.VISIBLE
        val role = noticeRole(d)
        if (attention.tag != role) { // «По місту» — окрема плашка, щоб не плутати зі станом за адресою під нею
            attention.tag = role
            val color = pal[role]
            attention.setTextColor(color)
            attention.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(color and 0xFFFFFF or 0x1F000000)
                setStroke(dp(1), color and 0xFFFFFF or 0x80000000.toInt())
            }
        }
        info.text = if (d == null) "" else listOfNotNull( // у ЦЕК статусу адреси немає
            d.infoUpdated?.let { "Статус адреси: $it" } ?: "Статус адреси: —".takeIf { d.provider == "dtek" },
            "Графік оновлено ${providerName(d.provider)}: ${d.updated ?: "—"}").joinToString("\n")
        chart.state = d
        hours.text = d?.let { s ->
            shownDays(s, LocalDate.now()).joinToString("\n") { (day, row) ->
                "${day.take(5)}: " + (row?.let { "без світла ${hoursOff(it)}" } ?: "графік ще не опубліковано")
            }
        } ?: ""
        last.text = st.lastText
        last.setTextColor(pal[st.lastRole])
        val left = cooldownLeft()
        checkBtn.isEnabled = !checking && left == 0L
        checkBtn.text = if (left > 0) "Перевірити зараз ($left с)" else "Перевірити зараз"
        log.text = SpannableStringBuilder().apply { // записи через відступ у пів рядка, час — приглушено
            st.log().lines().filter { it.isNotEmpty() }.forEachIndexed { i, line ->
                if (i > 0) {
                    append("\n\n")
                    setSpan(RelativeSizeSpan(0.5f), length - 1, length, 0)
                }
                val start = length
                append(line)
                val time = line.indexOf(']') + 1
                if (time > 0) setSpan(ForegroundColorSpan(pal["muted"]), start, start + time, 0)
            }
        }
    }

    private fun setStatus(text: String, role: String) {
        status.text = text
        status.setTextColor(pal[role])
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun header(text: String) = TextView(this).apply {
        this.text = text
        setTypeface(typeface, Typeface.BOLD)
        textSize = 16f
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun dialogBox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(4), dp(24), 0)
    }

    /** Зробити адресу поточною: старі дані скидаються, перевірка заново підписує цей пристрій
     *  на нову адресу — push для попередньої більше не надходять. */
    private fun applyAddress(a: String, provider: String) {
        if (a == st.address && provider == st.provider) return
        st.addLog("Вибрано адресу: $a (${providerName(provider)})")
        st.address = a
        st.provider = provider
        st.saveData(null, "")
        st.problem = null
        st.offlineSince = 0
        st.fired = emptySet()
        Reminders.schedule(this)
        render()
        centerChart()
        checkNow()
    }

    private fun editAddress() {
        val box = dialogBox()
        val savedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(savedBox)
        box.addView(header("Постачальник"))
        val radios = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        for ((key, name) in PROVIDERS) radios.addView(RadioButton(this).apply {
            id = View.generateViewId(); text = name; tag = key; isChecked = key == st.provider
        })
        box.addView(radios)
        fun chosen() = radios.findViewById<View>(radios.checkedRadioButtonId).tag as String
        box.addView(header("Адреса"))
        val addr = EditText(this).apply { setText(st.address); hint = "Дніпро, Калинова, 116"; isSingleLine = true }
        box.addView(addr)
        box.addView(TextView(this).apply {
            text = "Місто, вулиця, будинок через кому, напр.: Дніпро, Калинова, 116. «м.» і «вул.» можна не писати. Чергу програма визначить сама."
            setTextColor(pal["muted"])
        })
        box.addView(Button(this).apply {
            text = "Сайт постачальника"
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(if (chosen() == "cek") CEK_SITE else DTEK_SITE))) }
        },LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val dlg = AlertDialog.Builder(this)
            .setTitle("Адреса")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Зберегти", null)
            .setNegativeButton("Скасувати", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val a = addr.text.toString().trim()
                if (a.count { it == ',' } < 2) {
                    addr.error = "Вкажіть місто, вулицю й будинок через кому."
                    return@setOnClickListener
                }
                dlg.dismiss()
                applyAddress(a, chosen())
            }
        }

        // збережені адреси: натиск — одразу перемкнутися, «✕» — прибрати зі списку (поточну не прибрати)
        val clickable = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        fun fillSaved() {
            savedBox.removeAllViews()
            val list = st.saved // лише адреси, які сервер знайшов (Checker.onData)
            if (list.isEmpty()) return
            savedBox.addView(header("Збережені адреси"))
            for (a in list) {
                val current = a == st.place
                val (provider, address) = parsePlace(a)
                val label = "$address · ${providerName(provider)}"
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(TextView(this).apply {
                    text = if (current) "✓ $label" else label
                    textSize = 16f
                    if (current) setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, dp(10), 0, dp(10))
                    setBackgroundResource(clickable)
                    setOnClickListener {
                        if (current) return@setOnClickListener
                        dlg.dismiss()
                        applyAddress(address, provider)
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (!current) row.addView(TextView(this).apply {
                    text = "✕"
                    textSize = 18f
                    contentDescription = "Видалити адресу $label"
                    setPadding(dp(14), dp(10), dp(6), dp(10))
                    setBackgroundResource(clickable)
                    setOnClickListener { st.saved = st.saved - a; fillSaved() }
                })
                savedBox.addView(row)
            }
        }
        fillSaved()
        dlg.show()
    }

    private fun editNotify() {
        val box = dialogBox()
        val boxes = mutableMapOf<String, CheckBox>()
        val current = st.notify()
        fun add(key: String, label: String) =
            CheckBox(this).apply { text = label; isChecked = current[key] == true }.also { boxes[key] = it; box.addView(it) }
        box.addView(header("Нагадувати:"))
        REMINDERS.forEach { add(it.key, it.label) }
        box.addView(header("Повідомляти:"))
        val push = CheckBox(this).apply {
            text = "Про зміни графіка, відключення за адресою та оголошення по місту (push від сервера)"
            isChecked = st.push
        }
        box.addView(push)
        val am = getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            box.addView(TextView(this).apply {
                text = "Без дозволу на точні будильники нагадування можуть приходити з запізненням до хвилини."
                setTextColor(pal["muted"])
                setPadding(0, dp(12), 0, 0)
            })
            box.addView(Button(this).apply {
                text = "Дозволити точний час"
                setOnClickListener {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("Сповіщення")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Зберегти") { _, _ ->
                st.setNotify(boxes.mapValues { it.value.isChecked })
                Reminders.schedule(this)
                if (push.isChecked != st.push) {
                    st.push = push.isChecked
                    st.addLog(if (st.push) "Push-сповіщення увімкнено" else "Push-сповіщення вимкнено")
                    PushService.sync(this)
                    render()
                }
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    companion object {
        const val DTEK_SITE = "https://www.dtek-dnem.com.ua/ua/shutdowns"
        const val CEK_SITE = "https://cek.dp.ua"
        const val INTERVAL_MS = 5 * 60_000L // як interval_min = 5 у десктопі
        const val RETRY_MS = 30_000L
        const val MANUAL_COOLDOWN_MS = 30_000L // «Перевірити зараз» — не частіше ніж раз на 30 с

        /** Коли востаннє натиснули «Перевірити зараз» (elapsedRealtime); у companion — переживає пересоздання вікна. */
        private var manualAt = 0L
    }
}
