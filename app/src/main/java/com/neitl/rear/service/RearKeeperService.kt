package com.neitl.rear.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.neitl.rear.R
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.display.PanelLocation
import com.neitl.rear.display.RearDisplayHelper
import com.neitl.rear.ui.MainActivity
import com.neitl.rear.ui.RearActivity
import rikka.shizuku.ShizukuProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Keeps NEITL Rear placed and on top of Display 1 on Xiaomi 17 Pro (HyperOS 3).
 *
 * Important HyperOS 3 quirk: DisplayManager.getDisplay(1).state often reports STATE_OFF even
 * while Display 1 is visibly lit (committedState=ON) or transitioning during lock/double-tap.
 * Therefore we NEVER gate placement on Display.getState(); instead we keep RearActivity
 * silently placed on Display 1 and verify real composition via `dumpsys SurfaceFlinger`
 * and `am stack list`.
 */
class RearKeeperService : Service() {

    private lateinit var prefs: RearPrefs
    private var displayManager: DisplayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val logTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var rearDisplayId: Int = 1
    private var lastLaunchElapsedMs: Long = 0L
    @Volatile
    private var rearActivityResumed: Boolean = false
    private var receiversRegistered: Boolean = false

    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (!prefs.isAutoKeepOnRear()) return
            verifyAndKeepOnRear(reason = "keepalive")
            mainHandler.postDelayed(this, KEEPALIVE_INTERVAL_MS)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            refreshRearDisplayId()
        }

        override fun onDisplayRemoved(displayId: Int) {
            refreshRearDisplayId()
        }

        override fun onDisplayChanged(displayId: Int) {
            if (displayId != rearDisplayId) return
            if (!prefs.isAutoKeepOnRear()) return
            if (!rearActivityResumed) {
                triggerReclaimBurst(reason = "display_chg")
            }
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Front screen locked: place/reclaim immediately without gating on Display.getState()
                    triggerReclaimBurst(reason = "screen_off")
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    if (prefs.isAutoKeepOnRear()) {
                        verifyAndKeepOnRear(reason = "front_wake")
                    }
                }
                ACTION_REAR_VISIBILITY -> {
                    val visible = intent.getBooleanExtra(EXTRA_VISIBLE, false)
                    rearActivityResumed = visible
                    if (!visible && prefs.isAutoKeepOnRear()) {
                        mainHandler.postDelayed({
                            if (!rearActivityResumed && prefs.isAutoKeepOnRear()) {
                                verifyAndKeepOnRear(reason = "reclaim")
                            }
                        }, 320L)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            ShizukuProvider.enableMultiProcessSupport(true)
        } catch (_: Throwable) {
        }
        isRunning = true
        prefs = RearPrefs(this)
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        refreshRearDisplayId()

        ensureChannel()
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        displayManager?.registerDisplayListener(displayListener, mainHandler)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(ACTION_REAR_VISIBILITY)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiversRegistered = true

        recordLog("служба запущена (display=$rearDisplayId)")
        if (prefs.isAutoKeepOnRear()) {
            // Proactively place RearActivity silently on Display 1 so double-tap & lock show it immediately
            launchRearNow(reason = "start", forceWake = false, ignoreCooldown = true)
            scheduleKeepAlive()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.setAutoKeepOnRear(false)
            recordLog("остановлено пользователем")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SHOW_NOW) {
            launchRearNow(reason = "manual", forceWake = true, ignoreCooldown = true)
        } else if (intent?.action == ACTION_WAKE_FOR_NOTIF) {
            launchRearNow(reason = "notif_wake", forceWake = true, ignoreCooldown = false)
        } else if (intent?.action == ACTION_WAKE_FOR_CALL) {
            launchRearNow(
                reason = "call_wake",
                forceWake = true,
                ignoreCooldown = true,
                allowDuringCall = true
            )
        }
        if (prefs.isAutoKeepOnRear()) {
            scheduleKeepAlive()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        try {
            displayManager?.unregisterDisplayListener(displayListener)
        } catch (_: Throwable) {
        }
        if (receiversRegistered) {
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: Throwable) {
            }
            receiversRegistered = false
        }
        bgExecutor.shutdownNow()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun refreshRearDisplayId() {
        val rear = RearDisplayHelper.pickRearDisplay(RearDisplayHelper.listDisplays(this))
        if (rear != null) {
            rearDisplayId = rear.displayId
        }
    }

    private fun isInPhoneCall(): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val mode = am.mode
            mode == AudioManager.MODE_RINGTONE ||
                mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION
        } catch (_: Throwable) {
            false
        }
    }

    private fun scheduleKeepAlive() {
        mainHandler.removeCallbacks(keepAliveRunnable)
        if (prefs.isAutoKeepOnRear()) {
            mainHandler.postDelayed(keepAliveRunnable, KEEPALIVE_INTERVAL_MS)
        }
    }

    private fun triggerReclaimBurst(reason: String) {
        if (!prefs.isAutoKeepOnRear()) return
        // Multi-step burst beats HyperOS SubScreenLauncher racing onto Display 1 after lock/wakeup
        val delays = longArrayOf(140L, 700L, 1550L)
        delays.forEach { d ->
            mainHandler.postDelayed({
                if (!prefs.isAutoKeepOnRear()) return@postDelayed
                verifyAndKeepOnRear(reason = reason)
            }, d)
        }
        scheduleKeepAlive()
    }

    /**
     * Checks real panel placement via SurfaceFlinger + `am stack list` and re-places silently
     * whenever the panel is missing, stranded on MAIN (Display 0), or displaced by stock screensaver.
     */
    private fun verifyAndKeepOnRear(reason: String) {
        if (!prefs.isAutoKeepOnRear()) return
        if (isInPhoneCall()) return
        if (!RearDisplayHelper.hasShizukuPermission()) {
            recordLog("$reason: нет прав Shizuku")
            return
        }
        if (bgExecutor.isShutdown) return

        val targetId = rearDisplayId
        val comp = "$packageName/${RearActivity::class.java.name}"
        bgExecutor.execute {
            if (RearDisplayHelper.isCameraForegroundViaShizuku()) return@execute

            val where = RearDisplayHelper.detectPanelWhereViaShizuku(targetId, comp)
            val needsPlacement = when (where) {
                PanelLocation.REAR -> false
                PanelLocation.MAIN, PanelLocation.DISPLACED -> true
                PanelLocation.NOWHERE -> {
                    // Display 1 may be dark/inactive; check if our task still exists on Display 1
                    val loc = RearDisplayHelper.findTaskLocationViaShizuku(comp)
                    loc == null || loc.displayId != targetId
                }
            }
            if (!needsPlacement) return@execute

            val now = SystemClock.elapsedRealtime()
            if ((now - lastLaunchElapsedMs) < LAUNCH_COOLDOWN_MS) return@execute
            lastLaunchElapsedMs = now

            val res = RearDisplayHelper.launchOnDisplayViaShizuku(
                displayId = targetId,
                component = comp,
                wakeDisplay = false,
                noAnimation = true
            )
            res.fold(
                onSuccess = { msg -> recordLog("$reason[$where] -> $msg") },
                onFailure = { err -> recordLog("$reason[$where] -> ошибка: ${err.message}") }
            )
        }
    }

    private fun launchRearNow(
        reason: String,
        forceWake: Boolean,
        ignoreCooldown: Boolean = false,
        allowDuringCall: Boolean = false
    ) {
        if (!prefs.isAutoKeepOnRear() && !forceWake) return
        if (!allowDuringCall && isInPhoneCall()) return
        val now = SystemClock.elapsedRealtime()
        if (!ignoreCooldown && (now - lastLaunchElapsedMs) < LAUNCH_COOLDOWN_MS) return
        lastLaunchElapsedMs = now

        if (!RearDisplayHelper.hasShizukuPermission()) {
            recordLog("$reason: нет прав Shizuku")
            return
        }
        if (bgExecutor.isShutdown) return
        val targetId = rearDisplayId
        val comp = "$packageName/${RearActivity::class.java.name}"
        bgExecutor.execute {
            if (!forceWake && RearDisplayHelper.isCameraForegroundViaShizuku()) {
                return@execute
            }
            val res = RearDisplayHelper.launchOnDisplayViaShizuku(
                displayId = targetId,
                component = comp,
                wakeDisplay = forceWake,
                noAnimation = true
            )
            res.fold(
                onSuccess = { msg -> recordLog("$reason -> $msg") },
                onFailure = { err -> recordLog("$reason -> ошибка: ${err.message}") }
            )
        }
    }

    private fun recordLog(msg: String) {
        val ts = logTimeFmt.format(Date())
        prefs.setLastKeeperLog("$ts · $msg")
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Задний экран NEITL Rear",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Автоматически удерживает NEITL Rear на 2-м экране при блокировке и двойном тапе"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RearKeeperService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("NEITL Rear активен")
            .setContentText("Удерживает панель на 2-м экране при блокировке и тапе")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(null, "Остановить", stopIntent).build()
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "neitl_rear_keeper"
        private const val NOTIF_ID = 701
        private const val LAUNCH_COOLDOWN_MS = 450L
        private const val KEEPALIVE_INTERVAL_MS = 5000L

        const val ACTION_SHOW_NOW = "com.neitl.rear.ACTION_SHOW_NOW"
        const val ACTION_WAKE_FOR_NOTIF = "com.neitl.rear.ACTION_WAKE_FOR_NOTIF"
        const val ACTION_WAKE_FOR_CALL = "com.neitl.rear.ACTION_WAKE_FOR_CALL"
        const val ACTION_STOP = "com.neitl.rear.ACTION_STOP"
        const val ACTION_REAR_VISIBILITY = "com.neitl.rear.ACTION_REAR_VISIBILITY"
        const val EXTRA_VISIBLE = "visible"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context, showNow: Boolean = false) {
            val i = Intent(context, RearKeeperService::class.java).apply {
                if (showNow) action = ACTION_SHOW_NOW
            }
            ContextCompat.startForegroundService(context, i)
        }

        fun wakeForNotification(context: Context) {
            val i = Intent(context, RearKeeperService::class.java).apply {
                action = ACTION_WAKE_FOR_NOTIF
            }
            ContextCompat.startForegroundService(context, i)
        }

        fun wakeForCall(context: Context) {
            val i = Intent(context, RearKeeperService::class.java).apply {
                action = ACTION_WAKE_FOR_CALL
            }
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RearKeeperService::class.java))
        }
    }
}
