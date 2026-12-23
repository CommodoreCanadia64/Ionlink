package app.ioniq5.bluelink

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Tells the user's own Home Assistant what the car last reported (battery, range, plug, charging, lock), through a
 *  webhook that takes nothing else: the app holds no key to the home. Where the car is isn't sent. Off until set up. */
object HomeLink {
    private fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    fun address(c: Context) = prefs(c).getString("address", "")!!
    fun code(c: Context) = prefs(c).getString("code", "")!!
    fun on(c: Context) = address(c) != "" && code(c) != ""
    /** when Home Assistant last answered, and why the last try failed ("" when it didn't) */
    fun sentAt(c: Context) = prefs(c).getLong("sent", 0)
    fun error(c: Context) = prefs(c).getString("error", "")!!

    fun save(c: Context, address: String, code: String) = prefs(c).edit().clear().putString("address", address).putString("code", code).apply()
    fun off(c: Context) = prefs(c).edit().clear().apply()

    /** what was typed as an address: http:// and Home Assistant's port are filled in; null when it can't be used.
     *  Plain http only goes to the home network (or Tailscale); anywhere else needs https */
    fun tidy(typed: String): String? {
        val t = typed.trim().trimEnd('/')
        if (t.isEmpty()) return null
        val u = try { URI(if ("://" in t) t else "http://$t") } catch (e: Exception) { return null }
        val host = u.host ?: return null
        if (u.scheme != "http" && u.scheme != "https" || u.userInfo != null) return null
        if (u.scheme == "http" && !isHome(host)) return null
        return "${u.scheme}://$host" + if (u.port > 0) ":${u.port}" else if (u.scheme == "http") ":8123" else ""
    }

    private fun isHome(h: String): Boolean {
        val p = h.split(".").map { it.toIntOrNull() ?: -1 }
        if (p.size == 4 && p.all { it in 0..255 })
            return p[0] == 10 || p[0] == 192 && p[1] == 168 || p[0] == 172 && p[1] in 16..31 || p[0] == 100 && p[1] in 64..127
        return h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".ts.net") || "." !in h
    }

    /** the code as it's in Home Assistant: spaces and capitals don't matter */
    fun tidyCode(typed: String): String? = typed.trim().lowercase().replace(" ", "").takeIf { Regex("[a-z0-9-]{6,64}").matches(it) }

    /** what's sent; null while there's no real report to send. After a failed check (no signal where it's parked) it's the last known one: "updated" says how old */
    fun report(s: JSONObject): JSONObject? {
        val st = St(s)
        if (st.battery == null || s.optBoolean("test")) return null
        return JSONObject().put("battery", st.battery).put("range", st.range?.let { Math.round(it) } ?: JSONObject.NULL).put("plugged", st.plugged ?: JSONObject.NULL)
            .put("charging", st.charging ?: JSONObject.NULL).put("locked", st.locked ?: JSONObject.NULL).put("updated", st.updated ?: JSONObject.NULL)
            .apply { extras(st).forEach { (k, v) -> if (v != null) put(k, v) } }
    }

    /** the smaller things, each left out when the car doesn't say (it gives 255 for a battery health it doesn't know) */
    private fun extras(st: St): List<Pair<String, Any?>> {
        val names = mapOf("front_left" to "Driver door", "front_right" to "Passenger door", "back_left" to "Rear left door", "back_right" to "Rear right door")
        val open = names.filter { st.door(it.key) == true }.values + listOfNotNull("Hood".takeIf { st.hood == true }, "Trunk".takeIf { st.trunk == true }) +
            names.keys.count { st.window(it) == true }.let { if (it == 0) emptyList() else listOf(if (it == 1) "A window" else "$it windows") }
        val next = st.service?.optDouble("nextOdo")?.takeIf { !it.isNaN() }
        return listOf("minutes" to st.chargeMinutes?.takeIf { st.charging == true && it > 0 }, "limit" to st.limitAC, "power" to st.power?.takeIf { st.charging == true },
            "odometer" to st.odometer?.let { Math.round(it) }, "aux" to st.aux, "climate" to st.climate, "on" to st.on, "open" to org.json.JSONArray(open),
            "service" to st.odometer?.let { o -> next?.let { Math.round(it - o) } }, "health" to st.j.optInt("health").takeIf { it in 1..100 },
            "alerts" to org.json.JSONArray(st.alerts.map { it.text }))
    }

    /** sends it, waiting for the answer: never on the main thread. A failure is only noted; the next check sends again */
    fun send(c: Context, s: JSONObject?) {
        if (!on(c)) return
        val body = s?.let { report(it) } ?: return
        val why = try {
            val h = URL("${address(c)}/api/webhook/ionlink-${code(c)}").openConnection() as HttpURLConnection
            try {
                h.requestMethod = "POST"; h.connectTimeout = 6000; h.readTimeout = 6000; h.doOutput = true; h.instanceFollowRedirects = false
                h.setRequestProperty("Content-Type", "application/json")
                h.outputStream.use { it.write(body.toString().toByteArray()) }
                if (h.responseCode == 200) "" else "It answered with error ${h.responseCode}."
            } finally { h.disconnect() }
        } catch (e: Exception) { "No answer from it. Is this device on your home Wi-Fi?" }
        prefs(c).edit().putString("error", why).apply { if (why == "") putLong("sent", Repo.now) }.apply()
    }
}
