package ru.gigapisar.overlay

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * A plate of the same glass as the floating button: a rim, light caught along the top, a faint
 * blue below. Denser than the button, as it carries words; [fill] is how dense, 0..1. Smoked
 * glass on a dark theme: clear one over a black chat turns muddy grey.
 */
class GlassPlate(
    private val density: Float,
    private val night: Boolean,
) : Drawable() {
    var fill = 0.9f
        set(value) {
            field = value
            invalidateSelf()
        }

    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val light = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
            color = if (night) 0x66000000 else 0x401A3D7A
        }
    private val rim =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.3f * density
            color = if (night) 0x4DFFFFFF else 0xE6FFFFFF.toInt()
        }
    private val box = RectF()

    override fun onBoundsChange(bounds: Rect) {
        val top = bounds.top.toFloat()
        val h = bounds.height().toFloat()
        tint.shader = LinearGradient(0f, top + h * 0.45f, 0f, top + h, 0x003D7CF7, 0x2A3D7CF7, Shader.TileMode.CLAMP)
        light.shader = LinearGradient(0f, top, 0f, top + h * 0.45f, if (night) 0x24FFFFFF else 0xB3FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        body.color = ((fill.coerceIn(0f, 1f) * 255).toInt() shl 24) or (if (night) 0x2A303A else 0xFFFFFF)
        round(canvas, 0f, body)
        round(canvas, 0f, tint)
        round(canvas, 2.5f * density, light)
        round(canvas, 0.5f * density, edge)
        round(canvas, 1.5f * density, rim)
    }

    private fun round(
        canvas: Canvas,
        inset: Float,
        paint: Paint,
    ) {
        box.set(bounds)
        box.inset(inset, inset)
        val r = box.height() / 2
        canvas.drawRoundRect(box, r, r, paint)
    }

    /** Tells the system the shape in which it blurs what is behind. */
    override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, bounds.height() / 2f)

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
