package ru.gigapisar.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the strip goes, apart from Android so it can be checked by a test. All in pixels. */
object StripPlace {
    data class Spot(
        val left: Int,
        val top: Int,
        val width: Int,
    )

    /**
     * Right above [field]; under it when the field is near the top of the screen. [floor] is the
     * top of the keyboard, or the bottom of the screen without one. [button] is the floating
     * button: the strip ends before it, or passes above it when it is in the middle.
     */
    fun of(
        field: IntArray?,
        button: IntArray?,
        width: Int,
        height: Int,
        ceiling: Int,
        floor: Int,
        gap: Int,
        lift: Int = 0,
        bottom: Int = floor,
        minWidth: Int = width / 2,
        /** How far down (up when negative) the person has moved it from its own place. */
        moved: Int = 0,
    ): Spot {
        val lowest = max(ceiling, floor - height)
        var top =
            when {
                field == null -> lowest - gap
                else -> {
                    val above = field[1] - gap - lift - height
                    val below = field[3] + gap
                    val high = (field[1] + field[3]) / 2 < ceiling + (floor - ceiling) / 3
                    when {
                        high && below <= lowest -> below
                        above >= ceiling -> above
                        below <= lowest -> below
                        // A field as tall as the screen: over its last lines, by the keyboard.
                        else -> lowest
                    }
                }
            }.coerceIn(ceiling, lowest)
        // Moved by hand it may lie over the keyboard too: the floor is only for its own place.
        if (moved != 0) top = (top + moved).coerceIn(ceiling, max(ceiling, bottom - height))
        var left = gap
        var right = width - gap
        if (button != null && button[1] < top + height && button[3] > top) {
            val before = button[0] - gap / 2
            val after = button[2] + gap / 2
            when {
                before - left >= max(minWidth, right - after) -> right = min(right, before)
                right - after >= minWidth -> left = max(left, after)
                moved == 0 && button[1] - gap - height >= ceiling -> top = button[1] - gap - height
            }
        }
        return Spot(left, top, right - left)
    }
}

/**
 * What to do with a dictation, as words on one plate of glass by the field: the chat stays in
 * sight but for its last line. The fold arrow is always at the right end; the words slide sideways
 * when there are many.
 */
class ChoicesStrip(
    private val service: AccessibilityService,
    /** Where the floating button is, to keep clear of it. */
    private val button: () -> Rect?,
    /** It is being moved: the time until it folds starts over. */
    private val onMoved: () -> Unit = {},
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var window: LinearLayout? = null

    /** A dialog and not a bare view: only a real window can have the system blur what is behind it. */
    private var dialog: Dialog? = null
    private var scroll: HorizontalScrollView? = null
    private var edits: TakeChoicesView? = null
    private var end: TakeChoicesView? = null
    private var layout: WindowManager.LayoutParams? = null
    private var pick: ((TakeChoicesView.Choice) -> Unit)? = null
    private var folded = false
    private var field: Rect? = null
    private var lift = 0

    /** Where the person has moved the plate to, counted from its own place by the field. */
    private val prefs = service.getSharedPreferences("choices_strip", Context.MODE_PRIVATE)
    private var movedX = prefs.getInt("x", 0)
    private var movedY = prefs.getInt("y", 0)

    /** The place it would have if never moved, and whether a finger holds it now. */
    private var homeX = 0
    private var homeY = 0
    private var dragging = false

    val shown: Boolean get() = dialog?.isShowing == true

    /** What the strip covers, for messages that must not lie under it. */
    val bounds: Rect?
        get() = layout?.takeIf { shown }?.let { Rect(it.x, it.y, it.x + it.width, it.y + it.height) }

    /** [selection]: the system's own "Copy, Paste" stands right above the field then. */
    fun show(
        list: List<TakeChoicesView.Choice>,
        scale: Float,
        field: Rect?,
        selection: Boolean,
        sample: Boolean,
        onPick: (TakeChoicesView.Choice) -> Unit,
    ) {
        hide()
        this.field = field
        lift = if (selection) (56 * density).roundToInt() else 0
        pick = onPick
        val edits = TakeChoicesView(service, rightAligned = false, row = true) {}
        val end = TakeChoicesView(service, rightAligned = true, row = true) {}
        val scroll =
            WordsScroll(service).apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(edits)
            }
        val root =
            Plate().apply {
                gravity = Gravity.CENTER_VERTICAL
                val side = (3 * density).roundToInt()
                setPadding(side, 0, side, 0)
                addView(scroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(end, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        this.edits = edits
        this.end = end
        this.scroll = scroll
        window = root
        val host = Dialog(service, android.R.style.Theme_Translucent_NoTitleBar)
        host.setCanceledOnTouchOutside(false)
        val pane = host.window ?: return
        pane.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        pane.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        pane.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                (if (sample) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
        )
        pane.setWindowAnimations(android.R.style.Animation_Toast)
        pane.decorView.setPadding(0, 0, 0, 0)
        host.setContentView(root)
        val blurs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && windowManager.isCrossWindowBlurEnabled
        val night =
            service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val glass = GlassPlate(density, night)
        // The person's own choice of a denser glass counts; words need more of it than the button.
        glass.fill = max(Glass.opacity, if (blurs) BLURRED_FILL else PLAIN_FILL)
        pane.setBackgroundDrawable(glass)
        layout = pane.attributes.apply { gravity = Gravity.TOP or Gravity.START }
        dialog = host
        try {
            // Should some firmware refuse, there is no plate; the dictation is in all the same.
            if (blurs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) pane.setBackgroundBlurRadius((BLUR_DP * density).roundToInt())
            fill(list, scale)
            pane.attributes = layout
            host.show()
        } catch (_: Exception) {
            hide()
        }
    }

    fun update(
        list: List<TakeChoicesView.Choice>,
        scale: Float,
    ) {
        if (!shown) return
        if (list.isEmpty()) {
            hide()
            return
        }
        fill(list, scale)
        scroll?.scrollTo(0, 0)
        apply()
    }

    /** The field moved or grew: the strip goes along. */
    fun follow(field: Rect?) {
        if (!shown || dragging || field == null || field.isEmpty || field == this.field) return
        this.field = field
        place()
        apply()
    }

    fun setBusy(
        busy: Boolean,
        id: String?,
    ) {
        edits?.setBusy(busy, id)
        end?.setBusy(busy, id)
    }

    fun hide() {
        if (window == null) return
        dragging = false
        // A spinner must not outlive the strip.
        setBusy(false, null)
        window = null
        scroll = null
        edits = null
        end = null
        layout = null
        pick = null
        val host = dialog
        dialog = null
        try {
            host?.dismiss()
        } catch (_: Exception) {
            // Already gone.
        }
    }

    /** The list comes as for the column, bottom to top; in a row the reading order is the other way. */
    private fun fill(
        list: List<TakeChoicesView.Choice>,
        scale: Float,
    ) {
        val onPick = pick ?: return
        folded = list.all { it.compact }
        val (last, rest) = list.reversed().partition { it.primary || it.compact || it.fold }
        edits?.let {
            it.sizeFactor = scale
            it.setChoices(rest, onPick)
        }
        end?.let {
            it.sizeFactor = scale
            it.setChoices(last, onPick)
        }
        scroll?.visibility = if (folded) View.GONE else View.VISIBLE
        place()
    }

    private fun place() {
        val root = window ?: return
        val params = layout ?: return
        val screen = ScreenSize.of(service, windowManager)
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        root.measure(View.MeasureSpec.makeMeasureSpec(screen.x, View.MeasureSpec.AT_MOST), free)
        val height = root.measuredHeight
        val gap = (8 * density).roundToInt()
        fun spot(moved: Int) =
            StripPlace.of(
                field = field?.let { intArrayOf(it.left, it.top, it.right, it.bottom) },
                button = button()?.let { intArrayOf(it.left, it.top, it.right, it.bottom) },
                width = screen.x,
                height = height,
                ceiling = (28 * density).roundToInt(),
                floor = KeyboardTop.of(service) ?: (screen.y - (48 * density).roundToInt()),
                gap = gap,
                lift = lift,
                bottom = screen.y,
                moved = moved,
            )
        homeY = spot(0).top
        val spot = spot(movedY)
        params.y = spot.top
        params.height = height
        // Folded, only the circle takes touches: the rest of the row is the app's again.
        params.width = if (folded) height else min(spot.width, (WIDTH_DP * density).roundToInt())
        // On a wide screen the plate is by the field's middle and not across the whole of it.
        val room = spot.left + spot.width - params.width
        homeX = if (folded) room else ((field?.centerX() ?: (screen.x / 2)) - params.width / 2).coerceIn(spot.left, room)
        params.x = (homeX + movedX).coerceIn(spot.left, max(spot.left, room))
    }

    private fun apply() {
        try {
            dialog?.window?.attributes = layout
        } catch (_: Exception) {
            // The view may be on its way out.
        }
    }

    /** The finger let go: the place is kept; close to its own place the plate goes back to it. */
    private fun dropped() {
        dragging = false
        val at = layout ?: return
        val near = (SNAP_DP * density).roundToInt()
        movedY = (at.y - homeY).takeIf { abs(it) > near } ?: 0
        // The full width plate has nowhere to go sideways: the circle's own place stays as it was.
        if (folded || at.width < ScreenSize.of(service, windowManager).x * 3 / 4) {
            movedX = (at.x - homeX).takeIf { abs(it) > near } ?: 0
        }
        prefs
            .edit()
            .putInt("x", movedX)
            .putInt("y", movedY)
            .apply()
        place()
        apply()
    }

    /** The words slide sideways only when they do not fit; otherwise the slide moves the plate. */
    private class WordsScroll(
        context: Context,
    ) : HorizontalScrollView(context) {
        val scrolls: Boolean get() = visibility == View.VISIBLE && (getChildAt(0)?.width ?: 0) > width

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean = scrolls && super.onInterceptTouchEvent(event)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = scrolls && super.onTouchEvent(event)
    }

    /** A finger that slides on the plate takes it along instead of pressing a word. */
    @SuppressLint("ViewConstructor")
    private inner class Plate : LinearLayout(service) {
        private val slop =
            max(ViewConfiguration.get(service).scaledTouchSlop.toFloat(), RecordingButton.DRAG_SLOP_DP * density)
        private var downX = 0f
        private var downY = 0f
        private var fromX = 0
        private var fromY = 0

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down(event)
                MotionEvent.ACTION_MOVE -> maybeBegin(event)
            }
            return dragging
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down(event)
                MotionEvent.ACTION_MOVE -> {
                    maybeBegin(event)
                    if (dragging) move(event)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) dropped()
            }
            return true
        }

        private fun down(event: MotionEvent) {
            downX = event.rawX
            downY = event.rawY
        }

        private fun maybeBegin(event: MotionEvent) {
            if (dragging) return
            val dx = abs(event.rawX - downX)
            val dy = abs(event.rawY - downY)
            val sideways = dx > slop && (scroll as? WordsScroll)?.scrolls != true
            if (!sideways && !(dy > slop && dy > dx)) return
            val at = layout ?: return
            dragging = true
            // From here on, so the plate does not jump by the way the finger has already gone.
            down(event)
            fromX = at.x
            fromY = at.y
            onMoved()
        }

        private fun move(event: MotionEvent) {
            val at = layout ?: return
            val screen = ScreenSize.of(service, windowManager)
            at.x = (fromX + event.rawX - downX).roundToInt().coerceIn(0, max(0, screen.x - at.width))
            at.y = (fromY + event.rawY - downY).roundToInt().coerceIn((28 * density).roundToInt(), max(0, screen.y - at.height))
            apply()
            onMoved()
        }
    }

    private companion object {
        const val SNAP_DP = 14
        const val WIDTH_DP = 440
        const val BLUR_DP = 14
        const val BLURRED_FILL = 0.55f
        const val PLAIN_FILL = 0.9f
    }
}

/** The top edge of the keyboard on screen; null when there is none. */
internal object KeyboardTop {
    fun of(service: AccessibilityService): Int? =
        try {
            service.windows
                .firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                ?.let { Rect().also(it::getBoundsInScreen) }
                ?.takeIf { !it.isEmpty }
                ?.top
        } catch (_: Exception) {
            null
        }
}
