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
import android.view.Display
import androidx.core.content.ContextCompat
import com.neitl.rear.R
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.display.RearDisplayHelper
import com.neitl.rear.ui.MainActivity
import com.neitl.rear.ui.RearActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Keeps NEITL Rear on top of the secondary rear display whenever the phone locks
 * or the rear screen wakes up (double-tap / flip), while keeping
 * com.xiaomi.subscreencenter intact so native double-tap wakeup keeps working.
 */
class RearKeeperService : Service() {

    private lateinit var prefs: RearPrefs
    private var displayManager: DisplayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val logTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var rearDisplayId: Int = 1
    private var lastRearState: Int = Display.STATE_UNKNOWN
    private var lastLaunchElapsedMs: Long = 0L
    @Volatile
    private var rearActivityResumed: Boolean = false
    private var receiversRegistered: Boolean = false

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!prefs.isAutoKeepOnRear()) return
            val state = currentRearDisplayState()
            if (isDisplayActiveState(state)) {
                if (!rearActivityResumed) {
                    launchRearNow(reason = "watchdog", forceWake = false)
                }
                mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
            }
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
            val state = currentRearDisplayState()
            val prev = lastRearState
            lastRearState = state

            if (!isDisplayActiveState(state)) {
                mainHandler.removeCallbacks(watchdogRunnable)
                rearActivityResumed = false
                return
            }

            // Rear display transitioned to ON / DOZE: run burst reclaim so we beat SubScreenLauncher
            if (!isDisplayActiveState(prev) || !rearActivityResumed) {
                triggerReclaimBurst(reason = "display_${state}")
            }
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Front screen just locked: HyperOS pushes SubScreenLauncher onto Display 1.
                    // Schedule a burst so NEITL Rear reclaims Display 1 as soon as it wakes.
                    triggerReclaimBurst(reason = "screen_off")
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    if (isDisplayActiveState(currentRearDisplayState()) && !rearActivityResumed) {
                        triggerReclaimBurst(reason = "screen_on")
                    }
                }
                ACTION_REAR_VISIBILITY -> {
                    val visible = intent.getBooleanExtra(EXTRA_VISIBLE, false)
                    rearActivityResumed = visible
                    if (!visible && isDisplayActiveState(currentRearDisplayState())) {
                        // SubScreenLauncher stole focus while rear screen is still lit: reclaim quickly
                        mainHandler.postDelayed({
                            if (!rearActivityResumed && isDisplayActiveState(currentRearDisplayState())) {
                                launchRearNow(reason = "reclaim", forceWake = false)
                            }
                        }, 280L)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        prefs = RearPrefs(this)
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        refreshRearDisplayId()
        lastRearState = currentRearDisplayState()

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
        if (isDisplayActiveState(lastRearState)) {
            triggerReclaimBurst(reason = "start")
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
            scheduleWatchdog()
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

    private fun currentRearDisplayState(): Int {
        val dm = displayManager ?: return Display.STATE_UNKNOWN
        val d = dm.getDisplay(rearDisplayId) ?: RearDisplayHelper.findRearDisplayObject(this, rearDisplayId)
        return d?.state ?: Display.STATE_UNKNOWN
    }

    private fun isDisplayActiveState(state: Int): Boolean {
        return state == Display.STATE_ON ||
            state == Display.STATE_DOZE ||
            state == Display.STATE_ON_SUSPEND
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

    private fun triggerReclaimBurst(reason: String) {
        if (!prefs.isAutoKeepOnRear()) return
        // 3-step burst beats HyperOS SubScreenLauncher racing onto Display 1 after lock/wakeup
        val delays = longArrayOf(120L, 650L, 1450L)
        delays.forEach { d ->
            mainHandler.postDelayed({
                if (!prefs.isAutoKeepOnRear() || rearActivityResumed) return@postDelayed
                if (isDisplayActiveState(currentRearDisplayState())) {
                    launchRearNow(reason = reason, forceWake = false)
                }
            }, d)
        }
        scheduleWatchdog()
    }

    private fun scheduleWatchdog() {
        mainHandler.removeCallbacks(watchdogRunnable)
        if (prefs.isAutoKeepOnRear() && isDisplayActiveState(currentRearDisplayState())) {
            mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
        }
    }

    private fun launchRearNow(
        reason: String,
        forceWake: Boolean,
        ignoreCooldown: Boolean = false
    ) {
        if (!prefs.isAutoKeepOnRear() && !forceWake) return
        if (isInPhoneCall()) return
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
                onSuccess = { recordLog("$reason -> OK (display=$targetId)") },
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
            description = "Автоматически показывает NEITL Rear при блокировке и пробуждении 2-го экрана"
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
            .setContentText("Автопоказ на 2-м экране при блокировке и пробуждении")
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
        private const val WATCHDOG_INTERVAL_MS = 2000L

        const val ACTION_SHOW_NOW = "com.neitl.rear.ACTION_SHOW_NOW"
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

        fun stop(context: Context) {
            context.stopService(Intent(context, RearKeeperService::class.java))
        }
    }
}
