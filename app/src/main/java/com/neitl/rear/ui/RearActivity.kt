package com.neitl.rear.ui

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.data.RearTab
import com.neitl.rear.provider.AlarmEntry
import com.neitl.rear.provider.AlarmReader
import com.neitl.rear.provider.CalendarEvent
import com.neitl.rear.provider.CalendarReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class RearActivity : Activity() {

    private lateinit var prefs: RearPrefs
    private lateinit var theme: ThemePalette
    private lateinit var outerRoot: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var contentScroll: ScrollView
    private lateinit var contentBox: LinearLayout

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val ruLocale = Locale("ru", "RU")
    private val timeFmt = SimpleDateFormat("HH:mm", ruLocale)
    private val dateFmt = SimpleDateFormat("EEE, dd MMM", ruLocale)
    private val monthNames = arrayOf(
        "ЯНВАРЬ", "ФЕВРАЛЬ", "МАРТ", "АПРЕЛЬ", "МАЙ", "ИЮНЬ",
        "ИЮЛЬ", "АВГУСТ", "СЕНТЯБРЬ", "ОКТЯБРЬ", "НОЯБРЬ", "ДЕКАБРЬ"
    )
    private val weekDaysShort = arrayOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

    private var activeTab: RearTab = RearTab.OVERVIEW
    private var viewYear: Int = 2026
    private var viewMonth: Int = 0
    private var selectedDay: Int = 1

    private var upcomingEvents: List<CalendarEvent> = emptyList()
    private var monthEvents: List<CalendarEvent> = emptyList()
    private var alarms: List<AlarmEntry> = emptyList()
    private var receiverRegistered = false
    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reloadDataAndRender()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = RearPrefs(this)
        intent?.getStringExtra(ThemeManager.EXTRA_THEME)?.takeIf { it.isNotBlank() }?.let {
            prefs.setThemeId(ThemeId.fromId(it))
        }
        theme = ThemeManager.palette(prefs.getThemeId())
        activeTab = prefs.getActiveTab()

        val nowCal = Calendar.getInstance()
        viewYear = nowCal.get(Calendar.YEAR)
        viewMonth = nowCal.get(Calendar.MONTH)
        selectedDay = nowCal.get(Calendar.DAY_OF_MONTH)

        ThemeManager.applySystemBars(this, theme)

        outerRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
        }

        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }

        contentScroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentScroll.addView(contentBox)

        outerRoot.addView(tabRow)
        outerRoot.addView(contentScroll)
        setContentView(outerRoot)

        ViewCompat.setOnApplyWindowInsetsListener(outerRoot) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            insetLeft = safe.left
            insetTop = safe.top
            insetRight = safe.right
            insetBottom = safe.bottom
            applySafePadding()
            insets
        }
        ViewCompat.requestApplyInsets(outerRoot)
        applySafePadding()
        renderUI()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent?.getStringExtra(ThemeManager.EXTRA_THEME)?.takeIf { it.isNotBlank() }?.let {
            prefs.setThemeId(ThemeId.fromId(it))
        }
        reloadThemeAndRender()
    }

    override fun onResume() {
        super.onResume()
        reloadThemeAndRender()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            }
            ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    override fun onPause() {
        super.onPause()
        if (receiverRegistered) {
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bgExecutor.shutdownNow()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CALENDAR) {
            reloadDataAndRender()
        }
    }

    private fun applySafePadding() {
        val base = dp(10)
        val extraL = dp(prefs.getSafeOffsetDp(RearPrefs.EDGE_LEFT))
        val extraT = dp(prefs.getSafeOffsetDp(RearPrefs.EDGE_TOP))
        val extraR = dp(prefs.getSafeOffsetDp(RearPrefs.EDGE_RIGHT))
        val extraB = dp(prefs.getSafeOffsetDp(RearPrefs.EDGE_BOTTOM))
        outerRoot.setPadding(
            insetLeft + base + extraL,
            insetTop + base + extraT,
            insetRight + base + extraR,
            insetBottom + base + extraB
        )
    }

    private fun reloadThemeAndRender() {
        theme = ThemeManager.palette(prefs.getThemeId())
        ThemeManager.applySystemBars(this, theme)
        outerRoot.setBackgroundColor(theme.bg)
        applySafePadding()
        reloadDataAndRender()
    }

    private fun reloadDataAndRender() {
        if (bgExecutor.isShutdown) return
        val y = viewYear
        val m = viewMonth
        bgExecutor.execute {
            val now = System.currentTimeMillis()
            val up = CalendarReader.getUpcomingEvents(this, now, daysAhead = 14, limit = 8)
            val mo = CalendarReader.getMonthEvents(this, y, m)
            val al = AlarmReader.readAllAlarms(this, now, allowShizukuDump = true)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                upcomingEvents = up
                monthEvents = mo
                alarms = al
                renderUI()
            }
        }
    }

    private fun switchTab(tab: RearTab) {
        activeTab = tab
        prefs.setActiveTab(tab)
        contentScroll.scrollTo(0, 0)
        renderUI()
    }

    private fun renderUI() {
        renderTabBar()
        contentBox.removeAllViews()
        when (activeTab) {
            RearTab.OVERVIEW -> renderOverview()
            RearTab.CALENDAR -> renderCalendar()
            RearTab.ALARMS -> renderAlarms()
        }
    }

    private fun renderTabBar() {
        tabRow.removeAllViews()
        val density = resources.displayMetrics.density
        RearTab.entries.forEach { tab ->
            val selected = tab == activeTab
            val chip = TextView(this).apply {
                typeface = Typeface.MONOSPACE
                textSize = 10.5f
                text = if (selected) "[${tab.shortLabel}]" else tab.shortLabel
                gravity = Gravity.CENTER
                minHeight = dp(32)
                isFocusable = true
                setPadding(dp(6), dp(4), dp(6), dp(4))
                background = ThemeManager.chipDrawable(theme, density)
                setTextColor(if (selected) theme.accent else theme.textSecondary)
                layoutParams = LinearLayout.LayoutParams(0, dp(32), 1f).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener { switchTab(tab) }
            }
            tabRow.addView(chip)
        }

        val btnClose = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            text = "×"
            gravity = Gravity.CENTER
            minWidth = dp(32)
            minHeight = dp(32)
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setTextColor(theme.textMuted)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            setOnClickListener { finish() }
        }
        tabRow.addView(btnClose)
    }

    // -------------------------------------------------------------------------
    // TAB 1: ОБЗОР (Clock + Next Alarm + Upcoming Calendar Events)
    // -------------------------------------------------------------------------
    private fun renderOverview() {
        val now = Date()
        val nowMs = now.time
        val density = resources.displayMetrics.density

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(2), 0, dp(8))
        }
        val clockTv = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 32f
            includeFontPadding = false
            text = timeFmt.format(now)
            setTextColor(theme.textPrimary)
        }
        val dateTv = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            text = dateFmt.format(now).lowercase(ruLocale)
            setTextColor(theme.accent)
            setPadding(dp(10), 0, 0, dp(3))
        }
        headerRow.addView(clockTv)
        headerRow.addView(dateTv)
        contentBox.addView(headerRow)

        // Next Alarm Card
        val alarmCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
            setOnClickListener { switchTab(RearTab.ALARMS) }
        }
        val nextAlarm = alarms.firstOrNull() ?: AlarmReader.readNextAlarm(this)
        if (nextAlarm != null) {
            val hm = AlarmReader.formatAlarmTime(nextAlarm.triggerMillis, ruLocale)
            val day = AlarmReader.formatAlarmDay(nextAlarm.triggerMillis, nowMs, ruLocale)
            val cd = AlarmReader.formatCountdown(nextAlarm.triggerMillis, nowMs)
            alarmCard.addView(monoText("⏰ $hm · $day", 13f, theme.textPrimary))
            alarmCard.addView(monoText("$cd", 11f, theme.accent))
        } else {
            alarmCard.addView(monoText("⏰ Будильников нет", 12f, theme.textMuted))
        }
        contentBox.addView(alarmCard)

        // Calendar Upcoming Card
        val calCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                if (!CalendarReader.hasPermission(this@RearActivity)) {
                    requestCalendarPerm()
                } else {
                    switchTab(RearTab.CALENDAR)
                }
            }
        }
        calCard.addView(monoText("КАЛЕНДАРЬ", 10f, theme.textMuted))
        when {
            !CalendarReader.hasPermission(this) -> {
                calCard.addView(monoText("[ Выдать доступ к календарю ]", 11.5f, theme.warn))
            }
            upcomingEvents.isEmpty() -> {
                calCard.addView(monoText("Ближайших событий нет", 11.5f, theme.textSecondary))
            }
            else -> {
                upcomingEvents.take(3).forEach { ev ->
                    val timeLbl = CalendarReader.formatEventTimeLabel(ev, nowMs, ruLocale)
                    calCard.addView(
                        monoText("$timeLbl · ${ev.title}", 11.5f, theme.textPrimary, singleLine = true)
                    )
                }
            }
        }
        contentBox.addView(calCard)
    }

    // -------------------------------------------------------------------------
    // TAB 2: КАЛЕНДАРЬ (Compact Month Grid + Day Events)
    // -------------------------------------------------------------------------
    private fun renderCalendar() {
        if (!CalendarReader.hasPermission(this)) {
            contentBox.addView(monoText("Требуется доступ READ_CALENDAR", 12f, theme.warn))
            contentBox.addView(smallButton("[ Разрешить календарь ]") { requestCalendarPerm() })
            return
        }

        val density = resources.displayMetrics.density
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        val btnPrev = navChip("‹") { shiftMonth(-1) }
        val titleTv = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            text = "${monthNames[viewMonth]} $viewYear"
            gravity = Gravity.CENTER
            setTextColor(theme.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnToday = navChip("Сег") {
            val c = Calendar.getInstance()
            viewYear = c.get(Calendar.YEAR)
            viewMonth = c.get(Calendar.MONTH)
            selectedDay = c.get(Calendar.DAY_OF_MONTH)
            reloadDataAndRender()
        }
        val btnNext = navChip("›") { shiftMonth(1) }

        navRow.addView(btnPrev)
        navRow.addView(titleTv)
        navRow.addView(btnToday)
        navRow.addView(btnNext)
        contentBox.addView(navRow)

        // Weekday header
        val dowRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
        }
        weekDaysShort.forEachIndexed { idx, dName ->
            dowRow.addView(TextView(this).apply {
                typeface = Typeface.MONOSPACE
                textSize = 10f
                text = dName
                gravity = Gravity.CENTER
                setTextColor(if (idx >= 5) theme.warn else theme.textMuted)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        contentBox.addView(dowRow)

        // Days grid
        val todayCal = Calendar.getInstance()
        val isCurrentMonth = todayCal.get(Calendar.YEAR) == viewYear &&
            todayCal.get(Calendar.MONTH) == viewMonth
        val todayDay = todayCal.get(Calendar.DAY_OF_MONTH)

        val markedDays = CalendarReader.eventDaysInMonth(monthEvents, viewYear, viewMonth)
        val cells = CalendarReader.buildMonthGrid(viewYear, viewMonth)

        for (rowStart in cells.indices step 7) {
            val weekRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (col in 0 until 7) {
                val day = cells.getOrNull(rowStart + col)
                val cellView = TextView(this).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = 11f
                    gravity = Gravity.CENTER
                    minHeight = dp(26)
                    layoutParams = LinearLayout.LayoutParams(0, dp(26), 1f).apply {
                        setMargins(dp(1), dp(1), dp(1), dp(1))
                    }
                    if (day != null) {
                        val hasEv = day in markedDays
                        val isToday = isCurrentMonth && day == todayDay
                        val isSel = day == selectedDay
                        text = if (hasEv) "$day•" else day.toString()
                        isFocusable = true
                        background = GradientDrawable().apply {
                            cornerRadius = 3 * density
                            setColor(if (isSel) theme.pressed else 0x00000000)
                            if (isToday) {
                                setStroke((1 * density).toInt().coerceAtLeast(1), theme.accent)
                            } else if (isSel) {
                                setStroke((1 * density).toInt().coerceAtLeast(1), theme.border)
                            }
                        }
                        setTextColor(
                            when {
                                isToday || hasEv -> theme.accent
                                isSel -> theme.textPrimary
                                else -> theme.textSecondary
                            }
                        )
                        setOnClickListener {
                            selectedDay = day
                            renderUI()
                        }
                    } else {
                        text = ""
                    }
                }
                weekRow.addView(cellView)
            }
            contentBox.addView(weekRow)
        }

        // Selected day events list
        val dayEvents = CalendarReader.eventsForDay(monthEvents, viewYear, viewMonth, selectedDay)
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
        }
        listBox.addView(monoText("День $selectedDay.${(viewMonth + 1).toString().padStart(2, '0')}:", 10.5f, theme.textMuted))
        if (dayEvents.isEmpty()) {
            listBox.addView(monoText("Событий нет", 11.5f, theme.textSecondary))
        } else {
            dayEvents.forEach { ev ->
                val hm = if (ev.allDay) {
                    "Весь день"
                } else {
                    timeFmt.format(Date(ev.beginMillis))
                }
                listBox.addView(monoText("$hm · ${ev.title}", 11.5f, theme.textPrimary, singleLine = true))
            }
        }
        contentBox.addView(listBox)
    }

    // -------------------------------------------------------------------------
    // TAB 3: БУДИЛЬНИКИ (Next Alarm + All Scheduled AlarmClocks)
    // -------------------------------------------------------------------------
    private fun renderAlarms() {
        val nowMs = System.currentTimeMillis()
        val density = resources.displayMetrics.density
        val all = if (alarms.isNotEmpty()) alarms else listOfNotNull(AlarmReader.readNextAlarm(this))

        if (all.isEmpty()) {
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            emptyBox.addView(monoText("Активных будильников нет", 13f, theme.textSecondary))
            emptyBox.addView(monoText("Включите будильник в Часах или NEITL Clock", 11f, theme.textMuted))
            contentBox.addView(emptyBox)
        } else {
            val primary = all.first()
            val hero = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
            }
            hero.addView(monoText("БЛИЖАЙШИЙ БУДИЛЬНИК", 10f, theme.textMuted))
            hero.addView(monoText(AlarmReader.formatAlarmTime(primary.triggerMillis, ruLocale), 30f, theme.textPrimary))
            val dayStr = AlarmReader.formatAlarmDay(primary.triggerMillis, nowMs, ruLocale)
            val cdStr = AlarmReader.formatCountdown(primary.triggerMillis, nowMs)
            hero.addView(monoText("$dayStr · $cdStr", 12f, theme.accent))
            hero.addView(monoText(AlarmReader.friendlySourceName(primary.sourcePackage), 10.5f, theme.textSecondary))
            contentBox.addView(hero)

            if (all.size > 1) {
                contentBox.addView(monoText("СЛЕДУЮЩИЕ В ОЧЕРЕДИ", 10f, theme.textMuted).apply {
                    setPadding(0, dp(4), 0, dp(4))
                })
                all.drop(1).take(5).forEach { entry ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = ThemeManager.chipDrawable(theme, density)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(4)
                        }
                    }
                    val hm = AlarmReader.formatAlarmTime(entry.triggerMillis, ruLocale)
                    val d = AlarmReader.formatAlarmDay(entry.triggerMillis, nowMs, ruLocale)
                    val cd = AlarmReader.formatCountdown(entry.triggerMillis, nowMs)
                    row.addView(monoText("$hm ($d)", 12f, theme.textPrimary).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(monoText(cd, 11f, theme.textSecondary))
                    contentBox.addView(row)
                }
            }
        }

        contentBox.addView(smallButton("[ Открыть часы / будильники ]") {
            AlarmReader.openSystemAlarms(this)
        })
    }

    private fun shiftMonth(delta: Int) {
        val cal = Calendar.getInstance().apply {
            clear()
            set(viewYear, viewMonth, 1)
            add(Calendar.MONTH, delta)
        }
        viewYear = cal.get(Calendar.YEAR)
        viewMonth = cal.get(Calendar.MONTH)
        selectedDay = 1
        reloadDataAndRender()
    }

    private fun requestCalendarPerm() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.READ_CALENDAR),
            REQ_CALENDAR
        )
    }

    private fun navChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12f
        text = label
        gravity = Gravity.CENTER
        minWidth = dp(32)
        minHeight = dp(28)
        isFocusable = true
        setPadding(dp(8), dp(2), dp(8), dp(2))
        background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
        setTextColor(theme.textPrimary)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(28)
        ).apply {
            marginStart = dp(3)
            marginEnd = dp(3)
        }
        setOnClickListener { onClick() }
    }

    private fun smallButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 11.5f
        text = label
        gravity = Gravity.CENTER
        minHeight = dp(36)
        isFocusable = true
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
        setTextColor(theme.textPrimary)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun monoText(
        value: String,
        sizeSp: Float,
        color: Int,
        singleLine: Boolean = false
    ): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = sizeSp
        text = value
        setTextColor(color)
        if (singleLine) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_CALENDAR = 2001
    }
}
