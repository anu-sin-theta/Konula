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
class SmartIndex(context: Context) : SQLiteOpenHelper(context, "smart.db", null, 1) {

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
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}

    data class Row(
        val key: String, val source: String, val ref: String?, val path: String, val name: String, val size: Long,
        val taken: Long, val month: String, val lat: Double?, val lon: Double?, val place: String?,
        val vec: ByteArray?, val model: String?, val updated: Long, val deleted: Boolean,
    ) {
        fun entry() = Entry(name, path, false, size, null, source, ref, taken, if (lat != null && lon != null) "$lat,$lon" else null)
    }

    companion object {
        val MEDIA = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "mp4", "mov", "mkv", "webm", "3gp", "m4v")
        fun isMedia(name: String) = name.substringAfterLast('.', "").lowercase() in MEDIA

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
        if (isNull(11)) null else getBlob(11), getString(12), getLong(13), getInt(14) == 1,
    )

    private val cols = "key, source, ref, path, name, size, taken, month, lat, lon, place, vec, model, updated, deleted"

    private fun values(r: Row, dirty: Boolean) = ContentValues().apply {
        put("key", r.key); put("source", r.source); put("ref", r.ref); put("path", r.path); put("name", r.name)
        put("size", r.size); put("taken", r.taken); put("month", r.month)
        if (r.lat != null) put("lat", r.lat) else putNull("lat")
        if (r.lon != null) put("lon", r.lon) else putNull("lon")
        put("place", r.place); put("vec", r.vec); put("model", r.model); put("updated", r.updated)
        put("deleted", if (r.deleted) 1 else 0); put("dirty", if (dirty) 1 else 0)
    }

    fun get(key: String): Row? =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) it.row() else null }

    /** Brings rows in line with what the stores hold now: new media in, changed paths updated, gone ones tombstoned. */
    fun reconcile(entries: List<Entry>) {
        val now = System.currentTimeMillis()
        val media = entries.filter { !it.isDir && isMedia(it.name) }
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
            "SELECT $cols FROM items WHERE deleted=0 AND (vec IS NULL OR model IS NULL OR model != ?) ORDER BY taken DESC LIMIT $limit",
            arrayOf(model),
        )
            .use { c -> buildList { while (c.moveToNext()) add(c.row()) } }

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
                if (local == null) db.insert("items", null, values(r, false))
                else if (r.updated > local.first && !local.second) db.update("items", values(r, false), "key=?", arrayOf(r.key))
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
}
