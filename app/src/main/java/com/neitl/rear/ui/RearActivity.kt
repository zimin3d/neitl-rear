package com.neitl.rear.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RearActivity : Activity() {

    private lateinit var theme: ThemePalette
    private lateinit var root: LinearLayout
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var metaView: TextView

    private val ruLocale = Locale("ru", "RU")
    private val timeFmt = SimpleDateFormat("HH:mm", ruLocale)
    private val dateFmt = SimpleDateFormat("EEE, dd MMM", ruLocale)
    private var receiverRegistered = false

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateClock()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sp = getSharedPreferences("neitl_rear_prefs", Context.MODE_PRIVATE)
        val themeId = intent?.getStringExtra(ThemeManager.EXTRA_THEME)
            ?: sp.getString("theme_id", ThemeId.OLED.id)
        theme = ThemeManager.palette(ThemeId.fromId(themeId))
        ThemeManager.applySystemBars(this, theme)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.bg)
            val p = dp(12)
            setPadding(p, p, p, p)
        }

        clockView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 34f
            includeFontPadding = false
            setTextColor(theme.textPrimary)
        }

        dateView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(theme.accent)
            setPadding(0, dp(2), 0, dp(8))
        }

        metaView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 10.5f
            setTextColor(theme.textMuted)
            setPadding(0, 0, 0, dp(10))
        }

        val btnClose = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            text = "[ Закрыть ]"
            gravity = Gravity.CENTER
            minHeight = dp(38)
            isFocusable = true
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
            setTextColor(theme.textSecondary)
            setOnClickListener { finish() }
        }

        root.addView(clockView)
        root.addView(dateView)
        root.addView(metaView)
        root.addView(btnClose)
        setContentView(root)

        // Respect camera ring cutouts on Xiaomi 17 Pro Magic Back Screen
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val base = dp(12)
            v.setPadding(
                safe.left + base,
                safe.top + base,
                safe.right + base,
                safe.bottom + base
            )
            updateMeta(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        updateClock()
        updateMeta(0, 0, 0, 0)
    }

    override fun onResume() {
        super.onResume()
        updateClock()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            ContextCompat.registerReceiver(this, tickReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    override fun onPause() {
        super.onPause()
        if (receiverRegistered) {
            try {
                unregisterReceiver(tickReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
    }

    private fun updateClock() {
        val now = Date()
        clockView.text = timeFmt.format(now)
        dateView.text = dateFmt.format(now).lowercase(ruLocale)
    }

    @Suppress("DEPRECATION")
    private fun updateMeta(l: Int, t: Int, r: Int, b: Int) {
        val dispId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: 0
        } else {
            windowManager.defaultDisplay.displayId
        }
        val dm = resources.displayMetrics
        metaView.text = "display=$dispId ${dm.widthPixels}x${dm.heightPixels} cutout=[$l,$t,$r,$b]"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
