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

object RearDisplayHelper {

    private const val CATEGORY_ALL_INCLUDING_DISABLED =
        "android.hardware.display.category.ALL_INCLUDING_DISABLED"

    private val SAFE_COMPONENT_REGEX = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.\$]+$")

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

    /**
     * Native Android launch without Shizuku or root using ActivityOptions.setLaunchDisplayId().
     */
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

    fun isCameraForegroundViaShizuku(): Boolean {
        if (!hasShizukuPermission()) return false
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val proc = method.invoke(
                null,
                arrayOf("sh", "-c", "dumpsys activity activities | grep -m1 topResumedActivity"),
                null,
                null
            ) as Process
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out.contains("com.android.camera")
        } catch (_: Throwable) {
            false
        }
    }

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
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            // Wake the secondary rear display before launching activity on it
            if (wakeDisplay && displayId != Display.DEFAULT_DISPLAY) {
                try {
                    val wakeArgs = arrayOf("input", "-d", displayId.toString(), "keyevent", "KEYCODE_WAKEUP")
                    val wakeProc = method.invoke(null, wakeArgs, null, null) as Process
                    wakeProc.waitFor()
                } catch (_: Throwable) {
                }
            }
            val proc = method.invoke(null, args, null, null) as Process
            val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
            val err = proc.errorStream.bufferedReader().use { it.readText().trim() }
            val code = proc.waitFor()
            if (code == 0) {
                Result.success(out.ifEmpty { "OK (display=$displayId)" })
            } else {
                Result.failure(RuntimeException(err.ifEmpty { out.ifEmpty { "Exit $code" } }))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
