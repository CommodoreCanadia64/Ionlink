package app.ioniq5.bluelink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// The app's state: the car's last report (kept in files/status.json so it shows at once), the last
// command's note, the surround-view photos, and test mode's pretend car. Commands run as
// ~/.local/bin/bluelink's act() ran them.
object Repo {
    lateinit var app: Context
    lateinit var session: Session
    lateinit var bl: Bluelink
    lateinit var face: Face
    val images by lazy { Images { app.assets.open(it) } }

    var stReal: JSONObject? = null
    var act: JSONObject? = null
    var testMode = false
    var tCar = JSONObject()
    var tAct: JSONObject? = null
    var svm: JSONObject? = null

    private val listeners = mutableListOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var polling = false

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        session = Session(app); bl = Bluelink(session); face = Face(app)
        stReal = read("status.json"); act = read("action.json")
        // a command still marked as running when the app starts: Android closed the app before the car answered
        if (act?.optString("state") == "running") { act!!.put("state", "unknown"); write("action.json", act) }
         svm = read("svm.json")
    }

    fun listen(f: () -> Unit) { listeners += f }
    fun unlisten(f: () -> Unit) { listeners -= f }

    fun changed() = main.post {
        listeners.toList().forEach { it() }
        CarWidget.updateAll(app)
    }

    private fun read(name: String): JSONObject? = try { JSONObject(File(app.filesDir, name).readText()) } catch (e: Exception) { null }
    private fun write(name: String, j: JSONObject?) { val f = File(app.filesDir, name); if (j == null) f.delete() else f.writeText(j.toString()) }

    val now get() = System.currentTimeMillis() / 1000

    fun st(): JSONObject? = if (testMode) St.merge(stReal ?: JSONObject(), tCar) else stReal
    fun actNow(): JSONObject? = if (testMode && tAct != null) tAct else act

    private fun setAct(action: String, state: String, msg: String? = null) {
        act = JSONObject().put("action", action).put("state", state).put("at", now).apply { if (msg != null) put("msg", msg) }
        write("action.json", act); changed()
    }

    private fun fail(e: Exception) {
        val code = (e as? BluelinkError)?.code
        val old = JSONObject((stReal ?: JSONObject()).toString())   // a copy: the screen may be reading the other one
        val why = if (code == "setup" || code == "otp") code else if (e is java.io.IOException) "no connection to Bluelink" else (e.message ?: "error")
        old.put("ok", false).put("error", why).put("tried", now)
        stReal = old; write("status.json", old)
        if (HomeLink.on(app)) scope.launch { HomeLink.send(app, old) }
    }

    /** the last report, to carry over what a new one leaves out: also after a failed check, which only marks it */
    private fun last() = stReal?.takeIf { it.has("model") }
    private fun keep(s: JSONObject) { stReal = s; write("status.json", s); if (HomeLink.on(app)) scope.launch { HomeLink.send(app, s) } }

    /** time to ask again: right after a failure two minutes is enough, else maxAge seconds */
    fun stale(maxAge: Long): Boolean {
        val s = stReal ?: return true
        if (now - s.optLong("tried") < 120) return false
        return !s.optBoolean("ok") || now - s.optLong("fetched") > maxAge
    }

    /** why the last check failed, in words for the status line; null when it worked or signing in is what's needed */
    fun trouble(): String? = stReal?.takeIf { !testMode && !it.optBoolean("ok") }?.optString("error")?.takeIf { it != "" && it != "setup" && it != "otp" }

    /** the same, waiting for it (for the widget's background refresh) */
    fun pollBlocking() {
        if (!session.signedIn) return
        try {
            val s = bl.status(false, last(), light = true); stReal = s; write("status.json", s)
            HomeLink.send(app, s)   // waited for: Android may stop the app once the background check returns
            Notifier.check(app, s)
        } catch (e: Exception) { fail(e) }
    }

    /** the car's last report from Bluelink (force: wake the car for a fresh one) */
    fun poll(force: Boolean = false, then: (() -> Unit)? = null) {
        if (!session.signedIn || polling) { then?.invoke(); return }
        polling = true
        scope.launch {
            try {
                keep(bl.status(force, last()) { stReal = it; changed() })
            } catch (e: Exception) { fail(e) }
            polling = false
            changed(); then?.let { main.post(it) }
        }
    }

    /** a command, in the face's words ("lock", "climate-on 21.0 1 0 2 0 0 0", "limit 80 80" …) */
    fun send(req: String) {
        val w = req.split(" ")
        val a = w[0]
        if (testMode) { testApply(a, w); return }
        if (actNow()?.let { Model.busy(it, now) } == true) return
        scope.launch { run(a, w, 0) }
    }

    // one command at a time, with the look at the car that follows it: Bluelink refuses a second while one is going
    private val carLock = Any()

    /** locks the car, from the notification's Lock button; tell hears "done", "failed" or "sent" as soon as it's known */
    fun lockBlocking(tell: (String) -> Unit) = run("lock", listOf("lock"), 0, tell)

    private fun run(a: String, w: List<String>, attempt: Int, tell: (String) -> Unit = {}) { setAct(a, "running"); synchronized(carLock) { runNow(a, w, attempt, tell) } }

    private fun runNow(a: String, w: List<String>, attempt: Int, tell: (String) -> Unit) {
        try {
            val tid: String? = when (a) {
                "lock" -> bl.lock()
                "unlock" -> bl.unlock()
                "climate-on" -> bl.climateOn(w.getOrNull(1)?.toDoubleOrNull() ?: 21.0, w.getOrNull(2) == "1", w.getOrNull(3) == "1",
                    IntArray(4) { w.getOrNull(4 + it)?.toIntOrNull() ?: 0 })
                "climate-off" -> bl.climateOff()
                "charge-on" -> bl.chargeOn()
                "charge-off" -> bl.chargeOff()
                "limit" -> bl.limits(w[1].toInt(), w[2].toInt())
                "lights", "horn" -> bl.hornLights(a == "horn")
                "precond-on" -> bl.precond(true)
                "precond-off" -> bl.precond(false)
                // charge-schedule <on 0|1> <only off-peak 0|1> <start min> <end min>
                "charge-schedule" -> bl.chargeSchedule(w[1] == "1", w[2] == "1", w[3].toInt(), w[4].toInt())
                "camera", "camera-last" -> { camera(a == "camera"); setAct(a, "done"); return }
                "refresh" -> { keep(bl.status(true, last()) { stReal = it; changed() }); setAct(a, "done"); return }
                else -> throw BluelinkError("?", "unknown command $a")
            }
            val result = bl.waitFor(tid)
            // the car has answered: say so now, and look at the car again quietly after
            if (result == "done" && (a == "lock" || a == "unlock")) last()?.let { keep(JSONObject(it.toString()).put("locked", a == "lock")) }
            setAct(a, result); tell(result)
            if (a != "lights" && a != "horn") {
                Thread.sleep(3000)
                try { keep(bl.status(true, last())); changed() } catch (e: Exception) { }
            }
        } catch (e: Exception) {
            // Bluelink takes one request per car at a time; if another is still going, wait and try again
            if ((e.message ?: "").contains("earlier inquiry") && attempt < 4) {
                setAct(a, "running", "Bluelink is busy, trying again")
                Thread.sleep(20000); setAct(a, "running"); runNow(a, w, attempt + 1, tell); return
            }
            if ((e as? BluelinkError)?.code in setOf("setup", "otp")) { fail(e) }
            setAct(a, "failed", (e.message ?: "error").take(160)); tell("failed")
        }
    }

    // ---------- the surround-view photos ----------

    val svmFiles: List<File>? get() = svm?.optJSONArray("files")?.let { a -> (0 until a.length()).map { File(a.getString(it)) } }?.takeIf { it.size == 5 && it.all { f -> f.exists() } }

    private fun camera(fresh: Boolean) {
        val before = svm?.optString("utc") ?: ""
        if (fresh) {
            bl.cameraRequest()
            repeat(18) { // the car takes up to a few minutes to upload
                Thread.sleep(10000)
                val got = bl.cameraLast()
                if (got != null && got.first > before) { saveStrip(got); return }
            }
            throw BluelinkError("camera", "the car sent no new photos (no signal where it's parked?)")
        }
        saveStrip(bl.cameraLast() ?: throw BluelinkError("camera", "no surround-view photos stored for this car"))
    }

    /** the strip is four camera frames (front, rear, left, right) and then the view from above */
    private fun saveStrip(got: Triple<String, ByteArray, List<Int>>) {
        val strip = BitmapFactory.decodeByteArray(got.second, 0, got.second.size)
        val fw = got.third.getOrNull(2) ?: 960
        val tw = got.third.getOrNull(4) ?: (strip.width - 4 * fw)
        val stamp = now
        val dir = File(app.cacheDir, "svm").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val files = JSONArray()
        for (i in 0..4) {
            val x = i * fw; val w = if (i < 4) fw else minOf(tw, strip.width - x)
            if (w <= 0) continue
            val f = File(dir, "svm-$stamp-$i.jpg")
            f.outputStream().use { Bitmap.createBitmap(strip, x, 0, w, strip.height).compress(Bitmap.CompressFormat.JPEG, 85, it) }
            files.put(f.path)
        }
        val taken = CarParse.utc(got.first)
        svm = JSONObject().put("files", files).put("utc", got.first).put("taken", taken).put("at", stamp)
        write("svm.json", svm)
    }

    // ---------- test mode: the pretend car, changed as the real one would be ----------

    fun startTest() {
        val realAge = stReal?.optLong("updated")?.let { now - it } ?: 999999
        tCar = JSONObject().put("test", true)
        if (realAge > 1800) tCar.put("climate", false).put("wheel", false).put("seats", JSONArray(listOf("Off", "Off", "Off", "Off")))
        if (realAge > 10800) tCar.put("charging", false)
        tCar.put("updated", now).put("fetched", now)
        tAct = null; testMode = true; changed()
    }

    fun endTest() { testMode = false; tAct = null; changed() }

    fun testChange(o: JSONObject) { for (k in o.keys()) tCar.put(k, o.get(k)); tCar.put("updated", now); changed() }

    private fun testApply(a: String, w: List<String>) {
        val st = St(st() ?: JSONObject())
        val SEATSAY = listOf("High Cool", "Medium Cool", "Low Cool", "Off", "Low Heat", "Medium Heat", "High Heat")
        val left = maxOf(0, (st.limitAC ?: 100) - (st.battery ?: 0))
        val c = JSONObject()
        when (a) {
            "lock" -> c.put("locked", true)
            "unlock" -> c.put("locked", false)
            "climate-on" -> c.put("climate", true).put("temp", w.getOrNull(1)?.toDoubleOrNull() ?: 21.0).put("defrost", w.getOrNull(2) == "1")
                .put("wheel", w.getOrNull(3) == "1").put("seats", JSONArray((0..3).map { SEATSAY[(w.getOrNull(4 + it)?.toIntOrNull() ?: 0).coerceIn(-3, 3) + 3] }))
            "climate-off" -> c.put("climate", false).put("wheel", false).put("seats", JSONArray(listOf("Off", "Off", "Off", "Off")))
            "charge-on" -> c.put("charging", true).put("plugged", true).put("plugType", "AC").put("power", 10.8).put("chargeMinutes", Math.round(left / 100.0 * 84 / 10.8 * 60))
            "charge-off" -> c.put("charging", false).put("power", JSONObject.NULL).put("chargeMinutes", 0)
            "precond-on" -> c.put("precond", true)
            "precond-off" -> c.put("precond", false)
            "limit" -> c.put("limitAC", w[1].toInt()).put("limitDC", w[2].toInt())
            "charge-schedule" -> c.put("sched", JSONObject().put("on", w[1] == "1").put("onlyOffPeak", w[2] == "1").put("start", w[3].toInt()).put("end", w[4].toInt()))
            "refresh" -> { startTest(); return }
        }
        for (k in c.keys()) tCar.put(k, c.get(k))
        tCar.put("updated", now).put("fetched", now)
        tAct = JSONObject().put("action", a).put("state", "done").put("test", true).put("at", now)
        changed()
    }
}
