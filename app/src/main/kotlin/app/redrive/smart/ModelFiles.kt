package app.redrive.smart

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads a model from the registry: mirrors in order, resumable, SHA-256 verified before use. */
object ModelFiles {
    private const val TAG = "ModelFiles"

    fun file(ctx: Context, spec: ModelRegistry.Spec) = File(ctx.filesDir, "models/${spec.file}")
    fun ready(ctx: Context, spec: ModelRegistry.Spec) = file(ctx, spec).length() == spec.size

    suspend fun fetch(ctx: Context, spec: ModelRegistry.Spec, progress: (Long, Long) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        if (ready(ctx, spec)) return@withContext
        val dest = file(ctx, spec).apply { parentFile?.mkdirs() }
        val part = File(dest.path + ".part")
        var lastError: Exception? = null
        for (url in spec.urls) {
            try {
                download(url, part, spec.size, progress)
                if (sha256(part) != spec.sha256) { part.delete(); error("checksum mismatch from $url") }
                if (!part.renameTo(dest)) error("could not save ${spec.file}")
                return@withContext
            } catch (e: Exception) {
                Log.w(TAG, "download of ${spec.file} from $url failed", e)
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("No URL worked for ${spec.file}")
    }

    private fun download(url: String, part: File, size: Long, progress: (Long, Long) -> Unit) {
        var have = part.length().coerceAtMost(size)
        if (have == size) return
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            c.connectTimeout = 30_000
            c.readTimeout = 60_000
            val code = c.responseCode
            if (code == 200) have = 0 else if (code != 206) error("HTTP $code")
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have)
                out.seek(have)
                c.inputStream.use { input ->
                    val buf = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        if (have - last > (1 shl 20)) { progress(have, size); last = have }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        progress(have, size)
        if (part.length() != size) error("incomplete (${part.length()} of $size bytes)")
    }

    fun sha256(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
