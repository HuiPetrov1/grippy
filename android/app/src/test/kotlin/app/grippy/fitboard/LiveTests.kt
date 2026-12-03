// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for the live set on the TV: the protocol's messages, the set's phases, and the WebSocket
// publisher against a WebSocket server on this machine that acts as a Fitboard on protocol 1.1 or 1.0.
// Not part of upstream.

package app.grippy.fitboard

import app.grippy.camera.FatigueState
import app.grippy.camera.LiveOut
import app.grippy.camera.LiveRef
import app.grippy.camera.LiveRep
import app.grippy.camera.LiveSummary
import app.grippy.camera.PictureSize
import app.grippy.camera.Zone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun parse(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
private fun JsonObject.t(): String = this["t"]!!.jsonPrimitive.content
private fun JsonObject.int(k: String): Int = this[k]!!.jsonPrimitive.int

private val REP = LiveRep(1, 2100, 1700, 640, 900, 1.0, 1.0, true)
private val TIRED = FatigueState(14230, 0.62, Zone.Slowing, 3, 0.19, 0.04, "Reps 19% slower")
private fun summary(reps: List<LiveRep> = emptyList()) = LiveSummary(reps, 1700, 640, 0.31, 0.94, 0.8, "Stopped 1–2 reps short of failure")

/**
 * What a TV makes of the messages, as the protocol says: reps by number (a number seen again replaces), a new set
 * in countdown/counting forgets the last one's, `end` replaces the list, and `count` in `set` is what it shows.
 */
private class Tv {
    var id: String? = null
    var counting: String? = null
    val reps = sortedMapOf<Int, JsonObject>()
    var count: Int? = null
    var end: JsonObject? = null

    fun take(text: String) {
        val m = parse(text)
        when (m.t()) {
            "set" -> {
                val phase = m["phase"]!!.jsonPrimitive.content
                val id = m["id"]!!.jsonPrimitive.content
                if ((phase == "countdown" || phase == "counting") && id != counting) { reps.clear(); end = null; count = null; counting = id }
                this.id = id
                count = m["count"]?.jsonPrimitive?.int ?: count
            }
            "rep" -> reps[m.int("n")] = m
            "end" -> { end = m; reps.clear(); for (r in m["list"]!!.jsonArray) reps[r.jsonObject.int("n")] = r.jsonObject }
        }
    }

    /** The count on the TV's screen. */
    val shown: Int get() = count ?: end?.int("reps") ?: reps.size
}

class LiveMessagesTests {
    @Test
    fun theMessagesHaveTheProtocolsShape() {
        val set = parse(LiveMessages.set("1796170000123", "counting", "Pronation", 2.0, "left", 3, 8, null, null, "weight", 29))
        assertEquals("set", set.t())
        assertEquals("counting", set["phase"]!!.jsonPrimitive.content)
        assertEquals(2.0, set["kg"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(3, set.int("index"))
        assertFalse("inMs only while counting down", set.containsKey("inMs"))
        assertFalse("no count, seen or hint unless known", set.containsKey("count") || set.containsKey("seen") || set.containsKey("hint"))
        val noKg = parse(LiveMessages.set("x", "ready", "", null, null, 0, 0, null, 1500, "none", 0))
        assertEquals(JsonNull, noKg["kg"])
        assertEquals(1500, noKg.int("restMs"))
        assertFalse(noKg.containsKey("index"))
        val v11 = parse(LiveMessages.set("x", "counting", "", null, null, 0, 0, null, null, "none", 30, count = 12, seen = false, hint = "Can't see the weight"))
        assertEquals(12, v11.int("count"))
        assertFalse(v11["seen"]!!.jsonPrimitive.boolean)
        assertEquals("Can't see the weight", v11["hint"]!!.jsonPrimitive.content)

        val s = parse(LiveMessages.samples(listOf(5120, 5153), listOf(0.412, 0.431)))
        assertEquals(listOf("5120", "5153"), s["ms"]!!.jsonArray.map { it.jsonPrimitive.content })
        val ref = parse(LiveMessages.ref(LiveRef(0.4, 0.57, null)))
        assertEquals(JsonNull, ref["cm"])
        val rep = parse(LiveMessages.rep(REP))
        assertEquals(listOf("t", "n", "ms", "dur", "up", "down", "rom", "speed"), rep.keys.toList())
        assertEquals(listOf("t", "n", "ms"), parse(LiveMessages.rep(5, 14230)).keys.toList())   // 1.1's instant rep
        val f = parse(LiveMessages.fatigue(TIRED))
        assertEquals("slowing", f["zone"]!!.jsonPrimitive.content)
        assertEquals(3, f.int("repsLeft"))
        val end = parse(LiveMessages.end("id", 1, 41500, summary(listOf(REP))))
        assertEquals(1, end["list"]!!.jsonArray.size)
        assertEquals("Stopped 1–2 reps short of failure", end["summary"]!!.jsonObject["verdict"]!!.jsonPrimitive.content)
        assertFalse(end["list"]!!.jsonArray[0].jsonObject.containsKey("t"))
    }

    @Test
    fun endStaysUnder16KbWithTheTrueTotal() {
        val many = (1..500).map { LiveRep(it, it * 1_234_567, 123_456, 123_456, 123_456, 0.123456789, 0.987654321, true) }
        val text = LiveMessages.end("1796170000123-1", 500, 999_999_999, LiveSummary(many, 123_456, 123_456, 0.123456789, 0.987654321, 0.5, "x".repeat(5_000)))
        assertTrue("end is ${text.toByteArray().size} bytes", text.toByteArray().size < 16 * 1024)
        val end = parse(text)
        assertEquals(500, end.int("reps"))
        val list = end["list"]!!.jsonArray.map { it.jsonObject.int("n") }
        assertTrue("at most the last 120 reps: ${list.size}", list.size <= LiveMessages.END_MAX_REPS)
        assertEquals("the last ones", 500, list.last())
        assertEquals((list.first()..500).toList(), list)
    }
}

class LiveSessionTests {
    private var clock = 1_000L
    private val sent = ArrayList<Pair<String, Boolean>>()
    private val session = LiveSession(object : LiveSink {
        override fun text(json: String, droppable: Boolean) { sent += json to droppable }
    }) { clock }

    private fun kinds() = sent.map { parse(it.first).let { m -> if (m.t() == "set") "set:" + m["phase"]!!.jsonPrimitive.content else m.t() } }
    private fun messages() = sent.map { parse(it.first) }

    @Test
    fun aSetGoesThroughItsPhasesInOrder() {
        session.viewers = 1
        session.opened("Pronation")
        session.plan("Pronation", 2.0, "left", 1, 4, 5_000)
        val countdown = parse(sent.last().first)
        assertEquals(5_000, countdown.int("inMs"))
        clock += 5_000
        session.counting("Pronation")
        session.live(listOf(LiveOut.Samples(intArrayOf(10, 43), doubleArrayOf(0.4, 0.41))))
        clock += 250; session.tick()
        session.live(listOf(LiveOut.Ref(LiveRef(0.4, 0.57, null)), LiveOut.Rep(REP), LiveOut.Tired(TIRED)))
        session.plan("Pronation", 2.0, "right", 2, 4, 0)     // the next set arrives while counting: ignored for now
        session.ended(emptyList(), summary(listOf(REP)), 1, 4_000)
        session.plan("Pronation", 2.0, "right", 2, 4, 0)     // …and after: shown once the set is off the screen
        clock += LiveSession.DONE_MS; session.tick()
        session.close()
        assertEquals(
            // The measured rep came first, so the count's arrival only needs the `set` that carries it.
            listOf("set:ready", "set:countdown", "set:counting", "s", "ref", "rep", "fatigue", "set:counting", "end", "set:done", "set:ready", "bye"),
            kinds(),
        )
        // The countdown's set and the counting one share an id; the ready one after says what is next and the rest so far.
        val ids = messages().filter { it.t() == "set" }.map { it["id"]!!.jsonPrimitive.content }
        assertEquals(ids[1], ids[2])
        val ready = messages().last { it.t() == "set" }
        assertEquals("right", ready["side"]!!.jsonPrimitive.content)
        assertEquals(LiveSession.DONE_MS.toInt(), ready.int("restMs"))
        assertEquals(1, messages().last { it.t() == "set" && it["phase"]!!.jsonPrimitive.content == "done" }.int("count"))
        assertTrue("samples are droppable", sent.first { parse(it.first).t() == "s" }.second)
    }

    @Test
    fun aRepGoesOutTheInstantTheCountGoesUp() {
        session.counting("Curl")
        clock += 1_500
        sent.clear()
        session.live(emptyList(), count = 1)
        assertEquals(listOf("rep", "set:counting"), kinds())
        val rep = messages()[0]
        assertEquals(1, rep.int("n")); assertEquals(1_500, rep.int("ms"))
        assertFalse("bare: not measured yet", rep.containsKey("dur"))
        assertEquals(1, messages()[1].int("count"))
        // Two at once (the counter is sure after a few): both numbers, then the count.
        sent.clear()
        session.live(emptyList(), count = 3)
        assertEquals(listOf(2, 3), messages().filter { it.t() == "rep" }.map { it.int("n") })
        assertEquals(3, messages().last().int("count"))
        // Same count again: nothing.
        sent.clear()
        session.live(emptyList(), count = 3)
        assertEquals(emptyList<String>(), kinds())
        // Measured in the same frame as counted: the measured one alone, no bare one before it.
        session.live(listOf(LiveOut.Rep(LiveRep(4, 2000, 900, 400, 500, 1.0, 1.0, false))), count = 4)
        assertEquals(listOf("rep", "set:counting"), kinds())
        assertTrue(messages()[0].containsKey("dur"))
        // Corrected down: the `set` alone, at once.
        sent.clear()
        session.live(emptyList(), count = 2)
        assertEquals(listOf("set:counting"), kinds())
        assertEquals(2, messages()[0].int("count"))
    }

    /**
     * The first real set: the measuring stopped at rep 47 (the weight was no longer followed) while the phone
     * counted on to 60. Whatever the measuring says, the TV must show the phone's count after every frame, and the
     * `end` must hold it.
     */
    @Test
    fun theTvsCountIsAlwaysThePhonesCount() {
        val tv = Tv()
        val session = LiveSession(object : LiveSink { override fun text(json: String, droppable: Boolean) = tv.take(json) }) { clock }
        session.viewers = 1
        session.counting("Wrist extension")
        val measured = ArrayList<LiveRep>()
        var phone = 0
        val rnd = java.util.Random(7)
        for (frame in 0 until 30 * 70) {
            clock += 33
            if (frame % 30 == 29) phone++
            if (frame == 900 && phone > 3) phone -= 2   // the counter changed its mind once
            val outs = ArrayList<LiveOut>()
            // Measured reps only up to 47, a little late, sometimes with numbers of their own (another counter's).
            if (frame % 30 == 2 && phone in 1..47) {
                val n = if (rnd.nextInt(10) == 0) phone + 1 else phone
                LiveRep(n, (clock - 1_000).toInt(), 900, 400, 500, 1.0, 1.0, true).also { measured += it; outs += LiveOut.Rep(it) }
            }
            session.live(outs, phone)
            assertEquals("frame $frame", phone, tv.shown)
            if (frame % 6 == 0) session.tick()
        }
        assertTrue(phone > 60)
        session.ended(emptyList(), summary(measured.filter { it.n <= 47 }), phone, 70_000)
        assertEquals(phone, tv.shown)
        assertEquals(phone, tv.end!!.int("reps"))
        assertEquals((1..phone).toList(), tv.reps.keys.toList())
    }

    @Test
    fun samplesGoOutAtLeastEvery70Ms() {
        session.viewers = 1
        session.counting("Curl")
        sent.clear()
        val at = ArrayList<Long>()
        var samples = 0
        val sink = ArrayList<Pair<String, Boolean>>()
        // Frames every 33 ms (with a hiccup now and then), the tick every 50 ms, as on the phone.
        var nextTick = clock + LiveSession.TICK_MS
        for (i in 0 until 300) {
            clock += if (i % 37 == 0) 61 else 33
            while (nextTick <= clock) { session.tick(); nextTick += LiveSession.TICK_MS }
            session.live(listOf(LiveOut.Samples(intArrayOf(i * 33), doubleArrayOf(0.5))))
            for (m in sent) if (parse(m.first).t() == "s") { at += clock; samples += parse(m.first)["ms"]!!.jsonArray.size }
            sink += sent; sent.clear()
        }
        session.tick()
        assertTrue(at.size > 100)
        val gaps = at.zipWithNext { a, b -> b - a }
        assertTrue("longest gap between samples: ${gaps.max()} ms", gaps.max() <= 70)
        assertTrue("every sample went out: $samples", samples >= 299)
    }

    @Test
    fun theHeartbeatComesEveryTwoSecondsAndSamplesOnlyForViewers() {
        session.opened("")
        session.counting("Curl")
        sent.clear()
        repeat(25) {
            session.live(listOf(LiveOut.Samples(intArrayOf(it * 40), doubleArrayOf(0.5))))
            clock += 200; session.tick()
        }
        assertEquals(listOf("set:counting", "set:counting"), kinds())   // 5 s: two heartbeats, no samples (nobody watches)
        session.viewers = 1
        sent.clear()
        clock += 33
        session.live(listOf(LiveOut.Samples(intArrayOf(9000), doubleArrayOf(0.5))))
        assertEquals("at once with the frame", listOf("s"), kinds())
    }

    @Test
    fun aBigCatchUpIsCutIntoSmallMessages() {
        session.viewers = 1
        session.counting("Curl")
        sent.clear()
        session.live(listOf(LiveOut.Samples(IntArray(450) { it * 33 }, DoubleArray(450) { 0.123456 })))
        clock += 200; session.tick()
        assertEquals(3, sent.size)
        assertTrue(sent.all { it.first.length < 16_000 })
    }

    @Test
    fun aReconnectSendsTheWholeSetAgain() {
        session.counting("Curl")
        clock += 3_000
        session.live(listOf(LiveOut.Ref(LiveRef(0.4, 0.57, 14.5))), count = 3)
        session.live(listOf(LiveOut.Rep(LiveRep(2, 1900, 900, 400, 500, 1.0, 1.0, true)), LiveOut.Tired(TIRED)))
        sent.clear()
        session.reconnected()
        assertEquals(listOf("set:counting", "ref", "rep", "rep", "rep", "fatigue"), kinds())
        assertEquals(3, messages()[0].int("count"))
        assertTrue("rep 2 as measured", messages()[3].containsKey("dur"))
        assertFalse("reps 1 and 3 as counted", messages()[2].containsKey("dur") || messages()[4].containsKey("dur"))

        // The set ends while the connection is down: the reconnect brings the end too, through the rest…
        session.ended(emptyList(), summary(), 4, 9_000)
        clock += LiveSession.DONE_MS; session.tick()
        sent.clear()
        session.reconnected()
        assertEquals(listOf("set:ready", "ref", "rep", "rep", "rep", "rep", "fatigue", "end"), kinds())
        assertEquals(4, messages().last().int("reps"))
        // …but not once the next set has begun.
        session.plan("Curl", null, null, 2, 3, 5_000)
        sent.clear()
        session.reconnected()
        assertEquals(listOf("set:countdown"), kinds())
    }

    @Test
    fun aReconnectBeforeAnySetSaysOnlyWhereItStands() {
        session.opened("Curl")
        sent.clear()
        session.reconnected()
        assertEquals(listOf("set:ready"), kinds())
    }

    @Test
    fun aCountdownThatNeverStartsGoesBackToReady() {
        session.plan("Curl", null, null, 1, 2, 3_000)
        clock += 3_000 + LiveSession.COUNTDOWN_GRACE_MS
        session.tick()
        assertEquals("set:ready", kinds().last())
    }

    @Test
    fun seenAndHintGoOutAtOnceWhenTheyChange() {
        session.opened("Curl")
        sent.clear()
        session.status("none", 30, seen = false, hint = "Can't see the weight: move the camera so the plates are in the picture")
        assertEquals(listOf("set:ready"), kinds())
        assertFalse(messages()[0]["seen"]!!.jsonPrimitive.boolean)
        sent.clear()
        session.status("none", 29, seen = false, hint = "Can't see the weight: move the camera so the plates are in the picture")
        assertEquals("only the frame rate changed: wait for the heartbeat", emptyList<String>(), kinds())
        session.status("weight", 30, seen = true, hint = null)
        assertEquals(listOf("set:ready"), kinds())
        assertFalse(messages()[0].containsKey("hint"))
    }
}

/**
 * A Fitboard on this machine (OkHttp's MockWebServer) that does what the real one does with publishers:
 * protocol 1.1 (a pictures connection of its own, `got` for every picture) or 1.0 (every publish connection is a
 * new publisher that replaces the old one with 4000; no `got`).
 */
private class FakeFitboard(var v11: Boolean = true, var answerGot: Boolean = true, val viewers: Int = 1) : AutoCloseable {
    val server = MockWebServer()
    /** JSON from the phone on the main connection, pings left out. */
    val texts = LinkedBlockingQueue<String>()
    val mainPictures = LinkedBlockingQueue<ByteString>()
    val sidePictures = LinkedBlockingQueue<ByteString>()
    val mains = CopyOnWriteArrayList<WebSocket>()
    val sides = CopyOnWriteArrayList<WebSocket>()
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    @Volatile var mute = false
    @Volatile var refuse = 0

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (refuse != 0) return MockResponse.Builder().code(refuse).build()
                val side = v11 && request.url.queryParameter("part") == "pictures"
                return MockResponse.Builder().webSocketUpgrade(Publisher(side)).build()
            }
        }
        server.start()
    }

    fun base() = server.url("/").toString().trimEnd('/')

    private inner class Publisher(val side: Boolean) : WebSocketListener() {
        val got = AtomicInteger()

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val list = if (side) sides else mains
            // A new publisher (1.0: any; 1.1: of the same part) replaces the older one.
            for (old in list) old.close(4000, "replaced by a new publisher")
            if (!v11) for (old in sides) old.close(4000, "replaced by a new publisher")
            list += webSocket
            webSocket.send("""{"t":"viewers","n":$viewers}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (mute) return
            val t = parse(text).t()
            if (t == "ping") { webSocket.send(LiveMessages.PONG); return }
            if (t == "pong") return
            if (!side) texts += text
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (mute) return
            if (side) {
                sidePictures += bytes
                if (answerGot) webSocket.send("""{"t":"got","n":${got.incrementAndGet()}}""")
            } else mainPictures += bytes
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    override fun close() = server.close()
}

/** The publisher against [FakeFitboard]. */
class FitboardLiveTests {
    private val fitboard = FakeFitboard()
    private val quick = FitboardLive.Timing(pingMs = 200, deadMs = 1_000, gotMs = 600, tickMs = 50, retryMs = longArrayOf(300, 300, 300))
    private val opened = ArrayList<FitboardLive>()

    @After fun stop() {
        for (l in opened) l.close(bye = false)
        fitboard.close()
    }

    private fun live(listener: FitboardLive.Listener = object : FitboardLive.Listener {}, timing: FitboardLive.Timing = quick, base: String = fitboard.base()) =
        FitboardLive(base, "w_key", listener, timing = timing).also { opened += it }

    private fun waitFor(what: String, ms: Long = 8_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!ok()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what"); Thread.sleep(10) }
    }

    @Test
    fun itConnectsWithTheKeyAndSaysWhatItIsTold() {
        val connected = LinkedBlockingQueue<Int>()
        val live = live(object : FitboardLive.Listener { override fun connected() { connected += 1 } })
        assertEquals(1, connected.poll(8, TimeUnit.SECONDS))
        val request = fitboard.requests.first()
        assertEquals("Bearer w_key", request.headers["Authorization"])
        assertTrue(request.url.toString(), request.url.encodedPath == "/api/live/publish" && request.url.queryParameter("v") == "1")
        assertNull("the first connection is the main one", request.url.queryParameter("part"))
        waitFor("viewers") { live.viewers == 1 }
        live.text(LiveMessages.set("a", "ready", "", null, null, 0, 0, null, null, "none", 0))
        assertEquals("set", parse(fitboard.texts.poll(8, TimeUnit.SECONDS)!!).t())
        // The server's ping is answered.
        fitboard.mains.first().send("""{"t":"ping"}""")
        live.close()
        assertEquals("bye", parse(fitboard.texts.poll(8, TimeUnit.SECONDS)!!).t())
    }

    @Test
    fun picturesGoOnTheirOwnConnectionAndTheNumbersAlone() {
        val live = live()
        waitFor("the pictures connection") { live.wantsPicture }
        val side = fitboard.requests.last()
        assertEquals("pictures", side.url.queryParameter("part"))
        assertEquals("Bearer w_key", side.headers["Authorization"])
        repeat(20) {
            waitFor("room for picture $it") { live.wantsPicture }
            assertTrue(live.picture(byteArrayOf(-1, -40, it.toByte())))
        }
        live.text("""{"t":"rep","n":1,"ms":10}""")
        assertEquals("rep", parse(fitboard.texts.poll(8, TimeUnit.SECONDS)!!).t())
        waitFor("all pictures") { fitboard.sidePictures.size == 20 }
        assertEquals("no picture on the main connection", 0, fitboard.mainPictures.size)
        assertEquals(FitboardLive.PictureWay.Separate, live.pictureWay)
        assertEquals(1, fitboard.mains.size)
    }

    @Test
    fun atMostThreePicturesWaitForAnAnswerTheRestAreSkipped() {
        // Three since 3 Dec 2026 (two before): at 15 pictures a second the answer to one is often still on its way
        // when the one after next is ready.
        fitboard.answerGot = false
        val live = live(timing = FitboardLive.Timing(pingMs = 200, deadMs = 5_000, gotMs = 60_000, tickMs = 50))
        waitFor("the pictures connection") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(1)))
        assertTrue(live.picture(byteArrayOf(2)))
        assertTrue(live.wantsPicture)
        assertTrue(live.picture(byteArrayOf(3)))
        assertFalse(live.wantsPicture)
        val started = System.nanoTime()
        repeat(50) { assertFalse("skipped, not queued", live.picture(ByteArray(30_000))) }
        assertTrue("skipping is instant", System.nanoTime() - started < 100_000_000)
        assertEquals(50, live.skipped)
        waitFor("the three") { fitboard.sidePictures.size == 3 }
        Thread.sleep(200)
        assertEquals(3, fitboard.sidePictures.size)
        // The answer comes: room again.
        fitboard.sides.last().send("""{"t":"got","n":1}""")
        waitFor("room after got") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(4)))
        assertFalse(live.wantsPicture)
    }

    @Test
    fun noAnswerToPicturesMeansADeadConnectionAndAServerThatNeverAnswersGetsThemOnMain() {
        fitboard.answerGot = false
        val notes = CopyOnWriteArrayList<String>()
        val live = live(object : FitboardLive.Listener { override fun note(text: String) { notes += text } })
        waitFor("the pictures connection") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(1)))
        // No `got` for 0.6 s: closed and opened again…
        waitFor("a second pictures connection") { fitboard.sides.size >= 2 }
        waitFor("the second pictures connection") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(2)))
        // …and when that one never answers either, pictures go on the main connection.
        waitFor("pictures on main", 5_000) { live.pictureWay == FitboardLive.PictureWay.OnMain }
        assertTrue(notes.toString(), notes.any { "no answers" in it })
        waitFor("room on main") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(3)))
        assertEquals(3, fitboard.mainPictures.poll(8, TimeUnit.SECONDS)!![0].toInt())
        assertEquals("the main connection was never dropped for it", 1, fitboard.mains.size)
    }

    @Test
    fun anOldServerGetsThePicturesOnTheMainConnection() {
        fitboard.v11 = false
        val connects = AtomicInteger()
        val live = live(object : FitboardLive.Listener { override fun connected() { connects.incrementAndGet() } })
        // The pictures connection takes the main one's place on a 1.0 server (4000): the phone notices and goes back.
        waitFor("pictures on main") { live.pictureWay == FitboardLive.PictureWay.OnMain }
        waitFor("main again") { live.connected && connects.get() >= 2 }
        waitFor("room on main") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(-1, -40, 9)))
        assertEquals(9, fitboard.mainPictures.poll(8, TimeUnit.SECONDS)!![2].toInt())
        live.text("""{"t":"set"}""")
        waitFor("text") { fitboard.texts.any { it == """{"t":"set"}""" } }
        // And it stays that way: no new pictures connection tearing down the main one every few seconds.
        val requests = fitboard.requests.size
        Thread.sleep(1_500)
        assertEquals(requests, fitboard.requests.size)
        assertTrue(live.connected)
    }

    @Test
    fun theServersPictureSizeComesOnEitherConnectionAndIsClamped() {
        val wished = LinkedBlockingQueue<Int>()
        // What the camera does with it (TvStream): the limit the pictures are made under.
        val size = PictureSize()
        val live = live(object : FitboardLive.Listener {
            override fun pictureBytes(bytes: Int) { size.server = bytes; wished += bytes }
        })
        waitFor("the pictures connection") { live.wantsPicture }
        assertNull("nothing until the server says", live.pictureBytes)
        assertEquals(30_000, size.limit)
        val before = size.plan().w

        fitboard.mains.last().send("""{"t":"pic","bytes":8000}""")
        assertEquals("on the main connection", 8_000, wished.poll(8, TimeUnit.SECONDS))
        assertEquals(8_000, size.limit)
        assertTrue("the next picture is smaller: ${size.plan().w} after $before", size.plan().w < before)
        fitboard.sides.last().send("""{"t":"pic","bytes":12000}""")
        assertEquals("on the pictures connection", 12_000, wished.poll(8, TimeUnit.SECONDS))
        fitboard.sides.last().send("""{"t":"pic","bytes":100}""")
        assertEquals("clamped to 3,000", 3_000, wished.poll(8, TimeUnit.SECONDS))
        fitboard.mains.last().send("""{"t":"pic","bytes":1000000}""")
        assertEquals("clamped to 40,000", 40_000, wished.poll(8, TimeUnit.SECONDS))
        assertEquals("the default network limit is no limit; the server's 40,000 stands", 40_000, size.limit)
        // Nonsense is ignored; the next good one is taken.
        fitboard.mains.last().send("""{"t":"pic","bytes":"lots"}""")
        fitboard.mains.last().send("""{"t":"pic"}""")
        fitboard.sides.last().send("""{"t":"pic","bytes":9000.6,"extra":true}""")
        assertEquals(9_000, wished.poll(8, TimeUnit.SECONDS))
        assertEquals(9_000, live.pictureBytes)
        // The smaller limit wins: the network's own.
        size.network = 5_000
        assertEquals(5_000, size.limit)
        // Pictures still go as before.
        assertTrue(live.picture(byteArrayOf(-1, -40, 1)))
        waitFor("the picture") { fitboard.sidePictures.size == 1 }
    }

    @Test
    fun anOldServerNeverSaysAPictureSizeAndNothingChanges() {
        fitboard.v11 = false
        val wished = LinkedBlockingQueue<Int>()
        val live = live(object : FitboardLive.Listener { override fun pictureBytes(bytes: Int) { wished += bytes } })
        waitFor("pictures on main") { live.pictureWay == FitboardLive.PictureWay.OnMain }
        waitFor("room on main") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(-1, -40, 9)))
        fitboard.mainPictures.poll(8, TimeUnit.SECONDS)!!
        assertNull(wished.poll(300, TimeUnit.MILLISECONDS))
        assertNull(live.pictureBytes)
        assertEquals("the phone's own default, as before 1.2", 30_000, PictureSize().limit)
    }

    @Test
    fun aDeadConnectionIsNoticedWithinFiveSeconds() {
        val connects = LinkedBlockingQueue<Long>()
        // The real timing (ping every 1.5 s, dead after 5 s), not the quick one.
        live(object : FitboardLive.Listener { override fun connected() { connects += System.nanoTime() } }, timing = FitboardLive.Timing())
        connects.poll(8, TimeUnit.SECONDS)!!
        Thread.sleep(500)
        // The network goes away without a word: nothing comes back any more.
        val silentFrom = System.nanoTime()
        fitboard.mute = true
        val again = connects.poll(12, TimeUnit.SECONDS) ?: throw AssertionError("never noticed")
        val ms = (again - silentFrom) / 1_000_000
        // Noticed after ≤ 5 s of silence, reconnected after the protocol's 1 s.
        assertTrue("reconnected $ms ms after the silence began", ms in 3_500..7_000)
    }

    @Test
    fun itReconnectsByItselfOnTheProtocolsScheduleAndSaysTheWholeSetAgain() {
        val tv = Tv()
        var session: LiveSession? = null
        val opens = LinkedBlockingQueue<Long>()
        val live = live(object : FitboardLive.Listener {
            override fun connected() { session?.reconnected(); opens += System.currentTimeMillis() }
        }, timing = FitboardLive.Timing(pingMs = 200, deadMs = 1_000, tickMs = 50))
        var clock = 0L
        val s = LiveSession(live) { clock }
        session = s
        opens.poll(8, TimeUnit.SECONDS)!!
        s.counting("Curl")
        for (n in 1..5) { clock += 1_000; s.live(emptyList(), n) }
        waitFor("5 reps") { fitboard.texts.count { it.contains("\"t\":\"rep\"") } == 5 }
        // The connection drops; the phone counts on and the set ends before it is back.
        val lostAt = System.currentTimeMillis()
        fitboard.mains.last().close(1001, "going away")
        waitFor("noticed") { !live.connected }
        for (n in 6..8) { clock += 1_000; s.live(emptyList(), n) }
        s.ended(emptyList(), summary(), 8, 8_500)
        val again = opens.poll(8, TimeUnit.SECONDS)!!
        assertTrue("reconnected after ${again - lostAt} ms (the protocol's first retry is after 1 s)", again - lostAt in 800..4_000)
        waitFor("the end") { fitboard.texts.any { it.contains("\"t\":\"end\"") } }
        Thread.sleep(200)
        for (t in fitboard.texts) tv.take(t)
        assertEquals(8, tv.shown)
        assertEquals((1..8).toList(), tv.reps.keys.toList())
        assertEquals(8, tv.end!!.int("reps"))
    }

    @Test
    fun aRefusedKeyAndADeadAddressAreSaidPlainly() {
        fitboard.refuse = 401
        val states = CopyOnWriteArrayList<FitboardLive.State>()
        val live = live(object : FitboardLive.Listener { override fun state(state: FitboardLive.State) { states += state } })
        waitFor("refused") { FitboardLive.State.Refused in states }
        assertFalse(live.connected)

        val nowhere = CopyOnWriteArrayList<FitboardLive.State>()
        live(object : FitboardLive.Listener { override fun state(state: FitboardLive.State) { nowhere += state } }, base = "http://127.0.0.1:1")
        waitFor("unreachable") { FitboardLive.State.Unreachable in nowhere }
        val noName = CopyOnWriteArrayList<FitboardLive.State>()
        live(object : FitboardLive.Listener { override fun state(state: FitboardLive.State) { noName += state } }, base = "https://no-such-host.invalid")
        waitFor("no internet (the name is not found)") { FitboardLive.State.NoInternet in noName }
    }

    @Test
    fun aDeadAddressNeverThrowsOrBlocks() {
        val live = live(base = "http://127.0.0.1:1")
        val started = System.nanoTime()
        repeat(100) { live.text("""{"t":"s"}""", droppable = true); assertFalse(live.picture(ByteArray(30_000))) }
        assertTrue("sending took ${(System.nanoTime() - started) / 1e6} ms", System.nanoTime() - started < 200_000_000)
        assertFalse(live.connected)
        live.close()
        assertEquals("ws://h:8801/api/live/publish?v=1", FitboardLive.publishUrl("http://h:8801/"))
        assertEquals("wss://fit.example.dev/api/live/publish?v=1", FitboardLive.publishUrl("https://fit.example.dev"))
    }
}

/**
 * A whole set against a real Fitboard (its local dev server: `npm run dev` in the fitboard repo), with a viewer
 * attached the way the TV is. Runs only with FITBOARD_LIVE_URL (e.g. http://127.0.0.1:8801), FITBOARD_WRITE_KEY
 * and FITBOARD_VIEW_KEY set; otherwise it does nothing.
 */
class FitboardServerTests {
    @Test
    fun aSetReachesAViewerThroughTheRealServer() {
        val base = System.getenv("FITBOARD_LIVE_URL") ?: return
        val write = System.getenv("FITBOARD_WRITE_KEY") ?: return
        val view = System.getenv("FITBOARD_VIEW_KEY") ?: return
        val seen = LinkedBlockingQueue<String>()
        val pictures = LinkedBlockingQueue<Int>()
        val viewerUrl = FitboardLive.publishUrl(base).replace("/publish", "/view")
        val viewer = FitboardLive.shared.newWebSocket(
            okhttp3.Request.Builder().url(viewerUrl).header("Authorization", "Bearer $view").build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { seen += text }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) { pictures += bytes.size }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { seen += "failure ${response?.code} $t" }
            },
        )
        var session: LiveSession? = null
        val live = FitboardLive(base, write, object : FitboardLive.Listener {
            override fun connected() { session?.reconnected() }
            override fun viewers(n: Int) { session?.viewers = n }
            override fun note(text: String) = println("note: $text")
        })
        val s = LiveSession(live) { System.currentTimeMillis() }
        session = s
        val until = System.currentTimeMillis() + 8_000
        while (live.viewers < 1 && System.currentTimeMillis() < until) Thread.sleep(50)
        assertTrue("the server says a viewer watches", live.viewers >= 1)
        s.viewers = live.viewers
        s.opened("Pronation")
        s.plan("Pronation", 2.0, "left", 1, 2, 1_000)
        Thread.sleep(1_000)
        s.counting("Pronation")
        // A made-up set: 6 reps, heights 30 a second, a picture every 70 ms.
        val reps = ArrayList<LiveRep>()
        for (i in 0 until 6 * 45) {
            val t = i / 30.0
            s.live(listOf(LiveOut.Samples(intArrayOf((t * 1000).toInt()), doubleArrayOf(0.4 + 0.08 * (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * t / 1.5))))))
            if (i % 45 == 44) {
                val n = i / 45 + 1
                s.live(emptyList(), n)
                if (n == 3) s.live(listOf(LiveOut.Ref(LiveRef(0.4, 0.48, null))))
                val rep = LiveRep(n, (t * 1000).toInt(), 1500, 600, 800, 1.0, 1.0 - 0.05 * n, true)
                reps += rep
                s.live(listOf(LiveOut.Rep(rep), LiveOut.Tired(FatigueState((t * 1000).toInt(), 0.1 * n, Zone.Steady, null, 0.05 * n, 0.0, "Holding pace"))))
            }
            if (i % 2 == 0) live.picture(ByteArray(20_000) { if (it < 2) (if (it == 0) -1 else -40) else 7 })
            s.tick()
            Thread.sleep(33)
        }
        s.ended(emptyList(), LiveSummary(reps, 1500, 600, 0.3, 1.0, 0.6, "Slowed 30% by the end"), reps.size, 9_000)
        Thread.sleep(1_000)
        s.close()
        live.close(bye = false)
        Thread.sleep(1_000)
        viewer.close(1000, null)
        val kinds = seen.map { runCatching { parse(it).t() }.getOrDefault(it) }
        println("Viewer got: ${kinds.groupingBy { it }.eachCount()}, pictures by size ${pictures.groupingBy { it }.eachCount()}, pictures went ${live.pictureWay}")
        println("Sets seen: " + seen.filter { it.contains("\"t\":\"set\"") }.map { parse(it).let { m -> "${m["id"]?.jsonPrimitive?.content}/${m["phase"]?.jsonPrimitive?.content}/${m["exercise"]?.jsonPrimitive?.content}" } }.distinct())
        for (k in listOf("set", "s", "ref", "rep", "fatigue", "end", "bye")) assertTrue("viewer got $k: $kinds", k in kinds)
        assertTrue("pictures reached the viewer", pictures.size > 50)
    }
}
