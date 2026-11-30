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

/**
 * The smart-search model on the phone (EmbeddingGemma 2 by default, see [ModelRegistry]).
 * Photos and search text land in one vector space; we keep the first [dim] dims (Matryoshka).
 */
object SmartModel {
    private const val TAG = "SmartModel"

    fun spec(ctx: Context) = ModelRegistry.embedding(ctx)
    fun id(ctx: Context) = spec(ctx).id

    /** How photos are fed to the model. Vectors made with a different recipe aren't comparable, so it is part of their stamp. */
    private const val VISION_TOKENS = 140     // the largest budget the LiteRT-LM build supports (default was lower)
    private const val VARIANT = "t140"
    fun stamp(ctx: Context) = id(ctx) + "+" + VARIANT
    fun dim(ctx: Context) = spec(ctx).dim
    fun file(ctx: Context) = ModelFiles.file(ctx, spec(ctx))
    fun ready(ctx: Context) = ModelFiles.ready(ctx, spec(ctx))

    data class Download(val done: Long, val total: Long)

    private val _download = MutableStateFlow<Download?>(null)
    val download: StateFlow<Download?> = _download

    /** "GPU" or "CPU" once the engine has started, for the model info screen. */
    @Volatile var backend: String? = null
        private set

    /** Downloads the embedding model and the small face model (one consent covers both). */
    suspend fun fetch(ctx: Context) {
        val spec = ModelRegistry.refresh(ctx)
        ModelFiles.fetch(ctx, ModelRegistry.face(ctx))
        ModelFiles.fetch(ctx, spec) { done, total -> _download.value = Download(done, total) }
        _download.value = null
        // A model swapped in the registry replaces the old file.
        val keep = ModelRegistry.allSpecs(ctx).values.map { it.file }.toSet()
        File(ctx.filesDir, "models").listFiles()?.filter { (it.extension == "litertlm" || it.extension == "tflite") && it.name !in keep }?.forEach { it.delete() }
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
                        visionTokensPerImage = VISION_TOKENS,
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
        it.computeEmbedding(
            listOf(InputData.Image(jpeg)),
            EmbeddingOptions(normalize = true, outputSize = dim(ctx), visionTokensPerImage = VISION_TOKENS),
        ).embedding
    }

    /** A document's text -> unit vector (title + first part of the text, per the model card's format). */
    suspend fun embedDocument(ctx: Context, title: String, text: String): FloatArray = withEngine(ctx) {
        it.computeEmbedding(
            listOf(InputData.Text("title: $title | text: ${text.take(2000)}")),
            EmbeddingOptions(normalize = true, outputSize = dim(ctx)),
        ).embedding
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
