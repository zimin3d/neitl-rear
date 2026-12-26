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

object RearDisplayHelper {

    private const val CATEGORY_ALL_INCLUDING_DISABLED =
        "android.hardware.display.category.ALL_INCLUDING_DISABLED"
    private const val STOCK_SUBSCREEN_PKG = "com.xiaomi.subscreencenter"

    private val SAFE_COMPONENT_REGEX = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.\$]+$")
    private val TASK_ID_REGEX = Regex("""taskId=(\d+)""")
    private val DISPLAY_ID_REGEX = Regex("""displayId=(\d+)""")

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
     * inside [packageName].
     */
    internal fun parseTaskLocationFromStackList(
        output: String,
        packageName: String,
        activitySimpleName: String
    ): TaskLocation? {
        var currentDisplayId = -1
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("RootTask") || line.startsWith("Stack")) {
                DISPLAY_ID_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                    currentDisplayId = it
                }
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

    fun isStockRearSuspendedViaShizuku(): Boolean {
        if (!hasShizukuPermission()) return false
        return try {
            val (_, out) = execShizuku(arrayOf("dumpsys", "package", STOCK_SUBSCREEN_PKG))
            out.contains("suspended=true") || out.contains("installed=false")
        } catch (_: Throwable) {
            false
        }
    }

    fun suspendStockRearAppViaShizuku(): Result<String> {
        if (!hasShizukuPermission()) return Result.failure(IllegalStateException("Нет доступа к Shizuku"))
        return try {
            val (c1, o1) = execShizuku(arrayOf("pm", "suspend", "--user", "0", STOCK_SUBSCREEN_PKG))
            execShizuku(arrayOf("am", "force-stop", STOCK_SUBSCREEN_PKG))
            if (c1 == 0 || o1.contains("suspended state: true", ignoreCase = true)) {
                Result.success("Штатная заставка приостановлена")
            } else {
                Result.failure(RuntimeException(o1.ifEmpty { "Exit $c1" }))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun restoreStockRearAppViaShizuku(): Result<String> {
        if (!hasShizukuPermission()) return Result.failure(IllegalStateException("Нет доступа к Shizuku"))
        return try {
            execShizuku(arrayOf("pm", "install-existing", "--user", "0", STOCK_SUBSCREEN_PKG))
            val (c2, o2) = execShizuku(arrayOf("pm", "unsuspend", "--user", "0", STOCK_SUBSCREEN_PKG))
            if (c2 == 0 || o2.contains("suspended state: false", ignoreCase = true)) {
                Result.success("Штатная заставка восстановлена")
            } else {
                Result.failure(RuntimeException(o2.ifEmpty { "Exit $c2" }))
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
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                break
            }
        }
        return null
    }

    /**
     * Keyguard-safe launch on [displayId]:
     * 1. Attempts direct `am start --display <displayId>`.
     * 2. If HyperOS Keyguard refuses direct secondary-display launch (task missing or on display 0),
     *    starts the activity on the front display (where `showWhenLocked=true` is accepted) and
     *    moves its stack directly onto [displayId] via `am display move-stack <taskId> <displayId>`.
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

            // Wake the secondary rear display if requested
            if (wakeDisplay && displayId != Display.DEFAULT_DISPLAY) {
                try {
                    execShizuku(arrayOf("input", "-d", displayId.toString(), "keyevent", "KEYCODE_WAKEUP"))
                } catch (_: Throwable) {
                }
            }

            // 1. Direct launch attempt
            val (code, out) = execShizuku(args)

            // 2. Verify task actually landed on target displayId (Keyguard on HyperOS 3 often refuses --display 1)
            if (displayId != Display.DEFAULT_DISPLAY) {
                val locAfterDirect = pollTaskLocation(pkg, simpleName, attempts = 4)
                if (locAfterDirect != null && locAfterDirect.displayId == displayId) {
                    // Already on Display 1; move-stack also brings it to front if covered
                    execShizuku(arrayOf("am", "display", "move-stack", locAfterDirect.taskId.toString(), displayId.toString()))
                    return Result.success("OK (display=$displayId, task=${locAfterDirect.taskId})")
                }

                // 3. Keyguard fallback: start on front display (no --display), then move stack to Display 1
                var taskId = locAfterDirect?.taskId ?: -1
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
                    taskId = pollTaskLocation(pkg, simpleName, attempts = 15)?.taskId ?: -1
                }
                if (taskId > 0) {
                    val (mvCode, mvOut) = execShizuku(
                        arrayOf("am", "display", "move-stack", taskId.toString(), displayId.toString())
                    )
                    if (mvCode == 0 && !mvOut.contains("Exception", ignoreCase = true) && !mvOut.contains("Error", ignoreCase = true)) {
                        return Result.success("OK move-stack (task=$taskId -> display=$displayId)")
                    }
                    return Result.failure(RuntimeException("move-stack failed: $mvOut"))
                }
            }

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
