package app.redrive.smart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.os.BatteryManager
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.redrive.storage.Backends
import app.redrive.storage.Entry
import app.redrive.storage.SecureStore
import app.redrive.storage.githubBackend
import app.redrive.sync.CameraQueue
import app.redrive.telegram.Telegram
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Keeps smart search current. Each run: pull index changes from GitHub, reconcile with what the
 * stores hold, embed new photos (from their small thumbnails), name places, push changes back,
 * and trim local caches to 90 days.
 */
class SmartWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        private const val TAG = "SmartWorker"
        const val KEEP_MS = 90L * 24 * 60 * 60 * 1000
        /** A quick run (after uploads, at app start) handles this many new photos; the rest waits for the nightly run. */
        private const val QUICK_LIMIT = 60
        private const val FULL = "full"

        /** Run soon. Chained so a run during a run isn't lost. [full] = no limit (nightly / "Index now"). */
        fun kick(ctx: Context, full: Boolean = false) {
            val req = OneTimeWorkRequestBuilder<SmartWorker>()
                .setInputData(androidx.work.workDataOf(FULL to full))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("smart", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }

        /** One-time model download (only after the user agreed). Wi-Fi only unless they allowed mobile data. */
        fun fetchModel(ctx: Context) {
            val any = SmartPrefs.anyNetwork(SecureStore(ctx))
            val req = OneTimeWorkRequestBuilder<ModelWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(if (any) NetworkType.CONNECTED else NetworkType.UNMETERED)
                        .setRequiresStorageNotLow(true).build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("smart_model", ExistingWorkPolicy.REPLACE, req)
        }

        /**
         * The full run every night at the chosen time (default 02:00), optionally only while charging:
         * backlog of photos, GitHub sync, and trimming caches.
         * [replace] = the user changed the time, so drop the old schedule.
         */
        fun schedule(ctx: Context, replace: Boolean = false) {
            val s = SecureStore(ctx)
            val now = java.util.Calendar.getInstance()
            val next = (now.clone() as java.util.Calendar).apply {
                set(java.util.Calendar.HOUR_OF_DAY, SmartPrefs.hour(s)); set(java.util.Calendar.MINUTE, SmartPrefs.minute(s))
                set(java.util.Calendar.SECOND, 0)
                if (!after(now)) add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            val req = PeriodicWorkRequestBuilder<SmartWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(next.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
                .setInputData(androidx.work.workDataOf(FULL to true))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true)
                        .setRequiresCharging(SmartPrefs.chargingOnly(s)).build()
                )
                .build()
            val wm = WorkManager.getInstance(ctx)
            wm.cancelUniqueWork("smart_periodic") // replaced by the nightly schedule
            wm.enqueueUniquePeriodicWork(
                "smart_nightly",
                if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = CameraQueue.foregroundInfo(applicationContext, "Understanding your photos for smart search")

    private fun charging(): Boolean =
        applicationContext.getSystemService(BatteryManager::class.java)?.isCharging == true

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = SecureStore(ctx)
        val router = Backends.build(ctx, store) ?: return Result.success()
        val index = SmartIndex(ctx)
        val model = SmartModel.id(ctx)
        val sync = store.githubBackend()?.let { ShardSync(it, index, model, SmartModel.dim(ctx)) }
        try {
            // 1. Another phone (or a reinstall) may have done the work already.
            sync?.let { runCatching { it.pull(KEEP_MS) }.onFailure { e -> Log.w(TAG, "pull failed", e) } }

            // 2. What exists now.
            index.reconcile(router.tree())

            // 3. Understand new photos.
            if (!SmartModel.ready(ctx)) {
                // Downloads only once the user said yes in the app's popup.
                if (SmartPrefs.consented(store)) fetchModel(ctx)
            } else {
                val limit = if (inputData.getBoolean(FULL, false) || charging()) Int.MAX_VALUE else QUICK_LIMIT
                var done = 0
                while (done < limit && !isStopped) {
                    val batch = index.pending(minOf(16, limit - done), model)
                    if (batch.isEmpty()) break
                    if (done == 0 && batch.size >= 16) runCatching { setForeground(getForegroundInfo()) }
                    for (row in batch) {
                        val jpeg = runCatching { imageBytes(router, row.entry()) }.getOrNull()
                        val vec = jpeg?.let { runCatching { SmartModel.embedImage(ctx, it) }.onFailure { e -> Log.w(TAG, "embed ${row.name}", e) }.getOrNull() }
                        // Empty vector = can't be understood (e.g. video without thumbnail); don't retry forever.
                        index.setVector(row.key, vec?.let(SmartIndex::quantize), model)
                        done++
                    }
                }
                SmartModel.release()
            }

            // 4. Place names for photos with a location.
            nameplaces(index)

            // 5. Share with other phones.
            sync?.push()

            // 6. Stay light: 90 days of index locally (older months live on GitHub), and old caches go.
            if (sync != null) index.evict(KEEP_MS)
            trimCaches()
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "smart index run failed", e)
            return Result.retry()
        } finally {
            SmartModel.release()
        }
    }

    /** A small JPEG for the model: Telegram's thumbnail when there is one, else a downscaled copy. */
    private suspend fun imageBytes(router: app.redrive.storage.Router, e: Entry): ByteArray? {
        e.thumb?.let { id ->
            val f = Telegram.callRetry(TdApi.DownloadFile(id, 1, 0, 0, true))
            return withContext(Dispatchers.IO) { File(f.local.path).readBytes() }
        }
        val ext = e.name.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif") || e.size > 25L * 1024 * 1024) return null
        val tmp = File(applicationContext.cacheDir, "smart/${System.nanoTime()}_${e.name}").apply { parentFile?.mkdirs() }
        return try {
            router.download(e, tmp)
            withContext(Dispatchers.IO) { downscale(tmp) }
        } finally {
            tmp.delete()
        }
    }

    private fun downscale(f: File): ByteArray? {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, b)
        var s = 1
        while (maxOf(b.outWidth, b.outHeight) / (s * 2) >= 512) s *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    /** "19.08,72.83" -> "Juhu, Mumbai, Maharashtra, India". Cached per ~1 km cell. */
    @Suppress("DEPRECATION")
    private suspend fun nameplaces(index: SmartIndex) = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext
        val geocoder = Geocoder(applicationContext, Locale.ENGLISH)
        for (row in index.needingPlace(200)) {
            val lat = row.lat ?: continue
            val lon = row.lon ?: continue
            val cell = "%.2f,%.2f".format(Locale.US, lat, lon)
            val place = index.cachedPlace(cell) ?: runCatching {
                geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()?.let { a ->
                    listOf(a.subLocality, a.locality, a.subAdminArea, a.adminArea, a.countryName)
                        .filter { !it.isNullOrBlank() }.distinct().joinToString(", ")
                }
            }.getOrNull()?.also { index.cachePlace(cell, it) } ?: continue
            index.setPlace(row.key, place)
        }
    }

    private suspend fun trimCaches() {
        // Telegram's own file cache (thumbnails, opened files) not used in 90 days.
        runCatching {
            Telegram.callRetry(
                TdApi.OptimizeStorage(10L shl 30, (KEEP_MS / 1000).toInt(), Int.MAX_VALUE, 24 * 60 * 60, null, null, null, false, 0)
            )
        }
        withContext(Dispatchers.IO) {
            val old = System.currentTimeMillis() - KEEP_MS
            File(applicationContext.cacheDir, "open").walkBottomUp().forEach { if (it.isFile && it.lastModified() < old) it.delete() }
        }
    }
}

class ModelWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = CameraQueue.foregroundInfo(applicationContext, "Downloading smart search (one time, Wi‑Fi)")

    override suspend fun doWork(): Result = try {
        runCatching { setForeground(getForegroundInfo()) }
        SmartModel.fetch(applicationContext)
        SmartWorker.kick(applicationContext, full = true)
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ModelWorker", "download failed", e)
        Result.retry()
    }
}
