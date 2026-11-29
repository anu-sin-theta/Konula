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
 * cached on the phone; the built-in entry is only for a first run with no network.
 */
object ModelRegistry {
    const val URL_ = "https://raw.githubusercontent.com/anu-sin-theta/reDrive/main/models.json"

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

    private val BUILT_IN = Spec(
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
    )

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "models/registry.json")

    @Volatile private var cached: Spec? = null

    private fun parse(json: String): Spec? = runCatching {
        val m = JSONObject(json).getJSONObject("models").getJSONObject("embedding")
        val urls = m.getJSONArray("urls").let { a -> (0 until a.length()).map { a.getString(it) } }
        Spec(
            m.getString("id"), m.getString("name"), m.optString("purpose"), m.getString("file"), m.getLong("size"),
            m.getString("sha256").lowercase(), m.optInt("dim", 256), m.optString("runtime", "LiteRT-LM"),
            m.optString("license"), m.optString("homepage"), urls,
        ).takeIf { it.urls.isNotEmpty() && it.size > 0 && it.sha256.length == 64 }
    }.getOrNull()

    /** The embedding model to use now: last fetched registry, else the built-in default. */
    fun embedding(ctx: Context): Spec {
        cached?.let { return it }
        val fromDisk = runCatching { cacheFile(ctx).takeIf { it.exists() }?.readText()?.let(::parse) }.getOrNull()
        return (fromDisk ?: BUILT_IN).also { cached = it }
    }

    /** Pulls models.json from GitHub; keeps the old copy if the network or the file is bad. */
    suspend fun refresh(ctx: Context): Spec = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(URL_).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            try {
                if (c.responseCode == 200) {
                    val text = c.inputStream.bufferedReader().readText()
                    parse(text)?.let { spec ->
                        cacheFile(ctx).apply { parentFile?.mkdirs() }.writeText(text)
                        cached = spec
                    }
                }
            } finally {
                c.disconnect()
            }
        }
        embedding(ctx)
    }
}
