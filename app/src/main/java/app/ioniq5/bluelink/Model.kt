package app.ioniq5.bluelink

import android.content.Context
import org.json.JSONObject
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Colours, as on the face
object C {
    val TXT = rgb(0xf3f5f8); val DIM = rgb(0x8a9099); val FAINT = rgb(0x4a4f57)
    val CYAN = rgb(0x4fd8ff); val GREEN = rgb(0x3ee08f); val LOCKC = rgb(0xff4f5e); val UNLOCKC = rgb(0x1fa463)
    val AMBER = rgb(0xffb547); val RED = rgb(0xff5d6c); val HEAT = rgb(0xff7a45); val COOL = rgb(0x5cb6ff)
    val EDGE = alpha(rgb(0xffffff), 0.13f)
    val LOCKHI = rgb(0xffa8b0); val UNLOCKHI = rgb(0x8dffc6); val AMBERHI = rgb(0xffe4b5); val CYANHI = rgb(0xd4f7ff)
    val WHITE = rgb(0xffffff); val BLACK = rgb(0x000000)
    /** lights in three layers: a wide faint halo, a soft glow and a thin core (width, strength; 1 is the core) */
    val GLOWL = listOf(12f to 0.06f, 5f to 0.18f, 1.6f to 1f)
}

/** what the face keeps between taps: the climate to start, the switches, and what shows */
class Face(ctx: Context) {
    private val p = ctx.getSharedPreferences("face", Context.MODE_PRIVATE)
    var temp: Double get() = p.getFloat("temp", 21f).toDouble(); set(v) { p.edit().putFloat("temp", v.toFloat()).apply() }
    var defrost: Boolean get() = p.getBoolean("defrost", false); set(v) { p.edit().putBoolean("defrost", v).apply() }
    var wheel: Boolean get() = p.getBoolean("wheel", false); set(v) { p.edit().putBoolean("wheel", v).apply() }
    var seats: IntArray
        get() = IntArray(4) { p.getInt("seat$it", 0) }
        set(v) { p.edit().apply { for (i in 0..3) putInt("seat$i", v[i]) }.apply() }
    var animOn: Boolean get() = p.getBoolean("animOn", true); set(v) { p.edit().putBoolean("animOn", v).apply() }
    var lightsMode: String get() = p.getString("lightsMode", "auto")!!; set(v) { p.edit().putString("lightsMode", v).apply() }
    var view: Int get() = p.getInt("view", 4); set(v) { p.edit().putInt("view", v).apply() }

    // transient
    var fx = ""; var fxColor = C.WHITE; var fxUntil = 0L
    var hintUntil = System.currentTimeMillis() + 6000
    var sheet = ""; var alertSel = -1
    // the battery panel's tab (battery, trips, service), the trip picked in it, and a charge schedule being edited
    // (mode 0 off, 1 off-peak only, 2 off-peak first; start and end in minutes after midnight)
    var batTab = "battery"; var tripSel = 0; var schedDraft: IntArray? = null
    var roadX = 0f; var vShow = 0f

    fun effect(name: String, color: Int, seconds: Int) { fx = name; fxColor = color; fxUntil = System.currentTimeMillis() + seconds * 1000L }
    val fxOn get() = fx != "" && System.currentTimeMillis() < fxUntil
    val hintT get() = max(0f, (hintUntil - System.currentTimeMillis()) / 1000f)
}

class AlertSpot(val px: Float, val py: Float, val i: Int)

/** the face's lets: the car's state as it shows, for a moment in time */
class Model(val stj: JSONObject?, val act: JSONObject?, val face: Face, val now: Long, val testMode: Boolean) {
    val st = stj?.let { St(it) }
    val ready = st?.battery != null
    val age = if (ready && st!!.updated != null) now - st.updated!! else 999999L
    val busy = busy(act, now)
    val running = ready && st!!.climate == true && age < 1800
    val charging = ready && st!!.charging == true && age < 10800
    val precond = ready && st!!.precond == true && age < 3600
    val driving = ready && st!!.on == true && age < 1800 && ((st.speed ?: 0.0) > 0 || st.climate != true)
    val speed = if (driving) (st!!.speed ?: 0.0) else 0.0
    val heating = ready && st!!.climate == true && (st.temp ?: 21.0) >= 22
    val climaColor = if (heating) C.HEAT else C.COOL
    val hoodOpen = ready && st!!.hood == true
    val trunkOpen = ready && st!!.trunk == true
    val portOpen = ready && (st!!.port == true || st.plugged == true)
    val battOn = charging || precond
    val waking = busy && act!!.optString("action") == "refresh"
    val shooting = busy && act!!.optString("action").startsWith("camera")
    val batColor = if (!ready) C.DIM else if (st!!.battery!! < 20) C.RED else if (st.battery!! < 40) C.AMBER else C.GREEN

    val actual: List<Int> = (if (ready) st!!.seats else emptyList()).mapIndexed { i, it ->
        val lv = when (it) { "High Heat" -> 3; "Medium Heat" -> 2; "Low Heat", "On" -> 1; "Low Cool" -> -1; "Medium Cool" -> -2; "High Cool" -> -3; else -> 0 }
        if (i >= 2) lv.coerceIn(0, 2) else lv  // the rear seats: low or high
    }
    val planned = face.seats.also { it[2] = it[2].coerceIn(0, 2); it[3] = it[3].coerceIn(0, 2) }
    val shown = if (running && actual.size == 4) actual else listOf(0, 0, 0, 0)
    val wheelOn = running && st!!.wheel == true
    val strength = if (running) 1f else 0.45f

    val alerts = if (ready) st!!.alerts else emptyList()
    val alertBad = alerts.any { it.level == "bad" }

    // the sun at the car: below -0.83 degrees it has set
    val dark: Boolean = run {
        val lat = if (ready) (st!!.lat ?: 45.0) else 45.0
        val lon = if (ready) (st!!.lon ?: -75.0) else -75.0
        val n = ((now / 86400.0 - 10957.5) % 365.2422) + 1.5
        val b = Math.toRadians(360.0 / 365 * (n - 81))
        val dec = Math.toRadians(23.44) * sin(b)
        val eot = 9.87 * sin(2 * b) - 7.53 * cos(b) - 1.5 * sin(b)
        val ha = Math.toRadians(((now % 86400) / 3600.0 + lon / 15 + eot / 60 - 12) * 15)
        val alt = Math.toDegrees(asin(sin(Math.toRadians(lat)) * sin(dec) + cos(Math.toRadians(lat)) * cos(dec) * cos(ha)))
        alt < -0.83
    }
    val lightsOn = ready && (face.lightsMode == "on" || (face.lightsMode == "auto" && (driving || dark)))
    val anim = face.animOn && (running || charging || precond || driving)

    val alertSpots: List<AlertSpot> = alerts.flatMapIndexed { i, a ->
        when (a.kind) {
            "tire" -> {
                val named = TIREPOS.any { a.text.contains(it.third) }
                TIREPOS.filter { !named || a.text.contains(it.third) }.map { AlertSpot(it.first, it.second, i) }
            }
            "bulb" -> {
                val front = a.text.contains("beam") || a.text.contains("headlight") || a.text.contains("front")
                listOf(AlertSpot(if (front) 1395f else 75f, if (a.text.contains("right")) 570f else 130f, i))
            }
            else -> { val s = SPOTKIND[a.kind] ?: (880f to 350f); listOf(AlertSpot(s.first, s.second, i)) }
        }
    }

    val ago: String get() {
        if (!ready || st!!.updated == null) return ""
        val a = now - st.updated!!
        return if (a < 90) "just now" else if (a < 3600) "${Math.round(a / 60.0)} min ago" else if (a < 172800) "${Math.round(a / 3600.0)} h ago" else "${Math.round(a / 86400.0)} days ago"
    }

    companion object {
        /** a command is still going; the cap is for one Android froze halfway (photos alone take over three minutes) */
        fun busy(act: JSONObject?, now: Long) = act != null && act.optString("state") == "running" && now - act.optLong("at") < 600

        /** the words for how a command went: "done" only when the car said so */
        fun outcome(state: String, done: String, name: String, msg: String) = when (state) {
            "done" -> done
            "failed" -> "$name failed${if (msg.isNotEmpty()) ": $msg" else ""}"
            "sent" -> "Sent to the car, no answer yet"
            else -> "$name not confirmed: check the car"
        }

        val SPOTKIND = mapOf("key" to (880f to 350f), "washer" to (1345f to 545f), "brake" to (1345f to 155f), "aux" to (1228f to 350f), "battery" to (302f to 226f),
            "service" to (1300f to 350f), "health" to (1300f to 350f), "recall" to (1300f to 350f))
        val TIREPOS = listOf(Triple(1227f, 20f, "front left"), Triple(1227f, 680f, "front right"), Triple(256f, 20f, "rear left"), Triple(256f, 680f, "rear right"))
        val ALERTHELP = mapOf(
            "key" to "The smart key's coin battery (CR2032) is getting low. Replace it soon; if it dies, hold the key against the start button to start the car.",
            "tire" to "Check the pressure and fill to the figure on the driver's door-frame label. The light clears after a few minutes of driving.",
            "brake" to "The brake fluid is low. Have it checked before driving far: low fluid can mean worn pads or a leak.",
            "washer" to "Top up the washer fluid; the filler is under the hood.",
            "bulb" to "A light is out. The Ioniq 5's lamps are LED units, so it's a dealer fix.",
            "aux" to "The 12V battery is low. The car tops it up from the main battery on its own; driving in Ready charges it too.",
            "battery" to "The main battery is very low. Plug in soon.",
            "service" to "The car's next scheduled service is coming up. Book it with the dealer; the battery panel's service tab has the details.",
            "health" to "The car's monthly health report flagged this system. Have the dealer check it; the battery panel's service tab lists every system.",
            "recall" to "There's an open recall on this car. The dealer does recall work free; call them to book it.")
        val ALERTWORD = mapOf("key" to "Key fob", "tire" to "Tires", "brake" to "Brakes", "washer" to "Washer", "bulb" to "Bulb out", "aux" to "12V", "battery" to "Battery",
            "service" to "Service", "health" to "Health", "recall" to "Recall")
    }
}

class Door(val k: String, val x0: Float, val x1: Float, val y0: Float, val y1: Float, val g0: Float, val g1: Float, val hx: Float, val hy: Float, val turn: Float, val wy: Float)

/** where the car sits in the box it's given (UW x UH dp), in the face's sideways frame */
class Frame(val UW: Float, val UH: Float, driving: Boolean) {
    val W0 = min((UW - 40) * 1500 / 700, UH * 1500 / 1584)
    val boxW = W0 * 1584 / 1500
    val H0 = W0 * 700 / 1500
    val W = if (driving) W0 * 0.8f else W0
    val H = W * 700 / 1500
    val ix = if (driving) (boxW - W) / 2 else boxW - W
    val iy = if (driving) 48 + (H0 - H) / 2 else 48f
    val carBoxH = 48 + H0 + 46
    val K = W / 1500

    fun X(px: Float) = ix + px * K
    fun Y(py: Float) = iy + py * K
    fun pts(l: List<FloatArray>) = l.map { floatArrayOf(X(it[0]), Y(it[1])) }

    /** a picture spot, upright on the screen */
    fun upright(px: Float, py: Float): FloatArray {
        val fx = (UW - boxW) / 2 + ix + px * K
        val fy = (UH - carBoxH) / 2 + iy + py * K
        return floatArrayOf(UW / 2 + (fy - UH / 2), UH / 2 - (fx - UW / 2))
    }

    /** a spot on the screen back in the picture */
    fun picture(x: Float, y: Float): FloatArray {
        val tx = boxW / 2 - (y - UH / 2)
        val ty = carBoxH / 2 + (x - UW / 2)
        return floatArrayOf((tx - ix) / K, (ty - iy) / K)
    }

    companion object {
        val DOORS = listOf(
            Door("front_left", 668f, 1004f, 0f, 96f, 42f, 96f, 990f, 44f, 40f, 70f),
            Door("back_left", 398f, 664f, 30f, 96f, 42f, 96f, 662f, 44f, 40f, 70f),
            Door("front_right", 668f, 1004f, 604f, 700f, 604f, 658f, 990f, 656f, -40f, 630f),
            Door("back_right", 398f, 664f, 604f, 670f, 604f, 658f, 662f, 656f, -40f, 630f))
    }
}
