package com.neitl.rear.data

import android.content.Context
import android.content.SharedPreferences
import com.neitl.rear.ui.ThemeId

enum class RearTab(val id: String, val shortLabel: String) {
    OVERVIEW("overview", "ОБЗ"),
    MUSIC("music", "МУЗ"),
    CALENDAR("calendar", "КАЛ"),
    ALARMS("alarms", "БУД");

    companion object {
        fun fromId(id: String?): RearTab = entries.firstOrNull { it.id == id } ?: OVERVIEW
    }
}

class RearPrefs(private val sp: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    fun getThemeId(): ThemeId = ThemeId.fromId(sp.getString(KEY_THEME, ThemeId.OLED.id))

    fun setThemeId(id: ThemeId) {
        sp.edit().putString(KEY_THEME, id.id).apply()
    }

    fun getActiveTab(): RearTab = RearTab.fromId(sp.getString(KEY_TAB, RearTab.OVERVIEW.id))

    fun setActiveTab(tab: RearTab) {
        sp.edit().putString(KEY_TAB, tab.id).apply()
    }

    fun getSafeOffsetDp(edge: String): Int = sp.getInt("offset_$edge", 0).coerceIn(0, 160)

    fun cycleSafeOffsetDp(edge: String): Int {
        val steps = listOf(0, 32, 64, 96, 128)
        val cur = getSafeOffsetDp(edge)
        val next = steps.firstOrNull { it > cur } ?: 0
        sp.edit().putInt("offset_$edge", next).apply()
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

    companion object {
        const val PREFS_NAME = "neitl_rear_prefs"
        private const val KEY_THEME = "theme_id"
        private const val KEY_TAB = "active_tab"
        private const val KEY_AUTO_KEEP = "auto_keep_on_rear"
        private const val KEY_KEEPER_LOG = "last_keeper_log"

        const val EDGE_TOP = "top"
        const val EDGE_BOTTOM = "bottom"
        const val EDGE_LEFT = "left"
        const val EDGE_RIGHT = "right"
    }
}
