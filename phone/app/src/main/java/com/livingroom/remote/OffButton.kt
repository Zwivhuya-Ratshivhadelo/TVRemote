package com.livingroom.remote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/** The TV is off: one round power button with a red outline that slowly breathes. Tapped: rings pulse out until the TV is on. */
class OffButton(ctx: Context) : View(ctx) {
    private var since = 0L
    val switching get() = since > 0 && SystemClock.uptimeMillis() - since < 20_000
    fun pressed() { since = SystemClock.uptimeMillis(); invalidate() }
    fun reset() { since = 0L; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val icon = Path()

    init { setBackgroundColor(Color.BLACK) }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) * 0.12f
        val now = SystemClock.uptimeMillis()
        val d = resources.displayMetrics.density
        if (switching) {
            // Rings going out.
            for (k in 0 until 3) {
                val p = ((now - since + k * 530) % 1600) / 1600f
                line.color = Color.argb((150 * (1 - p)).toInt(), 255, 255, 255); line.strokeWidth = 2 * d
                c.drawCircle(cx, cy, r * (1 + 1.3f * p), line)
            }
        } else {
            // Slow red breath around the button.
            val b = (sin(now / 4000.0 * 2 * PI) * 0.5 + 0.5).toFloat()
            for (i in 1..8) {
                line.color = Color.argb((b * 40 * (1 - i / 9f)).toInt(), 229, 72, 77); line.strokeWidth = 3 * d
                c.drawCircle(cx, cy, r + i * 3 * d, line)
            }
        }
        fill.shader = RadialGradient(cx, cy - r * 0.25f, r * 1.2f, Color.rgb(58, 58, 62), Color.rgb(31, 31, 34), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, fill)
        line.color = if (switching) Color.WHITE else Color.rgb(229, 72, 77); line.strokeWidth = 2 * d
        c.drawCircle(cx, cy, r, line)
        // The power symbol.
        val s = r * 0.42f
        line.color = Color.WHITE; line.strokeWidth = 2.4f * d
        c.drawLine(cx, cy - s * 1.05f, cx, cy - s * 0.15f, line)
        icon.reset(); icon.addArc(cx - s, cy - s, cx + s, cy + s, -60f, 300f)
        c.drawPath(icon, line)
        postInvalidateOnAnimation()
    }
}
