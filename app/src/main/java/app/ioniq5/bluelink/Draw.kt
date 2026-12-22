package app.ioniq5.bluelink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.max

// Colours and drawing calls shaped like the owl face's canvas (circle, rect, line, path, radial,
// linear, alpha, mix), so the face's drawing ports over line for line. Units are dp: the caller
// scales the canvas by the screen's density first.

fun alpha(c: Int, a: Float): Int {
    val aa = (Color.alpha(c) * a.coerceIn(0f, 1f)).toInt()
    return (c and 0x00ffffff) or (aa shl 24)
}

fun mix(a: Int, b: Int, t: Float): Int {
    val u = t.coerceIn(0f, 1f)
    fun ch(x: Int, y: Int) = (x + (y - x) * u).toInt()
    return Color.argb(ch(Color.alpha(a), Color.alpha(b)), ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
}

fun rgb(hex: Long): Int = (0xff000000 or hex).toInt()

const val CLEAR = 0

/** Evenly spaced stops, as owl spaces them. */
fun radial(cx: Float, cy: Float, r: Float, vararg colors: Int): Shader =
    RadialGradient(cx, cy, max(r, 0.01f), colors, null, Shader.TileMode.CLAMP)

fun linear(x0: Float, y0: Float, x1: Float, y1: Float, vararg colors: Int): Shader {
    val dx = if (x0 == x1 && y0 == y1) 0.01f else 0f
    return LinearGradient(x0, y0, x1 + dx, y1, colors, null, Shader.TileMode.CLAMP)
}

class G(val c: Canvas) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rf = RectF()
    private val bp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun fillP(fill: Any): Paint {
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        when (fill) { is Int -> p.color = fill; is Shader -> { p.color = Color.BLACK; p.shader = fill } }
        return p
    }

    private fun strokeP(stroke: Any, width: Float, cap: Paint.Cap = Paint.Cap.BUTT): Paint {
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = width; p.strokeCap = cap
        p.strokeJoin = Paint.Join.ROUND
        when (stroke) { is Int -> p.color = stroke; is Shader -> { p.color = Color.BLACK; p.shader = stroke } }
        return p
    }

    fun circle(cx: Float, cy: Float, r: Float, fill: Any? = null, stroke: Any? = null, width: Float = 1f) {
        if (r <= 0f) return
        if (fill != null) c.drawCircle(cx, cy, r, fillP(fill))
        if (stroke != null) c.drawCircle(cx, cy, r, strokeP(stroke, width))
    }

    fun rect(x: Float, y: Float, w: Float, h: Float, radius: Float = 0f, fill: Any? = null, stroke: Any? = null, width: Float = 1f) {
        if (w <= 0f || h <= 0f) return
        rf.set(x, y, x + w, y + h)
        val r = minOf(radius, w / 2, h / 2)
        if (fill != null) c.drawRoundRect(rf, r, r, fillP(fill))
        if (stroke != null) c.drawRoundRect(rf, r, r, strokeP(stroke, width))
    }

    fun line(x1: Float, y1: Float, x2: Float, y2: Float, stroke: Any, width: Float = 1f, round: Boolean = true) {
        c.drawLine(x1, y1, x2, y2, strokeP(stroke, width, if (round) Paint.Cap.ROUND else Paint.Cap.BUTT))
    }

    fun path(pts: List<FloatArray>, closed: Boolean = false, fill: Any? = null, stroke: Any? = null, width: Float = 1f, round: Boolean = true, smooth: Boolean = false) {
        if (pts.isEmpty()) return
        path.reset(); path.moveTo(pts[0][0], pts[0][1])
        if (!smooth || pts.size < 3) for (i in 1 until pts.size) path.lineTo(pts[i][0], pts[i][1])
        else {
            // a curve through every point, its bends no longer than the stretch they're on (so no loops at corners); a closed outline's repeated last point is left out
            val n = if (closed && pts[0].contentEquals(pts.last())) pts.size - 1 else pts.size
            fun at(i: Int) = if (closed) pts[(i + n) % n] else pts[i.coerceIn(0, n - 1)]
            for (i in 0 until if (closed) n else n - 1) {
                val p0 = at(i - 1); val p1 = at(i); val p2 = at(i + 1); val p3 = at(i + 2)
                val seg = kotlin.math.hypot(p2[0] - p1[0], p2[1] - p1[1])
                val before = kotlin.math.hypot(p1[0] - p0[0], p1[1] - p0[1]); val after = kotlin.math.hypot(p3[0] - p2[0], p3[1] - p2[1])
                val k1 = minOf(seg, before) / 3 / max(kotlin.math.hypot(p2[0] - p0[0], p2[1] - p0[1]), 0.001f)
                val k2 = minOf(seg, after) / 3 / max(kotlin.math.hypot(p3[0] - p1[0], p3[1] - p1[1]), 0.001f)
                path.cubicTo(p1[0] + (p2[0] - p0[0]) * k1, p1[1] + (p2[1] - p0[1]) * k1, p2[0] - (p3[0] - p1[0]) * k2, p2[1] - (p3[1] - p1[1]) * k2, p2[0], p2[1])
            }
        }
        if (closed) path.close()
        if (fill != null) c.drawPath(path, fillP(fill))
        if (stroke != null) c.drawPath(path, strokeP(stroke, width, if (round) Paint.Cap.ROUND else Paint.Cap.BUTT))
    }

    /** owl's arc: angles in degrees clockwise from twelve o'clock */
    fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float, stroke: Any, width: Float = 1f) {
        rf.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(rf, start - 90f, sweep, false, strokeP(stroke, width, Paint.Cap.ROUND))
    }

    fun image(b: Bitmap?, x: Float, y: Float, w: Float, h: Float) {
        if (b == null) return
        rf.set(x, y, x + w, y + h)
        c.drawBitmap(b, null, rf, bp)
    }

    /** text centred on (x, y) */
    fun text(s: String, x: Float, y: Float, size: Float, color: Int, weight: Int = 400, spacing: Float = 0f) {
        p.reset(); p.isAntiAlias = true; p.color = color; p.textSize = size; p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.SANS_SERIF, weight, false)
        p.letterSpacing = spacing
        val fm = p.fontMetrics
        c.drawText(s, x, y - (fm.ascent + fm.descent) / 2, p)
    }

    inline fun scale(sx: Float, sy: Float, px: Float, py: Float, block: () -> Unit) {
        val n = c.save(); c.scale(sx, sy, px, py); block(); c.restoreToCount(n)
    }

    inline fun rotate(deg: Float, px: Float, py: Float, block: () -> Unit) {
        val n = c.save(); c.rotate(deg, px, py); block(); c.restoreToCount(n)
    }

    inline fun translate(dx: Float, dy: Float, block: () -> Unit) {
        val n = c.save(); c.translate(dx, dy); block(); c.restoreToCount(n)
    }

    inline fun clip(x: Float, y: Float, w: Float, h: Float, block: () -> Unit) {
        val n = c.save(); c.clipRect(x, y, x + w, y + h); block(); c.restoreToCount(n)
    }
}
