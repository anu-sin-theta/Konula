package app.redrive.storage

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** GitHub Contents/Trees API over plain HttpURLConnection (no extra dependencies). */
class GitHubBackend(
    private val owner: String,
    private val repo: String,
    private val token: String,
    val branch: String = "main",
) : StorageBackend {

    override val id = "gh"
    private val base = "https://api.github.com/repos/$owner/$repo"

    private class Resp(val code: Int, val body: ByteArray)

    private suspend fun call(
        method: String,
        url: String,
        body: JSONObject? = null,
        accept: String = "application/vnd.github+json",
    ): Resp = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", accept)
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            Resp(code, stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            c.disconnect()
        }
    }

    /** Raw REST call relative to the repo (e.g. "git/blobs"), used by the smart-search index sync. */
    suspend fun rest(method: String, path: String, body: JSONObject? = null): Pair<Int, ByteArray> =
        call(method, "$base/$path", body).let { it.code to it.body }

    fun encPath(path: String) = enc(path)

    private fun enc(path: String) = path.split("/").joinToString("/") {
        URLEncoder.encode(it, "UTF-8").replace("+", "%20")
    }

    private fun Resp.ensureOk(): Resp {
        if (code !in 200..299) error("GitHub $code: ${String(body).take(200)}")
        return this
    }

    private suspend fun shaOf(path: String): String? {
        val r = call("GET", "$base/contents/${enc(path)}?ref=$branch")
        return if (r.code == 200) JSONObject(String(r.body)).optString("sha") else null
    }

    override suspend fun list(path: String): List<Entry> {
        val r = call("GET", "$base/contents/${enc(path)}?ref=$branch")
        if (r.code == 404) return emptyList()
        r.ensureOk()
        val arr = JSONArray(String(r.body))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Entry(
                name = o.getString("name"),
                path = o.getString("path"),
                isDir = o.getString("type") == "dir",
                size = o.optLong("size"),
                sha = o.optString("sha"),
                source = id,
            )
        }.filter { it.name != ".gitkeep" }
            .sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    override suspend fun upload(path: String, file: File) {
        put(path, withContext(Dispatchers.IO) { file.readBytes() })
    }

    private suspend fun put(path: String, bytes: ByteArray) {
        val body = JSONObject()
            .put("message", "reDrive: upload $path")
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("branch", branch)
        shaOf(path)?.let { body.put("sha", it) }
        call("PUT", "$base/contents/${enc(path)}", body).ensureOk()
    }

    override suspend fun mkdir(path: String) {
        // Git has no empty folders; a .gitkeep file creates one.
        put("${path.trimEnd('/')}/.gitkeep", ByteArray(0))
    }

    override suspend fun delete(entry: Entry) {
        if (entry.isDir) {
            list(entry.path).forEach { delete(it) }
            shaOf("${entry.path}/.gitkeep")?.let { sha -> deleteFile("${entry.path}/.gitkeep", sha) }
        } else {
            deleteFile(entry.path, entry.sha ?: shaOf(entry.path) ?: return)
        }
    }

    private suspend fun deleteFile(path: String, sha: String) {
        val body = JSONObject()
            .put("message", "reDrive: delete $path")
            .put("sha", sha)
            .put("branch", branch)
        call("DELETE", "$base/contents/${enc(path)}", body).ensureOk()
    }

    override suspend fun download(entry: Entry, dest: File) {
        val bytes = call("GET", "$base/contents/${enc(entry.path)}?ref=$branch", accept = "application/vnd.github.raw+json")
            .ensureOk().body
        withContext(Dispatchers.IO) { dest.writeBytes(bytes) }
    }

    override suspend fun rename(entry: Entry, newPath: String) {
        require(!entry.isDir) { "Folders can't be renamed yet" }
        if (shaOf(newPath) != null) error("A file with that name already exists")
        val bytes = call("GET", "$base/contents/${enc(entry.path)}?ref=$branch", accept = "application/vnd.github.raw+json")
            .ensureOk().body
        put(newPath, bytes)
        deleteFile(entry.path, entry.sha ?: shaOf(entry.path) ?: return)
    }

    override suspend fun tree(): List<Entry> {
        val r = call("GET", "$base/git/trees/$branch?recursive=1").ensureOk()
        val tree = JSONObject(String(r.body)).getJSONArray("tree")
        return (0 until tree.length()).map { tree.getJSONObject(it) }
            .filter { !it.getString("path").endsWith(".gitkeep") }
            .map {
                val p = it.getString("path")
                Entry(p.substringAfterLast('/'), p, it.getString("type") == "tree", it.optLong("size"), it.optString("sha"), id)
            }
    }
}
