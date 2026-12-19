package app.ioniq5.bluelink

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/** The notifications, from the background check: the car left unlocked or open once it's been parked a while,
 *  each new alert, and charging that stops or finishes. Each is sent once and sent again only after it has
 *  cleared; a tap opens the app (behind the fingerprint) at the right place, or locks the car. */
object Notifier {
    private const val CH = "car"
    private const val SETTLE = 600   // seconds parked before "left unlocked" and "left open" count

    private fun channel(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "The car", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Left unlocked or open, alerts, charging" })
        return nm
    }

    /** an intent into the app that does something once it's unlocked: lock, map, alert, battery */
    fun open(ctx: Context, what: String): Intent = Intent(ctx, MainActivity::class.java).apply {
        action = "app.ioniq5.bluelink.DO.$what"; putExtra("do", what); flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
    }

    private fun send(ctx: Context, key: String, title: String, text: String, what: String) {
        val nm = channel(ctx)
        val pi = PendingIntent.getActivity(ctx, key.hashCode(), open(ctx, what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(ctx, CH).setSmallIcon(R.drawable.ic_stat_car).setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build()
        try { nm.notify(key.hashCode(), n) } catch (e: SecurityException) { }   // notifications not allowed
    }

    private fun cancel(ctx: Context, key: String) = channel(ctx).cancel(key.hashCode())

    fun check(ctx: Context, s: JSONObject) {
        if (!s.optBoolean("ok")) return
        val p = ctx.getSharedPreferences("notified", Context.MODE_PRIVATE)
        val sent = p.getStringSet("keys", emptySet())!!.toMutableSet()
        val now = System.currentTimeMillis() / 1000
        val updated = s.optLong("updated")
        val parked = s.optBoolean("on") != true
        val settled = parked && updated > 0 && now - updated > SETTLE
        // what should be showing now: key → title, text, where a tap goes
        val want = LinkedHashMap<String, Triple<String, String, String>>()
        if (settled && s.opt("locked") == false) want["unlocked"] = Triple("Car left unlocked", "Tap to lock it.", "lock")
        if (settled) {
            val open = mutableListOf<String>()
            val names = mapOf("front_left" to "driver's door", "front_right" to "passenger door", "back_left" to "rear left door", "back_right" to "rear right door")
            val d = s.optJSONObject("doors"); val w = s.optJSONObject("windows")
            for ((k, n) in names) if (d?.optBoolean(k) == true) open += n
            if (s.optBoolean("hood")) open += "hood"
            if (s.optBoolean("trunk")) open += "trunk"
            val wn = names.keys.count { w?.optBoolean(it) == true }
            if (wn > 0) open += if (wn == 1) "a window" else "$wn windows"
            if (open.isNotEmpty()) want["open:" + open.joinToString(",")] = Triple("Car left open", open.joinToString(", ").replaceFirstChar { it.uppercase() } + " open.", "car")
        }
        val alerts = s.optJSONArray("alerts")
        if (alerts != null) for (i in 0 until alerts.length()) {
            val a = alerts.getJSONObject(i); val kind = a.optString("kind"); val text = a.optString("text")
            // a level that changes (fuel, 12V, km to service) is one alert, not a new one each time
            val key = "alert:" + if (kind in setOf("fuel", "battery", "aux", "service")) kind else "$kind:$text"
            want[key] = Triple(text, Model.ALERTHELP[kind] ?: "", "alert:$i")
        }
        for ((k, v) in want) if (k !in sent) send(ctx, k, v.first, v.second, v.third)
        // cleared: forget it (so it's sent again if it comes back) and take its notification down
        for (k in sent) if (k !in want) cancel(ctx, k)

        // charging: the moment it stops, finished or not
        val was = p.getBoolean("charging", false); val isCh = s.optBoolean("charging")
        if (was && !isCh) {
            val b = s.optInt("battery", -1); val lim = s.optInt("limitAC", 100)
            if (b >= lim - 1) send(ctx, "charged", "Charged to $b%", "Charging finished at your ${lim}% limit.", "battery")
            else send(ctx, "charged", "Charging stopped at $b%", if (s.optBoolean("plugged")) "Still plugged in, short of your ${lim}% limit." else "Unplugged at $b%.", "battery")
        }
        p.edit().putStringSet("keys", want.keys.toSet()).putBoolean("charging", isCh).apply()
    }
}
