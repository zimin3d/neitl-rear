package com.neitl.rear.service

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.provider.NotificationStore
import com.neitl.rear.provider.RearNotificationItem

/**
 * Listens to system notifications (enabling both MediaSessionManager access and
 * filtered rear-screen notification cards without root or Shizuku).
 */
class RearNotificationListener : NotificationListenerService() {

    private lateinit var prefs: RearPrefs
    private var receiverRegistered = false
    private var lastWakeElapsedMs = 0L

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_REFRESH_NOTIFICATIONS -> syncActiveNotifications()
                ACTION_DISMISS_NOTIFICATION -> {
                    val key = intent.getStringExtra(EXTRA_NOTIF_KEY) ?: return
                    try {
                        cancelNotification(key)
                    } catch (_: Throwable) {
                    }
                    syncActiveNotifications()
                }
                ACTION_CLEAR_ALL_NOTIFICATIONS -> {
                    val items = NotificationStore.load(this@RearNotificationListener)
                    items.forEach { item ->
                        try {
                            cancelNotification(item.key)
                        } catch (_: Throwable) {
                        }
                    }
                    syncActiveNotifications()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = RearPrefs(this)
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(ACTION_REFRESH_NOTIFICATIONS)
                addAction(ACTION_DISMISS_NOTIFICATION)
                addAction(ACTION_CLEAR_ALL_NOTIFICATIONS)
            }
            ContextCompat.registerReceiver(
                this,
                controlReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (receiverRegistered) {
            try {
                unregisterReceiver(controlReceiver)
            } catch (_: Throwable) {
            }
            receiverRegistered = false
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        syncActiveNotifications()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        syncActiveNotifications()
        if (sbn != null) {
            maybeWakeRearForNotification(sbn)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        syncActiveNotifications()
    }

    private fun syncActiveNotifications() {
        val raw = try {
            activeNotifications ?: emptyArray()
        } catch (_: Throwable) {
            return
        }
        val onlySelected = prefs.isNotifOnlySelected()
        val allowed = prefs.getNotifAllowedPackages()

        val filtered = raw
            .mapNotNull { sbn -> toRearItemOrNull(sbn, onlySelected, allowed) }
            .sortedByDescending { it.postTime }

        NotificationStore.save(this, filtered)
        try {
            sendBroadcast(
                Intent(ACTION_NOTIFICATIONS_UPDATED)
                    .setPackage(packageName)
            )
        } catch (_: Throwable) {
        }
    }

    private fun maybeWakeRearForNotification(sbn: StatusBarNotification) {
        if (!prefs.isNotifWakeRear() || !prefs.isAutoKeepOnRear()) return
        val onlySelected = prefs.isNotifOnlySelected()
        val allowed = prefs.getNotifAllowedPackages()
        if (toRearItemOrNull(sbn, onlySelected, allowed) == null) return

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        // Only wake the rear display when the front screen is off (phone locked / face down)
        if (pm?.isInteractive == true) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeElapsedMs < WAKE_COOLDOWN_MS) return
        lastWakeElapsedMs = now

        try {
            RearKeeperService.wakeForNotification(this)
        } catch (_: Throwable) {
        }
    }

    private fun toRearItemOrNull(
        sbn: StatusBarNotification,
        onlySelected: Boolean,
        allowed: Set<String>
    ): RearNotificationItem? {
        val n = sbn.notification ?: return null
        val extras = n.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val body = (bigText.ifEmpty {
            extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }).replace('\n', ' ').replace(Regex("\\s+"), " ").trim()

        val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val isOngoing = sbn.isOngoing || (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val template = extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        val isMediaStyle = template.contains("MediaStyle", ignoreCase = true) ||
            extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true

        val include = NotificationStore.shouldInclude(
            packageName = sbn.packageName,
            isOngoing = isOngoing,
            isGroupSummary = isGroupSummary,
            isMediaStyle = isMediaStyle,
            hasVisibleText = title.isNotEmpty() || body.isNotEmpty(),
            onlySelectedApps = onlySelected,
            allowedPackages = allowed
        )
        if (!include) return null

        val appName = resolveAppLabel(sbn.packageName)
        return RearNotificationItem(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            title = title.ifEmpty { appName },
            text = body,
            postTime = sbn.postTime
        )
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString().trim().takeUnless { it.isEmpty() }
                ?: pkg.substringAfterLast('.')
        } catch (_: Throwable) {
            pkg.substringAfterLast('.')
        }
    }

    companion object {
        private const val WAKE_COOLDOWN_MS = 3500L

        const val ACTION_NOTIFICATIONS_UPDATED = "com.neitl.rear.ACTION_NOTIFICATIONS_UPDATED"
        const val ACTION_REFRESH_NOTIFICATIONS = "com.neitl.rear.ACTION_REFRESH_NOTIFICATIONS"
        const val ACTION_DISMISS_NOTIFICATION = "com.neitl.rear.ACTION_DISMISS_NOTIFICATION"
        const val ACTION_CLEAR_ALL_NOTIFICATIONS = "com.neitl.rear.ACTION_CLEAR_ALL_NOTIFICATIONS"
        const val EXTRA_NOTIF_KEY = "notif_key"

        fun requestRefresh(context: Context) {
            try {
                context.sendBroadcast(
                    Intent(ACTION_REFRESH_NOTIFICATIONS).setPackage(context.packageName)
                )
            } catch (_: Throwable) {
            }
        }

        fun requestDismiss(context: Context, key: String) {
            try {
                context.sendBroadcast(
                    Intent(ACTION_DISMISS_NOTIFICATION)
                        .setPackage(context.packageName)
                        .putExtra(EXTRA_NOTIF_KEY, key)
                )
            } catch (_: Throwable) {
            }
        }

        fun requestClearAll(context: Context) {
            try {
                context.sendBroadcast(
                    Intent(ACTION_CLEAR_ALL_NOTIFICATIONS).setPackage(context.packageName)
                )
            } catch (_: Throwable) {
            }
        }
    }
}
