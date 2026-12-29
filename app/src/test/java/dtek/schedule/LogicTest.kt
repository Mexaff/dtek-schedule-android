package dtek.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

// Ті самі перевірки, що self_check() у dtek_gui.pyw / dtek_monitor.py десктопа.
class LogicTest {
    private val base = State("q", "a", null, emptyMap(), null, null, null, false, Current(false, null, null, null))

    @Test fun slots() {
        val row = mapOf("1" to "no", "2" to "first", "3" to "second", "4" to "maybe")
        assertEquals(listOf("off", "off", "off", "on", "on", "off", "maybe", "maybe"), (0 until 8).map { slotState(row, it) })
        assertEquals("Зараз: світла немає, до 01:30" to "off",
            currentStatus(mapOf("27.11.2026" to row), LocalDateTime.of(2026, 11, 27, 0, 10)))
        assertNull(currentStatus(emptyMap(), LocalDateTime.of(2026, 11, 27, 0, 10)).second)
    }

    @Test fun statusAcrossMidnight() {
        val days = mapOf("27.11.2026" to mapOf("24" to "no"), "28.11.2026" to mapOf("1" to "no"))
        assertEquals("Зараз: світла немає, до 01:00 завтра" to "off",
            currentStatus(days, LocalDateTime.of(2026, 11, 27, 23, 10)))
    }

    @Test fun hours() {
        assertEquals("00:00-01:30, 23:30-24:00", hoursOff(mapOf("1" to "no", "2" to "first", "3" to "yes", "24" to "second")))
        assertEquals("відключень немає; можливо 04:00-05:00", hoursOff(mapOf("5" to "maybe")))
        assertEquals("відключень немає", hoursOff(emptyMap()))
    }

    @Test fun reminders() {
        val day = LocalDateTime.of(2026, 11, 27, 0, 0)
        val days = mapOf("27.11.2026" to mapOf("1" to "no", "2" to "first", "11" to "no")) // немає світла 00:00–01:30 і 10:00–11:00
        assertEquals(listOf(day.withHour(1).withMinute(30) to "on", day.withHour(10) to "off", day.withHour(11) to "on"),
            transitions(days, day))
        val every = DEFAULT_NOTIFY + ("on30" to true)
        assertEquals(listOf(Triple(day.withHour(10), "off", 30)), dueReminders(days, day.withHour(9).withMinute(30), DEFAULT_NOTIFY, emptySet()))
        assertEquals(listOf(Triple(day.withHour(10), "off", 15)), dueReminders(days, day.withHour(9).withMinute(45), DEFAULT_NOTIFY, emptySet()))
        assertEquals(emptyList<Any>(), dueReminders(days, day.withHour(9).withMinute(33), DEFAULT_NOTIFY, emptySet())) // вікно 2 хв минуло
        assertEquals(emptyList<Any>(), dueReminders(days, day.withHour(10).withMinute(30), DEFAULT_NOTIFY, emptySet())) // увімкнення вимк. за замовч.
        assertEquals(listOf(Triple(day.withHour(11), "on", 30)), dueReminders(days, day.withHour(10).withMinute(30), every, emptySet()))
        assertEquals(emptyList<Any>(), dueReminders(days, day.withHour(9).withMinute(30), DEFAULT_NOTIFY, setOf(firedKey(day.withHour(10), 30))))
        assertEquals(day.withHour(9).withMinute(30), nextReminderAt(days, day.withHour(2), DEFAULT_NOTIFY))
        assertEquals(day.withHour(9).withMinute(45), nextReminderAt(days, day.withHour(9).withMinute(30), DEFAULT_NOTIFY))
        assertNull(nextReminderAt(days, day.withHour(10), DEFAULT_NOTIFY))
    }

    @Test fun diffs() {
        val a = base.copy(days = mapOf("27.11.2026" to mapOf("1" to "no")))
        val b = base.copy(days = mapOf("27.11.2026" to mapOf("1" to "yes"), "28.11.2026" to mapOf("1" to "no")))
        assertEquals(2, diff(a, b).size)
        assertEquals(emptyList<String>(), diff(a, a))
        assertEquals(listOf("27.11.2026: графік зник з сайту"), diff(a, base.copy(days = mapOf("27.11.2026" to null))))
        assertEquals(listOf("Екстрені відключення: графіки не діють"), diff(a, a.copy(emergency = true)))
    }

    @Test fun shown() {
        val s = base.copy(days = mapOf("27.11.2026" to mapOf("1" to "no")))
        assertEquals(listOf("27.11.2026" to mapOf("1" to "no"), "28.11.2026" to null), shownDays(s, LocalDate.of(2026, 11, 27)))
    }

    @Test fun parse() {
        val body = """{"address": "м. Дніпро, вул. Калинова, 116", "group": "GPV14.1", "group_name": "Черга 14.1",
            "groups": ["GPV14.1"], "emergency": true,
            "current": {"outage": false, "type": null, "reason": null, "start": null, "estimated_end": null, "emergency": false, "contact_osbb": false},
            "schedule": {"today": {"date": "2026-11-27", "groups": {"GPV14.1": {"available": true, "off": [], "maybe": [], "slots": {"1": "no"}}}},
                         "tomorrow": null},
            "notice": null, "city_notice": {"reason": "Екстренні відключення", "start": "27.11 08:00", "end": null, "emergency": true},
            "info_updated": "27.11.2026 07:00", "schedule_updated": "27.11.2026 06:00", "elapsed_s": 0.7}"""
        val s = Api.parse(body, "Дніпро, Калинова, 116")
        assertEquals(mapOf("27.11.2026" to mapOf("1" to "no")), s.days)
        assertTrue(s.emergency)
        assertEquals("Черга 14.1", s.queueName)
        assertEquals("По місту: Екстренні відключення, з 27.11 08:00", cityText(s.cityNotice))
        assertEquals("По місту: Екстренні відключення", cityText(s.cityNotice, times = false))
        assertNull(s.current.reason)
        assertEquals("27.11.2026 06:00", s.updated)
    }

    @Test fun parseRealServerResponse() { // відповідь dtek_server для «Дніпро, Калинова, 116» (30.11.2026)
        val body = javaClass.getResource("/server_sample.json")!!.readText()
        val s = Api.parse(body, "Дніпро, Калинова, 116")
        assertEquals("м. Дніпро, вул. Калинова, 116", s.address)
        assertEquals("Черга 14.1", s.queueName)
        assertEquals(listOf("30.11.2026"), s.days.keys.toList()) // завтра ще не опубліковано
        assertEquals("01:00-07:30, 10:00-16:30, 19:00-24:00", hoursOff(s.days.getValue("30.11.2026")!!))
        assertTrue(s.emergency)
        assertTrue(cityText(s.cityNotice).startsWith("По місту: "))
    }

    @Test fun parseCekResponse() { // відповідь dtek_server з provider=cek для «Дніпро, пров. Енергетичний, 1» (01.12.2026)
        val body = javaClass.getResource("/cek_sample.json")!!.readText()
        val s = Api.parse(body, "Дніпро, пров. Енергетичний, 1")
        assertEquals("cek", s.provider)
        assertEquals("Черга 5.2 (ЦЕК)", s.queueName)
        assertNull(s.infoUpdated)
        assertTrue(s.addressNotice!!.startsWith("Адреса є у списку окремого графіка ЦЕК"))
        assertEquals(listOf("01.12.2026"), s.days.keys.toList())
        assertTrue(diff(s.copy(addressNotice = null), s).single().startsWith("Повідомлення за адресою: "))
        assertEquals("", outageText(s.current))
        assertEquals("За адресою немає світла: причина не вказана", outageText(Current(true, null, null, null)))
    }

    @Test fun places() { // збережені адреси: старі (без постачальника) — ДТЕК
        assertEquals("Дніпро, Калинова, 116", placeKey("dtek", "Дніпро, Калинова, 116"))
        assertEquals("dtek" to "Дніпро, Калинова, 116", parsePlace("Дніпро, Калинова, 116"))
        assertEquals("cek" to "м. Дніпро, пров. Енергетичний, 1", parsePlace(placeKey("cek", "м. Дніпро, пров. Енергетичний, 1")))
    }

    @Test fun noticeColor() { // червона плашка — лише екстрені по місту
        assertEquals("red", noticeRole(base.copy(cityNotice = CityNotice("Екстренні відключення", null, null, true))))
        assertEquals("warn", noticeRole(base.copy(cityNotice = CityNotice(
            "Стабілізаційне відключення (Згідно графіку погодинних відключень)", "14:29 01.12.2026", "19:30 01.12.2026", false))))
        assertEquals("warn", noticeRole(base.copy(addressNotice = "Адреса є у списку окремого графіка ЦЕК")))
    }
}
