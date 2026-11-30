package app.redrive.smart

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The "deep" pass: read text (OCR / documents) and find faces. All on the phone. */
object Deep {
    private val TEXT_EXT = setOf("txt", "md", "csv", "json", "log", "xml", "html", "yaml", "yml", "kt", "java", "py", "js", "ts", "sql", "sh")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp")

    fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in IMAGE_EXT
    fun isDoc(name: String) = name.substringAfterLast('.', "").lowercase().let { it == "pdf" || it == "docx" || it in TEXT_EXT }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
        addOnSuccessListener { c.resume(it) }
        addOnFailureListener { c.resumeWithException(it) }
        addOnCanceledListener { c.cancel() }
    }

    private val latin by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val devanagari by lazy { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) }
    private val faces by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setMinFaceSize(0.04f)
                .build()
        )
    }

    /** Text in a photo: Latin and Devanagari (Hindi) scripts, merged line by line. */
    suspend fun ocr(bmp: Bitmap): String {
        val img = InputImage.fromBitmap(bmp, 0)
        val a = runCatching { latin.process(img).await().text }.getOrDefault("")
        val b = runCatching { devanagari.process(img).await().text }.getOrDefault("")
        val lines = LinkedHashSet<String>()
        (a.lines() + b.lines()).map { it.trim() }.filter { it.length > 1 }.forEach { lines += it }
        return lines.joinToString("\n").take(20_000)
    }

    /** [crop] is the 112x112 face aligned to the ArcFace template; [q] is 0..1 (size x pose x sharpness). */
    class Face(val box: android.graphics.RectF, val crop: Bitmap, val q: Float)

    // ArcFace 112x112 reference points: left eye, right eye, nose tip, left mouth corner, right mouth corner.
    private val TEMPLATE = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)

    /** Least-squares similarity transform (rotation + uniform scale + shift) taking the 5 points onto [TEMPLATE]. */
    private fun alignment(src: FloatArray): Matrix {
        var msx = 0f; var msy = 0f; var mdx = 0f; var mdy = 0f
        // Fit on eyes + mouth corners only: ML Kit's "nose base" sits under the nose, not at the tip the template uses.
        val fit = intArrayOf(0, 1, 3, 4)
        for (i in fit) { msx += src[2 * i]; msy += src[2 * i + 1]; mdx += TEMPLATE[2 * i]; mdy += TEMPLATE[2 * i + 1] }
        msx /= fit.size; msy /= fit.size; mdx /= fit.size; mdy /= fit.size
        var re = 0.0; var im = 0.0; var den = 0.0
        for (i in fit) {
            val sx = src[2 * i] - msx; val sy = src[2 * i + 1] - msy
            val dx = TEMPLATE[2 * i] - mdx; val dy = TEMPLATE[2 * i + 1] - mdy
            re += sx * dx + sy * dy; im += sx * dy - sy * dx; den += sx * sx + sy * sy
        }
        val a = (re / den).toFloat(); val b = (im / den).toFloat()
        return Matrix().apply { setValues(floatArrayOf(a, -b, mdx - a * msx + b * msy, b, a, mdy - b * msx - a * msy, 0f, 0f, 1f)) }
    }

    /** Variance of the Laplacian over the crop: low = blurry. */
    private fun sharpness(b: Bitmap): Float {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val g = IntArray(w * h) { val c = px[it]; ((c shr 16 and 0xFF) * 30 + (c shr 8 and 0xFF) * 59 + (c and 0xFF) * 11) / 100 }
        var sum = 0.0; var sq = 0.0; var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val l = 4 * g[y * w + x] - g[y * w + x - 1] - g[y * w + x + 1] - g[(y - 1) * w + x] - g[(y + 1) * w + x]
            sum += l; sq += l.toDouble() * l; n++
        }
        val mean = sum / n
        return (sq / n - mean * mean).toFloat()
    }

    private fun clamp01(x: Float) = x.coerceIn(0f, 1f)

    /**
     * Faces in a photo, each warped to the canonical 112x112 pose from ML Kit's eye/nose/mouth points
     * (this is what ArcFace-style models are trained on; plain box crops hurt accuracy a lot) and scored.
     * Faces too small to recognise are dropped; at most 12 per photo (best first).
     */
    suspend fun findFaces(bmp: Bitmap): List<Face> {
        val found = runCatching { faces.process(InputImage.fromBitmap(bmp, 0)).await() }.getOrDefault(emptyList())
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
        return found.mapNotNull { f ->
            fun pt(t: Int) = f.getLandmark(t)?.position
            val le = pt(FaceLandmark.LEFT_EYE); val re = pt(FaceLandmark.RIGHT_EYE); val nose = pt(FaceLandmark.NOSE_BASE)
            val ml = pt(FaceLandmark.MOUTH_LEFT); val mr = pt(FaceLandmark.MOUTH_RIGHT)
            if (le == null || re == null || nose == null || ml == null || mr == null) return@mapNotNull null
            // ML Kit's left/right is the subject's; the template wants image-left first, so order by x.
            val (e1, e2) = if (le.x <= re.x) le to re else re to le
            val (m1, m2) = if (ml.x <= mr.x) ml to mr else mr to ml
            val src = floatArrayOf(e1.x, e1.y, e2.x, e2.y, nose.x, nose.y, m1.x, m1.y, m2.x, m2.y)
            val iod = kotlin.math.hypot((e2.x - e1.x).toDouble(), (e2.y - e1.y).toDouble()).toFloat()
            if (iod < 10f) return@mapNotNull null
            val out = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(out).drawBitmap(bmp, alignment(src), paint)

            val size = clamp01((iod - 12f) / 26f)                       // eyes >= 38 px apart = full marks
            val pose = clamp01(1f - maxOf(kotlin.math.abs(f.headEulerAngleY) / 45f, kotlin.math.abs(f.headEulerAngleX) / 40f))
            val sharp = clamp01(sharpness(out) / 150f)
            val r = f.boundingBox
            Face(
                android.graphics.RectF(r.left / bmp.width.toFloat(), r.top / bmp.height.toFloat(), r.right / bmp.width.toFloat(), r.bottom / bmp.height.toFloat()),
                out, size * pose * sharp,
            )
        }.sortedByDescending { it.q }.take(12)
    }

    fun jpeg(b: Bitmap, q: Int = 80): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()

    /** Decodes for analysis (long side <= [max]) with EXIF rotation applied, so faces are upright. */
    fun decode(f: File, max: Int = 1600): Bitmap? {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, b)
        var s = 1
        while (maxOf(b.outWidth, b.outHeight) / (s * 2) >= max) s *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val deg = runCatching {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        return if (deg == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
    }

    /**
     * The original of a backed-up gallery photo, if it's still on the phone: their drive path is
     * "Gallery/YYYY/MM/<mediaId>_<name>", so the MediaStore id is right there. No download needed.
     */
    fun localOriginal(ctx: Context, path: String): File? {
        if (!path.startsWith("Gallery/")) return null
        val id = path.substringAfterLast('/').substringBefore('_').toLongOrNull() ?: return null
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.let(::File)?.takeIf { f -> f.canRead() } else null
            }
        }.getOrNull()
    }

    /** Text of a document file: PDF (first pages, via OCR), DOCX (its XML), or plain text. */
    suspend fun documentText(f: File): String {
        val ext = f.extension.lowercase()
        return when {
            ext in TEXT_EXT -> String(f.readBytes().let { it.copyOf(minOf(it.size, 200_000)) })
            ext == "docx" -> runCatching {
                ZipFile(f).use { z ->
                    val xml = z.getInputStream(z.getEntry("word/document.xml")).use { String(it.readBytes()) }
                    xml.replace(Regex("</w:p>"), "\n").replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                }
            }.getOrDefault("")
            ext == "pdf" -> runCatching {
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { r ->
                        val out = StringBuilder()
                        for (i in 0 until minOf(r.pageCount, 5)) {
                            val page = r.openPage(i)
                            val w = 1400
                            val h = (w * page.height / page.width.toFloat()).toInt()
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            page.close()
                            out.append(ocr(bmp)).append('\n')
                            bmp.recycle()
                        }
                        out.toString()
                    }
                }
            }.getOrDefault("")
            else -> ""
        }.take(20_000)
    }
}
