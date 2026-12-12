package com.neitl.rear.display

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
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

    fun launchOnDisplayViaShizuku(displayId: Int, component: String): Result<String> {
        if (!hasShizukuPermission()) {
            return Result.failure(IllegalStateException("Нет доступа к Shizuku"))
        }
        return try {
            val args = buildStartActivityArgs(displayId, component)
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
