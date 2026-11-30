package app.redrive.smart

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * ArcFace MobileFaceNet (WebFace600K) on LiteRT: a 112x112 *aligned* face -> 512 numbers, unit length.
 * Input is NHWC RGB scaled to -1..1 ((x - 127.5) / 127.5), exactly what the model was trained with.
 */
object FaceModel {
    private var interpreter: Interpreter? = null

    fun ready(ctx: Context) = ModelFiles.ready(ctx, ModelRegistry.face(ctx))

    @Synchronized
    private fun get(ctx: Context): Interpreter =
        interpreter ?: Interpreter(ModelFiles.file(ctx, ModelRegistry.face(ctx)), Interpreter.Options().setNumThreads(4)).also { interpreter = it }

    @Synchronized
    fun close() { interpreter?.close(); interpreter = null }

    private fun input(face: Bitmap): ByteBuffer {
        val b = if (face.width == 112 && face.height == 112) face else Bitmap.createScaledBitmap(face, 112, 112, true)
        val px = IntArray(112 * 112)
        b.getPixels(px, 0, 112, 0, 0, 112, 112)
        val buf = ByteBuffer.allocateDirect(112 * 112 * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in px) {
            buf.putFloat((((p shr 16) and 0xFF) - 127.5f) / 127.5f)
            buf.putFloat((((p shr 8) and 0xFF) - 127.5f) / 127.5f)
            buf.putFloat(((p and 0xFF) - 127.5f) / 127.5f)
        }
        buf.rewind()
        return buf
    }

    /** One unit-length 512-d vector per face. */
    @Synchronized
    fun embed(ctx: Context, faces: List<Bitmap>): List<FloatArray> {
        val it = get(ctx)
        return faces.map { face ->
            val out = Array(1) { FloatArray(512) }
            it.run(input(face), out)
            val v = out[0]
            val n = sqrt(v.fold(0f) { acc, x -> acc + x * x }).coerceAtLeast(1e-6f)
            FloatArray(v.size) { v[it] / n }
        }
    }
}
