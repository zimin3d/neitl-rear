package com.neitl.rear.provider

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class CalendarEvent(
    val id: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean
)

object CalendarReader {

    private val UTC_TZ: TimeZone = TimeZone.getTimeZone("UTC")

    fun hasPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isProviderAvailable(context: Context): Boolean {
        return try {
            context.packageManager.resolveContentProvider(CalendarContract.AUTHORITY, 0) != null
        } catch (_: Exception) {
            false
        }
    }

    fun getUpcomingEvents(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        daysAhead: Int = 14,
        limit: Int = 10
    ): List<CalendarEvent> {
        if (!hasPermission(context) || !isProviderAvailable(context)) return emptyList()
        val end = nowMillis + daysAhead * 24L * 60L * 60L * 1000L
        return queryInstances(context, nowMillis, end, limit * 2)
            .filter { it.endMillis >= nowMillis }
            .take(limit)
    }

    fun getMonthEvents(
        context: Context,
        year: Int,
        monthZeroBased: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<CalendarEvent> {
        if (!hasPermission(context) || !isProviderAvailable(context)) return emptyList()
        val startCal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, monthZeroBased, 1, 0, 0, 0)
            add(Calendar.DAY_OF_MONTH, -1) // catch UTC all-day edge
        }
        val endCal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, monthZeroBased, 1, 0, 0, 0)
            add(Calendar.MONTH, 1)
            add(Calendar.DAY_OF_MONTH, 1)
        }
        return queryInstances(context, startCal.timeInMillis, endCal.timeInMillis, limit = 250)
    }

    private fun queryInstances(
        context: Context,
        startMillis: Long,
        endMillis: Long,
        limit: Int
    ): List<CalendarEvent> {
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, startMillis)
        ContentUris.appendId(uriBuilder, endMillis)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY
        )

        val events = ArrayList<CalendarEvent>()
        try {
            context.contentResolver.query(
                uriBuilder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && events.size < limit) {
                    val id = cursor.getLong(0)
                    val title = cursor.getString(1)?.trim().orEmpty()
                    val begin = cursor.getLong(2)
                    val end = cursor.getLong(3)
                    val allDay = cursor.getInt(4) != 0
                    if (title.isNotEmpty()) {
                        events.add(
                            CalendarEvent(
                                id = id,
                                title = title,
                                beginMillis = begin,
                                endMillis = end.coerceAtLeast(begin),
                                allDay = allDay
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return events
    }

    /**
     * Builds a Monday-first 7-column calendar cell list for [year] and [monthZeroBased].
     * Leading empty cells are null; day cells contain 1..daysInMonth.
     */
    internal fun buildMonthGrid(year: Int, monthZeroBased: Int): List<Int?> {
        val cal = Calendar.getInstance().apply {
            clear()
            set(year, monthZeroBased, 1)
        }
        val dow = cal.get(Calendar.DAY_OF_WEEK) // Sun=1..Sat=7
        val mondayOffset = (dow + 5) % 7       // Mon=0..Sun=6
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val cells = ArrayList<Int?>(mondayOffset + daysInMonth)
        repeat(mondayOffset) { cells.add(null) }
        for (d in 1..daysInMonth) {
            cells.add(d)
        }
        while (cells.size % 7 != 0) {
            cells.add(null)
        }
        return cells
    }

    internal fun eventDaysInMonth(
        events: List<CalendarEvent>,
        year: Int,
        monthZeroBased: Int,
        localTz: TimeZone = TimeZone.getDefault()
    ): Set<Int> {
        if (events.isEmpty()) return emptySet()
        val daysInMonth = Calendar.getInstance(localTz).apply {
            clear()
            set(year, monthZeroBased, 1)
        }.getActualMaximum(Calendar.DAY_OF_MONTH)

        val marked = HashSet<Int>()
        for (day in 1..daysInMonth) {
            if (eventsForDay(events, year, monthZeroBased, day, localTz).isNotEmpty()) {
                marked.add(day)
            }
        }
        return marked
    }

    internal fun eventsForDay(
        events: List<CalendarEvent>,
        year: Int,
        monthZeroBased: Int,
        dayOfMonth: Int,
        localTz: TimeZone = TimeZone.getDefault()
    ): List<CalendarEvent> {
        val localDayStart = Calendar.getInstance(localTz).apply {
            clear()
            set(year, monthZeroBased, dayOfMonth, 0, 0, 0)
        }.timeInMillis
        val localDayEnd = Calendar.getInstance(localTz).apply {
            clear()
            set(year, monthZeroBased, dayOfMonth, 0, 0, 0)
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

        val utcDayStart = Calendar.getInstance(UTC_TZ).apply {
            clear()
            set(year, monthZeroBased, dayOfMonth, 0, 0, 0)
        }.timeInMillis
        val utcDayEnd = Calendar.getInstance(UTC_TZ).apply {
            clear()
            set(year, monthZeroBased, dayOfMonth, 0, 0, 0)
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

        return events.filter { ev ->
            if (ev.allDay) {
                ev.beginMillis < utcDayEnd && ev.endMillis > utcDayStart
            } else {
                ev.beginMillis < localDayEnd && ev.endMillis > localDayStart
            }
        }
    }

    internal fun formatEventTimeLabel(
        event: CalendarEvent,
        nowMillis: Long,
        locale: Locale = Locale("ru", "RU"),
        localTz: TimeZone = TimeZone.getDefault()
    ): String {
        val evTz = if (event.allDay) UTC_TZ else localTz
        val evCal = Calendar.getInstance(evTz).apply { timeInMillis = event.beginMillis }
        val nowCal = Calendar.getInstance(localTz).apply { timeInMillis = nowMillis }
        val tomorrowCal = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }

        val sameDay = evCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
            evCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
        val isTomorrow = evCal.get(Calendar.YEAR) == tomorrowCal.get(Calendar.YEAR) &&
            evCal.get(Calendar.DAY_OF_YEAR) == tomorrowCal.get(Calendar.DAY_OF_YEAR)

        val dayPart = when {
            sameDay -> "Сегодня"
            isTomorrow -> "Завтра"
            else -> SimpleDateFormat("dd MMM", locale).apply { timeZone = evTz }
                .format(Date(event.beginMillis)).lowercase(locale)
        }

        return if (event.allDay) {
            "$dayPart · весь день"
        } else {
            val hm = SimpleDateFormat("HH:mm", locale).apply { timeZone = localTz }
                .format(Date(event.beginMillis))
            if (sameDay) hm else "$dayPart $hm"
        }
    }
}
