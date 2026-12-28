package com.neitl.rear.display

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import com.neitl.rear.ui.RearActivity
import com.neitl.rear.ui.ThemeManager
import rikka.shizuku.Shizuku

data class DisplayDescriptor(
    val displayId: Int,
    val name: String,
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val state: Int
)

data class TaskLocation(
    val taskId: Int,
    val displayId: Int
)

enum class PanelLocation {
    REAR,
    MAIN,
    DISPLACED,
    NOWHERE
}

object RearDisplayHelper {

    private const val CATEGORY_ALL_INCLUDING_DISABLED =
        "android.hardware.display.category.ALL_INCLUDING_DISABLED"
    private const val STOCK_SUBSCREEN_PKG = "com.xiaomi.subscreencenter"
    private const val XIAOMI_17_PRO_REAR_PHYS_SUFFIX = "332"

    private val SAFE_COMPONENT_REGEX = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.\$]+$")
    private val TASK_ID_REGEX = Regex("""taskId=(\d+)""")
    private val DISPLAY_ID_REGEX = Regex("""\b(?:displayId|display)=(\d+)""")
    private val PHYS_DISPLAY_ID_REGEX = Regex("""mDisplayId=(\d+)""")
    private val PHYS_DEVICE_LOCAL_REGEX = Regex("""local:(\d+)""")
    private val SF_DISPLAY_HEADER_REGEX = Regex(
        """Display (\d+) (?:\((active|inactive)\) HWC layers:|HWC layers \(top to bottom\):)"""
    )
    private val SF_LAYER_LINE_REGEX = Regex("""^\s*\S+#\d+[ \t\r]*$""", RegexOption.MULTILINE)

    @Volatile
    private var cachedRearPhysicalId: String? = null

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasShizukuPermission(): Boolean {
        if (!isShizukuAvailable()) return false
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    fun listDisplays(context: Context): List<DisplayDescriptor> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: return emptyList()
        val raw = LinkedHashMap<Int, Display>()
        dm.displays?.forEach { raw[it.displayId] = it }
        dm.getDisplays(CATEGORY_ALL_INCLUDING_DISABLED)?.forEach { raw[it.displayId] = it }
        return raw.values.map { d ->
            val metrics = DisplayMetrics()
            d.getRealMetrics(metrics)
            DisplayDescriptor(
                displayId = d.displayId,
                name = d.name ?: "Display #${d.displayId}",
                widthPx = metrics.widthPixels,
                heightPx = metrics.heightPixels,
                densityDpi = metrics.densityDpi,
                state = d.state
            )
        }.sortedBy { it.displayId }
    }

    fun pickRearDisplay(displays: List<DisplayDescriptor>): DisplayDescriptor? {
        return displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
    }

    fun findRearDisplayObject(context: Context, preferredDisplayId: Int? = null): Display? {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
        val candidates = LinkedHashMap<Int, Display>()
        dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.forEach { candidates[it.displayId] = it }
        dm.displays?.forEach { candidates[it.displayId] = it }
        dm.getDisplays(CATEGORY_ALL_INCLUDING_DISABLED)?.forEach { candidates[it.displayId] = it }
        if (preferredDisplayId != null && candidates.containsKey(preferredDisplayId)) {
            return candidates[preferredDisplayId]
        }
        return candidates.values.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
    }

    fun launchViaActivityOptions(context: Context, displayId: Int, themeId: String): Result<String> {
        return try {
            val intent = Intent(context, RearActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                putExtra(ThemeManager.EXTRA_THEME, themeId)
            }
            val opts = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            context.startActivity(intent, opts.toBundle())
            Result.success("Запущено нативно на displayId=$displayId")
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    internal fun buildStartActivityArgs(displayId: Int, component: String): Array<String> {
        require(displayId >= 0) { "Invalid displayId: $displayId" }
        val clean = component.trim()
        require(SAFE_COMPONENT_REGEX.matches(clean)) { "Unsafe component name" }
        return arrayOf(
            "am",
            "start",
            "--display",
            displayId.toString(),
            "-n",
            clean
        )
    }

    internal fun buildStartActivityNoAnimArgs(displayId: Int, component: String): Array<String> {
        require(displayId >= 0) { "Invalid displayId: $displayId" }
        val clean = component.trim()
        require(SAFE_COMPONENT_REGEX.matches(clean)) { "Unsafe component name" }
        return arrayOf(
            "am",
            "start",
            "--activity-no-animation",
            "-f",
            "0x10020000",
            "--display",
            displayId.toString(),
            "-n",
            clean
        )
    }

    /**
     * Parses `am stack list` output to find the taskId and current displayId of [activitySimpleName]
     * inside [packageName]. Supports both `displayId=` and `display=` headers across Android/HyperOS.
     */
    internal fun parseTaskLocationFromStackList(
        output: String,
        packageName: String,
        activitySimpleName: String
    ): TaskLocation? {
        var currentDisplayId = -1
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            DISPLAY_ID_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                currentDisplayId = it
            }
            if (line.contains(packageName) && line.contains(activitySimpleName)) {
                val tid = TASK_ID_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (tid != null && tid > 0) {
                    return TaskLocation(taskId = tid, displayId = currentDisplayId)
                }
            }
        }
        return null
    }

    /**
     * Extracts the physical display ID (e.g. `4630946949513469332`) for logical [displayId]
     * from `dumpsys display | grep -E 'mDisplayId=|mPrimaryDisplayDevice='`.
     */
    internal fun parseRearPhysicalId(dumpsysDisplayOutput: String, displayId: Int): String? {
        var currentLogical = -1
        for (rawLine in dumpsysDisplayOutput.lineSequence()) {
            val line = rawLine.trim()
            PHYS_DISPLAY_ID_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                currentLogical = it
            }
            if (currentLogical == displayId && line.contains("mPrimaryDisplayDevice=")) {
                PHYS_DEVICE_LOCAL_REGEX.find(line)?.groupValues?.getOrNull(1)?.let {
                    return it
                }
            }
        }
        return null
    }

    /**
     * Parses `dumpsys SurfaceFlinger` HWC layers to determine where [activitySimpleName]
     * is currently compositing:
     * - [PanelLocation.MAIN] if compositing on a non-rear display (stranded on front)
     * - [PanelLocation.REAR] if compositing on the rear display
     * - [PanelLocation.DISPLACED] if rear display is active with other layers (e.g. stock screensaver)
     * - [PanelLocation.NOWHERE] if rear display is inactive/dark or SurfaceFlinger had no match
     */
    internal fun parsePanelWhereFromSurfaceFlinger(
        dump: String,
        rearPhysicalId: String?,
        packageName: String,
        activitySimpleName: String
    ): PanelLocation {
        if (!dump.contains("HWC layers")) return PanelLocation.NOWHERE
        val matches = SF_DISPLAY_HEADER_REGEX.findAll(dump).toList()
        if (matches.isEmpty()) return PanelLocation.NOWHERE

        var foundOnMain = false
        var foundOnRear = false
        var rearHasAnyLayer = false
        var rearIsActive = false

        for (i in matches.indices) {
            val m = matches[i]
            val physId = m.groupValues[1]
            val activeState = m.groupValues[2]
            val start = m.range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else dump.length
            val section = dump.substring(start, end)

            val isRear = if (rearPhysicalId != null) {
                physId == rearPhysicalId
            } else {
                physId.endsWith(XIAOMI_17_PRO_REAR_PHYS_SUFFIX)
            }

            if (isRear) {
                val hasLayer = SF_LAYER_LINE_REGEX.containsMatchIn(section)
                if (hasLayer) rearHasAnyLayer = true
                if (activeState == "active" || (activeState.isEmpty() && hasLayer)) {
                    rearIsActive = true
                }
            }

            val hasPanel = section.lineSequence().any { line ->
                line.contains(packageName) && line.contains(activitySimpleName)
            }
            if (hasPanel) {
                if (isRear) foundOnRear = true else foundOnMain = true
            }
        }

        return when {
            foundOnMain -> PanelLocation.MAIN
            foundOnRear -> PanelLocation.REAR
            rearHasAnyLayer && rearIsActive -> PanelLocation.DISPLACED
            else -> PanelLocation.NOWHERE
        }
    }

    private fun execShizuku(args: Array<String>): Pair<Int, String> {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
        val proc = method.invoke(null, args, null, null) as Process
        val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
        val err = proc.errorStream.bufferedReader().use { it.readText().trim() }
        val code = proc.waitFor()
        val combined = when {
            out.isNotEmpty() && err.isNotEmpty() -> "$out\n$err"
            out.isNotEmpty() -> out
            else -> err
        }
        return code to combined
    }

    private fun resolveRearPhysicalIdViaShizuku(displayId: Int): String? {
        cachedRearPhysicalId?.let { return it }
        return try {
            val (_, out) = execShizuku(
                arrayOf("sh", "-c", "dumpsys display | grep -E 'mDisplayId=|mPrimaryDisplayDevice='")
            )
            parseRearPhysicalId(out, displayId)?.also { cachedRearPhysicalId = it }
        } catch (_: Throwable) {
            null
        }
    }

    fun detectPanelWhereViaShizuku(displayId: Int, component: String): PanelLocation {
        if (!hasShizukuPermission()) return PanelLocation.NOWHERE
        return try {
            val pkg = component.substringBefore('/')
            val simpleName = component.substringAfterLast('.')
            val rearPhys = resolveRearPhysicalIdViaShizuku(displayId)
            val (_, sfDump) = execShizuku(arrayOf("dumpsys", "SurfaceFlinger"))
            parsePanelWhereFromSurfaceFlinger(sfDump, rearPhys, pkg, simpleName)
        } catch (_: Throwable) {
            PanelLocation.NOWHERE
        }
    }

    fun findTaskLocationViaShizuku(component: String): TaskLocation? {
        if (!hasShizukuPermission()) return null
        return try {
            val pkg = component.substringBefore('/')
            val simpleName = component.substringAfterLast('.')
            val (_, stackOut) = execShizuku(arrayOf("am", "stack", "list"))
            parseTaskLocationFromStackList(stackOut, pkg, simpleName)
        } catch (_: Throwable) {
            null
        }
    }

    fun isCameraForegroundViaShizuku(): Boolean {
        if (!hasShizukuPermission()) return false
        return try {
            val (_, out) = execShizuku(
                arrayOf("sh", "-c", "dumpsys activity activities | grep -m1 topResumedActivity")
            )
            out.contains("com.android.camera")
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Checks locally via PackageManager (works even when Shizuku is NOT running) whether
     * `com.xiaomi.subscreencenter` is currently installed/visible for user 0.
     */
    fun isStockRearInstalledLocally(context: Context): Boolean {
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(STOCK_SUBSCREEN_PKG, 0)
            info.applicationInfo?.enabled != false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns true if `com.xiaomi.subscreencenter` is either uninstalled for user 0
     * or suspended for user 0.
     */
    fun isStockRearDisabledViaShizuku(): Boolean {
        if (!hasShizukuPermission()) return false
        return try {
            val (_, listOut) = execShizuku(
                arrayOf("pm", "list", "packages", "--user", "0", STOCK_SUBSCREEN_PKG)
            )
            val isInstalledForUser0 = listOut.lineSequence().any {
                it.trim() == "package:$STOCK_SUBSCREEN_PKG"
            }
            if (!isInstalledForUser0) return true

            val (_, dumpOut) = execShizuku(arrayOf("dumpsys", "package", STOCK_SUBSCREEN_PKG))
            val user0Line = dumpOut.lineSequence().firstOrNull { it.contains("User 0:") }.orEmpty()
            user0Line.contains("suspended=true") || user0Line.contains("installed=false")
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Hides `com.xiaomi.subscreencenter` for user 0 (reversible 1-tap via `pm install-existing`).
     * Tries `pm uninstall -k --user 0` first because HyperOS 3's secondary home launcher ignores
     * `pm suspend`; falls back to `pm suspend` + `am force-stop` if uninstall is denied.
     */
    fun disableStockRearAppViaShizuku(): Result<String> {
        if (!hasShizukuPermission()) return Result.failure(IllegalStateException("Нет доступа к Shizuku"))
        return try {
            val (uCode, uOut) = execShizuku(
                arrayOf("pm", "uninstall", "-k", "--user", "0", STOCK_SUBSCREEN_PKG)
            )
            if (uCode == 0 || uOut.contains("Success", ignoreCase = true) || isStockRearDisabledViaShizuku()) {
                return Result.success("Штатная заставка скрыта для user 0")
            }

            val (sCode, sOut) = execShizuku(
                arrayOf("pm", "suspend", "--user", "0", STOCK_SUBSCREEN_PKG)
            )
            execShizuku(arrayOf("am", "force-stop", STOCK_SUBSCREEN_PKG))
            if (sCode == 0 || sOut.contains("suspended state: true", ignoreCase = true)) {
                Result.success("Штатная заставка приостановлена")
            } else {
                Result.failure(RuntimeException(uOut.ifEmpty { sOut.ifEmpty { "Exit $uCode/$sCode" } }))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun restoreStockRearAppViaShizuku(): Result<String> {
        if (!hasShizukuPermission()) return Result.failure(IllegalStateException("Нет доступа к Shizuku"))
        return try {
            val (c1, o1) = execShizuku(
                arrayOf("pm", "install-existing", "--user", "0", STOCK_SUBSCREEN_PKG)
            )
            val (c2, o2) = execShizuku(
                arrayOf("pm", "unsuspend", "--user", "0", STOCK_SUBSCREEN_PKG)
            )
            if (c1 == 0 || c2 == 0 ||
                o1.contains("installed for user", ignoreCase = true) ||
                o2.contains("suspended state: false", ignoreCase = true)
            ) {
                Result.success("Штатная заставка Xiaomi восстановлена")
            } else {
                Result.failure(RuntimeException(o1.ifEmpty { o2.ifEmpty { "Exit $c1/$c2" } }))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun pollTaskLocation(pkg: String, simpleName: String, attempts: Int = 15): TaskLocation? {
        for (i in 0 until attempts) {
            val (_, stackOut) = execShizuku(arrayOf("am", "stack", "list"))
            val loc = parseTaskLocationFromStackList(stackOut, pkg, simpleName)
            if (loc != null) return loc
            try {
                Thread.sleep(60L)
            } catch (_: InterruptedException) {
                break
            }
        }
        return null
    }

    private fun wakeDisplayQuietly(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) return
        try {
            execShizuku(arrayOf("input", "-d", displayId.toString(), "keyevent", "KEYCODE_WAKEUP"))
        } catch (_: Throwable) {
        }
    }

    /**
     * Keyguard-safe, SurfaceFlinger-verified placement on [displayId]:
     * 1. Attempts direct `am start --display <displayId>`.
     * 2. Verifies via `am stack list` + `dumpsys SurfaceFlinger` that the activity is actually
     *    placed on [displayId] (not refused by Keyguard or stranded on Display 0).
     * 3. If refused or stranded on Display 0, starts on front (where `showWhenLocked=true` works)
     *    and moves its stack directly onto [displayId] via `am display move-stack <taskId> <displayId>`,
     *    re-issuing the move if SurfaceFlinger still reports it on MAIN.
     * 4. Wakes [displayId] ONLY when [wakeDisplay] is true (silent keep-alive leaves rear dark).
     */
    fun launchOnDisplayViaShizuku(
        displayId: Int,
        component: String,
        wakeDisplay: Boolean = true,
        noAnimation: Boolean = false
    ): Result<String> {
        if (!hasShizukuPermission()) {
            return Result.failure(IllegalStateException("Нет доступа к Shizuku"))
        }
        return try {
            val args = if (noAnimation) {
                buildStartActivityNoAnimArgs(displayId, component)
            } else {
                buildStartActivityArgs(displayId, component)
            }
            val pkg = component.substringBefore('/')
            val simpleName = component.substringAfterLast('.')

            // 1. Direct launch attempt onto target display
            val (code, out) = execShizuku(args)

            if (displayId != Display.DEFAULT_DISPLAY) {
                var loc = pollTaskLocation(pkg, simpleName, attempts = 6)
                var where = detectPanelWhereViaShizuku(displayId, component)

                if (loc != null && loc.displayId == displayId && where == PanelLocation.REAR) {
                    if (wakeDisplay) wakeDisplayQuietly(displayId)
                    return Result.success("OK (display=$displayId, task=${loc.taskId})")
                }

                // 2. If direct launch was refused by Keyguard (no task), start on front then move
                var taskId = loc?.taskId ?: -1
                if (taskId <= 0) {
                    execShizuku(
                        arrayOf(
                            "am",
                            "start",
                            "--activity-no-animation",
                            "-f",
                            "0x10020000",
                            "-n",
                            component
                        )
                    )
                    loc = pollTaskLocation(pkg, simpleName, attempts = 15)
                    taskId = loc?.taskId ?: -1
                }

                // 3. Move task onto rear display (also brings it to top if displaced)
                if (taskId > 0) {
                    val (mvCode, mvOut) = execShizuku(
                        arrayOf("am", "display", "move-stack", taskId.toString(), displayId.toString())
                    )
                    where = detectPanelWhereViaShizuku(displayId, component)
                    if (where == PanelLocation.MAIN) {
                        // HyperOS sometimes leaves the surface compositing on Display 0 on first move
                        execShizuku(
                            arrayOf("am", "display", "move-stack", taskId.toString(), displayId.toString())
                        )
                    }
                    if (wakeDisplay) wakeDisplayQuietly(displayId)
                    if (mvCode == 0 &&
                        !mvOut.contains("Exception", ignoreCase = true) &&
                        !mvOut.contains("Error", ignoreCase = true)
                    ) {
                        return Result.success("OK move-stack (task=$taskId -> display=$displayId)")
                    }
                    return Result.failure(RuntimeException("move-stack failed: $mvOut"))
                }
            }

            if (wakeDisplay) wakeDisplayQuietly(displayId)
            if (code == 0) {
                Result.success(out.ifEmpty { "OK (display=$displayId)" })
            } else {
                Result.failure(RuntimeException(out.ifEmpty { "Exit $code" }))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
