package com.neitl.rear.ui

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.RoundedCorner
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.data.RearTab
import com.neitl.rear.provider.AlarmEntry
import com.neitl.rear.provider.AlarmReader
import com.neitl.rear.provider.CalendarEvent
import com.neitl.rear.provider.CalendarReader
import com.neitl.rear.provider.MediaControllerHelper
import com.neitl.rear.provider.NotificationStore
import com.neitl.rear.provider.NowPlayingInfo
import com.neitl.rear.provider.RearCallState
import com.neitl.rear.provider.RearNotificationItem
import com.neitl.rear.service.RearKeeperService
import com.neitl.rear.service.RearNotificationListener
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil

class RearActivity : Activity() {

    private lateinit var prefs: RearPrefs
    private lateinit var theme: ThemePalette
    private lateinit var outerRoot: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var contentScroll: ScrollView
    private lateinit var contentBox: LinearLayout

    // Live-updated references on the Music tab so the 1s progress ticker never rebuilds the view tree
    private var progressFillView: View? = null
    private var progressRestView: View? = null
    private var posTimeTv: TextView? = null
    private var durTimeTv: TextView? = null

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val ruLocale = Locale("ru", "RU")
    private val timeFmt = SimpleDateFormat("HH:mm", ruLocale)
    private val dateFmt = SimpleDateFormat("EEE, dd MMM", ruLocale)
    private val monthShortNames = arrayOf(
        "ЯНВ", "ФЕВ", "МАР", "АПР", "МАЙ", "ИЮН",
        "ИЮЛ", "АВГ", "СЕН", "ОКТ", "НОЯ", "ДЕК"
    )
    private val weekDaysShort = arrayOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

    private var activeTab: RearTab = RearTab.OVERVIEW
    private var viewYear: Int = 2026
    private var viewMonth: Int = 0
    private var selectedDay: Int = 1

    private var upcomingEvents: List<CalendarEvent> = emptyList()
    private var monthEvents: List<CalendarEvent> = emptyList()
    private var alarms: List<AlarmEntry> = emptyList()
    private var notifications: List<RearNotificationItem> = emptyList()
    private var activeCall: RearCallState? = null
    private var nowPlaying: NowPlayingInfo? = null
    private var volumePercent: Int = 0
    private var receiverRegistered = false
    private var prefsSyncRegistered = false
    private var mediaSessionManager: MediaSessionManager? = null
    private var trackedController: MediaController? = null
    private var sessionsListenerRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0
    private var cornerInsetRight = 0
    private var cornerInsetTop = 0
    private var cornerInsetBottom = 0

    private var manualOffsetL = 0
    private var manualOffsetT = 0
    private var manualOffsetR = 0
    private var manualOffsetB = 0

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                reloadDataAndRender()
            }
        }
    }

    private val prefsSyncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_SYNC_PREFS -> {
                    intent.getStringExtra(ThemeManager.EXTRA_THEME)?.takeIf { it.isNotBlank() }?.let {
                        theme = ThemeManager.palette(ThemeId.fromId(it))
                    }
                    if (intent.hasExtra(EXTRA_OFF_L)) manualOffsetL = intent.getIntExtra(EXTRA_OFF_L, 0)
                    if (intent.hasExtra(EXTRA_OFF_T)) manualOffsetT = intent.getIntExtra(EXTRA_OFF_T, 0)
                    if (intent.hasExtra(EXTRA_OFF_R)) manualOffsetR = intent.getIntExtra(EXTRA_OFF_R, 0)
                    if (intent.hasExtra(EXTRA_OFF_B)) manualOffsetB = intent.getIntExtra(EXTRA_OFF_B, 0)
                    notifications = NotificationStore.load(this@RearActivity)
                    applyCurrentThemeAndRender()
                }
                RearNotificationListener.ACTION_NOTIFICATIONS_UPDATED -> {
                    notifications = NotificationStore.load(this@RearActivity)
                    if (!isFinishing && !isDestroyed) {
                        renderUI()
                    }
                }
                RearNotificationListener.ACTION_CALL_UPDATED -> {
                    activeCall = NotificationStore.loadCall(this@RearActivity)
                    if (!isFinishing && !isDestroyed) {
                        renderUI()
                    }
                }
            }
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reloadDataAndRender()
        }
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            refreshMediaStateAndRender()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            refreshMediaStateAndRender()
        }

        override fun onSessionDestroyed() {
            rebindMediaController()
            refreshMediaStateAndRender()
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener {
        rebindMediaController()
        refreshMediaStateAndRender()
    }

    private val mediaProgressTicker = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (activeTab == RearTab.MUSIC && nowPlaying?.isPlaying == true) {
                val updated = MediaControllerHelper.readNowPlaying(this@RearActivity)
                if (updated != null &&
                    updated.title == nowPlaying?.title &&
                    updated.isPlaying == nowPlaying?.isPlaying &&
                    progressFillView != null &&
                    posTimeTv != null
                ) {
                    nowPlaying = updated
                    updateProgressInPlace(updated)
                } else {
                    nowPlaying = updated
                    volumePercent = MediaControllerHelper.getVolumePercent(this@RearActivity)
                    renderUI()
                }
                if (nowPlaying?.isPlaying == true) {
                    mainHandler.postDelayed(this, 1000L)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            ShizukuProvider.enableMultiProcessSupport(false)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            ShizukuProvider.requestBinderForNonProviderProcess(this)
        } catch (_: Throwable) {
        }
        prefs = RearPrefs(this)
        syncManualOffsetsFromPrefs()
        intent?.getStringExtra(ThemeManager.EXTRA_THEME)?.takeIf { it.isNotBlank() }?.let {
            prefs.setThemeId(ThemeId.fromId(it))
        }
        theme = ThemeManager.palette(prefs.getThemeId())
        activeTab = prefs.getActiveTab()

        val nowCal = Calendar.getInstance()
        viewYear = nowCal.get(Calendar.YEAR)
        viewMonth = nowCal.get(Calendar.MONTH)
        selectedDay = nowCal.get(Calendar.DAY_OF_MONTH)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ThemeManager.applySystemBars(this, theme)
        applyImmersiveIfSecondaryDisplay()

        outerRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
            clipToPadding = false
        }

        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }

        contentScroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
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
            if (isSecondaryDisplay()) {
                // HyperOS 3 leaves stale Display 0 WindowInsets attached after `am display move-stack`.
                // Always read the real secondary Display object's cutout and rounded corners instead.
                refreshSecondaryDisplayInsets()
            } else {
                val safe = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                insetLeft = safe.left
                insetTop = safe.top
                insetRight = safe.right
                insetBottom = safe.bottom
                cornerInsetRight = 0
                cornerInsetTop = 0
                cornerInsetBottom = 0
            }
            applySafePadding()
            insets
        }
        refreshSecondaryDisplayInsets()
        ViewCompat.requestApplyInsets(outerRoot)
        applySafePadding()
        renderUI()

        // Keep theme/offset/notification/call sync active even while Display 1 is paused/asleep
        if (!prefsSyncRegistered) {
            val syncFilter = IntentFilter().apply {
                addAction(ACTION_SYNC_PREFS)
                addAction(RearNotificationListener.ACTION_NOTIFICATIONS_UPDATED)
                addAction(RearNotificationListener.ACTION_CALL_UPDATED)
            }
            ContextCompat.registerReceiver(
                this,
                prefsSyncReceiver,
                syncFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            prefsSyncRegistered = true
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveIfSecondaryDisplay()
        refreshSecondaryDisplayInsets()
        applySafePadding()
        renderUI()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveIfSecondaryDisplay()
        }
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
        applyImmersiveIfSecondaryDisplay()
        refreshSecondaryDisplayInsets()
        if (isSecondaryDisplay()) {
            notifyKeeperVisibility(true)
        }
        registerMediaListeners()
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
        if (isSecondaryDisplay()) {
            notifyKeeperVisibility(false)
        }
        unregisterMediaListeners()
        if (receiverRegistered) {
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isSecondaryDisplay()) {
            // Keep screensaver active on the rear display instead of closing on accidental back swipe
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun notifyKeeperVisibility(visible: Boolean) {
        try {
            sendBroadcast(
                Intent(RearKeeperService.ACTION_REAR_VISIBILITY)
                    .setPackage(packageName)
                    .putExtra(RearKeeperService.EXTRA_VISIBLE, visible)
            )
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (prefsSyncRegistered) {
            try {
                unregisterReceiver(prefsSyncReceiver)
            } catch (_: Throwable) {
            }
            prefsSyncRegistered = false
        }
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        } catch (_: Throwable) {
        }
        unregisterMediaListeners()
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

    private fun currentDisplayId(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.displayId ?: Display.DEFAULT_DISPLAY
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.displayId
            }
        } catch (_: Throwable) {
            Display.DEFAULT_DISPLAY
        }
    }

    private fun currentDisplayObject(): Display? {
        val did = currentDisplayId()
        val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        return dm?.getDisplay(did) ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay
        }
    }

    private fun isSecondaryDisplay(): Boolean = currentDisplayId() != Display.DEFAULT_DISPLAY

    private fun refreshSecondaryDisplayInsets() {
        if (!isSecondaryDisplay()) return
        val d = currentDisplayObject() ?: return

        var cutL = 0
        var cutT = 0
        var cutR = 0
        var cutB = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            d.cutout?.let { c ->
                cutL = c.safeInsetLeft
                cutT = c.safeInsetTop
                cutR = c.safeInsetRight
                cutB = c.safeInsetBottom
            }
        }

        // Xiaomi 17 Pro rear display (904x572) fallback if Display.cutout is stripped by ROM
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(dm)
        if (cutL == 0 && cutT == 0 && cutR == 0 && cutB == 0 &&
            dm.widthPixels == 904 && dm.heightPixels == 572
        ) {
            cutL = 260
        }

        insetLeft = cutL
        insetTop = cutT
        insetRight = cutR
        insetBottom = cutB

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tr = d.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0
            val br = d.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0
            val tl = d.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0
            val bl = d.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0
            val fallbackR = if (dm.widthPixels == 904 && dm.heightPixels == 572) 101 else 0
            cornerInsetRight = computeCornerInsetPx(maxOf(tr, br).takeIf { it > 0 } ?: fallbackR)
            cornerInsetTop = computeCornerInsetPx(maxOf(tl, tr).takeIf { it > 0 } ?: fallbackR)
            cornerInsetBottom = computeCornerInsetPx(maxOf(bl, br).takeIf { it > 0 } ?: fallbackR)
        }
    }

    private fun applyImmersiveIfSecondaryDisplay() {
        if (!isSecondaryDisplay()) return
        try {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Throwable) {
        }
    }

    private fun syncManualOffsetsFromPrefs() {
        manualOffsetL = prefs.getSafeOffsetDp(RearPrefs.EDGE_LEFT)
        manualOffsetT = prefs.getSafeOffsetDp(RearPrefs.EDGE_TOP)
        manualOffsetR = prefs.getSafeOffsetDp(RearPrefs.EDGE_RIGHT)
        manualOffsetB = prefs.getSafeOffsetDp(RearPrefs.EDGE_BOTTOM)
    }

    private fun applySafePadding() {
        val secondary = isSecondaryDisplay()
        val padL = if (insetLeft > 0) insetLeft + dp(if (secondary) 2 else 6) else dp(10)
        val padT = if (secondary) {
            maxOf(insetTop, (cornerInsetTop * 0.72f).toInt())
        } else {
            insetTop + dp(10)
        }
        val padR = if (secondary) {
            maxOf(insetRight, (cornerInsetRight * 0.65f).toInt())
        } else {
            insetRight + dp(10)
        }
        val padB = if (secondary) {
            maxOf(insetBottom, (cornerInsetBottom * 0.72f).toInt())
        } else {
            insetBottom + dp(10)
        }

        val extraL = dp(manualOffsetL)
        val extraT = dp(manualOffsetT)
        val extraR = dp(manualOffsetR)
        val extraB = dp(manualOffsetB)
        outerRoot.setPadding(padL + extraL, padT + extraT, padR + extraR, padB + extraB)
    }

    private fun reloadThemeAndRender() {
        syncManualOffsetsFromPrefs()
        theme = ThemeManager.palette(prefs.getThemeId())
        applyCurrentThemeAndRender()
    }

    private fun applyCurrentThemeAndRender() {
        ThemeManager.applySystemBars(this, theme)
        outerRoot.setBackgroundColor(theme.bg)
        applySafePadding()
        reloadDataAndRender()
    }

    private fun reloadDataAndRender() {
        if (bgExecutor.isShutdown) return
        val y = viewYear
        val m = viewMonth
        nowPlaying = MediaControllerHelper.readNowPlaying(this)
        volumePercent = MediaControllerHelper.getVolumePercent(this)
        notifications = NotificationStore.load(this)
        activeCall = NotificationStore.loadCall(this)
        scheduleMediaTickerIfNeeded()
        bgExecutor.execute {
            val now = System.currentTimeMillis()
            val up = CalendarReader.getUpcomingEvents(this, now, daysAhead = 14, limit = 8)
            val mo = CalendarReader.getMonthEvents(this, y, m)
            val al = AlarmReader.readAllAlarms(this, now, allowShizukuDump = true)
            val notifs = NotificationStore.load(this)
            val call = NotificationStore.loadCall(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                upcomingEvents = up
                monthEvents = mo
                alarms = al
                notifications = notifs
                activeCall = call
                renderUI()
            }
        }
    }

    private fun registerMediaListeners() {
        if (!MediaControllerHelper.hasNotificationAccess(this)) return
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            mediaSessionManager = msm
            if (!sessionsListenerRegistered) {
                msm.addOnActiveSessionsChangedListener(
                    activeSessionsListener,
                    MediaControllerHelper.listenerComponent(this),
                    mainHandler
                )
                sessionsListenerRegistered = true
            }
            rebindMediaController()
        } catch (_: Throwable) {
        }
    }

    private fun rebindMediaController() {
        try {
            trackedController?.unregisterCallback(mediaCallback)
        } catch (_: Throwable) {
        }
        trackedController = null
        val primary = MediaControllerHelper.pickPrimaryController(MediaControllerHelper.getActiveControllers(this))
        if (primary != null) {
            try {
                primary.registerCallback(mediaCallback, mainHandler)
                trackedController = primary
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterMediaListeners() {
        mainHandler.removeCallbacks(mediaProgressTicker)
        try {
            trackedController?.unregisterCallback(mediaCallback)
        } catch (_: Throwable) {
        }
        trackedController = null
        if (sessionsListenerRegistered) {
            try {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
            } catch (_: Throwable) {
            }
            sessionsListenerRegistered = false
        }
    }

    private fun refreshMediaStateAndRender() {
        if (isFinishing || isDestroyed) return
        nowPlaying = MediaControllerHelper.readNowPlaying(this)
        volumePercent = MediaControllerHelper.getVolumePercent(this)
        scheduleMediaTickerIfNeeded()
        renderUI()
    }

    private fun scheduleMediaTickerIfNeeded() {
        mainHandler.removeCallbacks(mediaProgressTicker)
        if (activeTab == RearTab.MUSIC && nowPlaying?.isPlaying == true) {
            mainHandler.postDelayed(mediaProgressTicker, 1000L)
        }
    }

    private fun updateProgressInPlace(np: NowPlayingInfo) {
        if (np.durationMs <= 0L) return
        val pct = ((np.positionMs * 1000L) / np.durationMs).toInt().coerceIn(0, 1000)
        val fill = progressFillView ?: return
        val rest = progressRestView ?: return
        (fill.layoutParams as? LinearLayout.LayoutParams)?.let {
            it.weight = pct.toFloat().coerceAtLeast(1f)
            fill.layoutParams = it
        }
        (rest.layoutParams as? LinearLayout.LayoutParams)?.let {
            it.weight = (1000 - pct).toFloat().coerceAtLeast(1f)
            rest.layoutParams = it
        }
        posTimeTv?.text = MediaControllerHelper.formatDuration(np.positionMs)
        durTimeTv?.text = MediaControllerHelper.formatDuration(np.durationMs)
    }

    private fun switchTab(tab: RearTab) {
        activeTab = tab
        prefs.setActiveTab(tab)
        contentScroll.scrollTo(0, 0)
        nowPlaying = MediaControllerHelper.readNowPlaying(this)
        volumePercent = MediaControllerHelper.getVolumePercent(this)
        scheduleMediaTickerIfNeeded()
        renderUI()
    }

    private fun renderUI() {
        progressFillView = null
        progressRestView = null
        posTimeTv = null
        durTimeTv = null
        val call = activeCall
        if (call != null) {
            tabRow.visibility = View.GONE
            contentBox.removeAllViews()
            renderIncomingCall(call)
            return
        }
        tabRow.visibility = View.VISIBLE
        renderTabBar()
        contentBox.removeAllViews()
        when (activeTab) {
            RearTab.OVERVIEW -> renderOverview()
            RearTab.MUSIC -> renderMusic()
            RearTab.NOTIFICATIONS -> renderNotifications()
            RearTab.CALENDAR -> renderCalendar()
            RearTab.ALARMS -> renderAlarms()
        }
    }

    private fun renderIncomingCall(call: RearCallState) {
        val density = resources.displayMetrics.density

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(theme.surface)
                setStroke((1.5f * density).toInt().coerceAtLeast(1), theme.accent)
                cornerRadius = 6 * density
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Top badge: phone icon + app name
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        header.addView(ImageView(this).apply {
            setImageDrawable(RearIconDrawable(RearIconKind.PHONE, theme.accent, dp(16)))
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                marginEnd = dp(6)
            }
        })
        header.addView(
            dpText(
                "ЗВОНОК · ${call.appName.uppercase(ruLocale)}",
                9.5f,
                theme.accent,
                singleLine = true
            )
        )
        card.addView(header)

        // Caller name / phone number
        card.addView(TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            text = call.caller
            setTextColor(theme.textPrimary)
            setPadding(0, dp(2), 0, dp(3))
        })

        // Status subtitle (number / "Входящий вызов")
        if (call.statusText.isNotEmpty() && !call.statusText.equals(call.caller, ignoreCase = true)) {
            card.addView(dpText(call.statusText, 10f, theme.textSecondary, singleLine = true).apply {
                setPadding(0, 0, 0, dp(10))
            })
        } else {
            card.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(1, dp(8))
            })
        }

        // Action buttons: Decline (red) & Answer (green/accent)
        val declineAct = call.actions.firstOrNull { it.isDecline }
        val answerAct = call.actions.firstOrNull { it.isAnswer }
        val displayActions = when {
            declineAct != null && answerAct != null -> listOf(declineAct, answerAct)
            declineAct != null -> listOf(declineAct)
            answerAct != null -> listOf(answerAct)
            else -> call.actions.take(2)
        }

        if (displayActions.isNotEmpty()) {
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            displayActions.forEachIndexed { idx, act ->
                val strokeColor = when {
                    act.isDecline -> theme.danger
                    act.isAnswer -> theme.accent
                    else -> theme.border
                }
                val textColor = when {
                    act.isDecline -> theme.danger
                    act.isAnswer -> theme.accent
                    else -> theme.textPrimary
                }
                val btn = TextView(this).apply {
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
                    includeFontPadding = false
                    maxLines = 1
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    text = act.label
                    gravity = Gravity.CENTER
                    isFocusable = true
                    isClickable = true
                    background = GradientDrawable().apply {
                        setColor(theme.pressed)
                        setStroke((1.5f * density).toInt().coerceAtLeast(1), strokeColor)
                        cornerRadius = 5 * density
                    }
                    setTextColor(textColor)
                    layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                        if (idx < displayActions.lastIndex) marginEnd = dp(6)
                    }
                    setOnClickListener {
                        RearNotificationListener.triggerCallAction(this@RearActivity, act.index)
                    }
                }
                btnRow.addView(btn)
            }
            card.addView(btnRow)
        }

        contentBox.addView(card)
    }

    private fun renderTabBar() {
        tabRow.removeAllViews()
        val density = resources.displayMetrics.density
        val tabs = RearTab.entries
        tabs.forEachIndexed { idx, tab ->
            val selected = tab == activeTab
            val iconKind = when (tab) {
                RearTab.OVERVIEW -> RearIconKind.OVERVIEW
                RearTab.MUSIC -> RearIconKind.MUSIC
                RearTab.NOTIFICATIONS -> RearIconKind.BELL
                RearTab.CALENDAR -> RearIconKind.CALENDAR
                RearTab.ALARMS -> RearIconKind.ALARM
            }
            val unread = if (tab == RearTab.NOTIFICATIONS) notifications.size else 0
            val iconColor = when {
                selected -> theme.accent
                unread > 0 -> theme.accent
                else -> theme.textSecondary
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                contentDescription = tab.shortLabel
                background = if (selected) {
                    GradientDrawable().apply {
                        setColor(theme.pressed)
                        setStroke((1.5f * density).toInt().coerceAtLeast(1), theme.accent)
                        cornerRadius = 5 * density
                    }
                } else {
                    ThemeManager.chipDrawable(theme, density)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(28), 1f).apply {
                    if (idx < tabs.lastIndex) marginEnd = dp(3)
                }
                setOnClickListener { switchTab(tab) }
            }
            val iv = ImageView(this).apply {
                setImageDrawable(RearIconDrawable(iconKind, iconColor, dp(15)))
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15))
            }
            chip.addView(iv)
            if (unread > 0) {
                val badgeText = if (unread > 9) "9+" else unread.toString()
                chip.addView(dpText(badgeText, 8.5f, theme.accent, singleLine = true).apply {
                    setPadding(dp(2), 0, 0, 0)
                })
            }
            tabRow.addView(chip)
        }
    }

    // -------------------------------------------------------------------------
    // TAB 1: ОБЗ (Clock + Compact Now Playing + Next Alarm + Upcoming Events)
    // -------------------------------------------------------------------------
    private fun renderOverview() {
        val now = Date()
        val nowMs = now.time
        val density = resources.displayMetrics.density

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, 0, 0, dp(5))
        }
        val clockTv = dpText(timeFmt.format(now), 25f, theme.textPrimary, singleLine = true)
        val dateTv = dpText(dateFmt.format(now).lowercase(ruLocale), 10.5f, theme.accent, singleLine = true).apply {
            setPadding(dp(8), 0, 0, dp(2))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(clockTv)
        headerRow.addView(dateTv)
        contentBox.addView(headerRow)

        // Compact Now Playing strip (never crushes track title: 2 crisp vector icons on right)
        nowPlaying?.let { np ->
            val musicMini = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(7), dp(5), dp(5), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(4)
                }
            }
            val trackCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { switchTab(RearTab.MUSIC) }
            }
            trackCol.addView(dpText(
                np.title,
                10.5f,
                theme.textPrimary,
                singleLine = true
            ))
            val sub = if (np.artist.isNotEmpty()) np.artist else np.sourceName
            trackCol.addView(dpText(
                sub,
                9f,
                if (np.isPlaying) theme.accent else theme.textMuted,
                singleLine = true
            ))
            musicMini.addView(trackCol)

            musicMini.addView(miniMediaIconBtn(
                if (np.isPlaying) MediaIconKind.PAUSE else MediaIconKind.PLAY,
                highlight = np.isPlaying
            ) {
                MediaControllerHelper.playPause(this)
                mainHandler.postDelayed({ refreshMediaStateAndRender() }, 250L)
            })
            musicMini.addView(miniMediaIconBtn(MediaIconKind.NEXT, highlight = false) {
                MediaControllerHelper.next(this)
                mainHandler.postDelayed({ refreshMediaStateAndRender() }, 250L)
            })
            contentBox.addView(musicMini)
        }

        // Latest notification strip on Overview (when unread notifications exist)
        notifications.firstOrNull()?.let { topNotif ->
            val hideText = prefs.isNotifHideText()
            val notifCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(8), dp(5), dp(8), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(4)
                }
                setOnClickListener { switchTab(RearTab.NOTIFICATIONS) }
            }
            notifCard.addView(ImageView(this).apply {
                setImageDrawable(RearIconDrawable(RearIconKind.BELL, theme.accent, dp(14)))
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                    marginEnd = dp(6)
                }
            })
            val notifCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val headline = if (topNotif.title.equals(topNotif.appName, ignoreCase = true)) {
                topNotif.title
            } else {
                "${topNotif.appName} · ${topNotif.title}"
            }
            notifCol.addView(dpText(headline, 10f, theme.textPrimary, singleLine = true))
            val subLine = when {
                hideText -> "Новое уведомление"
                topNotif.text.isNotEmpty() -> topNotif.text
                else -> timeFmt.format(Date(topNotif.postTime))
            }
            notifCol.addView(dpText(subLine, 9f, theme.textSecondary, singleLine = true))
            notifCard.addView(notifCol)
            if (notifications.size > 1) {
                notifCard.addView(dpText("+${notifications.size - 1}", 9.5f, theme.accent, singleLine = true).apply {
                    setPadding(dp(6), 0, 0, 0)
                })
            }
            contentBox.addView(notifCard)
        }

        // Compact 1-line Next Alarm Card
        val alarmCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }
            setOnClickListener { switchTab(RearTab.ALARMS) }
        }
        val nextAlarm = alarms.firstOrNull() ?: AlarmReader.readNextAlarm(this)
        val alarmIcon = ImageView(this).apply {
            setImageDrawable(
                RearIconDrawable(
                    RearIconKind.ALARM,
                    if (nextAlarm != null) theme.accent else theme.textMuted,
                    dp(14)
                )
            )
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(6)
            }
        }
        alarmCard.addView(alarmIcon)
        if (nextAlarm != null) {
            val hm = AlarmReader.formatAlarmTime(nextAlarm.triggerMillis, ruLocale)
            val day = AlarmReader.formatAlarmDay(nextAlarm.triggerMillis, nowMs, ruLocale)
            val cd = AlarmReader.formatCountdown(nextAlarm.triggerMillis, nowMs)
            alarmCard.addView(dpText("$hm · $day", 11f, theme.textPrimary, singleLine = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            alarmCard.addView(dpText(cd, 9.5f, theme.accent, singleLine = true))
        } else {
            alarmCard.addView(dpText("Нет активных", 10f, theme.textMuted, singleLine = true))
        }
        contentBox.addView(alarmCard)

        // Compact Calendar Upcoming Card (crisp icon + upcoming events)
        val calCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(8), dp(6), dp(8), dp(6))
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
        calCard.addView(ImageView(this).apply {
            setImageDrawable(
                RearIconDrawable(
                    RearIconKind.CALENDAR,
                    if (upcomingEvents.isNotEmpty()) theme.accent else theme.textMuted,
                    dp(14)
                )
            )
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(6)
            }
        })
        val calCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        when {
            !CalendarReader.hasPermission(this) -> {
                calCol.addView(dpText("Выдать доступ к календарю", 10f, theme.warn, singleLine = true))
            }
            upcomingEvents.isEmpty() -> {
                calCol.addView(dpText("Ближайших событий нет", 10f, theme.textSecondary, singleLine = true))
            }
            else -> {
                val maxEv = if (nowPlaying != null) 2 else 3
                upcomingEvents.take(maxEv).forEach { ev ->
                    val timeLbl = CalendarReader.formatEventTimeLabel(ev, nowMs, ruLocale)
                    calCol.addView(
                        dpText("$timeLbl · ${ev.title}", 10f, theme.textPrimary, singleLine = true).apply {
                            setPadding(0, dp(1), 0, dp(1))
                        }
                    )
                }
            }
        }
        calCard.addView(calCol)
        contentBox.addView(calCard)
    }

    // -------------------------------------------------------------------------
    // TAB 2: МУЗ (1-screen fit: Art + Meta + Progress + Vector Controls + Volume)
    // -------------------------------------------------------------------------
    private fun renderMusic() {
        val density = resources.displayMetrics.density
        val hasAccess = MediaControllerHelper.hasNotificationAccess(this)
        val np = nowPlaying

        // Track info card
        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(7), dp(6), dp(7), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(5)
            }
        }

        if (np?.albumArt != null) {
            val artView = ImageView(this).apply {
                setImageBitmap(np.albumArt)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    cornerRadius = 4 * density
                    setStroke((1 * density).toInt().coerceAtLeast(1), theme.border)
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                    marginEnd = dp(8)
                }
            }
            infoCard.addView(artView)
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        if (np != null) {
            val statusStr = if (np.isPlaying) "ИГРАЕТ" else "ПАУЗА"
            textCol.addView(dpText(
                "${np.sourceName.uppercase(ruLocale)} · $statusStr",
                8.5f,
                if (np.isPlaying) theme.accent else theme.textMuted,
                singleLine = true
            ))
            textCol.addView(TextView(this).apply {
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                text = np.title
                setTextColor(theme.textPrimary)
                setPadding(0, dp(2), 0, dp(1))
            })
            if (np.artist.isNotEmpty()) {
                textCol.addView(dpText(np.artist, 10f, theme.textSecondary, singleLine = true))
            }
        } else if (!hasAccess) {
            textCol.addView(dpText("НЕТ ДОСТУПА К ПЛЕЕРУ", 9.5f, theme.warn, singleLine = true))
            textCol.addView(dpText("Выдайте доступ к уведомлениям в NEITL Rear", 9f, theme.textSecondary))
        } else {
            textCol.addView(dpText("ПЛЕЕР НЕ АКТИВЕН", 10.5f, theme.textSecondary, singleLine = true))
            textCol.addView(dpText("Запустите трек или нажмите Play", 9f, theme.textMuted, singleLine = true))
        }
        infoCard.addView(textCol)
        contentBox.addView(infoCard)

        // Progress bar + time (updated in-place without rebuilding views)
        if (np != null && np.durationMs > 0L) {
            val pct = ((np.positionMs * 1000L) / np.durationMs).toInt().coerceIn(0, 1000)
            val barTrack = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = 2 * density
                    setColor(theme.border)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(3)
                ).apply {
                    bottomMargin = dp(2)
                }
            }
            val fillView = View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 2 * density
                    setColor(theme.accent)
                }
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    pct.toFloat().coerceAtLeast(1f)
                )
            }
            val restView = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (1000 - pct).toFloat().coerceAtLeast(1f)
                )
            }
            barTrack.addView(fillView)
            barTrack.addView(restView)
            progressFillView = fillView
            progressRestView = restView
            contentBox.addView(barTrack)

            val timeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(5)
                }
            }
            val posTv = dpText(MediaControllerHelper.formatDuration(np.positionMs), 9f, theme.textMuted).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val durTv = dpText(MediaControllerHelper.formatDuration(np.durationMs), 9f, theme.textMuted)
            posTimeTv = posTv
            durTimeTv = durTv
            timeRow.addView(posTv)
            timeRow.addView(durTv)
            contentBox.addView(timeRow)
        }

        // Crisp vector transport controls: Prev / Play-Pause / Next
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(5)
            }
        }
        ctrlRow.addView(mediaVectorBtn(MediaIconKind.PREV, highlight = false, endMargin = true) {
            MediaControllerHelper.previous(this)
            mainHandler.postDelayed({ refreshMediaStateAndRender() }, 250L)
        })
        ctrlRow.addView(mediaVectorBtn(
            if (np?.isPlaying == true) MediaIconKind.PAUSE else MediaIconKind.PLAY,
            highlight = true,
            endMargin = true
        ) {
            MediaControllerHelper.playPause(this)
            mainHandler.postDelayed({ refreshMediaStateAndRender() }, 250L)
        })
        ctrlRow.addView(mediaVectorBtn(MediaIconKind.NEXT, highlight = false, endMargin = false) {
            MediaControllerHelper.next(this)
            mainHandler.postDelayed({ refreshMediaStateAndRender() }, 250L)
        })
        contentBox.addView(ctrlRow)

        // Volume row: [-]  [icon] XX%  [+]
        val volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val volCenter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        volCenter.addView(ImageView(this).apply {
            setImageDrawable(RearIconDrawable(RearIconKind.VOLUME, theme.textSecondary, dp(14)))
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(5)
            }
        })
        val volLabel = dpText("${volumePercent}%", 10.5f, theme.textSecondary, singleLine = true)
        volCenter.addView(volLabel)

        volRow.addView(TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            includeFontPadding = false
            text = "−"
            gravity = Gravity.CENTER
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setTextColor(theme.textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(30))
            setOnClickListener {
                volumePercent = MediaControllerHelper.adjustVolume(this@RearActivity, -1)
                volLabel.text = "${volumePercent}%"
            }
        })
        volRow.addView(volCenter)
        volRow.addView(TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            includeFontPadding = false
            text = "+"
            gravity = Gravity.CENTER
            isFocusable = true
            background = ThemeManager.chipDrawable(theme, density)
            setTextColor(theme.textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(30))
            setOnClickListener {
                volumePercent = MediaControllerHelper.adjustVolume(this@RearActivity, +1)
                volLabel.text = "${volumePercent}%"
            }
        })
        contentBox.addView(volRow)

        if (!hasAccess) {
            contentBox.addView(smallButton("[ Доступ к уведомлениям ]") {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Throwable) {
                }
            })
        }
    }

    private fun mediaVectorBtn(
        kind: MediaIconKind,
        highlight: Boolean,
        endMargin: Boolean,
        onClick: () -> Unit
    ): FrameLayout {
        val density = resources.displayMetrics.density
        val iconColor = if (highlight) theme.accent else theme.textPrimary
        val box = FrameLayout(this).apply {
            isFocusable = true
            isClickable = true
            background = if (highlight) {
                GradientDrawable().apply {
                    setColor(theme.pressed)
                    setStroke((1.5f * density).toInt().coerceAtLeast(1), theme.accent)
                    cornerRadius = 4 * density
                }
            } else {
                ThemeManager.chipDrawable(theme, density)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (endMargin) marginEnd = dp(5)
            }
            setOnClickListener { onClick() }
        }
        val iv = ImageView(this).apply {
            setImageDrawable(MediaIconDrawable(kind, iconColor, dp(22)))
            layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
        }
        box.addView(iv)
        return box
    }

    private fun miniMediaIconBtn(
        kind: MediaIconKind,
        highlight: Boolean,
        onClick: () -> Unit
    ): FrameLayout {
        val density = resources.displayMetrics.density
        val iconColor = if (highlight) theme.accent else theme.textPrimary
        val box = FrameLayout(this).apply {
            isFocusable = true
            isClickable = true
            background = ThemeManager.chipDrawable(theme, density)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }
        val iv = ImageView(this).apply {
            setImageDrawable(MediaIconDrawable(kind, iconColor, dp(16)))
            layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER)
        }
        box.addView(iv)
        return box
    }

    // -------------------------------------------------------------------------
    // TAB 3: УВЕД (Filtered Real-Time Notifications + Dismiss / Clear All)
    // -------------------------------------------------------------------------
    private fun renderNotifications() {
        val density = resources.displayMetrics.density
        val hasAccess = MediaControllerHelper.hasNotificationAccess(this)
        if (!hasAccess) {
            contentBox.addView(dpText("Нет доступа к уведомлениям", 10.5f, theme.warn))
            contentBox.addView(dpText("Выдайте доступ в приложении NEITL Rear", 9.5f, theme.textSecondary).apply {
                setPadding(0, dp(2), 0, dp(4))
            })
            contentBox.addView(smallButton("[ Доступ к уведомлениям ]") {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Throwable) {
                }
            })
            return
        }

        val hideText = prefs.isNotifHideText()
        if (notifications.isEmpty()) {
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }
            emptyBox.addView(dpText("Новых уведомлений нет", 11f, theme.textSecondary))
            val filterHint = if (prefs.isNotifOnlySelected()) {
                "Фильтр: выбрано ${prefs.getNotifAllowedPackages().size} прил."
            } else {
                "Приходят от всех приложений"
            }
            emptyBox.addView(dpText(filterHint, 9f, theme.textMuted).apply {
                setPadding(0, dp(3), 0, 0)
            })
            contentBox.addView(emptyBox)
            return
        }

        // Header bar: count + Clear All button
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        topBar.addView(dpText("Уведомлений: ${notifications.size}", 9.5f, theme.textMuted, singleLine = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(navChip("Очистить") {
            RearNotificationListener.requestClearAll(this)
            notifications = emptyList()
            renderUI()
        })
        contentBox.addView(topBar)

        notifications.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(7), dp(5), dp(5), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(4)
                }
            }
            val bodyCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val metaTime = if (item.postTime > 0L) " · ${timeFmt.format(Date(item.postTime))}" else ""
            bodyCol.addView(dpText("${item.appName}$metaTime", 8.5f, theme.accent, singleLine = true))
            if (!item.title.equals(item.appName, ignoreCase = true) || hideText) {
                bodyCol.addView(dpText(item.title, 10.5f, theme.textPrimary, singleLine = true).apply {
                    setPadding(0, dp(1), 0, 0)
                })
            }
            if (!hideText && item.text.isNotEmpty()) {
                bodyCol.addView(TextView(this).apply {
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f)
                    includeFontPadding = false
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    text = item.text
                    setTextColor(theme.textSecondary)
                    setPadding(0, dp(1), 0, 0)
                })
            }
            card.addView(bodyCol)

            val dismissBtn = FrameLayout(this).apply {
                isFocusable = true
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    marginStart = dp(4)
                }
                setOnClickListener {
                    RearNotificationListener.requestDismiss(this@RearActivity, item.key)
                    notifications = notifications.filterNot { it.key == item.key }
                    renderUI()
                }
            }
            dismissBtn.addView(ImageView(this).apply {
                setImageDrawable(RearIconDrawable(RearIconKind.CLOSE, theme.textMuted, dp(13)))
                layoutParams = FrameLayout.LayoutParams(dp(13), dp(13), Gravity.CENTER)
            })
            card.addView(dismissBtn)
            contentBox.addView(card)
        }
    }

    // -------------------------------------------------------------------------
    // TAB 3: КАЛ (Full 5-6 week grid + selected day info fit on 1 screen without scroll)
    // -------------------------------------------------------------------------
    private fun renderCalendar() {
        if (!CalendarReader.hasPermission(this)) {
            contentBox.addView(dpText("Требуется доступ READ_CALENDAR", 10.5f, theme.warn))
            contentBox.addView(smallButton("[ Разрешить календарь ]") { requestCalendarPerm() })
            return
        }

        val density = resources.displayMetrics.density
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(2))
        }
        val btnPrev = navChip("‹") { shiftMonth(-1) }
        val titleTv = dpText("${monthShortNames[viewMonth]} $viewYear", 10f, theme.textPrimary, singleLine = true).apply {
            gravity = Gravity.CENTER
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
        }
        weekDaysShort.forEachIndexed { idx, dName ->
            dowRow.addView(dpText(dName, 8f, if (idx >= 5) theme.warn else theme.textMuted, singleLine = true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(11), 1f)
            })
        }
        contentBox.addView(dowRow)

        // Adaptive compact row height so both 5-week and 6-week months + day info fit with zero scrolling
        val todayCal = Calendar.getInstance()
        val isCurrentMonth = todayCal.get(Calendar.YEAR) == viewYear &&
            todayCal.get(Calendar.MONTH) == viewMonth
        val todayDay = todayCal.get(Calendar.DAY_OF_MONTH)

        val markedDays = CalendarReader.eventDaysInMonth(monthEvents, viewYear, viewMonth)
        val cells = CalendarReader.buildMonthGrid(viewYear, viewMonth)
        val weekCount = (cells.size / 7).coerceAtLeast(1)
        val cellHeightDp = if (weekCount >= 6) 14 else 16

        for (rowStart in cells.indices step 7) {
            val weekRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (col in 0 until 7) {
                val day = cells.getOrNull(rowStart + col)
                val cellView = TextView(this).apply {
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9f)
                    includeFontPadding = false
                    maxLines = 1
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, dp(cellHeightDp), 1f).apply {
                        setMargins(dp(1), 0, dp(1), 0)
                    }
                    if (day != null) {
                        val hasEv = day in markedDays
                        val isToday = isCurrentMonth && day == todayDay
                        val isSel = day == selectedDay
                        text = if (hasEv) "$day·" else day.toString()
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

        // Compact selected day events bar (fits visibly below grid without scrolling)
        val dayEvents = CalendarReader.eventsForDay(monthEvents, viewYear, viewMonth, selectedDay)
        val dayPrefix = "${selectedDay.toString().padStart(2, '0')}.${(viewMonth + 1).toString().padStart(2, '0')}"
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeManager.chipDrawable(theme, density)
            setPadding(dp(6), dp(3), dp(6), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        }
        if (dayEvents.isEmpty()) {
            listBox.addView(dpText("$dayPrefix · Событий нет", 9f, theme.textSecondary, singleLine = true))
        } else {
            dayEvents.forEachIndexed { idx, ev ->
                val hm = if (ev.allDay) "Весь день" else timeFmt.format(Date(ev.beginMillis))
                val line = if (idx == 0) "$dayPrefix · $hm ${ev.title}" else "$hm · ${ev.title}"
                listBox.addView(dpText(line, 9f, theme.textPrimary, singleLine = true))
            }
        }
        contentBox.addView(listBox)
    }

    // -------------------------------------------------------------------------
    // TAB 4: БУД (Next Alarm + Upcoming Queue)
    // -------------------------------------------------------------------------
    private fun renderAlarms() {
        val nowMs = System.currentTimeMillis()
        val density = resources.displayMetrics.density
        val all = if (alarms.isNotEmpty()) alarms else listOfNotNull(AlarmReader.readNextAlarm(this))

        if (all.isEmpty()) {
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }
            emptyBox.addView(dpText("Активных будильников нет", 11.5f, theme.textSecondary))
            emptyBox.addView(dpText("Включите будильник в Часах или NEITL Clock", 9.5f, theme.textMuted).apply {
                setPadding(0, dp(3), 0, 0)
            })
            contentBox.addView(emptyBox)
        } else {
            val primary = all.first()
            val hero = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ThemeManager.chipDrawable(theme, density)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(5)
                }
            }
            hero.addView(dpText("БЛИЖАЙШИЙ БУДИЛЬНИК", 8.5f, theme.textMuted))
            hero.addView(dpText(AlarmReader.formatAlarmTime(primary.triggerMillis, ruLocale), 24f, theme.textPrimary).apply {
                setPadding(0, dp(2), 0, dp(2))
            })
            val dayStr = AlarmReader.formatAlarmDay(primary.triggerMillis, nowMs, ruLocale)
            val cdStr = AlarmReader.formatCountdown(primary.triggerMillis, nowMs)
            hero.addView(dpText("$dayStr · $cdStr", 10.5f, theme.accent, singleLine = true))
            hero.addView(dpText(AlarmReader.friendlySourceName(primary.sourcePackage), 9f, theme.textSecondary, singleLine = true))
            contentBox.addView(hero)

            if (all.size > 1) {
                contentBox.addView(dpText("СЛЕДУЮЩИЕ В ОЧЕРЕДИ", 8.5f, theme.textMuted).apply {
                    setPadding(0, dp(2), 0, dp(3))
                })
                all.drop(1).take(5).forEach { entry ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = ThemeManager.chipDrawable(theme, density)
                        setPadding(dp(8), dp(5), dp(8), dp(5))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(3)
                        }
                    }
                    val hm = AlarmReader.formatAlarmTime(entry.triggerMillis, ruLocale)
                    val d = AlarmReader.formatAlarmDay(entry.triggerMillis, nowMs, ruLocale)
                    val cd = AlarmReader.formatCountdown(entry.triggerMillis, nowMs)
                    row.addView(dpText("$hm ($d)", 10.5f, theme.textPrimary, singleLine = true).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(dpText(cd, 9.5f, theme.textSecondary, singleLine = true))
                    contentBox.addView(row)
                }
            }
        }

        if (!isSecondaryDisplay()) {
            contentBox.addView(smallButton("[ Открыть часы / будильники ]") {
                AlarmReader.openSystemAlarms(this)
            })
        }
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
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f)
        includeFontPadding = false
        maxLines = 1
        text = label
        gravity = Gravity.CENTER
        minWidth = dp(26)
        isFocusable = true
        setPadding(dp(6), 0, dp(6), 0)
        background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
        setTextColor(theme.textPrimary)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(19)
        ).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        setOnClickListener { onClick() }
    }

    private fun smallButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f)
        includeFontPadding = false
        text = label
        gravity = Gravity.CENTER
        isFocusable = true
        setPadding(dp(8), dp(6), dp(8), dp(6))
        background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
        setTextColor(theme.textPrimary)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(32)
        ).apply {
            topMargin = dp(5)
        }
        setOnClickListener { onClick() }
    }

    private fun dpText(
        value: String,
        sizeDp: Float,
        color: Int,
        singleLine: Boolean = false
    ): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp)
        includeFontPadding = false
        text = value
        setTextColor(color)
        if (singleLine) {
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_CALENDAR = 2001
        const val ACTION_SYNC_PREFS = "com.neitl.rear.ACTION_SYNC_PREFS"
        const val EXTRA_OFF_L = "off_l"
        const val EXTRA_OFF_T = "off_t"
        const val EXTRA_OFF_R = "off_r"
        const val EXTRA_OFF_B = "off_b"

        /**
         * Safe linear inset from a circular display corner of radius [radiusPx]:
         * r * (1 - cos(45°)) ≈ 0.2929 * r, keeping content cleanly inside curved glass.
         */
        internal fun computeCornerInsetPx(radiusPx: Int): Int {
            if (radiusPx <= 0) return 0
            return ceil(radiusPx * 0.2929).toInt()
        }
    }
}
