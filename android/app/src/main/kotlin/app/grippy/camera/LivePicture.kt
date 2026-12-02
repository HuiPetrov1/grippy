// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: the zoomed picture for the TV — cut, turned upright, marked and made a JPEG, off the
// counting thread. Not part of upstream.

package app.grippy.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The analysis thread only copies the cut's pixels out of the camera frame (every second pixel when the cut is
 * more than twice the size of the picture made from it) and hands them over; everything else (the turn, the
 * scaling, the mark, the JPEG) happens on this class's own thread. While that thread is busy, frames are not
 * offered at all: a slow phone sends fewer pictures, it never counts slower.
 */
class LivePicture(private val send: (ByteArray) -> Unit) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "grippy-picture").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val busy = AtomicBoolean(false)
    private var pixels = ByteArray(0)
    private var row = ByteArray(0)
    private var input: Bitmap? = null
    private val output: Bitmap by lazy { Bitmap.createBitmap(OUT_W, OUT_H, Bitmap.Config.ARGB_8888) }
    private var quality = 72
    /** Recent weight positions on the picture (fractions of the upright picture) with their times, for the trail. */
    private val trail = ArrayDeque<DoubleArray>()
    @Volatile var lastBytes = 0
        private set
    @Volatile var lastMillis = 0L
        private set

    val free: Boolean get() = !busy.get()

    /**
     * Analysis thread, before the frame is closed. [rotation]: clockwise degrees that make the buffer upright.
     * [weight]: the weight's centre (u, v of the upright picture), if followed. False when busy or unreadable.
     */
    fun offer(image: ImageProxy, t: Double, rotation: Int, cut: Cut, weight: DoubleArray?): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        val ok = runCatching {
            val w = image.width; val h = image.height
            val (ax, ay) = LiveCrop.toBuffer(rotation, cut.u, cut.v)
            val (bx, by) = LiveCrop.toBuffer(rotation, cut.u + cut.w, cut.v + cut.h)
            val x0 = (minOf(ax, bx) * w).toInt().coerceIn(0, w - 2)
            val y0 = (minOf(ay, by) * h).toInt().coerceIn(0, h - 2)
            val x1 = (maxOf(ax, bx) * w).toInt().coerceIn(x0 + 2, w)
            val y1 = (maxOf(ay, by) * h).toInt().coerceIn(y0 + 2, h)
            // The picture is OUT_W × OUT_H upright: when the cut has more than twice that, every second pixel will do.
            val step = if (minOf(x1 - x0, y1 - y0) >= 2 * OUT_W) 2 else 1
            val cw = (x1 - x0) / step
            val ch = (y1 - y0) / step
            val plane = image.planes[0]
            val buffer = plane.buffer
            val stride = plane.rowStride
            val px = plane.pixelStride
            if (pixels.size < cw * ch * 4) pixels = ByteArray(cw * ch * 4)
            if (row.size < (x1 - x0) * px) row = ByteArray((x1 - x0) * px)
            for (j in 0 until ch) {
                buffer.position((y0 + j * step) * stride + x0 * px)
                if (step == 1 && px == 4) {
                    buffer.get(pixels, j * cw * 4, cw * 4)
                } else {
                    buffer.get(row, 0, minOf((x1 - x0) * px, buffer.remaining()))
                    var o = j * cw * 4
                    for (i in 0 until cw) {
                        val s = i * step * px
                        pixels[o] = row[s]; pixels[o + 1] = row[s + 1]; pixels[o + 2] = row[s + 2]; pixels[o + 3] = -1
                        o += 4
                    }
                }
            }
            buffer.rewind()
            worker.execute { make(cw, ch, rotation, cut, weight, t) }
        }.onFailure { Log.w(TAG, "copy failed", it) }.isSuccess
        if (!ok) busy.set(false)
        return ok
    }

    private fun make(cw: Int, ch: Int, rotation: Int, cut: Cut, weight: DoubleArray?, t: Double) {
        try {
            val started = System.nanoTime()
            val src = input?.takeIf { it.width == cw && it.height == ch } ?: run {
                input?.recycle()
                Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { input = it }
            }
            src.copyPixelsFromBuffer(ByteBuffer.wrap(pixels, 0, cw * ch * 4))
            val canvas = Canvas(output)
            canvas.drawColor(Color.BLACK)
            val m = Matrix()
            m.postTranslate(-cw / 2f, -ch / 2f)
            m.postRotate(rotation.toFloat())
            val uw = if (rotation % 180 == 0) cw else ch
            val uh = if (rotation % 180 == 0) ch else cw
            m.postScale(OUT_W.toFloat() / uw, OUT_H.toFloat() / uh)
            m.postTranslate(OUT_W / 2f, OUT_H / 2f)
            canvas.drawBitmap(src, m, smooth)
            mark(canvas, cut, weight, t)
            val bytes = ByteArrayOutputStream(48 * 1024).also { output.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
            // Keep under the protocol's 40 KB: a picture that came out big makes the next ones plainer.
            if (bytes.size > TARGET_BYTES && quality > 40) quality -= 6
            else if (bytes.size < TARGET_BYTES * 7 / 10 && quality < 82) quality += 2
            lastBytes = bytes.size
            lastMillis = (System.nanoTime() - started) / 1_000_000
            send(bytes)
        } catch (e: Throwable) {
            Log.w(TAG, "picture failed", e)
        } finally {
            busy.set(false)
        }
    }

    /** A ring on the weight and a short fading trail of where it was in the last second. */
    private fun mark(canvas: Canvas, cut: Cut, weight: DoubleArray?, t: Double) {
        if (weight == null) { trail.clear(); return }
        trail.addLast(doubleArrayOf(weight[0], weight[1], t))
        while (trail.isNotEmpty() && t - trail.first()[2] > TRAIL_SEC) trail.removeFirst()
        fun x(u: Double) = ((u - cut.u) / cut.w * OUT_W).toFloat()
        fun y(v: Double) = ((v - cut.v) / cut.h * OUT_H).toFloat()
        if (trail.size >= 2) {
            val path = Path()
            trail.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p[0]), y(p[1])) else path.lineTo(x(p[0]), y(p[1])) }
            canvas.drawPath(path, trailPaint)
        }
        canvas.drawCircle(x(weight[0]), y(weight[1]), 17f, haloPaint)
        canvas.drawCircle(x(weight[0]), y(weight[1]), 17f, ringPaint)
    }

    fun close() {
        worker.execute { input?.recycle(); input = null }
        worker.shutdown()
    }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.rgb(10, 132, 255) }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.argb(150, 255, 255, 255) }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.argb(140, 10, 132, 255); strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }

    companion object {
        private const val TAG = "GrippyPicture"
        const val OUT_W = 480
        const val OUT_H = 640
        const val TARGET_BYTES = 38 * 1024
        const val TRAIL_SEC = 1.0
    }
}
