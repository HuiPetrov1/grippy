// SPDX-License-Identifier: MPL-2.0
// Grippy: what the camera measured during one set, kept on the camera phone so the counting can be
// checked and tuned afterwards. Numbers only — what was taken for the weight, where and how sure, the places that
// looked like plates, each rep as the counter saw it, the weight's height, a 64×48 brightness thumbnail and the
// hand's points — never the pictures themselves. Not part of upstream.

package app.grippy.camera

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import run.nuri.getagrip.ui.history.SHARE_DIR
import run.nuri.getagrip.ui.history.ShareCache
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import app.grippy.measure.Hand
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One file pair per set in `Android/data/app.grippy/files/traces/`:
 * - `<stamp>.bin` (version 6): records in the order the counter got them, big-endian. A picture: kind 0
 *   (1 byte), seconds into the set (float64), 768 brightness bytes. Hands: kind 1, seconds into the set of
 *   the frame they were found in (float64), how many (1 byte, 0…2), 42 float32 each (x0, y0 … x20, y20).
 *   The same picture for the weight counter: kind 2, seconds into the set (float64), 64×48 brightness bytes
 *   in the camera buffer's orientation. `eval.py --bin3` in the counting lab replays it exactly as the
 *   phone counted (version 3 had no kind 2). Version 5 adds kind 3, the weight's own height as sent to the TV
 *   ([PlateTracker]): seconds into the set (float64), height (float32, 0 bottom … 1 top of the picture).
 *   Version 6 (the plates are followed, [PlateTracker]; kind 0 is no longer written):
 *   kind 4, every frame: seconds (float64), seen (1 byte: 0/1, as the screen says it), how sure (float32, the
 *   match of the weight's patch), its box (4 × float32: left, top, right, bottom, fractions of the upright
 *   picture; NaN when nothing is followed), its height (float32, NaN), the camera's shake (float32, pixels down),
 *   anchors for the shake (1 byte), candidates followed (1 byte), work (int32: patch samples compared).
 *   Kind 5, when the picture was searched for plates: seconds (float64), how many (1 byte), each a box (4 ×
 *   float32, fractions) and its score, darkness and fill (3 × float32).
 *   Kind 6, a rep the moment it was counted: seconds (float64), its number (int32), when its lift began and when
 *   it was at the top (2 × float64, seconds into the set), its rise, the low and the peak (3 × float32, pixels).
 *   Version 7 (enough to tell what went wrong in a set without its pictures) adds, and no longer writes kind 5:
 *   kind 7, every frame after kind 4, what is taken for the weight and why, and the camera's own movement: seconds
 *   (float64); state (1 byte: 0 nothing taken, 1 taken for its look (not moved yet), 2 taken for moving like a
 *   weight (proven by reps), 3 the camera itself is moving: everything void); the chosen one's score (float32, NaN),
 *   its reps since found and since the set began (2 bytes, at most 255); the share of the view that changed since
 *   the last frame (float32) and whether it shifted as a whole (1 byte); the anchors' shift up/down (float32, pixels)
 *   and whether they agree (1 byte); the rise a rep needs and the height's noise (2 × float32, pixels, NaN); the
 *   hand's top (float32, fraction of the height, NaN); the box the TV's cut frames (4 × float32, fractions, NaN).
 *   Kind 8, every search for plates: seconds (float64); the candidates (1 byte, at most 16), each: box (4 × float32,
 *   fractions), score, darkness, fill, lowness, size, darkness level (6 × float32), flags (1 byte: 1 a piece of
 *   something taller, 2 cut off at a side, 4 followed now, 8 taken for the weight); then the blobs not kept (2 bytes,
 *   at most 200), each: box (4 × float32, fractions), darkness level (float32), why (1 byte: 1 too small, 2 too big,
 *   3 hollow, 4 too tall, 5 too wide, 6 above the lower two thirds, 7 not dark enough, 8 another candidate in its
 *   place scored better).
 *   Kind 9, when the camera moved and everything found was void, or the view is still again: seconds (float64), why
 *   (1 byte: 0 still again, 1 the view changed, 2 the view shifted, 3 the still anchors moved, 4 something else),
 *   the share of the view that changed (float32).
 * - `<stamp>.json`: the exercise, the hand, what was counted, and (version 5) the live measurements: each rep's
 *   lift, lowering, range and speed, the reference, and how close to failure the set came.
 */
class SetTrace private constructor(private val bin: File, private val meta: File, private val head: String) {
    private var out: DataOutputStream? = DataOutputStream(bin.outputStream().buffered(1 shl 16))
    private var frames = 0

    fun picture(t: Double, luma: ByteArray) {
        val stream = out ?: return
        if (frames >= MAX_FRAMES) return
        runCatching {
            stream.writeByte(0)
            stream.writeDouble(t)
            stream.write(luma, 0, RepFeatures.GRID_DIM)
            frames++
        }
    }

    fun flow(t: Double, grid: ByteArray) {
        val stream = out ?: return
        if (frames >= MAX_FRAMES) return
        runCatching {
            stream.writeByte(2)
            stream.writeDouble(t)
            stream.write(grid, 0, WeightTuning.FLOW_DIM)
        }
    }

    /** The weight's own heights that became known (time into the set, height). */
    fun heights(points: List<LiveOut>) {
        val stream = out ?: return
        if (frames >= MAX_FRAMES) return
        runCatching {
            for (o in points) {
                if (o !is LiveOut.Samples) continue
                for (i in o.ms.indices) {
                    stream.writeByte(3)
                    stream.writeDouble(o.ms[i] / 1000.0)
                    stream.writeFloat(o.y[i].toFloat())
                }
            }
        }
    }

    private var voids = 0
    private var disturbed = false

    /**
     * The plates as the tracker saw them in this frame ([t]: seconds into the set; [w], [h]: the upright picture;
     * [hand]: the hand's top, upright pixels; [framed]: the box the TV's cut frames, upright pixels).
     */
    fun plate(t: Double, seen: Boolean, tracker: PlateTracker, view: PlateView?, w: Int, h: Int, hand: Double? = null, framed: DoubleArray? = null) {
        val stream = out ?: return
        if (frames >= MAX_FRAMES) return
        runCatching {
            stream.writeByte(4)
            stream.writeDouble(t)
            stream.writeByte(if (seen) 1 else 0)
            stream.writeFloat((view?.sure ?: 0.0).toFloat())
            val b = view?.box
            stream.writeFloat(b?.let { (it[0] / w).toFloat() } ?: Float.NaN)
            stream.writeFloat(b?.let { (it[1] / h).toFloat() } ?: Float.NaN)
            stream.writeFloat(b?.let { (it[2] / w).toFloat() } ?: Float.NaN)
            stream.writeFloat(b?.let { (it[3] / h).toFloat() } ?: Float.NaN)
            stream.writeFloat(view?.height?.toFloat() ?: Float.NaN)
            stream.writeFloat(tracker.steady.dy.toFloat())
            stream.writeByte(tracker.steady.count)
            stream.writeByte(tracker.following)
            stream.writeInt(tracker.lastCost.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            frames++
            if (tracker.voids != voids || tracker.disturbed != disturbed) {
                // The camera moved (everything void), or the view is still again.
                val reason = tracker.why
                stream.writeByte(9)
                stream.writeDouble(t)
                stream.writeByte(
                    when {
                        !tracker.disturbed -> 0
                        reason.startsWith("view changed") -> 1
                        reason == "view shifted" -> 2
                        reason == "anchors moved" -> 3
                        else -> 4
                    },
                )
                stream.writeFloat(tracker.view.share.toFloat())
                voids = tracker.voids; disturbed = tracker.disturbed
            }
            val c = tracker.chosen
            stream.writeByte(7)
            stream.writeDouble(t)
            // Version 8: three more bits in this byte. 16: the person has locked the weight; 32: a known weight is being
            // looked for where it was; 64: it was found again there in this frame.
            stream.writeByte(
                when {
                    tracker.disturbed -> 3
                    c == null -> 0
                    c.practice.reps.size >= PlateTuning.PROVEN_REPS || c.counter.reps.size >= PlateTuning.PROVEN_REPS -> 2
                    else -> 1
                } or (if (tracker.pinning) 16 else 0) or (if (tracker.missing) 32 else 0) or (if (tracker.returned) 64 else 0),
            )
            stream.writeFloat(c?.score?.toFloat() ?: Float.NaN)
            stream.writeByte(c?.practice?.reps?.size?.coerceAtMost(255) ?: 0)
            stream.writeByte(c?.counter?.reps?.size?.coerceAtMost(255) ?: 0)
            stream.writeFloat(tracker.view.share.toFloat())
            stream.writeByte(if (tracker.view.shifted) 1 else 0)
            stream.writeFloat(tracker.steady.dy.toFloat())
            stream.writeByte(if (tracker.steady.valid) 1 else 0)
            stream.writeFloat(c?.counter?.need()?.toFloat() ?: Float.NaN)
            stream.writeFloat(c?.counter?.noise()?.toFloat() ?: Float.NaN)
            stream.writeFloat(hand?.let { (it / h).toFloat() } ?: Float.NaN)
            stream.writeFloat(framed?.let { (it[0] / w).toFloat() } ?: Float.NaN)
            stream.writeFloat(framed?.let { (it[1] / h).toFloat() } ?: Float.NaN)
            stream.writeFloat(framed?.let { (it[2] / w).toFloat() } ?: Float.NaN)
            stream.writeFloat(framed?.let { (it[3] / h).toFloat() } ?: Float.NaN)
            if (tracker.searched) {
                val found = tracker.lastFound.take(16)
                val followed = tracker.followed
                stream.writeByte(8)
                stream.writeDouble(t)
                stream.writeByte(found.size)
                for (k in found) {
                    stream.writeFloat((k.x0 / w).toFloat()); stream.writeFloat((k.y0 / h).toFloat())
                    stream.writeFloat((k.x1 / w).toFloat()); stream.writeFloat((k.y1 / h).toFloat())
                    stream.writeFloat(k.score.toFloat()); stream.writeFloat(k.dark.toFloat()); stream.writeFloat(k.fill.toFloat())
                    stream.writeFloat(k.low.toFloat()); stream.writeFloat(k.size.toFloat()); stream.writeFloat(k.level.toFloat())
                    val box = doubleArrayOf(k.x0, k.y0, k.x1, k.y1)
                    val tr = followed.firstOrNull { it.box.contentEquals(box) }
                    stream.writeByte(
                        (if (k.part) 1 else 0) or (if (k.side) 2 else 0) or (if (tr != null) 4 else 0) or
                            (if (tr != null && tr === c) 8 else 0),
                    )
                }
                val rejected = tracker.lastRejected.take(200)
                stream.writeShort(rejected.size)
                for (r in rejected) {
                    stream.writeFloat((r.x0 / w).toFloat()); stream.writeFloat((r.y0 / h).toFloat())
                    stream.writeFloat((r.x1 / w).toFloat()); stream.writeFloat((r.y1 / h).toFloat())
                    stream.writeFloat(r.level.toFloat())
                    stream.writeByte(REASONS.indexOf(r.why) + 1)
                }
            }
        }
    }

    /** A rep the moment it was counted (times: seconds into the set). */
    fun rep(t: Double, n: Int, r: PlateRep, offset: Double) {
        val stream = out ?: return
        runCatching {
            stream.writeByte(6)
            stream.writeDouble(t)
            stream.writeInt(n)
            stream.writeDouble(r.start - offset)
            stream.writeDouble(r.top - offset)
            stream.writeFloat(r.rise.toFloat()); stream.writeFloat(r.low.toFloat()); stream.writeFloat(r.peak.toFloat())
        }
    }

    fun hands(t: Double, hands: List<SeenHand>) {
        val stream = out ?: return
        if (frames >= MAX_FRAMES) return
        runCatching {
            val n = hands.size.coerceAtMost(2)
            stream.writeByte(1)
            stream.writeDouble(t)
            stream.writeByte(n)
            for (k in 0 until n) for (i in 0 until 42) stream.writeFloat(hands[k].points.getOrNull(i) ?: 0f)
        }
    }

    /** [plate]: what was taken for the weight, as JSON fields (see [RepSession.facts]); empty when nothing. */
    fun finish(summary: CamEvent.Summary, live: LiveSummary? = null, plate: String = "") {
        runCatching { out?.close() }
        out = null
        val reps = summary.reps.joinToString(",") { "{\"t\":${it.tMs},\"ms\":${it.durationMs},\"range\":${it.amplitude}}" }
        val measured = live?.let { l ->
            val list = l.reps.joinToString(",") { r ->
                "{\"n\":${r.n},\"ms\":${r.ms},\"dur\":${r.dur},\"up\":${r.up},\"down\":${r.down},\"rom\":${r.rom},\"speed\":${r.speed}}"
            }
            ",\"live\":{\"reps\":[$list],\"slow\":${l.slow},\"rom\":${l.rom},\"level\":${l.level},\"verdict\":\"${l.verdict.replace("\"", "'")}\"}"
        } ?: ""
        runCatching {
            meta.writeText(
                "{$head,\"frames\":$frames,\"durationMs\":${summary.durationMs},\"tracking\":\"${summary.tracking}\"," +
                    "\"counted\":${summary.reps.size},\"reps\":[$reps]$measured${if (plate.isNotEmpty()) ",$plate" else ""}}\n",
            )
        }
        prune(bin.parentFile)
    }

    /** The set was abandoned: nothing worth keeping. */
    fun discard() {
        runCatching { out?.close() }
        out = null
        bin.delete()
    }

    companion object {
        /** The finder's reasons ([PlateReject.why]) as kind 8 writes them, from 1. */
        private val REASONS = listOf("small", "big", "hollow", "tall", "wide", "high", "bright", "same")
        private const val KEEP = 24
        /** Ten minutes at 30 frames a second. */
        private const val MAX_FRAMES = 18_000

        fun open(
            context: Context, exercise: String, hand: Hand, front: Boolean, aspect: Float,
            verticalIsX: Boolean = true, gravity: String = "[]", rotation: Int = 0,
        ): SetTrace? = runCatching {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "traces").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val name = exercise.replace("\\", " ").replace("\"", "'")
            val head = "\"version\":8,\"aspect\":$aspect,\"at\":\"$stamp\",\"exercise\":\"$name\",\"hand\":\"${hand.key}\",\"frontCamera\":$front," +
                "\"grid\":[${RepFeatures.GRID_W},${RepFeatures.GRID_H}],\"flow\":[${WeightTuning.FLOW_W},${WeightTuning.FLOW_H}]," +
                "\"verticalIsX\":$verticalIsX,\"gravity\":$gravity,\"rotation\":$rotation"
            SetTrace(File(dir, "$stamp.bin"), File(dir, "$stamp.json"), head)
        }.getOrNull()

        /** How many sets are kept, newest first. */
        fun count(context: Context): Int =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "traces").listFiles { f -> f.name.endsWith(".json") }?.size ?: 0

        /**
         * The newest [sets] sets in one zip, handed to the share sheet (to send them to whoever tunes the
         * counting). Numbers only, as kept. False when there is nothing to send or it failed.
         */
        fun share(context: Context, sets: Int = 8): Boolean = runCatching {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "traces")
            val metas = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedByDescending { it.name }?.take(sets).orEmpty()
            if (metas.isEmpty()) return false
            ShareCache.purge(ShareCache.directory(context))
            val out = File(context.cacheDir, "$SHARE_DIR/${UUID.randomUUID()}").apply { mkdirs() }
            val zip = File(out, "grippy-camera-sets-${metas.first().name.removeSuffix(".json")}.zip")
            ZipOutputStream(zip.outputStream().buffered()).use { z ->
                for (meta in metas) {
                    val bin = File(dir, meta.name.removeSuffix(".json") + ".bin")
                    for (f in listOf(meta, bin)) if (f.exists()) {
                        z.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", zip)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, zip.name)
                clipData = ClipData.newRawUri(zip.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)

        private fun prune(dir: File?) {
            val sets = dir?.listFiles { f -> f.name.endsWith(".json") }?.sortedByDescending { it.name } ?: return
            sets.drop(KEEP).forEach { json ->
                json.delete()
                File(dir, json.name.removeSuffix(".json") + ".bin").delete()
            }
        }
    }
}
