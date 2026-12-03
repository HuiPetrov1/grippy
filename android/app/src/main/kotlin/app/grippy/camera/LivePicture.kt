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
import androidx.annotation.VisibleForTesting
import androidx.camera.core.ImageProxy
import app.grippy.fitboard.FitboardLive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ln

/**
 * The analysis thread only copies the cut's pixels out of the camera frame (every 2nd, 3rd or 4th pixel when the cut
 * is that many times the size of the picture made from it) and hands them over; everything else (the turn, the
 * scaling, the mark, the JPEG) happens on this class's own thread. While that thread is busy, frames are not
 * offered at all: a slow phone sends fewer pictures, it never counts slower.
 *
 * How big each picture is, in pixels and in bytes, is [size]'s choice (protocol 1.2: the server says how many bytes
 * the TV can take, the network may say fewer).
 *
 * [send] says whether the picture was handed to the socket. How long that took from the camera taking the frame
 * is kept in [Stats] (the copy on the analysis thread, the JPEG, and the whole way), for the log.
 */
class LivePicture(private val send: (ByteArray) -> Boolean) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "grippy-picture").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val busy = AtomicBoolean(false)
    private var pixels = ByteArray(0)
    private var row = ByteArray(0)
    private var input: Bitmap? = null
    private var output: Bitmap? = null
    /** Pixels and quality of the pictures, from the byte limits. */
    val size = PictureSize()
    /** Recent weight positions on the picture (fractions of the upright picture) with their times, for the trail. */
    private val trail = ArrayDeque<DoubleArray>()
    @Volatile var lastBytes = 0
        private set
    @Volatile var lastMillis = 0L
        private set

    val free: Boolean get() = !busy.get()

    /** Pictures made since the last [stats], and how long they took (ms); [w] × [h] and [quality]: the last one's. */
    class Stats(
        val sent: Int, val refused: Int, val bytes: Int, val copyMs: Double, val makeMs: Double, val wholeMs: Double, val wholeMaxMs: Double,
        val w: Int, val h: Int, val quality: Int, val limit: Int,
    )

    private val statsLock = Any()
    private var sSent = 0; private var sRefused = 0; private var sBytes = 0L
    private var sCopy = 0L; private var sMake = 0L; private var sWhole = 0L; private var sWholeMax = 0L
    private var sPlan: PictureSize.Plan? = null

    /** What happened since the last call, and starts again. */
    fun stats(): Stats = synchronized(statsLock) {
        val n = maxOf(sSent, 1)
        val made = maxOf(sSent + sRefused, 1)
        val p = sPlan
        Stats(
            sSent, sRefused, (sBytes / made).toInt(), sCopy / 1e6 / made, sMake / 1e6 / made, sWhole / 1e6 / n, sWholeMax / 1e6,
            p?.w ?: 0, p?.h ?: 0, p?.quality ?: 0, p?.limit ?: size.limit,
        ).also { sSent = 0; sRefused = 0; sBytes = 0; sCopy = 0; sMake = 0; sWhole = 0; sWholeMax = 0 }
    }

    /**
     * Analysis thread, before the frame is closed. [rotation]: clockwise degrees that make the buffer upright.
     * [weight]: the weight's centre (u, v of the upright picture), if followed. [ageNs]: how old the frame already
     * is (since the camera took it). False when busy or unreadable.
     */
    fun offer(image: ImageProxy, t: Double, rotation: Int, cut: Cut, weight: DoubleArray?, ageNs: Long = 0, locked: Boolean = false): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        val offered = System.nanoTime()
        val ok = runCatching {
            val plan = size.plan()
            val w = image.width; val h = image.height
            val (ax, ay) = LiveCrop.toBuffer(rotation, cut.u, cut.v)
            val (bx, by) = LiveCrop.toBuffer(rotation, cut.u + cut.w, cut.v + cut.h)
            val x0 = (minOf(ax, bx) * w).toInt().coerceIn(0, w - 2)
            val y0 = (minOf(ay, by) * h).toInt().coerceIn(0, h - 2)
            val x1 = (maxOf(ax, bx) * w).toInt().coerceIn(x0 + 2, w)
            val y1 = (maxOf(ay, by) * h).toInt().coerceIn(y0 + 2, h)
            // The picture is plan.w × plan.h upright: when the cut has n times that, every nth pixel will do (a smaller
            // picture costs the counting thread less copying too).
            val step = (minOf(x1 - x0, y1 - y0) / minOf(plan.w, plan.h)).coerceIn(1, 4)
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
            val copied = System.nanoTime()
            worker.execute { make(plan, cw, ch, rotation, cut, weight, t, offered - ageNs, copied - offered, locked) }
        }.onFailure { Log.w(TAG, "copy failed", it) }.isSuccess
        if (!ok) busy.set(false)
        return ok
    }

    /** [takenNs]: when the camera took the frame ([System.nanoTime]); [copyNs]: the copy on the analysis thread. */
    private fun make(plan: PictureSize.Plan, cw: Int, ch: Int, rotation: Int, cut: Cut, weight: DoubleArray?, t: Double, takenNs: Long, copyNs: Long, locked: Boolean) {
        try {
            val started = System.nanoTime()
            val src = input?.takeIf { it.width == cw && it.height == ch } ?: run {
                input?.recycle()
                Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { input = it }
            }
            src.copyPixelsFromBuffer(ByteBuffer.wrap(pixels, 0, cw * ch * 4))
            val bytes = render(plan, src, rotation, cut, weight, t, locked)
            val made = System.nanoTime()
            lastMillis = (made - started) / 1_000_000
            val ok = send(bytes)
            val whole = System.nanoTime() - takenNs
            synchronized(statsLock) {
                if (ok) { sSent++; sWhole += whole; sWholeMax = maxOf(sWholeMax, whole) } else sRefused++
                sBytes += bytes.size; sCopy += copyNs; sMake += made - started; sPlan = plan
            }
        } catch (e: Throwable) {
            Log.w(TAG, "picture failed", e)
        } finally {
            busy.set(false)
        }
    }

    /**
     * [src] (the cut, as in the camera's buffer) turned upright, scaled to [plan]'s pixels, marked and made a JPEG at
     * its quality; its size goes back to [size]. Picture thread (or a test).
     */
    @VisibleForTesting
    internal fun render(plan: PictureSize.Plan, src: Bitmap, rotation: Int, cut: Cut, weight: DoubleArray?, t: Double, locked: Boolean = false): ByteArray {
        val ow = plan.w; val oh = plan.h
        val out = output?.takeIf { it.width == ow && it.height == oh } ?: run {
            output?.recycle()
            Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).also { output = it }
        }
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val cw = src.width; val ch = src.height
        val m = Matrix()
        m.postTranslate(-cw / 2f, -ch / 2f)
        m.postRotate(rotation.toFloat())
        val uw = if (rotation % 180 == 0) cw else ch
        val uh = if (rotation % 180 == 0) ch else cw
        m.postScale(ow.toFloat() / uw, oh.toFloat() / uh)
        m.postTranslate(ow / 2f, oh / 2f)
        canvas.drawBitmap(src, m, smooth)
        mark(canvas, ow, oh, cut, weight, t, locked)
        val bytes = ByteArrayOutputStream(ow * oh / 4).also { out.compress(Bitmap.CompressFormat.JPEG, plan.quality, it) }.toByteArray()
        size.took(plan, bytes.size)
        lastBytes = bytes.size
        return bytes
    }

    /**
     * A ring on the weight and a short fading trail of where it was in the last second. Scaled with the picture (the
     * TV shows any picture as big), but never thinner or smaller than stays visible in a small JPEG: the white halo
     * is what survives (JPEG keeps colour at half the pixels, brightness at all of them). Blue while the camera chose
     * the weight itself; green, with a second ring, once the person has locked it.
     */
    private fun mark(canvas: Canvas, ow: Int, oh: Int, cut: Cut, weight: DoubleArray?, t: Double, locked: Boolean) {
        if (weight == null) { trail.clear(); return }
        trail.addLast(doubleArrayOf(weight[0], weight[1], t))
        while (trail.isNotEmpty() && t - trail.first()[2] > TRAIL_SEC) trail.removeFirst()
        fun x(u: Double) = ((u - cut.u) / cut.w * ow).toFloat()
        fun y(v: Double) = ((v - cut.v) / cut.h * oh).toFloat()
        val s = ow / OUT_W.toFloat()
        val r = maxOf(17f * s, MIN_RING_PX)
        ringPaint.strokeWidth = maxOf(4f * s, MIN_STROKE_PX)
        haloPaint.strokeWidth = maxOf(8f * s, 2 * MIN_STROKE_PX)
        trailPaint.strokeWidth = maxOf(4f * s, MIN_STROKE_PX)
        ringPaint.color = if (locked) LOCKED else FOLLOWED
        trailPaint.color = Color.argb(140, Color.red(ringPaint.color), Color.green(ringPaint.color), Color.blue(ringPaint.color))
        if (trail.size >= 2) {
            val path = Path()
            trail.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p[0]), y(p[1])) else path.lineTo(x(p[0]), y(p[1])) }
            canvas.drawPath(path, trailPaint)
        }
        canvas.drawCircle(x(weight[0]), y(weight[1]), r, haloPaint)
        canvas.drawCircle(x(weight[0]), y(weight[1]), r, ringPaint)
        if (locked) canvas.drawCircle(x(weight[0]), y(weight[1]), r * 0.45f, ringPaint)
    }

    fun close() {
        worker.execute { input?.recycle(); input = null; output?.recycle(); output = null }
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
        private val FOLLOWED = Color.rgb(10, 132, 255)
        private val LOCKED = Color.rgb(52, 209, 122)
        /** The largest picture: 480 × 640, upright. Every picture has this shape. */
        const val OUT_W = 480
        const val OUT_H = 640
        const val TRAIL_SEC = 1.0
        /** The mark on the weight at the smallest pictures (pixels of the picture). */
        const val MIN_RING_PX = 7f
        const val MIN_STROKE_PX = 2.5f
    }
}

/**
 * How big the TV's pictures are made: pixels first, then JPEG quality (protocol 1.2: "a small sharp picture, not a
 * large blocky one").
 *
 * The byte limit is the smaller of the server's (`{"t":"pic","bytes":N}`, [server]; [DEFAULT_BYTES] until one
 * comes) and the network's ([network], lowered by [TvStream] while the pictures do not get through). Each picture is
 * the largest of [RUNGS] that should come in under it at [Q_AIM], with the best quality in [Q_MIN]..[Q_MAX] that still
 * should; how many bytes a rung takes at a quality is [RUNG_BYTES] × [qualityFactor] (measured on a busy room, see
 * `LivePictureTests`) × how much busier this scene is than that one ([busy], learnt from the pictures just made). A
 * new limit is followed from the next picture on.
 *
 * Thread-safe; [plan] and [took] are called by one picture at a time.
 */
class PictureSize {
    /** One picture: [w] × [h] pixels at JPEG [quality]; [rung] in [RUNGS]; [limit] the bytes it should stay under. */
    data class Plan(val w: Int, val h: Int, val quality: Int, val rung: Int, val limit: Int, val predicted: Int)

    @Volatile private var serverBytes: Int? = null
    @Volatile private var networkBytes: Int = MAX_BYTES

    /** The server's wish (`pic`), clamped to the protocol's 3,000–40,000; null: none yet (an older server). */
    var server: Int?
        get() = serverBytes
        set(value) { serverBytes = value?.coerceIn(MIN_BYTES, MAX_BYTES) }

    /** What the network carries (clamped the same); [MAX_BYTES] when it carries everything. */
    var network: Int
        get() = networkBytes
        set(value) { networkBytes = value.coerceIn(MIN_BYTES, MAX_BYTES) }

    /** Bytes a picture should stay under now: the smaller of the two limits. */
    val limit: Int get() = minOf(serverBytes ?: DEFAULT_BYTES, networkBytes)

    /**
     * What got out in the last few seconds: [rate] pictures a second, [held] not sent because the last ones were not
     * answered yet. Too few for the TV with some held back: the network's limit goes down a step (from what the
     * pictures are now, whichever limit made them), but never to mush. Plenty, or none held: it grows again.
     *
     * Until 2 Dec 2026 "a quarter of 12 a second held back" made them smaller. The server answers each picture after a
     * round trip, so 9 to 11 a second is all that ever goes, whatever their size: every set's pictures shrank to
     * 96 × 128 within half a minute, while the TV wanted 6 a second of 10 to 20 KB.
     */
    fun sent(rate: Double, held: Int) {
        network = when {
            rate >= PLENTY_RATE || held == 0 -> networkBytes * 5 / 4
            rate < ENOUGH_RATE -> maxOf(NETWORK_FLOOR_BYTES, minOf(networkBytes, limit) * 4 / 5)
            else -> networkBytes
        }
    }

    /** Bytes of the last pictures ÷ what [RUNG_BYTES] predicted for them (1: as busy as the measured room). */
    @Volatile var busy = 1.0
        private set
    private var rung = 0

    /** The next picture's pixels and quality. */
    @Synchronized fun plan(): Plan {
        val limit = limit
        val aim = limit * AIM
        // The largest rung that fits at the aimed quality; going up a rung needs 10 % to spare, so the size does not
        // flicker between two rungs on a scene that sits at the edge.
        val r = RUNGS.indices.firstOrNull { i -> predict(i, Q_AIM) <= aim * (if (i < rung) 0.9 else 1.0) } ?: RUNGS.lastIndex
        rung = r
        // Then the best quality that still fits (at the smallest rung, down to Q_MIN).
        val q = (Q_MAX downTo Q_MIN).firstOrNull { predict(r, it) <= aim } ?: Q_MIN
        val (w, h) = RUNGS[r]
        return Plan(w, h, q, r, limit, predict(r, q))
    }

    /** A picture made from [plan] came out [bytes] long. */
    @Synchronized fun took(plan: Plan, bytes: Int) {
        val ratio = bytes / (RUNG_BYTES[plan.rung] * qualityFactor(plan.quality, plan.w))
        // Over the limit: learn fast (the next picture must fit); under it: slowly, so one plain frame does not
        // make the next ones too big.
        val a = if (bytes > plan.limit) 0.6 else 0.25
        busy = (busy + a * (ratio - busy)).coerceIn(0.25, 4.0)
    }

    private fun predict(rung: Int, quality: Int): Int = (RUNG_BYTES[rung] * qualityFactor(quality, RUNGS[rung].first) * busy).toInt()

    companion object {
        /** The protocol's range for `pic`. */
        const val MIN_BYTES = FitboardLive.MIN_PICTURE_BYTES
        const val MAX_BYTES = FitboardLive.MAX_PICTURE_BYTES
        /** The TV shows 5 to 7.5 pictures a second (Fitboard's relay): fewer than this getting out is too few… */
        const val ENOUGH_RATE = 5.0
        /** …and this many is plenty: the network is not what limits them. */
        const val PLENTY_RATE = 7.0
        /** The network's limit never goes under this (about 192 × 256): fewer pictures, each still worth looking at. */
        const val NETWORK_FLOOR_BYTES = 9_000
        /** Until the server says (and for a server before 1.2): what the phone made before 1.2. */
        const val DEFAULT_BYTES = 30_000
        const val Q_MIN = 50
        const val Q_AIM = 70
        const val Q_MAX = 85
        /** Aim this far under the limit: what is learnt from one picture never fits the next exactly. */
        const val AIM = 0.96

        /**
         * Every size a picture can have: 3 : 4 like the largest, both sides multiples of 8 (whole JPEG blocks), each
         * 10–20 % fewer pixels across than the one before.
         */
        val RUNGS: List<Pair<Int, Int>> = listOf(
            480 to 640, 432 to 576, 384 to 512, 336 to 448, 288 to 384, 240 to 320, 192 to 256, 168 to 224, 144 to 192,
            120 to 160, 96 to 128,
        )

        /**
         * Bytes of a busy room's picture at each rung at quality [Q_AIM], with about 3 % to spare: Android's encoder on
         * `LivePictureTests`' synthetic room (busier than the person's real room with camera grain put back: that
         * one came out at 0.67–0.89 of these, 2 Dec 2026). A plainer scene learns its [busy] below 1 and gets more.
         */
        val RUNG_BYTES: DoubleArray = doubleArrayOf(
            34_000.0, 27_500.0, 23_500.0, 19_500.0, 15_600.0, 13_000.0, 8_700.0, 7_400.0, 6_100.0, 4_550.0, 3_700.0,
        )

        /**
         * Bytes at [quality] ÷ bytes at [Q_AIM], for a picture [w] pixels wide (measured; between the points, a line).
         * A small picture's bytes depend less on the quality than a large one's (its pixels are all detail), so the
         * curve goes from the largest rung's to the smallest's with the logarithm of the width.
         */
        fun qualityFactor(quality: Int, w: Int = OUT_W): Double {
            val q = quality.coerceIn(Q_POINTS.first(), Q_POINTS.last())
            val i = Q_POINTS.indexOfLast { it <= q }.coerceAtMost(Q_POINTS.lastIndex - 1)
            val t = (ln(OUT_W.toDouble() / w) / ln(OUT_W.toDouble() / SMALLEST_W)).coerceIn(0.0, 1.0)
            fun at(j: Int) = Q_LARGE[j] + (Q_SMALL[j] - Q_LARGE[j]) * t
            return at(i) + (at(i + 1) - at(i)) * (q - Q_POINTS[i]) / (Q_POINTS[i + 1] - Q_POINTS[i])
        }

        private const val OUT_W = LivePicture.OUT_W
        private val SMALLEST_W = RUNGS.last().first
        private val Q_POINTS = intArrayOf(50, 55, 60, 65, 70, 75, 80, 85)
        /** At 480 × 640 and at 96 × 128: the larger of the busy room's and the real room's (with grain σ2). */
        private val Q_LARGE = doubleArrayOf(0.73, 0.78, 0.83, 0.905, 1.0, 1.12, 1.32, 1.615)
        private val Q_SMALL = doubleArrayOf(0.81, 0.84, 0.88, 0.935, 1.0, 1.08, 1.19, 1.35)
    }
}
