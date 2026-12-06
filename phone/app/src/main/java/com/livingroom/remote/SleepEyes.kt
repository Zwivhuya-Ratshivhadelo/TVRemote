package com.livingroom.remote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/** Two glowing eyes slumbering: drooping, nodding off and jerking up, swaying, yawning, one eye fighting to stay open. */
class SleepEyes(ctx: Context) : View(ctx) {

    private val start = SystemClock.uptimeMillis()
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(238, 242, 255) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pupil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(11, 13, 24) }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val lid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(205, 216, 255); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    private val clip = Path()

    init { setBackgroundColor(Color.BLACK) }

    override fun onDraw(c: Canvas) {
        val t = ((SystemClock.uptimeMillis() - start) % 12_000L) / 120f   // 0..100 through the 12-second loop
        val u = minOf(width, height) * 0.55f / 150f                         // the face is 150 units wide
        val fx = (width - 150 * u) / 2f
        val fy = (height - 78 * u) / 2f

        c.save()
        // The head: sways, nods off and jerks back up (turns about a point below the eyes).
        c.translate(fx + kf(t, HEAD_T, HEAD_X) * u, fy + kf(t, HEAD_T, HEAD_Y) * u)
        c.rotate(kf(t, HEAD_T, HEAD_R), 75 * u, 94 * u)
        val g = kf(t, GLOW_T, GLOW_V)
        eye(c, u, 0f, t, kf(t, LEFT_T, LEFT_V), g)
        eye(c, u, 90f, t, kf(t, RIGHT_T, RIGHT_V), g)
        c.restore()
        postInvalidateOnAnimation()
    }

    private fun eye(c: Canvas, u: Float, x: Float, t: Float, lidPct: Float, g: Float) {
        c.save()
        c.translate(x * u, 0f)
        // A yawn: the eyes stretch tall then wide.
        c.scale(kf(t, SQ_T, SQ_X), kf(t, SQ_T, SQ_Y), 30 * u, 39 * u)
        r.set(0f, 0f, 60 * u, 78 * u)
        // Soft glow around the eye.
        for (i in 1..12) {
            val k = 1f - i / 13f
            glow.color = Color.argb((g * 55 * k * k).toInt().coerceIn(0, 255), 140, 170, 255)
            glow.strokeWidth = 2.2f * u
            val e = i * 2f * u
            c.drawRoundRect(r.left - e, r.top - e, r.right + e, r.bottom + e, 28 * u + e, 28 * u + e, glow)
        }
        c.drawRoundRect(r, 28 * u, 28 * u, white)
        clip.reset(); clip.addRoundRect(r, 28 * u, 28 * u, Path.Direction.CW)
        c.clipPath(clip)
        val px = 30 + kf(t, PU_T, PU_X)
        val py = 42 + kf(t, PU_T, PU_Y)
        c.drawCircle(px * u, py * u, 16 * u, pupil)
        c.drawCircle((px - 4.5f) * u, (py - 5.5f) * u, 4.5f * u, shine)
        // The lid comes down from the top, its edge a lit curve.
        val h = lidPct / 100f * 78 * u
        val ry = 12 * u
        c.drawRect(-4 * u, -2 * u, 64 * u, maxOf(0f, h - ry), lid)
        r.set(-4 * u, h - 2 * ry, 64 * u, h)
        c.drawArc(r, 0f, 180f, true, lid)
        edge.strokeWidth = 3 * u
        r.set(-4 * u, h - 2 * ry + 1.5f * u, 64 * u, h - 1.5f * u)
        c.drawArc(r, 0f, 180f, false, edge)
        c.restore()
    }

    private fun kf(t: Float, times: FloatArray, values: FloatArray): Float {
        for (i in 1 until times.size) if (t <= times[i]) {
            val a = (t - times[i - 1]) / (times[i] - times[i - 1])
            val e = a * a * (3 - 2 * a)
            return values[i - 1] + (values[i] - values[i - 1]) * e
        }
        return values.last()
    }

    companion object {
        private fun f(vararg v: Float) = v
        val HEAD_T = f(0f, 10f, 19f, 21.5f, 24f, 27f, 38f, 47f, 53f, 58f, 62f, 70f, 75f, 86f, 91f, 100f)
        val HEAD_X = f(0f, -10f, -4f, 0f, 0f, 0f, 10f, 6f, 6f, 0f, 0f, -8f, -10f, 0f, 0f, 0f)
        val HEAD_Y = f(0f, 0f, 16f, -8f, 2f, 0f, 0f, 8f, 8f, -4f, 0f, 0f, -3f, 12f, 12f, 0f)
        val HEAD_R = f(0f, -3f, -6f, 1f, 0f, 0f, 3f, 4f, 4f, 0f, 0f, -4f, -7f, -2f, -2f, 0f)
        val SQ_T = f(0f, 54f, 57f, 60f, 63f, 65f, 100f)
        val SQ_X = f(1f, 1f, .86f, 1.1f, .97f, 1f, 1f)
        val SQ_Y = f(1f, 1f, 1.16f, .9f, 1.03f, 1f, 1f)
        val PU_T = f(0f, 10f, 19f, 21.5f, 24f, 38f, 47f, 53f, 58f, 61f, 64f, 75f, 86f, 91f, 100f)
        val PU_X = f(0f, -6f, 0f, 0f, 5f, 6f, 0f, 0f, -7f, 7f, 0f, -6f, 0f, 0f, 0f)
        val PU_Y = f(3f, 5f, 11f, -4f, -2f, 6f, 10f, 10f, -5f, -5f, 2f, -3f, 10f, 10f, 3f)
        val LEFT_T = f(0f, 12f, 19f, 21.5f, 28f, 40f, 47f, 53f, 58f, 66f, 72f, 75f, 79f, 86f, 91f, 100f)
        val LEFT_V = f(45f, 68f, 86f, 22f, 48f, 74f, 104f, 104f, 30f, 58f, 86f, 40f, 66f, 104f, 104f, 45f)
        val RIGHT_T = f(0f, 12f, 19f, 21.8f, 28f, 40f, 47.5f, 53.5f, 58.5f, 66f, 72f, 82f, 86f, 91f, 100f)
        val RIGHT_V = f(48f, 72f, 90f, 25f, 52f, 78f, 104f, 104f, 34f, 66f, 104f, 104f, 104f, 104f, 48f)
        val GLOW_T = f(0f, 25f, 50f, 75f, 88f, 100f)
        val GLOW_V = f(.45f, .65f, .35f, .65f, .35f, .45f)
    }
}
