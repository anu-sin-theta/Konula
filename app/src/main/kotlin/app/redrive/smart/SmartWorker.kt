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
                // No network constraint: text and faces are read from originals on the phone. Syncing steps
                // simply wait for the next run when offline.
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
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
                    Constraints.Builder().setRequiresBatteryNotLow(true)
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

    override suspend fun getForegroundInfo(): ForegroundInfo = app.redrive.sync.ActivityNotifier.foregroundInfo(applicationContext)

    private fun charging(): Boolean =
        applicationContext.getSystemService(BatteryManager::class.java)?.isCharging == true

    /**
     * Smart-search progress for the pill and notification. The number done only goes up (it is kept across
     * runs); the total is "done + what is left", so new photos raise it but the counter never jumps back.
     */
    private class Backlog(private val index: SmartIndex, private val model: String, private val faceModel: String, private val facesOn: Boolean) {
        private var done = index.meta("bk_done")?.toIntOrNull() ?: 0
        private var left = 0
        private var sinceSync = 0

        private fun remaining() = index.pendingCount(model) + index.deepPendingCount() + (if (facesOn) index.facePendingCount(faceModel) else 0)

        fun sync() {
            left = remaining()
            if (left == 0) { done = 0; index.setMeta("bk_done", null); app.redrive.sync.UploadProgress.understand(0, 0) }
            else { index.setMeta("bk_done", done.toString()); app.redrive.sync.UploadProgress.understand(done, done + left) }
            sinceSync = 0
        }

        /** One item finished (its state changed, so it really left the backlog). */
        fun tick() {
            done++; left = (left - 1).coerceAtLeast(0)
            if (++sinceSync >= 10 || left == 0) sync()
            else app.redrive.sync.UploadProgress.understand(done, done + left)
        }

        fun finish() { sync(); app.redrive.sync.UploadProgress.understand(0, 0) }
    }

    private fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = SecureStore(ctx)
        // Offline (or in Doze) there are no stores to talk to; local reading of text and faces still goes ahead.
        val router = if (online(ctx)) Backends.build(ctx, store) else null
        val index = SmartIndex(ctx)
        val model = SmartModel.stamp(ctx)
        val sync = if (router != null) store.githubBackend()?.let { ShardSync(it, index, model, SmartModel.dim(ctx), store, ModelRegistry.face(ctx).id) } else null
        val faceSpec = ModelRegistry.face(ctx)
        // A different face model means old fingerprints are meaningless: start faces over (names carry across).
        if (FaceModel.ready(ctx) && index.ensureFaceModel(faceSpec.id)) Log.i(TAG, "face model changed to ${faceSpec.id}: re-scanning faces")
        val bk = Backlog(index, model, faceSpec.id, FaceModel.ready(ctx))
        app.redrive.sync.ActivityNotifier.start(ctx)
        try {
            val full = inputData.getBoolean(FULL, false) || charging()
            if (router != null) {
                // 1. Another phone (or a reinstall) may have done the work already.
                sync?.let { runCatching { it.pull(KEEP_MS) }.onFailure { e -> Log.w(TAG, "pull failed", e) } }

                // 2. What exists now.
                index.reconcile(router.tree())

                // 3. Understand new photos.
                if (!SmartModel.ready(ctx)) {
                    // Downloads only once the user said yes in the app's popup.
                    if (SmartPrefs.consented(store)) fetchModel(ctx)
                } else {
                    val limit = if (full) Int.MAX_VALUE else QUICK_LIMIT
                    var done = 0
                    bk.sync()
                    while (done < limit && !isStopped) {
                        val batch = index.pending(minOf(16, limit - done), model)
                        if (batch.isEmpty()) break
                        if (done == 0 && batch.size >= 16) runCatching { setForeground(getForegroundInfo()) }
                        for (row in batch) {
                            val jpeg = runCatching { imageBytes(router, row.entry()) }.getOrNull()
                            val vec = jpeg?.let { runCatching { SmartModel.embedImage(ctx, it) }.onFailure { e -> Log.w(TAG, "embed ${row.name}", e) }.getOrNull() }
                            // Empty vector = can't be understood (e.g. video without thumbnail); don't retry forever.
                            index.setVector(row.key, vec?.let(SmartIndex::quantize), model)
                            bk.tick()
                            done++
                        }
                    }
                    SmartModel.release()
                }
            }

            // 3b. Read text and find faces: from originals on the phone (no network needed); downloads only
            //     when online in a full run. Documents get their text read and embedded.
            deepPass(ctx, router, index, model, full = full, bk = bk)

            if (router != null) {
                // 4. Place names for photos with a location.
                nameplaces(index)

                // 5. Share with other phones.
                sync?.push()

                // 6. Stay light: 90 days of index locally (older months live on GitHub), and old caches go.
                if (sync != null) index.evict(KEEP_MS)
                trimCaches()
            }
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "smart index run failed", e)
            return Result.retry()
        } finally {
            bk.finish()
            SmartModel.release()
        }
    }

    private suspend fun deepPass(ctx: Context, router: app.redrive.storage.Router?, index: SmartIndex, model: String, full: Boolean, bk: Backlog) {
        // The face model is small (14 MB): fetch it alongside smart search if it's missing.
        val faceSpec = ModelRegistry.face(ctx)
        if (!FaceModel.ready(ctx)) runCatching { ModelFiles.fetch(ctx, faceSpec) }.onFailure { Log.w(TAG, "face model", it) }
        val facesOn = FaceModel.ready(ctx)
        if (facesOn) index.ensureFaceModel(faceSpec.id)

        val limit = if (full) 100_000 else 40
        val textRows = index.deepPending(limit)                                   // new files: text + faces
        val faceRows = if (facesOn) index.facePending(limit, faceSpec.id) else emptyList()  // already read: faces only
        val rows = textRows + faceRows.filter { f -> textRows.none { it.key == f.key } }
        // A previous run that was stopped before merging groups leaves a flag; finish that first.
        if (rows.isEmpty()) {
            if (facesOn && index.meta("needs_consolidate") == "1") { FaceClusterer(index, faceSpec.id).consolidate(); index.setMeta("needs_consolidate", null) }
            return
        }
        // Reading hundreds of photos takes minutes: run as a foreground service so Android doesn't stop it when the screen turns off.
        if (rows.size >= 8) runCatching { setForeground(getForegroundInfo()) }
        index.setMeta("needs_consolidate", "1")
        val clusterer = if (facesOn) FaceClusterer(index, faceSpec.id) else null
        val faceOnlyKeys = faceRows.map { it.key }.toSet() - textRows.map { it.key }.toSet()
        bk.sync()
        for (row in rows) {
            if (isStopped) break
            try {
                if (deepOne(ctx, router, index, row, full, clusterer, faceSpec.id, facesOnly = row.key in faceOnlyKeys)) bk.tick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "deep ${row.name}", e)
                if (row.key !in faceOnlyKeys) { index.setDeep(row.key, row.name, null, 2); bk.tick() }
            }
        }
        // Merge groups that are the same person, give named people back their names, then tidy up.
        clusterer?.consolidate()
        if (!isStopped) index.setMeta("needs_consolidate", null)
        if (index.facePendingCount(faceSpec.id) == 0 && index.deepPendingCount() == 0) { index.applyNameHints(); index.clearHints() }
        FaceModel.close()
    }

    private suspend fun deepOne(
        ctx: Context, router: app.redrive.storage.Router?, index: SmartIndex, row: SmartIndex.Row, full: Boolean,
        clusterer: FaceClusterer?, faceModel: String, facesOnly: Boolean,
    ): Boolean {
        val e = row.entry()
        val isImage = Deep.isImage(row.name)
        val isDoc = SmartIndex.isDoc(row.name)
        if (!isImage && !isDoc) { index.setDeep(row.key, row.name, null, 2); return true }

        // Source: the original still on the phone (free), else a download (full runs only, size-capped).
        val local = if (isImage) Deep.localOriginal(ctx, row.path) else null
        val cap = if (isImage) 15L shl 20 else 30L shl 20
        var tmp: File? = null
        // No original here and no network: leave it pending for a run that has one.
        if (local == null && router == null) return false
        val file = local ?: if (full && row.size in 1..cap) {
            File(ctx.cacheDir, "deep/${System.nanoTime()}_${row.name}").apply { parentFile?.mkdirs() }.also { tmp = it; router!!.download(e, it) }
        } else if (full) { if (!facesOnly) index.setDeep(row.key, row.name, null, 2) else index.setFaced(row.key, faceModel); return true } else return false // leave pending for the nightly run
        try {
            if (isImage) {
                val bmp = withContext(Dispatchers.IO) { Deep.decode(file) } ?: run { index.setDeep(row.key, row.name, null, 2); return true }
                val text = if (facesOnly) null else Deep.ocr(bmp)
                if (clusterer != null) {
                    // A re-scan replaces this photo's faces; they're about to be made again.
                    val found = Deep.findFaces(bmp)
                    val vecs = withContext(Dispatchers.Default) { FaceModel.embed(ctx, found.map { it.crop }) }
                    found.zip(vecs).forEach { (f, v) ->
                        clusterer.assign(row.key, f.box, v, Deep.jpeg(Bitmap.createScaledBitmap(f.crop, 96, 96, true), 75), f.q)
                    }
                }
                if (facesOnly) index.setFaced(row.key, faceModel)
                else index.setDeep(row.key, row.name, text?.ifBlank { null }, 1, if (clusterer != null) faceModel else null)
            } else {
                val text = Deep.documentText(file)
                index.setDeep(row.key, row.name, text.ifBlank { null }, 1)
                // Documents are searchable by meaning too: embed their text in the same space as photos.
                val vec = runCatching { SmartModel.embedDocument(ctx, row.name, text.ifBlank { row.name }) }.getOrNull()
                index.setVector(row.key, vec?.let(SmartIndex::quantize), SmartModel.stamp(ctx))
            }
            return true
        } finally {
            tmp?.delete()
        }
    }

    /** A small JPEG for the model: Telegram's thumbnail when there is one, else a downscaled copy. */
    private suspend fun imageBytes(router: app.redrive.storage.Router, e: Entry): ByteArray? {
        // A backed-up photo that is still on this phone: use the original (resized), not a 320px thumbnail.
        Deep.localOriginal(applicationContext, e.path)?.let { f ->
            withContext(Dispatchers.IO) { downscale(f) }?.let { return it }
        }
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
        while (maxOf(b.outWidth, b.outHeight) / (s * 2) >= 640) s *= 2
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
    override suspend fun getForegroundInfo(): ForegroundInfo = app.redrive.sync.ActivityNotifier.foregroundInfo(applicationContext)

    override suspend fun doWork(): Result = try {
        app.redrive.sync.ActivityNotifier.start(applicationContext)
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
