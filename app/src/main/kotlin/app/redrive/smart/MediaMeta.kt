package app.redrive.smart

import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** When and where a photo/video was taken, read from the file itself (EXIF / video metadata). */
object MediaMeta {
    class Meta(val taken: Long, val geo: String?)

    private val IMAGE = setOf("jpg", "jpeg", "heic", "heif", "png", "webp", "dng")
    private val VIDEO = setOf("mp4", "mov", "3gp", "m4v", "mkv", "webm")

    fun read(f: File): Meta = runCatching {
        when (f.extension.lowercase()) {
            in IMAGE -> image(f)
            in VIDEO -> video(f)
            else -> Meta(0, null)
        }
    }.getOrDefault(Meta(0, null))

    private fun fmt(lat: Double, lon: Double) = "%.5f,%.5f".format(Locale.US, lat, lon)

    private fun image(f: File): Meta {
        val exif = ExifInterface(f.path)
        val stamp = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
        val taken = stamp?.let { runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time }.getOrNull() } ?: 0L
        // Needs ACCESS_MEDIA_LOCATION for gallery files on Android 10+, otherwise the location reads as absent.
        val ll = FloatArray(2)
        @Suppress("DEPRECATION")
        val geo = if (exif.getLatLong(ll) && (ll[0] != 0f || ll[1] != 0f)) fmt(ll[0].toDouble(), ll[1].toDouble()) else null
        return Meta(taken, geo)
    }

    private fun video(f: File): Meta {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            val taken = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { d ->
                runCatching {
                    SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(d)?.time
                }.getOrNull()
            } ?: 0L
            // ISO-6709, e.g. "+19.0760+072.8777/"
            val geo = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.let { loc ->
                Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(loc)?.let {
                    fmt(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
                }
            }
            Meta(taken, geo)
        } finally {
            r.release()
        }
    }
}
