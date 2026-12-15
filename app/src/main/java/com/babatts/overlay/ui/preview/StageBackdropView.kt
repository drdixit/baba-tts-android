package com.babatts.overlay.ui.preview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Draws the black stream frame and, placed by [CompositionMath.screenContentRect], a plain gray
 * stand-in for the phone screen. Fit vs Fill reads from the black bars alone; nothing decorative.
 * Zero allocations happen in [onDraw].
 */
class StageBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var screenContentNorm = CompositionMath.FRect(0f, 0f, 1f, 1f)

    private val density = resources.displayMetrics.density
    private val screenRect = RectF()

    private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF2A2D33.toInt()
    }

    private val screenEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x1FFFFFFF
    }

    fun setScreenContent(contentNorm: CompositionMath.FRect) {
        if (screenContentNorm == contentNorm) return
        screenContentNorm = contentNorm
        updateGeometry()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
    }

    private fun updateGeometry() {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        screenRect.set(
            screenContentNorm.left * w,
            screenContentNorm.top * h,
            screenContentNorm.right * w,
            screenContentNorm.bottom * h
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        canvas.drawColor(Color.BLACK)
        val cornerR = minOf(6f * density, screenRect.width().coerceAtLeast(1f) * 0.05f)
        canvas.drawRoundRect(screenRect, cornerR, cornerR, screenPaint)
        val inset = screenEdgePaint.strokeWidth * 0.5f
        canvas.drawRoundRect(
            screenRect.left + inset,
            screenRect.top + inset,
            screenRect.right - inset,
            screenRect.bottom - inset,
            cornerR,
            cornerR,
            screenEdgePaint
        )
    }
}
