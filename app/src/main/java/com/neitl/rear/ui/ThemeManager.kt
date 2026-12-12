package com.neitl.rear.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import androidx.core.view.WindowInsetsControllerCompat

enum class ThemeId(val id: String, val label: String) {
    OLED("oled", "AMOLED Чёрная"),
    GRAPHITE("graphite", "Графит (IPS)"),
    MIDNIGHT("midnight", "Полночь (Океан)"),
    NORD("nord", "Норд (Арктика)"),
    TERMINAL("terminal", "Терминал (Зелёная)"),
    AMBER("amber", "Янтарь (CRT)"),
    CRIMSON("crimson", "Рубин (Ночная)"),
    SYNTH("synth", "Неон (Фиолет)"),
    SEPIA("sepia", "Сепия (Тёплая)"),
    PAPER("paper", "Светлая (E-Ink)");

    companion object {
        fun fromId(id: String?): ThemeId = entries.firstOrNull { it.id == id } ?: OLED
    }
}

data class ThemePalette(
    val id: ThemeId,
    val isLight: Boolean,
    val bg: Int,
    val surface: Int,
    val chip: Int,
    val pressed: Int,
    val border: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textMuted: Int,
    val accent: Int,
    val warn: Int,
    val danger: Int
)

object ThemeManager {

    const val EXTRA_THEME = "com.neitl.EXTRA_THEME"

    fun palette(id: ThemeId): ThemePalette = when (id) {
        ThemeId.OLED -> ThemePalette(
            id, false, 0xFF000000.toInt(), 0xFF0A0A0A.toInt(), 0xFF0E0E0E.toInt(),
            0xFF1E1E1E.toInt(), 0xFF2A2A2A.toInt(), 0xFFEDEDED.toInt(), 0xFF9A9A9A.toInt(),
            0xFF7A7A7A.toInt(), 0xFF4ADE80.toInt(), 0xFFFBBF24.toInt(), 0xFFF87171.toInt()
        )
        ThemeId.GRAPHITE -> ThemePalette(
            id, false, 0xFF121316.toInt(), 0xFF181A1F.toInt(), 0xFF1D2026.toInt(),
            0xFF2B303A.toInt(), 0xFF333944.toInt(), 0xFFF2F4F8.toInt(), 0xFFA3ACB9.toInt(),
            0xFF8690A0.toInt(), 0xFF60A5FA.toInt(), 0xFFFBBF24.toInt(), 0xFFF87171.toInt()
        )
        ThemeId.MIDNIGHT -> ThemePalette(
            id, false, 0xFF060B16.toInt(), 0xFF0C1426.toInt(), 0xFF111C33.toInt(),
            0xFF1B2B4B.toInt(), 0xFF233659.toInt(), 0xFFE8F1FC.toInt(), 0xFF93B4D8.toInt(),
            0xFF6482A6.toInt(), 0xFF38BDF8.toInt(), 0xFFFBBF24.toInt(), 0xFFF87171.toInt()
        )
        ThemeId.NORD -> ThemePalette(
            id, false, 0xFF1B2028.toInt(), 0xFF232933.toInt(), 0xFF2A313D.toInt(),
            0xFF384252.toInt(), 0xFF434E60.toInt(), 0xFFECEFF4.toInt(), 0xFFA5B1C2.toInt(),
            0xFF7D8899.toInt(), 0xFF88C0D0.toInt(), 0xFFEBCB8B.toInt(), 0xFFBF616A.toInt()
        )
        ThemeId.TERMINAL -> ThemePalette(
            id, false, 0xFF030A05.toInt(), 0xFF07120A.toInt(), 0xFF0A190E.toInt(),
            0xFF14311C.toInt(), 0xFF1A3A22.toInt(), 0xFF86EFAC.toInt(), 0xFF4ADE80.toInt(),
            0xFF3E8E5A.toInt(), 0xFF34D399.toInt(), 0xFFFDE047.toInt(), 0xFFF87171.toInt()
        )
        ThemeId.AMBER -> ThemePalette(
            id, false, 0xFF0B0702.toInt(), 0xFF140D04.toInt(), 0xFF1A1105.toInt(),
            0xFF2F200A.toInt(), 0xFF36250D.toInt(), 0xFFFDE68A.toInt(), 0xFFF59E0B.toInt(),
            0xFFB07822.toInt(), 0xFFFBBF24.toInt(), 0xFFFB923C.toInt(), 0xFFF87171.toInt()
        )
        ThemeId.CRIMSON -> ThemePalette(
            id, false, 0xFF0B0405.toInt(), 0xFF16080A.toInt(), 0xFF200C0F.toInt(),
            0xFF361419.toInt(), 0xFF471B22.toInt(), 0xFFFDE8EA.toInt(), 0xFFD9949C.toInt(),
            0xFFA3646C.toInt(), 0xFFF87171.toInt(), 0xFFFB923C.toInt(), 0xFFEF4444.toInt()
        )
        ThemeId.SYNTH -> ThemePalette(
            id, false, 0xFF0B0714.toInt(), 0xFF140D24.toInt(), 0xFF1C1333.toInt(),
            0xFF2D1E52.toInt(), 0xFF3B2866.toInt(), 0xFFF3E8FF.toInt(), 0xFFC4A7E7.toInt(),
            0xFF8E72B3.toInt(), 0xFFC084FC.toInt(), 0xFFFBBF24.toInt(), 0xFFFB7185.toInt()
        )
        ThemeId.SEPIA -> ThemePalette(
            id, false, 0xFF130F0B.toInt(), 0xFF1D1711.toInt(), 0xFF261E16.toInt(),
            0xFF3A2D21.toInt(), 0xFF4A3A2B.toInt(), 0xFFF5EBD8.toInt(), 0xFFC8B498.toInt(),
            0xFF968268.toInt(), 0xFFEAB308.toInt(), 0xFFF59E0B.toInt(), 0xFFF87171.toInt()
        )
        ThemeId.PAPER -> ThemePalette(
            id, true, 0xFFF5F5F0.toInt(), 0xFFECECE6.toInt(), 0xFFE8E8E1.toInt(),
            0xFFD6D6CE.toInt(), 0xFFBEBEB6.toInt(), 0xFF141414.toInt(), 0xFF4A4A4A.toInt(),
            0xFF666666.toInt(), 0xFF116932.toInt(), 0xFFB45309.toInt(), 0xFFDC2626.toInt()
        )
    }

    fun applySystemBars(activity: Activity, p: ThemePalette) {
        val window = activity.window
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        window.setBackgroundDrawable(ColorDrawable(p.bg))
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = p.isLight
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            controller.isAppearanceLightNavigationBars = p.isLight
        }
    }

    fun chipDrawable(p: ThemePalette, density: Float): Drawable {
        val normal = GradientDrawable().apply {
            setColor(p.chip)
            setStroke((1 * density).toInt().coerceAtLeast(1), p.border)
            cornerRadius = 4 * density
        }
        val focused = GradientDrawable().apply {
            setColor(p.pressed)
            setStroke((2 * density).toInt().coerceAtLeast(2), p.accent)
            cornerRadius = 4 * density
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
        return RippleDrawable(ColorStateList.valueOf(p.pressed), states, null)
    }
}
