package app.ioniq5.bluelink

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : Activity(), CarView.Host {
    private lateinit var root: FrameLayout
    private lateinit var car: CarView
    private lateinit var header: LinearLayout
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var alertPill: TextView
    private lateinit var updatePill: TextView
    private lateinit var refreshBtn: RoundBtn
    private lateinit var lightsBtn: RoundBtn
    private lateinit var motionBtn: RoundBtn
    private lateinit var chips: HorizontalScrollView
    private lateinit var status: LinearLayout
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var sheetLayer: FrameLayout
    private lateinit var sheetBody: LinearLayout
    private lateinit var signin: FrameLayout
    private var topInset = 0f
    private var bottomInset = 0f
    private val main = Handler(Looper.getMainLooper())
    private val face get() = Repo.face
    private val listener: () -> Unit = { render() }
    private var stage = ""          // sign-in: "", "otp", "code"
    private var signinMsg = ""
    private var signinBusy = false
    private var typed = emptyList<String>()   // what was typed, while signing in: a failed try doesn't empty the fields

    private val tick = object : Runnable {
        override fun run() {
            render()
            if (Repo.stale(900)) Repo.poll()
            main.postDelayed(this, 30000)
        }
    }

    private val hintsOver = Runnable { render() }   // the status line, once the labels have faded
    private lateinit var gate: Gate
    private var pendingDo: String? = null

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i); setIntent(i)
        pendingDo = i.getStringExtra("do") ?: pendingDo
        if (!gate.locked) runPending()
    }

    /** what a shortcut or a notification asked for: lock, map, refresh, alert:<n>, battery */
    private fun runPending() {
        val w = pendingDo ?: return
        pendingDo = null
        val m = model()
        when {
            w == "lock" -> if (m.ready) cmd("lock", "lock", C.LOCKC, "strong", 3)
            w == "map" -> face.sheet = "map"
            w == "refresh" -> Repo.send("refresh")
            w == "charge" -> face.sheet = "charge"
            w == "update" -> face.sheet = "update"
            w == "battery" -> { face.batTab = "battery"; face.sheet = "battery" }
            w.startsWith("alert:") -> if (m.alerts.isNotEmpty()) { face.alertSel = (w.substringAfter(":").toIntOrNull() ?: 0).coerceIn(0, m.alerts.size - 1); face.sheet = "alert" }
        }
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repo.init(this)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        car = CarView(this, this)
        root.addView(car, FrameLayout.LayoutParams(-1, -1))
        buildHeader(); buildChips(); buildStatus(); buildSheet(); buildSignin()
        gate = Gate(this, root)   // the fingerprint lock, over everything
        // a shortcut or a notification's tap: done once the app is unlocked
        pendingDo = intent?.getStringExtra("do")
        gate.onOpen = { runPending(); render() }
        // the app switcher's picture would show the car and where it is without the fingerprint
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        // the background check (notifications, the widget), and leave to post notifications
        CarWidget.schedule(this)
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        root.setOnApplyWindowInsetsListener { _, ins ->
            val b = ins.getInsets(WindowInsets.Type.systemBars())
            val d = resources.displayMetrics.density
            topInset = b.top / d; bottomInset = b.bottom / d
            layout(); ins
        }
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        Repo.listen(listener)
        face.hintUntil = System.currentTimeMillis() + 6000
        main.postDelayed(hintsOver, 6100)
        main.post(tick)
        if (Repo.stale(60)) Repo.poll()
        Updater.onChange = { render() }
        Repo.scope.launch { Updater.check(applicationContext); main.post { render() } }
        render()
        gate.onStart()
    }

    override fun onStop() { super.onStop(); Updater.onChange = null; Repo.unlisten(listener); main.removeCallbacks(tick); main.removeCallbacks(hintsOver); gate.onStop() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (gate.locked) finish() else if (face.sheet != "") { face.sheet = ""; render() } else super.onBackPressed() }

    private fun layout() {
        (header.layoutParams as FrameLayout.LayoutParams).topMargin = dp(topInset + 6)
        (chips.layoutParams as FrameLayout.LayoutParams).topMargin = dp(topInset + 6 + 52 + 8)
        (status.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(bottomInset + 6)
        sheetBody.setPadding(dp(18f), dp(14f), dp(18f), dp(18f + bottomInset))
        header.requestLayout(); chips.requestLayout(); status.requestLayout()
        car.top = topInset + 6 + 52 + 12 + (if (Repo.testMode) 64 else 0)
        car.bottom = 12 + 48 + bottomInset + 6
        car.invalidate()
    }

    private fun dp(v: Float) = (this as android.content.Context).dp(v)

    // ---------- header ----------

    private fun buildHeader() {
        title = text("IONIQ 5", 26f, C.TXT, 300, 0.11f)
        subtitle = text("ionlink", 12f, C.DIM)
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title); addView(subtitle)
            setOnLongClickListener { car.haptic("strong"); if (Repo.testMode) Repo.endTest() else Repo.startTest(); layout(); render(); true }
        }
        alertPill = text("", 11f, C.TXT, 500).apply {
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            setOnClickListener { car.haptic("light"); face.alertSel = 0; openSheet("alert") }
        }
        updatePill = text("", 11f, C.CYAN, 500).apply {
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f)); visibility = View.GONE
            background = rounded(alpha(C.CYAN, 0.14f), 16f, context, alpha(C.CYAN, 0.6f))
            setOnClickListener { car.haptic("light"); openSheet("update") }
        }
        lightsBtn = RoundBtn(this, { alpha(C.WHITE, if (model().lightsOn) 0.14f else 0.09f) }, { if (model().lightsOn) alpha(C.WHITE, 0.45f) else C.EDGE }, { _ ->
            val on = model().lightsOn
            val lc = if (on) C.WHITE else C.DIM
            if (on) {
                circle(16f, 16f, 13f, fill = radial(16f, 16f, 13f, alpha(C.WHITE, 0.35f), CLEAR))
                path(listOf(floatArrayOf(21f, 13f), floatArrayOf(33f, 9f), floatArrayOf(33f, 23f), floatArrayOf(21f, 19f)), closed = true, fill = linear(21f, 0f, 33f, 0f, alpha(C.WHITE, 0.35f), CLEAR))
            }
            path(listOf(floatArrayOf(17f, 9.5f), floatArrayOf(13.5f, 10.5f), floatArrayOf(11.5f, 16f), floatArrayOf(13.5f, 21.5f), floatArrayOf(17f, 22.5f)), closed = true, fill = lc)
            for (b in listOf(12f, 16f, 20f)) line(20f, b, 28f, b, stroke = alpha(lc, 0.9f), width = 1.5f)
            text(face.lightsMode, 21f, 33f, 9f, lc, 400, 0.08f)
        }) {
            car.haptic("light"); face.effect("lightsBtn", C.WHITE, 2)
            face.lightsMode = when (face.lightsMode) { "auto" -> "on"; "on" -> "off"; else -> "auto" }
            render()
        }
        motionBtn = RoundBtn(this, { alpha(C.WHITE, 0.09f) }, { C.EDGE }, { _ ->
            text(if (face.animOn) "✦" else "✧", 21f, 17f, 15f, if (face.animOn) C.TXT else C.DIM)
            text(if (face.animOn) "on" else "off", 21f, 32f, 9f, if (face.animOn) C.TXT else C.DIM, 400, 0.08f)
        }) { car.haptic("light"); face.effect("motion", C.WHITE, 2); face.animOn = !face.animOn; render() }
        refreshBtn = RoundBtn(this, { alpha(C.CYAN, 0.14f) }, { alpha(C.CYAN, 0.5f) }, { _ ->
            val m = model()
            val spin = if (m.waking) ((System.nanoTime() / 1e9 * 360) % 360).toFloat() else 0f
            rotate(spin, 21f, 21f) {
                arc(21f, 21f, 10f, 40f, 290f, stroke = C.CYAN, width = 2.4f)
                val a = (40 - 90) * PI / 180
                val ax = (21 + 10 * cos(a)).toFloat(); val ay = (21 + 10 * sin(a)).toFloat()
                path(listOf(floatArrayOf(ax - 5, ay - 4), floatArrayOf(ax + 1.5f, ay), floatArrayOf(ax - 4, ay + 5)), stroke = C.CYAN, width = 2.4f)
            }
        }, { model().waking }) {
            car.haptic("medium"); face.effect("refresh", C.CYAN, 2)
            Repo.send("refresh")
            render()
        }
        header = row(8f, titleCol.weight() as LinearLayout, updatePill, alertPill, lightsBtn, motionBtn, refreshBtn)
        root.addView(header, FrameLayout.LayoutParams(-1, dp(52f)).apply { leftMargin = dp(16f); rightMargin = dp(16f) })
    }

    private fun model() = Model(Repo.st(), Repo.actNow(), face, Repo.now, Repo.testMode)

    // ---------- test mode's switches ----------

    private lateinit var chipRow: LinearLayout

    private fun buildChips() {
        chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chips = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }
        root.addView(chips, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = dp(16f); rightMargin = dp(16f) })
    }

    private fun chip(label: String, on: Boolean, tap: () -> Unit) = text(label, 11f, if (on) Color.BLACK else C.AMBER, 600).apply {
        background = rounded(if (on) C.AMBER else alpha(C.AMBER, 0.14f), 9f, context)
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        setOnClickListener { car.haptic("light"); tap(); render() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) }
    }

    private fun fillChips(m: Model) {
        chips.visibility = if (Repo.testMode) View.VISIBLE else View.GONE
        if (!Repo.testMode) return
        chipRow.removeAllViews()
        val st = m.st
        val open = St.DOORS.filter { st?.door(it) == true }
        val wins = St.DOORS.filter { st?.window(it) == true }
        chipRow.addView(chip("⚠ alerts", m.alerts.isNotEmpty()) {
            Repo.testChange(org.json.JSONObject().put("alerts", if (m.alerts.isNotEmpty()) org.json.JSONArray() else org.json.JSONArray()
                .put(org.json.JSONObject().put("kind", "key").put("text", "Key fob battery low").put("level", "warn"))
                .put(org.json.JSONObject().put("kind", "tire").put("text", "Low tire pressure · front left").put("level", "bad"))
                .put(org.json.JSONObject().put("kind", "washer").put("text", "Washer fluid low").put("level", "warn"))))
        })
        chipRow.addView(chip(if (m.driving) "■ stop driving" else "▶ drive", m.driving) {
            Repo.testChange(if (m.driving) org.json.JSONObject().put("on", false).put("speed", 0) else org.json.JSONObject().put("on", true).put("speed", 64).put("charging", false).put("plugged", false).put("climate", false))
        })
        if (m.driving) chipRow.addView(chip("speed ${Math.round(m.speed)}", false) {
            val s = m.speed; Repo.testChange(org.json.JSONObject().put("speed", if (s < 30) 30 else if (s < 64) 64 else if (s < 100) 100 else if (s < 130) 130 else 10))
        })
        fun all(v: Boolean) = org.json.JSONObject().apply { for (k in St.DOORS) put(k, v) }
        chipRow.addView(chip("doors", open.isNotEmpty()) { Repo.testChange(org.json.JSONObject().put("doors", all(open.isEmpty()))) })
        chipRow.addView(chip("frunk", m.hoodOpen) { Repo.testChange(org.json.JSONObject().put("hood", !m.hoodOpen)) })
        chipRow.addView(chip("liftgate", m.trunkOpen) { Repo.testChange(org.json.JSONObject().put("trunk", !m.trunkOpen)) })
        chipRow.addView(chip("windows", wins.isNotEmpty()) { Repo.testChange(org.json.JSONObject().put("windows", all(wins.isEmpty()))) })
    }

    // ---------- the status line ----------

    private fun buildStatus() {
        statusDot = View(this)
        statusText = text("", 12f, C.TXT)
        status = row(8f, statusDot, statusText).apply { setPadding(dp(12f), dp(6f), dp(14f), dp(6f)) }
        statusDot.layoutParams = LinearLayout.LayoutParams(dp(7f), dp(7f))
        root.addView(status, FrameLayout.LayoutParams(-2, dp(42f)).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL })
    }

    private val actNames = mapOf("lock" to "locking", "unlock" to "unlocking", "climate-on" to "starting climate", "climate-off" to "stopping climate", "charge-on" to "starting charge", "charge-off" to "stopping charge", "limit" to "setting charge limit", "refresh" to "waking the car", "camera" to "taking photos (up to 3 min)", "camera-last" to "fetching the last photos", "lights" to "flashing the lights", "horn" to "sounding the horn", "precond-on" to "warming the battery", "precond-off" to "stopping the battery warm-up", "charge-schedule" to "saving the charge schedule")
    private val doneNames = mapOf("lock" to "Locked", "unlock" to "Unlocked", "climate-on" to "Climate started", "climate-off" to "Climate stopped", "charge-on" to "Charging started", "charge-off" to "Charging stopped", "limit" to "Charge limit set", "refresh" to "Car state updated", "camera" to "New photos in", "camera-last" to "Photos fetched", "lights" to "Lights flashed", "horn" to "Horn and lights done", "precond-on" to "Battery warming", "precond-off" to "Battery warm-up stopped", "charge-schedule" to "Charge schedule saved")

    private fun fillStatus(m: Model) {
        val act = Repo.actNow()
        val showAct = act != null && (m.busy || Repo.now - act.optLong("at") < 300)
        val trouble = Repo.trouble()
        status.visibility = if (showAct || m.ready || trouble != null) View.VISIBLE else View.GONE
        val color: Int
        val t: String
        if (showAct) {
            val a = act!!.optString("action"); val s = act.optString("state"); val msg = act.optString("msg")
            color = when { m.busy -> C.CYAN; s == "failed" -> C.RED; s == "done" -> C.GREEN; else -> C.AMBER }
            t = when {
                m.busy -> if (msg.isNotEmpty()) "$msg…" else "${(actNames[a] ?: a).replaceFirstChar { it.uppercase() }}…"
                act.optBoolean("test") -> "Test: ${doneNames[a] ?: a} (not sent)"
                else -> Model.outcome(s, doneNames[a] ?: "Done", a.replace("-", " ").replaceFirstChar { it.uppercase() }, msg)
            }
            status.background = rounded(alpha(rgb(0x0b0c0e), 0.92f), 14f, this, alpha(color, 0.45f))
        } else if (trouble != null) {
            color = C.AMBER; t = "Couldn't refresh: $trouble"
            status.background = rounded(alpha(rgb(0x0b0c0e), 0.92f), 14f, this, alpha(color, 0.45f))
        } else if (m.ready) {
            val st = m.st!!
            color = if (m.driving) C.GREEN else m.batColor
            t = if (m.driving) (if (m.speed > 0) "${Math.round(m.speed)} km/h" else "car on")
                else if (face.hintT > 0) "hold the screen to see these labels again"
                else "${st.battery}% · ${Math.round(st.range ?: 0.0)} ${st.rangeUnit}${if (st.charging == true) " · charging" else ""} · hold for labels"
            status.background = rounded(alpha(rgb(0x0b0c0e), 0.92f), 14f, this, if (m.driving) alpha(C.GREEN, 0.4f) else C.EDGE)
            // at rest: the charge and the range, large, with no pill round them
            if (!m.driving && face.hintT <= 0) {
                status.background = null
                statusDot.background = rounded(color, 4f, this)
                statusText.text = SpannableStringBuilder().apply {
                    fun part(s: String, size: Int, c: Int) { val i = length; append(s); setSpan(AbsoluteSizeSpan(size, true), i, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(ForegroundColorSpan(c), i, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                    part("${st.battery}", 28, C.TXT); part(" %", 14, C.DIM); part("     ", 14, C.DIM)
                    part("${Math.round(st.range ?: 0.0)}", 28, C.TXT); part(" ${st.rangeUnit}", 14, C.DIM)
                    if (st.charging == true) part("     charging", 14, C.GREEN)
                }
                statusText.typeface = Typeface.create(Typeface.SANS_SERIF, 300, false)
                return
            }
        } else return
        statusText.typeface = Typeface.create(Typeface.SANS_SERIF, 400, false)
        statusDot.background = rounded(color, 4f, this)
        statusText.text = t
    }

    // ---------- panels ----------

    private fun buildSheet() {
        sheetLayer = FrameLayout(this).apply { visibility = View.GONE }
        val dim = View(this).apply { setBackgroundColor(alpha(Color.BLACK, 0.6f)); setOnClickListener { face.sheet = ""; render() } }
        sheetLayer.addView(dim, FrameLayout.LayoutParams(-1, -1))
        sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
        }
        // the panel scrolls when it's taller than most of the screen (the battery panel's trips and service tabs)
        val scroll = object : android.widget.ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) {
                val cap = (resources.displayMetrics.heightPixels * 0.86f).toInt()
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(minOf(cap, MeasureSpec.getSize(h).takeIf { it > 0 } ?: cap), MeasureSpec.AT_MOST))
            }
        }.apply {
            background = rounded(rgb(0x111316), 26f, context, alpha(C.WHITE, 0.14f)); clipToOutline = true
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(sheetBody, FrameLayout.LayoutParams(-1, -2))
        }
        val swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy > 800 && abs(vy) > abs(vx)) { face.sheet = ""; render() }
                return true
            }
        })
        sheetBody.setOnTouchListener { _, e -> swipe.onTouchEvent(e); true }
        sheetLayer.addView(scroll, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })
        root.addView(sheetLayer, FrameLayout.LayoutParams(-1, -1))
    }

    override fun openSheet(name: String) { face.sheet = name; render() }
    override fun refreshUi() = render()
    override val locked get() = ::gate.isInitialized && gate.locked

    private fun gap(v: Float) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(v)) }

    private fun LinearLayout.add(v: View, top: Float = 12f) {
        if (childCount > 0) addView(gap(top))
        addView(v, (v.layoutParams as? LinearLayout.LayoutParams)?.let { LinearLayout.LayoutParams(-1, it.height) } ?: LinearLayout.LayoutParams(-1, -2))
    }

    private fun btn(label: String, tint: Int, key: String, on: Boolean = false, sub: String = "", pill: Boolean = false, tap: () -> Unit) =
        Btn(this, label, tint, on, sub, key, pill) { tap(); render() }

    private fun cmd(req: String, fx: String, color: Int, haptic: String = "medium", sec: Int = 2) {
        if (model().busy) return
        car.haptic(haptic); face.effect(fx, color, sec); Repo.send(req)
    }

    private fun fillSheet(m: Model) {
        val name = face.sheet
        sheetLayer.visibility = if (name != "" && (m.ready || name == "update")) View.VISIBLE else View.GONE
        if (sheetLayer.visibility != View.VISIBLE) return
        val st by lazy { m.st!! }
        val b = sheetBody
        b.removeAllViews()
        b.addView(FrameLayout(this).apply { addView(View(context).apply { background = rounded(alpha(C.WHITE, 0.22f), 2f, context) }, FrameLayout.LayoutParams(dp(36f), dp(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL }) }, LinearLayout.LayoutParams(-1, dp(4f)))
        val svmAgo = Repo.svm?.optLong("taken")?.takeIf { it > 0 }?.let { Repo.now - it }
        val note = when (name) {
            "climate" -> if (m.running) "running" else "runs 10 min"
            "update" -> "you have ${Updater.current(this)}"
            "camera" -> if (svmAgo == null) "no photos yet" else if (svmAgo < 3600) "${svmAgo / 60} min ago" else if (svmAgo < 172800) "${svmAgo / 3600} h ago" else "${svmAgo / 86400} days ago"
            else -> ""
        }
        val heading = when (name) { "alert" -> if (m.alerts.size > 1) "ALERTS" else "ALERT"; "climate" -> "CLIMATE"; "charge" -> "CHARGING"; "battery" -> "BATTERY"; "camera" -> "CAMERAS"; "update" -> "UPDATE"; else -> "WHERE IT IS" }
        val close = text("✕", 15f, C.DIM).apply { gravity = Gravity.CENTER; setOnClickListener { face.sheet = ""; render() } }
        b.add(row(0f, text(heading, 12f, C.DIM, 400, 0.2f).weight(), text(note, 12f, C.DIM), close.width(36f)))
        when (name) {
            "climate" -> {
                val t = face.temp
                val tv = text("${String.format(Locale.US, "%.1f", t)}°", 34f, if (t >= 22) C.HEAT else if (t <= 19) C.COOL else C.TXT, 200).apply { gravity = Gravity.CENTER }
                b.add(row(10f, btn("−", C.COOL, "cool") { car.haptic("light"); face.effect("cool", C.COOL, 2); face.temp = maxOf(16.0, face.temp - 0.5) }.width(48f), tv.weight(),
                    btn("+", C.HEAT, "heat") { car.haptic("light"); face.effect("heat", C.HEAT, 2); face.temp = minOf(32.0, face.temp + 0.5) }.width(48f)))
                b.add(row(6f, btn("defrost", C.COOL, "defrost", face.defrost, pill = true) { car.haptic("light"); face.effect("defrost", C.COOL, 2); face.defrost = !face.defrost }.weight(),
                    btn("heated wheel", C.HEAT, "wheel", face.wheel, pill = true) { car.haptic("light"); face.effect("wheel", C.HEAT, 2); face.wheel = !face.wheel }.weight()))
                val names = listOf("driver", "passenger", "rear left", "rear right")
                val words = (0..3).filter { m.planned[it] != 0 }.map { if (it >= 2) "${names[it]} ${if (m.planned[it] >= 2) "high" else "low"}" else if (m.planned[it] > 0) "${names[it]} heat ${m.planned[it]}" else "${names[it]} vent ${-m.planned[it]}" }
                b.add(text(if (words.isEmpty()) "seats off · close this and tap a seat to heat or vent it" else "${words.joinToString(" · ")} · set on the car", 12f, C.DIM, lines = 2))
                b.add(row(10f, btn("Start climate", m.climaColor, "climate-on", m.running) { cmd(CarView.climateReq(), "climate-on", m.climaColor, "strong", 3) }.weight(),
                    btn("Stop", C.TXT, "climate-off") { cmd("climate-off", "climate-off", C.TXT) }.width(88f)))
            }
            "charge" -> {
                b.add(row(10f, btn("Start charging", C.GREEN, "charge-on", m.charging) { cmd("charge-on", "charge-on", C.GREEN, "strong", 3) }.weight(),
                    btn("Stop", C.TXT, "charge-off") { cmd("charge-off", "charge-off", C.TXT) }.width(88f)))
                b.add(row(6f, text("battery", 12f, C.DIM).width(44f), btn(if (m.precond) "warming" else "warm up", C.HEAT, "precond-on", m.precond, pill = true) { cmd("precond-on", "precond-on", C.HEAT, sec = 3) }.weight(),
                    btn("stop", C.TXT, "precond-off", false, pill = true) { cmd("precond-off", "precond-off", C.TXT, sec = 3) }.weight()))
                b.add(text("warming the battery before a DC fast charge lets it charge faster", 11f, C.FAINT, lines = 2))
                val lim = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                lim.addView(text("home", 12f, C.DIM).width(44f))
                for (p in listOf(60, 70, 80, 90, 100)) {
                    lim.addView(btn("$p", C.GREEN, "limit$p", p == st.limitAC, pill = true) { if (p != st.limitAC) cmd("limit $p ${st.limitDC}", "limit$p", C.GREEN) }.weight()
                        .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6f) })
                }
                // both limits go to the car together, so each needs the other: until they're read, nothing is guessed
                val fast = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                fast.addView(text("fast", 12f, C.DIM).width(44f))
                for (p in listOf(60, 70, 80, 90, 100)) {
                    fast.addView(btn("$p", C.CYAN, "limitDC$p", p == st.limitDC, pill = true) { if (p != st.limitDC) cmd("limit ${st.limitAC} $p", "limitDC$p", C.CYAN) }.weight()
                        .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6f) })
                }
                b.add(row(0f, text("CHARGE LIMITS", 12f, C.DIM, 400, 0.2f).weight(), text("%", 12f, C.DIM)), 18f)
                if (st.limitAC != null && st.limitDC != null) { b.add(lim); b.add(fast, 8f) }
                else b.add(text("not read yet: refresh to see them", 12f, C.DIM))
                chargeSchedule(b, st)
            }
            "battery" -> {
                // three tabs: the battery itself, the last trips' energy use, and the service with the health report
                val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for ((i, t) in listOf("battery", "trips", "service").withIndex())
                    tabs.addView(btn(t, C.CYAN, "tab$t", face.batTab == t, pill = true) { car.haptic("light"); face.batTab = t }.weight()
                        .apply { if (i > 0) (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6f) })
                b.add(tabs, 8f)
                when (face.batTab) {
                    "trips" -> tripsTab(b, st)
                    "service" -> serviceTab(b, st)
                    else -> { batteryTab(b, m, st); homeLink(b) }
                }
            }
            "camera" -> {
                val files = Repo.svmFiles
                if (files != null) {
                    val img = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER; clipToOutline = true
                        background = rounded(Color.BLACK, 16f, context)
                        setImageBitmap(BitmapFactory.decodeFile((files.getOrNull(face.view) ?: files[0]).path))
                    }
                    b.add(img.apply { layoutParams = LinearLayout.LayoutParams(-1, dp(240f)) })
                    val views = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    for ((i, n) in listOf("front", "rear", "left", "right", "top").withIndex())
                        views.addView(btn(n, C.CYAN, "view$i", face.view == i, pill = true) { car.haptic("light"); face.effect("view$i", C.CYAN, 2); face.view = i }.weight()
                            .apply { if (i > 0) (layoutParams as LinearLayout.LayoutParams).marginStart = dp(5f) })
                    b.add(views)
                }
                b.add(row(10f, btn("Take photos", C.CYAN, "camera", sub = "wakes the car") { cmd("camera", "camera", C.CYAN) }.weight(),
                    btn("Last photos", C.TXT, "camera-last", sub = "from Bluelink") { cmd("camera-last", "camera-last", C.TXT) }.weight()))
            }
            "alert" -> {
                val sel = face.alertSel
                if (sel >= 0 && sel < m.alerts.size) {
                    val a = m.alerts[sel]
                    b.add(row(10f, text("⚠", 22f, if (a.level == "bad") C.RED else C.AMBER), text(a.text, 18f, C.TXT, lines = 2).weight()))
                    b.add(text(Model.ALERTHELP[a.kind] ?: "", 13f, C.DIM, lines = 5))
                    if (a.kind in setOf("service", "health", "recall")) b.add(btn("Open service", C.TXT, "service", pill = true) { face.batTab = "service"; face.sheet = "battery" })
                    for ((k, o) in m.alerts.withIndex()) {
                        if (k == sel) continue
                        val dot = View(this).apply { background = rounded(if (o.level == "bad") C.RED else C.AMBER, 4f, context); layoutParams = LinearLayout.LayoutParams(dp(7f), dp(7f)) }
                        b.add(row(8f, dot, text(o.text, 13f, C.TXT).weight(), text("›", 15f, C.DIM)).apply {
                            setPadding(0, dp(4f), 0, dp(4f)); setOnClickListener { car.haptic("light"); face.alertSel = k; render() }
                        }, 8f)
                    }
                }
            }
            "update" -> updatePanel(b)
            "map" -> {
                b.add(text(if (st.lat != null) String.format(Locale.US, "%.4f, %.4f", st.lat, st.lon) else "Bluelink hasn't said where the car is", 18f, C.TXT, 300))
                b.add(text("where the car last reported, ${m.ago}", 12f, C.DIM), 6f)
                if (st.lat != null) b.add(btn("Open in maps", C.CYAN, "maps", true) {
                    val q = "${st.lat},${st.lon}"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$q?q=$q(${Uri.encode(st.model ?: "car")})")))
                })
            }
        }
    }

    private fun updateBtn(r: Updater.Release) = btn(when (val p = Updater.progress) {
            in 0..100 -> "downloading… $p%"; 101 -> "installing…"; else -> "Update to ${r.version}" }, C.CYAN, "update", true) {
        car.haptic("medium"); Updater.install(this, r)
    }

    private fun updatePanel(b: LinearLayout) {
        val r = Updater.available(this)
        if (r == null) { b.add(text("Ionlink is up to date.", 18f, C.TXT, 300)); return }
        b.add(text("Ionlink ${r.version}", 22f, C.TXT, 300))
        val notes = Updater.plain(r.notes)
        if (notes.isNotEmpty()) b.add(text(notes, 13f, C.DIM, lines = 14), 8f)
        b.add(updateBtn(r))
        if (Updater.error.isNotEmpty()) b.add(text(Updater.error, 13f, C.AMBER, lines = 4), 8f)
        if (r.page.isNotEmpty()) b.add(btn("See it on GitHub", C.TXT, "update-page", pill = true) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.page))) }, 8f)
    }

    private fun chargeText(m: Model): String {
        val st = m.st ?: return ""
        val target = if (st.plugType == "DC") (st.limitDC ?: 80) else (st.limitAC ?: 100)
        val mins = st.chargeMinutes ?: 0
        val bat = st.battery ?: 0
        val estKW = if (mins > 0 && target > bat) (target - bat) / 100.0 * 84 / (mins / 60.0) else 0.0
        val kw = if ((st.power ?: 0.0) > 0) "${Math.round(st.power!! * 10) / 10.0} kW" else if (estKW > 0) "≈ ${Math.round(estKW)} kW" else ""
        fun hm(x: Int) = if (x >= 60) "${x / 60}h ${(x % 60).toString().padStart(2, '0')}m" else "$x min"
        val full = st.fullAC ?: 0
        return if (st.charging == true) listOfNotNull("charging to $target%", if (mins > 0) "${hm(mins)} left" else null, kw.ifEmpty { null }).joinToString(" · ")
        else if (st.plugged == true) (if (full > 0) "plugged in · full in ${hm(full)}" else "plugged in") else "unplugged"
    }

    // ---------- Home Assistant ----------

    private fun homeLink(b: LinearLayout) {
        val on = HomeLink.on(this); val err = HomeLink.error(this); val at = HomeLink.sentAt(this)
        b.add(btn("Home Assistant", C.CYAN, "home", on, sub = if (!on) "show the car there" else if (err != "") "not reached" else if (at > 0) "sent ${(Repo.now - at) / 60} min ago" else "sending…") { homeDialog() }, 18f)
        if (on && err != "") b.add(text(err, 12f, C.AMBER, lines = 3), 6f)
    }

    private fun homeDialog() {
        val addr = field("address, like 192.168.1.10:8123", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, HomeLink.address(this))
        val code = field("code", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, HomeLink.code(this))
        val note = text("Sends the battery, charging, lock, what's open, odometer, service and alerts after each check. Not where the car is.", 13f, C.DIM, lines = 4)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(12f), dp(20f), 0); add(note); add(addr); add(code, 8f) }
        val d = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Home Assistant").setView(col)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null)
            .apply { if (HomeLink.on(context)) setNeutralButton("Turn off") { _, _ -> HomeLink.off(this@MainActivity); render() } }.show()
        // its own listener, so a mistake leaves the dialog open with what was typed
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val a = HomeLink.tidy(addr.text.toString()); val c = HomeLink.tidyCode(code.text.toString())
            if (a == null || c == null) { note.text = if (a == null) "That address can't be used. Outside your home network it has to start with https://" else "The code is letters, numbers and dashes, at least 6."; note.setTextColor(C.AMBER); return@setOnClickListener }
            HomeLink.save(this, a, c); d.dismiss(); render()
            Repo.scope.launch { HomeLink.send(applicationContext, Repo.stReal); main.post { render() } }
        }
    }

    // ---------- signing in ----------

    private fun buildSignin() {
        signin = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(alpha(Color.BLACK, 0.5f)); isClickable = true }
        root.addView(signin, FrameLayout.LayoutParams(-1, -1))
    }

    private fun field(hint: String, type: Int, value: String = "") = EditText(this).apply {
        this.hint = hint; setText(value); inputType = type; setTextColor(C.TXT); setHintTextColor(C.FAINT); textSize = 16f
        background = rounded(alpha(C.WHITE, 0.06f), 12f, context, C.EDGE)
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f)); isSingleLine = true
    }

    private fun fillSignin(m: Model) {
        val err = Repo.stReal?.optString("error") ?: ""
        val need = !Repo.session.signedIn || err == "setup" || err == "otp" || Repo.session.otp != null
        signin.visibility = if (need && !Repo.testMode) View.VISIBLE else View.GONE
        val upd = Updater.available(this)
        val tag = stage + signinMsg + signinBusy + (upd?.version ?: "") + Updater.progress + Updater.error
        if (signin.visibility != View.VISIBLE || signin.childCount > 0 && signin.tag == tag) return
        signin.tag = tag
        signin.removeAllViews()
        if (Repo.session.otp != null && stage == "") stage = "otp"
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(rgb(0x111316), 22f, context, C.EDGE)
            setPadding(dp(18f), dp(18f), dp(18f), dp(18f))
        }
        fun add(v: View, gapDp: Float = 12f) { if (card.childCount > 0) card.addView(gap(gapDp)); card.addView(v, LinearLayout.LayoutParams(-1, -2)) }
        fun work(label: String, job: () -> Unit) {
            signinBusy = true; signinMsg = label; render()
            Repo.scope.launch {
                val msg = try { job(); "" } catch (e: Exception) { e.message ?: "error" }
                main.post { signinBusy = false; signinMsg = msg; render() }
            }
        }
        when (stage) {
            "", "login" -> {
                add(text(if (err == "otp") "Bluelink wants a new sign-in code" else "Sign in to Hyundai Bluelink", 19f, C.TXT, lines = 2))
                add(text("Your MyHyundai (Canada) email and password, and the 4-digit PIN for remote commands. They stay on this phone, the password and PIN encrypted.", 13f, C.DIM, lines = 5))
                val email = field("email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, typed.getOrNull(0) ?: Repo.session.username ?: "")
                val pw = field("password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, typed.getOrNull(1) ?: "")
                val pin = field("PIN", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, typed.getOrNull(2) ?: "")
                add(email); add(pw, 8f); add(pin, 8f)
                add(btn(if (signinBusy) "signing in…" else "Sign in", C.CYAN, "signin", true) {
                    if (signinBusy) return@btn
                    val e = email.text.toString().trim(); val p = pw.text.toString(); val n = pin.text.toString().trim()
                    work("") {
                        typed = listOf(e, p, n)
                        val otp = Repo.bl.login(e, p, n)
                        main.post { typed = emptyList(); stage = if (otp != null) "otp" else ""; if (otp == null) { Repo.stReal = null; Repo.poll() } }
                    }
                })
            }
            "otp" -> {
                val o = Repo.session.otp
                add(text("Bluelink wants to check it's you", 19f, C.TXT, lines = 2))
                add(text("It's the first sign-in from this phone, so Hyundai sends a one-time code.", 13f, C.DIM, lines = 4))
                add(btn("Email it to ${o?.email ?: "me"}", C.CYAN, "otpE", true) { work("") { Repo.bl.sendOtp("E"); main.post { stage = "code" } } })
                if (o?.phone != null) add(btn("Text it to ${o.phone}", C.CYAN, "otpS") { work("") { Repo.bl.sendOtp("S"); main.post { stage = "code" } } }, 8f)
                add(btn("Back", C.TXT, "back", pill = true) { Repo.session.otp = null; stage = "login" }, 8f)
            }
            "code" -> {
                add(text("Enter the code Hyundai sent", 19f, C.TXT, lines = 2))
                val code = field("code", InputType.TYPE_CLASS_NUMBER)
                add(code)
                add(btn(if (signinBusy) "checking…" else "Verify", C.CYAN, "verify", true) {
                    if (signinBusy) return@btn
                    val c = code.text.toString().trim()
                    work("") { Repo.bl.verifyOtp(c); main.post { stage = ""; Repo.stReal = null; Repo.poll() } }
                })
                add(btn("Send another code", C.TXT, "again", pill = true) { stage = "otp" }, 8f)
            }
        }
        if (signinMsg.isNotEmpty() && !signinBusy) add(text(signinMsg, 13f, C.RED, lines = 4))
        if (err != "" && err != "setup" && err != "otp" && stage == "") add(text(err, 13f, C.DIM, lines = 4))
        if (upd != null) {
            add(updateBtn(upd), 16f)
            if (Updater.error.isNotEmpty()) add(text(Updater.error, 13f, C.AMBER, lines = 4), 8f)
        }
        signin.addView(card, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM; setMargins(dp(12f), 0, dp(12f), dp(bottomInset + 12)) })
    }

    // ---------- everything, from the state ----------

    private fun render() {
        val m = model()
        val st = m.st
        title.text = (st?.model ?: "Ioniq 5").uppercase()
        if (Repo.testMode) { subtitle.text = "TEST MODE · hold name to end"; subtitle.setTextColor(C.AMBER); subtitle.typeface = Typeface.create(Typeface.SANS_SERIF, 500, false) }
        else { subtitle.text = if (m.ready) (if (m.alerts.isEmpty() && Updater.available(this) == null) "${st!!.year ?: ""} · " else "") + "updated ${m.ago}" else "ionlink"; subtitle.setTextColor(C.DIM); subtitle.typeface = Typeface.create(Typeface.SANS_SERIF, 400, false) }
        if (m.alerts.isNotEmpty()) {
            val ac = if (m.alertBad) C.RED else C.AMBER
            alertPill.visibility = View.VISIBLE
            val word = Model.ALERTWORD[m.alerts[0].kind] ?: m.alerts[0].text.substringBefore(" · ")
            alertPill.text = SpannableStringBuilder("⚠ ").apply {
                setSpan(ForegroundColorSpan(ac), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(word)
                if (m.alerts.size > 1) { val s = length; append("  +${m.alerts.size - 1}"); setSpan(ForegroundColorSpan(ac), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            }
            alertPill.background = rounded(alpha(ac, 0.16f), 16f, this, alpha(ac, 0.6f))
        } else alertPill.visibility = View.GONE
        refreshBtn.visibility = if (m.ready) View.VISIBLE else View.GONE
        val upd = Updater.available(this)
        updatePill.visibility = if (upd != null) View.VISIBLE else View.GONE
        if (upd != null) updatePill.text = "⬆ ${upd.version}"
        lightsBtn.invalidate(); motionBtn.invalidate(); refreshBtn.invalidate()
        if (m.waking) refreshBtn.postInvalidateOnAnimation()
        fillChips(m); fillStatus(m); fillSheet(m); fillSignin(m)
        layout()
    }

    // ---------- the battery panel's tabs ----------

    private fun batteryTab(b: LinearLayout, m: Model, st: St) {
        val big = SpannableStringBuilder("${st.battery}").apply { val s = length; append("%"); setSpan(ForegroundColorSpan(C.DIM), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(AbsoluteSizeSpan(20, true), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val pct = text("", 48f, if (m.batColor == C.RED) C.RED else C.TXT, 200).apply { text = big }
        val rng = SpannableStringBuilder("${Math.round(st.range ?: 0.0)}").apply { val s = length; append(" ${st.rangeUnit} range"); setSpan(ForegroundColorSpan(C.DIM), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(AbsoluteSizeSpan(13, true), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("", 20f, C.TXT, 300).apply { text = rng })
            addView(text(if (m.precond && st.charging != true) "warming for fast charging" else chargeText(m), 13f, if (st.charging == true) C.GREEN else if (m.precond) C.HEAT else if (st.plugged == true) C.CYAN else C.DIM, lines = 2))
        }
        b.add(row(14f, pct, col.weight()))
        b.add(row(10f, text("12V battery ${st.aux ?: "–"}%", 13f, if ((st.aux ?: 100) < 60) C.RED else C.DIM).weight(), text("${String.format(Locale.US, "%,d", Math.round(st.odometer ?: 0.0))} ${st.odoUnit}", 13f, C.DIM)))
        val sc = st.sched
        val sched = if (sc == null) "" else if (sc.optBoolean("on")) " · charges ${if (sc.optBoolean("onlyOffPeak")) "only" else "first"} ${hm(sc.optInt("start", 1380))}–${hm(sc.optInt("end", 420))}" else ""
        b.add(text("charge limits: ${st.limitAC ?: "–"}% at home (AC) · ${st.limitDC ?: "–"}% fast charging$sched · tap the port for charging", 11f, C.FAINT, lines = 3))
    }

    private fun km(v: Double?): String = if (v == null) "–" else String.format(Locale.US, "%,d", Math.round(v))
    private fun date(unix: Long?): String = if (unix == null) "–" else java.text.SimpleDateFormat("MMM d, yyyy", Locale.US).format(java.util.Date(unix * 1000))
    private fun card() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(alpha(C.WHITE, 0.04f), 14f, context, C.EDGE); setPadding(dp(14f), dp(10f), dp(14f), dp(12f)) }
    private fun dot(c: Int) = View(this).apply { background = rounded(c, 4f, context); layoutParams = LinearLayout.LayoutParams(dp(7f), dp(7f)) }
    private fun withDim(n: String, unit: String, px: Int = 14) = SpannableStringBuilder(n).apply { val s0 = length; append(unit); setSpan(ForegroundColorSpan(C.DIM), s0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(AbsoluteSizeSpan(px, true), s0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /** the last trips: their average use, where the energy of the picked one went, and the list to pick from */
    private fun tripsTab(b: LinearLayout, st: St) {
        val ts = st.trips
        if (ts == null || ts.length() == 0) { b.add(text("No trips reported yet. Bluelink lists the last few drives after they end.", 13f, C.DIM, lines = 3)); return }
        fun v(o: JSONObject, k: String) = o.optDouble(k).takeIf { !it.isNaN() } ?: 0.0
        val trips = (0 until ts.length()).map { ts.getJSONObject(it) }
        val sumKm = trips.sumOf { v(it, "km") }; val sumWh = trips.sumOf { v(it, "used") }; val sumRegen = trips.sumOf { v(it, "regen") }
        val per = if (sumKm > 0) sumWh / sumKm / 10 else null   // kWh/100 km
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("last ${trips.size} trips · ${km(sumKm)} km", 13f, C.TXT))
            addView(text("${String.format(Locale.US, "%.1f", sumRegen / 1000)} kWh back from regen", 12f, C.GREEN).apply { setPadding(0, dp(2f), 0, 0) })
        }
        b.add(row(14f, text("", 40f, C.TXT, 200).apply { text = withDim(if (per == null) "–" else String.format(Locale.US, "%.1f", per), " kWh/100 km") }, col.weight()), 10f)
        // the picked trip: where its energy went
        val sel = face.tripSel.coerceIn(0, trips.size - 1)
        val t = trips[sel]
        val parts = listOf(Triple("driving", v(t, "drive"), C.CYAN), Triple("climate", v(t, "climate"), C.HEAT), Triple("electronics", v(t, "acc"), C.AMBER), Triple("battery care", v(t, "care"), C.GREEN))
        val other = v(t, "used") - parts.sumOf { it.second }
        val all = if (other > v(t, "used") * 0.05) parts + Triple("other", other, C.DIM) else parts
        b.add(card().apply {
            val at = try { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(t.optString("at")) } catch (e: Exception) { null }
            addView(row(0f, text(if (at != null) java.text.SimpleDateFormat("EEE MMM d · h:mm a", Locale.US).format(at) else "trip", 13f, C.TXT).weight(),
                text("${String.format(Locale.US, "%.1f", v(t, "used") / 1000)} kWh used", 12f, C.DIM)))
            addView(SplitBar(context, all.map { it.second.toFloat() to it.third }), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })
            val legend = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, 0) }
            for ((n, wh, c) in all) if (wh > 0) legend.addView(row(8f, dot(c), text(n, 12f, C.DIM).weight(), text(String.format(Locale.US, "%.2f kWh", wh / 1000), 12f, C.TXT)).apply { setPadding(0, dp(2f), 0, dp(2f)) })
            addView(legend)
            val mins = Math.round(v(t, "sec") / 60)
            addView(text("${km(v(t, "km"))} km · $mins min · avg ${km(v(t, "avg"))} km/h · top ${km(v(t, "max"))} km/h · ${String.format(Locale.US, "%.2f", v(t, "regen") / 1000)} kWh regen", 11f, C.FAINT, lines = 2).apply { setPadding(0, dp(6f), 0, 0) })
        }, 10f)
        // the list: tap one to see it above
        for ((i, o) in trips.withIndex()) {
            val at = try { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(o.optString("at")) } catch (e: Exception) { null }
            val k = v(o, "km"); val e = if (k > 0) v(o, "used") / k / 10 else null
            b.add(row(8f, dot(if (i == sel) C.CYAN else C.FAINT), text(if (at != null) java.text.SimpleDateFormat("MMM d · h:mm a", Locale.US).format(at) else "–", 13f, if (i == sel) C.TXT else C.DIM).weight(),
                text("${km(k)} km", 13f, C.DIM).width(60f), text(if (e == null) "–" else String.format(Locale.US, "%.1f", e), 13f, C.TXT).apply { gravity = Gravity.END }.width(44f)).apply {
                setPadding(0, dp(5f), 0, dp(5f)); setOnClickListener { car.haptic("light"); face.tripSel = i; render() }
            }, if (i == 0) 8f else 0f)
        }
        b.add(text("kWh/100 km for each trip", 11f, C.FAINT).apply { gravity = Gravity.END }, 2f)
    }

    /** the next service, the monthly health report, last month's driving and any recall */
    private fun serviceTab(b: LinearLayout, st: St) {
        val sv = st.service; val odo = st.odometer
        fun n(k: String) = sv?.optDouble(k)?.takeIf { !it.isNaN() }
        val next = n("nextOdo"); val last = n("lastOdo")
        val left = if (next != null && odo != null) next - odo else null
        val due = CarParse.day(sv?.optString("nextDate")?.ifEmpty { null }); val lastD = CarParse.day(sv?.optString("lastDate")?.ifEmpty { null })
        val days = due?.let { (it - Repo.now) / 86400 }
        val overdue = (left != null && left < 0) || (days != null && days < 0)
        val soon = !overdue && ((left != null && left <= 1000) || (days != null && days <= 30))
        val c = if (overdue) C.RED else if (soon) C.AMBER else C.CYAN
        val byKm = if (next != null && last != null && odo != null && next > last) ((odo - last) / (next - last)).toFloat() else 0f
        val byDay = if (due != null && lastD != null && due > lastD) (Repo.now - lastD).toFloat() / (due - lastD) else 0f
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(if (overdue) "service overdue" else "to the next service", 13f, if (overdue || soon) c else C.TXT))
            if (due != null) addView(text(if (days != null && days < 0) "was due ${date(due)}" else "or by ${date(due)}, whichever comes first", 12f, C.DIM, lines = 2).apply { setPadding(0, dp(2f), 0, 0) })
        }
        b.add(row(14f, text("", 40f, if (overdue) C.RED else C.TXT, 200).apply { text = if (left == null) "–" else withDim(km(Math.abs(left)), if (left < 0) " km over" else " km") }, col.weight()), 10f)
        b.add(Track(this, maxOf(byKm, byDay), c), 10f)
        val every = listOfNotNull(n("everyKm")?.let { "${km(it)} km" }, n("everyMonths")?.let { "${it.toInt()} months" }).joinToString(" / ")
        b.add(row(10f, text("last service ${date(lastD)}", 12f, C.DIM).weight(), text(if (every.isEmpty()) "" else "every $every", 12f, C.DIM)), 6f)

        val rp = st.report; val sys = rp?.optJSONArray("systems")
        b.add(card().apply {
            val ro = rp?.optDouble("odo")?.takeIf { !it.isNaN() }
            addView(row(0f, text("health report", 13f, C.TXT).weight(), text(if (rp == null) "none yet" else "${date(CarParse.day(rp.optString("date")))}${if (ro != null) " · ${km(ro)} km" else ""}", 12f, C.DIM)))
            if (sys == null || sys.length() == 0) addView(text("Bluelink sends one a month; it shows here when it does.", 12f, C.DIM, lines = 2).apply { setPadding(0, dp(6f), 0, 0) })
            else {
                val groups = LinkedHashMap<String, MutableList<JSONObject>>()
                for (i in 0 until sys.length()) { val x = sys.getJSONObject(i); groups.getOrPut(x.optString("group")) { mutableListOf() }.add(x) }
                for ((g, xs) in groups) {
                    val bad = xs.filter { it.optString("status").let { s -> s.isNotEmpty() && s != "G" } }
                    val gc = if (bad.any { it.optString("status") == "R" }) C.RED else if (bad.isNotEmpty()) C.AMBER else C.GREEN
                    val name = if (g == "EV") "EV" else g.lowercase().replaceFirstChar { it.uppercase() }
                    addView(row(8f, dot(gc), text(name, 14f, C.TXT).weight(), text(if (bad.isEmpty()) "${xs.size} OK" else "${bad.size} to check", 12f, if (bad.isEmpty()) C.DIM else gc)).apply { setPadding(0, dp(8f), 0, 0) })
                    for (x in bad) addView(text(CarParse.pretty(x.optString("name")), 12f, gc).apply { setPadding(dp(15f), dp(2f), 0, 0) })
                }
            }
        }, 12f)

        val dr = rp?.optJSONObject("drive")
        if (dr != null) {
            fun v(k: String) = dr.optDouble(k).takeIf { !it.isNaN() }
            val run = v("runSec"); val idle = v("idleSec")
            fun hours(sec: Double?) = if (sec == null) "–" else if (sec < 3600) "${Math.round(sec / 60)} min" else String.format(Locale.US, "%.1f h", sec / 3600)
            fun stat(label: String, value: String) = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(label, 11f, C.DIM)); addView(text(value, 16f, C.TXT, 300).apply { setPadding(0, dp(2f), 0, 0) })
            }
            b.add(card().apply {
                addView(text("the month before the report", 13f, C.TXT))
                addView(row(10f, stat("distance", "${km(v("distance"))} km").weight(), stat("driving", hours(if (run != null && idle != null) run - idle else run)).weight(),
                    stat("stopped, on", hours(idle)).weight(), stat("trips", km(v("starts"))).weight()).apply { setPadding(0, dp(8f), 0, 0) })
            }, 8f)
        }
        val rc = rp?.optJSONArray("recalls")
        if (rc != null && rc.length() > 0) b.add(card().apply {
            background = rounded(alpha(C.RED, 0.08f), 14f, context, alpha(C.RED, 0.6f))
            addView(text(if (rc.length() > 1) "${rc.length()} open recalls" else "open recall", 13f, C.RED, 600))
            for (i in 0 until rc.length()) addView(text(rc.optString(i), 13f, C.TXT, lines = 4).apply { setPadding(0, dp(6f), 0, 0) })
        }, 8f)
        // the car's VIN, for the dealer, insurance or a recall lookup: a tap copies it
        val vin = st.vin
        b.add(card().apply {
            addView(row(0f, text("VIN", 13f, C.TXT).weight(), text(if (vin == null) "" else "tap to copy", 11f, C.FAINT)))
            addView(text(vin ?: "read at the next refresh", 17f, if (vin == null) C.DIM else C.TXT, 400, 0.08f).apply {
                typeface = Typeface.MONOSPACE; setPadding(0, dp(4f), 0, 0)
            })
            if (vin != null) setOnClickListener {
                getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("VIN", vin))
                car.haptic("light"); android.widget.Toast.makeText(context, "VIN copied", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, 8f)
    }

    // ---------- the charge schedule, in the charge panel ----------

    private fun hm(m: Int): String { val h = m / 60 % 24; return String.format(Locale.US, "%d:%02d %s", if (h % 12 == 0) 12 else h % 12, m % 60, if (h < 12) "AM" else "PM") }

    private fun chargeSchedule(b: LinearLayout, st: St) {
        val sc = st.sched
        val cur = intArrayOf(if (sc?.optBoolean("on") != true) 0 else if (sc.optBoolean("onlyOffPeak")) 1 else 2,
            sc?.optInt("start", -1)?.takeIf { it >= 0 } ?: 23 * 60, sc?.optInt("end", -1)?.takeIf { it >= 0 } ?: 7 * 60)
        val d = face.schedDraft ?: cur
        fun change(i: Int, v: Int) { val n = d.copyOf(); n[i] = v; face.schedDraft = if (n.contentEquals(cur)) null else n; render() }
        b.add(row(0f, text("CHARGE SCHEDULE", 12f, C.DIM, 400, 0.2f).weight(), text(if (sc == null) "not read yet" else if (face.schedDraft != null) "not saved" else "", 12f, if (face.schedDraft != null) C.AMBER else C.DIM)), 18f)
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, n) in listOf("anytime", "off-peak only", "off-peak first").withIndex())
            modes.addView(btn(n, C.GREEN, "sched$i", d[0] == i, pill = true) { car.haptic("light"); change(0, i) }.weight()
                .apply { if (i > 0) (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6f) })
        b.add(modes)
        if (d[0] != 0) {
            fun pick(i: Int) = android.app.TimePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, h, mm -> change(i, h * 60 + mm) }, d[i] / 60, d[i] % 60, false).show()
            b.add(row(6f, text("off-peak", 12f, C.DIM).width(56f), btn("from ${hm(d[1])}", C.TXT, "schedFrom", pill = true) { pick(1) }.weight(),
                btn("to ${hm(d[2])}", C.TXT, "schedTo", pill = true) { pick(2) }.weight()))
        }
        b.add(text(when (d[0]) {
            0 -> "charges as soon as it's plugged in"
            1 -> "charges only between ${hm(d[1])} and ${hm(d[2])}, even if it hasn't reached the limit by then"
            else -> "charges between ${hm(d[1])} and ${hm(d[2])} first, then carries on outside them if it still needs to reach the limit"
        }, 11f, C.FAINT, lines = 3))
        val dr = face.schedDraft
        if (dr != null) b.add(row(10f, btn("Save schedule", C.GREEN, "charge-schedule") {
            cmd("charge-schedule ${if (dr[0] != 0) 1 else 0} ${if (dr[0] == 1) 1 else 0} ${dr[1]} ${dr[2]}", "charge-schedule", C.GREEN, sec = 3); face.schedDraft = null
        }.weight(), btn("Undo", C.TXT, "schedUndo") { face.schedDraft = null }.width(88f)))
    }

}
