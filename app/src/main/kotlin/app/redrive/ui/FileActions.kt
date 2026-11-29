package app.redrive.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.redrive.storage.Entry
import app.redrive.storage.StorageBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Download-to-cache plus the Android hand-offs: open with another app, share, save a copy. */
object FileActions {
    /** Cached copy of the file; reused while its size still matches. */
    suspend fun fetch(ctx: Context, backend: StorageBackend, e: Entry): File {
        val dir = File(ctx.cacheDir, "open/${(e.source + "|" + e.path).hashCode().toUInt()}")
        val f = File(dir, e.name)
        val fresh = withContext(Dispatchers.IO) { dir.mkdirs(); f.exists() && (e.size <= 0 || f.length() == e.size) }
        if (!fresh) backend.download(e, f)
        return f
    }

    fun uri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    fun open(ctx: Context, f: File) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri(ctx, f), mimeOf(f.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            ctx.startActivity(Intent.createChooser(i, "Open with"))
        } catch (_: ActivityNotFoundException) {
            error("No app on this phone can open ${f.name}")
        }
    }

    fun share(ctx: Context, f: File) {
        val i = Intent(Intent.ACTION_SEND)
            .setType(mimeOf(f.name))
            .putExtra(Intent.EXTRA_STREAM, uri(ctx, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "Share ${f.name}"))
    }

    suspend fun saveTo(ctx: Context, f: File, target: Uri) = withContext(Dispatchers.IO) {
        ctx.contentResolver.openOutputStream(target)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
    }
}
