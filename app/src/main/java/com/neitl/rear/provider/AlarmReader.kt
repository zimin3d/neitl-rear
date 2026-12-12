package com.neitl.rear.provider

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.neitl.rear.display.RearDisplayHelper
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class AlarmEntry(
    val triggerMillis: Long,
    val sourcePackage: String? = null
)

object AlarmReader {

    private const val MAX_DUMP_BYTES = 256 * 1024
    private val ALARM_CLOCK_TRIGGER_REGEX =
        Regex("AlarmClockInfo\\{[^}]*triggerTime=(\\d{10,16})[^}]*\\}", RegexOption.IGNORE_CASE)
    private val DUMPSYS_NEXT_ALARM_REGEX =
        Regex("Next alarm clock.*?triggerTime=(\\d{10,16})", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * Fast main-thread safe read of the next scheduled system alarm clock.
     */
    fun readNextAlarm(context: Context): AlarmEntry? {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        val info = try {
            am.nextAlarmClock
        } catch (_: Exception) {
            null
        } ?: return null
        if (info.triggerTime <= 0L) return null
        val pkg = info.showIntent?.creatorPackage
        return AlarmEntry(triggerMillis = info.triggerTime, sourcePackage = pkg)
    }

    /**
     * Reads all discoverable scheduled alarm clocks (combines AlarmManager.nextAlarmClock
     * with optional Shizuku `dumpsys alarm` inspection off the main thread).
     */
    fun readAllAlarms(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        allowShizukuDump: Boolean = true
    ): List<AlarmEntry> {
        val results = LinkedHashMap<Long, AlarmEntry>()
        readNextAlarm(context)?.let { next ->
            if (next.triggerMillis >= nowMillis - 60_000L) {
                results[next.triggerMillis] = next
            }
        }
        if (allowShizukuDump && RearDisplayHelper.hasShizukuPermission()) {
            val dump = runBoundedDumpsysAlarm()
            if (!dump.isNullOrEmpty()) {
                for (entry in parseDumpsysAlarmClocks(dump, nowMillis)) {
                    if (!results.containsKey(entry.triggerMillis)) {
                        results[entry.triggerMillis] = entry
                    }
                }
            }
        }
        return results.values.sortedBy { it.triggerMillis }
    }

    fun openSystemAlarms(context: Context): Boolean {
        val neitlIntent = context.packageManager.getLaunchIntentForPackage("com.neitl.clock")
        if (neitlIntent != null) {
            neitlIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(neitlIntent)
                true
            } catch (_: Exception) {
                false
            }
        }
        val showIntent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(showIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    internal fun parseDumpsysAlarmClocks(
        dumpText: String,
        nowMillis: Long
    ): List<AlarmEntry> {
        if (dumpText.isBlank()) return emptyList()
        val found = LinkedHashSet<Long>()
        ALARM_CLOCK_TRIGGER_REGEX.findAll(dumpText).forEach { m ->
            val ts = m.groupValues.getOrNull(1)?.toLongOrNull()
            if (ts != null && ts >= nowMillis - 60_000L) {
                found.add(ts)
            }
        }
        DUMPSYS_NEXT_ALARM_REGEX.findAll(dumpText).forEach { m ->
            val ts = m.groupValues.getOrNull(1)?.toLongOrNull()
            if (ts != null && ts >= nowMillis - 60_000L) {
                found.add(ts)
            }
        }
        return found.sorted().map { AlarmEntry(triggerMillis = it) }
    }

    internal fun formatAlarmTime(
        triggerMillis: Long,
        locale: Locale = Locale("ru", "RU"),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        return SimpleDateFormat("HH:mm", locale).apply { this.timeZone = timeZone }
            .format(Date(triggerMillis))
    }

    internal fun formatAlarmDay(
        triggerMillis: Long,
        nowMillis: Long,
        locale: Locale = Locale("ru", "RU"),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val alarmCal = Calendar.getInstance(timeZone).apply { timeInMillis = triggerMillis }
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val tomorrowCal = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }

        val sameDay = alarmCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
            alarmCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
        val isTomorrow = alarmCal.get(Calendar.YEAR) == tomorrowCal.get(Calendar.YEAR) &&
            alarmCal.get(Calendar.DAY_OF_YEAR) == tomorrowCal.get(Calendar.DAY_OF_YEAR)

        return when {
            sameDay -> "сегодня"
            isTomorrow -> "завтра"
            else -> SimpleDateFormat("EEE, dd MMM", locale).apply { this.timeZone = timeZone }
                .format(Date(triggerMillis)).lowercase(locale)
        }
    }

    internal fun formatCountdown(triggerMillis: Long, nowMillis: Long): String {
        val diffMs = triggerMillis - nowMillis
        if (diffMs <= 0L) return "сейчас"
        val totalMin = diffMs / 60_000L
        if (totalMin < 1L) return "менее 1м"
        val days = totalMin / (24L * 60L)
        val hours = (totalMin % (24L * 60L)) / 60L
        val mins = totalMin % 60L
        return when {
            days > 0L && hours > 0L -> "через ${days}д ${hours}ч"
            days > 0L -> "через ${days}д"
            hours > 0L && mins > 0L -> "через ${hours}ч ${mins}м"
            hours > 0L -> "через ${hours}ч"
            else -> "через ${mins}м"
        }
    }

    internal fun friendlySourceName(packageName: String?): String {
        if (packageName.isNullOrBlank()) return "Системный будильник"
        return when (packageName) {
            "com.neitl.clock" -> "NEITL Clock"
            "com.android.deskclock" -> "Часы HyperOS"
            "com.google.android.deskclock" -> "Google Часы"
            else -> packageName.substringAfterLast('.')
        }
    }

    private fun runBoundedDumpsysAlarm(): String? {
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val proc = method.invoke(null, arrayOf("dumpsys", "alarm"), null, null) as Process
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var total = 0
            proc.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val allowed = (MAX_DUMP_BYTES - total).coerceAtMost(n)
                    if (allowed > 0) {
                        out.write(buf, 0, allowed)
                        total += allowed
                    }
                    if (total >= MAX_DUMP_BYTES) break
                }
            }
            proc.destroy()
            out.toString(Charsets.UTF_8.name())
        } catch (_: Throwable) {
            null
        }
    }
}
