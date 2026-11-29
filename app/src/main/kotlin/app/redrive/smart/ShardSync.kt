package app.redrive.smart

import android.util.Base64
import app.redrive.storage.GitHubBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Mirrors the smart index to the private GitHub repo:
 *
 *   .redrive/index/v1/manifest.json        model, dims, per-month counts
 *   .redrive/index/v1/shards/2026-11.jsonl.gz
 *
 * One gzip'd JSON-lines file per month, so a new photo rewrites one small file. All changed files go
 * in a single commit via the Git Data API, with a fast-forward-only ref update; if another phone
 * pushed first, we pull its shards, merge, and retry.
 */
class ShardSync(private val gh: GitHubBackend, private val index: SmartIndex, private val modelId: String, private val dim: Int) {

    private val dir = ".redrive/index/v1"

    private fun ok(r: Pair<Int, ByteArray>): JSONObject {
        if (r.first !in 200..299) error("GitHub ${r.first}: ${String(r.second).take(160)}")
        return JSONObject(String(r.second))
    }

    /** month -> blob sha of the shards currently on GitHub. */
    private suspend fun remoteShards(): Map<String, String> {
        val r = gh.rest("GET", "contents/${gh.encPath("$dir/shards")}?ref=${gh.branch}")
        if (r.first == 404) return emptyMap()
        if (r.first !in 200..299) error("GitHub ${r.first}")
        val arr = JSONArray(String(r.second))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.getString("name").endsWith(".jsonl.gz") }
            .associate { it.getString("name").removeSuffix(".jsonl.gz") to it.getString("sha") }
    }

    private suspend fun loadShard(month: String, sha: String) {
        val blob = ok(gh.rest("GET", "git/blobs/$sha"))
        val gz = Base64.decode(blob.getString("content"), Base64.DEFAULT)
        val rows = withContext(Dispatchers.IO) { decode(gz) }
        index.merge(rows)
        index.setShard(month, sha, true)
    }

    /**
     * Pulls shards that changed on GitHub. By default only the last [recentMs] (plus months already on
     * the phone); `all = true` also fetches older months, e.g. when a search needs them.
     */
    suspend fun pull(recentMs: Long, all: Boolean = false): Int {
        val remote = remoteShards()
        val local = index.shards().associateBy { it.month }
        val cutoff = SmartIndex.monthOf(System.currentTimeMillis() - recentMs)
        var n = 0
        for ((month, sha) in remote) {
            val l = local[month]
            val wanted = all || month >= cutoff || l?.loaded == true
            if (!wanted) { if (l == null) index.setShard(month, sha, false); continue }
            if (l?.sha == sha && l.loaded) continue
            loadShard(month, sha)
            n++
        }
        return n
    }

    fun hasUnloaded() = index.shards().any { !it.loaded && it.sha != null }

    /** Pushes every month with local changes in one commit. */
    suspend fun push() {
        repeat(3) { attempt ->
            val months = index.dirtyMonths()
            if (months.isEmpty()) return
            // A month that was evicted locally must be merged with GitHub's copy before we rewrite it.
            val remote = remoteShards()
            val local = index.shards().associateBy { it.month }
            for (m in months) {
                val sha = remote[m]
                if (sha != null && (local[m]?.sha != sha || local[m]?.loaded != true)) loadShard(m, sha)
            }

            val head = ok(gh.rest("GET", "git/ref/heads/${gh.branch}")).getJSONObject("object").getString("sha")
            val baseTree = ok(gh.rest("GET", "git/commits/$head")).getJSONObject("tree").getString("sha")
            val tree = JSONArray()
            val shas = HashMap<String, String>()
            for (m in months) {
                val gz = withContext(Dispatchers.IO) { encode(index.rowsOfMonth(m)) }
                val sha = ok(gh.rest("POST", "git/blobs", JSONObject().put("content", Base64.encodeToString(gz, Base64.NO_WRAP)).put("encoding", "base64"))).getString("sha")
                shas[m] = sha
                tree.put(JSONObject().put("path", "$dir/shards/$m.jsonl.gz").put("mode", "100644").put("type", "blob").put("sha", sha))
            }
            val manifest = JSONObject()
                .put("version", 1).put("model", modelId).put("dim", dim)
                .put("updated", System.currentTimeMillis())
                .put("shards", JSONObject().apply { (remote.keys + months).sorted().forEach { put(it, true) } })
            val manifestSha = ok(gh.rest("POST", "git/blobs", JSONObject().put("content", manifest.toString(2)).put("encoding", "utf-8"))).getString("sha")
            tree.put(JSONObject().put("path", "$dir/manifest.json").put("mode", "100644").put("type", "blob").put("sha", manifestSha))

            val newTree = ok(gh.rest("POST", "git/trees", JSONObject().put("base_tree", baseTree).put("tree", tree))).getString("sha")
            val commit = ok(
                gh.rest(
                    "POST", "git/commits",
                    JSONObject().put("message", "reDrive: update smart index (${months.joinToString()})").put("tree", newTree).put("parents", JSONArray().put(head)),
                )
            ).getString("sha")
            val upd = gh.rest("PATCH", "git/refs/heads/${gh.branch}", JSONObject().put("sha", commit).put("force", false))
            if (upd.first in 200..299) {
                months.forEach { index.clearDirty(it); index.setShard(it, shas[it], true) }
                return
            }
            // 422 = another phone pushed in between; loop pulls its shards and merges first.
            if (upd.first != 422 || attempt == 2) error("GitHub ${upd.first}: ${String(upd.second).take(160)}")
        }
    }

    private fun encode(rows: List<SmartIndex.Row>): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).bufferedWriter().use { w ->
            for (r in rows) {
                val o = JSONObject()
                    .put("k", r.key).put("s", r.source).put("r", r.ref).put("p", r.path).put("n", r.name)
                    .put("z", r.size).put("t", r.taken).put("u", r.updated).put("d", if (r.deleted) 1 else 0)
                r.lat?.let { o.put("la", it) }
                r.lon?.let { o.put("lo", it) }
                r.place?.let { o.put("pl", it) }
                r.model?.let { o.put("m", it) }
                r.vec?.let { o.put("v", Base64.encodeToString(it, Base64.NO_WRAP)) }
                w.write(o.toString()); w.write("\n")
            }
        }
        return out.toByteArray()
    }

    private fun decode(gz: ByteArray): List<SmartIndex.Row> =
        GZIPInputStream(ByteArrayInputStream(gz)).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { JSONObject(it) }.map { o ->
                val taken = o.optLong("t")
                SmartIndex.Row(
                    o.getString("k"), o.getString("s"), o.optString("r").ifEmpty { null }, o.getString("p"), o.getString("n"),
                    o.optLong("z"), taken, SmartIndex.monthOf(taken),
                    if (o.has("la")) o.getDouble("la") else null, if (o.has("lo")) o.getDouble("lo") else null,
                    o.optString("pl").ifEmpty { null },
                    if (o.has("v")) Base64.decode(o.getString("v"), Base64.NO_WRAP) else null,
                    o.optString("m").ifEmpty { null }, o.getLong("u"), o.optInt("d") == 1,
                )
            }.toList()
        }
}
