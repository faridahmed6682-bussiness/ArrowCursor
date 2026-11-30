package com.farid.arrowcursor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * Non-touchable overlay that draws Vimium-style numbered badges over every
 * clickable button on screen so the user can click any button by typing its
 * number on the keyboard.
 */
class HintOverlayView(context: Context) : View(context) {

    data class HintBadge(
        val number: Int,
        val boundsInOverlay: Rect,
    )

    private var badges: List<HintBadge> = emptyList()
    private var typedPrefix: String = ""
    private var bannerPrompt: String = ""

    private val density = context.resources.displayMetrics.density

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.BLACK
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 13f * density
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val bannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(230, 24, 24, 32)
    }
    private val bannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val badgeRect = RectF()
    private val pillRect = RectF()

    fun setHints(items: List<HintBadge>, prefix: String, prompt: String) {
        badges = items
        typedPrefix = prefix
        bannerPrompt = prompt
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padH = 6f * density
        val badgeH = 22f * density
        val radius = 5f * density
        val fm = badgeTextPaint.fontMetrics
        val textOffsetY = -(fm.ascent + fm.descent) / 2f

        for (item in badges) {
            val label = item.number.toString()
            if (typedPrefix.isNotEmpty() && !label.startsWith(typedPrefix)) {
                continue
            }
            val textW = badgeTextPaint.measureText(label)
            val badgeW = maxOf(22f * density, textW + padH * 2f)
            val left = item.boundsInOverlay.left.toFloat()
                .coerceIn(2f * density, (width - badgeW - 2f * density).coerceAtLeast(2f * density))
            val top = item.boundsInOverlay.top.toFloat()
                .coerceIn(2f * density, (height - badgeH - 2f * density).coerceAtLeast(2f * density))
            badgeRect.set(left, top, left + badgeW, top + badgeH)

            badgeBgPaint.color = if (typedPrefix.isNotEmpty() && label == typedPrefix) {
                Color.rgb(76, 175, 80)
            } else {
                Color.rgb(255, 213, 79)
            }
            canvas.drawRoundRect(badgeRect, radius, radius, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, radius, radius, badgeBorderPaint)
            canvas.drawText(
                label,
                badgeRect.centerX(),
                badgeRect.centerY() + textOffsetY,
                badgeTextPaint,
            )
        }

        if (bannerPrompt.isNotEmpty()) {
            val text = if (typedPrefix.isEmpty()) {
                bannerPrompt
            } else {
                "$bannerPrompt [$typedPrefix]"
            }
            val textW = bannerTextPaint.measureText(text)
            val pillW = minOf(width - 32f * density, textW + 28f * density)
            val pillH = 34f * density
            val pillLeft = (width - pillW) / 2f
            val pillTop = 12f * density
            pillRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            val bfm = bannerTextPaint.fontMetrics
            val bOffsetY = -(bfm.ascent + bfm.descent) / 2f
            canvas.drawRoundRect(pillRect, 17f * density, 17f * density, bannerBgPaint)
            canvas.drawText(
                text,
                pillRect.centerX(),
                pillRect.centerY() + bOffsetY,
                bannerTextPaint,
            )
        }
    }
}
