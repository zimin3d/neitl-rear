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

    private const val MAX_DUMP_BYTES = 512 * 1024

    /**
     * System/vendor packages that abuse AlarmManager.setAlarmClock() as a Doze-bypass
     * background wake timer rather than a real user alarm clock.
     */
    private val IGNORED_NON_CLOCK_PACKAGES = setOf(
        "com.miui.securitycenter",
        "com.miui.powerkeeper",
        "com.miui.guardprovider",
        "com.xiaomi.xmsf",
        "com.xiaomi.finddevice",
        "com.android.systemui",
        "android"
    )

    private val ALARM_CLOCK_TRIGGER_REGEX =
        Regex("AlarmClockInfo\\{[^}]*triggerTime=(\\d{10,16})[^}]*\\}", RegexOption.IGNORE_CASE)
    private val DUMPSYS_NEXT_ALARM_REGEX =
        Regex("Next alarm clock.*?triggerTime=(\\d{10,16})", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * Matches Android 13+/HyperOS 3 `dumpsys alarm` blocks:
     * ```
     * Alarm clock:
     *   triggerTime=2026-12-27 05:50:00.000
     *   showIntent=PendingIntent{391c473: PendingIntentRecord{2dddf30 com.android.deskclock startActivity}}
     * ```
     */
    private val HYPEROS_ALARM_BLOCK_REGEX = Regex(
        """Alarm clock:\s*\r?\n\s*triggerTime=(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?)\s*\r?\n\s*showIntent=([^\r\n]+)""",
        RegexOption.IGNORE_CASE
    )
    private val PENDING_INTENT_RECORD_REGEX = Regex(
        """PendingIntentRecord\{[0-9a-fA-F]+\s+([A-Za-z0-9_.]+)\s+([A-Za-z]+)\}"""
    )

    internal fun isLikelyRealAlarmClock(packageName: String?, intentType: String? = null): Boolean {
        if (!packageName.isNullOrBlank() && packageName in IGNORED_NON_CLOCK_PACKAGES) {
            return false
        }
        // Real user alarm clocks open an Activity UI (`startActivity`); background services/broadcasts are Doze workarounds
        if (!intentType.isNullOrBlank() &&
            !intentType.equals("startActivity", ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    /**
     * Fast main-thread safe read of the next scheduled real system alarm clock.
     * Filters out MIUI/HyperOS system apps (like com.miui.securitycenter) that abuse setAlarmClock().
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
        if (!isLikelyRealAlarmClock(pkg)) return null
        return AlarmEntry(triggerMillis = info.triggerTime, sourcePackage = pkg)
    }

    /**
     * Reads all discoverable scheduled real alarm clocks (combines AlarmManager.nextAlarmClock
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
                    val existing = results[entry.triggerMillis]
                    if (existing == null || (existing.sourcePackage == null && entry.sourcePackage != null)) {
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
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<AlarmEntry> {
        if (dumpText.isBlank()) return emptyList()
        val found = LinkedHashMap<Long, AlarmEntry>()

        // 1. Modern Android 13+/HyperOS 3 `Alarm clock:` blocks with formatted timestamp & PendingIntentRecord
        val fmtMillis = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            this.timeZone = timeZone
        }
        val fmtSec = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            this.timeZone = timeZone
        }
        HYPEROS_ALARM_BLOCK_REGEX.findAll(dumpText).forEach { m ->
            val rawTime = m.groupValues[1].trim()
            val rawIntent = m.groupValues[2].trim()
            val piMatch = PENDING_INTENT_RECORD_REGEX.find(rawIntent)
            val pkg = piMatch?.groupValues?.getOrNull(1)
            val intentType = piMatch?.groupValues?.getOrNull(2)
            if (!isLikelyRealAlarmClock(pkg, intentType)) return@forEach

            val parsedMs = try {
                if (rawTime.contains('.')) fmtMillis.parse(rawTime)?.time else fmtSec.parse(rawTime)?.time
            } catch (_: Exception) {
                null
            }
            if (parsedMs != null && parsedMs >= nowMillis - 60_000L) {
                if (!found.containsKey(parsedMs)) {
                    found[parsedMs] = AlarmEntry(triggerMillis = parsedMs, sourcePackage = pkg)
                }
            }
        }

        // 2. Legacy epoch-millis formats (fallback for older Android builds)
        if (found.isEmpty()) {
            ALARM_CLOCK_TRIGGER_REGEX.findAll(dumpText).forEach { m ->
                val ts = m.groupValues.getOrNull(1)?.toLongOrNull()
                if (ts != null && ts >= nowMillis - 60_000L && !found.containsKey(ts)) {
                    found[ts] = AlarmEntry(triggerMillis = ts)
                }
            }
            DUMPSYS_NEXT_ALARM_REGEX.findAll(dumpText).forEach { m ->
                val ts = m.groupValues.getOrNull(1)?.toLongOrNull()
                if (ts != null && ts >= nowMillis - 60_000L && !found.containsKey(ts)) {
                    found[ts] = AlarmEntry(triggerMillis = ts)
                }
            }
        }

        return found.values.sortedBy { it.triggerMillis }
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
