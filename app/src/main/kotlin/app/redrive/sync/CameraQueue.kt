package app.redrive.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.redrive.storage.Backends
import app.redrive.storage.SecureStore
import app.redrive.widget.ReCameraWidget
import kotlinx.coroutines.CancellationException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Konula Camera's outbox. Shots are written to app-private storage first (so nothing is lost offline),
 * then a network-constrained job sends them the moment any connection is available.
 */
object CameraQueue {
    private const val WORK = "recamera_queue"

    fun dir(ctx: Context) = File(ctx.filesDir, "queue").apply { mkdirs() }

    fun newFile(ctx: Context, video: Boolean): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return File(dir(ctx), if (video) "VID_$stamp.mp4" else "IMG_$stamp.jpg")
    }

    /** Finished shots waiting to upload (a cancelled capture leaves an empty file, which is ignored). */
    fun pending(ctx: Context): List<File> =
        dir(ctx).listFiles()?.filter { it.isFile && it.length() > 0 }?.sortedBy { it.name }.orEmpty()

    fun remotePath(f: File): String =
        "reCamera/${SimpleDateFormat("yyyy-MM", Locale.US).format(Date(f.lastModified()))}/${f.name}"

    /** Any network, not just Wi-Fi: the point of Konula Camera is that shots land in the drive right away. */
    fun enqueue(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<QueueWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // APPEND_OR_REPLACE: a shot taken while an upload runs gets its own pass afterwards.
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    fun foregroundInfo(ctx: Context, @Suppress("UNUSED_PARAMETER") text: String): ForegroundInfo = ActivityNotifier.foregroundInfo(ctx)

    @Suppress("unused")
    private fun legacyForegroundInfo(ctx: Context, text: String): ForegroundInfo {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sync", "Backup", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(ctx, "sync")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Konula Camera")
            .setContentText(text)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(2, n)
    }
}

class QueueWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo =
        CameraQueue.foregroundInfo(applicationContext, "Sending photos to your drive")

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val files = CameraQueue.pending(ctx)
        if (files.isEmpty()) { ReCameraWidget.update(ctx); return Result.success() }
        ActivityNotifier.start(ctx)
        runCatching { setForeground(CameraQueue.foregroundInfo(ctx, "Sending ${files.size} to your drive")) }
        // Not connected to any store yet (or Telegram still logging in): keep the files and try again later.
        val backend = Backends.build(ctx, SecureStore(ctx)) ?: return Result.retry()
        var failed = false
        UploadProgress.track("Konula Camera", files.size, files.sumOf { it.length() }) { batch ->
            for (f in files) {
                val size = f.length()
                try {
                    backend.upload(CameraQueue.remotePath(f), f)
                    f.delete()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    break
                } finally {
                    UploadProgress.fileDone(batch, size)
                    ReCameraWidget.update(ctx)
                }
            }
        }
        app.redrive.smart.SmartWorker.kick(ctx)
        return if (failed) Result.retry() else Result.success()
    }
}
