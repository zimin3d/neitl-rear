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
import java.util.concurrent.Executors

/**
 * Keeps NEITL Rear appearing automatically on the secondary rear display whenever
 * the phone locks or the rear screen wakes up (double-tap / flip), while leaving
 * com.xiaomi.subscreencenter intact so native double-tap wakeup continues to work.
 */
class RearKeeperService : Service() {

    private lateinit var prefs: RearPrefs
    private var displayManager: DisplayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var rearDisplayId: Int = 1
    private var lastRearState: Int = Display.STATE_UNKNOWN
    private var lastLaunchElapsedMs: Long = 0L
    private var dismissedUntilRearOff: Boolean = false
    private var receiversRegistered: Boolean = false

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

            if (state == Display.STATE_OFF || state == Display.STATE_DOZE || state == Display.STATE_DOZE_SUSPEND) {
                dismissedUntilRearOff = false
                return
            }

            if (state == Display.STATE_ON && prev != Display.STATE_ON) {
                if (!dismissedUntilRearOff) {
                    scheduleRearLaunch(delayMs = 120L, forceWake = false)
                }
            }
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    dismissedUntilRearOff = false
                    // When the front screen locks, HyperOS brings stock subscreencenter up on display 1.
                    // Check shortly after lock; if rear display is ON, bring NEITL Rear on top.
                    mainHandler.postDelayed({
                        if (!dismissedUntilRearOff && currentRearDisplayState() == Display.STATE_ON) {
                            scheduleRearLaunch(delayMs = 0L, forceWake = false)
                        }
                    }, 350L)
                }
                ACTION_USER_DISMISSED -> {
                    dismissedUntilRearOff = true
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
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
            addAction(ACTION_USER_DISMISSED)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiversRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.setAutoKeepOnRear(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SHOW_NOW) {
            dismissedUntilRearOff = false
            scheduleRearLaunch(delayMs = 0L, forceWake = true)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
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

    private fun scheduleRearLaunch(delayMs: Long, forceWake: Boolean) {
        if (!prefs.isAutoKeepOnRear()) return
        if (isInPhoneCall()) return

        mainHandler.postDelayed({
            if (!prefs.isAutoKeepOnRear() || dismissedUntilRearOff || isInPhoneCall()) return@postDelayed
            val now = SystemClock.elapsedRealtime()
            if (!forceWake && (now - lastLaunchElapsedMs) < LAUNCH_COOLDOWN_MS) return@postDelayed
            lastLaunchElapsedMs = now

            if (!RearDisplayHelper.hasShizukuPermission()) return@postDelayed
            if (bgExecutor.isShutdown) return@postDelayed
            val targetId = rearDisplayId
            val comp = "$packageName/${RearActivity::class.java.name}"
            bgExecutor.execute {
                RearDisplayHelper.launchOnDisplayViaShizuku(
                    displayId = targetId,
                    component = comp,
                    wakeDisplay = forceWake,
                    noAnimation = true
                )
            }
        }, delayMs)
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
            description = "Автоматически показывает NEITL Rear при пробуждении 2-го экрана"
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
            .setContentText("Показывается на 2-м экране при пробуждении")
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
        private const val LAUNCH_COOLDOWN_MS = 750L

        const val ACTION_SHOW_NOW = "com.neitl.rear.ACTION_SHOW_NOW"
        const val ACTION_STOP = "com.neitl.rear.ACTION_STOP"
        const val ACTION_USER_DISMISSED = "com.neitl.rear.ACTION_USER_DISMISSED"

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
