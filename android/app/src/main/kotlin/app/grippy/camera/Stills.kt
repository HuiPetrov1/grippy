// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: a few full-size stills of what the camera really sees during a set, so the finder can be
// tuned on the real scene. Only with "keep what the camera measured" on; sent after the set with its trace
// ([TraceUpload]) to the person's own Fitboard. Not part of upstream.

package app.grippy.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.camera.core.ImageProxy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * When a still is taken during a set ([t]: seconds on the set's clock): when the weight is first seen, each time it is
 * seen again after being lost, once it has been unseen for [UNSEEN_SEC] (once per time it is lost, and at the start
 * when it is not seen yet), and every [EVERY_SEC] while counting. At most [MAX] a set; the ones on the clock leave
 * [RESERVE] places for the moments, which are what tuning needs most. A moment that cannot be taken within [LATE_SEC]
 * (the last still is still being made) is let go: a later picture would not show it. Analysis thread.
 */
class StillPlan {
    private var taken = 0
    private var moments = 0
    private var everSeen = false
    private var lastSeen = false
    private var unseenSince = 0.0
    private var unseenTaken = false
    private var nextClock = EVERY_SEC
    private var lastStill = Double.NEGATIVE_INFINITY
    private var pending: String? = null
    private var pendingAt = 0.0
    private var first = true

    /**
     * Every frame of the set, in order. [free]: a still can be taken now. Returns why one is taken now (and counts it
     * as taken), or null.
     */
    fun next(t: Double, seen: Boolean, free: Boolean): String? {
        if (first) { first = false; unseenSince = t }
        if (seen) {
            if (!everSeen) { everSeen = true; mark(FOUND, t) } else if (!lastSeen) mark(REFOUND, t)
            unseenTaken = false
        } else {
            if (lastSeen) { unseenSince = t; unseenTaken = false }
            if (!unseenTaken && t - unseenSince >= UNSEEN_SEC) { unseenTaken = true; mark(UNSEEN, t) }
        }
        lastSeen = seen
        if (pending != null && t - pendingAt > LATE_SEC) pending = null
        if (!free || taken >= MAX) return null
        val moment = pending
        if (moment != null && t - lastStill >= GAP_SEC) {
            pending = null; moments++
            return took(t, moment)
        }
        if (t >= nextClock) {
            while (nextClock <= t) nextClock += EVERY_SEC
            if (taken < MAX - maxOf(0, RESERVE - moments)) return took(t, CLOCK)
        }
        return null
    }

    private fun mark(why: String, t: Double) { pending = why; pendingAt = t }

    private fun took(t: Double, why: String): String { taken++; lastStill = t; return why }

    companion object {
        const val MAX = 12
        const val RESERVE = 4
        const val EVERY_SEC = 10.0
        const val UNSEEN_SEC = 3.0
        const val LATE_SEC = 1.0
        /** Two stills at least this far apart (a weight seen, lost and seen again at once is one moment). */
        const val GAP_SEC = 0.5
        const val FOUND = "found"
        const val REFOUND = "found-again"
        const val UNSEEN = "unseen-3s"
        const val CLOCK = "every-10s"
    }
}

/**
 * The stills of the set being counted. The analysis thread only copies the frame's pixels (the whole 1280×960 RGBA
 * buffer, one bulk copy a row) into a buffer kept for it, and only while no still is being made; turning it upright
 * and making the JPEG ([QUALITY]) happen on this class's own low-priority thread, and a still due while one is being
 * made waits (a moment) or is skipped (the clock). Each still is named for its number, its moment and why
 * (`still-03-t12.4-found-again.jpg`), and `set.json` notes for each what the tracker thought then (seen, how sure,
 * the box as fractions of the upright picture, the hint, the count), plus how long the weight was seen in the set.
 *
 * They wait in a folder of their own until the set ends ([finish]): then they go, with the set's trace, to
 * [TraceUpload]'s outbox. A set that is not finished (abandoned, or the camera closed) leaves nothing.
 */
class Stills(context: Context) {
    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "grippy-stills").apply { priority = Thread.MIN_PRIORITY + 1 } }
    private val busy = AtomicBoolean(false)
    private var pixels = ByteArray(0)
    /** The set ([SetTrace]) the stills being taken belong to; a new one starts afresh. Analysis thread. */
    private var set: Any? = null
    private var plan = StillPlan()
    private var count = 0
    private var seenSec = 0.0
    private var lastT = 0.0
    /** What each still showed, for `set.json`. Stills thread. */
    private val notes = ArrayList<JsonObject>()

    init { worker.execute { staging().deleteRecursively() } }

    private fun staging() = File(TraceUpload.base(app), "stills-staging")

    /**
     * Analysis thread, every frame of a set being counted, before [image] is closed. [set]: the set's [SetTrace];
     * [t]: seconds on the set's clock; [turn]: clockwise degrees that make the buffer upright (as for [BufferGrey]).
     */
    fun frame(set: Any, image: ImageProxy, t: Double, turn: Int, out: RepSession.Output) {
        if (set !== this.set) {
            this.set = set
            plan = StillPlan(); count = 0; seenSec = 0.0; lastT = t
            worker.execute { notes.clear(); staging().deleteRecursively() }
        }
        if (out.seen) seenSec += (t - lastT).coerceIn(0.0, 0.5)
        lastT = t
        val why = plan.next(t, out.seen, !busy.get()) ?: return
        if (!busy.compareAndSet(false, true)) return
        val ok = runCatching {
            val w = image.width; val h = image.height
            val plane = image.planes[0]
            val buffer = plane.buffer
            val stride = plane.rowStride
            val px = plane.pixelStride
            if (px != 4) error("pixel stride $px")
            if (pixels.size < w * h * 4) pixels = ByteArray(w * h * 4)
            if (stride == w * 4) {
                buffer.position(0); buffer.get(pixels, 0, w * h * 4)
            } else for (y in 0 until h) {
                buffer.position(y * stride); buffer.get(pixels, y * w * 4, w * 4)
            }
            buffer.rewind()
            val n = ++count
            val note = buildJsonObject {
                put("n", n); put("t", round(t, 2)); put("why", why); put("seen", out.seen); put("sure", round(out.sure, 3))
                put("box", out.weight?.let { b -> JsonArray(b.map { JsonPrimitive(round(it, 4)) }) } ?: JsonNull)
                put("hint", out.hint?.let { JsonPrimitive(it) } ?: JsonNull)
                put("count", out.count)
            }
            val name = String.format(Locale.US, "still-%02d-t%.1f-%s.jpg", n, t, why)
            worker.execute { make(w, h, turn, name, note) }
        }.onFailure { Log.w(TAG, "copy failed", it) }.isSuccess
        if (!ok) busy.set(false)
    }

    private fun make(w: Int, h: Int, turn: Int, name: String, note: JsonObject) {
        try {
            val jpeg = encode(pixels, w, h, turn)
            val dir = staging().apply { mkdirs() }
            File(dir, name).writeBytes(jpeg)
            notes += JsonObject(note + ("file" to JsonPrimitive(name)) + ("bytes" to JsonPrimitive(jpeg.size)))
        } catch (e: Throwable) {
            Log.w(TAG, "still failed", e)
        } finally {
            busy.set(false)
        }
    }

    /**
     * Analysis thread, right after the set's trace was finished (its `.json` written) or the set ended without one:
     * the stills (once the last one is made) and the notes go with the trace written just now to the outbox. Without
     * such a trace (keeping is off) they are deleted.
     */
    fun finish() {
        val endedAt = System.currentTimeMillis()
        val seen = seenSec
        val taken = set != null
        set = null
        worker.execute {
            runCatching {
                val traces = File(TraceUpload.base(app), "traces")
                val json = traces.listFiles { f -> f.name.endsWith(".json") && f.lastModified() >= endedAt - 5_000 }
                    ?.maxByOrNull { it.name }
                if (json == null || !CameraRole.keepTraces(app)) { staging().deleteRecursively(); return@runCatching }
                val stamp = json.name.removeSuffix(".json")
                val dir = File(TraceUpload.outbox(app), stamp)
                dir.deleteRecursively(); dir.mkdirs()
                staging().listFiles()?.forEach { f -> f.renameTo(File(dir, f.name)) || run { f.copyTo(File(dir, f.name), true); f.delete() } }
                val summary = runCatching { Json.parseToJsonElement(json.readText()).jsonObject }.getOrNull()
                File(dir, TraceUpload.NOTES).writeText(summaryOf(stamp, summary, if (taken) seen else null).toString() + "\n")
                notes.clear()
                TraceUpload.ready(app, stamp, dir)
            }.onFailure { Log.w(TAG, "finish failed", it) }
        }
    }

    /** `set.json`: the set as its trace sums it up, how long the weight was seen, and what each still showed. */
    private fun summaryOf(stamp: String, summary: JsonObject?, seen: Double?): JsonObject = buildJsonObject {
        put("set", stamp)
        for (k in listOf("exercise", "hand", "counted", "durationMs", "tracking", "frontCamera", "version")) summary?.get(k)?.let { put(k, it) }
        put("seenSec", seen?.let { JsonPrimitive(round(it, 2)) } ?: JsonNull)
        put("stillCount", notes.size)
        put("stills", JsonArray(notes.toList()))
    }

    fun close() {
        worker.execute { pixels = ByteArray(0) }
        worker.shutdown()
    }

    companion object {
        private const val TAG = "GrippyStills"
        /** Keeps the plates' edges and the sensor's grain, which the finder is tuned on: about 150–300 KB a still. */
        const val QUALITY = 85

        private fun round(x: Double, places: Int): Double {
            val f = Math.pow(10.0, places.toDouble())
            return Math.round(x * f) / f
        }

        /**
         * [w] × [h] RGBA pixels as the camera's buffer holds them, turned [turn] degrees clockwise (upright, as the
         * tracker sees them) and made a JPEG at [QUALITY]. Stills thread (or a test).
         */
        @VisibleForTesting
        internal fun encode(pixels: ByteArray, w: Int, h: Int, turn: Int, quality: Int = QUALITY): ByteArray {
            val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                src.copyPixelsFromBuffer(ByteBuffer.wrap(pixels, 0, w * h * 4))
                val turned = if (turn % 360 == 0) src else Bitmap.createBitmap(src, 0, 0, w, h, Matrix().apply { postRotate(turn.toFloat()) }, false)
                try {
                    val out = java.io.ByteArrayOutputStream(w * h / 4)
                    turned.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    return out.toByteArray()
                } finally {
                    if (turned !== src) turned.recycle()
                }
            } finally {
                src.recycle()
            }
        }
    }
}
