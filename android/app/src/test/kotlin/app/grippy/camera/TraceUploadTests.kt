// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for the camera sets sent to the person's Fitboard for tuning: when a still is taken ([StillPlan]),
// the stills made upright ([Stills.encode]), and how a set is sent ([TraceSender], against a pretend Fitboard).
// Not part of upstream.

package app.grippy.camera

import android.graphics.BitmapFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream
import kotlin.random.Random

class StillPlanTests {
    /** Runs [frames] (t, seen) at 30 a second through a plan; the stills taken, as (t, why). */
    private fun run(seconds: Double, free: (Double) -> Boolean = { true }, seen: (Double) -> Boolean): List<Pair<Double, String>> {
        val plan = StillPlan()
        val out = ArrayList<Pair<Double, String>>()
        var i = 0
        while (i / 30.0 <= seconds) {
            val t = i / 30.0
            plan.next(t, seen(t), free(t))?.let { out += t to it }
            i++
        }
        return out
    }

    @Test
    fun aWeightSeenFromTheStartGetsOneWhenFoundAndThenOneEveryTenSeconds() {
        val stills = run(35.0) { true }
        assertEquals(listOf(StillPlan.FOUND, StillPlan.CLOCK, StillPlan.CLOCK, StillPlan.CLOCK), stills.map { it.second })
        assertEquals(0.0, stills[0].first, 1e-9)
        assertEquals(listOf(10.0, 20.0, 30.0), stills.drop(1).map { Math.round(it.first * 10) / 10.0 })
    }

    @Test
    fun lostForThreeSecondsAndFoundAgainEachGetOne() {
        // Seen 0–5 s, lost 5–12 s, seen again from 12 s.
        val stills = run(14.0) { t -> t < 5.0 || t >= 12.0 }
        assertEquals(listOf(StillPlan.FOUND, StillPlan.UNSEEN, StillPlan.CLOCK, StillPlan.REFOUND), stills.map { it.second })
        assertEquals(8.0, stills[1].first, 0.05)
        assertEquals(12.0, stills[3].first, 0.05)
    }

    @Test
    fun notSeenAtTheStartCountsAsUnseenFromTheStart() {
        val stills = run(6.0) { t -> t >= 4.5 }
        assertEquals(listOf(StillPlan.UNSEEN to 3.0, StillPlan.FOUND to 4.5), stills.map { it.second to Math.round(it.first * 10) / 10.0 })
    }

    @Test
    fun aMomentWaitsForTheStillBeingMadeButNotForLong() {
        // Busy for 0.3 s after the weight is found: the still is taken as soon as it is free.
        val late = run(2.0, free = { t -> t >= 0.3 }) { true }
        assertEquals(StillPlan.FOUND, late.single().second)
        assertEquals(0.3, late.single().first, 0.04)
        // Busy for 2 s: by then the picture would not show the moment any more.
        assertTrue(run(3.0, free = { t -> t >= 2.0 }) { true }.isEmpty())
    }

    @Test
    fun atMostTwelveASetWithRoomKeptForTheMoments() {
        // A long steady set: the clock alone stops at 12 − 4 (the moments' places), the one found leaves 3 kept.
        val steady = run(300.0) { true }
        assertEquals(1, steady.count { it.second == StillPlan.FOUND })
        assertEquals(StillPlan.MAX - (StillPlan.RESERVE - 1), steady.size)
        // A weight lost and found every few seconds: never more than 12, and moments still come late in the set.
        val flaky = run(300.0) { t -> (t % 8.0) < 4.0 }
        assertEquals(StillPlan.MAX, flaky.size)
        assertTrue(flaky.count { it.second != StillPlan.CLOCK } >= StillPlan.RESERVE)
    }

    @Test
    fun aWeightLostAndFoundAtOnceIsOneMoment() {
        // Seen, a single frame unseen at 2 s, seen again: the "found again" comes, but not within half a second of
        // the last still.
        val stills = run(3.0) { t -> Math.abs(t - 2.0) > 0.01 }
        assertEquals(listOf(StillPlan.FOUND, StillPlan.REFOUND), stills.map { it.second })
        val plan = StillPlan()
        assertEquals(StillPlan.FOUND, plan.next(0.0, true, true))
        plan.next(0.1, false, true)
        assertNull("too soon after the last still", plan.next(0.2, true, true))
        assertEquals(StillPlan.REFOUND, plan.next(0.5, true, true))
    }
}

/** The stills as they are made: upright the same way the tracker turns the buffer ([BufferGrey]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StillsTests {
    @Test
    fun aStillIsTheWholeFrameUprightAsTheTrackerSeesIt() {
        val w = 1280; val h = 960
        // A grainy grey picture with one white block near the buffer's top-left corner (white: Robolectric's host
        // graphics keeps its pixels in another byte order than a phone, so colours would not tell the turn).
        val rnd = Random(4)
        val px = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            val g = rnd.nextInt(100, 130).toByte()
            px[i * 4] = g; px[i * 4 + 1] = g; px[i * 4 + 2] = g; px[i * 4 + 3] = -1
        }
        for (y in 40 until 120) for (x in 100 until 200) { val i = (y * w + x) * 4; px[i] = -1; px[i + 1] = -1; px[i + 2] = -1 }
        for (turn in listOf(0, 90, 180, 270)) {
            val jpeg = Stills.encode(px, w, h, turn)
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            val uw = if (turn % 180 == 0) w else h
            val uh = if (turn % 180 == 0) h else w
            assertEquals("turn $turn: width", uw, bmp.width)
            assertEquals("turn $turn: height", uh, bmp.height)
            // Where BufferGrey puts the buffer's (150, 80): its upright (x, y).
            val (ux, uy) = when (turn) {
                90 -> (h - 1 - 80) to 150
                180 -> (w - 1 - 150) to (h - 1 - 80)
                270 -> 80 to (w - 1 - 150)
                else -> 150 to 80
            }
            val c = bmp.getPixel(ux, uy)
            assertTrue("turn $turn: the white block at ($ux, $uy): ${Integer.toHexString(c)}", (c shr 8 and 0xFF) > 200)
            assertTrue("turn $turn: not where the buffer had it", turn == 0 || (bmp.getPixel(150, 80) shr 8 and 0xFF) < 180)
            // Quality 85 keeps the grain: a full-size still of a grainy scene is well over 100 KB.
            assertTrue("turn $turn: ${jpeg.size} bytes", jpeg.size in 100_000..2_000_000)
        }
    }
}

/** How a set is sent, against a pretend Fitboard that keeps what it is sent. */
class TraceSenderTests {
    private val server = MockWebServer()
    private val got = CopyOnWriteArrayList<RecordedRequest>()
    private val parts = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    @Volatile private var refuseAll = 0
    @Volatile private var refuseDone = 0
    private lateinit var dir: File

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                got += request
                if (refuseAll != 0) return MockResponse.Builder().code(refuseAll).build()
                val path = request.url.encodedPath
                if (request.method == "PUT") parts["$path#${request.url.queryParameter("part")}"] = request.body!!.toByteArray()
                if (path.endsWith("/done") && refuseDone != 0) return MockResponse.Builder().code(refuseDone).body("{}").build()
                return MockResponse.Builder().code(200).body("{\"ok\":true}").build()
            }
        }
        server.start()
        dir = Files.createTempDirectory("outbox").toFile().resolve("20261202-143012").apply { mkdirs() }
    }

    @After
    fun stop() {
        server.close()
        dir.parentFile?.deleteRecursively()
    }

    private val sender get() = TraceSender(OkHttpClient(), server.url("/").toString(), "write-key")

    private fun set(): Map<String, ByteArray> {
        val files = mapOf(
            "20261202-143012.json.gz" to Random(1).nextBytes(900),
            "20261202-143012.bin.gz" to Random(2).nextBytes(TraceUpload.PART_BYTES * 2 + 12_345),
            "still-01-t0.0-found.jpg" to Random(3).nextBytes(210_000),
            TraceUpload.NOTES to """{"set":"20261202-143012","exercise":"Wrist curl","counted":9,"durationMs":41000,"seenSec":38.5,"stillCount":1,"stills":[{"n":1}]}""".toByteArray(),
        )
        for ((name, bytes) in files) File(dir, name).writeBytes(bytes)
        File(dir, TraceUpload.READY).createNewFile()
        return files
    }

    @Test
    fun aSetGoesInPartsWithTheWriteKeyThenIsMarkedComplete() {
        val files = set()
        assertEquals(TraceSender.Outcome.Sent, sender.send(dir))
        val puts = got.filter { it.method == "PUT" }
        assertEquals("1 + 3 + 1 + 1 parts", 6, puts.size)
        assertTrue(got.all { it.headers["Authorization"] == "Bearer write-key" })
        assertTrue("no part over 1 MiB", puts.all { it.body!!.size <= TraceUpload.PART_BYTES })
        assertEquals("the trace first, the notes last", "/api/traces/20261202-143012/20261202-143012.json.gz", puts.first().url.encodedPath)
        assertEquals("/api/traces/20261202-143012/set.json", puts.last().url.encodedPath)
        for ((name, bytes) in files) {
            val sent = ByteArrayOutputStream()
            var p = 0
            while (true) { sent.write(parts["/api/traces/20261202-143012/$name#$p"] ?: break); p++ }
            assertArrayEquals(name, bytes, sent.toByteArray())
        }
        val done = got.last()
        assertEquals("/api/traces/20261202-143012/done", done.url.encodedPath)
        val body = Json.parseToJsonElement(done.body!!.utf8()).jsonObject
        val listed = body["files"]!!.jsonObject
        assertEquals(files.keys, listed.keys)
        for ((name, bytes) in files) assertEquals(bytes.size.toLong(), listed[name]!!.jsonPrimitive.long)
        val info = body["info"]!!.jsonObject
        assertEquals(9, info["counted"]!!.jsonPrimitive.int)
        assertFalse("the per-still notes are in set.json, not in the listing", "stills" in info)
        assertFalse("the markers are not sent", got.any { it.url.encodedPath.contains("/.") })
    }

    @Test
    fun withoutANetworkNothingIsLostAndWhatWasSentIsNotSentAgain() {
        set()
        // The Fitboard answers the first parts, then is gone.
        var n = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                got += request
                return if (++n <= 2) MockResponse.Builder().code(200).body("{}").build() else MockResponse.Builder().code(503).build()
            }
        }
        val first = sender.send(dir)
        assertTrue(first is TraceSender.Outcome.Failed && first.again)
        got.clear()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse { got += request; return MockResponse.Builder().code(200).body("{}").build() }
        }
        assertEquals(TraceSender.Outcome.Sent, sender.send(dir))
        assertFalse("the trace's .json was sent whole the first time", got.any { it.url.encodedPath.endsWith(".json.gz") })
        assertTrue(got.any { it.url.encodedPath.endsWith(".bin.gz") })

        // No connection at all: tried again later.
        server.close()
        val none = sender.send(dir)
        assertTrue(none is TraceSender.Outcome.Failed && none.again)
    }

    @Test
    fun aSetBeginningStopsTheSendingBetweenTwoParts() {
        set()
        var asked = 0
        assertEquals(TraceSender.Outcome.Paused, sender.send(dir) { ++asked > 2 })
        assertEquals(2, got.size)
        got.clear()
        assertEquals(TraceSender.Outcome.Sent, sender.send(dir))
        assertEquals("the trace's .bin again from its first part, the rest, and done", 6, got.size)
    }

    @Test
    fun incompleteOnTheFitboardSendsEverythingAgainAndARefusalForGoodIsNotRetried() {
        set()
        refuseDone = 409
        val r = sender.send(dir)
        assertTrue(r is TraceSender.Outcome.Failed && r.again)
        refuseDone = 0
        got.clear()
        assertEquals(TraceSender.Outcome.Sent, sender.send(dir))
        assertEquals(7, got.size)
        refuseAll = 413
        val big = sender.send(dir.also { File(it, TraceUpload.SENT).delete() })
        assertTrue(big is TraceSender.Outcome.Failed && !big.again)
        refuseAll = 401
        val key = sender.send(dir)
        assertTrue("a refused key may be put right on the main phone", key is TraceSender.Outcome.Failed && key.again)
    }

    @Test
    fun theTraceIsGzippedBesideTheStillsAndTheOutboxKeepsTheNewestTen() {
        val traces = Files.createTempDirectory("traces").toFile()
        try {
            val bin = Random(7).nextBytes(50_000)
            File(traces, "20261202-143012.bin").writeBytes(bin)
            File(traces, "20261202-143012.json").writeText("{\"version\":6}\n")
            TraceUpload.prepare(traces, "20261202-143012", dir)
            assertArrayEquals(bin, GZIPInputStream(File(dir, "20261202-143012.bin.gz").inputStream()).readBytes())
            assertEquals("{\"version\":6}\n", GZIPInputStream(File(dir, "20261202-143012.json.gz").inputStream()).readBytes().decodeToString())
            assertTrue("the phone's own copy stays", File(traces, "20261202-143012.bin").exists())
            assertTrue("no half-made file left", dir.listFiles()!!.none { it.name.endsWith(".tmp") })

            val outbox = dir.parentFile!!
            for (i in 0 until 14) File(outbox, "20261203-1000%02d".format(i)).mkdirs()
            TraceUpload.trim(outbox)
            val left = outbox.listFiles()!!.map { it.name }.sorted()
            assertEquals(TraceUpload.WAITING, left.size)
            assertEquals("20261203-100013", left.last())
        } finally {
            traces.deleteRecursively()
        }
    }
}
