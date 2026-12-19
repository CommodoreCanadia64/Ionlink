package app.ioniq5.bluelink

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Updates from the GitHub releases: the newest release's version, notes and APK. The app shows an Update pill
 *  when there's a newer one, the background check sends one notification per new version, and Update downloads
 *  the APK and hands it to Android's installer. Android installs it only if it's signed with the same key. */
object Updater {
    const val REPO = "CommodoreCanadia64/Ionlink"
    private const val CH = "updates"

    class Release(val version: String, val url: String, val notes: String, val page: String)

    // the download, for the update panel: -1 idle, 0..100 downloading, 101 handed to the installer
    @Volatile var progress = -1
    @Volatile var error = ""
    var onChange: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private fun changed() = main.post { onChange?.invoke() }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)

    fun current(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"

    /** a > b, by numbers: 1.10 > 1.9, 1.4 > 1.3.2 */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return d > 0
        }
        return false
    }

    /** the newest release seen, if it's newer than this app */
    fun available(ctx: Context): Release? {
        val o = prefs(ctx).getString("latest", null)?.let { JSONObject(it) } ?: return null
        val r = Release(o.getString("v"), o.getString("url"), o.optString("notes"), o.optString("page"))
        return if (newer(r.version, current(ctx))) r else null
    }

    /** asks GitHub for the latest release, at most once per maxAge (blocking: call it off the main thread) */
    fun check(ctx: Context, maxAgeMs: Long = 6 * 3600_000L): Release? {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        if (now - p.getLong("checked", 0) < maxAgeMs) return available(ctx)
        try {
            val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "Ionlink")
            c.connectTimeout = 15000; c.readTimeout = 15000
            if (c.responseCode == 200) {
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val assets = j.optJSONArray("assets")
                var url = ""
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break }
                }
                if (url != "") p.edit().putString("latest", JSONObject().put("v", j.optString("tag_name").trimStart('v', 'V'))
                    .put("url", url).put("notes", j.optString("body")).put("page", j.optString("html_url")).toString()).apply()
            }
            c.disconnect()
            p.edit().putLong("checked", now).apply()
        } catch (e: Exception) { }   // offline: try again next time
        return available(ctx)
    }

    /** from the background check: one notification per new version */
    fun notifyIfNew(ctx: Context) {
        val r = check(ctx, 12 * 3600_000L) ?: return
        val p = prefs(ctx)
        if (p.getString("notified", "") == r.version) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "A new version of Ionlink" })
        val pi = PendingIntent.getActivity(ctx, CH.hashCode(), Notifier.open(ctx, "update"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(ctx, CH).setSmallIcon(R.drawable.ic_stat_car)
            .setContentTitle("Ionlink ${r.version} is out").setContentText("Tap to update.")
            .setContentIntent(pi).setAutoCancel(true).build()
        try { nm.notify(CH.hashCode(), n); p.edit().putString("notified", r.version).apply() } catch (e: SecurityException) { }
    }

    /** the release notes as plain text */
    fun plain(notes: String) = notes.replace("\r", "").replace("**", "").replace("__", "")
        .lines().joinToString("\n") { it.replaceFirst(Regex("^\\s*[-*] "), "• ").replaceFirst(Regex("^#+\\s*"), "") }.trim()

    /** downloads the APK and asks Android to install it; first sends the user to allow installs from Ionlink */
    fun install(a: Activity, r: Release) {
        if (progress in 0..100) return
        error = ""
        if (!a.packageManager.canRequestPackageInstalls()) {
            error = "Allow Ionlink to install apps, then come back and tap Update again."
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            changed(); return
        }
        val ctx = a.applicationContext
        progress = 0; changed()
        Repo.scope.launch {
            try {
                val f = File(ctx.cacheDir, "update.apk")
                val c = URL(r.url).openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", "Ionlink"); c.connectTimeout = 15000; c.readTimeout = 30000
                if (c.responseCode != 200) throw Exception("Download failed (${c.responseCode})")
                val total = c.contentLengthLong
                c.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var last = -1
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) { val pc = (done * 100 / total).toInt(); if (pc != last) { last = pc; progress = pc; changed() } }
                    }
                } }
                c.disconnect()
                val pi = ctx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(ctx.packageName) }
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("ionlink.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                    val done = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, UpdateReceiver::class.java).setPackage(ctx.packageName),
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    s.commit(done.intentSender)
                }
                progress = 101
            } catch (e: Exception) {
                progress = -1; error = e.message ?: "The update failed"
            }
            changed()
        }
    }

    fun failed(msg: String) { progress = -1; error = msg; changed() }
}

/** Android's answer to the install: ask the user to confirm, or say why it failed */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> { }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.failed("")
            else -> Updater.failed(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.let { "Install failed: $it" } ?: "Install failed ($st)")
        }
    }
}
