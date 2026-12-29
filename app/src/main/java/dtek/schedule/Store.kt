package dtek.schedule

import android.content.Context
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Налаштування, остання відповідь сервера, історія змін — у SharedPreferences (аналог settings.json десктопа). */
class Store(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("dtek", Context.MODE_PRIVATE)

    private fun str(k: String, def: String = "") = p.getString(k, def) ?: def
    private fun put(k: String, v: String?) = p.edit().putString(k, v).apply()

    var address: String get() = str("address"); set(v) = put("address", v)
    /** Постачальник поточної адреси: dtek | cek (у старих встановленнях не було — ДТЕК). */
    var provider: String get() = str("provider", "dtek"); set(v) = put("provider", v)
    /** Адреса разом із постачальником — ключ збережених адрес і підписки (див. placeKey). */
    val place get() = placeKey(provider, address)

    /** Збережені адреси (placeKey) — лише текст, для перемикання; push сервер надсилає тільки на поточну (один токен — одна адреса). */
    var saved: List<String>
        get() = str("saved").lines().filter { it.isNotBlank() }
        set(v) = put("saved", v.joinToString("\n"))

    fun remember(a: String) { saved = (listOf(a) + saved.filter { it != a }).take(MAX_SAVED) }
    val server get() = Api.SERVER // старе збережене значення "server" (з ручного вводу) ігнорується
    /** Push від сервера (Firebase): увімкнено користувачем / FCM-токен пристрою / на що вже підписано (сервер|адреса|токен). */
    var push: Boolean get() = p.getBoolean("push", true); set(v) = p.edit().putBoolean("push", v).apply()
    var token: String get() = str("fcm_token"); set(v) = put("fcm_token", v)
    var subscribedFor: String get() = str("subscribed_for"); set(v) = put("subscribed_for", v)
    val pushActive get() = push && token.isNotEmpty()
    var theme: String get() = str("theme", "auto"); set(v) = put("theme", v) // auto | light | dark

    /** Помилка адреси/налаштувань — показується замість статусу, доки її не виправлять. */
    var problem: String? get() = str("problem").ifEmpty { null }; set(v) = put("problem", v)
    var offlineSince: Long get() = p.getLong("offline_since", 0); set(v) = p.edit().putLong("offline_since", v).apply()
    /** Сервер обмежив запити (429): до цього часу (мс) до нього не звертаємось. */
    var rateUntil: Long get() = p.getLong("rate_until", 0); set(v) = p.edit().putLong("rate_until", v).apply()
    var lastCheck: Long get() = p.getLong("last_check", 0); set(v) = p.edit().putLong("last_check", v).apply()
    val lastText get() = str("last_text")
    val lastRole get() = str("last_role", "muted")
    fun setLast(text: String, role: String) = p.edit().putString("last_text", text).putString("last_role", role).apply()

    fun notify(): Map<String, Boolean> = DEFAULT_NOTIFY.mapValues { (k, d) -> p.getBoolean("n_$k", d) }
    fun setNotify(m: Map<String, Boolean>) = p.edit().apply { m.forEach { (k, v) -> putBoolean("n_$k", v) } }.apply()

    fun state(): State? {
        val body = p.getString("data", null) ?: return null
        return runCatching { Api.parse(body, str("data_query")) }.getOrNull()
    }

    fun saveData(body: String?, query: String) = p.edit().putString("data", body).putString("data_query", query).apply()

    /** Вже надіслані нагадування (час події|за скільки хвилин); старші за добу відкидаються. */
    var fired: Set<String>
        get() = p.getStringSet("fired", emptySet())!!.toSet()
        set(v) {
            val limit = LocalDateTime.now().minusDays(1)
            p.edit().putStringSet("fired", v.filter {
                runCatching { LocalDateTime.parse(it.substringBefore('|')).isAfter(limit) }.getOrDefault(false)
            }.toSet()).apply()
        }

    fun log(): String = str("log").lines().take(MAX_LOG).joinToString("\n") // старі довші журнали — одразу до MAX_LOG

    fun addLog(line: String) = synchronized(LOCK) {
        val entry = "[${LocalDateTime.now().format(LOG_TIME)}] $line"
        put("log", (listOf(entry) + log().lines().filter { it.isNotEmpty() }).take(MAX_LOG).joinToString("\n"))
    }

    companion object {
        private val LOCK = Any()
        private const val MAX_LOG = 10
        private const val MAX_SAVED = 20
        private val LOG_TIME = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    }
}
