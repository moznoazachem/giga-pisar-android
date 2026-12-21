package ru.gigapisar.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import ru.gigapisar.R
import kotlin.math.roundToInt

/**
 * A column of buttons next to the floating button after a dictation: "Send" and the edits
 * the Brain can make. The first one, "Send", is the filled one; the column is laid out from
 * the top, so the caller lists the choices top to bottom.
 */
@SuppressLint("ViewConstructor")
class TakeChoicesView(
    context: Context,
    /** The buttons stick to this side of the column: the side the floating button is on. */
    rightAligned: Boolean,
    /** Any touch outside the column: it goes away. */
    private val onOutside: () -> Unit,
) : LinearLayout(context) {
    class Choice(
        val id: String,
        val label: String,
        val icon: Int,
        val primary: Boolean,
        /** The folded column: a small round button with three dots and no label. */
        val compact: Boolean = false,
        /** A small round button with an arrow toward the floating button: it folds the column. */
        val fold: Boolean = false,
    )

    private val density = resources.displayMetrics.density

    /** Size of the buttons relative to the original; takes effect with the next [setChoices]. */
    var sizeFactor = 1f

    /** The column is above the floating button: the fold arrow points down to it, else up. */
    var foldPointsDown = true
        set(value) {
            field = value
            for (i in 0 until childCount) getChildAt(i).invalidate()
        }

    private val night =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    init {
        orientation = VERTICAL
        gravity = if (rightAligned) Gravity.END else Gravity.START
        // Room for the shadows around the buttons.
        val pad = (10 * density).roundToInt()
        setPadding(pad, pad, pad, pad)
        clipToPadding = false
        clipChildren = false
    }

    fun setChoices(
        choices: List<Choice>,
        onPick: (Choice) -> Unit,
    ) {
        removeAllViews()
        choices.forEachIndexed { index, choice ->
            val round = choice.compact || choice.fold
            val view = if (round) roundButton(choice) { onPick(choice) } else chip(choice) { onPick(choice) }
            addView(
                view.apply { tag = choice.id },
                (if (round) LayoutParams(dp(36), dp(36)) else LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
                    .apply { if (index > 0) topMargin = dp(10) },
            )
        }
    }

    override fun onDetachedFromWindow() {
        // Off the screen however it went: an endless animation would run for the life of the service.
        setBusy(false)
        super.onDetachedFromWindow()
    }

    /** The icon a working button had before its spinner took its place. */
    private var spinning: Pair<TextView, android.graphics.drawable.Drawable?>? = null

    /**
     * While the Brain works on one of them, the buttons wait; the one pressed ([id]) spins
     * in place of its icon, so it is plain that the work has begun.
     */
    fun setBusy(
        busy: Boolean,
        id: String? = null,
    ) {
        spinning?.let { (chip, icon) ->
            (chip.compoundDrawables[0] as? Spinner)?.stop()
            chip.setCompoundDrawables(icon, null, null, null)
        }
        spinning = null
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val working = busy && id != null && child.tag == id
            child.isEnabled = !busy
            child.alpha = if (busy && !working) 0.55f else 1f
            if (working && child is TextView) {
                val icon = child.compoundDrawables[0]
                // The icon's own colour: white on "Send", the accent on the rest.
                val spinner = Spinner(iconColorOf(child), dp(20), density * sizeFactor)
                child.setCompoundDrawables(spinner, null, null, null)
                spinner.start(child)
                spinning = child to icon
            }
        }
    }

    private fun iconColorOf(chip: TextView): Int = chip.getTag(R.id.choice_icon_tint) as? Int ?: chip.currentTextColor

    /** A ring with a gap, turning: drawn in the icon's place. */
    private class Spinner(
        color: Int,
        private val size: Int,
        density: Float,
    ) : android.graphics.drawable.Drawable() {
        private val paint =
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 2.5f * density
                strokeCap = android.graphics.Paint.Cap.ROUND
                this.color = color
            }
        private var angle = 0f
        private var animator: android.animation.ValueAnimator? = null

        init {
            setBounds(0, 0, size, size)
        }

        fun setColor(color: Int) {
            paint.color = color
        }

        fun start(host: View) {
            animator =
                android.animation.ValueAnimator.ofFloat(0f, 360f).apply {
                    duration = 900
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener {
                        angle = it.animatedValue as Float
                        host.invalidate()
                    }
                    start()
                }
        }

        fun stop() {
            animator?.cancel()
            animator = null
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val inset = paint.strokeWidth
            val r = android.graphics.RectF(inset, inset, size - inset, size - inset)
            canvas.drawArc(r, angle, 270f, false, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = size

        override fun getIntrinsicHeight(): Int = size
    }

    /** A finger slid on a button: the column follows it (deltas in screen pixels). */
    var onDragStart: (() -> Unit)? = null
    var onDrag: ((dx: Float, dy: Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null

    /** About 2 mm, as for the floating button: less is a press, more moves the column. */
    private val dragSlop =
        maxOf(android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat(), RecordingButton.DRAG_SLOP_DP * density)
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (kotlin.math.abs(event.rawX - downX) > dragSlop || kotlin.math.abs(event.rawY - downY) > dragSlop)) {
                    // The button under the finger gets a cancel, so it is not pressed.
                    dragging = true
                    lastX = event.rawX
                    lastY = event.rawY
                    onDragStart?.invoke()
                }
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutside()
            return true
        }
        if (dragging) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY
                    if (dx != 0f || dy != 0f) onDrag?.invoke(dx, dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    onDragEnd?.invoke()
                }
            }
            return true
        }
        return super.onTouchEvent(event)
    }

    /** A small circle: three dots (the folded column) or an arrow (fold it). */
    private fun roundButton(
        choice: Choice,
        onClick: () -> Unit,
    ): View {
        val ink = Color.parseColor(if (night) "#8AB4FF" else "#3D7CF7")
        val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        val line =
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 2.4f * density * sizeFactor
                strokeCap = android.graphics.Paint.Cap.ROUND
                strokeJoin = android.graphics.Paint.Join.ROUND
            }
        val step = 7.5f * density * sizeFactor
        val radius = 2.4f * density * sizeFactor
        val arm = 6.5f * density * sizeFactor
        val rise = 3.5f * density * sizeFactor
        val arrow = android.graphics.Path()
        return object : View(context) {
            override fun onDraw(canvas: android.graphics.Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                if (!choice.fold) {
                    for (i in -1..1) canvas.drawCircle(cx + i * step, cy, radius, dot)
                    return
                }
                // A chevron toward the floating button: the way the column goes when it folds.
                val tip = if (foldPointsDown) rise else -rise
                arrow.reset()
                arrow.moveTo(cx - arm, cy - tip)
                arrow.lineTo(cx, cy + tip)
                arrow.lineTo(cx + arm, cy - tip)
                canvas.drawPath(arrow, line)
            }
        }.apply {
            background =
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(if (night) "#EB2B2F36" else "#EBFFFFFF"))
                }
            elevation = dp(3).toFloat()
            isClickable = true
            isFocusable = false
            contentDescription = choice.label
            setOnClickListener { onClick() }
        }
    }

    private fun chip(
        choice: Choice,
        onClick: () -> Unit,
    ): View {
        val accent = Color.parseColor(if (night) "#4C8DFF" else "#3D7CF7")
        val surface = Color.parseColor(if (night) "#2B2F36" else "#FFFFFF")
        val ink = Color.parseColor(if (night) "#F1F3F6" else "#1A1D23")
        val iconTint = if (choice.primary) Color.WHITE else if (night) Color.parseColor("#8AB4FF") else accent
        return TextView(context).apply {
            text = choice.label
            textSize = 15f * sizeFactor
            // One line, never broken or hyphenated: the window is as wide as the longest label.
            isSingleLine = true
            maxLines = 1
            ellipsize = null
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            setTextColor(if (choice.primary) Color.WHITE else ink)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(16), 0)
            compoundDrawablePadding = dp(8)
            ContextCompat.getDrawable(context, choice.icon)?.mutate()?.let { icon ->
                icon.setTint(iconTint)
                icon.setBounds(0, 0, dp(20), dp(20))
                // Left, not "start": the column is measured before it is on screen, when "start"
                // is not resolved yet, and the icon would take room the label was measured for.
                setCompoundDrawables(icon, null, null, null)
            }
            // Flat and solid, not glass: on a busy screen the labels have to read at a glance.
            background =
                GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(if (choice.primary) accent else surface)
                }
            elevation = dp(4).toFloat()
            isClickable = true
            isFocusable = false
            contentDescription = choice.label
            setTag(R.id.choice_icon_tint, iconTint)
            setOnClickListener {
                animate().scaleX(0.96f).scaleY(0.96f).setDuration(70).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                }.start()
                onClick()
            }
        }
    }

    private fun dp(value: Int): Int = (value * density * sizeFactor).roundToInt()
}
