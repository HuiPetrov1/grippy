// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for how big the TV's pictures are made (protocol 1.2's `pic`): the limits, the ladder of sizes, and
// real JPEGs of a busy picture at every size. Not part of upstream.

package app.grippy.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The limits and the choice of size; no pictures made. */
class PictureSizeTests {
    @Test
    fun anOldServerThatNeverSaysChangesNothing() {
        val size = PictureSize()
        assertNull(size.server)
        assertEquals("before 1.2: the phone's own 30 KB", 30_000, size.limit)
        val first = size.plan()
        assertTrue("the first picture assumes a busy room: ${first.w}", first.w >= 432 && first.predicted <= 30_000)
        // A room like the person's (about 0.7 of the busy room's bytes): within a second the full 480 × 640 at a
        // good quality, as before 1.2.
        repeat(12) { val p = size.plan(); size.took(p, (p.predicted / size.busy * 0.7).toInt()) }
        val plan = size.plan()
        assertEquals(480 to 640, plan.w to plan.h)
        assertTrue("at a good quality: ${plan.quality}", plan.quality >= PictureSize.Q_AIM)
        assertTrue(plan.predicted <= 30_000)
        assertEquals(30_000, size.limit)
    }

    @Test
    fun theSmallerLimitWinsAndBothAreClamped() {
        val size = PictureSize()
        size.server = 8_000
        assertEquals(8_000, size.limit)
        size.network = 6_000
        assertEquals("the network carries less", 6_000, size.limit)
        size.network = 40_000
        size.server = 20_000
        assertEquals(20_000, size.limit)
        size.network = 10_000
        assertEquals(10_000, size.limit)
        size.server = 100
        assertEquals("clamped to the protocol's 3,000", 3_000, size.server)
        assertEquals(3_000, size.limit)
        size.server = 1_000_000
        size.network = 1_000_000
        assertEquals("clamped to the protocol's 40,000", 40_000, size.limit)
        size.network = 0
        assertEquals(3_000, size.network)
        size.server = null
        size.network = 40_000
        assertEquals("forgotten (another Fitboard): the default again", 30_000, size.limit)
    }

    @Test
    fun aRoundTripIsNotASlowNetwork() {
        // The second real session: 9 to 11 pictures a second went out whatever their size (each waits for the server's
        // answer), a quarter of the 12 wanted were "held back", and the pictures shrank to 96 × 128 for the whole set.
        val size = PictureSize()
        size.server = 18_000
        repeat(20) { size.sent(rate = 9.5, held = 12) }
        assertEquals("plenty get out: the TV's wish stands", 18_000, size.limit)
        // Too few get out and some are held back: smaller, step by step, but never mush.
        repeat(3) { size.sent(rate = 3.0, held = 20) }
        assertTrue("smaller: ${size.limit}", size.limit in 9_000..9_300)
        repeat(20) { size.sent(rate = 3.0, held = 20) }
        assertEquals(PictureSize.NETWORK_FLOOR_BYTES, size.limit)
        val plan = size.plan()
        assertTrue("still a picture: ${plan.w} × ${plan.h}", plan.w >= 168)
        // Between enough and plenty: left alone. Plenty again: back up to the TV's wish.
        size.sent(rate = 6.0, held = 5)
        assertEquals(PictureSize.NETWORK_FLOOR_BYTES, size.limit)
        repeat(8) { size.sent(rate = 8.0, held = 3) }
        assertEquals(18_000, size.limit)
        // Too few because nobody wanted more (none held): not the network's doing.
        size.sent(rate = 2.0, held = 0)
        assertEquals(18_000, size.limit)
    }

    @Test
    fun theLadderKeepsTheShapeAndNeverGrowsPastTheLargest() {
        val rungs = PictureSize.RUNGS
        assertEquals(LivePicture.OUT_W to LivePicture.OUT_H, rungs.first())
        for ((w, h) in rungs) {
            assertEquals("3 : 4: $w × $h", w * 4, h * 3)
            assertTrue("whole JPEG blocks: $w × $h", w % 8 == 0 && h % 8 == 0)
        }
        for (i in 1 until rungs.size) {
            assertTrue("10–20 % fewer across: ${rungs[i]}", rungs[i].first in (rungs[i - 1].first * 0.8).toInt()..(rungs[i - 1].first * 0.9).toInt())
            assertTrue(PictureSize.RUNG_BYTES[i] < PictureSize.RUNG_BYTES[i - 1])
        }
        assertEquals(rungs.size, PictureSize.RUNG_BYTES.size)
        var q = 0.0
        for (quality in PictureSize.Q_MIN..PictureSize.Q_MAX) {
            val f = PictureSize.qualityFactor(quality)
            assertTrue("more quality, more bytes: $quality", f > q)
            q = f
        }
        assertEquals(1.0, PictureSize.qualityFactor(PictureSize.Q_AIM), 1e-9)
    }

    @Test
    fun aSmallerLimitMeansFewerPixelsFirstThenQuality() {
        val size = PictureSize()
        var last = Int.MAX_VALUE
        for (limit in listOf(40_000, 30_000, 20_000, 14_000, 10_000, 8_000, 6_000, 4_000, 3_000)) {
            size.server = limit
            val plan = size.plan()
            assertTrue("$limit: ${plan.w} wide after $last", plan.w <= last)
            last = plan.w
            assertTrue("$limit: predicted ${plan.predicted}", plan.predicted <= limit)
            // Pixels go first: above the smallest rung the quality stays at least the aimed one.
            if (plan.rung < PictureSize.RUNGS.lastIndex) assertTrue("$limit: quality ${plan.quality}", plan.quality >= PictureSize.Q_AIM)
            assertTrue(plan.quality in PictureSize.Q_MIN..PictureSize.Q_MAX)
        }
        assertEquals("the smallest picture for the smallest limit", PictureSize.RUNGS.last().first, last)
    }

    @Test
    fun aNewLimitIsFollowedFromTheNextPictureAndBusierScenesGetSmallerOnes() {
        val size = PictureSize()
        assertTrue(size.plan().w >= 432)
        size.server = 8_000
        val small = size.plan()
        assertTrue("the very next picture: ${small.w}", small.w <= 288)
        // Pictures twice as big as predicted: the next ones are made smaller.
        repeat(3) { size.took(small, small.predicted * 2) }
        val smaller = size.plan()
        assertTrue("${smaller.w} × q${smaller.quality} after ${small.w} × q${small.quality}", smaller.w < small.w)
        assertTrue(smaller.predicted <= 8_000)
        // A plain scene (a third of the predicted size) lets them grow back, a rung at a time with room to spare.
        repeat(20) { val p = size.plan(); size.took(p, p.predicted / 3) }
        assertTrue(size.plan().w > small.w)
        size.server = 40_000
        assertEquals(480, size.plan().w)
    }
}

/**
 * Real JPEGs (Android's own encoder, through Robolectric's native graphics) of a busy, photo-like scene through
 * [LivePicture.render], the way the phone makes them: the cut copied every `step`th pixel as in [LivePicture.offer],
 * then turned, scaled, marked and encoded.
 *
 * With GRIPPY_LIVE_FRAME pointing at a real camera picture (a JPEG; it is read, never copied anywhere), the table of
 * bytes per rung and quality is written for it too, to GRIPPY_LIVE_OUT (a directory, default: the build's reports);
 * that is how [PictureSize.RUNG_BYTES] was measured.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LivePictureTests {
    private val whole = Cut(0.0, 0.0, 1.0, 1.0)

    /** As [LivePicture.offer] does: every [step]th pixel of [scene]. */
    private fun decimate(scene: Bitmap, step: Int): Bitmap {
        if (step == 1) return scene
        val w = scene.width / step; val h = scene.height / step
        val all = IntArray(scene.width * scene.height).also { scene.getPixels(it, 0, scene.width, 0, 0, scene.width, scene.height) }
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) out[y * w + x] = all[y * step * scene.width + x * step]
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /** The cut ([scene], upright) copied for a [w] × [h] picture, as the phone copies it. */
    private fun copied(scene: Bitmap, w: Int, h: Int): Bitmap =
        decimate(scene, (minOf(scene.width, scene.height) / minOf(w, h)).coerceIn(1, 4))

    private fun plan(rung: Int, quality: Int, limit: Int = 40_000): PictureSize.Plan {
        val (w, h) = PictureSize.RUNGS[rung]
        return PictureSize.Plan(w, h, quality, rung, limit, 0)
    }

    @Test
    fun everyLimitIsKeptFromTheFirstPictureOn() {
        val scene = busyRoom(960, 1280, seed = 7)
        val report = StringBuilder("limit → pictures (w×h q bytes), busy room 960×1280\n")
        for (limit in listOf(40_000, 30_000, 25_000, 20_000, 16_000, 12_000, 10_000, 8_000, 6_000, 5_000, 4_000, 3_000)) {
            val picture = LivePicture { true }
            picture.size.server = limit
            val made = ArrayList<String>()
            // One second of pictures: the scene moves a little between them (a fresh grain of noise each time).
            for (i in 0 until 12) {
                val p = picture.size.plan()
                val src = copied(if (i % 2 == 0) scene else busyRoom(960, 1280, seed = 7, grain = 100 + i), p.w, p.h)
                val jpeg = picture.render(p, src, 0, whole, doubleArrayOf(0.5, 0.6), i / 12.0)
                made += "${p.w}×${p.h} q${p.quality} ${jpeg.size}"
                assertTrue("limit $limit, picture $i: ${p.w}×${p.h} q${p.quality} came out ${jpeg.size} bytes", jpeg.size <= limit)
                assertTrue(p.quality >= PictureSize.Q_MIN)
            }
            report.append("$limit → ${made.first()} … ${made.last()}\n")
        }
        reports().resolve("live-picture-limits.txt").writeText(report.toString())
    }

    @Test
    fun eachRungComesInUnderItsTableAtTheAimedQuality() {
        val table = StringBuilder()
        val measured = arrayListOf("busy room" to measure(busyRoom(960, 1280, seed = 7), table, "busy room (synthetic)"))
        // The real frame, when there is one on this machine.
        System.getenv("GRIPPY_LIVE_FRAME")?.let { File(it) }?.takeIf { it.isFile }?.let { file ->
            val frame = BitmapFactory.decodeFile(file.path)!!.copy(Bitmap.Config.ARGB_8888, true)
            // A JPEG already lost its sensor noise; the camera's own frames have it, so try it with some put back.
            val frame2 = scale(frame, frame.width * 2, frame.height * 2)
            measured += "real frame" to measure(frame2, table, "real frame ×2 (${file.name})")
            measured += "real frame σ2" to measure(grain(frame2, 2.0, Random(1)), table, "real frame ×2 + grain σ2")
            measured += "real frame σ4" to measure(grain(frame2, 4.0, Random(1)), table, "real frame ×2 + grain σ4")
        }
        reports().resolve("live-picture-ladder.txt").writeText(table.toString())
        for ((name, rows) in measured) for (r in PictureSize.RUNGS.indices) {
            val bytes = rows[r][PictureSize.Q_AIM]!!
            assertTrue("$name ${PictureSize.RUNGS[r]}: $bytes bytes, table ${PictureSize.RUNG_BYTES[r]}", bytes <= PictureSize.RUNG_BYTES[r])
            // And at every other quality, near the table times the quality's factor at most (what is left over, the
            // pictures' own sizes correct).
            for ((q, b) in rows[r]) {
                val predicted = PictureSize.RUNG_BYTES[r] * PictureSize.qualityFactor(q, PictureSize.RUNGS[r].first)
                assertTrue("$name ${PictureSize.RUNGS[r]} q$q: $b bytes, predicted ${predicted.toInt()}", b <= predicted * 1.04)
            }
        }
    }

    /** Bytes at every rung and quality for [scene] (upright, as big as the camera's cut), written to [table]. */
    private fun measure(scene: Bitmap, table: StringBuilder, name: String): List<Map<Int, Int>> {
        val qualities = listOf(50, 55, 60, 65, 70, 75, 80, 85)
        val picture = LivePicture { true }
        table.append("$name, ${scene.width}×${scene.height}\nrung      " + qualities.joinToString("") { "q%-7d".format(it) } + " render ms at q70\n")
        return PictureSize.RUNGS.indices.map { r ->
            val (w, h) = PictureSize.RUNGS[r]
            val src = copied(scene, w, h)
            val row = qualities.associateWith { q -> picture.render(plan(r, q), src, 0, whole, null, 0.0).size }
            // How long one picture takes at this size (the copy left out): warmed up, then the best of 5 averages.
            repeat(3) { picture.render(plan(r, 70), src, 0, whole, null, 0.0) }
            val ms = (0 until 5).minOf {
                val t0 = System.nanoTime()
                repeat(5) { picture.render(plan(r, 70), src, 0, whole, null, 0.0) }
                (System.nanoTime() - t0) / 5e6
            }
            table.append("%-9s ".format("${w}×$h") + qualities.joinToString("") { "%-8d".format(row[it]) } + " %.2f\n".format(ms))
            row
        }.also { table.append('\n') }
    }

    @Test
    fun smallerPicturesTakeLessTimeToMake() {
        val scene = busyRoom(960, 1280, seed = 3)
        val picture = LivePicture { true }
        fun ms(r: Int): Double {
            val (w, h) = PictureSize.RUNGS[r]
            val src = copied(scene, w, h)
            repeat(5) { picture.render(plan(r, 70), src, 0, whole, null, 0.0) }
            return (0 until 5).minOf {
                val t0 = System.nanoTime()
                repeat(4) { picture.render(plan(r, 70), src, 0, whole, null, 0.0) }
                (System.nanoTime() - t0) / 4e6
            }
        }
        val big = ms(0)
        val mid = ms(PictureSize.RUNGS.indexOfFirst { it.first == 240 })
        assertTrue("480×640 %.2f ms, 240×320 %.2f ms".format(big, mid), mid < big * 0.6)
    }

    @Test
    fun theMarkOnTheWeightShowsAtTheSmallestSize() {
        val scene = busyRoom(960, 1280, seed = 11)
        val r = PictureSize.RUNGS.lastIndex
        val (w, h) = PictureSize.RUNGS[r]
        val src = copied(scene, w, h)
        val weight = doubleArrayOf(0.4, 0.55)
        val plain = LivePicture { true }.render(plan(r, PictureSize.Q_MIN), src, 0, whole, null, 0.0)
        val marked = LivePicture { true }.render(plan(r, PictureSize.Q_MIN), src, 0, whole, weight, 0.0)
        reports().resolve("live-picture-mark-${w}x$h.jpg").writeBytes(marked)
        val a = BitmapFactory.decodeByteArray(plain, 0, plain.size)
        val b = BitmapFactory.decodeByteArray(marked, 0, marked.size)
        // Around the ring (the blue line and the white halo on both sides of it), at the lowest quality: clearly
        // different from the room behind it.
        val cx = weight[0] * w; val cy = weight[1] * h
        val radius = maxOf(17.0 * w / LivePicture.OUT_W, LivePicture.MIN_RING_PX.toDouble())
        var change = 0.0
        var n = 0
        for (dr in -2..2) for (i in 0 until 48) {
            val x = (cx + (radius + dr) * cos(i * 2 * Math.PI / 48)).toInt(); val y = (cy + (radius + dr) * sin(i * 2 * Math.PI / 48)).toInt()
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            change += maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
            n++
        }
        change /= n
        assertTrue("around the ring the picture changes by %.0f levels on average".format(change), change > 60)
        assertTrue("the ring is at least ${LivePicture.MIN_RING_PX} pixels across the middle", radius >= LivePicture.MIN_RING_PX)
    }

    private fun reports(): File =
        (System.getenv("GRIPPY_LIVE_OUT")?.let { File(it) } ?: File("build/reports/live-picture")).apply { mkdirs() }

    private fun scale(b: Bitmap, w: Int, h: Int): Bitmap = Bitmap.createScaledBitmap(b, w, h, true)

    companion object {
        /**
         * A photo-like room, upright, made up so no real picture has to be in the repo: a lit wall with a soft
         * shading, a picture on it full of small detail, furniture with stripes and folds, objects on the floor,
         * some writing, and camera grain. As heavy for a JPEG as the real room (more, at the smaller sizes).
         */
        fun busyRoom(fullW: Int, fullH: Int, seed: Int, grain: Int = seed): Bitmap {
            val rnd = Random(seed)
            // Drawn at half the size and enlarged, so edges are as soft as a phone camera's.
            val w = fullW / 2; val h = fullH / 2
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(0f, 0f, w * 0.3f, h.toFloat(), Color.rgb(196, 92, 104), Color.rgb(150, 60, 72), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
            // Soft blotches of light on the wall.
            repeat(40) {
                p.color = Color.argb(18, rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))   // (faint)
                c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.6f, 40f + rnd.nextFloat() * w * 0.3f, p)
            }
            // A picture on the wall: lots of small strokes.
            val px = w * 0.42f; val py = h * 0.2f; val pw = w * 0.56f; val ph = h * 0.2f
            p.color = Color.rgb(220, 214, 190); c.drawRect(px, py, px + pw, py + ph, p)
            repeat(900) {
                p.color = muted(rnd)
                val x = px + rnd.nextFloat() * pw; val y = py + rnd.nextFloat() * ph
                c.drawRect(x, y, x + 1f + rnd.nextFloat() * w * 0.012f, y + 1f + rnd.nextFloat() * h * 0.03f, p)
            }
            // A bed or sofa: a pale cover with folds, a dark frame under it.
            val top = h * 0.66f
            p.color = Color.rgb(222, 224, 230); c.drawRect(0f, top, w.toFloat(), h * 0.85f, p)
            p.strokeWidth = 2f
            repeat(90) {
                p.color = Color.argb(70, 120, 120, 140)
                val x = rnd.nextFloat() * w
                c.drawLine(x, top, x + rnd.nextFloat() * 60 - 30, h * 0.85f, p)
            }
            p.color = Color.rgb(40, 34, 30); c.drawRect(0f, h * 0.85f, w.toFloat(), h * 0.88f, p)
            p.color = Color.rgb(200, 196, 186); c.drawRect(0f, h * 0.88f, w.toFloat(), h.toFloat(), p)
            // A person and things: dark and light shapes with stripes and edges.
            repeat(30) {
                p.color = muted(rnd)
                val x = rnd.nextFloat() * w; val y = h * 0.35f + rnd.nextFloat() * h * 0.6f
                val ww = 20f + rnd.nextFloat() * w * 0.2f; val hh = 20f + rnd.nextFloat() * h * 0.15f
                if (rnd.nextBoolean()) c.drawRect(x, y, x + ww, y + hh, p) else c.drawOval(x, y, x + ww, y + hh, p)
                if (rnd.nextInt(3) == 0) {
                    p.color = muted(rnd); p.strokeWidth = 3f
                    var s = 0f
                    while (s < ww) { c.drawLine(x + s, y, x + s, y + hh, p); s += 7f + rnd.nextFloat() * 6 }
                }
            }
            p.color = Color.rgb(30, 30, 36); p.textSize = h * 0.022f
            repeat(6) { c.drawText("Grippy 12 kg · rep ${rnd.nextInt(30)}", rnd.nextFloat() * w * 0.6f, h * (0.9f + 0.015f * it), p) }
            return grain(Bitmap.createScaledBitmap(b, fullW, fullH, true), GRAIN, Random(grain))
        }

        /** Camera grain of the synthetic room (σ, levels). */
        const val GRAIN = 2.0

        /** A colour of a room: muted, not a test card's. */
        private fun muted(rnd: Random): Int {
            val grey = 40 + rnd.nextInt(170)
            fun ch() = (grey + rnd.nextInt(-45, 46)).coerceIn(0, 255)
            return Color.rgb(ch(), ch(), ch())
        }

        /** Camera grain: a little noise on every pixel, darker parts a little noisier. */
        fun grain(src: Bitmap, sigma: Double, rnd: Random): Bitmap {
            val w = src.width; val h = src.height
            val px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
            for (i in px.indices) {
                val c = px[i]
                val n = (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * 2 * sigma
                fun ch(v: Int) = (v + n + (rnd.nextDouble() - 0.5) * sigma).toInt().coerceIn(0, 255)
                px[i] = Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }
    }
}
