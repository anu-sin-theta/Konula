package app.redrive.storage

import android.webkit.MimeTypeMap
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File

class NoStorageException(message: String) : Exception(message)

/**
 * Presents GitHub + the two Telegram channels as one drive. Folder trees are merged;
 * uploads are routed by type and size; deletes/downloads go to the backend that owns the entry.
 */
class Router(
    private val gh: StorageBackend?,
    private val tgMedia: StorageBackend?,
    private val tgDocs: StorageBackend?,
) : StorageBackend {

    override val id = "router"
    private val all = listOfNotNull(gh, tgMedia, tgDocs)

    companion object {
        const val GH_MAX = 20L * 1024 * 1024
        const val TG_MAX = 2_000_000_000L
        private const val SMALL_TEXT_MAX = 1L * 1024 * 1024
        private val TEXT_EXT = setOf(
            "txt", "md", "json", "yaml", "yml", "toml", "xml", "csv", "log", "kt", "java", "py", "js", "ts",
            "tsx", "jsx", "html", "css", "sh", "c", "h", "cpp", "go", "rs", "sql", "gradle", "kts",
        )
    }

    private fun isMedia(ext: String): Boolean {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: return false
        return mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
    }

    /** Media -> Telegram Media; small text/code -> GitHub (versioned); everything else -> Telegram Docs. */
    fun pick(path: String, size: Long): StorageBackend? {
        val ext = path.substringAfterLast('.', "").lowercase()
        return when {
            isMedia(ext) && tgMedia != null && size <= TG_MAX -> tgMedia
            ext in TEXT_EXT && size <= SMALL_TEXT_MAX && gh != null -> gh
            tgDocs != null && size <= TG_MAX -> tgDocs
            gh != null && size <= GH_MAX -> gh
            else -> null
        }
    }

    fun canStore(path: String, size: Long) = pick(path, size) != null

    private suspend fun <T> gather(block: suspend (StorageBackend) -> List<T>): List<T> = coroutineScope {
        val results = all.map { b -> async { runCatching { block(b) } } }.map { it.await() }
        // One backend being offline shouldn't hide the others; fail only if every one failed.
        if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
        results.flatMap { it.getOrNull().orEmpty() }
    }

    private fun merge(entries: List<Entry>): List<Entry> {
        val dirs = entries.filter { it.isDir }.distinctBy { it.path }.map { it.copy(source = "", sha = null, ref = null) }
        return dirs + entries.filter { !it.isDir }
    }

    override suspend fun list(path: String) =
        merge(gather { it.list(path) })
            .sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })

    override suspend fun tree() = merge(gather { it.tree() })

    override suspend fun upload(path: String, file: File) {
        val target = pick(path, file.length())
            ?: throw NoStorageException(
                if (all.isEmpty()) "Nothing is connected" else "No connected storage can hold this file (limits: GitHub 20 MB, Telegram 2 GB)"
            )
        target.upload(path, file)
    }

    override suspend fun mkdir(path: String) {
        // Folder trees are merged across backends, so recording it in one place is enough.
        (tgDocs ?: tgMedia ?: gh ?: throw NoStorageException("Nothing is connected")).mkdir(path)
    }

    override suspend fun delete(entry: Entry) {
        if (entry.isDir) {
            val failures = all.mapNotNull { b -> runCatching { b.delete(entry) }.exceptionOrNull() }
            if (failures.isNotEmpty()) throw failures.first()
        } else {
            (all.firstOrNull { it.id == entry.source } ?: throw NoStorageException("Storage for this file is not connected")).delete(entry)
        }
    }

    override suspend fun rename(entry: Entry, newPath: String) {
        (all.firstOrNull { it.id == entry.source } ?: throw NoStorageException("Storage for this file is not connected")).rename(entry, newPath)
    }

    override suspend fun download(entry: Entry, dest: File) {
        (all.firstOrNull { it.id == entry.source } ?: throw NoStorageException("Storage for this file is not connected")).download(entry, dest)
    }
}
