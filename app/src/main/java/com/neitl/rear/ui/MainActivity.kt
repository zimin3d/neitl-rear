package com.neitl.rear.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.neitl.rear.BuildConfig
import com.neitl.rear.display.RearDisplayHelper
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var theme: ThemePalette
    private lateinit var rootScroll: ScrollView
    private lateinit var container: LinearLayout
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private val shizukuPermListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == REQ_SHIZUKU) {
                render()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncIncomingTheme()
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)

        rootScroll = ScrollView(this).apply {
            isFillViewport = true
        }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, dp(20), pad, dp(24))
        }
        rootScroll.addView(container)
        setContentView(rootScroll)
        render()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        syncIncomingTheme()
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        bgExecutor.shutdownNow()
    }

    private fun syncIncomingTheme() {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val incoming = intent?.getStringExtra(ThemeManager.EXTRA_THEME)
        if (!incoming.isNullOrBlank()) {
            sp.edit().putString(KEY_THEME, ThemeId.fromId(incoming).id).apply()
        }
        theme = ThemeManager.palette(ThemeId.fromId(sp.getString(KEY_THEME, ThemeId.OLED.id)))
    }

    private fun setThemeId(id: ThemeId) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, id.id)
            .apply()
        theme = ThemeManager.palette(id)
        render()
    }

    private fun render() {
        ThemeManager.applySystemBars(this, theme)
        rootScroll.setBackgroundColor(theme.bg)
        container.removeAllViews()

        container.addView(TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 18f
            text = "NEITL REAR // v${BuildConfig.VERSION_NAME}"
            setTextColor(theme.textPrimary)
            setPadding(0, 0, 0, dp(4))
        })

        container.addView(TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            text = "Второй экран Xiaomi 17 Pro / HyperOS (без INTERNET, без root)"
            setTextColor(theme.textSecondary)
            setPadding(0, 0, 0, dp(16))
        })

        // 1. Shizuku status card
        val shizukuRunning = RearDisplayHelper.isShizukuAvailable()
        val shizukuGranted = RearDisplayHelper.hasShizukuPermission()
        container.addView(sectionLabel("СТАТУС SHIZUKU"))
        container.addView(infoLine(
            when {
                !shizukuRunning -> "● Shizuku не запущен"
                !shizukuGranted -> "● Shizuku запущен — требуется разрешение"
                else -> "● Shizuku активен и разрешён (UID 2000)"
            },
            when {
                !shizukuRunning -> theme.danger
                !shizukuGranted -> theme.warn
                else -> theme.accent
            }
        ))

        if (shizukuRunning && !shizukuGranted) {
            container.addView(actionButton("[ Выдать доступ в Shizuku ]") {
                try {
                    Shizuku.requestPermission(REQ_SHIZUKU)
                } catch (_: Throwable) {
                    Toast.makeText(this, "Не удалось запросить доступ Shizuku", Toast.LENGTH_SHORT).show()
                }
            })
        }

        // 2. Detected displays
        val displays = RearDisplayHelper.listDisplays(this)
        val rear = RearDisplayHelper.pickRearDisplay(displays)
        container.addView(sectionLabel("ОБНАРУЖЕННЫЕ ДИСПЛЕИ (${displays.size})"))
        displays.forEach { d ->
            val stateLabel = when (d.state) {
                Display.STATE_ON -> "ON"
                Display.STATE_OFF -> "OFF"
                Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> "DOZE"
                else -> "STATE_${d.state}"
            }
            val tag = if (d.displayId == Display.DEFAULT_DISPLAY) "MAIN" else "REAR"
            container.addView(infoLine(
                "[$tag id=${d.displayId}] ${d.widthPx}x${d.heightPx} @${d.densityDpi}dpi ($stateLabel) — ${d.name}",
                if (d.displayId == rear?.displayId) theme.accent else theme.textSecondary
            ))
        }

        // 3. Actions
        container.addView(sectionLabel("ДЕЙСТВИЯ"))
        val targetDisplayId = rear?.displayId ?: 1
        container.addView(actionButton("[ Запустить RearActivity на displayId=$targetDisplayId ]") {
            if (!RearDisplayHelper.hasShizukuPermission()) {
                Toast.makeText(this, "Сначала запустите Shizuku и выдайте разрешение", Toast.LENGTH_SHORT).show()
                return@actionButton
            }
            val comp = "$packageName/${RearActivity::class.java.name}"
            bgExecutor.execute {
                val res = RearDisplayHelper.launchOnDisplayViaShizuku(targetDisplayId, comp)
                runOnUiThread {
                    res.fold(
                        onSuccess = { msg -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() },
                        onFailure = { err -> Toast.makeText(this, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show() }
                    )
                }
            }
        })

        container.addView(actionButton("[ Предпросмотр RearActivity на основном экране ]") {
            startActivity(Intent(this, RearActivity::class.java).apply {
                putExtra(ThemeManager.EXTRA_THEME, theme.id.id)
            })
        })

        // 4. Theme switcher
        container.addView(sectionLabel("ТЕМА ОФОРМЛЕНИЯ"))
        ThemeId.entries.forEach { id ->
            val mark = if (id == theme.id) "● " else "  "
            container.addView(actionButton("$mark${id.label}") {
                setThemeId(id)
            })
        }
    }

    private fun sectionLabel(title: String): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 11f
        letterSpacing = 0.08f
        text = title
        setTextColor(theme.textMuted)
        setPadding(0, dp(14), 0, dp(6))
    }

    private fun infoLine(textValue: String, color: Int): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12.5f
        text = textValue
        setTextColor(color)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun actionButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = 13f
        text = label
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(44)
        isFocusable = true
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
        setTextColor(theme.textPrimary)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFS_NAME = "neitl_rear_prefs"
        private const val KEY_THEME = "theme_id"
        private const val REQ_SHIZUKU = 1001
    }
}
