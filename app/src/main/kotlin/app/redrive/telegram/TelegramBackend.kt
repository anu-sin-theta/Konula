package app.redrive.telegram

import app.redrive.storage.Entry
import app.redrive.storage.StorageBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * One private Telegram channel as a drive. Folders are virtual and live in the messages themselves,
 * so there is no separate index to keep in sync and any device can rebuild the tree:
 *  - a file is a document whose caption is `path:Folder/Sub/name.ext`
 *  - an empty folder is a text message `folder:Folder/Sub`
 */
class TelegramBackend(override val id: String, private val chatId: Long) : StorageBackend {

    private class Scan(val files: List<Entry>, val folders: Set<String>, val markers: Map<String, Long>)

    @Volatile private var cache: Scan? = null

    private class FileInfo(val caption: String, val name: String, val file: TdApi.File, val thumb: Int = 0)

    private fun fileInfo(m: TdApi.Message): FileInfo? = when (val c = m.content) {
        is TdApi.MessageDocument ->
            FileInfo(c.caption.text, c.document.fileName, c.document.document, c.document.thumbnail?.file?.id ?: 0)
        is TdApi.MessageVideo -> FileInfo(c.caption.text, c.video.fileName, c.video.video, c.video.thumbnail?.file?.id ?: 0)
        is TdApi.MessageAudio ->
            FileInfo(c.caption.text, c.audio.fileName, c.audio.audio, c.audio.albumCoverThumbnail?.file?.id ?: 0)
        is TdApi.MessageAnimation ->
            FileInfo(c.caption.text, c.animation.fileName, c.animation.animation, c.animation.thumbnail?.file?.id ?: 0)
        is TdApi.MessagePhoto -> c.photo.sizes.lastOrNull()?.let {
            FileInfo(c.caption.text, "photo_${m.id}.jpg", it.photo, c.photo.sizes.first().photo.id)
        }
        else -> null
    }

    private fun parsePath(caption: String): String? =
        caption.lineSequence().firstOrNull { it.startsWith("path:") }
            ?.removePrefix("path:")?.trim()?.trim('/')?.takeIf { it.isNotEmpty() }

    private suspend fun scan(): Scan {
        val files = mutableListOf<Entry>()
        val folders = HashSet<String>()
        val markers = HashMap<String, Long>()
        var from = 0L
        while (true) {
            // TDLib may return fewer than `limit` messages per call; only an empty page means the end.
            val msgs = Telegram.callRetry(TdApi.GetChatHistory(chatId, from, 0, 100, false)).messages
            if (msgs.isEmpty()) break
            for (m in msgs) {
                val c = m.content
                if (c is TdApi.MessageText) {
                    val t = c.text.text
                    if (t.startsWith("folder:")) {
                        val p = t.removePrefix("folder:").trim().trim('/')
                        if (p.isNotEmpty()) { folders += p; markers[p] = m.id }
                    }
                    continue
                }
                val info = fileInfo(m) ?: continue
                val path = parsePath(info.caption) ?: "Unsorted/${info.name}"
                val size = info.file.size.takeIf { it > 0 } ?: info.file.expectedSize
                val lines = info.caption.lineSequence()
                val taken = lines.firstOrNull { it.startsWith("taken:") }?.removePrefix("taken:")?.trim()?.toLongOrNull()
                    ?: (m.date * 1000L)
                val geo = info.caption.lineSequence().firstOrNull { it.startsWith("geo:") }?.removePrefix("geo:")?.trim()
                files += Entry(
                    path.substringAfterLast('/'), path, false, size, null, id,
                    "$chatId:${m.id}:${info.file.id}:${info.thumb}", taken, geo,
                )
            }
            from = msgs.last().id
        }
        (files.map { it.path } + folders).forEach { p ->
            var parent = p.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) { folders += parent; parent = parent.substringBeforeLast('/', "") }
        }
        return Scan(files, folders, markers).also { cache = it }
    }

    private suspend fun scanned() = cache ?: scan()

    private fun Scan.asEntries(): List<Entry> =
        folders.map { Entry(it.substringAfterLast('/'), it, true, source = id) } + files

    override suspend fun tree(): List<Entry> = scan().asEntries()

    override suspend fun list(path: String): List<Entry> {
        val dir = path.trim('/')
        return scanned().asEntries()
            .filter { it.path.substringBeforeLast('/', "") == dir }
            .sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    override suspend fun upload(path: String, file: File) {
        val p = path.trim('/')
        val old = scanned().files.firstOrNull { it.path == p }
        val thumb = withContext(Dispatchers.IO) { Thumbnails.make(file) }
        // When and where it was shot travels in the caption, so smart search works from any phone.
        val meta = withContext(Dispatchers.IO) { app.redrive.smart.MediaMeta.read(file) }
        val caption = buildString {
            append("path:$p")
            if (meta.taken > 0) append("\ntaken:${meta.taken}")
            meta.geo?.let { append("\ngeo:$it") }
        }
        val content = TdApi.InputMessageDocument(
            // Sent as a document with type detection off so photos/videos keep their original quality;
            // our own small JPEG thumbnail makes them previewable in the grid.
            TdApi.InputDocument(
                TdApi.InputFileLocal(file.absolutePath),
                thumb?.let { TdApi.InputThumbnail(TdApi.InputFileLocal(it.file.absolutePath), it.width, it.height) },
                true,
            ),
            TdApi.FormattedText(caption, emptyArray<TdApi.TextEntity>()),
        )
        try {
            Telegram.sendAndAwait(chatId, content)
        } finally {
            thumb?.file?.delete()
        }
        old?.let { deleteMessages(longArrayOf(msgId(it))) }
        cache = null
    }

    override suspend fun mkdir(path: String) {
        val p = path.trim('/')
        Telegram.sendAndAwait(
            chatId,
            TdApi.InputMessageText(TdApi.FormattedText("folder:$p", emptyArray<TdApi.TextEntity>()), null, true),
        )
        cache = null
    }

    private fun msgId(e: Entry) = e.ref!!.split(":")[1].toLong()

    private suspend fun deleteMessages(ids: LongArray) {
        ids.toList().chunked(100).forEach {
            Telegram.callRetry(TdApi.DeleteMessages(chatId, it.toLongArray(), true))
        }
    }

    override suspend fun delete(entry: Entry) {
        if (!entry.isDir) {
            deleteMessages(longArrayOf(msgId(entry)))
        } else {
            val s = scan()
            val prefix = entry.path.trim('/') + "/"
            val ids = s.files.filter { it.path.startsWith(prefix) }.map { msgId(it) } +
                s.markers.filterKeys { it == entry.path.trim('/') || it.startsWith(prefix) }.values
            deleteMessages(ids.toLongArray())
        }
        cache = null
    }

    override suspend fun rename(entry: Entry, newPath: String) {
        require(!entry.isDir) { "Folders can't be renamed yet" }
        val p = newPath.trim('/')
        if (scanned().files.any { it.path == p }) error("A file with that name already exists")
        val extra = buildString {
            if (entry.taken > 0) append("\ntaken:${entry.taken}")
            entry.geo?.let { append("\ngeo:$it") }
        }
        Telegram.callRetry(
            TdApi.EditMessageCaption(chatId, msgId(entry), null, TdApi.FormattedText("path:$p$extra", emptyArray<TdApi.TextEntity>()), false)
        )
        cache = null
    }

    override suspend fun download(entry: Entry, dest: File) {
        val fileId = entry.ref!!.split(":")[2].toInt()
        val f = Telegram.callRetry(TdApi.DownloadFile(fileId, 32, 0, 0, true))
        if (!f.local.isDownloadingCompleted) error("Telegram download did not finish")
        withContext(Dispatchers.IO) {
            // Write beside the destination and rename so a failed copy never leaves a corrupt file.
            val tmp = File(dest.parentFile, dest.name + ".part")
            File(f.local.path).copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(dest)) { tmp.delete(); error("Could not save ${dest.name}") }
        }
    }
}
