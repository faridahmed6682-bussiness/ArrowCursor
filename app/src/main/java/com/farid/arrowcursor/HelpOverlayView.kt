package com.farid.arrowcursor

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Floating, non-focusable shortcut cheatsheet overlay toggled via F1 or Alt+/.
 */
class HelpOverlayView(context: Context) : FrameLayout(context) {

    init {
        val density = context.resources.displayMetrics.density
        setBackgroundColor(Color.argb(140, 0, 0, 0))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 28, 30, 38))
                cornerRadius = 16f * density
                setStroke((1.5f * density).toInt(), Color.argb(120, 120, 160, 255))
            }
        }

        val title = TextView(context).apply {
            text = context.getString(R.string.help_overlay_title)
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, (10 * density).toInt())
        }
        card.addView(title)

        val entries = listOf(
            "↑ ↓ ← →" to context.getString(R.string.keymap_move_pointer),
            "Shift + ↑↓←→" to context.getString(R.string.keymap_fine_step),
            "Ctrl + ↑↓←→" to context.getString(R.string.keymap_scroll),
            "Space / Enter" to context.getString(R.string.keymap_click),
            "Space (0.5s)" to context.getString(R.string.keymap_long_press),
            "Alt + G / F8" to context.getString(R.string.keymap_drag_mode),
            "Ctrl + = / -" to context.getString(R.string.keymap_zoom),
            "Alt + F" to context.getString(R.string.keymap_hint_mode),
            "Alt + 1..5" to context.getString(R.string.keymap_screen_jump),
            "Esc / Alt + ←" to context.getString(R.string.keymap_back),
            "Alt + H / R / D" to context.getString(R.string.keymap_home_recents_drawer),
            "Alt + N / Q" to context.getString(R.string.keymap_notif_quick),
            "Alt + S / L" to context.getString(R.string.keymap_screenshot_lock),
            "Enter / Ctrl+Enter" to context.getString(R.string.keymap_send),
            "Alt + Enter" to context.getString(R.string.keymap_click_while_typing),
            "Alt+Shift / Ctrl+B" to context.getString(R.string.keymap_switch_language),
            "F9 / Ctrl+Shift+M" to context.getString(R.string.keymap_toggle_cursor),
        )

        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        for ((key, desc) in entries) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
            }
            val keyTv = TextView(context).apply {
                text = key
                setTextColor(Color.rgb(255, 213, 79))
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    0.95f,
                )
            }
            val descTv = TextView(context).apply {
                text = desc
                setTextColor(Color.rgb(230, 232, 240))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1.25f,
                )
            }
            row.addView(keyTv)
            row.addView(descTv)
            listContainer.addView(row)
        }

        val scrollView = ScrollView(context).apply {
            addView(listContainer)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        card.addView(scrollView)

        val footer = TextView(context).apply {
            text = context.getString(R.string.help_overlay_footer)
            setTextColor(Color.rgb(160, 175, 200))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, (10 * density).toInt(), 0, 0)
        }
        card.addView(footer)

        val cardParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ).apply {
            val margin = (20 * density).toInt()
            setMargins(margin, margin, margin, margin)
        }
        addView(card, cardParams)
    }
}
