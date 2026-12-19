package app.ioniq5.bluelink

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

// The car's state with the same fields the owl face read from ~/.cache/bluelink/status.json, built
// from Bluelink's raw reports the way ~/.local/bin/bluelink's write_status built them.

class Alert(val kind: String, val text: String, val level: String)

class St(val j: JSONObject) {
    private fun b(k: String): Boolean? = if (j.has(k) && !j.isNull(k)) j.optBoolean(k) else null
    private fun d(k: String): Double? = if (j.has(k) && !j.isNull(k)) j.optDouble(k).takeIf { !it.isNaN() } else null
    private fun s(k: String): String? = if (j.has(k) && !j.isNull(k)) j.optString(k) else null

    val battery get() = d("battery")?.toInt()
    val charging get() = b("charging")
    val plugged get() = b("plugged")
    val range get() = d("range")
    val rangeUnit get() = s("rangeUnit") ?: "km"
    val chargeMinutes get() = d("chargeMinutes")?.toInt()
    val limitAC get() = d("limitAC")?.toInt()
    val limitDC get() = d("limitDC")?.toInt()
    val aux get() = d("aux")?.toInt()
    val locked get() = b("locked")
    val trunk get() = b("trunk")
    val hood get() = b("hood")
    val port get() = b("port")
    val precond get() = b("precond")
    val climate get() = b("climate")
    val defrost get() = b("defrost")
    val temp get() = d("temp")
    val wheel get() = b("wheel")
    val odometer get() = d("odometer")
    val odoUnit get() = s("odoUnit") ?: "km"
    val lat get() = d("lat")
    val lon get() = d("lon")
    val updated get() = d("updated")?.toLong()
    val on get() = b("on")
    val sched get() = j.optJSONObject("sched")
    val vin get() = s("vin")
    val trips get() = j.optJSONArray("trips")
    val service get() = j.optJSONObject("service")
    val report get() = j.optJSONObject("report")
    val speed get() = d("speed")
    val power get() = d("power")
    val plugType get() = s("plugType")
    val fullAC get() = d("fullAC")?.toInt()
    val model get() = s("model")
    val year get() = d("year")?.toInt()
    val error get() = s("error")

    fun door(k: String) = j.optJSONObject("doors")?.let { if (it.isNull(k)) null else it.optBoolean(k) }
    fun window(k: String) = j.optJSONObject("windows")?.let { if (it.isNull(k)) null else it.optBoolean(k) }
    val seats: List<String> get() = j.optJSONArray("seats")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
    val alerts: List<Alert> get() = j.optJSONArray("alerts")?.let { a ->
        (0 until a.length()).map { val o = a.getJSONObject(it); Alert(o.optString("kind"), o.optString("text"), o.optString("level")) }
    } ?: emptyList()

    companion object {
        val DOORS = listOf("front_left", "back_left", "front_right", "back_right")

        /** a copy of a with b's fields laid over it, one level deep for doors and windows */
        fun merge(a: JSONObject, b: JSONObject): JSONObject {
            val o = JSONObject(a.toString())
            for (k in b.keys()) o.put(k, b.get(k))
            return o
        }
    }
}

object CarParse {
    private val TIRES = linkedMapOf("FL" to "front left", "FR" to "front right", "RL" to "rear left", "RR" to "rear right")
    private val BULBS = listOf(
        Triple("headLamp", "leftLowLamp", "left low beam"), Triple("headLamp", "rightLowLamp", "right low beam"),
        Triple("headLamp", "leftHighLamp", "left high beam"), Triple("headLamp", "rightHighLamp", "right high beam"),
        Triple("headLamp", "leftBifuncLamp", "left headlight"), Triple("headLamp", "rightBifuncLamp", "right headlight"),
        Triple("stopLamp", "leftLamp", "left brake light"), Triple("stopLamp", "rightLamp", "right brake light"),
        Triple("turnSignalLamp", "leftFrontLamp", "front left signal"), Triple("turnSignalLamp", "rightFrontLamp", "front right signal"),
        Triple("turnSignalLamp", "leftRearLamp", "rear left signal"), Triple("turnSignalLamp", "rightRearLamp", "rear right signal"))
    private val SEAT_STATUS = mapOf(0 to "Off", 1 to "On", 2 to "Off", 3 to "Low Cool", 4 to "Medium Cool", 5 to "High Cool", 6 to "Low Heat", 7 to "Medium Heat", 8 to "High Heat")

    private fun path(o: JSONObject?, p: String): Any? {
        var cur: Any? = o
        for (k in p.split('.')) {
            cur = when (cur) {
                is JSONObject -> if (cur.isNull(k)) null else cur.opt(k)
                is JSONArray -> k.toIntOrNull()?.let { cur.opt(it) }
                else -> null
            }
        }
        return cur
    }

    /** a system's name as the report gives it ("Airbag System", "ADAS_DRV") made readable */
    fun pretty(s: String): String = s.replace('_', ' ')

    private fun num(x: Any?): Double? = when (x) { is Boolean -> null; is Number -> x.toDouble(); else -> null }
    private fun bool(x: Any?): Boolean? = when (x) { null -> null; is Boolean -> x; is Number -> x.toInt() != 0; else -> null }
    private fun truthy(x: Any?): Boolean = when (x) { null -> false; is Boolean -> x; is Number -> x.toDouble() != 0.0; is String -> x.isNotEmpty(); else -> true }

    /** Bluelink's "20261210140127" (UTC) as Unix seconds, as the camera's photos are stamped */
    fun utc(s: String?): Long? = try {
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s!!)!!.time / 1000
    } catch (e: Exception) { null }

    /** the time of the car's report, as Unix seconds. The cached report's time is the car's local clock and a
     *  forced one's is UTC, and neither says which: it's read as local time, and a time that lands in the
     *  future can only be UTC read as local, so it's read again as UTC. */
    fun reportTime(s: String?): Long? = try {
        fun at(tz: TimeZone) = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = tz }.parse(s!!)!!.time / 1000
        val local = at(TimeZone.getDefault())
        if (local > System.currentTimeMillis() / 1000 + 600) at(TimeZone.getTimeZone("UTC")) else local
    } catch (e: Exception) { null }

    /** the temperature as this car reports it: "OFF", a hex code ("0EH" = 21°) or degrees */
    fun temp(v: Any?): Double? {
        val s = v?.toString()?.trim()?.uppercase() ?: return null
        if (s == "OFF" || s.isEmpty()) return null
        if (s.endsWith("H")) return s.dropLast(1).toIntOrNull(16)?.let { 17 + (it - 6) / 2.0 }
        return s.toDoubleOrNull()
    }

    fun build(status: JSONObject, location: JSONObject?, service: JSONObject?, socList: JSONArray?, vehicle: Vehicle, old: JSONObject?, sched: JSONObject? = null, trips: JSONArray? = null, report: JSONObject? = null): JSONObject {
        val ev = status.optJSONObject("evStatus") ?: JSONObject()
        val d = JSONObject()
        d.put("ok", true)
        d.put("name", vehicle.name); d.put("model", vehicle.model); d.put("year", vehicle.year)
        d.put("vin", vehicle.vin ?: old?.optString("vin")?.ifEmpty { null } ?: JSONObject.NULL)
        d.put("battery", num(ev.opt("batteryStatus")))
        d.put("charging", bool(ev.opt("batteryCharge")))
        d.put("plugged", num(ev.opt("batteryPlugin"))?.let { it != 0.0 })
        d.put("range", num(path(ev, "drvDistance.0.rangeByFuel.evModeRange.value")) ?: num(path(ev, "drvDistance.0.rangeByFuel.totalAvailableRange.value")))
        d.put("rangeUnit", "km")
        d.put("chargeMinutes", num(path(ev, "remainTime2.atc.value")))
        if (socList != null) for (i in 0 until socList.length()) {
            val o = socList.optJSONObject(i) ?: continue
            val lv = o.optInt("level", 999)
            if (lv <= 100) d.put(if (o.optInt("plugType") == 1) "limitAC" else "limitDC", lv)
        } else if (old != null) { d.put("limitAC", old.opt("limitAC")); d.put("limitDC", old.opt("limitDC")) }
        d.put("aux", num(path(status, "battery.batSoc")))
        d.put("locked", bool(status.opt("doorLock")))
        val names = mapOf("front_left" to "frontLeft", "front_right" to "frontRight", "back_left" to "backLeft", "back_right" to "backRight")
        d.put("doors", JSONObject().apply { for ((k, r) in names) put(k, bool(path(status, "doorOpen.$r")) ?: JSONObject.NULL) })
        d.put("windows", JSONObject().apply { for ((k, r) in names) put(k, bool(path(status, "windowOpen.$r")) ?: JSONObject.NULL) })
        d.put("trunk", bool(status.opt("trunkOpen"))); d.put("hood", bool(status.opt("hoodOpen")))
        d.put("port", bool(ev.opt("chargePortDoorOpenStatus")))
        d.put("precond", bool(ev.opt("batteryPreconditiong")))
        d.put("climate", bool(status.opt("airCtrlOn"))); d.put("defrost", bool(status.opt("defrost")))
        d.put("temp", temp(path(status, "airTemp.value")))
        d.put("wheel", bool(status.opt("steerWheelHeat")))
        val si = status.optJSONObject("seatHeaterVentInfo")
        d.put("seats", JSONArray(listOf("drvSeatHeatState", "astSeatHeatState", "rlSeatHeatState", "rrSeatHeatState").map { SEAT_STATUS[si?.optInt(it, -1)] ?: JSONObject.NULL }))
        val odo = num(service?.opt("currentOdometer"))
        d.put("odometer", odo ?: old?.opt("odometer")); d.put("odoUnit", "km")
        val lat = num(path(location, "coord.lat")) ?: old?.let { num(it.opt("lat")) }
        val lon = num(path(location, "coord.lon")) ?: old?.let { num(it.opt("lon")) }
        d.put("lat", lat); d.put("lon", lon)
        d.put("updated", reportTime(status.optString("lastStatusDate")))
        d.put("fetched", System.currentTimeMillis() / 1000)
        val bp = ev.optJSONObject("batteryPower")
        d.put("power", listOf(ev.opt("realTimePower"), bp?.opt("batteryFstChrgPower"), bp?.opt("batteryStndChrgPower")).mapNotNull { num(it) }.firstOrNull { it != 0.0 })
        d.put("plugType", mapOf(1 to "DC", 2 to "portable", 3 to "AC")[num(ev.opt("batteryPlugin"))?.toInt()])
        d.put("fullDC", num(path(ev, "remainTime2.etc1.value"))?.takeIf { it != 0.0 })
        d.put("fullPortable", num(path(ev, "remainTime2.etc2.value"))?.takeIf { it != 0.0 })
        d.put("fullAC", num(path(ev, "remainTime2.etc3.value"))?.takeIf { it != 0.0 })
        d.put("health", num(ev.opt("batterySoh")))
        d.put("on", bool(status.opt("engine")))
        d.put("speed", num(path(location, "speed.value")) ?: 0.0)
        d.put("heading", num(location?.opt("head")))
        // the charge schedule: on, off-peak only (or off-peak first), and its window in minutes after midnight
        fun mins(o: JSONObject?): Int? {
            val t = o?.optString("time") ?: return null
            if (t.length != 4 || t == "0000") return null
            val h = t.take(2).toIntOrNull() ?: return null; val mm = t.drop(2).toIntOrNull() ?: return null
            return (h % 12 + if (o.optInt("timeSection") == 1) 12 else 0) * 60 + mm
        }
        d.put("sched", if (sched == null) old?.optJSONObject("sched") ?: JSONObject.NULL else JSONObject()
            .put("on", sched.optInt("reservFlag") == 1).put("onlyOffPeak", sched.optInt("offpeakPowerFlag") == 1)
            .put("start", mins(sched.optJSONObject("reservStartTime")) ?: JSONObject.NULL).put("end", mins(sched.optJSONObject("reservEndTime")) ?: JSONObject.NULL))
        // the last trips: energy in Wh, by where it went
        d.put("trips", if (trips == null) old?.optJSONArray("trips") ?: JSONArray() else JSONArray((0 until trips.length()).mapNotNull { i ->
            val t = trips.optJSONObject(i) ?: return@mapNotNull null
            JSONObject().put("at", t.optString("startdate")).put("km", num(t.opt("distance"))).put("sec", num(path(t, "duration.value")))
                .put("moveSec", num(path(t, "mileagetime.value"))).put("avg", num(path(t, "avgspeed.value"))).put("max", num(path(t, "maxspeed.value")))
                .put("used", num(t.opt("totalused"))).put("drive", num(t.opt("drivetrain"))).put("climate", num(t.opt("climate")))
                .put("acc", num(t.opt("accessories"))).put("care", num(t.opt("batterycare"))).put("regen", num(t.opt("regen")))
        }))
        // the service schedule: next due at an odometer reading or a date, whichever comes first
        d.put("service", if (service == null) old?.optJSONObject("service") ?: JSONObject.NULL else JSONObject()
            .put("nextOdo", num(service.opt("imatServiceOdometer"))).put("nextDate", service.optString("mtitServiceDate").ifEmpty { null })
            .put("lastOdo", num(service.opt("msopServiceOdometer"))).put("lastDate", service.optString("mtspServiceDate").ifEmpty { null })
            .put("everyKm", num(service.opt("serviceOdometerDuration"))).put("everyMonths", num(service.opt("serviceMonthsThreshold"))))
        d.put("report", report ?: JSONObject.NULL)
        d.put("alerts", alerts(status, d))
        return d
    }

    /** the monthly health report, kept small: each system's grade, last month's driving, the recalls */
    fun report(r: JSONObject?): JSONObject? {
        if (r == null || !r.has("reportId")) return null
        val systems = JSONArray()
        val groups = r.optJSONArray("systems") ?: JSONArray()
        for (i in 0 until groups.length()) {
            val g = groups.optJSONObject(i) ?: continue
            val subs = g.optJSONArray("subSystems") ?: continue
            for (k in 0 until subs.length()) {
                val x = subs.optJSONObject(k) ?: continue
                systems.put(JSONObject().put("group", g.optString("name")).put("name", x.optString("name").ifEmpty { x.optString("code") }).put("status", x.optString("status")))
            }
        }
        val di = r.optJSONObject("drivingInfo")
        val drive = if (di == null) JSONObject.NULL else JSONObject()
            .put("distance", num(di.opt("runDistance"))).put("starts", num(di.opt("startsCount"))).put("refuels", num(di.opt("refuelCount")))
            .put("runSec", num(di.opt("runTime"))).put("idleSec", num(di.opt("idleEngineTime")))
        val rc = r.optJSONArray("recallDetail") ?: JSONArray()
        val recalls = JSONArray((0 until rc.length()).map { i ->
            val o = rc.optJSONObject(i)
            listOf("recallTitle", "title", "recallName", "description", "recallDesc").firstNotNullOfOrNull { k -> o?.optString(k)?.takeIf { it.isNotEmpty() } } ?: (o?.toString()?.take(120) ?: rc.opt(i).toString())
        })
        return JSONObject().put("id", r.optLong("reportId")).put("date", r.optString("reportDate"))
            .put("odo", num(r.opt("odometer"))).put("systems", systems).put("drive", drive).put("recalls", recalls)
    }

    /** "20270417" or "2027-04-17" as Unix seconds (local midnight) */
    fun day(s: String?): Long? = try {
        SimpleDateFormat("yyyyMMdd", Locale.US).parse(s!!.replace("-", "").take(8))!!.time / 1000
    } catch (e: Exception) { null }

    fun alerts(s: JSONObject, d: JSONObject): JSONArray {
        val out = JSONArray()
        fun add(kind: String, text: String, level: String) = out.put(JSONObject().put("kind", kind).put("text", text).put("level", level))
        if (truthy(s.opt("smartKeyBatteryWarning"))) add("key", "Key fob battery low", "warn")
        val tp = s.optJSONObject("tirePressureLamp")
        val low = TIRES.filter { truthy(tp?.opt("tirePressureLamp${it.key}")) }.values
        if (low.isNotEmpty() || truthy(tp?.opt("tirePressureLampAll")))
            add("tire", "Low tire pressure" + (if (low.isNotEmpty()) " · " + low.joinToString(", ") else ""), "bad")
        if (truthy(s.opt("breakOilStatus"))) add("brake", "Check brake fluid", "bad")
        if (truthy(s.opt("washerFluidStatus"))) add("washer", "Washer fluid low", "warn")
        val lw = s.optJSONObject("lampWireStatus")
        for ((g, k, n) in BULBS) if (lw?.optJSONObject(g)?.opt(k) == true) add("bulb", "Bulb out · $n", "warn")
        val aux = num(d.opt("aux"))
        if (aux != null && aux < 50) add("aux", "12V battery low · ${Math.round(aux)}%", if (aux < 30) "bad" else "warn")
        val bat = num(d.opt("battery"))
        if (bat != null && bat <= 10 && d.optBoolean("charging") != true) add("battery", "Battery low · ${Math.round(bat)}%", "bad")
        // the service: due within 1,000 km or 30 days, or past due
        val sv = d.optJSONObject("service"); val odo = num(d.opt("odometer"))
        if (sv != null) {
            val km = num(sv.opt("nextOdo"))?.let { n -> odo?.let { n - it } }
            val days = day(sv.optString("nextDate").ifEmpty { null })?.let { (it - System.currentTimeMillis() / 1000) / 86400 }
            if ((km != null && km < 0) || (days != null && days < 0)) add("service", "Service overdue", "bad")
            else if ((km != null && km <= 1000) || (days != null && days <= 30))
                add("service", "Service due" + if (km != null && km <= 1000) " · in ${String.format(Locale.US, "%,d", Math.round(km))} km" else " · in $days days", "warn")
        }
        // the health report's flagged systems, and any recall
        val rp = d.optJSONObject("report")
        val sys = rp?.optJSONArray("systems")
        if (sys != null) for (i in 0 until sys.length()) {
            val x = sys.getJSONObject(i); val g = x.optString("status")
            if (g.isNotEmpty() && g != "G") add("health", "Check ${pretty(x.optString("name"))}", if (g == "R") "bad" else "warn")
        }
        val rc = rp?.optJSONArray("recalls")
        if (rc != null) for (i in 0 until rc.length()) add("recall", "Recall · ${rc.optString(i)}", "bad")
        return out
    }
}
