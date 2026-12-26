package com.neitl.rear.provider

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.Settings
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
    private const val DESKCLOCK_PKG = "com.android.deskclock"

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

    /**
     * Pre-notification tags scheduled by Xiaomi DeskClock 60m (`ALARM_ARRIVING`) and
     * 15m (`ALARM_ARRIVING_TRANSPARENT`) BEFORE the real alarm (`ALARM_ALERT`).
     */
    private val IGNORED_TAG_MARKERS = listOf(
        "ALARM_ARRIVING",
        "PRE_ALARM",
        "UPCOMING_ALARM"
    )

    private val ALARM_CLOCK_TRIGGER_REGEX =
        Regex("AlarmClockInfo\\{[^}]*triggerTime=(\\d{10,16})[^}]*\\}", RegexOption.IGNORE_CASE)
    private val DUMPSYS_NEXT_ALARM_REGEX =
        Regex("Next alarm clock.*?triggerTime=(\\d{10,16})", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * Matches Android 13+/HyperOS 3 `dumpsys alarm` blocks:
     * ```
     * Alarm clock:
     *   triggerTime=2026-12-27 06:50:00.000
     *   showIntent=PendingIntent{f08bc1d: PendingIntentRecord{2dddf30 com.android.deskclock startActivity}}
     * ```
     */
    private val HYPEROS_ALARM_BLOCK_REGEX = Regex(
        """Alarm clock:\s*\r?\n\s*triggerTime=(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?)\s*\r?\n\s*showIntent=([^\r\n]+)""",
        RegexOption.IGNORE_CASE
    )
    private val PENDING_INTENT_RECORD_REGEX = Regex(
        """PendingIntentRecord\{[0-9a-fA-F]+\s+([A-Za-z0-9_.]+)\s+([A-Za-z]+)\}"""
    )
    private val TAG_LINE_REGEX = Regex("""tag=([^\r\n]+)""")

    internal fun isLikelyRealAlarmClock(
        packageName: String?,
        intentType: String? = null,
        alarmTag: String? = null
    ): Boolean {
        if (!packageName.isNullOrBlank() && packageName in IGNORED_NON_CLOCK_PACKAGES) {
            return false
        }
        if (!intentType.isNullOrBlank() &&
            !intentType.equals("startActivity", ignoreCase = true)
        ) {
            return false
        }
        if (!alarmTag.isNullOrBlank()) {
            val upper = alarmTag.uppercase(Locale.US)
            if (IGNORED_TAG_MARKERS.any { upper.contains(it) }) {
                return false
            }
        }
        return true
    }

    /**
     * Reads HyperOS/MIUI's authoritative real next alarm timestamp (`next_alarm_clock_long` /
     * `locked_screen_alarm_status`). Unlike `AlarmManager.nextAlarmClock`, this always reflects
     * the real ring time (e.g. 06:50 `ALARM_ALERT`) instead of DeskClock's -1h `ALARM_ARRIVING`
     * notification or `com.miui.securitycenter`'s Doze-bypass timer.
     */
    private fun readHyperOsRealNextAlarmMillis(context: Context, nowMillis: Long): Long? {
        val cr = context.contentResolver ?: return null
        val candidates = listOf(
            runCatching { Settings.Global.getLong(cr, "next_alarm_clock_long", 0L) }.getOrDefault(0L),
            runCatching { Settings.Secure.getLong(cr, "locked_screen_alarm_status", 0L) }.getOrDefault(0L)
        )
        return candidates.firstOrNull { it >= nowMillis - 60_000L }
    }

    /**
     * Fast main-thread safe read of the next scheduled real system alarm clock.
     */
    fun readNextAlarm(context: Context, nowMillis: Long = System.currentTimeMillis()): AlarmEntry? {
        val hyperOsMs = readHyperOsRealNextAlarmMillis(context, nowMillis)
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val info = try {
            am?.nextAlarmClock
        } catch (_: Exception) {
            null
        }
        val amPkg = info?.showIntent?.creatorPackage
        val amMs = info?.triggerTime ?: 0L

        val amEntry = if (amMs >= nowMillis - 60_000L && isLikelyRealAlarmClock(amPkg)) {
            // On Xiaomi/HyperOS, DeskClock schedules ALARM_ARRIVING (-60m) & ALARM_ARRIVING_TRANSPARENT (-15m)
            // earlier than the real alarm (`hyperOsMs`). Never report those pre-notifications as the alarm time.
            if (hyperOsMs != null && (amPkg == DESKCLOCK_PKG || amPkg.isNullOrBlank()) && amMs < hyperOsMs) {
                null
            } else {
                AlarmEntry(triggerMillis = amMs, sourcePackage = amPkg)
            }
        } else {
            null
        }

        val hyperOsEntry = hyperOsMs?.let {
            AlarmEntry(triggerMillis = it, sourcePackage = DESKCLOCK_PKG)
        }

        return when {
            amEntry != null && hyperOsEntry != null ->
                if (amEntry.triggerMillis <= hyperOsEntry.triggerMillis) amEntry else hyperOsEntry
            hyperOsEntry != null -> hyperOsEntry
            else -> amEntry
        }
    }

    /**
     * Reads all discoverable scheduled real alarm clocks (combines HyperOS authoritative
     * `next_alarm_clock_long`, `AlarmManager.nextAlarmClock`, and optional Shizuku `dumpsys alarm`
     * with `ALARM_ARRIVING` pre-alerts filtered out).
     */
    fun readAllAlarms(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        allowShizukuDump: Boolean = true
    ): List<AlarmEntry> {
        val results = LinkedHashMap<Long, AlarmEntry>()
        val hyperOsMs = readHyperOsRealNextAlarmMillis(context, nowMillis)
        if (hyperOsMs != null) {
            results[hyperOsMs] = AlarmEntry(triggerMillis = hyperOsMs, sourcePackage = DESKCLOCK_PKG)
        }
        readNextAlarm(context, nowMillis)?.let { next ->
            if (next.triggerMillis >= nowMillis - 60_000L && !results.containsKey(next.triggerMillis)) {
                results[next.triggerMillis] = next
            }
        }
        if (allowShizukuDump && RearDisplayHelper.hasShizukuPermission()) {
            val dump = runBoundedDumpsysAlarm()
            if (!dump.isNullOrEmpty()) {
                for (entry in parseDumpsysAlarmClocks(dump, nowMillis)) {
                    // Extra guard: if HyperOS told us the next real DeskClock alarm is `hyperOsMs`,
                    // ignore any earlier DeskClock pre-notification even if tag format changes.
                    if (hyperOsMs != null && entry.sourcePackage == DESKCLOCK_PKG && entry.triggerMillis < hyperOsMs) {
                        continue
                    }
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

        // 1. Modern Android 13+/HyperOS 3 `Alarm clock:` blocks with formatted timestamp, tag, & PendingIntentRecord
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

            // Look back up to 500 chars before `Alarm clock:` for the enclosing alarm's `tag=...` line
            val lookbackStart = (m.range.first - 500).coerceAtLeast(0)
            val prefix = dumpText.substring(lookbackStart, m.range.first)
            val alarmTag = TAG_LINE_REGEX.findAll(prefix).lastOrNull()?.groupValues?.getOrNull(1)

            if (!isLikelyRealAlarmClock(pkg, intentType, alarmTag)) return@forEach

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
            DESKCLOCK_PKG -> "Часы HyperOS"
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
