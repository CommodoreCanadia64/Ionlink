package app.ioniq5.bluelink

import android.content.Context
import android.graphics.Canvas
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.min
import kotlin.math.sin

/** the giant car, filling the screen between the header and the status line, with every control on it */
class CarView(ctx: Context, val host: Host) : View(ctx) {
    interface Host {
        fun openSheet(name: String)
        fun refreshUi()
        val locked: Boolean
    }

    var top = 0f      // dp from the top where the car's box starts
    var bottom = 0f   // dp kept free at the bottom
    private val d = resources.displayMetrics.density
    private var lastFrame = 0L
    private val face get() = Repo.face
    private var frame: Frame? = null
    private var model: Model? = null

    fun haptic(kind: String) = performHapticFeedback(when (kind) {
        "strong" -> HapticFeedbackConstants.LONG_PRESS
        "medium" -> HapticFeedbackConstants.CONTEXT_CLICK
        else -> HapticFeedbackConstants.CLOCK_TICK
    })

    private fun model() = Model(Repo.st(), Repo.actNow(), face, Repo.now, Repo.testMode)

    override fun onDraw(canvas: Canvas) {
        val t = System.nanoTime()
        val time = (t / 1_000_000_000.0 % 100000).toFloat()
        val dt = if (lastFrame == 0L) 0f else min(0.2f, (t - lastFrame) / 1e9f)
        lastFrame = t
        val m = model()
        if (m.driving && face.animOn) {
            face.vShow += (m.speed.toFloat() - face.vShow) * min(1f, dt * 0.8f)
            face.roadX = (face.roadX + (25 + face.vShow * 6) * dt) % 1000000
        }
        val wdp = width / d; val hdp = height / d
        val uw = wdp - 32; val uh = maxOf(300f, hdp - top - bottom)
        val f = Frame(uw, uh, m.driving)
        frame = f; model = m
        canvas.save(); canvas.scale(d, d)
        val g = G(canvas)
        // refreshing rings the whole screen: a cyan glow round its edges
        if (face.fxOn && face.fx == "refresh") {
            val pulse = 0.55f + 0.45f * sin(time * 9)
            g.rect(3f, 3f, wdp - 6, hdp - 6, radius = 34f, stroke = alpha(C.CYAN, 0.22f * pulse), width = 16f)
            g.rect(3f, 3f, wdp - 6, hdp - 6, radius = 34f, stroke = alpha(C.CYAN, 0.9f * pulse), width = 2.5f)
        }
        g.translate(16f, top) { CarPainter.draw(g, m, f, Repo.images, time, true) }
        canvas.restore()
        // drawn again only while something moves: taps' effects at 60 a second, the rest at 30, and nothing behind a
        // panel or the lock. One timer, restarted: every change of state draws too, and they mustn't add up.
        removeCallbacks(again)
        if (host.locked) return
        if (face.fxOn) postDelayed(again, 14)
        else if (face.sheet == "" && (m.anim || face.hintT > 0 || m.shooting || (m.driving && face.animOn))) postDelayed(again, 30)
    }
    private val again = Runnable { invalidate() }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { tap(e.x / d - 16, e.y / d - top); return true }
        override fun onLongPress(e: MotionEvent) { hold(e.x / d - 16, e.y / d - top) }
    })

    override fun onTouchEvent(e: MotionEvent) = gestures.onTouchEvent(e)

    private fun send(req: String) = Repo.send(req)

    private fun tap(x: Float, y: Float) {
        val m = model ?: return; val f = frame ?: return
        if (!m.ready) return
        val (zone, alertIdx) = CarPainter.zone(m, f, x, y)
        val s = face.seats
        fun fx(n: String, c: Int, sec: Int = 2) = face.effect(n, c, sec)
        when (zone) {
            "seat0", "seat1" -> {
                val i = zone.last() - '0'; val v = s[i]
                s[i] = if (v == 3) -1 else if (v == -3) 0 else if (v >= 0) v + 1 else v - 1
                face.seats = s; haptic("light"); fx(zone, if (s[i] > 0) C.HEAT else if (s[i] < 0) C.COOL else C.TXT)
            }
            // the rear seats heat at two levels: off, low, high
            "seat2", "seat3" -> {
                val i = zone.last() - '0'; s[i] = (s[i] + 1) % 3
                face.seats = s; haptic("light"); fx(zone, if (s[i] > 0) C.HEAT else C.TXT)
            }
            "wheel" -> { face.wheel = !face.wheel; haptic("light"); fx("wheel", C.HEAT) }
            "glass" -> { face.defrost = !face.defrost; haptic("light"); fx("defrost", C.COOL) }
            "door" -> if (!m.busy) {
                if (m.st!!.locked == false) { haptic("strong"); fx("lock", C.LOCKC, 3); send("lock") }
                else if (face.fx == "arm" && face.fxOn) { haptic("strong"); fx("unlock", C.UNLOCKC, 3); send("unlock") }
                else { haptic("medium"); fx("arm", C.UNLOCKC, 3) }
            }
            "hood" -> if (!m.busy) { haptic("medium"); fx("lights", C.WHITE, 5); send("lights") }
            "dash" -> { haptic("light"); host.openSheet("climate") }
            "port" -> { haptic("light"); host.openSheet("charge") }
            "battery" -> { haptic("light"); host.openSheet("battery") }
            "mirrorL" -> { haptic("light"); face.view = 2; host.openSheet("camera") }
            "mirrorR" -> { haptic("light"); face.view = 3; host.openSheet("camera") }
            "front" -> { haptic("light"); face.view = 0; host.openSheet("camera") }
            "rear" -> { haptic("light"); face.view = 1; host.openSheet("camera") }
            "ground" -> { haptic("light"); host.openSheet("map") }
            "alert" -> { haptic("light"); face.alertSel = alertIdx; host.openSheet("alert") }
        }
        host.refreshUi(); invalidate()
    }

    /** holding: the hood sounds the horn, the dash starts climate as last set, anywhere else shows what each spot does */
    private fun hold(x: Float, y: Float) {
        val m = model ?: return; val f = frame ?: return
        val p = f.picture(x, y); val px = p[0]; val py = p[1]
        val onHood = px > 1175 && px < 1440 && py > 60 && py < 640
        val onDash = px > 975 && px < 1085 && py > 110 && py < 590
        if (onHood && m.ready && !m.busy) { haptic("strong"); face.effect("horn", C.WHITE, 5); send("horn") }
        else if (onDash && m.ready && !m.busy) { haptic("strong"); face.effect("climate-on", m.climaColor, 3); send(climateReq()) }
        else { haptic("light"); face.hintUntil = System.currentTimeMillis() + 5000; postDelayed({ host.refreshUi() }, 5100) }
        host.refreshUi(); invalidate()
    }

    companion object {
        fun climateReq(): String {
            val f = Repo.face; val s = f.seats
            return "climate-on ${String.format(java.util.Locale.US, "%.1f", f.temp)} ${if (f.defrost) 1 else 0} ${if (f.wheel) 1 else 0} ${s[0]} ${s[1]} ${s[2]} ${s[3]}"
        }
    }
}
