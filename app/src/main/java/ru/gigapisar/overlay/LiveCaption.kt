package ru.gigapisar.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The words heard so far, above the field while the person is still speaking: settled words are
 * dark, those the model may still change are grey. Takes no touches and no focus. For fields that
 * cannot be typed into live.
 */
class LiveCaption(
    private val service: AccessibilityService,
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var attached = false

    private val view =
        TextView(service).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(SETTLED)
            maxLines = LINES
            val h = (14 * density).roundToInt()
            val v = (9 * density).roundToInt()
            setPadding(h, v, h, v)
            background =
                GradientDrawable().apply {
                    setColor(0xF5FFFFFF.toInt())
                    cornerRadius = 15 * density
                    setStroke(density.roundToInt().coerceAtLeast(1), 0x1F000000)
                }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    private val params =
        WindowManager
            .LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START }

    /** [pillShown]: the wave sits right above the field, the words go over it. */
    fun show(
        settled: String,
        tentative: String,
        anchor: Rect?,
        pillShown: Boolean,
    ) {
        if (settled.isBlank() && tentative.isBlank()) {
            hide()
            return
        }
        val screen = ScreenSize.of(service, windowManager)
        val gap = (10 * density).roundToInt()
        val width = min(screen.x - 2 * gap, (WIDTH_DP * density).roundToInt())
        fit(settled, tentative, width)
        val w = view.measuredWidth
        val h = view.measuredHeight
        val pill = if (pillShown) (PILL_DP * density).roundToInt() + gap / 2 else 0
        if (anchor != null && !anchor.isEmpty) {
            params.x = (anchor.centerX() - w / 2).coerceIn(gap, max(gap, screen.x - w - gap))
            val above = anchor.top - gap - pill - h
            params.y = if (above > gap * 4) above else anchor.bottom + gap + pill
        } else {
            params.x = (screen.x - w) / 2
            params.y = screen.y - (140 * density).roundToInt() - pill - h
        }
        params.y = params.y.coerceIn(gap, max(gap, screen.y - h - gap))
        params.width = w
        params.height = h
        try {
            if (attached) {
                windowManager.updateViewLayout(view, params)
            } else {
                windowManager.addView(view, params)
                attached = true
            }
        } catch (_: Exception) {
            attached = false
        }
    }

    fun hide() {
        if (!attached) return
        attached = false
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
            // Already gone.
        }
    }

    /** A long take shows its end: words go from the start until the rest fits. */
    private fun fit(
        settled: String,
        tentative: String,
        width: Int,
    ) {
        val whole = if (settled.isEmpty() || tentative.isEmpty()) settled + tentative else "$settled $tentative"
        var from = max(0, whole.length - MAX_CHARS)
        if (from > 0) from = whole.indexOf(' ', from).let { if (it < 0) from else it + 1 }
        while (true) {
            val text = SpannableStringBuilder(if (from > 0) "…" else "").append(whole, from, whole.length)
            val grey = text.length - min(tentative.length, whole.length - from)
            text.setSpan(ForegroundColorSpan(TENTATIVE), grey, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            view.maxWidth = width
            view.text = text
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val next = whole.indexOf(' ', from) + 1
            if ((view.layout?.lineCount ?: 0) <= LINES || next <= from) return
            from = next
        }
    }

    private companion object {
        const val LINES = 4
        const val MAX_CHARS = 300
        const val WIDTH_DP = 420
        const val PILL_DP = 30
        const val SETTLED = 0xD9000000.toInt()
        const val TENTATIVE = 0x80000000.toInt()
    }
}
