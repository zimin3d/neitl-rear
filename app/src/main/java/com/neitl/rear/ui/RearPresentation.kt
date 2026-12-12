package com.neitl.rear.ui

import android.app.Presentation
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.provider.AlarmReader
import com.neitl.rear.provider.CalendarReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Native Android Presentation overlay for the secondary rear display (no Shizuku, no root).
 */
class RearPresentation(
    context: Context,
    display: Display,
    private val theme: ThemePalette,
    private val prefs: RearPrefs
) : Presentation(context, display) {

    private val ruLocale = Locale("ru", "RU")
    private val timeFmt = SimpleDateFormat("HH:mm", ruLocale)
    private val dateFmt = SimpleDateFormat("EEE, dd MMM", ruLocale)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Settings.canDrawOverlays(context)) {
            window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }
        window?.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        )

        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(
                dp(12 + prefs.getSafeOffsetDp(RearPrefs.EDGE_LEFT)),
                dp(12 + prefs.getSafeOffsetDp(RearPrefs.EDGE_TOP)),
                dp(12 + prefs.getSafeOffsetDp(RearPrefs.EDGE_RIGHT)),
                dp(12 + prefs.getSafeOffsetDp(RearPrefs.EDGE_BOTTOM))
            )
        }

        val now = Date()
        val nowMs = now.time

        root.addView(TextView(context).apply {
            typeface = Typeface.MONOSPACE
            textSize = 32f
            includeFontPadding = false
            text = timeFmt.format(now)
            setTextColor(theme.textPrimary)
        })

        root.addView(TextView(context).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            text = dateFmt.format(now).lowercase(ruLocale)
            setTextColor(theme.accent)
            setPadding(0, dp(2), 0, dp(8))
        })

        val nextAlarm = AlarmReader.readNextAlarm(context)
        val alarmLine = if (nextAlarm != null) {
            val hm = AlarmReader.formatAlarmTime(nextAlarm.triggerMillis, ruLocale)
            val day = AlarmReader.formatAlarmDay(nextAlarm.triggerMillis, nowMs, ruLocale)
            val cd = AlarmReader.formatCountdown(nextAlarm.triggerMillis, nowMs)
            "⏰ $hm · $day ($cd)"
        } else {
            "⏰ Будильников нет"
        }
        root.addView(TextView(context).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            text = alarmLine
            setTextColor(if (nextAlarm != null) theme.textPrimary else theme.textMuted)
            setPadding(0, dp(2), 0, dp(6))
        })

        val events = CalendarReader.getUpcomingEvents(context, nowMs, daysAhead = 14, limit = 3)
        if (events.isEmpty()) {
            root.addView(TextView(context).apply {
                typeface = Typeface.MONOSPACE
                textSize = 11.5f
                text = if (CalendarReader.hasPermission(context)) "📅 Событий нет" else "📅 Нет доступа к календарю"
                setTextColor(theme.textSecondary)
            })
        } else {
            events.forEach { ev ->
                val lbl = CalendarReader.formatEventTimeLabel(ev, nowMs, ruLocale)
                root.addView(TextView(context).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    text = "📅 $lbl · ${ev.title}"
                    setTextColor(theme.textPrimary)
                    setPadding(0, dp(2), 0, dp(2))
                })
            }
        }

        setContentView(root)
    }
}
