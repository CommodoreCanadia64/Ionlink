package app.ioniq5.bluelink

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.widget.RemoteViews
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.sqrt

/** the car on the home screen: the same picture as the app, still, with the charge and range under it; a tap opens the app */
class CarWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Repo.init(ctx)
        for (id in ids) render(ctx, mgr, id)
        schedule(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, o: Bundle) {
        Repo.init(ctx); render(ctx, mgr, id)
    }

    override fun onEnabled(ctx: Context) = schedule(ctx)

    // the background check keeps running without the widget: it sends the notifications

    companion object {
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("poll", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<PollWorker>(30, TimeUnit.MINUTES)
                    .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build())
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            for (id in mgr.getAppWidgetIds(ComponentName(ctx, CarWidget::class.java))) render(ctx, mgr, id)
        }

        fun render(ctx: Context, mgr: AppWidgetManager, id: Int) {
            try { draw(ctx, mgr, id) } catch (e: Throwable) {
                // never leave the widget blank: a plain tile that still opens the app
                val rv = RemoteViews(ctx.packageName, R.layout.widget)
                rv.setTextViewText(R.id.fallback, "Ionlink\n\n${e.javaClass.simpleName}: ${e.message ?: ""}".take(300))
                rv.setViewVisibility(R.id.fallback, android.view.View.VISIBLE)
                rv.setOnClickPendingIntent(R.id.root, open(ctx))
                try { mgr.updateAppWidget(id, rv) } catch (e2: Throwable) { }
            }
        }

        private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun draw(ctx: Context, mgr: AppWidgetManager, id: Int) {
            val o = mgr.getAppWidgetOptions(id)
            val wdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250).coerceAtLeast(120).toFloat()
            val hdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 420).coerceAtLeast(160).toFloat()
            val d0 = ctx.resources.displayMetrics.density
            // keep the picture small (~2 MB): a widget's picture travels to the launcher in one binder
            // message, and some launchers silently drop a bigger one, leaving the widget invisible
            val d = min(d0, sqrt(520_000f / (wdp * hdp)))
            val bmp = Bitmap.createBitmap((wdp * d).toInt(), (hdp * d).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp); c.scale(d, d)
            val g = G(c)
            val m = Model(Repo.stReal, Repo.act, Repo.face, Repo.now, false)
            g.rect(0f, 0f, wdp, hdp, radius = 24f, fill = rgb(0x000000))
            val st = m.st
            g.text((st?.model ?: "Ioniq 5").uppercase(), wdp / 2, 16f, 13f, C.TXT, 300, 0.2f)
            val f = Frame(wdp - 16, hdp - 62, m.driving)
            g.translate(8f, 30f) { CarPainter.draw(g, m, f, Repo.images, 0f, false) }
            val line = if (!m.ready) (if (Repo.session.signedIn) "connecting…" else "open the app to sign in")
                else listOfNotNull("${st!!.battery}%", "${Math.round(st.range ?: 0.0)} ${st.rangeUnit}",
                    if (m.charging) "charging" else if (st.locked == true) "locked" else if (st.locked == false) "unlocked" else null,
                    m.ago.ifEmpty { null }).joinToString(" · ")
            g.circle(wdp / 2 - line.length * 3.1f - 8, hdp - 16, 3.5f, fill = if (m.ready) m.batColor else C.DIM)
            g.text(line, wdp / 2 + 4, hdp - 16, 12f, C.TXT)
            val rv = RemoteViews(ctx.packageName, R.layout.widget)
            rv.setImageViewBitmap(R.id.car, bmp)
            rv.setViewVisibility(R.id.fallback, android.view.View.GONE)
            rv.setOnClickPendingIntent(R.id.root, open(ctx))
            mgr.updateAppWidget(id, rv)
        }
    }
}

/** Bluelink's last known state every 30 minutes, for the widget and the notifications (doesn't wake the car) */
class PollWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        Repo.init(applicationContext)
        Repo.pollBlocking()
        CarWidget.updateAll(applicationContext)
        try { Updater.notifyIfNew(applicationContext) } catch (e: Exception) { }
        return Result.success()
    }
}

/** the Lock button on "Car left unlocked": Android asks for the phone's own unlock first, then this hands it to a worker */
class LockReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Notifier.locking(ctx, "running")
        WorkManager.getInstance(ctx).enqueueUniqueWork("lock", androidx.work.ExistingWorkPolicy.KEEP,
            androidx.work.OneTimeWorkRequestBuilder<LockWorker>().setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
    }
}

class LockWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        Repo.init(applicationContext)
        if (Repo.session.signedIn) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Repo.lockBlocking { Notifier.locking(applicationContext, it) } }
        else Notifier.locking(applicationContext, "failed")
        return Result.success()
    }
}
