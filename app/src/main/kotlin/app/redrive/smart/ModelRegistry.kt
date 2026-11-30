package app.redrive.smart

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where the on-device models come from. The list lives in `models.json` in the reDrive GitHub repo,
 * so a moved URL or a new model is a one-line change there, no app update. The last good copy is
 * cached on the phone; the built-in entries are only for a first run with no network.
 */
object ModelRegistry {
    const val URL_ = "https://raw.githubusercontent.com/anu-sin-theta/reDrive/main/models.json"
    const val EMBEDDING = "embedding"
    const val FACE = "face"

    data class Spec(
        val id: String,
        val name: String,
        val purpose: String,
        val file: String,
        val size: Long,
        val sha256: String,
        val dim: Int,
        val runtime: String,
        val license: String,
        val homepage: String,
        val urls: List<String>,
    )

    private val BUILT_IN = mapOf(
        EMBEDDING to Spec(
            id = "embeddinggemma-2-text-vision-440m",
            name = "EmbeddingGemma 2 · text + vision (440M)",
            purpose = "Smart search: understands photos and search text in one shared vector space",
            file = "embeddinggemma-2-text-vision-440m.litertlm",
            size = 387_710_976L,
            sha256 = "92dcbea108899e5d6e30d919b0744f90d9967e80c67a4ab5503ac16d54f62eb0",
            dim = 256,
            runtime = "LiteRT-LM",
            license = "Apache-2.0",
            homepage = "https://huggingface.co/google/embeddinggemma-2",
            urls = listOf(
                "https://github.com/anu-sin-theta/reDrive/releases/download/models-v1/embeddinggemma-2-text-vision-440m.litertlm",
                "https://huggingface.co/litert-community/embeddinggemma-2-text-vision-440m-litert-lm/resolve/main/embeddinggemma-2-text-vision-440m.litertlm",
            ),
        ),
        FACE to Spec(
            id = "arcface-w600k-mbf-512",
            name = "ArcFace MobileFaceNet · WebFace600K (512-d)",
            purpose = "People: turns each aligned face into a 512-number fingerprint so the same person groups together",
            file = "w600k-mbf-512.tflite",
            size = 13635536L,
            sha256 = "ca17b05ac6e92ff819d81191d865e3864f4e6779df60468f0db547c982091033",
            dim = 512,
            runtime = "LiteRT (TFLite)",
            license = "InsightFace non-commercial research license",
            homepage = "https://github.com/deepinsight/insightface",
            urls = listOf("https://github.com/anu-sin-theta/reDrive/releases/download/models-v1/w600k-mbf-512.tflite"),
        ),
    )

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "models/registry.json")

    @Volatile private var cached: Map<String, Spec>? = null

    private fun parse(json: String): Map<String, Spec>? = runCatching {
        val models = JSONObject(json).getJSONObject("models")
        models.keys().asSequence().mapNotNull { kind ->
            runCatching {
                val m = models.getJSONObject(kind)
                val urls = m.getJSONArray("urls").let { a -> (0 until a.length()).map { a.getString(it) } }
                kind to Spec(
                    m.getString("id"), m.getString("name"), m.optString("purpose"), m.getString("file"), m.getLong("size"),
                    m.getString("sha256").lowercase(), m.optInt("dim", 256), m.optString("runtime", "LiteRT"),
                    m.optString("license"), m.optString("homepage"), urls,
                ).takeIf { it.urls.isNotEmpty() && it.size > 0 && it.sha256.length == 64 }
            }.getOrNull()?.let { (k, v) -> v?.let { k to it } }
        }.toMap().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun all(ctx: Context): Map<String, Spec> {
        cached?.let { return it }
        val fromDisk = runCatching { cacheFile(ctx).takeIf { it.exists() }?.readText()?.let(::parse) }.getOrNull()
        return (BUILT_IN + (fromDisk ?: emptyMap())).also { cached = it }
    }

    fun spec(ctx: Context, kind: String): Spec = all(ctx)[kind] ?: BUILT_IN.getValue(kind)

    /** The embedding model to use now: last fetched registry, else the built-in default. */
    fun embedding(ctx: Context): Spec = spec(ctx, EMBEDDING)
    fun face(ctx: Context): Spec = spec(ctx, FACE)

    fun allSpecs(ctx: Context): Map<String, Spec> = all(ctx)

    /** Pulls models.json from GitHub; keeps the old copy if the network or the file is bad. */
    suspend fun refresh(ctx: Context): Spec = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(URL_).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            try {
                if (c.responseCode == 200) {
                    val text = c.inputStream.bufferedReader().readText()
                    parse(text)?.let { specs ->
                        cacheFile(ctx).apply { parentFile?.mkdirs() }.writeText(text)
                        cached = BUILT_IN + specs
                    }
                }
            } finally {
                c.disconnect()
            }
        }
        embedding(ctx)
    }
}
