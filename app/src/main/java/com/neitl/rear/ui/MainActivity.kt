package com.neitl.rear.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.neitl.rear.BuildConfig
import com.neitl.rear.data.RearPrefs
import com.neitl.rear.display.RearDisplayHelper
import com.neitl.rear.provider.AlarmReader
import com.neitl.rear.provider.CalendarReader
import com.neitl.rear.provider.MediaControllerHelper
import com.neitl.rear.provider.NotificationStore
import com.neitl.rear.service.RearKeeperService
import com.neitl.rear.service.RearNotificationListener
import com.neitl.rear.update.RearUpdater
import com.neitl.rear.update.ReleaseInfo
import com.neitl.rear.update.UpdateCheckResult
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var prefs: RearPrefs
    private lateinit var theme: ThemePalette
    private lateinit var rootScroll: ScrollView
    private lateinit var container: LinearLayout
    private var updateStatusText: String = "Текущая версия: v${BuildConfig.VERSION_NAME}"
    private var updateStatusColor: Int = 0
    private var availableRelease: ReleaseInfo? = null
    private var updateBusy: Boolean = false
    private var pendingInstallApk: File? = null
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val ruLocale = Locale("ru", "RU")

    private val shizukuPermListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == REQ_SHIZUKU) {
                render()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            ShizukuProvider.enableMultiProcessSupport(true)
        } catch (_: Throwable) {
        }
        prefs = RearPrefs(this)
        syncIncomingTheme()
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        rootScroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, dp(20), pad, dp(24))
        }
        rootScroll.addView(container)
        setContentView(rootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootScroll)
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
        val pending = pendingInstallApk
        if (pending != null && pending.exists() && packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            RearUpdater.installApk(this, pending)
        }
        render()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        bgExecutor.shutdownNow()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CALENDAR) {
            render()
        }
    }

    private fun syncIncomingTheme() {
        val incoming = intent?.getStringExtra(ThemeManager.EXTRA_THEME)
        if (!incoming.isNullOrBlank()) {
            prefs.setThemeId(ThemeId.fromId(incoming))
        }
        theme = ThemeManager.palette(prefs.getThemeId())
    }

    private fun render() {
        theme = ThemeManager.palette(prefs.getThemeId())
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
            text = "Музыка, календарь и будильники на 2-м экране Xiaomi 17 Pro"
            setTextColor(theme.textSecondary)
            setPadding(0, 0, 0, dp(12))
        })

        // 1. Permissions (Native Overlay + Calendar + Music/Notification Access)
        val overlayGranted = Settings.canDrawOverlays(this)
        val calGranted = CalendarReader.hasPermission(this)
        val notifGranted = MediaControllerHelper.hasNotificationAccess(this)

        container.addView(sectionLabel("РАЗРЕШЕНИЯ (БЕЗ SHIZUKU И БЕЗ ROOT)"))
        container.addView(infoLine(
            if (overlayGranted) "● Поверх других окон (Overlay): разрешено"
            else "● Поверх других окон (Overlay): нет доступа",
            if (overlayGranted) theme.accent else theme.warn
        ))
        if (!overlayGranted) {
            container.addView(actionButton("[ Разрешить поверх других окон ]") {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                }
            })
        }

        container.addView(infoLine(
            if (calGranted) "● Календарь (READ_CALENDAR): разрешён"
            else "● Календарь (READ_CALENDAR): нет доступа",
            if (calGranted) theme.accent else theme.warn
        ))
        if (!calGranted) {
            container.addView(actionButton("[ Разрешить чтение календаря ]") {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.READ_CALENDAR),
                    REQ_CALENDAR
                )
            })
        }

        container.addView(infoLine(
            if (notifGranted) "● Музыка / уведомления: разрешено"
            else "● Музыка / уведомления: нет доступа",
            if (notifGranted) theme.accent else theme.warn
        ))
        if (!notifGranted) {
            container.addView(actionButton("[ Разрешить доступ к уведомлениям (Музыка) ]") {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {
                }
            })
        }

        // 2. Live data summary (Music + Alarms + Calendar)
        container.addView(sectionLabel("ДАННЫЕ ДЛЯ 2-ГО ЭКРАНА"))
        val nowPlaying = MediaControllerHelper.readNowPlaying(this)
        if (nowPlaying != null) {
            val st = if (nowPlaying.isPlaying) "▶" else "⏸"
            val trk = if (nowPlaying.artist.isNotEmpty()) "${nowPlaying.title} — ${nowPlaying.artist}" else nowPlaying.title
            container.addView(infoLine("$st ${nowPlaying.sourceName}: $trk", theme.accent))
        } else {
            container.addView(infoLine("♪ Музыка: не воспроизводится", theme.textMuted))
        }
        val nowMs = System.currentTimeMillis()
        val nextAlarm = AlarmReader.readNextAlarm(this)
        val alarmStatusLine = if (nextAlarm != null) {
            val hm = AlarmReader.formatAlarmTime(nextAlarm.triggerMillis, ruLocale)
            val day = AlarmReader.formatAlarmDay(nextAlarm.triggerMillis, nowMs, ruLocale)
            val cd = AlarmReader.formatCountdown(nextAlarm.triggerMillis, nowMs)
            val src = AlarmReader.friendlySourceName(nextAlarm.sourcePackage)
            infoLine("⏰ Будильник: $hm ($day, $cd) — $src", theme.textPrimary)
        } else {
            infoLine("⏰ Будильник: проверка...", theme.textMuted)
        }
        container.addView(alarmStatusLine)
        if (!bgExecutor.isShutdown) {
            bgExecutor.execute {
                val allAlarms = AlarmReader.readAllAlarms(this, nowMs, allowShizukuDump = true)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val first = allAlarms.firstOrNull()
                    if (first != null) {
                        val hm = AlarmReader.formatAlarmTime(first.triggerMillis, ruLocale)
                        val day = AlarmReader.formatAlarmDay(first.triggerMillis, nowMs, ruLocale)
                        val cd = AlarmReader.formatCountdown(first.triggerMillis, nowMs)
                        val src = AlarmReader.friendlySourceName(first.sourcePackage)
                        val extra = if (allAlarms.size > 1) " (всего ${allAlarms.size})" else ""
                        alarmStatusLine.text = "⏰ Будильник: $hm ($day, $cd) — $src$extra"
                        alarmStatusLine.setTextColor(theme.textPrimary)
                    } else {
                        alarmStatusLine.text = "⏰ Будильник: активных нет"
                        alarmStatusLine.setTextColor(theme.textMuted)
                    }
                }
            }
        }

        val calStatusLine = infoLine(
            if (calGranted) "📅 Календарь: загрузка..." else "📅 Календарь: ожидает разрешения",
            theme.textSecondary
        )
        container.addView(calStatusLine)
        if (calGranted && !bgExecutor.isShutdown) {
            bgExecutor.execute {
                val events = CalendarReader.getUpcomingEvents(this, nowMs, daysAhead = 14, limit = 10)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val summary = if (events.isEmpty()) {
                        "📅 Календарь: событий на 14 дней нет"
                    } else {
                        val first = events.first()
                        val lbl = CalendarReader.formatEventTimeLabel(first, nowMs, ruLocale)
                        "📅 Событий (14 дн.): ${events.size} · след.: $lbl ${first.title}"
                    }
                    calStatusLine.text = summary
                }
            }
        }

        // 2b. Rear-screen Notifications & Per-App Filter
        container.addView(sectionLabel("УВЕДОМЛЕНИЯ НА 2-М ЭКРАНЕ"))
        val activeNotifs = NotificationStore.load(this)
        val onlySelected = prefs.isNotifOnlySelected()
        val allowedPkgs = prefs.getNotifAllowedPackages()
        val filterDesc = if (onlySelected) {
            "только выбранные (${allowedPkgs.size} прил.)"
        } else {
            "все приложения (кроме системного шума)"
        }
        container.addView(infoLine(
            if (notifGranted) "● Активных: ${activeNotifs.size} · фильтр: $filterDesc"
            else "● Выдайте доступ к уведомлениям выше, чтобы показывать сообщения",
            if (notifGranted) theme.accent else theme.warn
        ))
        container.addView(actionButton(
            if (onlySelected) "[ Выбрать приложения (выбрано: ${allowedPkgs.size}) ]"
            else "[ Выбрать приложения (сейчас: все) ]"
        ) {
            showNotificationAppPicker()
        })
        val notifOptRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val wakeOn = prefs.isNotifWakeRear()
        val hideOn = prefs.isNotifHideText()
        notifOptRow.addView(halfButton(
            if (wakeOn) "Подсветка: ВКЛ" else "Подсветка: ВЫКЛ",
            true
        ) {
            prefs.setNotifWakeRear(!wakeOn)
            notifyRearPrefsChanged()
            render()
        })
        notifOptRow.addView(halfButton(
            if (hideOn) "Текст: скрыт" else "Текст: виден",
            false
        ) {
            prefs.setNotifHideText(!hideOn)
            notifyRearPrefsChanged()
            render()
        })
        container.addView(notifOptRow)

        // 3. Displays & Camera Safe-Zone Offsets
        val displays = RearDisplayHelper.listDisplays(this)
        val rear = RearDisplayHelper.pickRearDisplay(displays)
        container.addView(sectionLabel("ДИСПЛЕИ (${displays.size}) И ОТСТУП ПОД КАМЕРЫ"))
        displays.forEach { d ->
            val stateLabel = when (d.state) {
                Display.STATE_ON -> "ON"
                Display.STATE_OFF -> "OFF"
                Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> "DOZE"
                else -> "STATE_${d.state}"
            }
            val tag = if (d.displayId == Display.DEFAULT_DISPLAY) "MAIN" else "REAR"
            container.addView(infoLine(
                "[$tag id=${d.displayId}] ${d.widthPx}x${d.heightPx} @${d.densityDpi}dpi ($stateLabel)",
                if (d.displayId == rear?.displayId) theme.accent else theme.textSecondary
            ))
        }

        val offsetRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        offsetRow1.addView(halfButton("Сверху: +${prefs.getSafeOffsetDp(RearPrefs.EDGE_TOP)}dp", true) {
            prefs.cycleSafeOffsetDp(RearPrefs.EDGE_TOP)
            notifyRearPrefsChanged()
            render()
        })
        offsetRow1.addView(halfButton("Снизу: +${prefs.getSafeOffsetDp(RearPrefs.EDGE_BOTTOM)}dp", false) {
            prefs.cycleSafeOffsetDp(RearPrefs.EDGE_BOTTOM)
            notifyRearPrefsChanged()
            render()
        })
        container.addView(offsetRow1)

        val offsetRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        offsetRow2.addView(halfButton("Слева: +${prefs.getSafeOffsetDp(RearPrefs.EDGE_LEFT)}dp", true) {
            prefs.cycleSafeOffsetDp(RearPrefs.EDGE_LEFT)
            notifyRearPrefsChanged()
            render()
        })
        offsetRow2.addView(halfButton("Справа: +${prefs.getSafeOffsetDp(RearPrefs.EDGE_RIGHT)}dp", false) {
            prefs.cycleSafeOffsetDp(RearPrefs.EDGE_RIGHT)
            notifyRearPrefsChanged()
            render()
        })
        container.addView(offsetRow2)

        // 4. Preview & Shizuku Auto-Show on Rear Display
        val targetDisplayId = rear?.displayId ?: 1
        val shizukuReady = RearDisplayHelper.hasShizukuPermission()
        container.addView(sectionLabel("ЗАПУСК И АВТОПОКАЗ НА 2-М ЭКРАНЕ"))

        if (!RearDisplayHelper.isShizukuAvailable()) {
            container.addView(infoLine("● Shizuku не запущен — запустите Shizuku по Wi-Fi (без ПК)", theme.warn))
            val shizukuRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            shizukuRow.addView(halfButton("Открыть Shizuku", true) {
                openShizukuApp()
            })
            shizukuRow.addView(halfButton("Беспров. отладка", false) {
                openDeveloperSettings()
            })
            container.addView(shizukuRow)
            container.addView(infoLine(
                "  Для запуска без ПК: Для разработчиков → Беспроводная отладка (ВКЛ) → Shizuku → Запустить.",
                theme.textMuted
            ))
        } else if (!shizukuReady) {
            container.addView(infoLine("● Shizuku запущен, требуется выдать доступ", theme.warn))
            container.addView(actionButton("[ Выдать доступ в Shizuku ]") {
                try {
                    Shizuku.requestPermission(REQ_SHIZUKU)
                } catch (_: Throwable) {
                }
            })
        } else {
            val autoOn = prefs.isAutoKeepOnRear()
            if (autoOn && !RearKeeperService.isRunning) {
                try {
                    RearKeeperService.start(this, showNow = false)
                } catch (_: Throwable) {
                }
            }
            val srvState = if (RearKeeperService.isRunning) "активна" else "остановлена"
            container.addView(infoLine(
                if (autoOn) "● Автопоказ при блокировке / тапе: ВКЛ ($srvState)"
                else "● Автопоказ при блокировке / тапе: ВЫКЛ",
                if (autoOn) theme.accent else theme.textMuted
            ))
            container.addView(infoLine("  Лог: ${prefs.getLastKeeperLog()}", theme.textSecondary))

            container.addView(actionButton("[ Показать сейчас на 2-м экране (displayId=$targetDisplayId) ]") {
                if (prefs.isAutoKeepOnRear()) {
                    try {
                        RearKeeperService.start(this, showNow = true)
                        Toast.makeText(this, "Запускаю на displayId=$targetDisplayId...", Toast.LENGTH_SHORT).show()
                        return@actionButton
                    } catch (_: Throwable) {
                    }
                }
                val comp = "$packageName/${RearActivity::class.java.name}"
                bgExecutor.execute {
                    val res = RearDisplayHelper.launchOnDisplayViaShizuku(
                        displayId = targetDisplayId,
                        component = comp,
                        wakeDisplay = true,
                        noAnimation = true
                    )
                    runOnUiThread {
                        res.fold(
                            onSuccess = { msg -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() },
                            onFailure = { err -> Toast.makeText(this, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show() }
                        )
                    }
                }
            })
            container.addView(actionButton(
                if (autoOn) "[ Выключить автопоказ на 2-м экране ]"
                else "[ Включить автопоказ при блокировке / тапе ]"
            ) {
                val next = !autoOn
                prefs.setAutoKeepOnRear(next)
                if (next) {
                    RearKeeperService.start(this, showNow = false)
                    Toast.makeText(this, "Автопоказ включён", Toast.LENGTH_SHORT).show()
                } else {
                    RearKeeperService.stop(this)
                    Toast.makeText(this, "Автопоказ остановлен", Toast.LENGTH_SHORT).show()
                }
                render()
            })
        }

        // Stock Xiaomi rear screensaver control — ALWAYS visible (even when Shizuku is stopped!)
        container.addView(sectionLabel("ШТАТНАЯ ЗАСТАВКА XIAOMI"))
        val stockInstalledLocal = RearDisplayHelper.isStockRearInstalledLocally(this)
        val stockStatusLine = infoLine(
            when {
                !shizukuReady && !stockInstalledLocal ->
                    "● Штатная заставка скрыта, Shizuku выключен — запустите Shizuku, чтобы вернуть её или включить NEITL Rear"
                !shizukuReady && stockInstalledLocal ->
                    "● Штатная заставка Xiaomi: активна (работает даже без Shizuku)"
                else -> "  Штатная заставка Xiaomi: проверка..."
            },
            if (!shizukuReady && !stockInstalledLocal) theme.danger
            else if (!shizukuReady) theme.accent
            else theme.textMuted
        )
        container.addView(stockStatusLine)

        val stockRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stockRow.addView(halfButton("Убрать штатную", true) {
            if (!RearDisplayHelper.hasShizukuPermission()) {
                Toast.makeText(
                    this,
                    "Сначала запустите Shizuku (по Wi-Fi без ПК), затем нажмите ещё раз",
                    Toast.LENGTH_LONG
                ).show()
                openShizukuApp()
                return@halfButton
            }
            bgExecutor.execute {
                val res = RearDisplayHelper.disableStockRearAppViaShizuku()
                runOnUiThread {
                    res.fold(
                        onSuccess = { msg ->
                            prefs.setAutoKeepOnRear(true)
                            try {
                                RearKeeperService.start(this, showNow = true)
                            } catch (_: Throwable) {
                            }
                            Toast.makeText(this, "$msg · запускаю NEITL Rear", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { err -> Toast.makeText(this, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show() }
                    )
                    render()
                }
            }
        })
        stockRow.addView(halfButton("Вернуть стандартную", false) {
            if (!RearDisplayHelper.hasShizukuPermission()) {
                Toast.makeText(
                    this,
                    "Для возврата стандартной заставки запустите Shizuku (по Wi-Fi без ПК) и нажмите «Вернуть стандартную»",
                    Toast.LENGTH_LONG
                ).show()
                openShizukuApp()
                return@halfButton
            }
            bgExecutor.execute {
                val res = RearDisplayHelper.restoreStockRearAppViaShizuku()
                runOnUiThread {
                    res.fold(
                        onSuccess = { msg ->
                            prefs.setAutoKeepOnRear(false)
                            RearKeeperService.stop(this)
                            Toast.makeText(this, "$msg · автопоказ NEITL остановлен", Toast.LENGTH_LONG).show()
                        },
                        onFailure = { err -> Toast.makeText(this, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show() }
                    )
                    render()
                }
            }
        })
        container.addView(stockRow)
        container.addView(infoLine(
            "  «Вернуть стандартную» восстанавливает штатный задний экран Xiaomi и останавливает NEITL Rear.",
            theme.textMuted
        ))

        if (shizukuReady && !bgExecutor.isShutdown) {
            bgExecutor.execute {
                val disabled = RearDisplayHelper.isStockRearDisabledViaShizuku()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    stockStatusLine.text = if (disabled) {
                        "● Штатная заставка Xiaomi: скрыта (NEITL Rear главный на 2-м экране)"
                    } else {
                        "● Штатная заставка Xiaomi: активна (нажмите «Убрать штатную» для NEITL Rear)"
                    }
                    stockStatusLine.setTextColor(if (disabled) theme.accent else theme.warn)
                }
            }
        }

        container.addView(actionButton("[ Предпросмотр на основном экране ]") {
            startActivity(Intent(this, RearActivity::class.java).apply {
                putExtra(ThemeManager.EXTRA_THEME, theme.id.id)
            })
        })

        // 5. Updates (GitHub Releases with SHA-256 cert pinning)
        container.addView(sectionLabel("ОБНОВЛЕНИЯ (GITHUB)"))
        val statusColor = if (updateStatusColor != 0) updateStatusColor else theme.textSecondary
        container.addView(infoLine(updateStatusText, statusColor))
        if (!updateBusy) {
            container.addView(actionButton("[ Проверить обновления ]") {
                checkUpdates()
            })
            availableRelease?.let { rel ->
                val kb = if (rel.sizeBytes > 0L) " (${rel.sizeBytes / 1024} КБ)" else ""
                container.addView(actionButton("[ Скачать и установить v${rel.version}$kb ]") {
                    downloadAndInstall(rel)
                })
            }
        }

        // 6. Theme switcher
        container.addView(sectionLabel("ТЕМА ОФОРМЛЕНИЯ"))
        ThemeId.entries.forEach { id ->
            val mark = if (id == theme.id) "● " else "  "
            container.addView(actionButton("$mark${id.label}") {
                prefs.setThemeId(id)
                notifyRearPrefsChanged()
                Toast.makeText(this, "Тема применена: ${id.label}", Toast.LENGTH_SHORT).show()
                render()
            })
        }
    }

    private fun showNotificationAppPicker() {
        val currentAllowed = prefs.getNotifAllowedPackages()
        val pm = packageManager
        val pkgToLabel = LinkedHashMap<String, String>()

        // 1. All launchable installed apps
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = try {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        } catch (_: Throwable) {
            emptyList()
        }
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == packageName) continue
            val lbl = ri.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
                ?: pkg.substringAfterLast('.')
            pkgToLabel.putIfAbsent(pkg, lbl)
        }

        // 2. Also include any already-selected packages or currently active notification senders
        val extraPkgs = currentAllowed + NotificationStore.load(this).map { it.packageName }
        for (pkg in extraPkgs) {
            if (pkg == packageName || pkgToLabel.containsKey(pkg)) continue
            val lbl = try {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString().trim().takeUnless { it.isEmpty() }
                    ?: pkg.substringAfterLast('.')
            } catch (_: Throwable) {
                pkg.substringAfterLast('.')
            }
            pkgToLabel[pkg] = lbl
        }

        val entries = pkgToLabel.entries.sortedWith(
            compareByDescending<Map.Entry<String, String>> { it.key in currentAllowed }
                .thenByDescending { it.key in PRIORITY_NOTIF_PACKAGES }
                .thenBy { it.value.lowercase(ruLocale) }
        )

        if (entries.isEmpty()) {
            Toast.makeText(this, "Не удалось получить список приложений", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = entries.map { "${it.value} (${it.key.substringAfterLast('.')})" }.toTypedArray()
        val pkgs = entries.map { it.key }
        val checked = BooleanArray(entries.size) { idx -> pkgs[idx] in currentAllowed }

        AlertDialog.Builder(this)
            .setTitle("Уведомления на 2-м экране")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Сохранить") { _, _ ->
                val chosen = LinkedHashSet<String>()
                for (i in pkgs.indices) {
                    if (checked[i]) chosen.add(pkgs[i])
                }
                prefs.setNotifAllowedPackages(chosen)
                prefs.setNotifOnlySelected(chosen.isNotEmpty())
                RearNotificationListener.requestRefresh(this)
                notifyRearPrefsChanged()
                val msg = if (chosen.isNotEmpty()) {
                    "Выбрано приложений: ${chosen.size}"
                } else {
                    "Включён режим: все приложения"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                render()
            }
            .setNeutralButton("Все приложения") { _, _ ->
                prefs.setNotifOnlySelected(false)
                RearNotificationListener.requestRefresh(this)
                notifyRearPrefsChanged()
                Toast.makeText(this, "Показываются уведомления всех приложений", Toast.LENGTH_SHORT).show()
                render()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun openShizukuApp() {
        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (launch != null) {
            try {
                startActivity(launch)
                return
            } catch (_: Throwable) {
            }
        }
        Toast.makeText(this, "Откройте приложение Shizuku вручную", Toast.LENGTH_SHORT).show()
    }

    private fun openDeveloperSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in candidates) {
            try {
                startActivity(i)
                return
            } catch (_: Throwable) {
            }
        }
    }

    private fun notifyRearPrefsChanged() {
        try {
            sendBroadcast(
                Intent(RearActivity.ACTION_SYNC_PREFS)
                    .setPackage(packageName)
                    .putExtra(ThemeManager.EXTRA_THEME, prefs.getThemeId().id)
                    .putExtra(RearActivity.EXTRA_OFF_L, prefs.getSafeOffsetDp(RearPrefs.EDGE_LEFT))
                    .putExtra(RearActivity.EXTRA_OFF_T, prefs.getSafeOffsetDp(RearPrefs.EDGE_TOP))
                    .putExtra(RearActivity.EXTRA_OFF_R, prefs.getSafeOffsetDp(RearPrefs.EDGE_RIGHT))
                    .putExtra(RearActivity.EXTRA_OFF_B, prefs.getSafeOffsetDp(RearPrefs.EDGE_BOTTOM))
            )
        } catch (_: Throwable) {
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

    private fun halfButton(label: String, addEndMargin: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            text = label
            gravity = Gravity.CENTER
            minHeight = dp(40)
            isFocusable = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = ThemeManager.chipDrawable(theme, resources.displayMetrics.density)
            setTextColor(theme.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = dp(6)
                if (addEndMargin) marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }

    private fun checkUpdates() {
        if (updateBusy || bgExecutor.isShutdown) return
        updateBusy = true
        updateStatusText = "Проверка обновлений..."
        updateStatusColor = theme.textSecondary
        render()
        bgExecutor.execute {
            val res = RearUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateBusy = false
                when (res) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        availableRelease = res.release
                        updateStatusText = "● Доступна версия v${res.release.version}"
                        updateStatusColor = theme.accent
                    }
                    is UpdateCheckResult.UpToDate -> {
                        availableRelease = null
                        val latest = res.latestVersion?.let { " (последняя v$it)" } ?: ""
                        updateStatusText = "● Установлена актуальная v${res.currentVersion}$latest"
                        updateStatusColor = theme.accent
                    }
                    is UpdateCheckResult.Error -> {
                        updateStatusText = "● Ошибка проверки: ${res.message}"
                        updateStatusColor = theme.danger
                    }
                }
                render()
            }
        }
    }

    private fun downloadAndInstall(release: ReleaseInfo) {
        if (updateBusy || bgExecutor.isShutdown) return
        updateBusy = true
        updateStatusText = "Загрузка v${release.version}: 0%"
        updateStatusColor = theme.warn
        render()
        bgExecutor.execute {
            try {
                val file = RearUpdater.downloadApk(this, release, BuildConfig.VERSION_NAME) { pct ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            updateStatusText = "Загрузка v${release.version}: $pct%"
                            render()
                        }
                    }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateBusy = false
                    updateStatusText = "● APK проверен (SHA-256 OK), запуск установки..."
                    updateStatusColor = theme.accent
                    val started = RearUpdater.installApk(this, file)
                    if (!started) {
                        pendingInstallApk = file
                        Toast.makeText(this, "Разрешите установку из этого источника", Toast.LENGTH_LONG).show()
                    }
                    render()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateBusy = false
                    updateStatusText = "● Ошибка загрузки: ${e.message}"
                    updateStatusColor = theme.danger
                    render()
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_SHIZUKU = 1001
        private const val REQ_CALENDAR = 1002

        private val PRIORITY_NOTIF_PACKAGES = setOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.whatsapp",
            "ru.oneme.app",
            "com.vkontakte.android",
            "com.viber.voip",
            "com.android.mms",
            "com.google.android.apps.messaging",
            "ru.sberbankmobile",
            "com.idamob.tinkoff.android",
            "ru.alfabank.mobile.android",
            "ru.vtb24.mobilebanking.android",
            "ru.yandex.mail",
            "com.google.android.gm",
            "com.ozon.app.android",
            "com.wildberries.ru"
        )
    }
}
