package com.neitl.rear.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

enum class MediaIconKind {
    PREV, PLAY, PAUSE, NEXT
}

/**
 * Crisp vector-drawn monochrome media icons so Android's color emoji font never
 * replaces playback glyphs with oversized blue boxes on the rear screen.
 */
class MediaIconDrawable(
    private val kind: MediaIconKind,
    color: Int,
    private val sizePx: Int
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    private val path = Path()

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val s = minOf(w, h)
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val half = s * 0.34f
        val barW = (s * 0.12f).coerceAtLeast(2f)

        path.reset()
        when (kind) {
            MediaIconKind.PLAY -> {
                val left = cx - half * 0.72f
                val right = cx + half * 0.95f
                path.moveTo(left, cy - half)
                path.lineTo(right, cy)
                path.lineTo(left, cy + half)
                path.close()
                canvas.drawPath(path, paint)
            }
            MediaIconKind.PAUSE -> {
                val gap = s * 0.11f
                canvas.drawRoundRect(
                    cx - gap - barW, cy - half,
                    cx - gap, cy + half,
                    barW * 0.3f, barW * 0.3f, paint
                )
                canvas.drawRoundRect(
                    cx + gap, cy - half,
                    cx + gap + barW, cy + half,
                    barW * 0.3f, barW * 0.3f, paint
                )
            }
            MediaIconKind.PREV -> {
                val barLeft = cx - half
                canvas.drawRoundRect(
                    barLeft, cy - half * 0.9f,
                    barLeft + barW, cy + half * 0.9f,
                    barW * 0.3f, barW * 0.3f, paint
                )
                val triLeft = barLeft + barW + s * 0.05f
                val triRight = cx + half
                path.moveTo(triRight, cy - half * 0.9f)
                path.lineTo(triLeft, cy)
                path.lineTo(triRight, cy + half * 0.9f)
                path.close()
                canvas.drawPath(path, paint)
            }
            MediaIconKind.NEXT -> {
                val barRight = cx + half
                canvas.drawRoundRect(
                    barRight - barW, cy - half * 0.9f,
                    barRight, cy + half * 0.9f,
                    barW * 0.3f, barW * 0.3f, paint
                )
                val triLeft = cx - half
                val triRight = barRight - barW - s * 0.05f
                path.moveTo(triLeft, cy - half * 0.9f)
                path.lineTo(triRight, cy)
                path.lineTo(triLeft, cy + half * 0.9f)
                path.close()
                canvas.drawPath(path, paint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
