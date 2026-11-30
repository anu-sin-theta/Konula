package app.redrive.smart

import android.util.Base64
import app.redrive.storage.GitHubBackend
import app.redrive.storage.SecureStore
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
 *   .redrive/index/v1/manifest.json           model, dims, months, and (if set) the passcode's salt/check
 *   .redrive/index/v1/shards/2026-11.jsonl.gz  one gzip'd JSON-lines file per month
 *   .redrive/index/v1/people.bin               people (names + average faces), always encrypted
 *
 * With a passcode, shards are AES-GCM encrypted and also carry the personal parts: text read from
 * photos/docs and face fingerprints. Without one, those stay on the phone and only vectors, dates and
 * places sync. All changed files go in one commit (Git Data API, fast-forward only); if another phone
 * pushed first, we pull its changes, merge and retry.
 */
class ShardSync(
    private val gh: GitHubBackend,
    private val index: SmartIndex,
    private val modelId: String,
    private val dim: Int,
    private val store: SecureStore,
    private val faceModel: String = "",
) {
    private val dir = ".redrive/index/v1"
    private val key: ByteArray? get() = IndexCrypto.key(store)

    private fun ok(r: Pair<Int, ByteArray>): JSONObject {
        if (r.first !in 200..299) error("GitHub ${r.first}: ${String(r.second).take(160)}")
        return JSONObject(String(r.second))
    }

    private suspend fun readFile(path: String): ByteArray? {
        val r = gh.rest("GET", "contents/${gh.encPath(path)}?ref=${gh.branch}")
        if (r.first == 404) return null
        val o = ok(r)
        // Files over 1 MB come without inline content; fetch the blob instead.
        val content = o.optString("content")
        return if (content.isNotEmpty()) Base64.decode(content, Base64.DEFAULT)
        else Base64.decode(ok(gh.rest("GET", "git/blobs/${o.getString("sha")}")).getString("content"), Base64.DEFAULT)
    }

    /** Reads the manifest; if GitHub's index is encrypted and this phone has no key yet, ask for the passcode. */
    private suspend fun checkCrypto(): Boolean {
        val m = readFile("$dir/manifest.json")?.let { runCatching { JSONObject(String(it)) }.getOrNull() } ?: return true
        val crypto = m.optJSONObject("crypto") ?: return true
        if (key != null) return true
        store.put("idx_remote", crypto.toString())
        IndexCrypto.setNeedsPasscode(store, true)
        return false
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

    private fun open(data: ByteArray): ByteArray? {
        if (!IndexCrypto.isEncrypted(data)) return data
        for (k in listOfNotNull(key, IndexCrypto.oldKey(store))) runCatching { return IndexCrypto.decrypt(k, data) }
        return null
    }

    private suspend fun loadShard(month: String, sha: String): Boolean {
        val blob = ok(gh.rest("GET", "git/blobs/$sha"))
        val raw = Base64.decode(blob.getString("content"), Base64.DEFAULT)
        val gz = open(raw) ?: run { IndexCrypto.setNeedsPasscode(store, true); return false }
        val (rows, faces) = withContext(Dispatchers.IO) { decode(gz) }
        index.merge(rows)
        index.importFaces(faces, faceModel)
        index.setShard(month, sha, true)
        return true
    }

    private suspend fun pullPeople() {
        val raw = readFile("$dir/people.bin") ?: return
        val plain = open(raw) ?: return
        val arr = JSONArray(String(plain))
        index.importPeople((0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            SmartIndex.PersonRecord(
                o.getString("id"), o.optString("name").ifEmpty { null }, Base64.decode(o.getString("c"), Base64.NO_WRAP),
                o.optInt("n"), o.optString("cover").ifEmpty { null }, o.optBoolean("hidden"), o.getLong("u"),
            )
        })
    }

    /**
     * Pulls shards that changed on GitHub. By default only the last [recentMs] (plus months already on
     * the phone); `all = true` also fetches older months, e.g. when a search needs them.
     */
    suspend fun pull(recentMs: Long, all: Boolean = false): Int {
        if (!checkCrypto()) return 0
        val remote = remoteShards()
        val local = index.shards().associateBy { it.month }
        val cutoff = SmartIndex.monthOf(System.currentTimeMillis() - recentMs)
        var n = 0
        for ((month, sha) in remote) {
            val l = local[month]
            val wanted = all || month >= cutoff || l?.loaded == true
            if (!wanted) { if (l == null) index.setShard(month, sha, false); continue }
            if (l?.sha == sha && l.loaded) continue
            if (loadShard(month, sha)) n++
        }
        if (key != null) runCatching { pullPeople() }
        return n
    }

    fun hasUnloaded() = index.shards().any { !it.loaded && it.sha != null }

    /** Pushes every month with local changes (and people, if changed) in one commit. */
    suspend fun push() {
        if (IndexCrypto.needsPasscode(store)) return // never overwrite an encrypted index we can't read
        if (IndexCrypto.needsReencrypt(store)) {
            // New passcode: everything gets rewritten under the new key.
            pull(0, all = true)
            index.markAllDirty()
        }
        repeat(3) { attempt ->
            val months = index.dirtyMonths()
            val peopleChanged = key != null && index.peopleDirty()
            if (months.isEmpty() && !peopleChanged) { if (IndexCrypto.needsReencrypt(store)) IndexCrypto.reencrypted(store); return }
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
            val k = key
            suspend fun blob(bytes: ByteArray): String =
                ok(gh.rest("POST", "git/blobs", JSONObject().put("content", Base64.encodeToString(bytes, Base64.NO_WRAP)).put("encoding", "base64"))).getString("sha")
            for (m in months) {
                val gz = withContext(Dispatchers.IO) { encode(index.rowsOfMonth(m), if (k != null) index.facesOfMonth(m) else emptyList(), personal = k != null) }
                val sha = blob(if (k != null) IndexCrypto.encrypt(k, gz) else gz)
                shas[m] = sha
                tree.put(JSONObject().put("path", "$dir/shards/$m.jsonl.gz").put("mode", "100644").put("type", "blob").put("sha", sha))
            }
            if (k != null) {
                val people = JSONArray()
                index.peopleRecords().forEach { p ->
                    people.put(
                        JSONObject().put("id", p.id).put("name", p.name ?: "").put("c", Base64.encodeToString(p.centroid, Base64.NO_WRAP))
                            .put("n", p.count).put("cover", p.cover ?: "").put("hidden", p.hidden).put("u", p.updated)
                    )
                }
                val sha = blob(IndexCrypto.encrypt(k, people.toString().toByteArray()))
                tree.put(JSONObject().put("path", "$dir/people.bin").put("mode", "100644").put("type", "blob").put("sha", sha))
            }
            val manifest = JSONObject()
                .put("version", 1).put("model", modelId).put("dim", dim)
                .put("updated", System.currentTimeMillis())
                .put("shards", JSONObject().apply { (remote.keys + months).sorted().forEach { put(it, true) } })
            IndexCrypto.params(store)?.takeIf { k != null }?.let { manifest.put("crypto", IndexCrypto.toJson(it)) }
            val manifestSha = ok(gh.rest("POST", "git/blobs", JSONObject().put("content", manifest.toString(2)).put("encoding", "utf-8"))).getString("sha")
            tree.put(JSONObject().put("path", "$dir/manifest.json").put("mode", "100644").put("type", "blob").put("sha", manifestSha))

            val newTree = ok(gh.rest("POST", "git/trees", JSONObject().put("base_tree", baseTree).put("tree", tree))).getString("sha")
            val commit = ok(
                gh.rest(
                    "POST", "git/commits",
                    JSONObject().put("message", "reDrive: update smart index (${months.joinToString().ifEmpty { "people" }})")
                        .put("tree", newTree).put("parents", JSONArray().put(head)),
                )
            ).getString("sha")
            val upd = gh.rest("PATCH", "git/refs/heads/${gh.branch}", JSONObject().put("sha", commit).put("force", false))
            if (upd.first in 200..299) {
                months.forEach { index.clearDirty(it); index.setShard(it, shas[it], true) }
                if (k != null) index.clearPeopleDirty()
                if (IndexCrypto.needsReencrypt(store)) IndexCrypto.reencrypted(store)
                return
            }
            // 422 = another phone pushed in between; loop pulls its shards and merges first.
            if (upd.first != 422 || attempt == 2) error("GitHub ${upd.first}: ${String(upd.second).take(160)}")
        }
    }

    private fun encode(rows: List<SmartIndex.Row>, faces: List<SmartIndex.FaceRow>, personal: Boolean): ByteArray {
        val byKey = faces.groupBy { it.key }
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
                if (personal) {
                    r.ocr?.let { o.put("x", it) }
                    r.faceModel?.let { o.put("fmo", it) }
                    byKey[r.key]?.let { fs ->
                        o.put("f", JSONArray().apply {
                            fs.forEach { f ->
                                put(
                                    JSONObject().put("id", f.id).put("p", f.person ?: "").put("q", f.q.toDouble()).put("fm", f.model ?: "")
                                        .put("b", JSONArray().put(f.box.left.toDouble()).put(f.box.top.toDouble()).put(f.box.width().toDouble()).put(f.box.height().toDouble()))
                                        .put("v", Base64.encodeToString(f.vec, Base64.NO_WRAP))
                                        .apply { f.crop?.let { put("c", Base64.encodeToString(it, Base64.NO_WRAP)) } }
                                )
                            }
                        })
                    }
                }
                w.write(o.toString()); w.write("\n")
            }
        }
        return out.toByteArray()
    }

    private fun decode(gz: ByteArray): Pair<List<SmartIndex.Row>, List<SmartIndex.FaceRow>> {
        val faces = mutableListOf<SmartIndex.FaceRow>()
        val rows = GZIPInputStream(ByteArrayInputStream(gz)).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { JSONObject(it) }.map { o ->
                val taken = o.optLong("t")
                o.optJSONArray("f")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val f = arr.getJSONObject(i)
                        val b = f.getJSONArray("b")
                        val l = b.getDouble(0).toFloat(); val t = b.getDouble(1).toFloat()
                        faces += SmartIndex.FaceRow(
                            f.getString("id"), o.getString("k"), f.optString("p").ifEmpty { null },
                            android.graphics.RectF(l, t, l + b.getDouble(2).toFloat(), t + b.getDouble(3).toFloat()),
                            Base64.decode(f.getString("v"), Base64.NO_WRAP),
                            if (f.has("c")) Base64.decode(f.getString("c"), Base64.NO_WRAP) else null,
                            f.optDouble("q", 1.0).toFloat(), f.optString("fm").ifEmpty { null },
                        )
                    }
                }
                SmartIndex.Row(
                    o.getString("k"), o.getString("s"), o.optString("r").ifEmpty { null }, o.getString("p"), o.getString("n"),
                    o.optLong("z"), taken, SmartIndex.monthOf(taken),
                    if (o.has("la")) o.getDouble("la") else null, if (o.has("lo")) o.getDouble("lo") else null,
                    o.optString("pl").ifEmpty { null },
                    if (o.has("v")) Base64.decode(o.getString("v"), Base64.NO_WRAP) else null,
                    o.optString("m").ifEmpty { null }, o.getLong("u"), o.optInt("d") == 1,
                    o.optString("x").ifEmpty { null }, o.optString("fmo").ifEmpty { null },
                )
            }.toList()
        }
        return rows to faces
    }
}
