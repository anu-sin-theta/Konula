package app.redrive.storage

import java.io.File

data class Entry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0,
    val sha: String? = null,
    /** Which backend holds it: "gh", "tg-media", "tg-docs" (empty for merged folders). */
    val source: String = "",
    /** Backend-specific handle (Telegram: "chatId:messageId:fileId"). */
    val ref: String? = null,
    /** When the photo/video was taken (ms), or when it was uploaded if unknown; 0 = unknown. */
    val taken: Long = 0,
    /** "lat,lon" from the photo's EXIF, if it had a location. */
    val geo: String? = null,
) {
    val id: String get() = "$source|$path|${ref ?: sha ?: ""}|$isDir"

    /** Telegram thumbnail file id (4th part of [ref]), when the upload carried one. */
    val thumb: Int? get() = ref?.split(":")?.getOrNull(3)?.toIntOrNull()?.takeIf { it > 0 }
}

/** One file-layer interface; each store (GitHub repo, Telegram channel) implements it. */
interface StorageBackend {
    val id: String
    suspend fun list(path: String): List<Entry>
    suspend fun upload(path: String, file: File)
    suspend fun mkdir(path: String)
    suspend fun delete(entry: Entry)
    suspend fun download(entry: Entry, dest: File)

    /** Moves a file to [newPath] within the same store. */
    suspend fun rename(entry: Entry, newPath: String)

    /** Every file and folder in the store, used to build the local search index. */
    suspend fun tree(): List<Entry>
}
