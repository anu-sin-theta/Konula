package app.redrive.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * One place that knows about every upload in flight (gallery backup, folders, Konula Camera, manual
 * uploads, shares), so the app can show a single "2/20 · 10% · 80 MB of 700 MB" progress pill.
 */
object UploadProgress {
    /** Uploading files, or smart search "understanding" photos (no bytes, just a count). */
    enum class Kind { Upload, Understand }

    data class Batch(val label: String, val total: Int, val totalBytes: Long, val done: Int = 0, val doneBytes: Long = 0, val kind: Kind = Kind.Upload)

    private val ids = AtomicLong()
    private val _batches = MutableStateFlow<Map<Long, Batch>>(emptyMap())
    val batches: StateFlow<Map<Long, Batch>> = _batches

    fun begin(label: String, total: Int, totalBytes: Long, kind: Kind = Kind.Upload): Long {
        val id = ids.incrementAndGet()
        if (total > 0) _batches.update { it + (id to Batch(label, total, totalBytes, kind = kind)) }
        return id
    }

    fun fileDone(id: Long, bytes: Long) =
        _batches.update { m -> m[id]?.let { b -> m + (id to b.copy(done = b.done + 1, doneBytes = b.doneBytes + bytes)) } ?: m }

    fun end(id: Long) = _batches.update { it - id }

    private const val UNDERSTAND = -1L

    /**
     * Smart-search progress as ONE counter that only moves forward: [done] of [total] across every phase
     * (understanding photos, reading text, finding faces) and across runs. New work raises the total;
     * the count never drops back. total <= 0 clears it.
     */
    fun understand(done: Int, total: Int) {
        if (total <= 0) _batches.update { it - UNDERSTAND }
        else _batches.update { it + (UNDERSTAND to Batch("Smart search", total, 0, done.coerceAtMost(total), 0, Kind.Understand)) }
    }

    /** Runs [block] as a tracked batch; the batch disappears when it finishes or fails. */
    inline fun <T> track(label: String, total: Int, totalBytes: Long, kind: Kind = Kind.Upload, block: (id: Long) -> T): T {
        val id = begin(label, total, totalBytes, kind)
        try {
            return block(id)
        } finally {
            end(id)
        }
    }
}
