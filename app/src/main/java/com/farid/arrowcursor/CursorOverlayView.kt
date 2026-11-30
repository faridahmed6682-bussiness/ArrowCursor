package com.farid.arrowcursor

import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.view.View

class CursorOverlayView(context: Context) : View(context) {

    var cursorX: Float
    var cursorY: Float
    var cursorSizeDp: Float = 36f
        set(value) {
            field = value
            invalidate()
        }
    var cursorColor: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }
    var isDragging: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = 2f
    }

    private val dragRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(0, 229, 255)
        strokeWidth = 3f * Resources.getSystem().displayMetrics.density
    }

    private val pointerPath = Path()
    private val pointerMatrix = Matrix()

    init {
        setBackgroundColor(Color.TRANSPARENT)
        val metrics = Resources.getSystem().displayMetrics
        cursorX = metrics.widthPixels / 2f
        cursorY = metrics.heightPixels / 2f
    }

    private fun boundsWidth(): Float {
        return if (width > 0) width.toFloat() else Resources.getSystem().displayMetrics.widthPixels.toFloat()
    }

    private fun boundsHeight(): Float {
        return if (height > 0) height.toFloat() else Resources.getSystem().displayMetrics.heightPixels.toFloat()
    }

    fun moveBy(dx: Float, dy: Float) {
        cursorX = (cursorX + dx).coerceIn(0f, boundsWidth())
        cursorY = (cursorY + dy).coerceIn(0f, boundsHeight())
        invalidate()
    }

    fun moveTo(x: Float, y: Float) {
        cursorX = x.coerceIn(0f, boundsWidth())
        cursorY = y.coerceIn(0f, boundsHeight())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isDragging) {
            val radius = (cursorSizeDp * 0.42f).coerceAtLeast(12f) *
                resources.displayMetrics.density / 2f
            canvas.drawCircle(cursorX, cursorY, radius, dragRingPaint)
        }
        val scale = cursorSizeDp / 28f
        pointerPath.reset()
        pointerPath.moveTo(0f, 0f)
        pointerPath.lineTo(0f, 28f)
        pointerPath.lineTo(6f, 21.5f)
        pointerPath.lineTo(9.5f, 29f)
        pointerPath.lineTo(12f, 27.8f)
        pointerPath.lineTo(8.8f, 20.2f)
        pointerPath.lineTo(15.5f, 20.2f)
        pointerPath.close()
        // Scale the 20x28 box to the requested size, then translate to the cursor position.
        pointerMatrix.reset()
        pointerMatrix.setScale(scale, scale)
        pointerMatrix.postTranslate(cursorX, cursorY)
        pointerPath.transform(pointerMatrix)
        fillPaint.color = cursorColor
        canvas.drawPath(pointerPath, fillPaint)
        canvas.drawPath(pointerPath, outlinePaint)
    }
}
