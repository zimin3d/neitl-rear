package com.neitl.rear.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class CalendarAndAlarmReaderTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val msk = TimeZone.getTimeZone("GMT+03:00")
    private val ru = Locale("ru", "RU")

    @Test
    fun buildsMondayFirstGridForDecember2026() {
        // Dec 1, 2026 is Tuesday -> index 0 is null (Mon), index 1 is 1 (Tue)
        val grid = CalendarReader.buildMonthGrid(2026, Calendar.DECEMBER)
        assertEquals(35, grid.size)
        assertEquals(null, grid[0])
        assertEquals(1, grid[1])
        assertEquals(31, grid[31])
        assertEquals(null, grid[34])
    }

    @Test
    fun detectsTimedAndUtcAllDayEventsInMonth() {
        val timedStart = Calendar.getInstance(msk).apply {
            clear()
            set(2026, Calendar.DECEMBER, 12, 14, 30, 0)
        }.timeInMillis
        val allDayStart = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.DECEMBER, 25, 0, 0, 0)
        }.timeInMillis
        val allDayEnd = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.DECEMBER, 26, 0, 0, 0)
        }.timeInMillis

        val events = listOf(
            CalendarEvent(1L, "Созвон", timedStart, timedStart + 3600_000L, allDay = false),
            CalendarEvent(2L, "Праздник", allDayStart, allDayEnd, allDay = true)
        )

        val marked = CalendarReader.eventDaysInMonth(events, 2026, Calendar.DECEMBER, msk)
        assertEquals(setOf(12, 25), marked)
        assertEquals(1, CalendarReader.eventsForDay(events, 2026, Calendar.DECEMBER, 12, msk).size)
        assertEquals(1, CalendarReader.eventsForDay(events, 2026, Calendar.DECEMBER, 25, msk).size)
        assertTrue(CalendarReader.eventsForDay(events, 2026, Calendar.DECEMBER, 26, msk).isEmpty())
    }

    @Test
    fun formatsEventTimeLabelsCleanly() {
        val now = Calendar.getInstance(msk).apply {
            clear()
            set(2026, Calendar.DECEMBER, 12, 10, 0, 0)
        }.timeInMillis
        val todayEv = CalendarEvent(1L, "Встреча", now + 2 * 3600_000L, now + 3 * 3600_000L, false)
        val tomorrowEv = CalendarEvent(2L, "Рейс", now + 26 * 3600_000L, now + 27 * 3600_000L, false)

        assertEquals("12:00", CalendarReader.formatEventTimeLabel(todayEv, now, ru, msk))
        assertEquals("Завтра 12:00", CalendarReader.formatEventTimeLabel(tomorrowEv, now, ru, msk))
    }

    @Test
    fun formatsAlarmCountdownsAndSources() {
        val now = 1_700_000_000_000L
        assertEquals("сейчас", AlarmReader.formatCountdown(now - 1000L, now))
        assertEquals("менее 1м", AlarmReader.formatCountdown(now + 30_000L, now))
        assertEquals("через 45м", AlarmReader.formatCountdown(now + 45L * 60_000L, now))
        assertEquals("через 7ч 20м", AlarmReader.formatCountdown(now + (7L * 60L + 20L) * 60_000L, now))
        assertEquals("NEITL Clock", AlarmReader.friendlySourceName("com.neitl.clock"))
        assertEquals("Часы HyperOS", AlarmReader.friendlySourceName("com.android.deskclock"))
    }

    @Test
    fun parsesDumpsysAlarmClockEntriesAndSkipsPast() {
        val now = 1_800_000_000_000L
        val past = now - 5 * 60_000L
        val a1 = now + 3600_000L
        val a2 = now + 7200_000L
        val dump = """
            Next alarm clock: AlarmClockInfo{triggerTime=$a1 showIntent=PendingIntent{abc}}
            Batch{123}:
              RTC_WAKEUP #0: Alarm{def type 0 origWhen $a2}
                alarmClock=AlarmClockInfo{triggerTime=$a2 showIntent=PendingIntent{xyz}}
              RTC_WAKEUP #1:
                alarmClock=AlarmClockInfo{triggerTime=$past showIntent=PendingIntent{old}}
        """.trimIndent()

        val parsed = AlarmReader.parseDumpsysAlarmClocks(dump, now)
        assertEquals(listOf(a1, a2), parsed.map { it.triggerMillis })
    }
}
