package app.redrive.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Local SQLite cache: searchable copy of the remote tree + record of which gallery items are synced. */
class LocalIndex(context: Context) : SQLiteOpenHelper(context, "index.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        createFiles(db)
        db.execSQL("CREATE TABLE synced(media_key INTEGER PRIMARY KEY, path TEXT NOT NULL)")
        createSyncedDocs(db)
    }

    /** Files from user-chosen folders; the key includes size + mtime so edited files upload again. */
    private fun createSyncedDocs(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS synced_docs(doc_key TEXT PRIMARY KEY, path TEXT NOT NULL)")
    }

    private fun createFiles(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE files(id TEXT PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, is_dir INTEGER NOT NULL, " +
                "size INTEGER NOT NULL, sha TEXT, source TEXT NOT NULL, ref TEXT)"
        )
        db.execSQL("CREATE INDEX files_path ON files(path)")
    }

    /** `files` is only a cache (rebuilt from the backends); `synced` must survive upgrades. */
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL("DROP TABLE IF EXISTS files")
            createFiles(db)
        }
        if (old < 3) createSyncedDocs(db)
    }

    private fun values(e: Entry) = ContentValues().apply {
        put("id", e.id); put("path", e.path); put("name", e.name); put("is_dir", if (e.isDir) 1 else 0)
        put("size", e.size); put("sha", e.sha); put("source", e.source); put("ref", e.ref)
    }

    fun replaceAll(entries: List<Entry>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("files", null, null)
            entries.forEach { db.insertWithOnConflict("files", null, values(it), SQLiteDatabase.CONFLICT_REPLACE) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun upsert(e: Entry) {
        writableDatabase.insertWithOnConflict("files", null, values(e), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Case-insensitive substring match on the full path (so folder names match too). */
    fun search(query: String, limit: Int = 200): List<Entry> {
        val like = "%" + query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        readableDatabase.rawQuery(
            "SELECT path, name, is_dir, size, sha, source, ref FROM files WHERE path LIKE ? ESCAPE '\\' " +
                "ORDER BY is_dir DESC, name COLLATE NOCASE LIMIT ?",
            arrayOf(like, limit.toString()),
        ).use { c ->
            val out = mutableListOf<Entry>()
            while (c.moveToNext()) {
                out += Entry(c.getString(1), c.getString(0), c.getInt(2) == 1, c.getLong(3), c.getString(4), c.getString(5), c.getString(6))
            }
            return out
        }
    }

    private fun rows(sql: String, args: Array<String>): List<Entry> =
        readableDatabase.rawQuery(sql, args).use { c ->
            val out = mutableListOf<Entry>()
            while (c.moveToNext()) {
                out += Entry(c.getString(1), c.getString(0), c.getInt(2) == 1, c.getLong(3), c.getString(4), c.getString(5), c.getString(6))
            }
            out
        }

    /** Every file with one of these extensions, anywhere in the drive (powers the category chips). */
    fun byExtensions(exts: Collection<String>, limit: Int = 1000): List<Entry> {
        if (exts.isEmpty()) return emptyList()
        val where = exts.joinToString(" OR ") { "lower(name) LIKE ?" }
        return rows(
            "SELECT path, name, is_dir, size, sha, source, ref FROM files WHERE is_dir=0 AND ($where) " +
                "ORDER BY name COLLATE NOCASE LIMIT $limit",
            exts.map { "%.$it" }.toTypedArray(),
        )
    }

    data class SourceStat(val source: String, val files: Int, val bytes: Long)

    fun stats(): List<SourceStat> =
        readableDatabase.rawQuery("SELECT source, COUNT(*), COALESCE(SUM(size), 0) FROM files WHERE is_dir=0 GROUP BY source", null)
            .use { c ->
                val out = mutableListOf<SourceStat>()
                while (c.moveToNext()) out += SourceStat(c.getString(0), c.getInt(1), c.getLong(2))
                out
            }

    fun isDocSynced(key: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM synced_docs WHERE doc_key=?", arrayOf(key)).use { it.moveToFirst() }

    fun markDocSynced(key: String, path: String) {
        writableDatabase.insertWithOnConflict(
            "synced_docs", null,
            ContentValues().apply { put("doc_key", key); put("path", path) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun syncedDocCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM synced_docs", null).use { it.moveToFirst(); it.getInt(0) }

    fun isSynced(key: Long): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM synced WHERE media_key=?", arrayOf(key.toString())).use { it.moveToFirst() }

    fun markSynced(key: Long, path: String) {
        writableDatabase.insertWithOnConflict(
            "synced", null,
            ContentValues().apply { put("media_key", key); put("path", path) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun syncedCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM synced", null).use { it.moveToFirst(); it.getInt(0) }

    fun clear() {
        writableDatabase.apply { delete("files", null, null); delete("synced", null, null); delete("synced_docs", null, null) }
    }
}
