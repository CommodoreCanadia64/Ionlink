package app.ioniq5.bluelink

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.TimeZone
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Hyundai Bluelink Canada (mybluelink.ca/tods/api), as the official myHyundai app talks to it: the
// same calls hyundai_kia_connect_api's KiaUvoApiCA makes, which ~/.local/bin/bluelink used.

class BluelinkError(val code: String, msg: String) : Exception(msg)

class OtpNeeded(val userInfoUuid: String, val email: String, val phone: String?)

class Vehicle(val id: String, val name: String, val model: String, val year: Int, val gen: String?, val vin: String? = null)

/** the sign-in, kept on the phone: tokens in plain preferences, password and PIN encrypted with a Keystore key */
class Session(ctx: Context) {
    private val p = ctx.getSharedPreferences("session", Context.MODE_PRIVATE)

    val deviceId: String get() = p.getString("deviceId", null) ?: Base64.encodeToString(
        UUID.randomUUID().toString().replace("-", "").toByteArray(), Base64.NO_WRAP).also { p.edit().putString("deviceId", it).apply() }

    var username: String? get() = p.getString("user", null); set(v) { p.edit().putString("user", v).apply() }
    var password: String? get() = dec("pw"); set(v) = enc("pw", v)
    var pin: String? get() = dec("pin"); set(v) = enc("pin", v)
    var access: String? get() = p.getString("access", null); set(v) { p.edit().putString("access", v).apply() }
    var refresh: String? get() = p.getString("refresh", null); set(v) { p.edit().putString("refresh", v).apply() }
    var validUntil: Long get() = p.getLong("validUntil", 0); set(v) { p.edit().putLong("validUntil", v).apply() }
    var vehicle: Vehicle?
        get() = p.getString("vehicle", null)?.let { val o = JSONObject(it); Vehicle(o.getString("id"), o.optString("name"), o.optString("model"), o.optInt("year"), o.optString("gen").ifEmpty { null }, o.optString("vin").ifEmpty { null }) }
        set(v) { p.edit().putString("vehicle", v?.let { JSONObject().put("id", it.id).put("name", it.name).put("model", it.model).put("year", it.year).put("gen", it.gen ?: "").put("vin", it.vin ?: "").toString() }).apply() }
    var hvacInfo: Boolean get() = p.getBoolean("hvacInfo", false); set(v) { p.edit().putBoolean("hvacInfo", v).apply() }
    var otp: OtpNeeded?
        get() = p.getString("otp", null)?.let { val o = JSONObject(it); OtpNeeded(o.getString("u"), o.getString("e"), o.optString("p").ifEmpty { null }) }
        set(v) { p.edit().putString("otp", v?.let { JSONObject().put("u", it.userInfoUuid).put("e", it.email).put("p", it.phone ?: "").toString() }).apply() }
    var otpKey: String? get() = p.getString("otpKey", null); set(v) { p.edit().putString("otpKey", v).apply() }

    /** how often Bluelink has refused the saved password in a row: after three it isn't tried again until the next sign-in,
     *  as a changed password would otherwise be sent every half hour and could lock the account */
    var refused: Int get() = p.getInt("refused", 0); set(v) { p.edit().putInt("refused", v).apply() }

    val signedIn get() = vehicle != null && refresh != null && pin != null

    fun signOut() { p.edit().clear().putString("deviceId", deviceId).apply() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("bluelink", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder("bluelink", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }

    private fun enc(k: String, v: String?) {
        if (v == null) { p.edit().remove(k).apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(v.toByteArray())
        p.edit().putString(k, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    private fun dec(k: String): String? = try {
        val b = Base64.decode(p.getString(k, null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12))
    } catch (e: Exception) { null }
}

class Bluelink(val s: Session) {
    private val api = "https://mybluelink.ca/tods/api/"

    private fun headers(): MutableMap<String, String> = mutableMapOf(
        "User-Agent" to "okhttp/4.12.0",
        "Content-Type" to "application/json;charset=UTF-8",
        "from" to "SPA",
        "offset" to (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3600000).toString(),
        "language" to "0",
        "client_id" to "HATAHSPACA0232141ED9722C67715A0B",
        "client_secret" to "CLISCR01AHSPA")

    class Reply(val json: JSONObject, val transactionId: String?)

    private fun post(path: String, body: JSONObject?, h: Map<String, String>, get: Boolean = false): Reply {
        val c = URL(api + path).openConnection() as HttpURLConnection
        c.requestMethod = if (get) "GET" else "POST"; c.connectTimeout = 20000; c.readTimeout = 60000
        for ((k, v) in h) c.setRequestProperty(k, v)
        if (!get) {
            c.doOutput = true
            c.outputStream.use { it.write((body?.toString() ?: "").toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.readText() ?: ""
        val j = try { JSONObject(text) } catch (e: Exception) {
            throw BluelinkError("http$code", if (text.trimStart().startsWith("<")) "Bluelink's server is refusing requests for now; try again later" else "Bluelink answered HTTP $code")
        }
        return Reply(j, c.getHeaderField("transactionId"))
    }

    private fun check(j: JSONObject) {
        val rh = j.optJSONObject("responseHeader") ?: return
        if (rh.optInt("responseCode") == 1) {
            val e = j.optJSONObject("error")
            throw BluelinkError(e?.optString("errorCode") ?: "?", e?.optString("errorDesc")?.ifEmpty { null } ?: "Bluelink error ${e?.optString("errorCode")}")
        }
    }

    private fun anon(): MutableMap<String, String> = headers().apply { put("Deviceid", s.deviceId) }

    // ---------- signing in ----------

    /** null when signed in; an OtpNeeded when Bluelink wants a one-time code for this phone first */
    fun login(user: String, pw: String, pin: String): OtpNeeded? {
        // kept only once Bluelink takes them, so a typo doesn't replace a sign-in that works
        fun keep() { s.username = user; s.password = pw; s.pin = pin; s.refused = 0; s.otp = null }
        val r = post("v2/login", JSONObject().put("loginId", user).put("password", pw), anon())
        val e = r.json.optJSONObject("error")
        if (r.json.optJSONObject("responseHeader")?.optInt("responseCode") == 1 && e?.optString("errorCode") == "7110") {
            val m = post("mfa/selverifmeth", JSONObject().put("mfaApiCode", "0107").put("userAccount", user), anon())
            check(m.json)
            val res = m.json.getJSONObject("result")
            val emails = res.optJSONArray("emailList")
            val otp = OtpNeeded(res.getString("userInfoUuid"), if (emails != null && emails.length() > 0) emails.getString(0) else user, res.optString("userPhone").ifEmpty { null })
            keep(); s.otp = otp
            return otp
        }
        check(r.json)
        keep()
        token(r.json.getJSONObject("result").getJSONObject("token"))
        loadVehicle()
        return null
    }

    /** sends the code by email ("E") or text ("S") */
    fun sendOtp(method: String) {
        val o = s.otp ?: throw BluelinkError("otp", "Sign in again")
        val body = JSONObject().put("otpMethod", method).put("mfaApiCode", "0107").put("userAccount", o.email)
            .put("userPhone", if (method == "S") o.phone ?: "" else "").put("userInfoUuid", o.userInfoUuid)
        val r = post("mfa/sendotp", body, anon())
        check(r.json)
        s.otpKey = r.json.getJSONObject("result").getString("otpKey")
    }

    fun verifyOtp(code: String) {
        val o = s.otp ?: throw BluelinkError("otp", "Sign in again")
        val v = post("mfa/validateotp", JSONObject().put("otpNo", code).put("userAccount", s.username).put("otpKey", s.otpKey).put("mfaApiCode", "0107"), anon())
        check(v.json)
        val res = v.json.getJSONObject("result")
        if (!res.optBoolean("verifiedOtp")) throw BluelinkError("otp", "That code didn't work")
        val g = post("mfa/genmfatkn", JSONObject().put("userAccount", s.username).put("otpEmail", o.email).put("mfaApiCode", "0107")
            .put("otpValidationKey", res.getString("otpValidationKey")).put("mfaYn", "Y"), anon())
        check(g.json)
        token(g.json.getJSONObject("result").getJSONObject("token"))
        s.otp = null; s.otpKey = null
        loadVehicle()
    }

    private fun token(t: JSONObject) {
        s.access = t.getString("accessToken"); s.refresh = t.getString("refreshToken")
        s.validUntil = System.currentTimeMillis() / 1000 + t.optLong("expireIn", 3600) - 60
    }

    private fun loadVehicle() {
        val r = post("vhcllst", null, auth())
        check(r.json)
        val v = r.json.getJSONObject("result").getJSONArray("vehicles").getJSONObject(0)
        s.vehicle = Vehicle(v.getString("vehicleId"), v.optString("nickName"), v.optString("modelName"), v.optString("modelYear").toIntOrNull() ?: 0, v.optString("genType").ifEmpty { null }, v.optString("vin").ifEmpty { null })
    }

    /** a fresh access token: from the refresh token, or by signing in again with the saved password */
    private fun ensure() = synchronized(this) { ensureNow() }
    private fun ensureNow() {
        if (s.access != null && System.currentTimeMillis() / 1000 < s.validUntil) return
        val rt = s.refresh
        if (rt != null) {
            try {
                val r = post("gtothbyrftkn", JSONObject().put("refTokenData", rt), anon())
                if (r.json.optJSONObject("responseHeader")?.optInt("responseCode") == 0) {
                    val res = r.json.getJSONObject("result")
                    s.access = res.getString("accessToken"); s.refresh = res.getString("refreshToken")
                    s.validUntil = System.currentTimeMillis() / 1000 + res.optLong("expireIn", 3600) - 60
                    return
                }
            } catch (e: BluelinkError) { /* falls back to signing in */ }
        }
        val u = s.username; val pw = s.password; val pin = s.pin
        if (u == null || pw == null || pin == null) throw BluelinkError("setup", "Sign in to Bluelink")
        if (s.otp != null) throw BluelinkError("otp", "Bluelink wants a new sign-in code")
        if (s.refused >= 3) throw BluelinkError("setup", "Bluelink refused the saved password. Sign in again.")
        val otp = try { login(u, pw, pin) } catch (e: BluelinkError) {
            if (!e.code.startsWith("http")) s.refused = s.refused + 1
            throw e
        }
        if (otp != null) throw BluelinkError("otp", "Bluelink wants a new sign-in code")
    }

    private fun auth(): MutableMap<String, String> = headers().apply {
        put("accessToken", s.access ?: ""); s.vehicle?.let { put("vehicleId", it.id) }
    }

    /** a call with a valid token, signing in again once if Bluelink says the token is gone */
    private fun call(path: String, body: JSONObject? = null, pin: Boolean = false, extra: Map<String, String> = emptyMap(), get: Boolean = false): Reply {
        ensure()
        for (attempt in 0..1) {
            val h = auth(); h.putAll(extra)
            var b = body
            if (pin) { h["pAuth"] = pinToken(); b = JSONObject((body ?: JSONObject()).toString()).put("pin", s.pin) }
            val r = post(path, b, h, get)
            val code = r.json.optJSONObject("error")?.optString("errorCode")
            if (attempt == 0 && code in setOf("7403", "7602", "7606")) { s.validUntil = 0; s.access = null; ensure(); continue }
            return r
        }
        throw BluelinkError("token", "Couldn't sign in to Bluelink")
    }

    private fun pinToken(): String {
        val r = post("vrfypin", JSONObject().put("pin", s.pin), auth())
        check(r.json)
        return r.json.getJSONObject("result").getString("pAuth")
    }

    // ---------- the car's state ----------

    /** the car's last report (cached at Bluelink, doesn't wake the car), or a fresh one (wakes it) */
    /** base with every value in top laid over it, objects merged key by key */
    private fun overlay(base: JSONObject, top: JSONObject): JSONObject {
        for (k in top.keys()) {
            val t = top.get(k); val b = base.opt(k)
            base.put(k, if (t is JSONObject && b is JSONObject) overlay(b, t) else t)
        }
        return base
    }

    /** light: only the cached status (the background check), with the service, schedule, trips, report and
     *  location carried over from old */
    fun status(force: Boolean, old: JSONObject?, light: Boolean = false, early: ((JSONObject) -> Unit)? = null): JSONObject {
        var v = s.vehicle ?: throw BluelinkError("setup", "Sign in to Bluelink")
        // a car saved before the app kept its VIN: read the vehicle list again once
        if (v.vin == null && !light) { try { loadVehicle(); v = s.vehicle ?: v } catch (e: Exception) { } }
        val r = call(if (force) "rltmvhclsts" else "lstvhclsts"); check(r.json)
        var status = r.json.getJSONObject("result").getJSONObject("status")
        if (force) {
            // the forced report can leave fields out: fill them in from the cached one, but keep what the car
            // just sent, as the cache can still hold Bluelink's older copy
            try { val c = call("lstvhclsts"); check(c.json); status = overlay(c.json.getJSONObject("result").getJSONObject("status"), status) } catch (e: Exception) { }
        }
        // what matters most is in: show it now, with the rest as it was, while the other calls run
        if (early != null) early(CarParse.build(status, null, null, null, v, old, report = old?.optJSONObject("report")))
        val service = if (light) null else try { val x = call("nxtsvc"); check(x.json); x.json.getJSONObject("result").optJSONObject("maintenanceInfo") } catch (e: Exception) { null }
        val soc = if (light) null else try { val x = call("evc/selsoc"); check(x.json); x.json.optJSONArray("result") } catch (e: Exception) { null }
        // where the car is: asked only when it has moved (its odometer) or isn't known yet, as Find My Car takes the PIN
        val odo = service?.optDouble("currentOdometer")
        val moved = old == null || old.isNull("lat") || (odo != null && !odo.isNaN() && odo != old.optDouble("odometer"))
        val loc = if (!light && (moved || force)) try { val x = call("fndmcr", pin = true); if (x.json.optJSONObject("responseHeader")?.optInt("responseCode") == 0) x.json.optJSONObject("result") else null } catch (e: Exception) { null } else null
        // the charge schedule (Bluelink keeps it, so reading it doesn't wake the car)
        val sched = if (light) null else try { val x = call("v2/rc/ev/getrescharge", get = true); check(x.json); x.json.optJSONObject("result") } catch (e: Exception) { null }
        // the last few trips' energy use
        val trips = if (light) null else try { val x = call("alerts/maintenance/evTripDetails"); check(x.json); x.json.optJSONObject("result")?.optJSONArray("tripdetails") } catch (e: Exception) { null }
        // the monthly health report: its list is asked every time, the report itself only when a new one is out
        val report = if (light) old?.optJSONObject("report") else try {
            val l = call("gtmvrlst", JSONObject()); check(l.json)
            val first = l.json.optJSONObject("result")?.optJSONArray("MVRs")?.optJSONObject(0)
            val id = first?.optLong("reportId")
            val had = old?.optJSONObject("report")
            if (first == null) had
            else if (had != null && had.optLong("id") == id) had
            else { val r = call("gtmvrrpt", JSONObject().put("reportId", id)); check(r.json); CarParse.report(r.json.optJSONObject("result")) ?: had }
        } catch (e: Exception) { old?.optJSONObject("report") }
        return CarParse.build(status, loc, service, soc, v, old, sched, trips, report)
    }

    // ---------- commands ----------

    private fun cmd(path: String, body: JSONObject? = null): String? {
        val r = call(path, body, pin = true); check(r.json); return r.transactionId
    }

    fun lock() = cmd("drlck")
    fun unlock() = cmd("drulck")
    fun climateOff() = cmd("evc/rfoff")
    fun chargeOn() = cmd("evc/rcstrt")
    fun chargeOff() = cmd("evc/rcstp")
    fun hornLights(horn: Boolean) = cmd("hrnlght", JSONObject().put("horn", horn))
    fun precond(on: Boolean) = cmd(if (on) "evc/prcndtngon" else "evc/prcndtngoff")

    /** the charge schedule: on or off, off-peak only (charge only inside the window) or off-peak first (start in it,
     *  carry on until full), and the window, in minutes after midnight. Bluelink keeps times as 12-hour "hhmm". */
    fun chargeSchedule(on: Boolean, onlyOffPeak: Boolean, start: Int, end: Int): String? {
        fun t(m: Int) = JSONObject().put("time", String.format(java.util.Locale.US, "%02d%02d", (m / 60 % 12).let { if (it == 0) 12 else it }, m % 60)).put("timeSection", if (m >= 720) 1 else 0)
        return cmd("v2/rc/ev/reschargeset", JSONObject().put("reservFlag", if (on) 1 else 0).put("offpeakPowerFlag", if (onlyOffPeak) 1 else 2)
            .put("reservStartTime", t(start)).put("reservEndTime", t(end)))
    }
    fun limits(ac: Int, dc: Int) = cmd("evc/setsoc", JSONObject().put("tsoc", JSONArray()
        .put(JSONObject().put("plugType", 0).put("level", dc)).put(JSONObject().put("plugType", 1).put("level", ac))))

    /** seats -3..3 (negative: ventilation); 10 minutes, as the face started it */
    fun climateOn(temp: Double, defrost: Boolean, wheel: Boolean, seats: IntArray): String? {
        val code = (Math.round(temp * 2).toInt() - 28).coerceIn(0, 35).toString(16).uppercase().padStart(2, '0') + "H"
        val seat = { v: Int -> mapOf(0 to 0, 1 to 6, 2 to 7, 3 to 8, -1 to 3, -2 to 4, -3 to 5)[v] ?: 0 }
        // the rear seats have two heat levels: 1 low, 2 high
        val rear = { v: Int -> mapOf(1 to 6, 2 to 8)[v.coerceIn(0, 2)] ?: 0 }
        // heating1 picks the heaters: 1 wheel + rear window + mirrors, 2 rear window + mirrors, 3 the wheel only
        val heating = if (wheel && defrost) 1 else if (wheel) 3 else if (defrost) 2 else 0
        fun body(key: String) = JSONObject().put(key, JSONObject()
            .put("airCtrl", 1).put("defrost", defrost).put("heating1", heating)
            .put("airTemp", JSONObject().put("value", code).put("unit", 0).put("hvacTempType", 1))
            .put("igniOnDuration", 10)
            .put("seatHeaterVentCMD", JSONObject().put("drvSeatOptCmd", seat(seats[0])).put("astSeatOptCmd", seat(seats[1]))
                .put("rlSeatOptCmd", rear(seats[2])).put("rrSeatOptCmd", rear(seats[3]))))
        // G3 EVs take remoteControl; some answer 6452 and want hvacInfo instead (remembered once learned)
        if (!s.hvacInfo) {
            val r = call("evc/rfon", body("remoteControl"), pin = true)
            if (r.json.optJSONObject("error")?.optString("errorCode") != "6452") { check(r.json); return r.transactionId }
            s.hvacInfo = true
        }
        val r = call("evc/rfon", body("hvacInfo"), pin = true); check(r.json); return r.transactionId
    }

    /** "done", "failed" or "sent" (no answer from the car within the time) */
    fun waitFor(tid: String?, seconds: Int = 60): String {
        if (tid == null) return "done"
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(5000)
            val r = try { call("rmtsts", pin = false, extra = mapOf("transactionId" to tid, "pAuth" to pinToken())) } catch (e: Exception) { continue }
            if (r.json.optJSONObject("responseHeader")?.optInt("responseCode") == 1) return "failed"
            when (r.json.optJSONObject("result")?.optJSONObject("transaction")?.optString("apiResult")) {
                "C" -> return "done"
                "P" -> continue
                else -> return "failed"
            }
        }
        return "sent"
    }

    // ---------- the surround-view cameras ----------

    fun cameraRequest() { pinToken(); val r = call("rfc/fndmcrsvm"); check(r.json) }

    /** the newest stored strip: (utc, jpeg bytes, image sizes) or null */
    fun cameraLast(): Triple<String, ByteArray, List<Int>>? {
        val r = call("rfc/lastmcrsvm"); check(r.json)
        val locs = r.json.optJSONObject("result")?.optJSONArray("svmLocations") ?: return null
        var best: JSONObject? = null
        for (i in 0 until locs.length()) {
            val l = locs.getJSONObject(i)
            if (l.optString("svmImage").isEmpty()) continue
            if (best == null || l.optString("utcTime") > best.optString("utcTime")) best = l
        }
        best ?: return null
        val sizes = best.optJSONArray("imageSize")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).toDoubleOrNull()?.toInt() } } ?: emptyList()
        return Triple(best.optString("utcTime"), Base64.decode(best.getString("svmImage"), Base64.DEFAULT), sizes)
    }
}
