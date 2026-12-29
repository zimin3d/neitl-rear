package com.neitl.rear.provider

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class RearNotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postTime: Long
)

data class RearCallAction(
    val index: Int,
    val label: String,
    val isAnswer: Boolean,
    val isDecline: Boolean
)

data class RearCallState(
    val key: String,
    val packageName: String,
    val appName: String,
    val caller: String,
    val statusText: String,
    val postTime: Long,
    val actions: List<RearCallAction>
)

object NotificationStore {

    private const val FILE_NAME = "rear_notifications.json"
    private const val CALL_FILE_NAME = "rear_call.json"
    private const val MAX_ITEMS = 15

    private val CALL_PACKAGES = setOf(
        "com.android.incallui",
        "com.android.server.telecom",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.contacts"
    )

    private val ANSWER_KEYWORDS = listOf(
        "ответ", "приня", "взять", "answer", "accept", "pick up", "pickup"
    )
    private val DECLINE_KEYWORDS = listOf(
        "отклон", "сброс", "заверш", "отбой", "decline", "reject", "dismiss", "hang up", "hangup", "end"
    )

    /**
     * Noisy system/infrastructure packages excluded by default in "All apps" mode.
     */
    internal val DEFAULT_IGNORED_PACKAGES = setOf(
        "com.neitl.rear",
        "moe.shizuku.privileged.api",
        "android",
        "com.android.systemui",
        "com.android.providers.downloads",
        "com.miui.securitycenter",
        "com.miui.powerkeeper",
        "com.miui.guardprovider",
        "com.xiaomi.xmsf",
        "com.xiaomi.mipicks",
        "com.xiaomi.subscreencenter",
        "com.google.android.gms",
        "com.android.vending"
    )

    internal fun shouldInclude(
        packageName: String,
        isOngoing: Boolean,
        isGroupSummary: Boolean,
        isMediaStyle: Boolean,
        hasVisibleText: Boolean,
        onlySelectedApps: Boolean,
        allowedPackages: Set<String>
    ): Boolean {
        if (packageName.isBlank() || packageName == "com.neitl.rear") return false
        if (isOngoing || isGroupSummary || isMediaStyle) return false
        if (!hasVisibleText) return false
        return if (onlySelectedApps) {
            packageName in allowedPackages
        } else {
            packageName !in DEFAULT_IGNORED_PACKAGES
        }
    }

    internal fun isIncomingCallNotification(
        packageName: String,
        category: String?,
        template: String?,
        isOngoing: Boolean,
        hasActions: Boolean
    ): Boolean {
        if (packageName.isBlank() || packageName == "com.neitl.rear") return false
        if (category.equals("call", ignoreCase = true)) return true
        if (template?.contains("CallStyle", ignoreCase = true) == true) return true
        if (isOngoing && hasActions && packageName in CALL_PACKAGES) return true
        return false
    }

    internal fun classifyCallAction(label: String, index: Int): RearCallAction {
        val low = label.lowercase(Locale.getDefault())
        val isDecline = DECLINE_KEYWORDS.any { low.contains(it) }
        val isAnswer = !isDecline && ANSWER_KEYWORDS.any { low.contains(it) }
        return RearCallAction(
            index = index,
            label = label.trim().ifEmpty { if (isAnswer) "Ответить" else if (isDecline) "Сбросить" else "Действие" },
            isAnswer = isAnswer,
            isDecline = isDecline
        )
    }

    internal fun serialize(items: List<RearNotificationItem>): String {
        val arr = JSONArray()
        items.take(MAX_ITEMS).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("key", item.key)
                    put("pkg", item.packageName)
                    put("app", item.appName)
                    put("title", item.title)
                    put("text", item.text)
                    put("time", item.postTime)
                }
            )
        }
        return arr.toString()
    }

    internal fun deserialize(json: String): List<RearNotificationItem> {
        if (json.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            val out = ArrayList<RearNotificationItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("key", "")
                val pkg = obj.optString("pkg", "")
                if (key.isEmpty() || pkg.isEmpty()) continue
                out.add(
                    RearNotificationItem(
                        key = key,
                        packageName = pkg,
                        appName = obj.optString("app", pkg.substringAfterLast('.')),
                        title = obj.optString("title", ""),
                        text = obj.optString("text", ""),
                        postTime = obj.optLong("time", 0L)
                    )
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    internal fun serializeCall(state: RearCallState): String {
        val actionsArr = JSONArray()
        state.actions.forEach { a ->
            actionsArr.put(
                JSONObject().apply {
                    put("idx", a.index)
                    put("label", a.label)
                    put("ans", a.isAnswer)
                    put("dec", a.isDecline)
                }
            )
        }
        return JSONObject().apply {
            put("key", state.key)
            put("pkg", state.packageName)
            put("app", state.appName)
            put("caller", state.caller)
            put("status", state.statusText)
            put("time", state.postTime)
            put("actions", actionsArr)
        }.toString()
    }

    internal fun deserializeCall(json: String): RearCallState? {
        if (json.isBlank()) return null
        return try {
            val obj = JSONObject(json)
            val key = obj.optString("key", "")
            val pkg = obj.optString("pkg", "")
            if (key.isEmpty() || pkg.isEmpty()) return null
            val arr = obj.optJSONArray("actions") ?: JSONArray()
            val actions = ArrayList<RearCallAction>(arr.length())
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                actions.add(
                    RearCallAction(
                        index = a.optInt("idx", i),
                        label = a.optString("label", ""),
                        isAnswer = a.optBoolean("ans", false),
                        isDecline = a.optBoolean("dec", false)
                    )
                )
            }
            RearCallState(
                key = key,
                packageName = pkg,
                appName = obj.optString("app", pkg.substringAfterLast('.')),
                caller = obj.optString("caller", ""),
                statusText = obj.optString("status", ""),
                postTime = obj.optLong("time", 0L),
                actions = actions
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun save(context: Context, items: List<RearNotificationItem>) {
        writeAtomically(File(context.filesDir, FILE_NAME), serialize(items))
    }

    fun load(context: Context): List<RearNotificationItem> {
        return try {
            val target = File(context.filesDir, FILE_NAME)
            if (!target.exists()) return emptyList()
            deserialize(target.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveCall(context: Context, state: RearCallState?) {
        val target = File(context.filesDir, CALL_FILE_NAME)
        if (state == null) {
            try {
                if (target.exists()) target.delete()
            } catch (_: Throwable) {
            }
            return
        }
        writeAtomically(target, serializeCall(state))
    }

    fun loadCall(context: Context): RearCallState? {
        return try {
            val target = File(context.filesDir, CALL_FILE_NAME)
            if (!target.exists()) return null
            deserializeCall(target.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeAtomically(target: File, payload: String) {
        try {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }
}
