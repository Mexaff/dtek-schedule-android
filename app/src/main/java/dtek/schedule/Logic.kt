package dtek.schedule

// Чиста логіка без Android: те саме, що dtek_monitor.py / dtek_gui.pyw десктопної програми.

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class CityNotice(val reason: String?, val start: String?, val end: String?, val emergency: Boolean)

data class Current(val outage: Boolean, val reason: String?, val start: String?, val estimatedEnd: String?)

/** Як to_state() десктопа. days: "dd.MM.yyyy" → значення сайту по годинах ("1".."24") або null (немає даних). */
data class State(
    val query: String,
    val address: String,
    val queueName: String?,
    val days: Map<String, Map<String, String>?>,
    val updated: String?,
    val infoUpdated: String?,
    val cityNotice: CityNotice?,
    val emergency: Boolean,
    val current: Current,
    val provider: String = "dtek",
    /** Лише ЦЕК: повідомлення саме про цей будинок (напр. «Адреса є у списку окремого графіка ЦЕК…»). */
    val addressNotice: String? = null,
)

/** Постачальники сервера (параметр provider) → назва для людини. */
val PROVIDERS = linkedMapOf("dtek" to "ДТЕК", "cek" to "ЦЕК")
fun providerName(p: String) = PROVIDERS[p] ?: p

/** Збережена адреса: просто адреса — ДТЕК (як до появи ЦЕК), «cek|адреса» — ЦЕК. */
fun placeKey(provider: String, address: String) = if (provider == "dtek") address else "$provider|$address"
fun parsePlace(key: String): Pair<String, String> =
    key.substringBefore('|', "").takeIf { it in PROVIDERS }?.let { it to key.substringAfter('|') } ?: ("dtek" to key)

val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
fun dayKey(d: LocalDate): String = d.format(DAY)

val STATE_TEXT = mapOf("on" to "світло є", "off" to "світла немає", "maybe" to "можливе вимкнення")

/** Стан півгодини slot (0..47) за значенням години: yes/no/first/second/maybe/mfirst/msecond. */
fun slotState(row: Map<String, String>, slot: Int): String {
    val v = row[(slot / 2 + 1).toString()] ?: "yes"
    val half = slot % 2
    return when {
        v == "no" || (v == "first" && half == 0) || (v == "second" && half == 1) -> "off"
        v == "maybe" || (v == "mfirst" && half == 0) || (v == "msecond" && half == 1) -> "maybe"
        else -> "on"
    }
}

private fun hhmm(slot: Int) = "${(slot / 2).toString().padStart(2, '0')}:${if (slot % 2 == 1) "30" else "00"}"

private fun ranges(row: Map<String, String>, state: String): List<String> {
    val s = List(48) { slotState(row, it) }
    val out = mutableListOf<String>()
    var i = 0
    while (i < 48) {
        var j = i
        while (j < 48 && s[j] == s[i]) j++
        if (s[i] == state) out += "${hhmm(i)}-${if (j == 48) "24:00" else hhmm(j)}"
        i = j
    }
    return out
}

/** "04:00-10:30, 13:00-19:30" (+ "; можливо …") — з точністю до півгодини. */
fun hoursOff(row: Map<String, String>): String {
    val off = ranges(row, "off")
    val maybe = ranges(row, "maybe")
    return off.joinToString(", ").ifEmpty { "відключень немає" } +
        (if (maybe.isNotEmpty()) "; можливо ${maybe.joinToString(", ")}" else "")
}

/** times = false — для плашки на екрані: лише причина, без дат і часу (в історії та сповіщеннях час лишається). */
fun cityText(c: CityNotice?, times: Boolean = true): String =
    if (c == null) "" else "По місту: ${c.reason ?: "відключення"}" + if (!times) "" else
        (c.start?.let { ", з $it" } ?: "") + (c.end?.let { " до $it" } ?: "")

/** Відключення саме цього будинку (аварійні/планові роботи), якщо сайт його показує. */
fun outageText(c: Current): String =
    if (!c.outage) "" else "За адресою немає світла: ${c.reason ?: "причина не вказана"}" +
        (c.start?.let { ", з $it" } ?: "") + (c.estimatedEnd?.let { ", відновлення до $it" } ?: "")

/** Колір плашки «По місту» / повідомлення ЦЕК: червоний — лише для екстрених відключень по місту. */
fun noticeRole(s: State?): String = if (s?.cityNotice?.emergency == true) "red" else "warn"

/** Рядки diff(), що стосуються екстрених відключень: про них окреме сповіщення «emergency». */
val EMERGENCY_LINES = listOf("Екстрені відключення", "По місту", "Загальне відключення по місту")

fun diff(old: State, new: State): List<String> {
    val out = mutableListOf<String>()
    if (old.emergency != new.emergency)
        out += if (new.emergency) "Екстрені відключення: графіки не діють" else "Екстрені відключення скасовано"
    if (outageText(old.current) != outageText(new.current))
        out += outageText(new.current).ifEmpty { "Відключення за адресою завершено" }
    if (old.addressNotice != new.addressNotice && new.addressNotice != null)
        out += "Повідомлення за адресою: ${new.addressNotice}"
    if (cityText(old.cityNotice) != cityText(new.cityNotice))
        out += cityText(new.cityNotice).ifEmpty { "Загальне відключення по місту знято" }
    for ((day, row) in new.days) {
        val prev = old.days[day]
        if (!row.isNullOrEmpty() && prev != row)
            out += "$day: ${if (prev.isNullOrEmpty()) "новий графік" else "графік змінено"}, без світла ${hoursOff(row)}"
        else if (!prev.isNullOrEmpty() && row.isNullOrEmpty())
            out += "$day: графік зник з сайту"
    }
    return out
}

/** Дні для показу: що прийшло з сервера + «завтра», якщо його ще немає (тоді null). */
fun shownDays(s: State, today: LocalDate): List<Pair<String, Map<String, String>?>> {
    val out = s.days.entries.map { it.key to it.value }
    val tomorrow = dayKey(today.plusDays(1))
    return if (tomorrow in s.days) out else out + (tomorrow to null)
}

private fun halfHours(days: Map<String, Map<String, String>?>, today: LocalDate): List<String> {
    val slots = mutableListOf<String>()
    for (k in 0L..1L) {
        val row = days[dayKey(today.plusDays(k))]
        if (row.isNullOrEmpty()) break
        for (i in 0 until 48) slots += slotState(row, i)
    }
    return slots
}

/** «Зараз: світла немає, до 11:00» за графіком на сьогодні (і завтра, якщо зміна після півночі). */
fun currentStatus(days: Map<String, Map<String, String>?>, now: LocalDateTime): Pair<String, String?> {
    val slots = halfHours(days, now.toLocalDate())
    val cur = now.hour * 2 + now.minute / 30
    if (slots.size <= cur) return "Зараз: немає даних на сьогодні" to null
    val state = slots[cur]
    val nxt = (cur + 1 until slots.size).firstOrNull { slots[it] != state }
        ?: return "Зараз: ${STATE_TEXT[state]} (до кінця графіка)" to state
    val t = now.toLocalDate().atStartOfDay().plusMinutes(30L * nxt)
    return "Зараз: ${STATE_TEXT[state]}, до ${t.format(HM)}" + (if (nxt >= 48) " завтра" else "") to state
}

/** Моменти увімкнення/вимкнення за графіком на сьогодні й завтра. «Можливе вимкнення» = світло є. */
fun transitions(days: Map<String, Map<String, String>?>, now: LocalDateTime): List<Pair<LocalDateTime, String>> {
    val start = now.toLocalDate().atStartOfDay()
    val off = halfHours(days, now.toLocalDate()).map { it == "off" }
    return (1 until off.size).filter { off[it] != off[it - 1] }
        .map { start.plusMinutes(30L * it) to (if (off[it]) "off" else "on") }
}

class Reminder(val key: String, val label: String, val kind: String, val lead: Int, val default: Boolean)

val REMINDERS = listOf(
    Reminder("on30", "За 30 хвилин до увімкнення світла", "on", 30, false),
    Reminder("on15", "За 15 хвилин до увімкнення світла", "on", 15, false),
    Reminder("off30", "За 30 хвилин до вимкнення світла", "off", 30, true),
    Reminder("off15", "За 15 хвилин до вимкнення світла", "off", 15, true),
)
val DEFAULT_NOTIFY: Map<String, Boolean> = REMINDERS.associate { it.key to it.default }

private fun reminderTimes(days: Map<String, Map<String, String>?>, now: LocalDateTime, notify: Map<String, Boolean>) =
    transitions(days, now).flatMap { (t, kind) ->
        REMINDERS.filter { it.kind == kind && notify[it.key] == true }.map { Triple(t, kind, it.lead) }
    }

/** Нагадування, час яких настав (вікно windowMin, щоб не слати старі після сну телефона). (подія, вид, за скільки хв) */
fun dueReminders(
    days: Map<String, Map<String, String>?>, now: LocalDateTime, notify: Map<String, Boolean>,
    fired: Set<String>, windowMin: Long = 2,
): List<Triple<LocalDateTime, String, Int>> = reminderTimes(days, now, notify).filter { (t, _, lead) ->
    val at = t.minusMinutes(lead.toLong())
    !now.isBefore(at) && now.isBefore(at.plusMinutes(windowMin)) && firedKey(t, lead) !in fired
}

fun nextReminderAt(days: Map<String, Map<String, String>?>, now: LocalDateTime, notify: Map<String, Boolean>): LocalDateTime? =
    reminderTimes(days, now, notify).map { (t, _, lead) -> t.minusMinutes(lead.toLong()) }.filter { it.isAfter(now) }.minOrNull()

fun firedKey(t: LocalDateTime, lead: Int) = "$t|$lead"
