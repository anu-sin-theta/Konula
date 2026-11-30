package app.redrive.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.ForegroundInfo
import app.redrive.MainActivity
import app.redrive.smart.SmartModel
import app.redrive.telegram.Telegram
import app.redrive.ui.formatSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/**
 * One live notification for everything reDrive is doing in the background, e.g.
 * "Uploading 2/20 · Understanding 3/40" with "80 MB of 700 MB" and a progress bar. It updates at
 * most once a second, and every worker uses it as its foreground notification, so there is never
 * more than one.
 */
object ActivityNotifier {
    const val ID = 7
    private const val CHANNEL = "activity"

    /** Everything in flight right now, summed across batches. */
    data class Status(
        val upDone: Int, val upTotal: Int, val bytesDone: Long, val bytesTotal: Long,
        val thinkDone: Int, val thinkTotal: Int,
        val modelDone: Long, val modelTotal: Long,
    ) {
        val uploading get() = upTotal > 0
        val understanding get() = thinkTotal > 0
        val downloading get() = modelTotal > 0
        val active get() = uploading || understanding || downloading

        /** The one fraction the bar/ring shows: uploads first, then understanding, then the model download. */
        val fraction: Float get() = when {
            uploading -> bytesDone.toFloat() / bytesTotal.coerceAtLeast(1)
            understanding -> thinkDone.toFloat() / thinkTotal
            downloading -> modelDone.toFloat() / modelTotal
            else -> 0f
        }.coerceIn(0f, 1f)

        val title: String get() = listOfNotNull(
            if (uploading) "Uploading ${(upDone + 1).coerceAtMost(upTotal)}/$upTotal" else null,
            if (understanding) "Understanding ${thinkDone}/$thinkTotal" else null,
            if (downloading) "Smart search model ${(modelDone * 100 / modelTotal)}%" else null,
        ).joinToString(" · ").ifEmpty { "reDrive is working" }

        val text: String get() = when {
            uploading -> "${formatSize(bytesDone)} of ${formatSize(bytesTotal)}" + if (understanding) " · making photos searchable" else ""
            understanding -> "Making your photos searchable, on this phone"
            downloading -> "${formatSize(modelDone)} of ${formatSize(modelTotal)} · one-time download"
            else -> "Getting ready…"
        }
    }

    fun status(): Status {
        val batches = UploadProgress.batches.value.values
        val up = batches.filter { it.kind == UploadProgress.Kind.Upload }
        val think = batches.filter { it.kind == UploadProgress.Kind.Understand }
        val bytesTotal = up.sumOf { it.totalBytes }
        val inFlight = Telegram.transfers.value.values.filter { it.upload }.sumOf { it.done }
        val model = SmartModel.download.value
        return Status(
            up.sumOf { it.done }, up.sumOf { it.total }, (up.sumOf { it.doneBytes } + inFlight).coerceAtMost(bytesTotal), bytesTotal,
            think.sumOf { it.done }, think.sumOf { it.total },
            model?.done ?: 0, model?.total ?: 0,
        )
    }

    private fun channel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Uploads & smart search", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Live progress while reDrive uploads files and makes photos searchable"
                setShowBadge(false)
            })
    }

    fun build(ctx: Context, s: Status = status()): Notification {
        channel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pct = (s.fraction * 100).toInt()
        return Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(if (s.uploading) android.R.drawable.stat_sys_upload else android.R.drawable.ic_popup_sync)
            .setContentTitle(s.title)
            .setContentText(s.text)
            .setSubText(if (s.active) "$pct%" else null)
            .setProgress(100, pct, !s.active)
            .setColor(0xFF1B6EF3.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .build()
    }

    fun foregroundInfo(ctx: Context): ForegroundInfo {
        val n = build(ctx)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(ID, n)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null

    /** Starts mirroring progress into the notification (idempotent; safe from workers and the app). */
    @Synchronized
    fun start(ctx: Context) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java)
        job = scope.launch {
            combine(UploadProgress.batches, Telegram.transfers, SmartModel.download) { _, _, _ -> status() }
                .conflate()
                .collect { s ->
                    // Without the notification permission this is silently a no-op.
                    runCatching { if (s.active) nm.notify(ID, build(app, s)) else nm.cancel(ID) }
                    delay(1000)
                }
        }
    }
}
