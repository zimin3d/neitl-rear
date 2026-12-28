package com.neitl.rear.data

import android.content.Context
import android.content.SharedPreferences
import com.neitl.rear.ui.ThemeId
import java.io.File
import java.util.Properties

enum class RearTab(val id: String, val shortLabel: String) {
    OVERVIEW("overview", "ОБЗ"),
    MUSIC("music", "МУЗ"),
    NOTIFICATIONS("notifications", "УВЕД"),
    CALENDAR("calendar", "КАЛ"),
    ALARMS("alarms", "БУД");

    companion object {
        fun fromId(id: String?): RearTab = entries.firstOrNull { it.id == id } ?: OVERVIEW
    }
}

class RearPrefs(
    private val sp: SharedPreferences,
    private val syncFile: File? = null
) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        File(context.filesDir, SYNC_FILE_NAME)
    ) {
        migrateLegacyOffsetsIfNeeded()
    }

    private fun migrateLegacyOffsetsIfNeeded() {
        if (sp.getInt(KEY_OFFSET_SCHEMA, 0) < CURRENT_OFFSET_SCHEMA) {
            sp.edit()
                .putInt("offset_$EDGE_LEFT", 0)
                .putInt("offset_$EDGE_TOP", 0)
                .putInt("offset_$EDGE_RIGHT", 0)
                .putInt("offset_$EDGE_BOTTOM", 0)
                .putInt(KEY_OFFSET_SCHEMA, CURRENT_OFFSET_SCHEMA)
                .apply()
            writeSyncFile()
        }
    }

    /**
     * Reads theme, offsets, and notification preferences directly from the cross-process
     * properties file so `RearActivity` (`:rear` process) never sees stale in-memory
     * SharedPreferences after `MainActivity` changes settings.
     */
    private fun readSyncProps(): Properties? {
        val f = syncFile ?: return null
        if (!f.exists()) return null
        return try {
            Properties().apply {
                f.inputStream().use { load(it) }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeSyncFile() {
        val f = syncFile ?: return
        try {
            val allowed = sp.getStringSet(KEY_NOTIF_ALLOWED_PKGS, emptySet())
                ?.filter { it.isNotBlank() }
                ?.sorted()
                ?.joinToString(",")
                .orEmpty()
            val props = Properties().apply {
                setProperty(KEY_THEME, sp.getString(KEY_THEME, ThemeId.OLED.id) ?: ThemeId.OLED.id)
                setProperty("offset_$EDGE_LEFT", sp.getInt("offset_$EDGE_LEFT", 0).toString())
                setProperty("offset_$EDGE_TOP", sp.getInt("offset_$EDGE_TOP", 0).toString())
                setProperty("offset_$EDGE_RIGHT", sp.getInt("offset_$EDGE_RIGHT", 0).toString())
                setProperty("offset_$EDGE_BOTTOM", sp.getInt("offset_$EDGE_BOTTOM", 0).toString())
                setProperty(KEY_NOTIF_ONLY_SELECTED, sp.getBoolean(KEY_NOTIF_ONLY_SELECTED, false).toString())
                setProperty(KEY_NOTIF_ALLOWED_PKGS, allowed)
                setProperty(KEY_NOTIF_WAKE_REAR, sp.getBoolean(KEY_NOTIF_WAKE_REAR, true).toString())
                setProperty(KEY_NOTIF_HIDE_TEXT, sp.getBoolean(KEY_NOTIF_HIDE_TEXT, false).toString())
            }
            val tmp = File(f.parentFile, "$SYNC_FILE_NAME.tmp")
            tmp.outputStream().use { props.store(it, null) }
            if (!tmp.renameTo(f)) {
                f.outputStream().use { props.store(it, null) }
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    fun getThemeId(): ThemeId {
        val fileTheme = readSyncProps()?.getProperty(KEY_THEME)
        if (!fileTheme.isNullOrBlank()) {
            return ThemeId.fromId(fileTheme)
        }
        return ThemeId.fromId(sp.getString(KEY_THEME, ThemeId.OLED.id))
    }

    fun setThemeId(id: ThemeId) {
        sp.edit().putString(KEY_THEME, id.id).commit()
        writeSyncFile()
    }

    fun getActiveTab(): RearTab = RearTab.fromId(sp.getString(KEY_TAB, RearTab.OVERVIEW.id))

    fun setActiveTab(tab: RearTab) {
        sp.edit().putString(KEY_TAB, tab.id).apply()
    }

    fun getSafeOffsetDp(edge: String): Int {
        val fileVal = readSyncProps()?.getProperty("offset_$edge")?.toIntOrNull()
        val raw = fileVal ?: sp.getInt("offset_$edge", 0)
        return raw.coerceIn(0, 160)
    }

    fun cycleSafeOffsetDp(edge: String): Int {
        val steps = listOf(0, 8, 16, 24, 32, 40, 48, 56, 64)
        val cur = getSafeOffsetDp(edge)
        val next = steps.firstOrNull { it > cur } ?: 0
        sp.edit().putInt("offset_$edge", next).commit()
        writeSyncFile()
        return next
    }

    fun isAutoKeepOnRear(): Boolean = sp.getBoolean(KEY_AUTO_KEEP, true)

    fun setAutoKeepOnRear(enabled: Boolean) {
        sp.edit().putBoolean(KEY_AUTO_KEEP, enabled).apply()
    }

    fun getLastKeeperLog(): String = sp.getString(KEY_KEEPER_LOG, "ожидание пробуждения 2-го экрана") ?: ""

    fun setLastKeeperLog(status: String) {
        sp.edit().putString(KEY_KEEPER_LOG, status).apply()
    }

    fun isNotifOnlySelected(): Boolean {
        val fileVal = readSyncProps()?.getProperty(KEY_NOTIF_ONLY_SELECTED)
        if (fileVal != null) return fileVal.toBoolean()
        return sp.getBoolean(KEY_NOTIF_ONLY_SELECTED, false)
    }

    fun setNotifOnlySelected(onlySelected: Boolean) {
        sp.edit().putBoolean(KEY_NOTIF_ONLY_SELECTED, onlySelected).commit()
        writeSyncFile()
    }

    fun getNotifAllowedPackages(): Set<String> {
        val fileVal = readSyncProps()?.getProperty(KEY_NOTIF_ALLOWED_PKGS)
        if (fileVal != null) {
            return fileVal.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
        return sp.getStringSet(KEY_NOTIF_ALLOWED_PKGS, emptySet())?.toSet() ?: emptySet()
    }

    fun setNotifAllowedPackages(packages: Set<String>) {
        sp.edit().putStringSet(KEY_NOTIF_ALLOWED_PKGS, packages.toSet()).commit()
        writeSyncFile()
    }

    fun isNotifWakeRear(): Boolean {
        val fileVal = readSyncProps()?.getProperty(KEY_NOTIF_WAKE_REAR)
        if (fileVal != null) return fileVal.toBoolean()
        return sp.getBoolean(KEY_NOTIF_WAKE_REAR, true)
    }

    fun setNotifWakeRear(enabled: Boolean) {
        sp.edit().putBoolean(KEY_NOTIF_WAKE_REAR, enabled).commit()
        writeSyncFile()
    }

    fun isNotifHideText(): Boolean {
        val fileVal = readSyncProps()?.getProperty(KEY_NOTIF_HIDE_TEXT)
        if (fileVal != null) return fileVal.toBoolean()
        return sp.getBoolean(KEY_NOTIF_HIDE_TEXT, false)
    }

    fun setNotifHideText(hidden: Boolean) {
        sp.edit().putBoolean(KEY_NOTIF_HIDE_TEXT, hidden).commit()
        writeSyncFile()
    }

    companion object {
        const val PREFS_NAME = "neitl_rear_prefs"
        private const val SYNC_FILE_NAME = "rear_sync.properties"
        private const val KEY_THEME = "theme_id"
        private const val KEY_TAB = "active_tab"
        private const val KEY_AUTO_KEEP = "auto_keep_on_rear"
        private const val KEY_KEEPER_LOG = "last_keeper_log"
        private const val KEY_OFFSET_SCHEMA = "offset_schema_version"
        private const val CURRENT_OFFSET_SCHEMA = 2

        private const val KEY_NOTIF_ONLY_SELECTED = "notif_only_selected"
        private const val KEY_NOTIF_ALLOWED_PKGS = "notif_allowed_pkgs"
        private const val KEY_NOTIF_WAKE_REAR = "notif_wake_rear"
        private const val KEY_NOTIF_HIDE_TEXT = "notif_hide_text"

        const val EDGE_TOP = "top"
        const val EDGE_BOTTOM = "bottom"
        const val EDGE_LEFT = "left"
        const val EDGE_RIGHT = "right"
    }
}
