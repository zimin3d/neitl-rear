package com.neitl.rear.provider

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RearNotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postTime: Long
)

object NotificationStore {

    private const val FILE_NAME = "rear_notifications.json"
    private const val MAX_ITEMS = 15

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

    fun save(context: Context, items: List<RearNotificationItem>) {
        try {
            val target = File(context.filesDir, FILE_NAME)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            val payload = serialize(items)
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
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
}
