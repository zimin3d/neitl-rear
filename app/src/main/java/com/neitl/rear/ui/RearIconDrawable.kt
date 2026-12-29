package com.neitl.rear.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

enum class RearIconKind {
    OVERVIEW,
    MUSIC,
    BELL,
    CALENDAR,
    ALARM,
    VOLUME,
    CLOSE,
    PHONE
}

/**
 * Clean geometric monochrome vector icons drawn on Canvas so tabs and cards
 * render razor-sharp on the 450dpi rear OLED display in any NEITL theme color.
 */
class RearIconDrawable(
    private val kind: RearIconKind,
    color: Int,
    private val sizePx: Int
) : Drawable() {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val rect = RectF()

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
        val sw = (s * 0.095f).coerceAtLeast(2f)
        strokePaint.strokeWidth = sw

        when (kind) {
            RearIconKind.OVERVIEW -> drawOverviewGrid(canvas, cx, cy, s, sw)
            RearIconKind.MUSIC -> drawMusicNote(canvas, cx, cy, s, sw)
            RearIconKind.BELL -> drawBell(canvas, cx, cy, s)
            RearIconKind.CALENDAR -> drawCalendar(canvas, cx, cy, s, sw)
            RearIconKind.ALARM -> drawAlarmClock(canvas, cx, cy, s)
            RearIconKind.VOLUME -> drawVolume(canvas, cx, cy, s)
            RearIconKind.CLOSE -> drawClose(canvas, cx, cy, s)
            RearIconKind.PHONE -> drawPhone(canvas, cx, cy, s)
        }
    }

    private fun drawOverviewGrid(canvas: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val half = s * 0.34f
        val gap = s * 0.07f
        val r = s * 0.08f
        val cell = half - gap * 0.5f

        // Top-left
        rect.set(cx - half, cy - half, cx - half + cell, cy - half + cell)
        canvas.drawRoundRect(rect, r, r, strokePaint)
        // Top-right
        rect.set(cx + gap * 0.5f, cy - half, cx + half, cy - half + cell)
        canvas.drawRoundRect(rect, r, r, strokePaint)
        // Bottom-left
        rect.set(cx - half, cy + gap * 0.5f, cx - half + cell, cy + half)
        canvas.drawRoundRect(rect, r, r, strokePaint)
        // Bottom-right (accented solid tile for crisp visual anchor)
        rect.set(cx + gap * 0.5f + sw * 0.15f, cy + gap * 0.5f + sw * 0.15f, cx + half - sw * 0.15f, cy + half - sw * 0.15f)
        canvas.drawRoundRect(rect, r, r, fillPaint)
    }

    private fun drawMusicNote(canvas: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val leftStemX = cx - s * 0.11f
        val rightStemX = cx + s * 0.25f
        val topLeftY = cy - s * 0.24f
        val topRightY = cy - s * 0.33f
        val leftHeadY = cy + s * 0.24f
        val rightHeadY = cy + s * 0.17f

        // Stems
        canvas.drawLine(leftStemX, topLeftY, leftStemX, leftHeadY, strokePaint)
        canvas.drawLine(rightStemX, topRightY, rightStemX, rightHeadY, strokePaint)

        // Angled top beam
        path.reset()
        val beamH = (sw * 1.45f)
        path.moveTo(leftStemX - sw * 0.45f, topLeftY)
        path.lineTo(rightStemX + sw * 0.45f, topRightY)
        path.lineTo(rightStemX + sw * 0.45f, topRightY + beamH)
        path.lineTo(leftStemX - sw * 0.45f, topLeftY + beamH)
        path.close()
        canvas.drawPath(path, fillPaint)

        // Note heads
        val rx = s * 0.125f
        val ry = s * 0.095f
        rect.set(leftStemX - rx * 1.75f, leftHeadY - ry, leftStemX + sw * 0.35f, leftHeadY + ry)
        canvas.drawOval(rect, fillPaint)
        rect.set(rightStemX - rx * 1.75f, rightHeadY - ry, rightStemX + sw * 0.35f, rightHeadY + ry)
        canvas.drawOval(rect, fillPaint)
    }

    private fun drawBell(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val topY = cy - s * 0.30f
        val baseY = cy + s * 0.20f
        val halfW = s * 0.31f
        val neckW = s * 0.21f

        // Classic clean bell dome + flared rim
        path.reset()
        path.moveTo(cx - halfW, baseY)
        path.lineTo(cx - neckW, baseY - s * 0.12f)
        path.cubicTo(
            cx - neckW, topY,
            cx + neckW, topY,
            cx + neckW, baseY - s * 0.12f
        )
        path.lineTo(cx + halfW, baseY)
        path.close()
        canvas.drawPath(path, strokePaint)

        // Top loop nub
        canvas.drawLine(cx, topY - s * 0.08f, cx, topY - s * 0.01f, strokePaint)

        // Clapper arc at bottom
        val clapR = s * 0.09f
        rect.set(cx - clapR, baseY - clapR * 0.2f, cx + clapR, baseY + clapR * 1.4f)
        canvas.drawArc(rect, 15f, 150f, false, strokePaint)
    }

    private fun drawClose(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val d = s * 0.24f
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, strokePaint)
        canvas.drawLine(cx + d, cy - d, cx - d, cy + d, strokePaint)
    }

    private fun drawPhone(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val half = s * 0.30f
        path.reset()
        path.moveTo(cx - half * 0.85f, cy - half * 0.35f)
        path.quadTo(cx - half * 0.85f, cy + half * 0.85f, cx + half * 0.35f, cy + half * 0.85f)
        path.lineTo(cx + half * 0.85f, cy + half * 0.45f)
        path.lineTo(cx + half * 0.45f, cy + half * 0.12f)
        path.lineTo(cx + half * 0.18f, cy + half * 0.30f)
        path.quadTo(cx - half * 0.18f, cy + half * 0.18f, cx - half * 0.30f, cy - half * 0.18f)
        path.lineTo(cx - half * 0.12f, cy - half * 0.45f)
        path.lineTo(cx - half * 0.45f, cy - half * 0.85f)
        path.close()
        canvas.drawPath(path, strokePaint)
    }

    private fun drawCalendar(canvas: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val halfW = s * 0.35f
        val topY = cy - s * 0.27f
        val botY = cy + s * 0.35f
        val r = s * 0.10f

        // Outer calendar card
        rect.set(cx - halfW, topY, cx + halfW, botY)
        canvas.drawRoundRect(rect, r, r, strokePaint)

        // Top binding pegs
        val pegY1 = topY - s * 0.09f
        val pegY2 = topY + s * 0.07f
        canvas.drawLine(cx - halfW * 0.48f, pegY1, cx - halfW * 0.48f, pegY2, strokePaint)
        canvas.drawLine(cx + halfW * 0.48f, pegY1, cx + halfW * 0.48f, pegY2, strokePaint)

        // Header divider
        val divY = topY + s * 0.21f
        canvas.drawLine(cx - halfW + sw * 0.3f, divY, cx + halfW - sw * 0.3f, divY, strokePaint)

        // 2x3 mini date dots inside
        val dotR = (s * 0.042f).coerceAtLeast(1.5f)
        val row1Y = divY + (botY - divY) * 0.36f
        val row2Y = divY + (botY - divY) * 0.70f
        val xs = floatArrayOf(cx - halfW * 0.46f, cx, cx + halfW * 0.46f)
        for (x in xs) {
            canvas.drawCircle(x, row1Y, dotR, fillPaint)
            canvas.drawCircle(x, row2Y, dotR, fillPaint)
        }
    }

    private fun drawAlarmClock(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val r = s * 0.30f
        val clockCy = cy + s * 0.04f

        // Clock body circle
        canvas.drawCircle(cx, clockCy, r, strokePaint)

        // Top twin bell arcs
        canvas.drawLine(
            cx - r * 0.95f, clockCy - r * 0.78f,
            cx - r * 0.45f, clockCy - r * 1.18f,
            strokePaint
        )
        canvas.drawLine(
            cx + r * 0.95f, clockCy - r * 0.78f,
            cx + r * 0.45f, clockCy - r * 1.18f,
            strokePaint
        )

        // Clock hands (vertical + right-down)
        canvas.drawLine(cx, clockCy, cx, clockCy - r * 0.54f, strokePaint)
        canvas.drawLine(cx, clockCy, cx + r * 0.42f, clockCy + r * 0.24f, strokePaint)

        // Tiny feet
        canvas.drawLine(
            cx - r * 0.55f, clockCy + r * 0.86f,
            cx - r * 0.80f, clockCy + r * 1.12f,
            strokePaint
        )
        canvas.drawLine(
            cx + r * 0.55f, clockCy + r * 0.86f,
            cx + r * 0.80f, clockCy + r * 1.12f,
            strokePaint
        )
    }

    private fun drawVolume(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        // Speaker cone
        path.reset()
        val left = cx - s * 0.34f
        val coneMid = cx - s * 0.16f
        val coneRight = cx + s * 0.04f
        path.moveTo(left, cy - s * 0.12f)
        path.lineTo(coneMid, cy - s * 0.12f)
        path.lineTo(coneRight, cy - s * 0.28f)
        path.lineTo(coneRight, cy + s * 0.28f)
        path.lineTo(coneMid, cy + s * 0.12f)
        path.lineTo(left, cy + s * 0.12f)
        path.close()
        canvas.drawPath(path, fillPaint)

        // Two sound wave arcs
        val r1 = s * 0.15f
        rect.set(coneRight - r1 * 0.5f, cy - r1, coneRight + r1 * 1.1f, cy + r1)
        canvas.drawArc(rect, -42f, 84f, false, strokePaint)

        val r2 = s * 0.28f
        rect.set(coneRight - r2 * 0.4f, cy - r2, coneRight + r2 * 1.1f, cy + r2)
        canvas.drawArc(rect, -46f, 92f, false, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
