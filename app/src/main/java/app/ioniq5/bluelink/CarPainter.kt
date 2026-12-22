package app.ioniq5.bluelink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** the render and the parts drawn over it (open hood, liftgate, charge port) */
class Images(private val open: (String) -> java.io.InputStream) {
    private fun load(name: String): Bitmap? = try { open(name).use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
    val car = load("cabin-render.png")
    // soft light on the ground, made by tools/lights.py: the lit floor, the headlights' beams, the taillights' glow
    val floor = load("light/floor.png"); val beams = load("light/beams.png"); val tails = load("light/tails.png")
    val bay = load("parts/bay.png"); val shade = load("parts/shade.png")
    val hood = load("parts/hood.png"); val hoodEdge = load("parts/hood_edge.png")
    val gate = load("parts/gate.png"); val gateEdge = load("parts/gate_edge.png")
    val portPlug = load("parts/port_plug.png"); val portDoor = load("parts/port_door.png"); val portEdge = load("parts/port_edge.png")
}

// The face's four canvases (the soft light under the car, the car itself, what doesn't move, what
// moves, a tap's effect) and its labels, ported from ioniq5.owl. Everything but the labels is drawn in
// the face's sideways frame (front to the right), turned upright.
object CarPainter {
    private fun sinf(x: Float) = sin(x.toDouble()).toFloat()
    private fun cosf(x: Float) = cos(x.toDouble()).toFloat()
    private val PIF = PI.toFloat()

    private const val AGSL = """
        uniform shader car;
        uniform float2 img;
        uniform float ix; uniform float iy; uniform float cw; uniform float ch;
        uniform float bw; uniform float bh; uniform float uw; uniform float uh;
        uniform float glint; uniform float time;
        half4 tex(float2 uv) {
          if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) { return half4(0.0); }
          return car.eval(uv * img);
        }
        half4 main(float2 d) {
          float fx = bw * 0.5 - (d.y - uh * 0.5);
          float fy = bh * 0.5 + (d.x - uw * 0.5);
          float2 uv = float2((fx - ix) / cw, (fy - iy) / ch);
          half4 c = tex(uv);
          if (c.a < 0.004) { return half4(0.0); }
          float2 t = float2(1.0 / 1500.0, 1.0 / 700.0);
          half4 n = (tex(uv + float2(t.x, 0.0)) + tex(uv - float2(t.x, 0.0)) + tex(uv + float2(0.0, t.y)) + tex(uv - float2(0.0, t.y))) * 0.25;
          half3 rgb = c.rgb + (c.rgb - n.rgb) * 0.35;
          half3 col = rgb / max(c.a, 0.001);
          float l = dot(col, half3(0.299, 0.587, 0.114));
          col = mix(half3(l), col, 1.15);
          col = (col - 0.5) * 1.06 + 0.5;
          float2 t3 = t * 3.0;
          float paint = smoothstep(0.22, 0.45, l) * (1.0 - smoothstep(0.85, 1.0, l));
          float sweep = 0.0;
          if (glint > 0.5) {
            float pos = 1.25 - fract(time * 0.55) * 1.5;
            sweep = exp(-pow((uv.x + (uv.y - 0.5) * 0.35 - pos) / 0.035, 2.0)) * 0.35;
          }
          float edge = c.a - min(min(tex(uv + float2(t3.x, 0.0)).a, tex(uv - float2(t3.x, 0.0)).a), min(tex(uv + float2(0.0, t3.y)).a, tex(uv - float2(0.0, t3.y)).a));
          col *= 1.0 + paint * 0.06 * (0.5 - uv.y);
          col += half3(sweep * paint + edge * 0.18);
          col = clamp(col, 0.0, 1.0);
          return half4(col * c.a, c.a);
        }
    """
    private var shader: Any? = null
    private val shaderPaint = Paint()

    /** the whole car in a box of f.UW x f.UH dp, at the canvas's origin; live adds what moves and the tap effects */
    fun draw(g: G, m: Model, f: Frame, im: Images, time: Float, live: Boolean) {
        sideways(g, f) { ground(g, m, f, im) }
        car(g, m, f, im, time)
        sideways(g, f) { still(g, m, f, im) }
        if (live && m.anim) sideways(g, f) { moving(g, m, f, time) }
        if (live) sideways(g, f) { effects(g, m, f, time) }
        labels(g, m, f, live)
    }

    private inline fun sideways(g: G, f: Frame, block: () -> Unit) {
        g.rotate(-90f, f.UW / 2, f.UH / 2) { g.translate((f.UW - f.boxW) / 2, (f.UH - f.carBoxH) / 2) { block() } }
    }

    /** what the car stands on: a faintly lit floor, dark under the car, the light of its lamps on it, and the colour of
     *  charging or climate while one runs */
    private fun ground(g: G, m: Model, f: Frame, im: Images) {
        val K = f.K
        g.image(im.floor, f.X(-250f), f.Y(-300f), 2000 * K, 1300 * K)
        if (m.lightsOn) {
            g.image(im.beams, f.X(1360f), f.Y(-300f), 700 * K, 1300 * K)
            g.image(im.tails, f.X(-420f), f.Y(-200f), 540 * K, 1100 * K)
        }
        if (!m.running && !m.charging) return
        val glow = if (m.charging) C.GREEN else m.climaColor
        val cx = f.ix + f.W / 2; val cy = f.iy + f.H / 2
        g.scale(2.1f, 1f, cx, cy) {
            g.circle(cx, cy, f.H * 0.62f, fill = radial(cx, cy, f.H * 0.62f, alpha(glow, 0.22f), alpha(glow, 0.04f), CLEAR))
        }
    }

    /** the outline of something to tap: a fine, smooth line with a soft halo, plain enough to read as a button */
    private fun touch(g: G, pts: List<FloatArray>, c: Int, strength: Float = 1f, closed: Boolean = true) {
        for ((w, a) in HALO) g.path(pts, closed = closed, stroke = alpha(c, a * strength), width = w, smooth = true)
        g.path(pts, closed = closed, stroke = alpha(mix(c, C.WHITE, 0.35f), 0.9f * strength), width = 1.5f, smooth = true)
    }
    private val HALO = listOf(9f to 0.04f, 6.5f to 0.06f, 4.2f to 0.10f, 2.8f to 0.16f)

    private fun car(g: G, m: Model, f: Frame, im: Images, time: Float) {
        val bmp = im.car ?: return
        // the shader needs a GPU canvas: the home-screen widget draws into a plain bitmap, so it gets the still picture
        if (Build.VERSION.SDK_INT >= 33 && g.c.isHardwareAccelerated) {
            val rs = (shader as? RuntimeShader) ?: RuntimeShader(AGSL).also {
                it.setInputShader("car", BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
                shader = it
            }
            rs.setFloatUniform("img", bmp.width.toFloat(), bmp.height.toFloat())
            rs.setFloatUniform("ix", f.ix); rs.setFloatUniform("iy", f.iy); rs.setFloatUniform("cw", f.W); rs.setFloatUniform("ch", f.H)
            rs.setFloatUniform("bw", f.boxW); rs.setFloatUniform("bh", f.carBoxH); rs.setFloatUniform("uw", f.UW); rs.setFloatUniform("uh", f.UH)
            rs.setFloatUniform("glint", if (m.face.fxOn) 1f else 0f); rs.setFloatUniform("time", time)
            shaderPaint.shader = rs
            g.c.drawRect(0f, 0f, f.UW, f.UH, shaderPaint)
        } else {
            sideways(g, f) { g.image(bmp, f.ix, f.iy, f.W, f.H) }
        }
    }

    /** a light line in three layers along x1..x2 at y, fading out at both ends */
    private fun glowLine(g: G, x1: Float, x2: Float, y: Float, c: Int, hi: Int, k: Float, wk: Float = 1f) {
        for ((w, s) in C.GLOWL) {
            val lc = if (s == 1f) hi else alpha(c, min(1f, s * k))
            g.line(x1, y, x2, y, stroke = linear(x1, y, x2, y, CLEAR, lc, lc, lc, lc, lc, CLEAR), width = w * wk)
        }
    }

    /** a light along a door's edge, following the car's side (Body.SIDE), fading out at both ends */
    private fun sill(g: G, f: Frame, d: Door, c: Int, hi: Int, k: Float) {
        val left = d.hy < 350
        val pts = Body.SIDE.filter { it[0] > d.x0 + 6 && it[0] < d.hx - 44 }.map { floatArrayOf(f.X(it[0]), f.Y(if (left) it[1] - 5 else 705 - it[1])) }
        if (pts.size < 2) return
        val x0 = pts.first()[0]; val x1 = pts.last()[0]
        fun fade(q: Int) = linear(x0, 0f, x1, 0f, CLEAR, q, q, q, q, q, CLEAR)
        for ((w, a) in SILLGLOW) g.path(pts, stroke = fade(alpha(c, a * k)), width = w, smooth = true)
        g.path(pts, stroke = fade(alpha(hi, k)), width = 1.7f, smooth = true)
    }
    private val SILLGLOW = listOf(15f to 0.04f, 11f to 0.06f, 7.5f to 0.10f, 5f to 0.18f, 3f to 0.35f)

    private fun still(g: G, m: Model, f: Frame, im: Images) {
        val st = m.st
        val ix = f.ix; val iy = f.iy; val W = f.W; val H = f.H; val K = f.K
        // defrost chosen for the next start: a faint blue line along the windshield
        if (m.face.defrost && !m.running) {
            val dl = f.pts(Geo.DEFLINE)
            for ((w, s) in C.GLOWL) {
                val lc = if (s == 1f) alpha(rgb(0xe4fbff), 0.95f) else alpha(C.COOL, min(1f, s * 1.5f))
                g.path(dl, stroke = linear(0f, iy + 160 * K, 0f, iy + 560 * K, CLEAR, lc, lc, CLEAR), width = w)
            }
        }
        for ((i, s) in Geo.SEATS.withIndex()) {
            val lv = m.shown.getOrElse(i) { 0 }
            if (lv == 0) continue
            val x0 = ix + (1 - s[3]) * W; val y0 = iy + s[0] * H
            val rw = (s[3] - s[1]) * W; val rh = (s[2] - s[0]) * H
            val cx = x0 + rw / 2; val cy = y0 + rh / 2
            val c = if (lv > 0) rgb(0xff5a36) else rgb(0x3aa8ff)
            val hi = if (lv > 0) rgb(0xffbda5) else rgb(0xbfe6ff)
            val a = (0.24f + 0.11f * abs(lv)) * m.strength
            g.scale(rw / rh, 1f, cx, cy) { g.circle(cx, cy, rh * 0.72f, fill = radial(cx, cy, rh * 0.72f, alpha(c, a), alpha(c, a * 0.4f), CLEAR)) }
            g.rect(x0 + 3, y0 + 3, rw - 6, rh - 6, radius = 10f, stroke = linear(x0, y0, x0, y0 + rh, alpha(hi, 0.75f * m.strength), alpha(c, 0.25f * m.strength), alpha(c, 0.05f)), width = 1f)
            dots(g, cx, cy, lv, c, hi, 0.7f * m.strength)
        }
        // chosen for the next climate start but not on yet: the seat's dots, and a thin orange ring on the wheel
        if (!m.running) {
            for ((i, s) in Geo.SEATS.withIndex()) {
                val lv = m.planned[i]
                if (lv == 0) continue
                val c = if (lv > 0) rgb(0xff5a36) else rgb(0x3aa8ff)
                val hi = if (lv > 0) rgb(0xffbda5) else rgb(0xbfe6ff)
                dots(g, ix + (1 - (s[1] + s[3]) / 2) * W, iy + (s[0] + s[2]) / 2 * H, lv, c, hi, 0.7f)
            }
            if (m.face.wheel) {
                val wx = ix + 0.605f * W; val wy = iy + 0.325f * H; val wr = 0.071f * H
                g.circle(wx, wy, wr, stroke = alpha(rgb(0xff8a1f), 0.08f), width = 11f)
                g.circle(wx, wy, wr, stroke = alpha(rgb(0xff9a3c), 0.18f), width = 5.5f)
                g.circle(wx, wy, wr, stroke = alpha(rgb(0xffc08a), 0.5f), width = 2f)
            }
        }
        if (m.wheelOn) {
            val wx = ix + 0.605f * W; val wy = iy + 0.325f * H; val wr = 0.071f * H
            g.circle(wx, wy, wr * 1.5f, fill = radial(wx, wy, wr * 1.5f, CLEAR, CLEAR, alpha(rgb(0xff8a1f), 0.42f * m.strength), CLEAR))
            g.circle(wx, wy, wr, stroke = alpha(rgb(0xff9a3c), 0.28f * m.strength), width = 5f)
            g.circle(wx, wy, wr, stroke = alpha(rgb(0xffd8ad), 0.95f * m.strength), width = 1.3f)
        }
        // doors: an open one swings out on its hinge, cut from the picture; a closed one carries the lock
        // state along its edge; an open window is a cyan light along the door's glass
        for (d in Frame.DOORS) {
            val open = m.ready && st!!.door(d.k) == true
            val win = m.ready && st!!.window(d.k) == true
            if (open) {
                g.rect(ix + d.x0 * K, iy + d.g0 * K, (d.x1 - 14 - d.x0) * K, (d.g1 - d.g0) * K, fill = linear(0f, iy + d.g0 * K, 0f, iy + d.g1 * K, rgb(0x0b0c0e), rgb(0x16181b), rgb(0x0b0c0e)))
                g.rotate(d.turn, ix + d.hx * K, iy + d.hy * K) {
                    g.clip(ix + d.x0 * K, iy + d.y0 * K, (d.x1 - d.x0) * K, (d.y1 - d.y0) * K) { g.image(im.car, ix, iy, W, H) }
                    glowLine(g, ix + d.x0 * K, ix + d.hx * K, iy + d.hy * K, C.AMBER, C.AMBERHI, 1.4f)
                    if (win) glowLine(g, ix + (d.x0 + 30) * K, ix + (d.hx - 40) * K, iy + d.wy * K, C.CYAN, C.CYANHI, 1.4f, 1.7f)
                }
            }
            if (!open && m.ready && st!!.locked != null) {
                val c = if (st.locked == true) C.LOCKC else C.UNLOCKC
                val hi = if (st.locked == true) C.LOCKHI else C.UNLOCKHI
                sill(g, f, d, c, mix(hi, C.WHITE, 0.25f), 1f)
            }
            if (win && !open) glowLine(g, ix + (d.x0 + 30) * K, ix + (d.hx - 40) * K, iy + d.wy * K, C.CYAN, C.CYANHI, 1.4f, 1.7f)
        }
        // the frunk: the hood tilts up on its hinge at the windshield, and the bay shows in front of it
        if (m.hoodOpen) {
            g.image(im.bay, ix, iy, W, H); g.image(im.shade, ix, iy, W, H)
            g.scale(0.5f, 1.03f, ix + 1095 * K, iy + 350 * K) { g.image(im.hood, ix, iy, W, H); g.image(im.hoodEdge, ix, iy, W, H) }
        }
        if (m.trunkOpen) {
            g.image(im.gate, ix - 78 * K, iy + 71 * K, 447 * K, 557 * K); g.image(im.gateEdge, ix - 78 * K, iy + 71 * K, 447 * K, 557 * K)
        }
        // the charge port: its door up over the plug, the cable from under it running back past the rear
        if (m.portOpen) {
            if (st!!.plugged == true) {
                val cc = if (m.charging) C.GREEN else C.CYAN
                val ch = if (m.charging) rgb(0xc9ffe2) else C.CYANHI
                g.scale(1.5f, 1f, ix + 150 * K, iy + 672 * K) {
                    g.circle(ix + 150 * K, iy + 672 * K, 46 * K, fill = radial(ix + 150 * K, iy + 672 * K, 46 * K, alpha(cc, 0.42f), alpha(cc, 0.12f), CLEAR))
                }
                val cable = cable(f)
                g.path(cable, stroke = alpha(cc, 0.06f), width = 14f)
                g.path(cable, stroke = rgb(0x121316), width = 6f)
                g.path(cable, stroke = alpha(cc, 0.22f), width = 5f)
                g.path(cable, stroke = alpha(ch, 0.9f), width = 1.4f)
                g.image(im.portPlug, ix, iy + 500 * K, 400 * K, 260 * K)
            }
            g.image(im.portDoor, ix, iy + 500 * K, 400 * K, 260 * K); g.image(im.portEdge, ix, iy + 500 * K, 400 * K, 260 * K)
        }
        if (m.lightsOn) lights(g, m, f)
        // the battery charging or warming, still while the animations are off (else drawn with them)
        if (m.battOn && !m.anim) battery(g, m, f, 0f, false)
        // what can be touched, outlined faintly while parked
        if (m.ready && !m.driving) {
            if (!m.hoodOpen) {
                touch(g, f.pts(Geo.HOODLINE), rgb(0xe8f2ff), 0.85f)
            }
            touch(g, f.pts(Geo.DASHLINE), rgb(0xff9a68), 0.8f)
            if (!m.portOpen) touch(g, f.pts(Geo.PORTLINE), C.CYAN, 0.85f)
            if (!m.battOn) battery(g, m, f, 0f, false)
            for (c in listOf(958f to 28f, 958f to 672f, 1478f to 350f, 22f to 350f)) {
                val x = ix + c.first * K; val y = iy + c.second * K
                g.circle(x, y, 21 * K, fill = alpha(rgb(0x05080a), 0.45f))
                for ((w, a) in HALO) g.circle(x, y, 21 * K, stroke = alpha(C.CYAN, a), width = w)
                g.circle(x, y, 21 * K, stroke = alpha(mix(C.CYAN, C.WHITE, 0.35f), 0.85f), width = 1.4f)
                g.circle(x, y, 6 * K, fill = alpha(C.CYAN, 0.8f))
            }
        }
    }

    private fun dots(g: G, cx: Float, cy: Float, lv: Int, c: Int, hi: Int, a: Float) {
        for (b in 0 until abs(lv)) {
            val dx = cx + (b - (abs(lv) - 1) / 2f) * 9
            g.circle(dx, cy, 6f, fill = radial(dx, cy, 6f, alpha(c, a), CLEAR))
            g.circle(dx, cy, 2.4f, fill = hi)
        }
    }

    private fun cable(f: Frame): List<FloatArray> {
        val p0x = f.ix + 140 * f.K; val p0y = f.iy + 704 * f.K
        return (0..8).map { k -> floatArrayOf(p0x - 120 * (1 - cosf(k / 8f * PIF / 2)), p0y + 34 * sinf(k / 8f * PIF / 2)) }
    }

    private fun noseAt(row: Float) = Geo.NOSE.first { it[0] == row }[1]
    private fun tailAt(row: Float) = Geo.TAIL.first { it[0] == row }[1]

    private fun lights(g: G, m: Model, f: Frame) {
        val ix = f.ix; val iy = f.iy; val W = f.W; val H = f.H; val K = f.K
        for (lamp in lamps()) {
            val lp = f.pts(lamp)
            for ((w, a) in LAMPGLOW) g.path(lp, stroke = alpha(rgb(0xe4f1ff), a), width = w, smooth = true)
            g.path(lp, stroke = C.WHITE, width = 2.2f, smooth = true)
        }
        for (hy in listOf(100f, 600f)) {
            val seg = Geo.NOSE.filter { abs(it[0] - hy) <= 30 }.map { floatArrayOf(ix + (it[1] - 7) * K, iy + it[0] * K) }
            g.path(seg, stroke = alpha(C.WHITE, 0.14f), width = 5f)
            g.path(seg, stroke = C.WHITE, width = 1.8f)
        }
        for (ty in listOf(120f, 180f, 520f, 580f)) {
            val rx0 = ix + (tailAt(ty) + 17) * K
            val ly = iy + ty * K
            g.scale(0.5f, 1f, rx0, ly) { g.circle(rx0, ly, 60 * K, fill = radial(rx0, ly, 60 * K, alpha(rgb(0xff4a58), 0.38f), alpha(rgb(0xff2a3a), 0.09f), CLEAR)) }
        }
        val ps = 5 * K
        for (q in Geo.TAILDIM) g.rect(f.X(q[0]) - ps / 2, f.Y(q[1]) - ps / 2, ps, ps, radius = 0.6f, fill = alpha(rgb(0x5a1418), 0.55f))
        for (q in Geo.TAILLIT) { val qx = f.X(q[0]); val qy = f.Y(q[1]); g.circle(qx, qy, ps * 1.6f, fill = radial(qx, qy, ps * 1.6f, alpha(rgb(0xff3030), 0.5f), CLEAR)) }
        for (q in Geo.TAILLIT) {
            g.rect(f.X(q[0]) - ps / 2, f.Y(q[1]) - ps / 2, ps, ps, radius = 0.6f, fill = rgb(0xff5a4a))
            g.rect(f.X(q[0]) - ps / 4, f.Y(q[1]) - ps / 4, ps / 2, ps / 2, fill = alpha(rgb(0xffd0c0), 0.8f))
        }
        val tl = Geo.TAIL.map { floatArrayOf(ix + (it[1] + 5) * K, iy + it[0] * K) }
        g.path(tl, stroke = linear(0f, iy + 100 * K, 0f, iy + 600 * K, CLEAR, alpha(rgb(0xff2a3a), 0.35f), alpha(rgb(0xff2a3a), 0.35f), CLEAR), width = 4f)
        g.path(tl, stroke = linear(0f, iy + 100 * K, 0f, iy + 600 * K, CLEAR, rgb(0xff6a50), rgb(0xff6a50), CLEAR), width = 1.1f)
        for (half in listOf(Geo.DRLHALF0, Geo.DRLHALF1)) {
            val hp = f.pts(half)
            g.path(hp, stroke = alpha(rgb(0xd6eaff), 0.10f), width = 14f)
            g.path(hp, stroke = alpha(rgb(0xeef6ff), 0.22f), width = 5f)
        }
        for (d in Geo.DRLPIX) {
            val s = if (d[1] < 350) 2.5f else -2.5f
            g.line(f.X(d[0]), f.Y(d[1] + s), f.X(d[2]), f.Y(d[1] - s), stroke = alpha(C.WHITE, 0.92f), width = 1f, round = false)
        }
        if (m.driving && !m.anim) {
            for (ly in listOf(16f, f.carBoxH - 16)) {
                for (k in 0..ceil(f.boxW / 90).toInt()) {
                    val dx = k * 90f
                    g.line(dx, ly, dx + 36, ly, stroke = alpha(C.WHITE, 0.26f * sinf(PIF * ((dx + 18) / f.boxW).coerceIn(0f, 1f))), width = 2f)
                }
            }
        }
    }

    private val LAMPGLOW = listOf(20f to 0.025f, 16f to 0.035f, 12.5f to 0.05f, 9.5f to 0.07f, 7f to 0.11f, 5f to 0.22f, 3.6f to 0.45f)
    private fun lamps() = listOf(Geo.LAMPL, Geo.LAMPL.map { floatArrayOf(it[0], 700 - it[1]) })

    /** the battery in the cargo area: green charging, orange warming; moving adds the shimmer, chevrons and heat waves */
    private fun battery(g: G, m: Model, f: Frame, time: Float, moving: Boolean) {
        val K = f.K; val B = Geo.BATT
        val t = if (m.charging && m.precond) 0.5f + 0.5f * sinf(time * 1.8f) else if (m.charging) 0f else 1f
        val idle = !m.battOn
        val bc = if (idle) m.batColor else mix(C.GREEN, C.HEAT, t)
        val hi = if (idle) mix(bc, C.WHITE, 0.6f) else mix(rgb(0xc9ffe2), rgb(0xffd6b0), t)
        val bx = f.X(B[0]); val by = f.Y(B[1]); val bw = B[2] * K; val bh = B[3] * K
        val fh = (bh - 18 * K) * ((m.st?.battery ?: 0) / 100f).coerceIn(0.06f, 1f)
        val dim = if (idle) 0.6f else 1f
        val fy = by + bh - 9 * K - fh
        val breath = if (moving) 0.85f + 0.15f * sinf(time * 2.4f) else 1f
        g.scale(1f, 1.4f, bx + bw / 2, by + bh / 2) {
            g.circle(bx + bw / 2, by + bh / 2, bw * 0.95f, fill = radial(bx + bw / 2, by + bh / 2, bw * 0.95f, alpha(bc, (if (moving) 0.3f else 0.28f * dim * dim) * breath), alpha(bc, 0.09f * dim * dim), CLEAR))
        }
        g.rect(bx, by, bw, bh, radius = 16 * K, fill = alpha(rgb(0x07090a), 0.8f))
        if (moving) {
            g.rect(bx + 9 * K, fy, bw - 18 * K, fh, radius = 9 * K, fill = linear(0f, by + bh, 0f, fy, alpha(mix(rgb(0x139a55), rgb(0xff5a1f), t), 0.6f), alpha(hi, 0.8f)))
            val sy = by + bh - 9 * K - ((time * 0.4f) % 1.4f) * fh
            g.clip(bx + 9 * K, fy, bw - 18 * K, fh) {
                g.rect(bx + 9 * K, sy - fh * 0.4f, bw - 18 * K, fh * 0.4f, fill = linear(0f, sy - fh * 0.4f, 0f, sy, CLEAR, alpha(C.WHITE, 0.45f), CLEAR))
            }
        } else {
            g.rect(bx + 9 * K, fy, bw - 18 * K, fh, radius = 9 * K, fill = linear(0f, by + bh, 0f, fy, alpha(mix(bc, C.BLACK, 0.45f), 0.75f), alpha(bc, 0.75f * dim)))
        }
        for ((w, s) in C.GLOWL) g.rect(bx, by, bw, bh, radius = 16 * K, stroke = if (s == 1f) (if (moving) hi else alpha(hi, if (idle) 0.75f else 1f)) else alpha(bc, s * 1.4f * dim), width = w)
        g.rect(bx + bw * 0.34f, by - 16 * K, bw * 0.32f, 13 * K, radius = 4 * K, fill = alpha(bc, 0.85f * dim))
        if (!moving) return
        if (m.charging) for (k in 0..2) {
            val ph = (time * 0.55f + k / 3f) % 1
            val cy = by + bh - 20 * K - ph * (bh - 40 * K)
            val cw = 22 * K
            g.path(listOf(floatArrayOf(bx + bw / 2 - cw, cy + cw * 0.55f), floatArrayOf(bx + bw / 2, cy), floatArrayOf(bx + bw / 2 + cw, cy + cw * 0.55f)), stroke = alpha(rgb(0xe9fff2), 0.85f * sinf(ph * PIF)), width = 2f)
        }
        if (m.precond) for (side in listOf(-1, 1)) for (k in 0..2) {
            val ph = (time * 0.42f + k / 3f) % 1
            val base = if (side < 0) bx - 6 * K - ph * 55 * K else bx + bw + 6 * K + ph * 55 * K
            val a = 0.6f * sinf(ph * PIF)
            val wave = (0..18).map { i -> floatArrayOf(base + sinf(i * 0.8f + time * 3 + k * 2.1f) * (1.5f + 3 * ph) * K * 2.2f, by + 14 * K + i * (bh - 28 * K) / 18) }
            g.path(wave, stroke = linear(0f, by, 0f, by + bh, CLEAR, alpha(rgb(0xffb070), a), alpha(rgb(0xffd6b0), a), alpha(rgb(0xffb070), a), CLEAR), width = 1.2f)
        }
    }

    private fun moving(g: G, m: Model, f: Frame, time: Float) {
        val ix = f.ix; val iy = f.iy; val W = f.W; val H = f.H; val K = f.K
        if (m.running) {
            val hi = if (m.heating) rgb(0xffc8a8) else rgb(0xcbe9ff)
            for ((li, lane) in listOf(0.24f, 0.40f, 0.60f, 0.76f).withIndex()) for (k in 0..2) {
                val ph = (time * 0.3f + k / 3f + li * 0.13f) % 1
                val pt = max(0f, ph - 0.07f)
                val ay = iy + (lane + 0.035f * sinf(ph * 7 + li)) * H; val ax = ix + (1 - (0.35f + ph * 0.42f)) * W
                val ty = iy + (lane + 0.035f * sinf(pt * 7 + li)) * H; val tx = ix + (1 - (0.35f + pt * 0.42f)) * W
                val fade = sinf(ph * PIF)
                g.line(tx, ty, ax, ay, stroke = linear(tx, ty, ax, ay, CLEAR, alpha(m.climaColor, 0.6f * fade)), width = 2.4f)
                g.circle(ax, ay, 4f, fill = radial(ax, ay, 4f, alpha(hi, 0.9f * fade), alpha(m.climaColor, 0.3f * fade), CLEAR))
            }
            if (m.st!!.defrost == true) {
                val bx = ix + 0.72f * W; val br = 0.5f + 0.5f * sinf(time * 2.2f)
                g.rect(bx, iy + 0.14f * H, 0.08f * W, 0.72f * H, radius = 12 * K, fill = linear(bx, 0f, bx + 0.08f * W, 0f, CLEAR, alpha(rgb(0xff8a1f), 0.08f + 0.08f * br), CLEAR))
                for (k in 0..6) {
                    val ph = (time * 0.5f + k * 0.29f) % 1
                    val dy0 = iy + (0.16f + 0.68f * (k + 0.5f) / 7) * H; val dx0 = ix + (1 - (0.28f - ph * 0.07f)) * W
                    g.line(dx0 - 7, dy0, dx0 + 5, dy0, stroke = linear(dx0 - 7, dy0, dx0 + 5, dy0, CLEAR, alpha(rgb(0xffc08a), 0.75f * sinf(ph * PIF))), width = 1.6f)
                }
            }
        }
        if (m.battOn) battery(g, m, f, time, true)
        if (m.driving) {
            val gap = 18f
            val bot = min(f.carBoxH - 40, iy + H + gap + 30)
            val top = max(40f, iy - gap - 30)
            for (y in listOf(bot, top)) g.line(0f, y, f.boxW, y, stroke = linear(0f, 0f, f.boxW, 0f, CLEAR, alpha(C.WHITE, 0.4f), alpha(C.WHITE, 0.4f), CLEAR), width = 2.5f, round = false)
            val dash = W * 0.22f; val period = W * 0.6f
            val n = ceil(f.boxW / period).toInt() + 2
            for (ly in listOf(iy - gap, iy + H + gap)) for (k in 0 until n) {
                val dx = f.boxW - ((m.face.roadX + k * period) % (n * period)) + period / 2
                val a = 0.55f * sinf(PIF * ((dx + dash / 2) / f.boxW).coerceIn(0f, 1f))
                g.line(dx, ly, dx + dash, ly, stroke = alpha(C.WHITE, a), width = 3f, round = false)
            }
        }
        if (m.charging) {
            val cb = cable(f)
            for (k in 0..3) {
                val ph = 1 - (time * 0.45f + k * 0.25f) % 1
                val seg = min(7, floor(ph * 8).toInt()); val tt = ph * 8 - seg
                val qx = cb[seg][0] + (cb[seg + 1][0] - cb[seg][0]) * tt; val qy = cb[seg][1] + (cb[seg + 1][1] - cb[seg][1]) * tt
                val pt = min(1f, ph + 0.09f)
                val sg2 = min(7, floor(pt * 8).toInt()); val t2 = pt * 8 - sg2
                val rx = cb[sg2][0] + (cb[sg2 + 1][0] - cb[sg2][0]) * t2; val ry = cb[sg2][1] + (cb[sg2 + 1][1] - cb[sg2][1]) * t2
                val fade = sinf(ph * PIF)
                g.line(rx, ry, qx, qy, stroke = linear(rx, ry, qx, qy, CLEAR, alpha(rgb(0xc9ffe2), 0.8f * fade)), width = 2f)
                g.circle(qx, qy, 6f, fill = radial(qx, qy, 6f, alpha(C.WHITE, 0.95f * fade), alpha(C.GREEN, 0.35f * fade), CLEAR))
            }
        }
    }

    private fun effects(g: G, m: Model, f: Frame, time: Float) {
        val ix = f.ix; val iy = f.iy; val W = f.W; val H = f.H; val K = f.K
        val fx = m.face.fx; val fxOn = m.face.fxOn
        if (m.shooting || (fxOn && fx.startsWith("camera"))) {
            for (cam in listOf(1010f to 14f, 1010f to 686f, 1494f to 350f, 6f to 350f)) {
                val cx = f.X(cam.first); val cy = f.Y(cam.second)
                for (k in 0..1) { val ph = (time * 0.9f + k / 2f) % 1; g.circle(cx, cy, (10 + ph * 70) * K, stroke = alpha(rgb(0x8fd0ff), 0.8f * (1 - ph).pow(1.5f)), width = 1.2f) }
                g.circle(cx, cy, 34 * K, fill = radial(cx, cy, 34 * K, alpha(rgb(0x9fd6ff), 0.6f + 0.35f * sinf(time * 7)), alpha(rgb(0x3d8bff), 0.25f), CLEAR))
            }
        }
        if (!fxOn) return
        val pulse = 0.6f + 0.4f * sinf(time * 7)
        val c = m.face.fxColor
        if (fx == "lock" || fx == "unlock") {
            // locking runs front to back, unlocking back to front
            val ph = (time * 0.9f) % 1; val at = if (fx == "lock") 1010 - ph * 700 else 330 + ph * 700
            for (left in listOf(true, false)) {
                val pts = Body.SIDE.filter { abs(it[0] - at) < 130 }.map { floatArrayOf(f.X(it[0]), f.Y(if (left) it[1] - 5 else 705 - it[1])) }
                if (pts.size < 3) continue
                val a0 = pts.first()[0]; val a1 = pts.last()[0]
                for ((w, a) in listOf(22f to 0.06f, 15f to 0.10f, 9f to 0.18f, 5f to 0.35f)) g.path(pts, stroke = linear(a0, 0f, a1, 0f, CLEAR, alpha(c, a), CLEAR), width = w, smooth = true)
                g.path(pts, stroke = linear(a0, 0f, a1, 0f, CLEAR, C.WHITE, CLEAR), width = 2.4f, smooth = true)
            }
        }
        if (fx in setOf("climate-on", "climate-off")) {
            for (k in 0..1) {
                val ph = (time * 0.9f + k / 2f) % 1; val gg = ph * 16
                g.rect(ix + 6 * K - gg, iy + 26 * K - gg, W - 12 * K + 2 * gg, H - 52 * K + 2 * gg, radius = 70 * K + gg, stroke = alpha(c, 0.55f * (1 - ph) * (1 - ph)), width = 1.2f)
            }
            g.rect(ix + 6 * K, iy + 26 * K, W - 12 * K, H - 52 * K, radius = 70 * K, stroke = alpha(c, 0.1f * pulse), width = 12f)
            g.rect(ix + 6 * K, iy + 26 * K, W - 12 * K, H - 52 * K, radius = 70 * K, stroke = alpha(c, 0.25f * pulse), width = 4f)
            g.rect(ix + 6 * K, iy + 26 * K, W - 12 * K, H - 52 * K, radius = 70 * K, stroke = alpha(C.WHITE, 0.55f * pulse), width = 1f)
        }
        if (fx in setOf("heat", "cool", "climate-on")) {
            val ccx = ix + 740 * K; val ccy = iy + 350 * K
            g.scale(1.7f, 1f, ccx, ccy) { g.circle(ccx, ccy, 270 * K, fill = radial(ccx, ccy, 270 * K, alpha(c, 0.4f * pulse), alpha(c, 0.14f * pulse), CLEAR)) }
        }
        if (fx == "wheel") {
            val wx = ix + 0.605f * W; val wy = iy + 0.325f * H
            g.circle(wx, wy, 0.2f * H, fill = radial(wx, wy, 0.2f * H, alpha(c, 0.7f * pulse), alpha(c, 0.2f * pulse), CLEAR))
        }
        if (fx == "arm") {
            for (d in Frame.DOORS) { val ly = iy + d.hy * K; g.line(ix + (d.x0 + 10) * K, ly, ix + (d.hx - 12) * K, ly, stroke = alpha(C.UNLOCKC, 0.35f * pulse), width = 10f) }
            g.rect(ix + W / 2 - 66, iy + H / 2 - 13, 132f, 26f, radius = 13f, fill = alpha(rgb(0x07080a), 0.88f), stroke = alpha(C.UNLOCKC, 0.6f), width = 1f)
            g.rotate(90f, ix + W / 2, iy + H / 2) { g.text("tap again to unlock", ix + W / 2, iy + H / 2, 13f, rgb(0xc9ffe2), 500) }
        }
        if (fx == "defrost") {
            val bx = ix + 0.72f * W
            g.rect(bx, iy + 0.14f * H, 0.08f * W, 0.72f * H, radius = 20 * K, fill = linear(bx, 0f, bx + 0.08f * W, 0f, CLEAR, alpha(c, 0.5f * pulse), CLEAR))
        }
        for ((i, s) in Geo.SEATS.withIndex()) {
            if (fx != "seat$i") continue
            g.rect(ix + (1 - s[3]) * W, iy + s[0] * H, (s[3] - s[1]) * W, (s[2] - s[0]) * H, radius = 10f, fill = alpha(c, 0.12f * pulse), stroke = alpha(c, 0.7f * pulse), width = 1f)
            val lv = m.planned[i]
            val scx = ix + (1 - (s[1] + s[3]) / 2) * W; val scy = iy + (s[0] + s[2]) / 2 * H
            val dc = if (lv > 0) rgb(0xff5a36) else rgb(0x3aa8ff)
            if (lv == 0) g.circle(scx, scy, 3f, stroke = alpha(C.WHITE, 0.6f), width = 1.2f)
            for (b in 0 until abs(lv)) {
                val dx = scx + (b - (abs(lv) - 1) / 2f) * 10
                g.circle(dx, scy, 7f, fill = radial(dx, scy, 7f, alpha(dc, 0.8f), CLEAR))
                g.circle(dx, scy, 2.8f, fill = if (lv > 0) rgb(0xffd2c4) else rgb(0xd6efff))
            }
        }
        if (fx == "lights" || fx == "horn") {
            val blink = (sinf(time * 2 * PIF * 1.6f) * 2.5f + 0.6f).coerceIn(0.06f, 1f)
            for (lamp in lamps()) {
                val lp = f.pts(lamp)
                g.path(lp, stroke = alpha(rgb(0xffa22e), 0.12f * blink), width = 22f)
                g.path(lp, stroke = alpha(rgb(0xffb547), 0.3f * blink), width = 13f)
                g.path(lp, stroke = alpha(rgb(0xffc56a), 0.6f * blink), width = 7f)
                g.path(lp, stroke = alpha(rgb(0xffe9c8), blink), width = 3f)
            }
            val ps = 5 * K
            for (q in Geo.TAILHAZ) {
                val qx = f.X(q[0]); val qy = f.Y(q[1])
                g.circle(qx, qy, ps * 2.2f, fill = radial(qx, qy, ps * 2.2f, alpha(rgb(0xffa22e), 0.6f * blink), CLEAR))
                g.rect(qx - ps / 2, qy - ps / 2, ps, ps, radius = 0.6f, fill = alpha(rgb(0xffc46a), blink))
            }
        }
        if (fx == "horn") for (k in 0..2) {
            val ph = (time * 1.1f + k / 3f) % 1
            g.arc(ix + 1470 * K, iy + 350 * K, (40 + ph * 170) * K, 50f, 80f, stroke = alpha(C.WHITE, 0.75f * (1 - ph).pow(1.5f)), width = 1.4f)
        }
        if (fx == "precond-on" || fx == "precond-off") {
            val B = Geo.BATT
            g.rect(f.X(B[0] - 14), f.Y(B[1] - 14), (B[2] + 28) * K, (B[3] + 28) * K, radius = 22 * K, fill = alpha(c, 0.22f * pulse), stroke = alpha(c, 0.8f * pulse), width = 1.2f)
        }
        if (fx in setOf("charge-on", "charge-off", "port-open", "port-close") || fx.startsWith("limit")) {
            g.circle(ix + 140 * K, iy + 655 * K, 70 * K, fill = radial(ix + 140 * K, iy + 655 * K, 70 * K, alpha(c, 0.8f * pulse), alpha(c, 0.25f * pulse), CLEAR))
        }
    }

    val HINTSPOTS = listOf(1310f to 350f, 1128f to 350f, 1030f to 350f, 905f to 140f, 776f to 470f, 650f to 115f, 985f to 70f, 985f to 630f, 1478f to 350f, 22f to 350f, 210f to 640f, 252f to 350f)
    fun hintText(i: Int, m: Model) = listOf("lights · hold: horn", if (m.face.defrost) "defrost on" else "defrost off", "climate · hold: start", "wheel", "seats", "lock · 2×: unlock", "camera", "camera", "front camera", "rear camera", "charging", "battery")[i]

    /** upright over the car: the charge on the battery, the alerts, and what each spot does */
    private fun labels(g: G, m: Model, f: Frame, live: Boolean) {
        if (!m.ready) {
            g.text("connecting…", f.UW / 2, f.UH / 2, 13f, C.DIM)
            return
        }
        if (!m.driving) {
            val B = Geo.BATT
            val p = f.upright(B[0] + B[2] / 2, B[1] + B[3] / 2)
            g.text("${m.st!!.battery}%", p[0], p[1], 17f, if (m.battOn) C.WHITE else alpha(rgb(0xdfffe9), 0.85f), 300)
        }
        for (q in m.alertSpots) {
            val a = m.alerts[q.i]
            val ac = if (a.level == "bad") C.RED else C.AMBER
            val p = f.upright(q.px, q.py); val X = p[0]; val Y = p[1]
            g.circle(X, Y + 1, 22f, fill = radial(X, Y + 1, 22f, alpha(ac, 0.45f), alpha(ac, 0.12f), CLEAR))
            if (m.face.sheet == "alert" && m.face.alertSel == q.i) g.circle(X, Y + 1, 17f, stroke = alpha(C.WHITE, 0.8f), width = 1.4f)
            g.path(listOf(floatArrayOf(X, Y - 10), floatArrayOf(X + 11, Y + 9), floatArrayOf(X - 11, Y + 9)), closed = true, fill = ac, stroke = alpha(C.BLACK, 0.5f), width = 1f)
            g.text("!", X, Y + 3, 13f, C.BLACK, 800)
        }
        val hintT = m.face.hintT
        if (live && hintT > 0) {
            val fade = min(1f, hintT / 2)
            for ((i, h) in HINTSPOTS.withIndex()) {
                val p = f.upright(h.first, h.second); val X = p[0]; val Y = p[1]
                val t = hintText(i, m)
                val lw = t.length * 6.4f + 18
                g.rect(X - lw / 2, Y - 11, lw, 22f, radius = 11f, fill = alpha(rgb(0x0b0c0e), 0.82f * fade), stroke = alpha(C.CYAN, 0.5f * fade), width = 0.8f)
                g.text(t, X, Y, 11f, alpha(rgb(0xe8f8ff), fade), 500)
            }
        }
    }

    /** which spot on the car a tap at (x, y) in the box is: as the face's zones */
    fun zone(m: Model, f: Frame, x: Float, y: Float): Pair<String, Int> {
        val p = f.picture(x, y); val px = p[0]; val py = p[1]
        val u = py / 700; val v = 1 - px / 1500
        fun dist(ax: Float, ay: Float) = kotlin.math.hypot(px - ax, py - ay)
        m.alertSpots.firstOrNull { dist(it.px, it.py) < 42 }?.let { return "alert" to it.i }
        val z = when {
            dist(960f, 15f) < 75 -> "mirrorL"
            dist(960f, 685f) < 75 -> "mirrorR"
            px < -15 || px > 1515 || py < -25 || py > 725 -> "ground"
            px > 1440 -> "front"
            px < 45 -> "rear"
            px > 1175 -> "hood"
            px > 1085 -> "glass"
            px > 975 && py > 110 && py < 590 -> "dash"
            dist(907f, 227f) < 70 -> "wheel"
            v > 0.405 && v < 0.56 && u > 0.21 && u < 0.45 -> "seat0"
            v > 0.405 && v < 0.56 && u > 0.55 && u < 0.79 -> "seat1"
            v > 0.605 && v < 0.76 && u > 0.21 && u < 0.45 -> "seat2"
            v > 0.605 && v < 0.76 && u > 0.55 && u < 0.79 -> "seat3"
            px > 398 && px < 920 && (py < 105 || py > 595) -> "door"
            px > 50 && px < 345 && py > 560 -> "port"
            px > 60 && px < 355 && py > 130 && py < 560 -> "battery"
            else -> ""
        }
        return z to -1
    }
}
