package app.redrive.smart

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.redrive.storage.Entry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The smart-search database on the phone: one row per photo/video with its int8 vector, date and
 * place. Rows are grouped by month ("shards") so they sync to GitHub in small pieces.
 */
class SmartIndex(context: Context) : SQLiteOpenHelper(context, "smart.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE items(
                key TEXT PRIMARY KEY, source TEXT NOT NULL, ref TEXT, path TEXT NOT NULL, name TEXT NOT NULL,
                size INTEGER NOT NULL DEFAULT 0, taken INTEGER NOT NULL DEFAULT 0, month TEXT NOT NULL,
                lat REAL, lon REAL, place TEXT, vec BLOB, model TEXT,
                updated INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX items_month ON items(month)")
        db.execSQL("CREATE TABLE shards(month TEXT PRIMARY KEY, sha TEXT, loaded INTEGER NOT NULL DEFAULT 0, last_used INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE geocache(cell TEXT PRIMARY KEY, place TEXT)")
        createV2(db, fresh = true)
        createV3(db)
    }

    /** v3: face quality + which model made each face, per-photo face-model stamp, and migration helpers. */
    private fun createV3(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE faces ADD COLUMN q REAL NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE faces ADD COLUMN model TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN fmodel TEXT")
        db.execSQL("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS hints(key TEXT NOT NULL, name TEXT NOT NULL)")
    }

    /** v2: text read from photos/docs, the deep-pass state, faces and people, and a full-text index. */
    private fun createV2(db: SQLiteDatabase, fresh: Boolean) {
        db.execSQL("ALTER TABLE items ADD COLUMN ocr TEXT")
        db.execSQL("ALTER TABLE items ADD COLUMN kind INTEGER NOT NULL DEFAULT 0")   // 0 photo/video, 1 document
        db.execSQL("ALTER TABLE items ADD COLUMN deep INTEGER NOT NULL DEFAULT 0")   // 0 pending, 1 done, 2 nothing to read
        db.execSQL(
            "CREATE TABLE faces(id TEXT PRIMARY KEY, key TEXT NOT NULL, person TEXT, x REAL, y REAL, w REAL, h REAL, " +
                "vec BLOB NOT NULL, crop BLOB, updated INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX faces_key ON faces(key)")
        db.execSQL("CREATE INDEX faces_person ON faces(person)")
        db.execSQL(
            "CREATE TABLE people(id TEXT PRIMARY KEY, name TEXT, centroid BLOB NOT NULL, count INTEGER NOT NULL DEFAULT 0, " +
                "cover TEXT, hidden INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL, dirty INTEGER NOT NULL DEFAULT 1)"
        )
        // unicode61 handles Hindi/accents; fall back to the simple tokenizer on builds without it.
        try {
            db.execSQL("CREATE VIRTUAL TABLE fts USING fts4(key, body, tokenize=unicode61)")
        } catch (_: Exception) {
            db.execSQL("CREATE VIRTUAL TABLE fts USING fts4(key, body)")
        }
        if (!fresh) db.execSQL("UPDATE items SET kind = 1 WHERE " + DOC_EXT.joinToString(" OR ") { "lower(name) LIKE '%.$it'" })
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) createV2(db, fresh = false)
        if (old < 3) createV3(db)
    }

    data class Row(
        val key: String, val source: String, val ref: String?, val path: String, val name: String, val size: Long,
        val taken: Long, val month: String, val lat: Double?, val lon: Double?, val place: String?,
        val vec: ByteArray?, val model: String?, val updated: Long, val deleted: Boolean,
        val ocr: String? = null,
        val faceModel: String? = null,
    ) {
        fun entry() = Entry(name, path, false, size, null, source, ref, taken, if (lat != null && lon != null) "$lat,$lon" else null)
    }

    companion object {
        val MEDIA = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "mp4", "mov", "mkv", "webm", "3gp", "m4v")
        fun isMedia(name: String) = name.substringAfterLast('.', "").lowercase() in MEDIA
        val DOC_EXT = setOf("pdf", "docx", "txt", "md", "csv", "json", "log")
        fun isDoc(name: String) = name.substringAfterLast('.', "").lowercase() in DOC_EXT

        /** Stable across phones: Telegram chat + message id, or the GitHub path. */
        fun keyOf(e: Entry): String = if (e.source == "gh") "gh:${e.path}" else {
            val parts = e.ref?.split(":").orEmpty()
            "${e.source}:${parts.getOrNull(0)}:${parts.getOrNull(1)}"
        }

        fun monthOf(ms: Long): String = if (ms <= 0) "0000-00" else SimpleDateFormat("yyyy-MM", Locale.US).format(Date(ms))

        fun quantize(v: FloatArray) = ByteArray(v.size) { (v[it] * 127f).roundToInt().coerceIn(-127, 127).toByte() }
    }

    private fun Cursor.row() = Row(
        getString(0), getString(1), getString(2), getString(3), getString(4), getLong(5), getLong(6), getString(7),
        if (isNull(8)) null else getDouble(8), if (isNull(9)) null else getDouble(9), getString(10),
        if (isNull(11)) null else getBlob(11), getString(12), getLong(13), getInt(14) == 1, getString(15), getString(16),
    )

    private val cols = "key, source, ref, path, name, size, taken, month, lat, lon, place, vec, model, updated, deleted, ocr, fmodel"

    private fun values(r: Row, dirty: Boolean) = ContentValues().apply {
        put("key", r.key); put("source", r.source); put("ref", r.ref); put("path", r.path); put("name", r.name)
        put("size", r.size); put("taken", r.taken); put("month", r.month)
        if (r.lat != null) put("lat", r.lat) else putNull("lat")
        if (r.lon != null) put("lon", r.lon) else putNull("lon")
        put("place", r.place); put("vec", r.vec); put("model", r.model); put("updated", r.updated)
        put("deleted", if (r.deleted) 1 else 0); put("dirty", if (dirty) 1 else 0)
        put("kind", if (isDoc(r.name)) 1 else 0)
        if (r.ocr != null) { put("ocr", r.ocr); put("deep", 1) }
        put("fmodel", r.faceModel)
    }

    fun get(key: String): Row? =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) it.row() else null }

    /** Brings rows in line with what the stores hold now: new media in, changed paths updated, gone ones tombstoned. */
    fun reconcile(entries: List<Entry>) {
        val now = System.currentTimeMillis()
        val media = entries.filter { !it.isDir && (isMedia(it.name) || isDoc(it.name)) }
        val seenSources = media.map { it.source }.toSet()
        val keys = HashSet<String>()
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (e in media) {
                val key = keyOf(e)
                keys += key
                val (lat, lon) = e.geo?.split(",")?.let { it.getOrNull(0)?.toDoubleOrNull() to it.getOrNull(1)?.toDoubleOrNull() } ?: (null to null)
                val old = get(key)
                if (old == null) {
                    db.insert("items", null, values(Row(key, e.source, e.ref, e.path, e.name, e.size, e.taken, monthOf(e.taken), lat, lon, null, null, null, now, false), true))
                } else if (old.path != e.path || old.ref != e.ref || old.deleted || (old.lat == null && lat != null)) {
                    db.update(
                        "items",
                        values(old.copy(path = e.path, name = e.name, ref = e.ref, size = e.size, lat = lat ?: old.lat, lon = lon ?: old.lon, deleted = false, updated = now), true),
                        "key=?", arrayOf(key),
                    )
                }
            }
            // Only tombstone stores that answered; an offline store must not look like "everything deleted".
            readableDatabase.rawQuery("SELECT key, source FROM items WHERE deleted=0", null).use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) in seenSources && c.getString(0) !in keys) {
                        db.execSQL("UPDATE items SET deleted=1, dirty=1, updated=? WHERE key=?", arrayOf<Any?>(now, c.getString(0)))
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Media still waiting for a vector (newest first, so recent photos become searchable first). */
    fun pending(limit: Int, model: String): List<Row> =
        readableDatabase.rawQuery(
            "SELECT $cols FROM items WHERE deleted=0 AND kind=0 AND (vec IS NULL OR model IS NULL OR model != ?) ORDER BY taken DESC LIMIT $limit",
            arrayOf(model),
        )
            .use { c -> buildList { while (c.moveToNext()) add(c.row()) } }

    fun pendingCount(model: String): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM items WHERE deleted=0 AND kind=0 AND (vec IS NULL OR model IS NULL OR model != ?)", arrayOf(model),
    ).use { it.moveToFirst(); it.getInt(0) }

    fun setVector(key: String, vec: ByteArray?, model: String) {
        writableDatabase.execSQL(
            "UPDATE items SET vec=?, model=?, updated=?, dirty=1 WHERE key=?",
            arrayOf<Any?>(vec ?: ByteArray(0), model, System.currentTimeMillis(), key),
        )
    }

    fun needingPlace(limit: Int): List<Row> =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE deleted=0 AND lat IS NOT NULL AND place IS NULL LIMIT $limit", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.row()) } }

    fun setPlace(key: String, place: String) {
        writableDatabase.execSQL("UPDATE items SET place=?, updated=?, dirty=1 WHERE key=?", arrayOf<Any?>(place, System.currentTimeMillis(), key))
    }

    fun cachedPlace(cell: String): String? =
        readableDatabase.rawQuery("SELECT place FROM geocache WHERE cell=?", arrayOf(cell)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun cachePlace(cell: String, place: String) {
        writableDatabase.insertWithOnConflict("geocache", null, ContentValues().apply { put("cell", cell); put("place", place) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ---- search ----

    class Candidate(val row: Row)

    /** Rows matching the hard filters (dates, place); vectors are scored by the caller. */
    fun candidates(where: List<String>, args: List<String>): List<Row> {
        val clause = (listOf("deleted=0") + where).joinToString(" AND ")
        return readableDatabase.rawQuery("SELECT $cols FROM items WHERE $clause", args.toTypedArray())
            .use { c -> buildList { while (c.moveToNext()) add(c.row()) } }
    }

    /** Distinct place words ("juhu", "mumbai", "india"…) so the query parser can spot them. */
    fun placeWords(): Set<String> =
        readableDatabase.rawQuery("SELECT DISTINCT place FROM items WHERE place IS NOT NULL", null).use { c ->
            buildSet { while (c.moveToNext()) c.getString(0).split(",").map { it.trim().lowercase() }.filter { it.length > 2 }.forEach(::add) }
        }

    data class Counts(val media: Int, val understood: Int)

    fun counts(model: String): Counts = readableDatabase.rawQuery(
        "SELECT COUNT(*), COALESCE(SUM(CASE WHEN vec IS NOT NULL AND model = ? THEN 1 ELSE 0 END), 0) FROM items WHERE deleted=0", arrayOf(model),
    ).use { it.moveToFirst(); Counts(it.getInt(0), it.getInt(1)) }

    // ---- shards (GitHub sync) ----

    fun dirtyMonths(): List<String> =
        readableDatabase.rawQuery("SELECT DISTINCT month FROM items WHERE dirty=1", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun rowsOfMonth(month: String): List<Row> =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE month=?", arrayOf(month)).use { c -> buildList { while (c.moveToNext()) add(c.row()) } }

    fun clearDirty(month: String) = writableDatabase.execSQL("UPDATE items SET dirty=0 WHERE month=?", arrayOf<Any?>(month))

    /** Merges rows from a remote shard: newer `updated` wins, but never over unsynced local edits. */
    fun merge(rows: List<Row>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in rows) {
                val local = readableDatabase.rawQuery("SELECT updated, dirty FROM items WHERE key=?", arrayOf(r.key))
                    .use { if (it.moveToFirst()) it.getLong(0) to (it.getInt(1) == 1) else null }
                if (local == null) { db.insert("items", null, values(r, false)); indexText(r.key, r.name, r.ocr) }
                else if (r.updated > local.first && !local.second) { db.update("items", values(r, false), "key=?", arrayOf(r.key)); indexText(r.key, r.name, r.ocr) }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    data class Shard(val month: String, val sha: String?, val loaded: Boolean, val lastUsed: Long)

    fun shards(): List<Shard> = readableDatabase.rawQuery("SELECT month, sha, loaded, last_used FROM shards", null)
        .use { c -> buildList { while (c.moveToNext()) add(Shard(c.getString(0), c.getString(1), c.getInt(2) == 1, c.getLong(3))) } }

    fun setShard(month: String, sha: String?, loaded: Boolean) {
        writableDatabase.execSQL(
            "INSERT INTO shards(month, sha, loaded, last_used) VALUES(?,?,?,?) ON CONFLICT(month) DO UPDATE SET sha=excluded.sha, loaded=excluded.loaded",
            arrayOf<Any?>(month, sha, if (loaded) 1 else 0, System.currentTimeMillis()),
        )
    }

    fun touchShards(months: Collection<String>) {
        val now = System.currentTimeMillis()
        months.forEach { writableDatabase.execSQL("UPDATE shards SET last_used=? WHERE month=?", arrayOf<Any?>(now, it)) }
    }

    /**
     * Keeps the phone light: months older than [keepMs] that are safely on GitHub and weren't searched
     * recently are dropped locally (they come back on demand). Without GitHub nothing is dropped.
     */
    fun evict(keepMs: Long) {
        val cutoff = monthOf(System.currentTimeMillis() - keepMs)
        val stale = System.currentTimeMillis() - keepMs
        for (s in shards()) {
            if (s.month < cutoff && s.loaded && s.sha != null && s.lastUsed < stale) {
                val dirty = readableDatabase.rawQuery("SELECT 1 FROM items WHERE month=? AND dirty=1 LIMIT 1", arrayOf(s.month)).use { it.moveToFirst() }
                if (!dirty) {
                    writableDatabase.execSQL("DELETE FROM items WHERE month=?", arrayOf<Any?>(s.month))
                    setShard(s.month, s.sha, false)
                }
            }
        }
    }

    // ---- deep pass: text + faces ----

    /** Photos and documents whose text/faces haven't been read yet, newest first. */
    fun deepPending(limit: Int): List<Row> =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE deleted=0 AND deep=0 ORDER BY taken DESC LIMIT $limit", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.row()) } }

    /** Photos already read for text but not yet faced by [model] (new install of the face model, or a re-scan). */
    fun facePending(limit: Int, model: String): List<Row> =
        readableDatabase.rawQuery(
            "SELECT $cols FROM items WHERE deleted=0 AND kind=0 AND deep=1 AND (fmodel IS NULL OR fmodel != ?) ORDER BY taken DESC LIMIT $limit",
            arrayOf(model),
        ).use { c -> buildList { while (c.moveToNext()) add(c.row()) } }

    fun facePendingCount(model: String): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM items WHERE deleted=0 AND kind=0 AND deep=1 AND (fmodel IS NULL OR fmodel != ?)", arrayOf(model),
        ).use { it.moveToFirst(); it.getInt(0) }

    /** Marks a photo as faced by [model] (also when it has no faces). */
    fun setFaced(key: String, model: String) =
        writableDatabase.execSQL("UPDATE items SET fmodel=?, dirty=1, updated=? WHERE key=?", arrayOf<Any?>(model, System.currentTimeMillis(), key))

    fun deepPendingCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM items WHERE deleted=0 AND deep=0", null).use { it.moveToFirst(); it.getInt(0) }

    /** [state]: 1 = read, 2 = nothing to read (video, too big, no source). */
    fun setDeep(key: String, name: String, ocr: String?, state: Int, faceModel: String? = null) {
        writableDatabase.execSQL(
            "UPDATE items SET ocr=?, deep=?, updated=?, dirty=1, fmodel=COALESCE(?, fmodel) WHERE key=?",
            arrayOf<Any?>(ocr, state, System.currentTimeMillis(), faceModel, key),
        )
        indexText(key, name, ocr)
    }

    private fun indexText(key: String, name: String, ocr: String?) {
        writableDatabase.execSQL("DELETE FROM fts WHERE key=?", arrayOf(key))
        if (!ocr.isNullOrBlank()) writableDatabase.execSQL("INSERT INTO fts(key, body) VALUES(?,?)", arrayOf(key, name + "\n" + ocr))
    }

    /** Exact words inside photos/documents. Returns key -> snippet with the match in [brackets]. */
    fun textSearch(query: String, limit: Int = 100): Map<String, String> {
        val terms = query.lowercase().split(Regex("\\s+")).map { it.replace(Regex("[^\\p{L}\\p{N}]"), "") }.filter { it.length >= 2 }
        if (terms.isEmpty()) return emptyMap()
        val match = terms.joinToString(" ") { "$it*" }
        return runCatching {
            readableDatabase.rawQuery(
                "SELECT key, snippet(fts, '[', ']', '…', 1, 10) FROM fts WHERE fts MATCH ? LIMIT $limit", arrayOf(match),
            ).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1).replace('\n', ' ')) } }
        }.getOrDefault(emptyMap())
    }

    fun rowsByKeys(keys: Collection<String>): List<Row> = keys.chunked(400).flatMap { chunk ->
        readableDatabase.rawQuery(
            "SELECT $cols FROM items WHERE deleted=0 AND key IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray(),
        ).use { c -> buildList { while (c.moveToNext()) add(c.row()) } }
    }

    // ---- faces & people ----

    data class Person(val id: String, val name: String?, val count: Int, val cover: ByteArray?, val hidden: Boolean)
    data class FaceRow(
        val id: String, val key: String, val person: String?, val box: android.graphics.RectF, val vec: ByteArray, val crop: ByteArray?,
        val q: Float = 1f, val model: String? = null,
    )

    fun floats(b: ByteArray): FloatArray {
        val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.size / 4) { bb.getFloat() }
    }

    fun bytes(f: FloatArray): ByteArray {
        val bb = java.nio.ByteBuffer.allocate(f.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        f.forEach { bb.putFloat(it) }
        return bb.array()
    }

    /** int8 face vector back to a unit-length float vector. */
    fun unquantize(v: ByteArray): FloatArray {
        val f = FloatArray(v.size) { v[it] / 127f }
        val n = kotlin.math.sqrt(f.fold(0f) { a, x -> a + x * x }).coerceAtLeast(1e-6f)
        return FloatArray(f.size) { f[it] / n }
    }

    // -- primitives the clusterer uses --

    class PersonState(val id: String, var name: String?, var hidden: Boolean, var count: Int, val sum: FloatArray, val ex: MutableList<Pair<Float, FloatArray>>)

    /** Everyone with their running sum and their K best-quality faces, for [model]. */
    fun loadPeopleForClustering(model: String, k: Int): MutableMap<String, PersonState> {
        val out = LinkedHashMap<String, PersonState>()
        val db = readableDatabase
        db.rawQuery("SELECT id, name, hidden, count FROM people", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = PersonState(c.getString(0), c.getString(1), c.getInt(2) == 1, 0, FloatArray(0), mutableListOf())
        }
        db.rawQuery("SELECT person, q, vec FROM faces WHERE person IS NOT NULL AND model=? ORDER BY person, q DESC", arrayOf(model)).use { c ->
            while (c.moveToNext()) {
                val p = out[c.getString(0)] ?: continue
                val v = unquantize(c.getBlob(2))
                val sum = if (p.sum.isEmpty()) FloatArray(v.size).also { out[p.id] = PersonState(p.id, p.name, p.hidden, p.count, it, p.ex) } else p.sum
                val st = out[p.id]!!
                for (i in v.indices) st.sum[i] += v[i]
                st.count++
                if (st.ex.size < k) st.ex += c.getFloat(1) to v
            }
        }
        // Persons without faces of this model are stale; drop them.
        out.entries.removeAll { it.value.count == 0 }
        return out
    }

    fun insertFace(id: String, key: String, person: String?, box: android.graphics.RectF, vec: FloatArray, crop: ByteArray?, q: Float, model: String) {
        writableDatabase.insert("faces", null, ContentValues().apply {
            put("id", id); put("key", key); put("person", person)
            put("x", box.left); put("y", box.top); put("w", box.width()); put("h", box.height())
            put("vec", quantize(vec)); put("crop", crop); put("q", q); put("model", model); put("updated", System.currentTimeMillis())
        })
        writableDatabase.execSQL("UPDATE items SET dirty=1 WHERE key=?", arrayOf(key))
    }

    /** First face of a new person: the person row must exist before the face that points at it. */
    fun insertFaceAfterPerson(personId: String, vec: FloatArray, faceId: String, key: String, box: android.graphics.RectF, crop: ByteArray?, q: Float, model: String) {
        savePerson(personId, vec, 1, isNew = true)
        insertFace(faceId, key, personId, box, vec, crop, q, model)
    }

    fun savePerson(id: String, centroid: FloatArray, count: Int, isNew: Boolean) {
        val norm = kotlin.math.sqrt(centroid.fold(0f) { a, x -> a + x * x }).coerceAtLeast(1e-6f)
        val unit = FloatArray(centroid.size) { centroid[it] / norm }
        val now = System.currentTimeMillis()
        if (isNew) writableDatabase.insert("people", null, ContentValues().apply {
            put("id", id); put("centroid", bytes(unit)); put("count", count); put("updated", now); put("dirty", 1)
        }) else writableDatabase.execSQL("UPDATE people SET centroid=?, count=?, updated=?, dirty=1 WHERE id=?", arrayOf<Any?>(bytes(unit), count, now, id))
    }

    fun movePersonFaces(from: String, into: String) {
        writableDatabase.execSQL("UPDATE faces SET person=? WHERE person=?", arrayOf(into, from))
        writableDatabase.execSQL("UPDATE items SET dirty=1 WHERE key IN (SELECT key FROM faces WHERE person=?)", arrayOf(into))
        writableDatabase.execSQL("DELETE FROM people WHERE id=?", arrayOf(from))
    }

    fun setFacePerson(faceId: String, person: String) {
        writableDatabase.execSQL("UPDATE faces SET person=? WHERE id=?", arrayOf(person, faceId))
        writableDatabase.execSQL("UPDATE items SET dirty=1 WHERE key=(SELECT key FROM faces WHERE id=?)", arrayOf(faceId))
    }

    /** Faces too poor to start a person: kept, unlabelled, and re-tried against people as they grow. */
    fun unsureFaces(model: String): List<Triple<String, FloatArray, Float>> =
        readableDatabase.rawQuery("SELECT id, vec, q FROM faces WHERE person IS NULL AND model=?", arrayOf(model)).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getString(0), unquantize(c.getBlob(1)), c.getFloat(2))) }
        }

    fun facesOf(key: String): List<FaceRow> =
        readableDatabase.rawQuery("SELECT id, key, person, x, y, w, h, vec, crop, q, model FROM faces WHERE key=?", arrayOf(key)).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    FaceRow(
                        c.getString(0), c.getString(1), c.getString(2),
                        android.graphics.RectF(c.getFloat(3), c.getFloat(4), c.getFloat(3) + c.getFloat(5), c.getFloat(4) + c.getFloat(6)),
                        c.getBlob(7), if (c.isNull(8)) null else c.getBlob(8), c.getFloat(9), c.getString(10),
                    )
                )
            }
        }

    /** Wipes faces and people (keeping the names as hints) so every photo is faced again, e.g. after a model change. */
    fun resetFaces() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM hints")
            db.execSQL(
                "INSERT INTO hints(key, name) SELECT DISTINCT f.key, p.name FROM faces f JOIN people p ON p.id=f.person WHERE p.name IS NOT NULL"
            )
            db.execSQL("DELETE FROM faces")
            db.execSQL("DELETE FROM people")
            db.execSQL("UPDATE items SET fmodel=NULL, dirty=1")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Cheap check: has the face model changed since faces were last made? (Used to start a full re-scan once.) */
    fun faceModelChanged(model: String): Boolean {
        val cur = readableDatabase.rawQuery("SELECT v FROM meta WHERE k='face_model'", null).use { if (it.moveToFirst()) it.getString(0) else null }
        return cur != model
    }

    /** True (and resets) when the face model changed since the faces were made. */
    fun ensureFaceModel(model: String): Boolean {
        val db = writableDatabase
        val cur = db.rawQuery("SELECT v FROM meta WHERE k='face_model'", null).use { if (it.moveToFirst()) it.getString(0) else null }
        if (cur == model) return false
        if (cur != null || db.rawQuery("SELECT 1 FROM faces LIMIT 1", null).use { it.moveToFirst() }) resetFaces()
        db.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES('face_model', ?)", arrayOf(model))
        return true
    }

    /** Names given before a re-scan come back: a new group takes a name when most of its photos had it. */
    fun applyNameHints() {
        val db = writableDatabase
        val hints = db.rawQuery("SELECT key, name FROM hints", null).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
        if (hints.isEmpty()) return
        val used = mutableSetOf<String>()
        people(includeHidden = true).filter { it.name != null }.forEach { used += it.name!! }
        for (p in people(includeHidden = true).filter { it.name == null }) {
            val keys = db.rawQuery("SELECT DISTINCT key FROM faces WHERE person=?", arrayOf(p.id)).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            val tally = keys.mapNotNull { hints[it] }.groupingBy { it }.eachCount()
            val top = tally.maxByOrNull { it.value } ?: continue
            if (top.key in used) continue
            if (top.value >= 2 || (keys.size <= 2 && top.value >= 1)) {
                if (top.value * 10 >= tally.values.sum() * 6) { renamePerson(p.id, top.key); used += top.key }
            }
        }
    }

    fun clearHints() = writableDatabase.execSQL("DELETE FROM hints")

    fun meta(k: String): String? = readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }
    fun setMeta(k: String, v: String?) {
        if (v == null) writableDatabase.execSQL("DELETE FROM meta WHERE k=?", arrayOf(k))
        else writableDatabase.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)", arrayOf(k, v))
    }

    /** Everyone found so far, named first then by photo count; the cover is their clearest face. */
    fun people(includeHidden: Boolean = false): List<Person> =
        readableDatabase.rawQuery(
            "SELECT p.id, p.name, (SELECT COUNT(DISTINCT key) FROM faces f WHERE f.person=p.id), " +
                "(SELECT crop FROM faces f WHERE f.person=p.id ORDER BY q DESC LIMIT 1), p.hidden " +
                "FROM people p ${if (includeHidden) "" else "WHERE p.hidden=0"}",
            null,
        ).use { c ->
            buildList { while (c.moveToNext()) add(Person(c.getString(0), c.getString(1), c.getInt(2), if (c.isNull(3)) null else c.getBlob(3), c.getInt(4) == 1)) }
        }.filter { it.count > 0 }.sortedWith(compareByDescending<Person> { it.name != null }.thenByDescending { it.count })

    fun person(id: String): Person? = people(includeHidden = true).firstOrNull { it.id == id }

    fun photosOf(person: String): List<Row> {
        val keys = readableDatabase.rawQuery("SELECT DISTINCT key FROM faces WHERE person=?", arrayOf(person))
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        return rowsByKeys(keys).sortedByDescending { it.taken }
    }

    fun renamePerson(id: String, name: String?) =
        writableDatabase.execSQL("UPDATE people SET name=?, updated=?, dirty=1 WHERE id=?", arrayOf<Any?>(name?.trim()?.ifBlank { null }, System.currentTimeMillis(), id))

    fun hidePerson(id: String, hidden: Boolean) =
        writableDatabase.execSQL("UPDATE people SET hidden=?, updated=?, dirty=1 WHERE id=?", arrayOf<Any?>(if (hidden) 1 else 0, System.currentTimeMillis(), id))

    /** User-driven merge ("same person as…"): moves every face and blends their averages. */
    fun mergePeople(from: String, into: String) {
        val db = writableDatabase
        fun load(id: String) = db.rawQuery("SELECT centroid, count FROM people WHERE id=?", arrayOf(id)).use { c -> if (c.moveToFirst()) floats(c.getBlob(0)) to c.getInt(1) else null }
        val a = load(from) ?: return
        val b = load(into) ?: return
        val n = (a.second + b.second).coerceAtLeast(1)
        val mean = FloatArray(b.first.size) { (a.first.getOrElse(it) { 0f } * a.second + b.first[it] * b.second) / n }
        db.beginTransaction()
        try {
            movePersonFaces(from, into)
            savePerson(into, mean, n, isNew = false)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** lowercase name -> person ids, for the search parser ("mom", "rahul"). */
    fun peopleNames(): Map<String, List<String>> =
        readableDatabase.rawQuery("SELECT id, name FROM people WHERE name IS NOT NULL", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(1).trim().lowercase() to c.getString(0)) }
        }.groupBy({ it.first }, { it.second })

    // ---- sync helpers for faces/people (only ever sent encrypted) ----

    fun facesOfMonth(month: String): List<FaceRow> =
        readableDatabase.rawQuery(
            "SELECT f.id, f.key, f.person, f.x, f.y, f.w, f.h, f.vec, f.crop, f.q, f.model FROM faces f JOIN items i ON i.key=f.key WHERE i.month=?", arrayOf(month),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    FaceRow(
                        c.getString(0), c.getString(1), c.getString(2),
                        android.graphics.RectF(c.getFloat(3), c.getFloat(4), c.getFloat(3) + c.getFloat(5), c.getFloat(4) + c.getFloat(6)),
                        c.getBlob(7), if (c.isNull(8)) null else c.getBlob(8), c.getFloat(9), c.getString(10),
                    )
                )
            }
        }

    /** Only faces made by the same face model are usable here; others are ignored (they'd be re-faced anyway). */
    fun importFaces(faces: List<FaceRow>, model: String) {
        val db = writableDatabase
        faces.filter { it.model == model }.forEach { f ->
            db.insertWithOnConflict("faces", null, ContentValues().apply {
                put("id", f.id); put("key", f.key); put("person", f.person)
                put("x", f.box.left); put("y", f.box.top); put("w", f.box.width()); put("h", f.box.height())
                put("vec", f.vec); put("crop", f.crop); put("q", f.q); put("model", f.model); put("updated", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    data class PersonRecord(val id: String, val name: String?, val centroid: ByteArray, val count: Int, val cover: String?, val hidden: Boolean, val updated: Long)

    fun peopleRecords(): List<PersonRecord> =
        readableDatabase.rawQuery("SELECT id, name, centroid, count, cover, hidden, updated FROM people", null).use { c ->
            buildList { while (c.moveToNext()) add(PersonRecord(c.getString(0), c.getString(1), c.getBlob(2), c.getInt(3), c.getString(4), c.getInt(5) == 1, c.getLong(6))) }
        }

    fun peopleDirty(): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM people WHERE dirty=1 LIMIT 1", null).use { it.moveToFirst() }

    fun clearPeopleDirty() = writableDatabase.execSQL("UPDATE people SET dirty=0")

    /** Newer record wins (names given on another phone come across). */
    fun importPeople(list: List<PersonRecord>) {
        val db = writableDatabase
        list.forEach { p ->
            val localUpdated = db.rawQuery("SELECT updated FROM people WHERE id=?", arrayOf(p.id)).use { if (it.moveToFirst()) it.getLong(0) else null }
            if (localUpdated == null || p.updated > localUpdated) {
                db.insertWithOnConflict("people", null, ContentValues().apply {
                    put("id", p.id); put("name", p.name); put("centroid", p.centroid); put("count", p.count)
                    put("cover", p.cover); put("hidden", if (p.hidden) 1 else 0); put("updated", p.updated); put("dirty", 0)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    fun markAllDirty() {
        writableDatabase.execSQL("UPDATE items SET dirty=1")
        writableDatabase.execSQL("UPDATE people SET dirty=1")
    }
}

