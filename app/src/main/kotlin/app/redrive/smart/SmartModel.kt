package app.redrive.smart

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The smart-search model on the phone (EmbeddingGemma 2 by default, see [ModelRegistry]).
 * Photos and search text land in one vector space; we keep the first [dim] dims (Matryoshka).
 */
object SmartModel {
    private const val TAG = "SmartModel"

    fun spec(ctx: Context) = ModelRegistry.embedding(ctx)
    fun id(ctx: Context) = spec(ctx).id
    fun dim(ctx: Context) = spec(ctx).dim
    fun file(ctx: Context) = File(ctx.filesDir, "models/${spec(ctx).file}")
    fun ready(ctx: Context) = file(ctx).length() == spec(ctx).size

    data class Download(val done: Long, val total: Long)

    private val _download = MutableStateFlow<Download?>(null)
    val download: StateFlow<Download?> = _download

    /** "GPU" or "CPU" once the engine has started, for the model info screen. */
    @Volatile var backend: String? = null
        private set

    /**
     * Downloads the model, trying each URL from the registry in turn (GitHub Release mirror first,
     * then Hugging Face). Resumes partial downloads and verifies SHA-256 before the file is used.
     */
    suspend fun fetch(ctx: Context) = withContext(Dispatchers.IO) {
        val spec = ModelRegistry.refresh(ctx)
        if (ready(ctx)) return@withContext
        val dest = file(ctx).apply { parentFile?.mkdirs() }
        val part = File(dest.path + ".part")
        var lastError: Exception? = null
        for (url in spec.urls) {
            try {
                download(url, part, spec.size)
                if (sha256(part) != spec.sha256) { part.delete(); error("checksum mismatch from $url") }
                if (!part.renameTo(dest)) error("could not save the model")
                // A model swapped in the registry replaces the old file.
                dest.parentFile?.listFiles()?.filter { it.extension == "litertlm" && it != dest }?.forEach { it.delete() }
                _download.value = null
                return@withContext
            } catch (e: Exception) {
                Log.w(TAG, "download from $url failed", e)
                lastError = e
            }
        }
        _download.value = null
        throw lastError ?: IllegalStateException("No model URL worked")
    }

    private fun download(url: String, part: File, size: Long) {
        var have = part.length().coerceAtMost(size)
        if (have == size) return
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            c.connectTimeout = 30_000
            c.readTimeout = 60_000
            val code = c.responseCode
            if (code == 200) have = 0 // server ignored the range: start over
            else if (code != 206) error("HTTP $code")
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
                        if (have - last > (1 shl 20)) { _download.value = Download(have, size); last = have }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        _download.value = Download(have, size)
        if (part.length() != size) error("incomplete (${part.length()} of $size bytes)")
    }

    private fun sha256(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private var engine: EmbeddingEngine? = null
    private val lock = Mutex()

    private fun create(ctx: Context): EmbeddingEngine {
        val path = file(ctx).absolutePath
        // GPU is several times faster; fall back to CPU on phones where it isn't available.
        for (gpu in listOf(true, false)) {
            try {
                val e = EmbeddingEngine(
                    EmbeddingEngineConfig(
                        modelPath = path,
                        backend = if (gpu) Backend.GPU() else Backend.CPU(),
                        visionBackend = if (gpu) Backend.GPU() else Backend.CPU(),
                        cacheDir = ctx.cacheDir.absolutePath,
                    )
                )
                e.initialize()
                backend = if (gpu) "GPU" else "CPU"
                Log.i(TAG, "${spec(ctx).id} ready on $backend")
                return e
            } catch (t: Throwable) {
                Log.w(TAG, "init on ${if (gpu) "GPU" else "CPU"} failed", t)
            }
        }
        error("Smart search model could not start on this phone")
    }

    private suspend fun <T> withEngine(ctx: Context, block: (EmbeddingEngine) -> T): T = lock.withLock {
        withContext(Dispatchers.Default) {
            val e = engine ?: create(ctx).also { engine = it }
            block(e)
        }
    }

    /** Photo -> unit vector. Images take no text prefix (per the model card). */
    suspend fun embedImage(ctx: Context, jpeg: ByteArray): FloatArray = withEngine(ctx) {
        it.computeEmbedding(listOf(InputData.Image(jpeg)), EmbeddingOptions(normalize = true, outputSize = dim(ctx))).embedding
    }

    /** Search text -> unit vector, with the model's retrieval prefix. */
    suspend fun embedQuery(ctx: Context, query: String): FloatArray = withEngine(ctx) {
        it.computeEmbedding(
            listOf(InputData.Text("task: search result | query: $query")),
            EmbeddingOptions(normalize = true, outputSize = dim(ctx)),
        ).embedding
    }

    /** Frees the ~400 MB the engine holds; it reloads (fast, cached) on next use. */
    suspend fun release() = lock.withLock {
        runCatching { engine?.close() }
        engine = null
    }
}
