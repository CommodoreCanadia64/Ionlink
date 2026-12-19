package app.ioniq5.bluelink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

// The face's components: Btn and Pill look slightly raised, lit from above on a darker lip; text in
// the face's sizes and weights.

fun Context.dp(v: Float) = (v * resources.displayMetrics.density).toInt()

fun Context.text(s: String, size: Float, color: Int, weight: Int = 400, spacing: Float = 0f, lines: Int = 1): TextView = TextView(this).apply {
    text = s; textSize = size; setTextColor(color)
    typeface = Typeface.create(Typeface.SANS_SERIF, weight, false)
    letterSpacing = spacing
    if (lines == 1) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END } else maxLines = lines
    includeFontPadding = false
}

fun Context.row(gap: Float = 0f, vararg kids: View): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    kids.forEachIndexed { i, k -> addView(k, (k.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)); if (i > 0) (k.layoutParams as LinearLayout.LayoutParams).marginStart = dp(gap) }
}

fun View.weight(w: Float = 1f): View = apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w) }
fun View.width(dp: Float): View = apply { layoutParams = LinearLayout.LayoutParams(context.dp(dp), LinearLayout.LayoutParams.WRAP_CONTENT) }

fun rounded(fill: Int, radius: Float, ctx: Context, stroke: Int = 0, strokeW: Float = 1f) = GradientDrawable().apply {
    setColor(fill); cornerRadius = ctx.dp(radius).toFloat(); if (stroke != 0) setStroke(ctx.dp(strokeW), stroke)
}

/** a raised button: Btn(label, tint, on, sub) from the face; lit while its tap effect shows */
@SuppressLint("ViewConstructor")
class Btn(ctx: Context, var label: String, var tint: Int = C.TXT, var on: Boolean = false, var sub: String = "", var key: String = "", val pill: Boolean = false, val onTap: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val h get() = if (pill) 34f else if (sub != "") 58f else 46f

    init { isClickable = true }

    override fun onMeasure(w: Int, hs: Int) {
        setMeasuredDimension(resolveSize(context.dp(80f), w), (h * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val g = G(c); c.save(); c.scale(d, d)
        val w = width / d; val hh = height / d
        val fx = Repo.face.fxOn && Repo.face.fx == key && key != ""
        val r = if (pill) 14f else 16f
        val pressed = isPressed
        // the lip, then the face of the button lit from above, its border, and a bright rim along the top
        g.rect(0f, 0f, w, hh, radius = r, fill = if (on || fx) alpha(tint, if (pill) 0.22f else 0.30f) else alpha(C.WHITE, if (pill) 0.08f else 0.09f))
        val top = if (pressed) 2f else 0f
        val bg = when {
            fx -> linear(0f, top, 0f, hh - 3, alpha(tint, if (pill) 0.6f else 0.55f), alpha(tint, if (pill) 0.38f else 0.32f))
            on -> linear(0f, top, 0f, hh - 3, alpha(tint, if (pill) 0.28f else 0.55f), alpha(tint, if (pill) 0.06f else 0.13f))
            else -> linear(0f, top, 0f, hh - 3, alpha(C.WHITE, if (pill) 0.14f else 0.20f), alpha(C.WHITE, if (pill) 0.02f else 0.03f))
        }
        val border = if (fx) tint else if (on) alpha(tint, if (pill) 0.38f else 0.65f) else C.EDGE
        g.rect(0f, top, w, hh - 3, radius = r, fill = rgb(0x000000))
        g.rect(0f, top, w, hh - 3, radius = r, fill = bg, stroke = border, width = if (fx && !pill) 2f else 1f)
        g.line(r, top + 1, w - r, top + 1, stroke = linear(r, 0f, w - r, 0f, CLEAR, alpha(C.WHITE, 0.55f), CLEAR), width = 1f, round = false)
        val tc = if (pill) (if (fx) C.WHITE else if (on) tint else C.DIM) else if (on || fx) C.WHITE else tint
        if (sub != "" && !pill) {
            g.text(label, w / 2, top + (hh - 3) / 2 - 7, 14f, tc, 500)
            g.text(sub, w / 2, top + (hh - 3) / 2 + 10, 10f, if (on || fx) alpha(C.WHITE, 0.75f) else C.DIM)
        } else g.text(label, w / 2, top + (hh - 3) / 2, if (pill) 12f else 14f, tc, if (pill) 400 else 500)
        c.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { isPressed = true; invalidate() }
            MotionEvent.ACTION_CANCEL -> { isPressed = false; invalidate() }
            MotionEvent.ACTION_UP -> { isPressed = false; invalidate(); if (e.x in 0f..width.toFloat() && e.y in 0f..height.toFloat()) onTap() }
        }
        return true
    }
}

/** a round glass button in the header, its inside drawn by the caller */
@SuppressLint("ViewConstructor")
class RoundBtn(ctx: Context, val bg: () -> Int, val ring: () -> Int, val draw: G.(Float) -> Unit, val live: () -> Boolean = { false }, val onTap: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    var pop = 0L
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((42 * d).toInt(), (45 * d).toInt())
    override fun onDraw(c: Canvas) {
        val g = G(c); c.save(); c.scale(d, d)
        val s = if (System.currentTimeMillis() - pop < 250) 1.1f else 1f
        g.scale(s, s, 21f, 22f) {
            g.circle(21f, 24f, 21f, fill = bg())
            g.circle(21f, 21f, 21f, fill = rgb(0x000000))
            g.circle(21f, 21f, 21f, fill = linear(0f, 0f, 0f, 42f, alpha(C.WHITE, 0.20f), alpha(C.WHITE, 0.03f)), stroke = ring(), width = 1f)
            g.arc(21f, 21f, 19.5f, -50f, 100f, stroke = alpha(C.WHITE, 0.5f), width = 1.2f)
            draw(g, 42f)
        }
        c.restore()
        if (s > 1f || live()) postInvalidateOnAnimation()
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) { pop = System.currentTimeMillis(); invalidate(); onTap() }
        return true
    }
}


/** a bar split into colored parts, in proportion (the trips tab's energy use) */
@SuppressLint("ViewConstructor")
class SplitBar(ctx: Context, private val parts: List<Pair<Float, Int>>) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val d = ctx.resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (10 * d).toInt())
    override fun onDraw(c: Canvas) {
        val total = parts.sumOf { it.first.toDouble() }.toFloat()
        if (total <= 0f) { p.color = alpha(C.WHITE, 0.08f); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 5 * d, 5 * d, p); return }
        val gap = 2 * d
        val shown = parts.filter { it.first > 0 }
        val w = width - gap * (shown.size - 1)
        var x = 0f
        c.save(); c.clipPath(android.graphics.Path().apply { addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 5 * d, 5 * d, android.graphics.Path.Direction.CW) })
        for ((v, col) in shown) { val sw = w * v / total; p.color = col; c.drawRect(x, 0f, x + sw, height.toFloat(), p); x += sw + gap }
        c.restore()
    }
}

/** a thin track filled to level (0..1): the service tab's place between the last service and the next */
@SuppressLint("ViewConstructor")
class Track(ctx: Context, private val level: Float, private val color: Int) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val d = ctx.resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (6 * d).toInt())
    override fun onDraw(c: Canvas) {
        val r = 3 * d
        p.color = alpha(C.WHITE, 0.08f); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        val x = width * level.coerceIn(0f, 1f)
        if (x > 0) { p.color = color; c.drawRoundRect(0f, 0f, maxOf(x, 2 * r), height.toFloat(), r, r, p) }
    }
}
