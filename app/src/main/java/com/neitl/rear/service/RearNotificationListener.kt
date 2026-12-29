package com.neitl.rear.service

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.provider.NotificationStore
import com.neitl.rear.provider.RearCallAction
import com.neitl.rear.provider.RearCallState
import com.neitl.rear.provider.RearNotificationItem
import java.util.concurrent.ConcurrentHashMap

/**
 * Listens to system notifications (enabling MediaSessionManager access,
 * filtered rear-screen notification cards, and incoming call screen with
 * Answer / Decline actions without root or Shizuku).
 */
class RearNotificationListener : NotificationListenerService() {

    private lateinit var prefs: RearPrefs
    private var receiverRegistered = false
    private var lastWakeElapsedMs = 0L
    private var lastWokenCallKey: String? = null
    private val activeCallIntents = ConcurrentHashMap<Int, PendingIntent>()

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
                ACTION_TRIGGER_CALL_ACTION -> {
                    val idx = intent.getIntExtra(EXTRA_CALL_ACTION_INDEX, -1)
                    val pi = activeCallIntents[idx] ?: return
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            val opts = ActivityOptions.makeBasic()
                                .setPendingIntentBackgroundActivityStartMode(
                                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                )
                            pi.send(null, 0, null, null, null, null, opts.toBundle())
                        } else {
                            pi.send()
                        }
                    } catch (_: Throwable) {
                        try {
                            pi.send()
                        } catch (_: Throwable) {
                        }
                    }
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
                addAction(ACTION_TRIGGER_CALL_ACTION)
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
        activeCallIntents.clear()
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
            val callState = extractCallStateOrNull(sbn)
            if (callState != null) {
                maybeWakeRearForCall(callState)
            } else {
                maybeWakeRearForNotification(sbn)
            }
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

        // 1. Detect active incoming call notification (highest priority)
        var foundCall: Pair<RearCallState, Map<Int, PendingIntent>>? = null
        for (sbn in raw.sortedByDescending { it.postTime }) {
            val extracted = extractCallStateWithIntents(sbn)
            if (extracted != null) {
                foundCall = extracted
                break
            }
        }
        activeCallIntents.clear()
        if (foundCall != null) {
            activeCallIntents.putAll(foundCall.second)
            NotificationStore.saveCall(this, foundCall.first)
        } else {
            lastWokenCallKey = null
            NotificationStore.saveCall(this, null)
        }
        try {
            sendBroadcast(Intent(ACTION_CALL_UPDATED).setPackage(packageName))
        } catch (_: Throwable) {
        }

        // 2. Sync regular filtered notifications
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

    private fun maybeWakeRearForCall(call: RearCallState) {
        if (!prefs.isAutoKeepOnRear()) return
        if (lastWokenCallKey == call.key) return
        lastWokenCallKey = call.key
        try {
            RearKeeperService.wakeForCall(this)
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

    private fun extractCallStateOrNull(sbn: StatusBarNotification): RearCallState? {
        return extractCallStateWithIntents(sbn)?.first
    }

    private fun extractCallStateWithIntents(
        sbn: StatusBarNotification
    ): Pair<RearCallState, Map<Int, PendingIntent>>? {
        val n = sbn.notification ?: return null
        val extras = n.extras
        val isOngoing = sbn.isOngoing || (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val template = extras?.getString(Notification.EXTRA_TEMPLATE)
        val rawActions = n.actions ?: emptyArray()
        val isCall = NotificationStore.isIncomingCallNotification(
            packageName = sbn.packageName,
            category = n.category,
            template = template,
            isOngoing = isOngoing,
            hasActions = rawActions.isNotEmpty()
        )
        if (!isCall) return null

        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val appName = resolveAppLabel(sbn.packageName)

        val actions = ArrayList<RearCallAction>()
        val intents = LinkedHashMap<Int, PendingIntent>()
        rawActions.forEachIndexed { idx, act ->
            val pi = act.actionIntent ?: return@forEachIndexed
            val lbl = act.title?.toString()?.trim().orEmpty()
            actions.add(NotificationStore.classifyCallAction(lbl, idx))
            intents[idx] = pi
        }

        val state = RearCallState(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            caller = title.ifEmpty { appName },
            statusText = text.ifEmpty { "Входящий вызов" },
            postTime = sbn.postTime,
            actions = actions
        )
        return state to intents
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
        const val ACTION_CALL_UPDATED = "com.neitl.rear.ACTION_CALL_UPDATED"
        const val ACTION_REFRESH_NOTIFICATIONS = "com.neitl.rear.ACTION_REFRESH_NOTIFICATIONS"
        const val ACTION_DISMISS_NOTIFICATION = "com.neitl.rear.ACTION_DISMISS_NOTIFICATION"
        const val ACTION_CLEAR_ALL_NOTIFICATIONS = "com.neitl.rear.ACTION_CLEAR_ALL_NOTIFICATIONS"
        const val ACTION_TRIGGER_CALL_ACTION = "com.neitl.rear.ACTION_TRIGGER_CALL_ACTION"
        const val EXTRA_NOTIF_KEY = "notif_key"
        const val EXTRA_CALL_ACTION_INDEX = "call_action_index"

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

        fun triggerCallAction(context: Context, actionIndex: Int) {
            try {
                context.sendBroadcast(
                    Intent(ACTION_TRIGGER_CALL_ACTION)
                        .setPackage(context.packageName)
                        .putExtra(EXTRA_CALL_ACTION_INDEX, actionIndex)
                )
            } catch (_: Throwable) {
            }
        }
    }
}
