package dtek.schedule

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate

/** kind: "address" — адресу не знайдено, "auth"/"config" — налаштування сервера (повтор не допоможе), "site" — мережа/сервер/сайт,
 *  "rate" — сервер обмежив запити (429): не повторювати раніше за retryAfterSec. */
class FetchError(message: String, val kind: String = "site", val retryAfterSec: Long = 0) : Exception(message)

object Api {
    /** Сервер dtek_server (HTTPS через Caddy) — з build.gradle.kts. Ключа API немає: дані публічні. */
    val SERVER: String = BuildConfig.SERVER

    /** Сервер обмежив запити: скільки чекати (Retry-After у секундах; без нього — хвилина). */
    private fun retryAfter(conn: HttpURLConnection) = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.coerceAtLeast(1) ?: 60

    /** Версія застосунку — для статистики сервера (скільки ще старих клієнтів). */
    private fun HttpURLConnection.common() = setRequestProperty("X-App-Version", BuildConfig.VERSION_CODE.toString())

    /** GET /api/lookup на сервері dtek_server → сире JSON-тіло відповіді (зберігається як є і розбирається parse()). */
    fun lookup(server: String, address: String, provider: String): String =
        request(server, "/api/lookup?address=" + URLEncoder.encode(address, "UTF-8") + "&provider=$provider", null)

    /** POST /api/subscribe: push від сервера про зміни за адресою на цей FCM-токен (один токен — одна адреса).
     *  Відповідь — та сама, що в lookup. Відписка — видаленням токена у Firebase: сервер сам прибирає мертві токени. */
    fun subscribe(server: String, token: String, address: String, provider: String): String =
        request(server, "/api/subscribe",
            JSONObject().put("token", token).put("address", address).put("provider", provider).toString())

    /** GET /api/version: {"version_code", "version_name"} останнього APK на сервері (див. Updater). */
    fun version(server: String): String = request(server, "/api/version", null)

    /** GET /api/apk → файл; спершу в .part, щоб обірване завантаження не підсунути установнику. */
    fun downloadApk(server: String, to: File) {
        val conn = URL(server.trimEnd('/') + "/api/apk").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.common()
            if (conn.responseCode == 429)
                throw IOException("Забагато завантажень із цієї мережі. Спробуйте через ${(retryAfter(conn) + 59) / 60} хв.")
            if (conn.responseCode != 200) throw IOException("Сервер відповів HTTP ${conn.responseCode}")
            val part = File(to.path + ".part")
            conn.inputStream.use { i -> part.outputStream().use { i.copyTo(it) } }
            if (conn.contentLengthLong > 0 && part.length() != conn.contentLengthLong) throw IOException("Файл завантажено не повністю")
            if (!part.renameTo(to)) throw IOException("Не вдалося зберегти файл")
        } finally {
            conn.disconnect()
        }
    }

    private fun request(server: String, path: String, json: String?): String {
        try {
            val conn = URL(server.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 200_000 // сервер чекає браузер до 180 с
                conn.common()
                if (json != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val body = (if (code < 400) conn.inputStream else conn.errorStream)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                if (code == 200) return body
                if (code == 429) throw FetchError("Забагато запитів до сервера", "rate", retryAfter(conn))
                val err = runCatching { JSONObject(body) }.getOrNull()
                val kind = err?.str("error_kind")
                throw FetchError(err?.str("error") ?: "Сервер відповів HTTP $code",
                    if (kind == "address" || kind == "auth") kind else "site")
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            throw FetchError("${e.javaClass.simpleName}: ${e.message ?: ""}")
        }
    }

    /** Відповідь сервера → State (як to_state() десктопа). */
    fun parse(body: String, query: String): State {
        val r = JSONObject(body)
        val group = r.str("group")
        val days = LinkedHashMap<String, Map<String, String>?>()
        val schedule = r.optJSONObject("schedule")
        for (key in listOf("today", "tomorrow")) {
            val day = schedule?.optJSONObject(key) ?: continue // ДТЕК ще не опублікував цей день
            val g = group?.let { day.optJSONObject("groups")?.optJSONObject(it) }
            val slots = if (g?.optBoolean("available") == true) g.optJSONObject("slots") else null
            days[dayKey(LocalDate.parse(day.getString("date")))] =
                slots?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
        }
        val c = r.optJSONObject("city_notice")
        val cur = r.optJSONObject("current") ?: JSONObject()
        return State(
            query = query,
            address = r.str("address") ?: query,
            queueName = r.str("group_name") ?: group,
            days = days,
            updated = r.str("schedule_updated"),
            infoUpdated = r.str("info_updated"),
            cityNotice = c?.let { CityNotice(it.str("reason"), it.str("start"), it.str("end"), it.optBoolean("emergency")) },
            emergency = r.optBoolean("emergency"),
            current = Current(cur.optBoolean("outage"), cur.str("reason"), cur.str("start"), cur.str("estimated_end")),
            provider = r.str("provider") ?: "dtek",
            addressNotice = r.str("address_notice"),
        )
    }

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }
}
