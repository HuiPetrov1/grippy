// SPDX-License-Identifier: MPL-2.0
// Grippy: tests for the live set on the TV: the protocol's messages, the set's phases, and the WebSocket
// publisher against a real WebSocket server. Not part of upstream.

package app.grippy.fitboard

import app.grippy.camera.FatigueState
import app.grippy.camera.LiveOut
import app.grippy.camera.LiveRef
import app.grippy.camera.LiveRep
import app.grippy.camera.LiveSummary
import app.grippy.camera.Zone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private fun parse(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
private fun JsonObject.t(): String = this["t"]!!.jsonPrimitive.content

private val REP = LiveRep(1, 2100, 1700, 640, 900, 1.0, 1.0, true)
private val TIRED = FatigueState(14230, 0.62, Zone.Slowing, 3, 0.19, 0.04, "Reps 19% slower")

class LiveMessagesTests {
    @Test
    fun theMessagesHaveTheProtocolsShape() {
        val set = parse(LiveMessages.set("1796170000123", "counting", "Pronation", 2.0, "left", 3, 8, null, null, "weight", 29))
        assertEquals("set", set.t())
        assertEquals("counting", set["phase"]!!.jsonPrimitive.content)
        assertEquals(2.0, set["kg"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(3, set["index"]!!.jsonPrimitive.int)
        assertFalse("inMs only while counting down", set.containsKey("inMs"))
        val noKg = parse(LiveMessages.set("x", "ready", "", null, null, 0, 0, null, 1500, "none", 0))
        assertEquals(JsonNull, noKg["kg"])
        assertEquals(1500, noKg["restMs"]!!.jsonPrimitive.int)
        assertFalse(noKg.containsKey("index"))

        val s = parse(LiveMessages.samples(listOf(5120, 5153), listOf(0.412, 0.431)))
        assertEquals(listOf("5120", "5153"), s["ms"]!!.jsonArray.map { it.jsonPrimitive.content })
        val ref = parse(LiveMessages.ref(LiveRef(0.4, 0.57, null)))
        assertEquals(JsonNull, ref["cm"])
        val rep = parse(LiveMessages.rep(REP))
        assertEquals(listOf("t", "n", "ms", "dur", "up", "down", "rom", "speed"), rep.keys.toList())
        val f = parse(LiveMessages.fatigue(TIRED))
        assertEquals("slowing", f["zone"]!!.jsonPrimitive.content)
        assertEquals(3, f["repsLeft"]!!.jsonPrimitive.int)
        val end = parse(LiveMessages.end("id", 1, 41500, LiveSummary(listOf(REP), 1700, 640, 0.31, 0.94, 0.8, "Stopped 1–2 reps short of failure")))
        assertEquals(1, end["list"]!!.jsonArray.size)
        assertEquals("Stopped 1–2 reps short of failure", end["summary"]!!.jsonObject["verdict"]!!.jsonPrimitive.content)
        assertFalse(end["list"]!!.jsonArray[0].jsonObject.containsKey("t"))
    }
}

class LiveSessionTests {
    private var clock = 1_000L
    private val sent = ArrayList<Pair<String, Boolean>>()
    private val session = LiveSession(object : LiveSink {
        override fun text(json: String, droppable: Boolean) { sent += json to droppable }
    }) { clock }

    private fun kinds() = sent.map { parse(it.first).let { m -> if (m.t() == "set") "set:" + m["phase"]!!.jsonPrimitive.content else m.t() } }

    @Test
    fun aSetGoesThroughItsPhasesInOrder() {
        session.viewers = 1
        session.opened("Pronation")
        session.plan("Pronation", 2.0, "left", 1, 4, 5_000)
        val countdown = parse(sent.last().first)
        assertEquals(5_000, countdown["inMs"]!!.jsonPrimitive.int)
        clock += 5_000
        session.counting("Pronation")
        session.live(listOf(LiveOut.Samples(intArrayOf(10, 43), doubleArrayOf(0.4, 0.41))))
        clock += 250; session.tick()
        session.live(listOf(LiveOut.Ref(LiveRef(0.4, 0.57, null)), LiveOut.Rep(REP), LiveOut.Tired(TIRED)))
        session.plan("Pronation", 2.0, "right", 2, 4, 0)     // the next set arrives while counting: ignored for now
        session.ended(emptyList(), LiveSummary(listOf(REP), 1700, 640, 0.0, 1.0, 0.1, "Too few reps to judge"), 1, 4_000)
        session.plan("Pronation", 2.0, "right", 2, 4, 0)     // …and after: shown once the set is off the screen
        clock += LiveSession.DONE_MS; session.tick()
        session.close()
        assertEquals(
            listOf("set:ready", "set:countdown", "set:counting", "s", "ref", "rep", "fatigue", "end", "set:done", "set:ready", "bye"),
            kinds(),
        )
        // The countdown's set and the counting one share an id; the ready one after says what is next and the rest so far.
        val ids = sent.map { parse(it.first) }.filter { it.t() == "set" }.map { it["id"]!!.jsonPrimitive.content }
        assertEquals(ids[1], ids[2])
        val ready = sent.map { parse(it.first) }.last { it.t() == "set" }
        assertEquals("right", ready["side"]!!.jsonPrimitive.content)
        assertEquals(LiveSession.DONE_MS.toInt(), ready["restMs"]!!.jsonPrimitive.int)
        assertTrue("samples are droppable", sent.first { parse(it.first).t() == "s" }.second)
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
        session.live(listOf(LiveOut.Samples(intArrayOf(9000), doubleArrayOf(0.5))))
        clock += 200; session.tick()
        assertEquals(listOf("s"), kinds())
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
    fun aReconnectSendsTheSetAndTheReferenceAgain() {
        session.counting("Curl")
        session.live(listOf(LiveOut.Ref(LiveRef(0.4, 0.57, 14.5))))
        sent.clear()
        session.reconnected()
        assertEquals(listOf("set:counting", "ref"), kinds())
    }

    @Test
    fun aCountdownThatNeverStartsGoesBackToReady() {
        session.plan("Curl", null, null, 1, 2, 3_000)
        clock += 3_000 + LiveSession.COUNTDOWN_GRACE_MS
        session.tick()
        assertEquals("set:ready", kinds().last())
    }
}

/** The publisher against a WebSocket server on this machine (OkHttp's MockWebServer). */
class FitboardLiveTests {
    private val server = MockWebServer().apply { start() }
    private val texts = LinkedBlockingQueue<String>()
    private val pictures = LinkedBlockingQueue<ByteString>()
    private val servers = CopyOnWriteArrayList<WebSocket>()

    private fun accept(viewers: Int) {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                servers += webSocket
                webSocket.send("""{"t":"viewers","n":$viewers}""")
            }
            override fun onMessage(webSocket: WebSocket, text: String) { texts += text }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { pictures += bytes }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        }).build())
    }

    @After fun stop() = server.close()

    private fun base() = server.url("/").toString().trimEnd('/')

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (!ok()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what"); Thread.sleep(20) }
    }

    @Test
    fun itConnectsWithTheKeyAndSaysWhatItIsTold() {
        accept(viewers = 1)
        val connected = LinkedBlockingQueue<Int>()
        val live = FitboardLive(base(), "w_key", object : FitboardLive.Listener {
            override fun connected() { connected += 1 }
        })
        assertEquals(1, connected.poll(8, TimeUnit.SECONDS))
        val request = server.takeRequest()
        assertEquals("Bearer w_key", request.headers["Authorization"])
        assertTrue(request.url.toString(), request.url.encodedPath == "/api/live/publish" && request.url.queryParameter("v") == "1")
        waitFor("viewers") { live.viewers == 1 }
        live.text(LiveMessages.set("a", "ready", "", null, null, 0, 0, null, null, "none", 0))
        assertEquals("set", parse(texts.poll(8, TimeUnit.SECONDS)!!).t())
        assertTrue(live.picture(byteArrayOf(-1, -40, 1, 2, 3)))
        assertEquals(5, pictures.poll(8, TimeUnit.SECONDS)!!.size)
        // The server's ping is answered.
        servers.first().send("""{"t":"ping"}""")
        assertEquals("pong", parse(texts.poll(8, TimeUnit.SECONDS)!!).t())
        live.close()
        assertEquals("bye", parse(texts.poll(8, TimeUnit.SECONDS)!!).t())
    }

    @Test
    fun noViewersMeansNoPictures() {
        accept(viewers = 0)
        val live = FitboardLive(base(), "k", object : FitboardLive.Listener {})
        waitFor("connected") { live.connected }
        Thread.sleep(200)
        assertFalse(live.wantsPicture)
        assertFalse(live.picture(byteArrayOf(1, 2, 3)))
        // A TV opens.
        servers.first().send("""{"t":"viewers","n":2}""")
        waitFor("viewers") { live.wantsPicture }
        assertTrue(live.picture(byteArrayOf(1, 2, 3)))
        assertEquals(3, pictures.poll(8, TimeUnit.SECONDS)!!.size)
        // …and closes again.
        servers.first().send("""{"t":"viewers","n":0}""")
        waitFor("no viewers") { !live.wantsPicture }
        assertFalse(live.picture(byteArrayOf(1)))
        live.close()
    }

    @Test
    fun itReconnectsByItselfAndResends() {
        accept(viewers = 1)
        accept(viewers = 1)
        val opens = LinkedBlockingQueue<Long>()
        val live = FitboardLive(base(), "k", object : FitboardLive.Listener {
            override fun connected() { opens += System.currentTimeMillis() }
        })
        opens.poll(8, TimeUnit.SECONDS)!!
        waitFor("viewers") { live.viewers == 1 }
        val lostAt = System.currentTimeMillis()
        servers.first().close(1001, "going away")
        waitFor("viewers reset") { live.viewers == 0 || servers.size > 1 }
        val again = opens.poll(8, TimeUnit.SECONDS)!!
        // The protocol's first retry is after 1 s.
        assertTrue("reconnected after ${again - lostAt} ms", again - lostAt in 800..4_000)
        assertEquals(2, server.requestCount)
        live.text("""{"t":"set"}""")
        waitFor("text on the new socket") { texts.isNotEmpty() }
        live.close()
    }

    @Test
    fun aDeadAddressNeverThrowsOrBlocks() {
        val live = FitboardLive("http://127.0.0.1:1", "k", object : FitboardLive.Listener {})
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
        println("Viewer got: ${kinds.groupingBy { it }.eachCount()}, pictures by size ${pictures.groupingBy { it }.eachCount()}")
        println("Sets seen: " + seen.filter { it.contains("\"t\":\"set\"") }.map { parse(it).let { m -> "${m["id"]?.jsonPrimitive?.content}/${m["phase"]?.jsonPrimitive?.content}/${m["exercise"]?.jsonPrimitive?.content}" } }.distinct())
        for (k in listOf("set", "s", "ref", "rep", "fatigue", "end", "bye")) assertTrue("viewer got $k: $kinds", k in kinds)
        assertTrue("pictures reached the viewer", pictures.size > 50)
    }
}
