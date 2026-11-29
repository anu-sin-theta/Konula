package app.redrive.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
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
import app.redrive.storage.LocalIndex
import app.redrive.storage.Router
import app.redrive.storage.SecureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** What the user chose to back up. Stored encrypted alongside the other settings. */
object SyncPrefs {
    fun galleryOn(s: SecureStore) = s.get("gallery_sync") == "1"
    fun setGallery(s: SecureStore, on: Boolean) = s.put("gallery_sync", if (on) "1" else "0")

    /** Selected album (bucket) ids; empty means the default: everything under DCIM and Pictures. */
    fun albums(s: SecureStore): Set<String> =
        s.get("gallery_buckets")?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
    fun setAlbums(s: SecureStore, ids: Set<String>) = s.put("gallery_buckets", ids.joinToString(","))

    /** Folder trees picked with the system folder picker (persisted URI permissions). */
    fun folders(s: SecureStore): List<String> {
        val arr = JSONArray(s.get("sync_folders") ?: "[]")
        return (0 until arr.length()).map { arr.getString(it) }
    }
    fun setFolders(s: SecureStore, list: List<String>) = s.put("sync_folders", JSONArray(list).toString())

    fun wifiOnly(s: SecureStore) = s.get("sync_wifi_only") != "0"
    fun setWifiOnly(s: SecureStore, on: Boolean) = s.put("sync_wifi_only", if (on) "1" else "0")

    fun anyEnabled(s: SecureStore) = galleryOn(s) || folders(s).isNotEmpty()
}

object Sync {
    const val PERIODIC = "sync_periodic"
    const val NOW = "sync_now"

    private fun network(s: SecureStore) = if (SyncPrefs.wifiOnly(s)) NetworkType.UNMETERED else NetworkType.CONNECTED

    /** Re-applies the schedule after any settings change. */
    fun schedule(ctx: Context) {
        val s = SecureStore(ctx)
        val wm = WorkManager.getInstance(ctx)
        if (!SyncPrefs.anyEnabled(s)) { wm.cancelUniqueWork(PERIODIC); return }
        val req = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network(s)).setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun syncNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network(SecureStore(ctx))).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
    }

    fun cancelAll(ctx: Context) {
        WorkManager.getInstance(ctx).apply { cancelUniqueWork(PERIODIC); cancelUniqueWork(NOW) }
    }

    data class Album(val id: String, val name: String, val count: Int)

    /** Photo/video albums on the phone (Camera, Screenshots, WhatsApp Images…), biggest first. */
    fun albums(ctx: Context): List<Album> {
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).forEach { uri ->
            ctx.contentResolver.query(uri, arrayOf("bucket_id", "bucket_display_name"), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: "Unnamed"
                    counts[id] = name to ((counts[id]?.second ?: 0) + 1)
                }
            }
        }
        return counts.map { (id, v) -> Album(id, v.first, v.second) }.sortedByDescending { it.count }
    }

    data class Result(val uploaded: Int, val skipped: Int, val failed: Int) {
        operator fun plus(o: Result) = Result(uploaded + o.uploaded, skipped + o.skipped, failed + o.failed)
    }

    /** Uploads photos/videos not yet synced to Gallery/YYYY/MM/<id>_<name>. Each item uploads once. */
    suspend fun gallery(ctx: Context, backend: Router, index: LocalIndex, albums: Set<String>): Result = withContext(Dispatchers.IO) {
        var uploaded = 0; var skipped = 0; var failed = 0; var streak = 0
        val (where, args) = if (albums.isNotEmpty()) {
            "bucket_id IN (${albums.joinToString(",") { "?" }})" to albums.toTypedArray()
        } else {
            "${MediaStore.MediaColumns.DATA} LIKE ? OR ${MediaStore.MediaColumns.DATA} LIKE ?" to arrayOf("%/DCIM/%", "%/Pictures/%")
        }
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATA,
        )
        for ((base, kind) in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to 0L, MediaStore.Video.Media.EXTERNAL_CONTENT_URI to 1L)) {
            val cursor = ctx.contentResolver.query(base, cols, where, args, "${MediaStore.MediaColumns.DATE_ADDED} ASC") ?: continue
            cursor.use { c ->
                while (streak < 3 && c.moveToNext()) {
                    coroutineContext.ensureActive()
                    val id = c.getLong(0)
                    val key = id * 2 + kind
                    if (index.isSynced(key)) continue
                    val name = c.getString(1) ?: "file_$id"
                    val size = c.getLong(2)
                    val millis = c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000)
                    val cal = Calendar.getInstance().apply { timeInMillis = millis }
                    val path = "Gallery/%04d/%02d/%d_%s".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, id, name)
                    // Left unmarked when skipped, so it uploads once a store that can hold it is connected.
                    if (!backend.canStore(path, size)) { skipped++; continue }
                    // With media permission the file can be read by path (no copy); otherwise stage a copy.
                    val direct = c.getString(5)?.let(::File)?.takeIf { it.canRead() }
                    var staged: File? = null
                    try {
                        val file = direct ?: Backends.stage(ctx, name) {
                            ctx.contentResolver.openInputStream(ContentUris.withAppendedId(base, id))!!
                        }.also { staged = it }
                        backend.upload(path, file)
                        index.markSynced(key, path)
                        index.upsert(Entry(name, path, false, size))
                        uploaded++; streak = 0
                    } catch (e: SecurityException) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++; streak++
                    } finally {
                        staged?.let(Backends::unstage)
                    }
                }
            }
        }
        Result(uploaded, skipped, failed)
    }

    private class Doc(val id: String, val rel: String, val size: Long, val modified: Long)

    private fun walk(ctx: Context, tree: Uri, docId: String, rel: String, out: MutableList<Doc>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: continue
                if (name.startsWith(".")) continue
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(ctx, tree, id, "$rel$name/", out)
                else out += Doc(id, "$rel$name", c.getLong(3), c.getLong(4))
            }
        }
    }

    /** Display name of a picked folder (used as its name under Folders/). */
    fun folderName(ctx: Context, tree: Uri): String {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: tree.lastPathSegment?.substringAfterLast(':') ?: "Folder"
    }

    /** One-way backup of user-chosen folders to Folders/<name>/…; edited files upload again (overwrite). */
    suspend fun folders(ctx: Context, backend: Router, index: LocalIndex, trees: List<String>): Result = withContext(Dispatchers.IO) {
        var uploaded = 0; var skipped = 0; var failed = 0; var streak = 0
        for (t in trees) {
            val tree = Uri.parse(t)
            val root = runCatching { folderName(ctx, tree) }.getOrNull() ?: continue
            val docs = mutableListOf<Doc>()
            runCatching { walk(ctx, tree, DocumentsContract.getTreeDocumentId(tree), "", docs) }
            for (d in docs) {
                if (streak >= 3) break
                coroutineContext.ensureActive()
                val key = "$t|${d.id}|${d.size}|${d.modified}"
                if (index.isDocSynced(key)) continue
                val path = "Folders/$root/${d.rel}"
                if (!backend.canStore(path, d.size)) { skipped++; continue }
                var staged: File? = null
                try {
                    val file = Backends.stage(ctx, d.rel.substringAfterLast('/')) {
                        ctx.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id))!!
                    }.also { staged = it }
                    backend.upload(path, file)
                    index.markDocSynced(key, path)
                    uploaded++; streak = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++; streak++
                } finally {
                    staged?.let(Backends::unstage)
                }
            }
        }
        Result(uploaded, skipped, failed)
    }
}

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    private fun foregroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sync", "Backup", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(applicationContext, "sync")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("reDrive is backing up")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(1, n)
    }

    override suspend fun doWork(): Result {
        // Big videos take longer than WorkManager's 10 minute limit; foreground keeps the upload alive.
        // Android may refuse this when started from the background, in which case we just run without it.
        runCatching { setForeground(foregroundInfo()) }
        val store = SecureStore(applicationContext)
        val backend = Backends.build(applicationContext, store) ?: return Result.failure()
        val index = LocalIndex(applicationContext)
        var r = Sync.Result(0, 0, 0)
        if (SyncPrefs.galleryOn(store)) {
            // Missing media permission only skips the gallery part; folders still sync.
            r += runCatching { Sync.gallery(applicationContext, backend, index, SyncPrefs.albums(store)) }
                .getOrElse { if (it is CancellationException) throw it else Sync.Result(0, 0, 1) }
        }
        r += Sync.folders(applicationContext, backend, index, SyncPrefs.folders(store))
        if (r.uploaded > 0) app.redrive.smart.SmartWorker.kick(applicationContext)
        return if (r.failed > 0 && r.uploaded == 0) Result.retry() else Result.success()
    }
}
