package com.farid.arrowcursor

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

class ArrowCursorService : AccessibilityService() {

    private lateinit var settings: CursorSettings
    private var overlayView: CursorOverlayView? = null
    private var windowManager: WindowManager? = null
    private var overlayAdded = false
    private var controlPanelView: ControlPanelView? = null
    private var panelAdded = false
    private var pointerHandleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var handleAdded = false

    // Hint-number overlay & Help cheatsheet overlay
    private var hintOverlayView: HintOverlayView? = null
    private var hintOverlayAdded = false
    private var hintNodes: List<Pair<Int, AccessibilityNodeInfo>> = emptyList()
    private var hintBadges: List<HintOverlayView.HintBadge> = emptyList()
    private var hintTypedPrefix: String = ""
    private var helpOverlayView: HelpOverlayView? = null
    private var helpOverlayAdded = false

    // Keyboard Drag & Drop state (continuous GestureDescription stroke)
    private var isDragging = false
    private var activeDragStroke: GestureDescription.StrokeDescription? = null
    private var dragGestureInFlight = false
    private var pendingDragEnd = false
    private var dragLastX = 0f
    private var dragLastY = 0f

    // Pointer-drag state (finger on the pointer itself).
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragDownTime = 0L
    private var dragStartCursorX = 0f
    private var dragStartCursorY = 0f

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == CursorSettings.KEY_CURSOR_ENABLED ||
                key == CursorSettings.KEY_SPEED ||
                key == CursorSettings.KEY_SIZE ||
                key == CursorSettings.KEY_COLOR ||
                key == CursorSettings.KEY_CONTROL_PANEL
            ) {
                updateOverlayState()
            }
        }

    // Commands from the ArrowCursor keyboard (IME) — it receives the
    // hardware keys directly, so it tells this service to move the pointer.
    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_POINTER_COMMAND) return
            if (!::settings.isInitialized || !settings.cursorEnabled) return
            when (intent.getStringExtra(EXTRA_COMMAND)) {
                "move" -> moveCursor(
                    intent.getFloatExtra(EXTRA_DX, 0f),
                    intent.getFloatExtra(EXTRA_DY, 0f),
                )
                "moveEdge" -> moveOrEdgeScroll(
                    intent.getFloatExtra(EXTRA_DX, 0f),
                    intent.getFloatExtra(EXTRA_DY, 0f),
                )
                "moveStart" -> moveStart(
                    intent.getFloatExtra(EXTRA_DX, 0f),
                    intent.getFloatExtra(EXTRA_DY, 0f),
                )
                "moveStop" -> moveStop(
                    intent.getFloatExtra(EXTRA_DX, 0f),
                    intent.getFloatExtra(EXTRA_DY, 0f),
                )
                "click" -> performClick()
                "longPress" -> performLongPress()
                "scroll" -> performScroll(intent.getFloatExtra(EXTRA_DIRECTION, 0f))
                "scrollTop" -> scrollToEdge(forward = false)
                "scrollBottom" -> scrollToEdge(forward = true)
                "hscroll" -> performHorizontalScroll(
                    intent.getFloatExtra(EXTRA_DIRECTION, 0f),
                )
                "openDrawer" -> performOpenDrawer()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        serviceInfo = serviceInfo?.apply {
            flags = flags or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        settings = CursorSettings(this)
        settings.registerListener(prefsListener)
        ContextCompat.registerReceiver(
            this,
            commandReceiver,
            IntentFilter(ACTION_POINTER_COMMAND),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = CursorOverlayView(this)
        applySettingsToOverlay()

        if (settings.cursorEnabled) {
            addOverlayView()
        }
        showNotification()
    }

    // Hardware-keyboard modifier and key-consume tracking for onKeyEvent
    // (when keys arrive via AccessibilityService instead of IME, e.g.,
    // on the Home Screen or Apps Drawer where no text field is active).
    private var svcCtrlDown = false
    private var svcShiftDown = false
    private var svcAltDown = false
    private val consumedKeys = HashSet<Int>()
    private var svcSpaceLongPressFired = false
    private val svcSpaceLongPressRunnable = Runnable {
        svcSpaceLongPressFired = true
        performLongPress()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        when (keyCode) {
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> {
                svcCtrlDown = event.action == KeyEvent.ACTION_DOWN
                return false
            }
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                svcShiftDown = event.action == KeyEvent.ACTION_DOWN
                return false
            }
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> {
                svcAltDown = event.action == KeyEvent.ACTION_DOWN
                return false
            }
        }

        if (event.action == KeyEvent.ACTION_UP) {
            if (!consumedKeys.remove(keyCode)) return false
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { moveStop(0f, -1f); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { moveStop(0f, 1f); true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { moveStop(-1f, 0f); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { moveStop(1f, 0f); true }
                KeyEvent.KEYCODE_NUMPAD_8 -> { moveStop(0f, -1f); true }
                KeyEvent.KEYCODE_NUMPAD_2 -> { moveStop(0f, 1f); true }
                KeyEvent.KEYCODE_NUMPAD_4 -> { moveStop(-1f, 0f); true }
                KeyEvent.KEYCODE_NUMPAD_6 -> { moveStop(1f, 0f); true }
                KeyEvent.KEYCODE_SPACE -> {
                    gestureHandler.removeCallbacks(svcSpaceLongPressRunnable)
                    if (!svcSpaceLongPressFired) {
                        performClick()
                    }
                    true
                }
                else -> true
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (!::settings.isInitialized) return false

        val typing = isTypingTargetFocused()
        val ctrlHeld = event.isCtrlPressed || svcCtrlDown
        val shiftHeld = event.isShiftPressed || svcShiftDown
        val altHeld = event.isAltPressed || svcAltDown

        fun consume(): Boolean {
            consumedKeys.add(keyCode)
            return true
        }

        // Handle universal shortcuts (cursor toggle works even when cursor is OFF,
        // plus Hint mode, Help overlay, Drag mode, Zoom, and System Navigation).
        if (handleGlobalShortcut(keyCode, event.repeatCount, ctrlHeld, shiftHeld, altHeld, typing)) {
            return consume()
        }

        if (!settings.cursorEnabled) return false

        val typingPaused = settings.autoPause && typing
        val speed = settings.speedPx.toFloat()

        val isDpadArrow = keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        val isNumpadMove = !typing && settings.numpadMouse && (
            keyCode == KeyEvent.KEYCODE_NUMPAD_8 ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_2 ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_4 ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_6
            )

        // Alt+Enter while typing: click right at the pointer (lets user click
        // any button such as Send while a text box still has focus).
        if (typing && altHeld && !shiftHeld && !ctrlHeld &&
            (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            if (event.repeatCount == 0) {
                performClick()
                sendKeyTest("ALT+ENTER")
            }
            return consume()
        }

        // Ctrl+Enter while typing: find and click the Send/Submit button.
        if (typing && ctrlHeld && !shiftHeld && !altHeld &&
            (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            if (event.repeatCount == 0) {
                performSend(allowAnyPosition = true)
                sendKeyTest("CTRL+ENTER")
            }
            return consume()
        }

        // Never intercept system/editor shortcuts like Ctrl+C/V/B, Meta+...
        if ((ctrlHeld || event.isMetaPressed) && !(isDpadArrow || isNumpadMove)) {
            return false
        }

        // In a text field, Shift+arrow selects text and Ctrl+arrow jumps by word.
        if (typing && (shiftHeld || ctrlHeld) && isDpadArrow) {
            return false
        }

        val arrowAction = when {
            shiftHeld -> settings.shiftArrowAction
            ctrlHeld -> settings.ctrlArrowAction
            else -> "move"
        }

        fun doServiceArrow(dirX: Float, dirY: Float) {
            when (arrowAction) {
                "scroll" -> {
                    if (dirY != 0f) {
                        performScroll(-dirY)
                    } else if (event.repeatCount == 0) {
                        performHorizontalScroll(-dirX)
                    }
                }
                "fine" -> {
                    val fineStep = maxOf(2f, speed / 6f)
                    if (settings.glideEnabled) {
                        if (event.repeatCount == 0) {
                            moveCursor(dirX * fineStep, dirY * fineStep)
                        }
                        moveStart(dirX * 2f, dirY * 2f)
                    } else {
                        moveCursor(dirX * fineStep, dirY * fineStep)
                    }
                }
                else -> {
                    val tickStep = maxOf(3f, speed / 3f)
                    if (settings.glideEnabled) {
                        val edgeTriggered = if (event.repeatCount == 0) {
                            moveOrEdgeScroll(dirX * speed, dirY * speed)
                        } else {
                            false
                        }
                        if (!edgeTriggered) {
                            moveStart(dirX * tickStep, dirY * tickStep)
                        }
                    } else {
                        moveOrEdgeScroll(dirX * speed, dirY * speed, allowEdgeScroll = event.repeatCount == 0)
                    }
                }
            }
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                doServiceArrow(0f, -1f)
                sendKeyTest("UP")
                consume()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                doServiceArrow(0f, 1f)
                sendKeyTest("DOWN")
                consume()
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                doServiceArrow(-1f, 0f)
                sendKeyTest("LEFT")
                consume()
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                doServiceArrow(1f, 0f)
                sendKeyTest("RIGHT")
                consume()
            }
            KeyEvent.KEYCODE_SPACE -> {
                if (typingPaused) {
                    false
                } else if (settings.clickKey == "space" || settings.clickKey == "both") {
                    if (event.repeatCount == 0) {
                        svcSpaceLongPressFired = false
                        gestureHandler.postDelayed(svcSpaceLongPressRunnable, 500L)
                        sendKeyTest("SPACE")
                    }
                    consume()
                } else {
                    false
                }
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                if (typingPaused) {
                    false
                } else if (settings.clickKey == "enter" || settings.clickKey == "both") {
                    if (event.repeatCount == 0) {
                        performClick()
                        sendKeyTest("ENTER")
                    }
                    consume()
                } else {
                    false
                }
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                if (typing && shiftHeld) {
                    false
                } else {
                    if (shiftHeld) {
                        if (event.repeatCount == 0) performHorizontalScroll(1f)
                    } else {
                        performScroll(1f)
                    }
                    sendKeyTest("PGUP")
                    consume()
                }
            }
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (typing && shiftHeld) {
                    false
                } else {
                    if (shiftHeld) {
                        if (event.repeatCount == 0) performHorizontalScroll(-1f)
                    } else {
                        performScroll(-1f)
                    }
                    sendKeyTest("PGDN")
                    consume()
                }
            }
            KeyEvent.KEYCODE_MOVE_HOME -> {
                if (typing) {
                    false
                } else {
                    if (event.repeatCount == 0) scrollToEdge(forward = false)
                    sendKeyTest("HOME")
                    consume()
                }
            }
            KeyEvent.KEYCODE_MOVE_END -> {
                if (typing) {
                    false
                } else {
                    if (event.repeatCount == 0) scrollToEdge(forward = true)
                    sendKeyTest("END")
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_8 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    doServiceArrow(0f, -1f)
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_2 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    doServiceArrow(0f, 1f)
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_4 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    doServiceArrow(-1f, 0f)
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_6 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    doServiceArrow(1f, 0f)
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_5 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    if (event.repeatCount == 0) performClick()
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_7 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    if (event.repeatCount == 0) scrollToEdge(forward = false)
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_1 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    if (event.repeatCount == 0) scrollToEdge(forward = true)
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_9 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    if (shiftHeld) {
                        if (event.repeatCount == 0) performHorizontalScroll(1f)
                    } else {
                        performScroll(1f)
                    }
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_3 -> {
                if (typing || !settings.numpadMouse) false
                else {
                    if (shiftHeld) {
                        if (event.repeatCount == 0) performHorizontalScroll(-1f)
                    } else {
                        performScroll(-1f)
                    }
                    consume()
                }
            }
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (typing || !settings.numpadMouse) false
                else {
                    if (event.repeatCount == 0) performClick()
                    consume()
                }
            }
            else -> false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No-op: focus is checked at key-event time.
    }

    override fun onInterrupt() {
        // No-op.
    }

    override fun onDestroy() {
        if (instanceRef?.get() === this) instanceRef = null
        clearKeyState()
        cancelDragMode()
        dismissHintMode()
        hideHelpOverlay()
        gestureHandler.removeCallbacksAndMessages(null)
        removeOverlayView()
        removeControlPanel()
        removePointerHandle()
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        try {
            unregisterReceiver(commandReceiver)
        } catch (e: IllegalArgumentException) {
            // Receiver was not registered.
        }
        if (::settings.isInitialized) {
            settings.unregisterListener(prefsListener)
        }
        super.onDestroy()
    }

    private fun clearKeyState() {
        svcCtrlDown = false
        svcShiftDown = false
        svcAltDown = false
        consumedKeys.clear()
        svcSpaceLongPressFired = false
        gestureHandler.removeCallbacks(svcSpaceLongPressRunnable)
        moveDirX = 0f
        moveDirY = 0f
        moveLoopRunning = false
        gestureHandler.removeCallbacks(moveRunnable)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instanceRef?.get() === this) instanceRef = null
        clearKeyState()
        cancelDragMode()
        dismissHintMode()
        hideHelpOverlay()
        gestureHandler.removeCallbacksAndMessages(null)
        removeOverlayView()
        removeControlPanel()
        removePointerHandle()
        return super.onUnbind(intent)
    }

    private var lastEdgeScrollTime = 0L

    private fun moveOrEdgeScroll(
        dx: Float,
        dy: Float,
        allowEdgeScroll: Boolean = true,
    ): Boolean {
        val view = overlayView
        if (allowEdgeScroll && !isDragging && view != null) {
            val w = if (view.width > 0) view.width.toFloat() else realScreenSize().first
            val h = if (view.height > 0) view.height.toFloat() else realScreenSize().second
            val edgeTol = 6f
            val atRight = dx > 0f && view.cursorX >= w - edgeTol
            val atLeft = dx < 0f && view.cursorX <= edgeTol
            val atBottom = dy > 0f && view.cursorY >= h - edgeTol
            val atTop = dy < 0f && view.cursorY <= edgeTol
            val now = SystemClock.uptimeMillis()
            if (atRight || atLeft || atBottom || atTop) {
                if (now - lastEdgeScrollTime >= 350L) {
                    lastEdgeScrollTime = now
                    when {
                        atRight -> performHorizontalScroll(-1f)
                        atLeft -> performHorizontalScroll(1f)
                        atBottom -> performScroll(-1f)
                        atTop -> performScroll(1f)
                    }
                }
                return true
            }
        }
        moveCursor(dx, dy)
        return false
    }

    private fun moveCursor(dx: Float, dy: Float) {
        overlayView?.moveBy(dx, dy)
        updateHandlePosition()
        if (isDragging) {
            stepDragStroke()
        } else {
            // The pointer just moved: restart the 1-second dwell timer for
            // the magnetic snap (it only fires after the pointer has sat
            // still near a button for a full second).
            scheduleSnap()
        }
    }

    private fun moveCursorTo(x: Float, y: Float) {
        overlayView?.moveTo(x, y)
        updateHandlePosition()
        if (isDragging) {
            stepDragStroke()
        }
    }

    // The overlay view's top-left corner in screen coordinates. The
    // overlay is MATCH_PARENT + FLAG_LAYOUT_IN_SCREEN, so this is
    // normally (0,0) — but if the system insets the window below the
    // status bar, the pointer is DRAWN that far down while the
    // accessibility nodes and the injected gestures use SCREEN
    // coordinates. Every click/scroll must therefore use the pointer's
    // SCREEN position (overlay position + this offset), or the click
    // lands a status-bar-height away from where the pointer is seen.
    // (User, 2026-11-28: "pointer stays in one place, click happens
    // in another place".)
    private fun overlayScreenOffset(): Pair<Float, Float> {
        val loc = IntArray(2)
        overlayView?.getLocationOnScreen(loc)
        return loc[0].toFloat() to loc[1].toFloat()
    }

    private fun pointerScreenX(): Float {
        val (ox, _) = overlayScreenOffset()
        return (overlayView?.cursorX ?: 0f) + ox
    }

    private fun pointerScreenY(): Float {
        val (_, oy) = overlayScreenOffset()
        return (overlayView?.cursorY ?: 0f) + oy
    }

    // Move the pointer so its TIP lands on the given SCREEN point
    // (a node's centre from getBoundsInScreen, a drag target, ...).
    private fun moveCursorToScreen(x: Float, y: Float) {
        val (ox, oy) = overlayScreenOffset()
        moveCursorTo(x - ox, y - oy)
    }

    // --- Smooth pointer movement (like a computer's Mouse Keys) ---
    // Holding an arrow key used to jump the pointer by a fixed step on
    // every key-repeat event, which feels jerky. Instead, while a key is
    // held the pointer glides continuously (60 fps) and accelerates the
    // longer it is held — slow and precise at first, fast across the
    // screen after a moment — exactly how Windows Mouse Keys behaves.
    private var moveDirX = 0f
    private var moveDirY = 0f
    private var moveStartTime = 0L
    private var moveLoopRunning = false
    // Base glide step per 16 ms tick. The keyboard sends the step as the
    // magnitude of the moveStart direction (7 = normal, 2 = fine/Shift);
    // a plain direction of 1 keeps the 7 default.
    private var moveTickStep = 7f

    private val moveRunnable = object : Runnable {
        override fun run() {
            if (!moveLoopRunning || (moveDirX == 0f && moveDirY == 0f)) {
                moveLoopRunning = false
                return
            }
            val heldMs = SystemClock.uptimeMillis() - moveStartTime
            // Safety: never glide forever if a key-up was missed.
            if (heldMs > 10_000L) {
                moveDirX = 0f
                moveDirY = 0f
                moveLoopRunning = false
                return
            }
            // Accelerate: 1x at first, up to 4x after ~1.5 s held.
            val accel = (1f + heldMs / 500f).coerceAtMost(4f)
            val step = moveTickStep * accel
            moveCursor(moveDirX * step, moveDirY * step)
            gestureHandler.postDelayed(this, 16)
        }
    }

    private fun moveStart(dx: Float, dy: Float) {
        if (dx != 0f) moveDirX = if (dx > 0f) 1f else -1f
        if (dy != 0f) moveDirY = if (dy > 0f) 1f else -1f
        val mag = maxOf(
            kotlin.math.abs(dx),
            kotlin.math.abs(dy),
        )
        // The glide base step scales with the cursor speed setting, so
        // turning the speed up makes the glide go from slow to MUCH
        // faster. It used to be a fixed 7 px/tick, so the speed setting
        // only changed the single-press step and the glide never got
        // faster (user, 2026-11-28). A fine move (mag ~2) stays at
        // 2 px/tick for precision, whatever the speed is.
        moveTickStep = if (mag <= 2.5f) {
            2f
        } else if (::settings.isInitialized) {
            maxOf(3f, settings.speedPx / 3f)
        } else {
            7f
        }
        if (!moveLoopRunning) {
            moveLoopRunning = true
            moveStartTime = SystemClock.uptimeMillis()
            gestureHandler.post(moveRunnable)
        }
    }

    private fun moveStop(dx: Float, dy: Float) {
        if (dx != 0f) moveDirX = 0f
        if (dy != 0f) moveDirY = 0f
        if (moveDirX == 0f && moveDirY == 0f) {
            moveLoopRunning = false
            gestureHandler.removeCallbacks(moveRunnable)
        }
    }

    // --- Magnetic pointer: snap to the nearest button ---
    // The snap fires only after the pointer has sat still near a button
    // for the delay set in Settings (default 1 second). While the
    // pointer is moving, or while the page is scrolling, the timer is
    // reset/cancelled, so scrolling never fights the snap — exactly
    // the rule the user set.
    private val snapRunnable = Runnable { snapToNearestButton() }

    private fun isAtScreenEdge(): Boolean {
        val view = overlayView ?: return false
        val w = if (view.width > 0) view.width.toFloat() else realScreenSize().first
        val h = if (view.height > 0) view.height.toFloat() else realScreenSize().second
        val edgeTol = 6f
        return view.cursorX <= edgeTol ||
            view.cursorX >= w - edgeTol ||
            view.cursorY <= edgeTol ||
            view.cursorY >= h - edgeTol
    }

    private fun scheduleSnap() {
        if (!settings.snapToButton) return
        if (isAtScreenEdge()) {
            cancelSnap()
            return
        }
        gestureHandler.removeCallbacks(snapRunnable)
        gestureHandler.postDelayed(snapRunnable, settings.snapDelayMs.toLong())
    }

    private fun cancelSnap() {
        gestureHandler.removeCallbacks(snapRunnable)
    }

    private fun snapToNearestButton() {
        if (!settings.snapToButton) return
        val x = pointerScreenX()
        val y = pointerScreenY()
        val node = findNearestClickable(x, y, settings.snapRadiusPx.toFloat()) ?: return
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        node.recycle()
        if (bounds.width() <= 0 || bounds.height() <= 0) return
        // The node's centre is a SCREEN point; land the pointer tip
        // on it (not the overlay position, which is offset by the
        // window inset, if any).
        moveCursorToScreen(bounds.centerX().toFloat(), bounds.centerY().toFloat())
    }

    /**
     * Finds the clickable node whose centre is closest to the point,
     * within maxDist px. Returns a copy the caller must recycle, or null.
     */
    private fun findNearestClickable(
        x: Float,
        y: Float,
        maxDist: Float,
    ): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestDist = maxDist
        fun walk(node: AccessibilityNodeInfo) {
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            if (node.isClickable && bounds.width() > 0 && bounds.height() > 0) {
                val d = kotlin.math.hypot(
                    bounds.centerX().toFloat() - x,
                    bounds.centerY().toFloat() - y,
                )
                if (d <= bestDist) {
                    best?.recycle()
                    best = AccessibilityNodeInfo.obtain(node)
                    bestDist = d
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child)
                child.recycle()
            }
        }
        walk(root)
        root.recycle()
        return best
    }

    private fun performClick() {
        // Click where the pointer TIP is seen on screen, not the
        // overlay position (see overlayScreenOffset).
        val x = pointerScreenX()
        val y = pointerScreenY()
        // Most reliable: activate the accessibility node under the
        // pointer directly (no injected touch, so nothing can swallow
        // it). Falls back to a tap gesture for things that are not
        // accessibility nodes (canvas, game, ...).
        if (clickNodeAt(x, y)) return
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        dispatchPointerGesture(gesture, 150)
    }

    /**
     * Long-press at the pointer tip (hold ~600 ms): selects text on a
     * page, opens a context menu, or starts a drag. A plain tap (click)
     * cannot do any of these — that is why "page select" did not work
     * (user, 2026-11-28). The 1 px stroke keeps the gesture path valid
     * (a zero-length path is rejected); 1 px is far below the touch
     * slop, so it is a hold, not a drag.
     */
    private fun performLongPress() {
        // A long-press can change the page (context menu, selection), so
        // it cancels a pending snap like scrolling does.
        cancelSnap()
        val x = pointerScreenX()
        val y = pointerScreenY()
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 600))
            .build()
        dispatchPointerGesture(gesture, 150)
    }

    /**
     * Activates the deepest clickable accessibility node containing the
     * point. Returns true if a node was clicked.
     */
    private fun clickNodeAt(x: Float, y: Float): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findClickableNodeAt(root, x.toInt(), y.toInt())
        val ok = node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        node?.recycle()
        if (node !== root) root.recycle()
        return ok
    }

    private fun findClickableNodeAt(
        node: AccessibilityNodeInfo,
        x: Int,
        y: Int,
    ): AccessibilityNodeInfo? {
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(x, y)) return null
        // Deepest and top-most (highest child index) visible clickable node wins.
        for (i in (node.childCount - 1) downTo 0) {
            val child = node.getChild(i) ?: continue
            val found = findClickableNodeAt(child, x, y)
            if (found != null) {
                if (found !== child) child.recycle()
                return found
            }
            child.recycle()
        }
        return if (node.isClickable && node.isVisibleToUser && node.isEnabled) node else null
    }

    /**
     * Dispatches an injected gesture at the pointer. The pointer's drag
     * handle is a touchable window sitting exactly on the pointer, so a
     * gesture starting there would land on our own handle instead of the
     * app below — hide the handle for the gesture, then put it back.
     * The removal reaches the input dispatcher asynchronously, so the
     * gesture is dispatched a moment later; dispatching in the same call
     * stack can still land on the handle (this is why the v1.0.11 fix
     * alone did not make Space-click work).
     */
    private val gestureHandler = Handler(Looper.getMainLooper())
    private val restoreHandleRunnable = Runnable {
        if (::settings.isInitialized && settings.cursorEnabled) {
            addPointerHandle()
        }
    }

    private fun dispatchPointerGesture(gesture: GestureDescription, restoreAfterMs: Long) {
        gestureHandler.removeCallbacks(restoreHandleRunnable)
        val hadHandle = handleAdded
        if (hadHandle) removePointerHandle()
        val needRestore = hadHandle || (::settings.isInitialized && settings.cursorEnabled)
        val doDispatch = {
            if (needRestore) {
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        restoreHandleDelayed(restoreAfterMs)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        restoreHandleDelayed(restoreAfterMs)
                    }
                }
                dispatchGesture(gesture, callback, gestureHandler)
            } else {
                dispatchGesture(gesture, null, null)
            }
            Unit
        }
        if (hadHandle) {
            gestureHandler.postDelayed(doDispatch, 60)
            restoreHandleDelayed(60 + restoreAfterMs + 800)
        } else {
            doDispatch()
            if (needRestore) {
                restoreHandleDelayed(restoreAfterMs + 800)
            }
        }
    }

    private fun restoreHandleDelayed(delayMs: Long) {
        gestureHandler.removeCallbacks(restoreHandleRunnable)
        gestureHandler.postDelayed(restoreHandleRunnable, delayMs)
    }

    /**
     * Scrolls the app under the pointer. Primary path is an accessibility
     * action on the scrollable node (instant — no gesture, no delay, so
     * it works even where injected gestures fail). Falls back to a swipe
     * gesture for content that exposes no scrollable node (canvas, ...).
     * direction +1 = scroll up (see content above), -1 = scroll down.
     */
    private fun performScroll(direction: Float) {
        // Scrolling cancels a pending snap: the page moves under the
        // pointer, so snapping now would fight the scroll.
        cancelSnap()
        val x = pointerScreenX()
        val y = pointerScreenY()
        if (isLauncherActive()) {
            // Only use Accessibility vertical scrolling on a launcher if the
            // active view is truly a vertical list (e.g. vertical app drawer);
            // horizontal pagers like Samsung One UI Home / Apps Drawer must
            // swipe vertically instead (swipe up opens Apps Drawer).
            if (scrollNodeAt(x, y, forward = direction < 0f, horizontal = false, skipHorizontalNodes = true)) {
                return
            }
            if (direction < 0f) {
                swipeOpenDrawer()
            } else {
                swipeLauncherDown()
            }
            return
        }
        if (scrollNodeAt(x, y, forward = direction < 0f)) return
        val distance = realScreenSize().second * 0.4f * direction
        performSwipe(0f, distance)
    }

    /**
     * Jumps to the very top (forward=false) or bottom (forward=true) of
     * the page by scrolling the node until it cannot scroll further,
     * one step at a time so the view can catch up. Falls back to one
     * long swipe when no scrollable node is available.
     */
    private fun scrollToEdge(forward: Boolean, remaining: Int = 25) {
        if (remaining <= 0) return
        if (!::settings.isInitialized || !settings.cursorEnabled) return
        // Same as performScroll: scrolling cancels a pending snap.
        cancelSnap()
        val x = pointerScreenX()
        val y = pointerScreenY()
        if (scrollNodeAt(x, y, forward)) {
            gestureHandler.postDelayed({ scrollToEdge(forward, remaining - 1) }, 90)
        } else if (remaining == 25) {
            val distance = realScreenSize().second * 1.2f *
                if (forward) -1f else 1f
            performSwipe(0f, distance)
        }
    }

    /**
     * Scrolls the deepest scrollable node under the point (deepest first,
     * so a nested list wins over its parent). Returns true if a node
     * actually scrolled. For a sideways scroll only a node that really
     * scrolls sideways is tried (see isHorizontallyScrollable).
     */
    /**
     * Scroll the deepest scrollable node under the point, trying the
     * actions the node actually implements, in order.
     *
     * Why this order (research, 2026-11-28): a home-screen pager is a
     * PAGE container, not a plain scroller. The Android docs say such
     * a container should use ACTION_PAGE_LEFT / ACTION_PAGE_RIGHT
     * (ViewPager2 uses page actions), and ACTION_SCROLL_FORWARD alone
     * does nothing on it — that is why the sideways scroll never
     * changed the home page even though the gesture fallback existed.
     * So for a sideways scroll the page actions come first, then the
     * directional scroll actions, then the generic forward/backward.
     * For a vertical scroll the directional actions come first, then
     * the page actions, then forward/backward. performAction returns
     * false for an action the node does not support, so trying them in
     * order is safe.
     *
     * The generic forward/backward is only tried on a node that is
     * actually horizontally scrollable: on a vertical list, FORWARD
     * scrolls DOWN, so trying it for a sideways request would scroll
     * the wrong way (the v1.0.18 app-drawer bug). A node that is not
     * horizontally scrollable only gets the sideways-specific actions
     * (page + directional), which a vertical list does not implement,
     * so it is safely skipped.
     */
    private fun scrollNodeAt(
        x: Float,
        y: Float,
        forward: Boolean,
        horizontal: Boolean = false,
        skipHorizontalNodes: Boolean = false,
    ): Boolean {
        val root = rootInActiveWindow ?: return false
        val candidates = ArrayList<AccessibilityNodeInfo>()
        collectScrollableNodesAt(root, x.toInt(), y.toInt(), candidates)
        // Action IDs, in the order to try them. The page/directional
        // actions are AccessibilityAction objects; .id is their int id
        // for performAction. FORWARD/BACKWARD are plain int constants.
        val pageAction: Int
        val dirAction: Int
        val genericAction: Int
        val supportsPageActions = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (horizontal) {
            if (forward) {
                pageAction = if (supportsPageActions) AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT.id else 0
                dirAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
                genericAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                pageAction = if (supportsPageActions) AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_LEFT.id else 0
                dirAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
                genericAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
        } else {
            if (forward) {
                pageAction = if (supportsPageActions) AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN.id else 0
                dirAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
                genericAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                pageAction = if (supportsPageActions) AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP.id else 0
                dirAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
                genericAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
        }
        var ok = false
        for (node in candidates) {
            val isHoriz = isHorizontallyScrollable(node)
            if (skipHorizontalNodes && isHoriz) continue
            if (pageAction != 0 && node.performAction(pageAction)) { ok = true; break }
            if (node.performAction(dirAction)) { ok = true; break }
            if (!horizontal || isHoriz) {
                if (node.performAction(genericAction)) { ok = true; break }
            }
        }
        for (node in candidates) node.recycle()
        if (!candidates.contains(root)) root.recycle()
        return ok
    }

    /** Collects scrollable nodes containing the point, deepest first. */
    private fun collectScrollableNodesAt(
        node: AccessibilityNodeInfo,
        x: Int,
        y: Int,
        out: MutableList<AccessibilityNodeInfo>,
    ) {
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(x, y)) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectScrollableNodesAt(child, x, y, out)
            // Do not recycle a child that was collected (the caller
            // recycles it after use); recycle the rest to avoid leaks.
            if (!out.contains(child)) child.recycle()
        }
        // Every scrollable node at the point is a candidate; scrollNodeAt
        // decides per node which actions to try (a vertical list only
        // gets the sideways-specific actions, never the generic FORWARD
        // that would scroll it down — see scrollNodeAt).
        if (node.isScrollable) out.add(node)
    }

    /**
     * True if the node's content extends beyond its left or right edge
     * (a page or item sitting off-screen to the side) — i.e. the node
     * scrolls sideways. A vertical list's items are full-width, so they
     * do not extend past the edges and it is correctly excluded.
     * A pager is always sideways, even when its off-screen pages are
     * not in the accessibility tree as children (then the child-bounds
     * check below would miss it). Samsung's One UI Home and other
     * launchers use their own pager classes (PagedView, Workspace,
     * CellLayout, ...), not just ViewPager, so those names count too —
     * the sideways scroll did nothing on the home screen in v1.0.25
     * because the launcher's pager matched none of them (user,
     * 2026-11-28).
     */
    private fun isHorizontallyScrollable(node: AccessibilityNodeInfo): Boolean {
        val className = node.className?.toString() ?: ""
        if (className.contains("ViewPager") ||
            className.contains("HorizontalScrollView") ||
            className.contains("Pager") ||
            className.contains("PagedView") ||
            className.contains("Workspace") ||
            className.contains("CellLayout") ||
            className.contains("Launcher") ||
            className.contains("DragLayer")
        ) {
            return true
        }
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val cb = android.graphics.Rect()
            child.getBoundsInScreen(cb)
            child.recycle()
            if (cb.left < bounds.left || cb.right > bounds.right) return true
        }
        return false
    }

    private fun performHorizontalScroll(direction: Float) {
        // Scrolling cancels a pending snap, same as vertical scroll.
        cancelSnap()
        // Launchers (Samsung One UI Home, Pixel Launcher, MIUI, ColorOS,
        // Nova, etc.) often return true on Accessibility scroll actions
        // without actually flipping pages. Swiping cleanly across the
        // center (18% <-> 82%) works universally on every launcher.
        if (isLauncherActive()) {
            performPageSwipe(direction, durationMs = 260)
            return
        }
        val x = pointerScreenX()
        val y = pointerScreenY()
        if (scrollNodeAt(x, y, forward = direction < 0f, horizontal = true)) return
        performPageSwipe(direction, durationMs = 260)
    }

    private fun defaultLauncherPackage(): String? {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun isLauncherActive(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val pkg = root.packageName?.toString() ?: ""
            root.recycle()
            if (pkg.isEmpty()) return false
            val defaultHome = defaultLauncherPackage()
            if (defaultHome != null && pkg == defaultHome) return true
            val lower = pkg.lowercase()
            lower.contains("launcher") ||
                lower.contains("trebuchet") ||
                lower == "com.miui.home" ||
                lower.contains("lawnchair") ||
                lower.endsWith(".home")
        } catch (e: Exception) {
            false
        }
    }

    private fun realScreenSize(): Pair<Float, Float> {
        val wm = windowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width().toFloat() to bounds.height().toFloat()
            }
        }
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(metrics)
        val w = if (metrics.widthPixels > 0) metrics.widthPixels else resources.displayMetrics.widthPixels
        val h = if (metrics.heightPixels > 0) metrics.heightPixels else resources.displayMetrics.heightPixels
        return w.toFloat() to h.toFloat()
    }

    /**
     * Swipe to change a page (home screen / app drawer), spanning 18% <-> 82%
     * across the screen middle so it never triggers Android's edge Back
     * gesture (0..10% / 90..100%) on Gesture Navigation devices.
     */
    private fun performPageSwipe(direction: Float, durationMs: Int = 260) {
        val (width, height) = realScreenSize()
        val startX = if (direction < 0f) width * 0.82f else width * 0.18f
        val endX = if (direction < 0f) width * 0.18f else width * 0.82f
        val startY = height * 0.50f
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, startY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.toLong()))
            .build()
        dispatchPointerGesture(gesture, (durationMs + 60).toLong())
    }

    private fun performSwipe(dx: Float, dy: Float, durationMs: Int = 300) {
        val x = pointerScreenX()
        val y = pointerScreenY()
        val (width, height) = realScreenSize()
        val startX = x.coerceIn(120f, width - 120f)
        val startY = y.coerceIn(120f, height - 120f)
        val endX = (startX + dx).coerceIn(0f, width)
        val endY = (startY + dy).coerceIn(0f, height)
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.toLong()))
            .build()
        dispatchPointerGesture(gesture, 250)
    }

    /**
     * Open the app drawer (Alt+D). If currently inside another app, return
     * to the Home screen first, then swipe upward across the middle workspace
     * (72% -> 22%) so it stays clear of the bottom gesture bar, dock icons,
     * and search widget on One UI, Pixel, MIUI, ColorOS, and AOSP launchers.
     */
    private fun performOpenDrawer() {
        cancelSnap()
        if (isLauncherActive()) {
            swipeOpenDrawer()
        } else {
            performGlobalAction(GLOBAL_ACTION_HOME)
            gestureHandler.postDelayed({
                if (::settings.isInitialized && settings.cursorEnabled) {
                    swipeOpenDrawer()
                }
            }, 350L)
        }
    }

    private fun swipeOpenDrawer() {
        val (width, height) = realScreenSize()
        val x = width * 0.5f
        val path = Path().apply {
            moveTo(x, height * 0.72f)
            lineTo(x, height * 0.22f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 240L))
            .build()
        dispatchPointerGesture(gesture, 280)
    }

    private fun swipeLauncherDown() {
        val (width, height) = realScreenSize()
        val x = width * 0.5f
        val path = Path().apply {
            moveTo(x, height * 0.30f)
            lineTo(x, height * 0.72f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 240L))
            .build()
        dispatchPointerGesture(gesture, 280)
    }

    private fun isTypingTargetFocused(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused == null) {
                root.recycle()
                return false
            }
            val typing = focused.isEditable ||
                focused.inputType != 0 ||
                (focused.className?.toString()?.contains("EditText") == true)
            if (focused !== root) focused.recycle()
            root.recycle()
            typing
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Clicks a non-editable Send/Submit/Run button in the active window (e.g.
     * Chrome web apps like AI Studio, WhatsApp, Messenger, Telegram).
     * When [allowAnyPosition] is false (plain Enter while typing), only clicks
     * if the pointer itself is on a clickable button OR the Send button sits
     * near the focused input box (so Enter in an email/notes body still inserts
     * a newline). When [allowAnyPosition] is true (Ctrl+Enter), searches the
     * whole screen including top toolbars.
     */
    fun performSend(allowAnyPosition: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val density = resources.displayMetrics.density
        val px = pointerScreenX().toInt()
        val py = pointerScreenY().toInt()

        // 1. If the pointer is resting on a compact clickable button (not a huge container
        // or a bad-keyword action), click it directly (handles unlabeled web icon buttons).
        val underPointer = findClickableNodeAt(root, px, py)
        if (underPointer != null) {
            val isEditableTarget = underPointer.isEditable ||
                underPointer.inputType != 0 ||
                (underPointer.className?.toString()?.contains("EditText") == true)
            val underBounds = android.graphics.Rect()
            underPointer.getBoundsInScreen(underBounds)
            val compactButton = underBounds.width() in 1..(160 * density).toInt() &&
                underBounds.height() in 1..(100 * density).toInt()
            if (!isEditableTarget && compactButton) {
                val ok = clickNodeOrTap(underPointer)
                if (underPointer !== root) underPointer.recycle()
                root.recycle()
                if (ok) return true
                return false
            }
            if (underPointer !== root) underPointer.recycle()
        }

        // 2. Locate the focused input box bounds for proximity matching.
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val focusedBounds = android.graphics.Rect()
        val hasFocusBounds = focused != null && run {
            focused.getBoundsInScreen(focusedBounds)
            focusedBounds.width() > 0 && focusedBounds.height() > 0
        }
        if (focused != null && focused !== root) focused.recycle()

        // 3. Walk clickable, enabled, visible non-editable nodes.
        val candidates = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        var fallbackUnlabeledRightNode: AccessibilityNodeInfo? = null
        var fallbackRightEdge = Int.MIN_VALUE

        val maxDistPx = (280 * density).toInt()
        val sendRegex = Regex("""\b(send|submit|run|post)\b""")
        val badKeywords = listOf(
            "resend", "feedback", "cancel", "clear", "delete", "remove",
            "close", "voice", "mic", "microphone", "dictate", "attach",
            "add", "plus", "emoji", "sticker", "gif", "camera", "photo",
            "gallery", "menu", "more", "option", "settings", "stop",
            "pause", "copy", "share", "edit", "back", "undo", "redo",
            "password", "visibility", "show", "hide",
        )

        fun collectChildLabels(node: AccessibilityNodeInfo, depth: Int, texts: MutableList<String>, descs: MutableList<String>) {
            if (depth > 2) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (!child.isClickable) {
                    child.text?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
                    child.contentDescription?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { descs.add(it) }
                    collectChildLabels(child, depth + 1, texts, descs)
                }
                child.recycle()
            }
        }

        fun walk(node: AccessibilityNodeInfo) {
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            val editable = node.isEditable ||
                node.inputType != 0 ||
                (node.className?.toString()?.contains("EditText") == true)

            if (!editable && node.isClickable && node.isEnabled && node.isVisibleToUser &&
                bounds.width() > 0 && bounds.height() > 0
            ) {
                val ownText = node.text?.toString()?.trim()?.lowercase() ?: ""
                val ownDesc = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
                val childTexts = ArrayList<String>()
                val childDescs = ArrayList<String>()
                if (ownText.isEmpty() && ownDesc.isEmpty()) {
                    collectChildLabels(node, 0, childTexts, childDescs)
                }
                val text = if (ownText.isNotEmpty()) ownText else childTexts.joinToString(" ")
                val desc = if (ownDesc.isNotEmpty()) ownDesc else childDescs.joinToString(" ")
                val resId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase() ?: ""
                val combined = "$text $desc $resId"
                val hasBad = badKeywords.any { combined.contains(it) }

                val nearFocus = !hasFocusBounds || (
                    bounds.top <= focusedBounds.bottom + maxDistPx &&
                        bounds.bottom >= focusedBounds.top - (80 * density).toInt()
                    )

                if (!hasBad && (allowAnyPosition || nearFocus)) {
                    var score = 0
                    if (text in listOf("send", "submit", "run", "post", "পাঠান", "সেন্ড", "প্রেরণ") ||
                        desc in listOf("send", "send message", "send prompt", "submit", "run", "post", "পাঠান", "সেন্ড")
                    ) {
                        score += 100
                    } else if (sendRegex.containsMatchIn(text) || sendRegex.containsMatchIn(desc)) {
                        score += 70
                    }
                    if (resId.contains("send") || resId.contains("submit")) {
                        score += 60
                    }
                    if (score > 0) {
                        if (nearFocus) score += 20
                        candidates.add(AccessibilityNodeInfo.obtain(node) to score)
                    } else if (hasFocusBounds && text.isEmpty() && desc.isEmpty()) {
                        // Unlabeled icon button inside/beside the right side of the input box
                        val inBottomOrRight =
                            bounds.centerX() > focusedBounds.centerX() &&
                                bounds.top >= focusedBounds.top - (24 * density).toInt() &&
                                bounds.bottom <= focusedBounds.bottom + (96 * density).toInt()
                        if (inBottomOrRight && bounds.right > fallbackRightEdge) {
                            fallbackUnlabeledRightNode?.recycle()
                            fallbackUnlabeledRightNode = AccessibilityNodeInfo.obtain(node)
                            fallbackRightEdge = bounds.right
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child)
                child.recycle()
            }
        }

        walk(root)
        root.recycle()

        val best = candidates.maxByOrNull { it.second }?.first
        val target = best ?: fallbackUnlabeledRightNode
        val clicked = if (target != null) clickNodeOrTap(target) else false

        for ((node, _) in candidates) {
            if (node !== target) node.recycle()
        }
        if (fallbackUnlabeledRightNode != null && fallbackUnlabeledRightNode !== target) {
            fallbackUnlabeledRightNode?.recycle()
        }
        target?.recycle()
        return clicked
    }

    private fun clickNodeOrTap(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) return false
        val path = Path().apply {
            moveTo(bounds.centerX().toFloat(), bounds.centerY().toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        dispatchPointerGesture(gesture, 150)
        return true
    }

    private fun sendKeyTest(name: String) {
        sendBroadcast(
            Intent(ACTION_KEY_TEST)
                .setPackage(packageName)
                .putExtra(EXTRA_KEY_NAME, name),
        )
    }

    private fun applySettingsToOverlay() {
        overlayView?.let { view ->
            view.cursorSizeDp = settings.sizeDp.toFloat()
            view.cursorColor = settings.cursorColor
        }
    }

    private fun addOverlayView() {
        if (overlayAdded) return
        val view = overlayView ?: return
        val wm = windowManager ?: return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        try {
            wm.addView(view, params)
            overlayAdded = true
        } catch (_: Exception) {
            // Window token not ready.
        }
    }

    private fun removeOverlayView() {
        if (!overlayAdded) return
        val view = overlayView ?: return
        val wm = windowManager ?: return
        try {
            wm.removeView(view)
        } catch (e: IllegalArgumentException) {
            // View was already removed.
        }
        overlayAdded = false
    }

    private fun updateOverlayState() {
        if (!::settings.isInitialized) return
        if (settings.cursorEnabled) {
            applySettingsToOverlay()
            addOverlayView()
            addPointerHandle()
            if (settings.showControlPanel) addControlPanel() else removeControlPanel()
        } else {
            clearKeyState()
            stopDragMode(silent = true)
            dismissHintMode()
            hideHelpOverlay()
            removeOverlayView()
            removeControlPanel()
            removePointerHandle()
        }
        showNotification()
    }

    // ---------- Full-phone keyboard control (Nav, Drag, Zoom, Hints, Jump, Help) ----------

    fun handleGlobalShortcut(
        keyCode: Int,
        repeatCount: Int,
        ctrlHeld: Boolean,
        shiftHeld: Boolean,
        altHeld: Boolean,
        typing: Boolean,
    ): Boolean {
        if (!::settings.isInitialized) return false

        // 1. Toggle cursor ON/OFF (F9 or Ctrl+Shift+M) — works even when cursor is OFF.
        if (keyCode == KeyEvent.KEYCODE_F9 ||
            (ctrlHeld && shiftHeld && !altHeld && keyCode == KeyEvent.KEYCODE_M)
        ) {
            if (repeatCount == 0) toggleCursorEnabled()
            return true
        }

        // 2. Active Hint Mode intercepts digits / Backspace / Enter / Esc / Alt+F.
        if (hintOverlayAdded) {
            if (repeatCount == 0 || keyCode == KeyEvent.KEYCODE_DEL) {
                handleHintKey(keyCode, altHeld)
            }
            return true
        }

        // 3. Help overlay toggle (F1 or Alt+/) and Esc to close it.
        if (keyCode == KeyEvent.KEYCODE_F1 ||
            (altHeld && !shiftHeld && !ctrlHeld && keyCode == KeyEvent.KEYCODE_SLASH)
        ) {
            if (repeatCount == 0) toggleHelpOverlay()
            return true
        }
        if (helpOverlayAdded && keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (repeatCount == 0) hideHelpOverlay()
            return true
        }

        if (!settings.cursorEnabled) return false

        // 4. Drag Mode controls (Alt+G or F8 toggles; Space/Enter/Esc drops when active).
        if (keyCode == KeyEvent.KEYCODE_F8 ||
            (altHeld && !shiftHeld && !ctrlHeld && keyCode == KeyEvent.KEYCODE_G && !typing)
        ) {
            if (repeatCount == 0) toggleDragMode()
            return true
        }
        if (isDragging && (
                keyCode == KeyEvent.KEYCODE_ESCAPE ||
                    (!typing && (keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER))
                )
        ) {
            if (repeatCount == 0) stopDragMode()
            return true
        }

        // 5. Hint Number Mode (Alt+F).
        if (altHeld && !shiftHeld && !ctrlHeld && keyCode == KeyEvent.KEYCODE_F && !typing) {
            if (repeatCount == 0) {
                stopDragMode(silent = true)
                startHintMode()
            }
            return true
        }

        // 6. Pinch-to-Zoom (Ctrl + = / + / -).
        if (ctrlHeld && !altHeld && (
                keyCode == KeyEvent.KEYCODE_EQUALS ||
                    keyCode == KeyEvent.KEYCODE_PLUS ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ADD
                )
        ) {
            if (repeatCount == 0) performPinchZoom(zoomIn = true)
            return true
        }
        if (ctrlHeld && !altHeld && (
                keyCode == KeyEvent.KEYCODE_MINUS ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT
                )
        ) {
            if (repeatCount == 0) performPinchZoom(zoomIn = false)
            return true
        }

        // 7. Escape -> System Back.
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && !ctrlHeld && !altHeld) {
            if (repeatCount == 0) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                sendKeyTest("BACK")
            }
            return true
        }

        // 8. Alt + Navigation / Screen Jump (only when not typing and Shift not held,
        // so Alt+Shift language switch and typing shortcuts stay untouched).
        if (altHeld && !shiftHeld && !ctrlHeld && !typing) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (repeatCount == 0) performGlobalAction(GLOBAL_ACTION_BACK)
                    return true
                }
                KeyEvent.KEYCODE_H -> {
                    if (repeatCount == 0) performGlobalAction(GLOBAL_ACTION_HOME)
                    return true
                }
                KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_TAB -> {
                    if (repeatCount == 0) performGlobalAction(GLOBAL_ACTION_RECENTS)
                    return true
                }
                KeyEvent.KEYCODE_D -> {
                    if (repeatCount == 0) {
                        performOpenDrawer()
                        sendKeyTest("ALT+D")
                    }
                    return true
                }
                KeyEvent.KEYCODE_N -> {
                    if (repeatCount == 0) performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                    return true
                }
                KeyEvent.KEYCODE_Q -> {
                    if (repeatCount == 0) performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    return true
                }
                KeyEvent.KEYCODE_P -> {
                    if (repeatCount == 0) performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                    return true
                }
                KeyEvent.KEYCODE_S -> {
                    if (repeatCount == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                    }
                    return true
                }
                KeyEvent.KEYCODE_L -> {
                    if (repeatCount == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                    }
                    return true
                }
                KeyEvent.KEYCODE_1 -> { if (repeatCount == 0) jumpToScreenFraction(0.20f, 0.20f); return true }
                KeyEvent.KEYCODE_2 -> { if (repeatCount == 0) jumpToScreenFraction(0.80f, 0.20f); return true }
                KeyEvent.KEYCODE_3 -> { if (repeatCount == 0) jumpToScreenFraction(0.20f, 0.80f); return true }
                KeyEvent.KEYCODE_4 -> { if (repeatCount == 0) jumpToScreenFraction(0.80f, 0.80f); return true }
                KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_C -> {
                    if (repeatCount == 0) jumpToScreenFraction(0.50f, 0.50f)
                    return true
                }
            }
        }
        return false
    }

    private fun toggleCursorEnabled() {
        val next = !settings.cursorEnabled
        settings.cursorEnabled = next
        val msg = if (next) R.string.cursor_toggled_on else R.string.cursor_toggled_off
        android.widget.Toast.makeText(this, getString(msg), android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun jumpToScreenFraction(fx: Float, fy: Float) {
        val (w, h) = realScreenSize()
        moveCursorToScreen(w * fx, h * fy)
    }

    // --- Drag & Drop Mode ---

    private val dragStrokeCallback = object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
            dragGestureInFlight = false
            if (pendingDragEnd) {
                finishDragStroke()
            } else if (isDragging) {
                stepDragStroke()
            }
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            cancelDragMode()
        }
    }

    private fun toggleDragMode() {
        if (isDragging) stopDragMode() else startDragMode()
    }

    private fun startDragMode() {
        if (isDragging) return
        cancelSnap()
        gestureHandler.removeCallbacks(restoreHandleRunnable)
        if (handleAdded) removePointerHandle()

        val x = pointerScreenX()
        val y = pointerScreenY()
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50, true)
        isDragging = true
        pendingDragEnd = false
        dragGestureInFlight = true
        activeDragStroke = stroke
        dragLastX = x + 1f
        dragLastY = y + 1f
        overlayView?.isDragging = true
        android.widget.Toast.makeText(this, getString(R.string.drag_started), android.widget.Toast.LENGTH_SHORT).show()

        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, dragStrokeCallback, gestureHandler)
    }

    private fun stepDragStroke() {
        if (!isDragging || dragGestureInFlight || pendingDragEnd) return
        val stroke = activeDragStroke ?: return
        val x = pointerScreenX()
        val y = pointerScreenY()
        if (kotlin.math.hypot(x - dragLastX, y - dragLastY) < 1f) return
        val path = Path().apply {
            moveTo(dragLastX, dragLastY)
            lineTo(x, y)
        }
        dragGestureInFlight = true
        val next = stroke.continueStroke(path, 0, 40, true)
        activeDragStroke = next
        dragLastX = x
        dragLastY = y
        val gesture = GestureDescription.Builder().addStroke(next).build()
        dispatchGesture(gesture, dragStrokeCallback, gestureHandler)
    }

    private fun stopDragMode(silent: Boolean = false) {
        if (!isDragging) return
        isDragging = false
        overlayView?.isDragging = false
        if (dragGestureInFlight) {
            pendingDragEnd = true
        } else {
            finishDragStroke()
        }
        if (!silent) {
            android.widget.Toast.makeText(this, getString(R.string.drag_ended), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun finishDragStroke() {
        pendingDragEnd = false
        val stroke = activeDragStroke
        activeDragStroke = null
        dragGestureInFlight = false
        if (stroke != null) {
            val x = pointerScreenX()
            val y = pointerScreenY()
            val path = Path().apply {
                moveTo(dragLastX, dragLastY)
                if (kotlin.math.hypot(x - dragLastX, y - dragLastY) >= 1f) {
                    lineTo(x, y)
                } else {
                    lineTo(dragLastX + 1f, dragLastY)
                }
            }
            val endStroke = stroke.continueStroke(path, 0, 40, false)
            val gesture = GestureDescription.Builder().addStroke(endStroke).build()
            dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    restoreHandleDelayed(120)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    restoreHandleDelayed(120)
                }
            }, gestureHandler)
        } else {
            restoreHandleDelayed(120)
        }
    }

    private fun cancelDragMode() {
        isDragging = false
        pendingDragEnd = false
        dragGestureInFlight = false
        activeDragStroke = null
        overlayView?.isDragging = false
        if (::settings.isInitialized && settings.cursorEnabled) {
            restoreHandleDelayed(120)
        }
    }

    // --- Pinch-to-Zoom ---

    private fun performPinchZoom(zoomIn: Boolean) {
        cancelSnap()
        val (w, h) = realScreenSize()
        val cx = pointerScreenX().coerceIn(w * 0.25f, w * 0.75f)
        val cy = pointerScreenY().coerceIn(h * 0.25f, h * 0.75f)
        val inner = minOf(w, h) * 0.05f
        val outer = minOf(w, h) * 0.22f
        val startOffset = if (zoomIn) inner else outer
        val endOffset = if (zoomIn) outer else inner

        val path1 = Path().apply {
            moveTo(cx - startOffset, cy - startOffset)
            lineTo(cx - endOffset, cy - endOffset)
        }
        val path2 = Path().apply {
            moveTo(cx + startOffset, cy + startOffset)
            lineTo(cx + endOffset, cy + endOffset)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path1, 0, 280L))
            .addStroke(GestureDescription.StrokeDescription(path2, 0, 280L))
            .build()
        dispatchPointerGesture(gesture, 320)
    }

    // --- Vimium-style Hint Number Mode ---

    private fun startHintMode() {
        dismissHintMode()
        val root = rootInActiveWindow ?: return
        val wm = windowManager ?: run { root.recycle(); return }
        val (ox, oy) = overlayScreenOffset()
        val minSpacing = 18f * resources.displayMetrics.density
        val collected = ArrayList<Pair<AccessibilityNodeInfo, android.graphics.Rect>>()

        fun walk(node: AccessibilityNodeInfo) {
            if (collected.size >= 60) return
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            if (node.isClickable && node.isEnabled && node.isVisibleToUser &&
                bounds.width() > 0 && bounds.height() > 0
            ) {
                val duplicate = collected.any { (_, existing) ->
                    kotlin.math.hypot(
                        (bounds.centerX() - existing.centerX()).toFloat(),
                        (bounds.centerY() - existing.centerY()).toFloat(),
                    ) < minSpacing
                }
                if (!duplicate) {
                    collected.add(AccessibilityNodeInfo.obtain(node) to bounds)
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child)
                child.recycle()
            }
        }

        walk(root)
        root.recycle()

        if (collected.isEmpty()) {
            android.widget.Toast.makeText(this, getString(R.string.hint_no_buttons), android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        collected.sortWith(compareBy({ it.second.top / 40 }, { it.second.left }))
        val numberedNodes = ArrayList<Pair<Int, AccessibilityNodeInfo>>(collected.size)
        val badges = ArrayList<HintOverlayView.HintBadge>(collected.size)
        for ((idx, pair) in collected.withIndex()) {
            val num = idx + 1
            numberedNodes.add(num to pair.first)
            val localRect = android.graphics.Rect(pair.second).apply {
                offset(-ox.toInt(), -oy.toInt())
            }
            badges.add(HintOverlayView.HintBadge(num, localRect))
        }

        hintNodes = numberedNodes
        hintBadges = badges
        hintTypedPrefix = ""

        val view = HintOverlayView(this)
        view.setHints(hintBadges, hintTypedPrefix, getString(R.string.hint_banner_prompt))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        try {
            wm.addView(view, params)
            hintOverlayView = view
            hintOverlayAdded = true
        } catch (_: Exception) {
            dismissHintMode()
        }
    }

    private fun handleHintKey(keyCode: Int, altHeld: Boolean) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE ||
            (altHeld && keyCode == KeyEvent.KEYCODE_F)
        ) {
            dismissHintMode()
            return
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            if (hintTypedPrefix.isNotEmpty()) {
                hintTypedPrefix = hintTypedPrefix.dropLast(1)
                hintOverlayView?.setHints(hintBadges, hintTypedPrefix, getString(R.string.hint_banner_prompt))
            }
            return
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            val targetNum = hintTypedPrefix.toIntOrNull()
            val match = hintNodes.firstOrNull { it.first == targetNum }
                ?: hintNodes.firstOrNull { it.first.toString().startsWith(hintTypedPrefix) && hintTypedPrefix.isNotEmpty() }
            if (match != null) {
                activateHintNode(match.second)
            }
            dismissHintMode()
            return
        }
        val digit = when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> "0"
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> "1"
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> "2"
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> "3"
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> "4"
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> "5"
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> "6"
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> "7"
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> "8"
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> "9"
            else -> null
        } ?: return

        val nextPrefix = hintTypedPrefix + digit
        val matches = hintNodes.filter { it.first.toString().startsWith(nextPrefix) }
        if (matches.isEmpty()) {
            return
        }
        hintTypedPrefix = nextPrefix
        if (matches.size == 1 && matches[0].first.toString() == hintTypedPrefix) {
            activateHintNode(matches[0].second)
            dismissHintMode()
        } else {
            hintOverlayView?.setHints(hintBadges, hintTypedPrefix, getString(R.string.hint_banner_prompt))
        }
    }

    private fun activateHintNode(node: AccessibilityNodeInfo) {
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.width() > 0 && bounds.height() > 0) {
            moveCursorToScreen(bounds.centerX().toFloat(), bounds.centerY().toFloat())
        }
        clickNodeOrTap(node)
    }

    private fun dismissHintMode() {
        if (hintOverlayAdded) {
            val view = hintOverlayView
            val wm = windowManager
            if (view != null && wm != null) {
                try {
                    wm.removeView(view)
                } catch (e: IllegalArgumentException) {
                    // Already removed.
                }
            }
        }
        hintOverlayView = null
        hintOverlayAdded = false
        hintTypedPrefix = ""
        for ((_, node) in hintNodes) {
            node.recycle()
        }
        hintNodes = emptyList()
        hintBadges = emptyList()
    }

    // --- Shortcut Help Overlay ---

    private fun toggleHelpOverlay() {
        if (helpOverlayAdded) hideHelpOverlay() else showHelpOverlay()
    }

    private fun showHelpOverlay() {
        if (helpOverlayAdded) return
        val wm = windowManager ?: return
        val view = HelpOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        try {
            wm.addView(view, params)
            helpOverlayView = view
            helpOverlayAdded = true
        } catch (_: Exception) {
            // Window token not ready.
        }
    }

    private fun hideHelpOverlay() {
        if (!helpOverlayAdded) return
        val view = helpOverlayView
        val wm = windowManager
        if (view != null && wm != null) {
            try {
                wm.removeView(view)
            } catch (e: IllegalArgumentException) {
                // Already removed.
            }
        }
        helpOverlayView = null
        helpOverlayAdded = false
    }

    private fun addControlPanel() {
        if (panelAdded) return
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density
        val panel = ControlPanelView(
            this,
            stepPx = { settings.speedPx.toFloat() },
            onMove = { dx, dy -> moveCursor(dx, dy) },
            onClick = { performClick() },
            onScroll = { direction -> performScroll(direction) },
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = (16 * density).toInt()
            y = (120 * density).toInt()
        }
        panel.bindParams(params)
        try {
            wm.addView(panel, params)
            controlPanelView = panel
            panelAdded = true
        } catch (_: Exception) {
            panel.release()
        }
    }

    private fun removeControlPanel() {
        if (!panelAdded) return
        val panel = controlPanelView ?: return
        val wm = windowManager ?: return
        panel.release()
        try {
            wm.removeView(panel)
        } catch (e: IllegalArgumentException) {
            // View was already removed.
        }
        controlPanelView = null
        panelAdded = false
    }

    /**
     * Invisible touch zone around the pointer itself, so the pointer can be
     * moved with a finger and no panel has to stay on screen:
     * slow drag = move, quick tap = click, fast flick = scroll.
     */
    private fun addPointerHandle() {
        if (handleAdded) return
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density
        val size = (72 * density).toInt()
        val handle = object : View(this) {
            override fun performClick(): Boolean {
                super.performClick()
                this@ArrowCursorService.performClick()
                return true
            }
        }.apply {
            setOnTouchListener { view, event ->
                handlePointerTouch(view, event)
                true
            }
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        try {
            wm.addView(handle, params)
            pointerHandleView = handle
            handleParams = params
            handleAdded = true
            updateHandlePosition()
        } catch (_: Exception) {
            // Window token not ready.
        }
    }

    private fun removePointerHandle() {
        if (!handleAdded) return
        val handle = pointerHandleView ?: return
        val wm = windowManager ?: return
        try {
            wm.removeView(handle)
        } catch (e: IllegalArgumentException) {
            // View was already removed.
        }
        pointerHandleView = null
        handleParams = null
        handleAdded = false
    }

    private fun updateHandlePosition() {
        if (!handleAdded) return
        val wm = windowManager ?: return
        val handle = pointerHandleView ?: return
        val params = handleParams ?: return
        val half = (36 * resources.displayMetrics.density).toInt()
        // The handle is a window positioned in SCREEN coordinates
        // (gravity TOP|START), so centre it on the pointer's SCREEN
        // position, not its overlay position (see overlayScreenOffset).
        val x = pointerScreenX()
        val y = pointerScreenY()
        params.x = (x - half).toInt()
        params.y = (y - half).toInt()
        try {
            wm.updateViewLayout(handle, params)
        } catch (e: IllegalArgumentException) {
            // Handle was already removed.
        }
    }

    private fun handlePointerTouch(view: View, event: MotionEvent) {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                dragDownX = event.rawX
                dragDownY = event.rawY
                dragDownTime = event.eventTime
                // rawX/rawY are SCREEN coordinates, so the drag start
                // is the pointer's SCREEN position (see
                // overlayScreenOffset).
                dragStartCursorX = pointerScreenX()
                dragStartCursorY = pointerScreenY()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragDownX
                val dy = event.rawY - dragDownY
                moveCursorToScreen(dragStartCursorX + dx, dragStartCursorY + dy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = event.rawX - dragDownX
                val dy = event.rawY - dragDownY
                val duration = (event.eventTime - dragDownTime).coerceAtLeast(1L)
                val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                val velocity = distance / duration * 1000f
                when {
                    distance < 30f && duration < 300L -> view.performClick()
                    velocity > 1000f && duration < 350L && distance > 120f -> {
                        // Fast flick: scroll, pointer stays where it was.
                        moveCursorToScreen(dragStartCursorX, dragStartCursorY)
                        if (kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                            performScroll(if (dy < 0) -1f else 1f)
                        } else {
                            performHorizontalScroll(if (dx < 0) -1f else 1f)
                        }
                    }
                    else -> {
                        // Slow drag: pointer stays where the finger left it.
                    }
                }
            }
        }
    }

    private fun showNotification() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_title),
            NotificationManager.IMPORTANCE_LOW,
        )
        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val enabled = if (::settings.isInitialized) settings.cursorEnabled else false
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cursor)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(
                if (enabled) {
                    getString(R.string.notification_text_on)
                } else {
                    getString(R.string.notification_text_off)
                },
            )
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .addAction(
                0,
                if (enabled) {
                    getString(R.string.notification_action_disable)
                } else {
                    getString(R.string.notification_action_enable)
                },
                PendingIntent.getBroadcast(
                    this,
                    0,
                    Intent(this, CursorToggleReceiver::class.java).apply {
                        action = "com.farid.arrowcursor.TOGGLE_CURSOR"
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission denied by user.
        }
    }

    companion object {
        @Volatile
        private var instanceRef: WeakReference<ArrowCursorService>? = null

        fun refreshNotification() {
            instanceRef?.get()?.showNotification()
        }

        fun triggerMoveOrEdgeScroll(dx: Float, dy: Float): Boolean? {
            return instanceRef?.get()?.moveOrEdgeScroll(dx, dy, allowEdgeScroll = true)
        }

        fun triggerSendFromIme(allowAnyPosition: Boolean): Boolean {
            return instanceRef?.get()?.performSend(allowAnyPosition) ?: false
        }

        fun triggerClickAtPointer(): Boolean {
            val svc = instanceRef?.get() ?: return false
            svc.performClick()
            return true
        }

        fun handleImeShortcut(
            keyCode: Int,
            repeatCount: Int,
            ctrlHeld: Boolean,
            shiftHeld: Boolean,
            altHeld: Boolean,
            typing: Boolean,
        ): Boolean {
            return instanceRef?.get()?.handleGlobalShortcut(
                keyCode, repeatCount, ctrlHeld, shiftHeld, altHeld, typing,
            ) ?: false
        }

        const val ACTION_KEY_TEST = "com.farid.arrowcursor.KEY_TEST"
        const val EXTRA_KEY_NAME = "key_name"
        const val ACTION_POINTER_COMMAND = "com.farid.arrowcursor.POINTER_COMMAND"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_DX = "dx"
        const val EXTRA_DY = "dy"
        const val EXTRA_DIRECTION = "direction"
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "arrow_cursor_channel"
    }
}
