package ru.gigapisar.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import kotlin.math.roundToInt

class OverlayManager(
    private val service: AccessibilityService,
    onRecordingStart: () -> Unit,
    onRecordingStop: () -> Unit,
    private val onRecordingCancel: () -> Unit,
    private val onLocked: () -> Unit,
) {
    companion object {
        private const val POSITION_PREFERENCES = "overlay_position"
        private const val POSITION_X_KEY = "x"
        private const val POSITION_Y_KEY = "y"

        private const val GEOMETRY_KEY = "geometry"

        /** The window before the small button: saved positions were measured for it. */
        private const val OLD_BUTTON_SIZE_DP = 120

        /** Tight around the small button at rest, so it blocks no more of the screen than it shows. */
        private const val IDLE_SIZE_DP = 64

        /** Roomier while recording: the halos and the time under the circle have to fit. */
        private const val ACTIVE_SIZE_DP = 104
        private const val EDGE_MARGIN_DP = 0

        /** The arrows-and-bin hint next to the button. */
        private const val BAR_MAX_DP = 150
        private const val BAR_MIN_DP = 100

        /** A thrown button glides on like a puck on ice: this far ahead per unit of speed (ms). */
        private const val GLIDE_PROJECT_MS = 80f

        /** Slower than this when let go (dp per ms) is a move, not a throw: the button stays put. */
        private const val MIN_THROW_DP_PER_MS = 0.5f

        /** How far the column of buttons after a dictation was moved from its usual place. */
        private const val CHOICES_INWARD_KEY = "choices_inward"
        private const val CHOICES_AWAY_KEY = "choices_away"
        private const val GLIDE_MS = 260L

        /** A dragged button trails the finger by about this much: it is heavy and never jumps. */
        private const val FOLLOW_MS = 120f

        /** The lock and the bin wait this long: a touch that turns into a drag never shows them. */
        private const val HINT_DELAY_MS = RecordingButton.DRAG_WINDOW_MS
        private const val HINT_FADE_IN_MS = 220L
        private const val HINT_FADE_OUT_MS = 150L
    }

    private val density =
        service.resources.displayMetrics.density

    private var scale = 1f

    /** The button's window is bigger while a recording or a recognition is under way. */
    private var expanded = false

    private val buttonSize: Int
        get() = ((if (expanded) ACTIVE_SIZE_DP else IDLE_SIZE_DP) * density * scale).roundToInt()

    /** Transparent room between the window's edge and the circle while recording. */
    private val activeInset: Int
        get() = ((ACTIVE_SIZE_DP / 2f - RecordingButton.ACTIVE_RADIUS_DP) * density * scale).roundToInt()

    private val edgeMargin =
        (EDGE_MARGIN_DP * density).roundToInt()

    /** Where the small window was before it grew, to put it back exactly. */
    private var idleX = 0
    private var idleY = 0

    /** The button was moved while its window was big: its place is where it is now. */
    private var movedWhileExpanded = false

    private val windowManager =
        service.getSystemService(
            WindowManager::class.java,
        )

    private val button =
        RecordingButton(service)

    private val params =
        WindowManager
            .LayoutParams(
                buttonSize,
                buttonSize,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity =
                    Gravity.TOP or Gravity.START
            }

    private var attached = false

    /** The finger's speed while dragging, px per ms, smoothed: what a throw carries on with. */
    private var flingVx = 0f
    private var flingVy = 0f
    private var flingAt = 0L
    private var flingX = 0f
    private var flingY = 0f
    private var glide: android.animation.ValueAnimator? = null

    /** Where the dragged button is headed, before rounding to pixels. */
    private var dragX = 0f
    private var dragY = 0f
    private var followFrameAt = 0L

    /*
     * While recording: the strip with the time and "‹ ‹ Cancel" next to the button and the
     * lock above it, each in its own window that takes no touches (the strip takes a tap on
     * "Cancel" once hands-free). The button window was added first, so these never cover it:
     * they are placed beside it, not over it.
     */
    private val bar = RecordingBar(service)
    private val lock = LockBadge(service)
    private var chromeShown = false

    /** The hints are on screen, not just placed and waiting for [HINT_DELAY_MS]. */
    private var chromeRevealed = false
    private val revealChrome =
        Runnable {
            if (!chromeShown || chromeRevealed) return@Runnable
            chromeRevealed = true
            bar.animate().alpha(1f).setDuration(HINT_FADE_IN_MS).start()
            lock.animate().alpha(1f).setDuration(HINT_FADE_IN_MS).start()
        }
    private var homeX = 0
    private var homeY = 0

    /** Where the hint's window starts when nothing is sliding. */
    private var barHomeX = 0
    private var barMargin = (8 * density).roundToInt()

    /** The strip's width at rest, before a slide shortens it. */
    private var barBase = 0

    private val barParams =
        WindowManager
            .LayoutParams(
                0,
                ((RecordingBar.HEIGHT_DP + 2 * RecordingBar.SHADOW_DP) * density).roundToInt(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START }

    private val lockParams =
        WindowManager
            .LayoutParams(
                ((LockBadge.WIDTH_DP + 2 * LockBadge.SHADOW_DP) * density).roundToInt(),
                ((LockBadge.HEIGHT_DP + 2 * LockBadge.SHADOW_DP) * density).roundToInt(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START }

/*
 * Position that should be displayed on the next frame.
 */
    private var targetX = 0
    private var targetY = 0

/*
 * Prevents scheduling multiple frame callbacks.
 */
    private var frameUpdateScheduled = false

    private var pendingFrameUpdate: Runnable? = null

    init {
        button.onRecordingStart =
            onRecordingStart

        button.onRecordingStop =
            onRecordingStop

        button.onDragStart =
            ::beginDrag

        button.onDrag =
            ::moveBy

        button.onDragEnd =
            ::savePosition

        button.onSwipe = ::followSwipe

        button.onLock = {
            revealChromeNow()
            lock.locked = true
            lock.progress = 0f
            bar.handsFree = true
            barParams.flags = barParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            updateWindow(bar, barParams)
            onLocked()
        }

        button.onCancel = {
            hideChrome()
            onRecordingCancel()
        }

        bar.onCancel = {
            hideChrome()
            onRecordingCancel()
        }
    }

    fun attach() {
        if (attached) {
            return
        }

        restorePosition()
        syncTargets()

        try {
            windowManager.addView(
                button,
                params,
            )

            attached = true
        } catch (_: Exception) {
            attached = false
        }
    }

    fun setButtonVisible(visible: Boolean) {
        if (!attached && visible) {
            attach()
        }

        if (!attached) {
            return
        }

        if (visible) {
            button.showAnimated()
        } else {
            hideChrome()
            button.hideAnimated()
        }
    }

    /** How dense the glass of the button is (the settings slider). */
    fun setGlassOpacity(value: Float) {
        if (Glass.opacity == value) return
        Glass.opacity = value
        button.invalidate()
    }

    /** Resizes the button (the settings slider); keeps its centre where it was and on screen. */
    fun setScale(value: Float) {
        stopGlide()
        if (value == scale) return
        val oldSize = buttonSize
        scale = value
        button.sizeScale = value
        val newSize = buttonSize
        params.width = newSize
        params.height = newSize
        val bounds = getScreenBounds()
        params.x =
            (params.x + (oldSize - newSize) / 2).coerceIn(edgeMargin, (bounds.width - newSize - edgeMargin).coerceAtLeast(edgeMargin))
        params.y =
            (params.y + (oldSize - newSize) / 2).coerceIn(edgeMargin, (bounds.height - newSize - edgeMargin).coerceAtLeast(edgeMargin))
        if (attached) {
            try {
                windowManager.updateViewLayout(button, params)
            } catch (_: Exception) {
                // The view may be on its way out.
            }
        }
    }

    /** The button is a sample on its settings page, or while a slider there moves. */
    var previewing = false
        set(value) {
            if (field == value) return
            field = value
            // A sample on the settings page: it can be moved about, but a press records nothing.
            button.sampleOnly = value
        }

    /** Half-transparent while the app is not ready (no model yet): a tap then leads to setup. */
    fun setAvailable(available: Boolean) {
        button.dimmed = !available
    }

    /** Microphone level source for the pulse while recording. */
    fun setLevelSource(level: () -> Float) {
        button.level = level
    }

    fun setIdle() {
        hideChrome()
        keepScreenOn(false)
        button.setState(
            RecordingButton.State.IDLE,
        )
        setExpanded(false)
    }

    /**
     * Grows the button's window around its centre for a recording and shrinks it back after:
     * at rest the window is no bigger than the small button, so it swallows no stray touches.
     */
    private fun setExpanded(value: Boolean) {
        stopGlide()
        if (expanded == value) return
        val old = buttonSize
        if (value) {
            idleX = params.x
            idleY = params.y
            movedWhileExpanded = false
        }
        expanded = value
        val size = buttonSize
        val shift = (size - old) / 2
        params.width = size
        params.height = size
        if (!value && !movedWhileExpanded) {
            params.x = idleX
            params.y = idleY
        } else {
            val bounds = getScreenBounds()
            params.x = (params.x - shift).coerceIn(0, (bounds.width - size).coerceAtLeast(0))
            params.y = (params.y - shift).coerceIn(0, (bounds.height - size).coerceAtLeast(0))
        }
        syncTargets()
        if (attached) updateWindow(button, params)
    }

    /** Hints (strip and lock) only when the button itself started the recording. */
    fun setRecording(withHints: Boolean = true) {
        setExpanded(true)
        keepScreenOn(true)
        button.setState(
            RecordingButton.State.RECORDING,
        )
        if (withHints) showChrome()
    }

    /**
     * The strip and the lock draw around the floating button and make no sense without it: with the
     * button turned off a recording is shown by the pill instead.
     */
    val canShowStrip: Boolean
        get() = attached && button.visibility == android.view.View.VISIBLE

    val handsFree: Boolean
        get() = button.handsFree

    /**
     * A double press of the volume key: the recording already runs without anyone holding
     * anything, so the button says "Вставить" and a tap on it ends the recording. When the strip is
     * on screen it drops the lock hint and starts taking taps on "Cancel".
     */
    fun lockHandsFree() {
        button.handsFree = true
        button.setState(RecordingButton.State.RECORDING)

        if (!chromeShown) return

        lock.locked = true
        lock.progress = 0f
        bar.handsFree = true
        barParams.flags = barParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        updateWindow(bar, barParams)
    }

    /** Off in the settings: hold, speak, let go, as before; no slides and no strip. */
    var gestures: Boolean
        get() = button.gestures
        set(value) {
            button.gestures = value
        }

    fun setProcessing() {
        hideChrome()
        setExpanded(true)
        keepScreenOn(true)
        button.setState(
            RecordingButton.State.PROCESSING,
        )
    }

    /**
     * The button's window holds the screen awake while recording or recognizing, so a long
     * dictation is not cut off by the screen timeout. The pill does the same for the volume key.
     */
    private fun keepScreenOn(on: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val flags = if (on) params.flags or flag else params.flags and flag.inv()
        if (flags == params.flags) return
        params.flags = flags
        if (attached) updateWindow(button, params)
    }

    /** Strip and lock next to the button; skipped while the button is hidden. */
    private fun showChrome() {
        if (!canShowStrip) return
        hideChrome()
        dropChromeWindows()
        homeX = params.x
        homeY = params.y

        val bounds = getScreenBounds()
        val size = buttonSize
        val centerX = homeX + size / 2
        val centerY = homeY + size / 2
        val left = centerX < bounds.width / 2
        // The middle of the screen is where "cancel" lies.
        button.inwardSign = if (left) 1f else -1f

        val barHeight = barParams.height
        // The hint starts right at the circle, over the transparent rim of the button's window,
        // and runs toward the middle of the screen.
        val reach = size / 2 - activeInset + (4 * density).roundToInt()
        val room = if (left) bounds.width - barMargin - (centerX + reach) else centerX - reach - barMargin
        val barWidth = minOf(room, (BAR_MAX_DP * density * scale.coerceAtLeast(1f)).roundToInt())
        if (barWidth >= (BAR_MIN_DP * density).roundToInt()) {
            bar.side = if (left) 1 else -1
            barBase = barWidth
            barParams.width = barWidth
            barHomeX = if (left) centerX + reach else centerX - reach - barWidth
            barParams.x = barHomeX
            barParams.y = centerY - barHeight / 2
            barParams.flags = barParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            bar.restart()
            bar.alpha = 0f
            addWindow(bar, barParams)
            button.barSide = if (left) 1 else -1
        }

        // The lock goes above the button, or below it when the button sits near the top.
        val gap = ((RecordingButton.ACTIVE_RADIUS_DP * scale + 8) * density).roundToInt()
        val above = centerY - gap - lockParams.height
        val below = lockParams.height + gap + centerY <= bounds.height
        val down = above < statusBarHeight() && below
        lock.locked = false
        lock.progress = 0f
        lock.pointsDown = down
        button.lockSign = if (down) 1f else -1f
        lockParams.x = centerX - lockParams.width / 2
        lockParams.y = if (down) centerY + gap else above.coerceAtLeast(0)
        lock.alpha = 0f
        addWindow(lock, lockParams)
        chromeShown = true
        // Placed but unseen for a moment: the slides work at once, the picture comes in softly.
        chromeRevealed = false
        button.postDelayed(revealChrome, HINT_DELAY_MS)
    }

    private fun revealChromeNow() {
        button.removeCallbacks(revealChrome)
        revealChrome.run()
    }

    private fun dropChromeWindows() {
        button.removeCallbacks(revealChrome)
        bar.animate().cancel()
        lock.animate().cancel()
        removeWindow(bar)
        removeWindow(lock)
    }

    /** Overlays are kept out of the status bar, so the lock must fit below it. */
    private fun statusBarHeight(): Int {
        val id = service.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) service.resources.getDimensionPixelSize(id) else (24 * density).roundToInt()
    }

    private fun hideChrome() {
        if (!chromeShown) return
        chromeShown = false
        button.removeCallbacks(revealChrome)
        bar.handsFree = false
        moveButtonTo(homeX, homeY)
        if (!chromeRevealed) {
            dropChromeWindows()
            return
        }
        chromeRevealed = false
        // No taps on a hint that is fading away.
        barParams.flags = barParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        updateWindow(bar, barParams)
        for (view in listOf(bar, lock)) {
            view
                .animate()
                .alpha(0f)
                .setDuration(HINT_FADE_OUT_MS)
                .withEndAction { if (!chromeShown) removeWindow(view) }
                .start()
        }
    }

    /**
     * Follows a slide that started on the button: toward "cancel" the button goes along with
     * the finger and the strip shortens in front of it; toward the lock it rises a little and
     * the arrow climbs. (0, 0) puts everything back.
     */
    private fun followSwipe(
        inward: Float,
        up: Float,
    ) {
        if (!chromeShown) return
        // A slide that began before the hints came in brings them in now.
        if (inward > 0f || up > 0f) revealChromeNow()
        val shiftX = (inward * button.inwardSign).roundToInt()
        val rise = (minOf(up, 24 * density) * -button.lockSign).roundToInt()
        lock.progress = up / (80 * density * RecordingButton.gestureScale(scale))
        bar.cancelProgress = inward / (110 * density * RecordingButton.gestureScale(scale))
        button.barSide = if (rise != 0 || bar.parent == null) 0 else bar.side
        moveButtonTo(homeX + shiftX, homeY - rise)
        if (bar.parent != null) {
            if (bar.side < 0) {
                // The far end stays put; the button eats the strip as it slides toward "cancel".
                barParams.width = (barBase + shiftX).coerceAtLeast(1)
            } else {
                barParams.x = barHomeX + shiftX
                barParams.width = (barBase - shiftX).coerceAtLeast(1)
            }
            updateWindow(bar, barParams)
        }
    }

    private fun moveButtonTo(
        x: Int,
        y: Int,
    ) {
        if (!attached || (params.x == x && params.y == y)) return
        params.x = x
        params.y = y
        targetX = x
        targetY = y
        updateWindow(button, params)
    }

    private fun addWindow(
        view: android.view.View,
        layout: WindowManager.LayoutParams,
    ) {
        try {
            windowManager.addView(view, layout)
        } catch (_: Exception) {
            // No overlay right now: recording works without the hints.
        }
    }

    private fun updateWindow(
        view: android.view.View,
        layout: WindowManager.LayoutParams,
    ) {
        if (view.parent == null) return
        try {
            windowManager.updateViewLayout(view, layout)
        } catch (_: Exception) {
            // The view may be on its way out.
        }
    }

    private fun removeWindow(view: android.view.View) {
        if (view.parent == null) return
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: Exception) {
            // Already gone.
        }
    }

    private var choices: TakeChoicesView? = null

    /** Where the column is and where it would be if never moved: for moving and shrinking it. */
    private class ChoicesPlace(
        val layout: WindowManager.LayoutParams,
        var homeX: Int,
        var homeY: Int,
        val inwardSign: Int,
        val awaySign: Int,
    )

    private var choicesPlace: ChoicesPlace? = null
    private var choicesPick: ((TakeChoicesView.Choice) -> Unit)? = null

    /** The column on screen is the sample from the settings. */
    var choicesSample = false
        private set

    /** Size of the buttons after a dictation, as set; a column that would not fit goes smaller. */
    var choicesScale = 1f

    /** Builds the column at the set size and measures it, enlarged only as far as the screen allows. */
    private fun fillChoices(
        view: TakeChoicesView,
        list: List<TakeChoicesView.Choice>,
        onPick: (TakeChoicesView.Choice) -> Unit,
        maxWidth: Int,
        maxHeight: Int,
    ) {
        fun measure(
            mode: Int,
            width: Int,
            height: Int,
        ) = view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(width, mode),
            android.view.View.MeasureSpec.makeMeasureSpec(height, mode),
        )
        view.sizeFactor = choicesScale
        view.setChoices(list, onPick)
        if (choicesScale > 1f) {
            measure(android.view.View.MeasureSpec.UNSPECIFIED, 0, 0)
            val fit = minOf(maxWidth.toFloat() / view.measuredWidth, maxHeight.toFloat() / view.measuredHeight)
            if (fit < 1f) {
                view.sizeFactor = maxOf(1f, choicesScale * fit)
                view.setChoices(list, onPick)
            }
        }
        measure(android.view.View.MeasureSpec.AT_MOST, maxWidth, maxHeight)
    }

    /** The buttons go in a row by the field, not in a column by the floating button. */
    var choicesInStrip = true

    /** The field the strip stands by, and whether the buttons are for a selection in it. */
    var stripField: () -> android.graphics.Rect? = { null }
    var stripSelection: () -> Boolean = { false }

    private val strip =
        ChoicesStrip(service, onMoved = { stripMoved?.invoke() }, button = {
            if (!attached || button.visibility != android.view.View.VISIBLE) {
                null
            } else {
                // The circle as it is at rest, wherever its window is now.
                val cx = params.x + buttonSize / 2
                val cy = params.y + buttonSize / 2
                val r = (RecordingButton.IDLE_RADIUS_DP * scale * density).roundToInt()
                android.graphics.Rect(cx - r, cy - r, cx + r, cy + r)
            }
        })

    private var stripMoved: (() -> Unit)? = null

    val stripBounds: android.graphics.Rect? get() = strip.bounds

    /** When the buttons last changed: the text changes that come with it are not the person's typing. */
    var choicesChangedAt = 0L
        private set

    fun followField() {
        if (strip.shown && !choicesSample) strip.follow(stripField())
    }

    /** Whether the buttons after a dictation are on screen. */
    val choicesShown: Boolean get() = choices?.parent != null || strip.shown

    /**
     * The buttons after a dictation, in a column above the floating button (below it when the
     * button sits near the top), on the same side of the screen as the button.
     */
    fun showChoices(
        list: List<TakeChoicesView.Choice>,
        onPick: (TakeChoicesView.Choice) -> Unit,
        onOutside: () -> Unit,
        onMoved: () -> Unit = {},
        /** Only to look at, from the settings: touches go through it. */
        sample: Boolean = false,
    ) {
        hideChoices()
        if (!attached || list.isEmpty()) return
        choicesChangedAt = android.os.SystemClock.uptimeMillis()
        if (choicesInStrip) {
            stripMoved = onMoved
            strip.show(list, choicesScale, if (sample) null else stripField(), !sample && stripSelection(), sample, onPick)
            choicesSample = sample && strip.shown
            return
        }
        val bounds = getScreenBounds()
        val size = buttonSize
        val centerX = (params.x + size / 2).coerceIn(0, bounds.width)
        val centerY = (params.y + size / 2).coerceIn(0, bounds.height)
        val right = centerX >= bounds.width / 2
        val view = TakeChoicesView(service, right, onOutside = onOutside)
        fillChoices(view, list, onPick, bounds.width, bounds.height)
        // A few pixels to spare: a window cut to the measured width may still break a label.
        val width = view.measuredWidth + (4 * density).roundToInt()
        val height = view.measuredHeight
        // Shown once the button is back to its size at rest.
        val radius = (RecordingButton.IDLE_RADIUS_DP * scale * density).roundToInt()
        val gap = (2 * density).roundToInt()
        val above = centerY - radius - gap - height
        val upward = above >= statusBarHeight()
        view.foldPointsDown = upward
        val maxX = maxOf(0, bounds.width - width)
        val maxY = maxOf(0, bounds.height - height)
        // The usual place, by the button; the column then goes where it was last moved to,
        // counted toward the middle of the screen and away from the button, so it still fits
        // when the button has changed sides.
        val pad = view.paddingLeft
        val homeX = (if (right) centerX + radius + pad - width else centerX - radius - pad).coerceIn(0, maxX)
        val homeY = if (upward) above else (centerY + radius + gap).coerceAtMost(maxY)
        val inwardSign = if (right) -1 else 1
        val awaySign = if (upward) -1 else 1
        val prefs = service.getSharedPreferences(POSITION_PREFERENCES, Context.MODE_PRIVATE)
        val inward = prefs.getInt(CHOICES_INWARD_KEY, 0)
        val away = prefs.getInt(CHOICES_AWAY_KEY, 0)
        lateinit var place: ChoicesPlace
        val layout =
            WindowManager
                .LayoutParams(
                    width,
                    height,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        (if (sample) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    // The column's padding is the shadow's room: the buttons line up with the circle.
                    x = (homeX + inward * inwardSign).coerceIn(0, maxX)
                    y = (homeY + away * awaySign).coerceIn(0, maxY)
                }
        // A finger that slides on a button takes the whole column along instead of pressing it.
        var fromX = 0f
        var fromY = 0f
        view.onDragStart = {
            fromX = layout.x.toFloat()
            fromY = layout.y.toFloat()
        }
        view.onDrag = { dx, dy ->
            fromX = (fromX + dx).coerceIn(0f, maxX.toFloat())
            fromY = (fromY + dy).coerceIn(0f, maxY.toFloat())
            layout.x = fromX.roundToInt()
            layout.y = fromY.roundToInt()
            updateWindow(view, layout)
            onMoved()
        }
        place = ChoicesPlace(layout, homeX, homeY, inwardSign, awaySign)
        view.onDragEnd = {
            prefs
                .edit()
                .putInt(CHOICES_INWARD_KEY, (layout.x - place.homeX) * place.inwardSign)
                .putInt(CHOICES_AWAY_KEY, (layout.y - place.homeY) * place.awaySign)
                .apply()
        }
        view.alpha = 0f
        view.translationY = (if (upward) 12 else -12) * density
        addWindow(view, layout)
        if (view.parent == null) return
        choices = view
        choicesSample = sample
        choicesPlace = place
        choicesPick = onPick
        view.animate().alpha(1f).translationY(0f).setDuration(160).start()
    }

    /**
     * The column after an edit or an undo: used buttons go, "Undo" comes and goes. It changes in
     * place: the end by the floating button and the side the buttons line up on stay put.
     */
    fun updateChoices(list: List<TakeChoicesView.Choice>) {
        choicesChangedAt = android.os.SystemClock.uptimeMillis()
        if (strip.shown) {
            strip.update(list, choicesScale)
            return
        }
        val view = choices ?: return
        val place = choicesPlace ?: return
        val pick = choicesPick ?: return
        if (list.isEmpty()) {
            hideChoices()
            return
        }
        val bounds = getScreenBounds()
        fillChoices(view, list, pick, bounds.width, bounds.height)
        val width = view.measuredWidth + (4 * density).roundToInt()
        val height = view.measuredHeight
        val layout = place.layout
        if (place.inwardSign < 0) {
            // On the right: the right edge stays.
            val grow = width - layout.width
            layout.x -= grow
            place.homeX -= grow
        }
        if (place.awaySign < 0) {
            // Above the button: the bottom stays.
            val grow = height - layout.height
            layout.y -= grow
            place.homeY -= grow
        }
        layout.width = width
        layout.height = height
        layout.x = layout.x.coerceIn(0, maxOf(0, bounds.width - width))
        layout.y = layout.y.coerceIn(0, maxOf(0, bounds.height - height))
        updateWindow(view, layout)
    }

    fun setChoicesBusy(
        busy: Boolean,
        id: String? = null,
    ) {
        choices?.setBusy(busy, id)
        strip.setBusy(busy, id)
    }

    fun hideChoices() {
        if (strip.shown) choicesSample = false
        strip.hide()
        val view = choices ?: return
        choices = null
        choicesSample = false
        choicesPlace = null
        choicesPick = null
        view.animate().cancel()
        // The spinner of a button the Brain still works on must not outlive the column.
        view.setBusy(false)
        removeWindow(view)
    }

    fun remove() {
        glide?.cancel()
        glide = null
        hideChoices()
        cancelPendingFrameUpdate()
        hideChrome()
        dropChromeWindows()

        if (!attached) {
            return
        }

        try {
            windowManager.removeView(button)
        } catch (_: Exception) {
            // View may already have been removed.
        }

        attached = false
    }

    private fun restorePosition() {
        laidOutFor = getScreenBounds()
        val preferences =
            service.getSharedPreferences(
                POSITION_PREFERENCES,
                Context.MODE_PRIVATE,
            )

        val bounds =
            getScreenBounds()

        val maxX =
            (bounds.width - buttonSize - edgeMargin)
                .coerceAtLeast(edgeMargin)

        val maxY =
            (bounds.height - buttonSize - edgeMargin)
                .coerceAtLeast(edgeMargin)

        // Positions saved for the old big window: the small one keeps the circle where it was.
        val moved =
            if (preferences.getInt(GEOMETRY_KEY, 1) < 2 && preferences.contains(POSITION_X_KEY)) {
                ((OLD_BUTTON_SIZE_DP - IDLE_SIZE_DP) / 2f * density * scale).roundToInt()
            } else {
                0
            }

        params.x =
            (
                preferences
                    .getInt(
                        POSITION_X_KEY,
                        maxX,
                    ) + moved
            ).coerceIn(
                edgeMargin,
                maxX,
            )

        // A new button starts just below the middle, where the thumb is.
        params.y =
            (
                preferences
                    .getInt(
                        POSITION_Y_KEY,
                        (bounds.height * 0.52f).roundToInt(),
                    ) + moved
            ).coerceIn(
                edgeMargin,
                maxY,
            )

        if (preferences.getInt(GEOMETRY_KEY, 1) < 2) {
            val edit = preferences.edit().putInt(GEOMETRY_KEY, 2)
            if (moved != 0) edit.putInt(POSITION_X_KEY, params.x).putInt(POSITION_Y_KEY, params.y)
            edit.apply()
        }
    }

    private fun syncTargets() {
        targetX = params.x
        targetY = params.y
    }

    /** A finger took the button to move it. */
    private fun beginDrag() {
        cancelPendingFrameUpdate()
        glide?.cancel()
        glide = null
        flingVx = 0f
        flingVy = 0f
        flingAt = android.os.SystemClock.uptimeMillis()
        flingX = button.touchX
        flingY = button.touchY
        followFrameAt = 0L
        dragX = params.x.toFloat()
        dragY = params.y.toFloat()
        syncTargets()
    }

    private fun moveBy(
        dx: Float,
        dy: Float,
    ) {
        if (!attached) {
            return
        }

        if (expanded) movedWhileExpanded = true

        // No magnet at the edges: the button goes with the finger and stays on the screen.
        val bounds = getScreenBounds()
        val size = buttonSize
        dragX = (dragX + dx).coerceIn(0f, (bounds.width - size).coerceAtLeast(0).toFloat())
        dragY = (dragY + dy).coerceIn(0f, (bounds.height - size).coerceAtLeast(0).toFloat())
        trackFling(button.touchX, button.touchY)

        targetX = dragX.roundToInt()
        targetY = dragY.roundToInt()
        scheduleFrameUpdate()
    }

    private fun scheduleFrameUpdate() {
        if (frameUpdateScheduled || !attached) {
            return
        }

        frameUpdateScheduled = true

        val update =
            Runnable {
                pendingFrameUpdate = null
                frameUpdateScheduled = false

                if (!attached) {
                    return@Runnable
                }

                if (
                    params.x == targetX &&
                    params.y == targetY
                ) {
                    followFrameAt = 0L
                    return@Runnable
                }

                // The button closes a share of the gap each frame: it trails the finger a little.
                val now = android.os.SystemClock.uptimeMillis()
                val dt = if (followFrameAt == 0L) 8f else (now - followFrameAt).toFloat().coerceIn(4f, 32f)
                followFrameAt = now
                val share = 1f - kotlin.math.exp(-dt / FOLLOW_MS)
                val gapX = targetX - params.x
                val gapY = targetY - params.y
                params.x = if (kotlin.math.abs(gapX) <= 2) targetX else params.x + (gapX * share).roundToInt().let { if (it == 0) gapX.coerceIn(-1, 1) else it }
                params.y = if (kotlin.math.abs(gapY) <= 2) targetY else params.y + (gapY * share).roundToInt().let { if (it == 0) gapY.coerceIn(-1, 1) else it }

                try {
                    windowManager.updateViewLayout(
                        button,
                        params,
                    )
                } catch (_: Exception) {
                    attached = false
                }

                if (params.x != targetX || params.y != targetY) scheduleFrameUpdate()
            }

        pendingFrameUpdate = update
        button.postOnAnimation(update)
    }

    /** The finger let go: the button glides on and stays where it stops. */
    private fun savePosition() {
        glideOn()
    }

    private fun trackFling(
        x: Float,
        y: Float,
    ) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = (now - flingAt).toFloat()
        if (dt <= 0f) return
        val k = (dt / 60f).coerceAtMost(1f)
        flingVx += ((x - flingX) / dt - flingVx) * k
        flingVy += ((y - flingY) / dt - flingVy) * k
        flingAt = now
        flingX = x
        flingY = y
    }

    /**
     * The finger let go of the clear drop: it glides on the way it was thrown and slows down,
     * at most up to the side of the screen.
     */
    private fun glideOn() {
        cancelPendingFrameUpdate()
        val bounds = getScreenBounds()
        val size = buttonSize
        val maxX = (bounds.width - size).coerceAtLeast(0).toFloat()
        val maxY = (bounds.height - size).coerceAtLeast(0).toFloat()
        // A pause before letting go is no throw.
        val idle = android.os.SystemClock.uptimeMillis() - flingAt > 80
        // Nor is a slow move: only a real throw sends the button on.
        val slow = kotlin.math.hypot(flingVx, flingVy) < MIN_THROW_DP_PER_MS * density
        val vx = if (idle || slow) 0f else flingVx
        val vy = if (idle || slow) 0f else flingVy
        val fromX = params.x.toFloat()
        val fromY = params.y.toFloat()
        val aimX = dragX + vx * GLIDE_PROJECT_MS
        val aimY = (dragY + vy * GLIDE_PROJECT_MS).coerceIn(0f, maxY)
        val toX = aimX.coerceIn(0f, maxX)
        if (toX == fromX && aimY == fromY) {
            settle()
            return
        }
        glide =
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = GLIDE_MS
                interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                addUpdateListener {
                    val f = it.animatedValue as Float
                    params.x = (fromX + (toX - fromX) * f).roundToInt()
                    params.y = (fromY + (aimY - fromY) * f).roundToInt()
                    syncTargets()
                    updateWindow(button, params)
                }
                addListener(
                    object : android.animation.AnimatorListenerAdapter() {
                        private var cancelled = false

                        override fun onAnimationCancel(animation: android.animation.Animator) {
                            cancelled = true
                        }

                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (glide === animation) glide = null
                            if (!cancelled) settle()
                        }
                    },
                )
                start()
            }
    }

    /** A glide still running when the window has to change: it stops here and stays here. */
    private fun stopGlide() {
        val running = glide ?: return
        glide = null
        running.cancel()
        settle()
    }

    private fun settle() {
        service
            .getSharedPreferences(POSITION_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putInt(POSITION_X_KEY, params.x)
            .putInt(POSITION_Y_KEY, params.y)
            .putInt(GEOMETRY_KEY, 2)
            .apply()
    }

    private fun cancelPendingFrameUpdate() {
        if (!frameUpdateScheduled) {
            return
        }

        pendingFrameUpdate?.let(button::removeCallbacks)
        pendingFrameUpdate = null
        frameUpdateScheduled = false
    }

    private fun getScreenBounds(): ScreenBounds {
        val size = ScreenSize.of(service, windowManager)
        return ScreenBounds(width = size.x, height = size.y)
    }

    /** The screen the button was last laid out on, to keep its edge when the screen changes. */
    private var laidOutFor: ScreenBounds? = null

    /**
     * The screen changed (a foldable opened or closed, rotation): the button keeps its
     * distance from the nearer side edge and its share of the height, and stays on screen.
     */
    fun onScreenChanged() {
        stopGlide()
        if (!attached) return
        val bounds = getScreenBounds()
        val before = laidOutFor
        var x = params.x
        var y = params.y
        if (before != null && before != bounds && before.width > 0 && before.height > 0) {
            val onRight = x + buttonSize / 2 > before.width / 2
            if (onRight) x = bounds.width - (before.width - x)
            y = (y.toLong() * bounds.height / before.height).toInt()
        }
        laidOutFor = bounds
        val maxX = (bounds.width - buttonSize - edgeMargin).coerceAtLeast(edgeMargin)
        val maxY = (bounds.height - buttonSize - edgeMargin).coerceAtLeast(edgeMargin)
        x = x.coerceIn(edgeMargin, maxX)
        y = y.coerceIn(edgeMargin, maxY)
        if (x != params.x || y != params.y) {
            params.x = x
            params.y = y
            syncTargets()
            updateWindow(button, params)
            if (chromeShown) {
                hideChrome()
                showChrome()
            }
        }
    }

    private data class ScreenBounds(
        val width: Int,
        val height: Int,
    )
}
