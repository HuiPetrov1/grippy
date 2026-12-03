// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: the WebSockets to the person's Fitboard that carry the set live to the TV.
// No Android in here (OkHttp only), so it is tested against a WebSocket server on the JVM. Not part of upstream.

package app.grippy.fitboard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The publisher's connections (protocol: fitboard docs/live-protocol.md, 1.1). Two WebSockets:
 *  - **main**: every JSON message. It connects at once, and again by itself after any loss (1 s, 2 s, 5 s, then
 *    every 5 s; every 30 s while the key is refused), until [close].
 *  - **pictures** (`&part=pictures`): the JPEGs alone, so a slow network can hold up a picture but never a rep.
 *    The server answers each picture with `got`; at most [Timing.maxUnanswered] go unanswered, beyond that pictures
 *    are skipped, never queued, so the picture rate follows what the network carries (the first set's pictures
 *    sat in the phone's send buffer for seconds, with every rep stuck behind them).
 *
 * A server still on 1.0 takes the pictures connection for a new publisher and closes the main one (code 4000).
 * That is noticed (main closed with 4000 just after the pictures connection opened, before any `got`), the
 * pictures connection is given up for [Timing.oldServerRetryMs] and pictures go on the main connection again,
 * paced by its queue and by how long its pings take to come back.
 *
 * The server may say how big the pictures should be (1.2, `pic`, on either connection): [Listener.pictureBytes].
 *
 * A dead connection is noticed within [Timing.deadMs]: both connections send `{"t":"ping"}` every
 * [Timing.pingMs] (answered by Cloudflare itself) and anything heard back counts as alive; on the pictures
 * connection a missing `got` for [Timing.gotMs] counts as dead too. OkHttp's own 15 s ping took 15–30 s.
 *
 * Nothing here waits on the network: sending only queues (OkHttp writes on its own thread), and what is only worth
 * sending fresh (samples, pictures) is dropped when the network is behind.
 */
class FitboardLive(
    /** The Fitboard's address as pasted on the main phone: `https://host[:port]`. */
    baseUrl: String,
    private val key: String,
    private val listener: Listener,
    private val client: OkHttpClient = shared,
    private val timing: Timing = Timing(),
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "grippy-live").apply { isDaemon = true } },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : LiveSink {
    interface Listener {
        /** The main connection is (again) open: the whole current set should be sent. On OkHttp's thread. */
        fun connected() {}
        /** How many TVs watch now (0 also when the connection is gone). */
        fun viewers(n: Int) {}
        /** How the main connection stands, for the camera phone's screen. */
        fun state(state: State) {}
        /** A line for the log (what went wrong, which way pictures go). */
        fun note(text: String) {}
        /**
         * Protocol 1.2: make each picture about this many bytes or fewer (`{"t":"pic","bytes":N}`, on either
         * connection; already clamped to [MIN_PICTURE_BYTES]..[MAX_PICTURE_BYTES]). Never called by an older server.
         */
        fun pictureBytes(bytes: Int) {}
    }

    enum class State {
        /** First attempt under way. */
        Connecting,
        Live,
        /** The address could not be looked up, or there is no network at all: no internet on this phone. */
        NoInternet,
        /** The key was refused (401 / 403). */
        Refused,
        /** Any other failure: the Fitboard did not answer, or answered with an error. Retrying. */
        Unreachable,
        Closed,
    }

    /** Where pictures go. */
    enum class PictureWay { Separate, OnMain }

    class Timing(
        val pingMs: Long = 1_500,
        val deadMs: Long = 5_000,
        val gotMs: Long = 3_000,
        val tickMs: Long = 250,
        val retryMs: LongArray = longArrayOf(1_000, 2_000, 5_000),
        val refusedRetryMs: Long = 30_000,
        /**
         * After finding a server on 1.0, the pictures connection is tried again this much later. Each try costs the
         * main connection once (the old server takes it for a new publisher), so not within one camera session.
         */
        val oldServerRetryMs: Long = 6 * 60 * 60_000L,
        /** Main closed with 4000 this soon after the pictures connection opened (and no `got` yet): a 1.0 server. */
        val oldServerWindowMs: Long = 5_000,
        /**
         * Two until 3 Dec 2026. At 15 pictures a second one leaves every 67 ms and its answer takes 60 to 100 ms, so
         * with two the third was often held back for nothing; with three the phone's rate is the camera's, and a
         * network that is really behind still shows as three unanswered.
         */
        val maxUnanswered: Int = 3,
        /** Pictures on the main connection (a 1.0 server) wait while a ping is this late. */
        val slowPingMs: Long = 400,
    )

    private val mainUrl = publishUrl(baseUrl)
    private val picturesUrl = "$mainUrl&part=pictures"

    /** One WebSocket and what is known about it. Guarded by the [FitboardLive] lock. */
    private inner class Conn(val pictures: Boolean) {
        var socket: WebSocket? = null
        var open = false
        var attempt = 0
        var nextAttemptAt = 0L
        /** When the last connection attempt began. */
        var startedAt = 0L
        var heardAt = 0L
        var pingedAt = 0L
        /** When the oldest unanswered ping went out; null when every ping was answered. */
        var pingWaitingSince: Long? = null
        // Pictures connection only.
        var sent = 0
        var got = 0
        var everGot = false
        var waitingSince: Long? = null
        val sentAt = LongArray(8)
        val unanswered: Int get() = sent - got
        val name: String get() = if (pictures) "pictures" else "main"
    }

    private val main = Conn(pictures = false)
    private val pics = Conn(pictures = true)
    private var closed = false
    private var refused = false
    private var way = PictureWay.Separate
    private var oldServerUntil = 0L
    /** Pictures connections in a row that never got a `got`. */
    private var silentPictureLinks = 0
    private var lastState: State? = null
    private val stateLock = Any()

    /** TVs watching right now, as the server last said. */
    @Volatile var viewers = 0
        private set
    @Volatile var connected = false
        private set
    /** Samples dropped because the network was behind. */
    @Volatile var dropped = 0
        private set
    /** Pictures skipped because the network had not taken the last ones yet. */
    @Volatile var skipped = 0
        private set
    /** Pictures handed to a socket. */
    @Volatile var picturesSent = 0
        private set
    /** The server's last `pic` (protocol 1.2), clamped; null until one comes. Kept across reconnects. */
    @Volatile var pictureBytes: Int? = null
        private set
    /** Milliseconds from handing the last answered picture to the socket until its `got` (0: none yet). */
    @Volatile var gotMs = 0L
        private set
    val pictureWay: PictureWay get() = synchronized(this) { way }

    init {
        timer.execute { connect(main) }
        timer.scheduleWithFixedDelay({ runCatching { tick() } }, timing.tickMs, timing.tickMs, TimeUnit.MILLISECONDS)
        state(State.Connecting)
    }

    override fun text(json: String, droppable: Boolean) {
        val s = synchronized(this) { if (main.open) main.socket else null } ?: return
        if (droppable && s.queueSize() > MAX_QUEUE_TEXT) { dropped++; return }
        s.send(json)
    }

    /** One JPEG. False when it was not sent (nobody watching, not connected, or the network is behind). */
    fun picture(jpeg: ByteArray): Boolean {
        if (viewers <= 0) return false
        val bytes = jpeg.toByteString()
        val now = clock()
        synchronized(this) {
            if (way == PictureWay.Separate) {
                val s = (if (pics.open) pics.socket else null) ?: return false
                if (pics.unanswered >= timing.maxUnanswered) { skipped++; return false }
                if (!s.send(bytes)) return false
                pics.sentAt[pics.sent % pics.sentAt.size] = now
                pics.sent++
                if (pics.waitingSince == null) pics.waitingSince = now
            } else {
                val s = (if (main.open) main.socket else null) ?: return false
                if (!mainHasRoom(s, now)) { skipped++; return false }
                if (!s.send(bytes)) return false
            }
        }
        picturesSent++
        return true
    }

    /** Whether a picture would be sent now: someone watches and the network has taken the last ones. */
    val wantsPicture: Boolean
        get() {
            if (viewers <= 0) return false
            val now = clock()
            return synchronized(this) {
                if (way == PictureWay.Separate) pics.open && pics.unanswered < timing.maxUnanswered
                else main.open && main.socket?.let { mainHasRoom(it, now) } == true
            }
        }

    /** A 1.0 server, pictures on the main connection: only when nothing waits there and the pings come back quickly. */
    private fun mainHasRoom(s: WebSocket, now: Long): Boolean =
        s.queueSize() < MAX_QUEUE_PICTURES && (main.pingWaitingSince?.let { now - it < timing.slowPingMs } ?: true)

    /** Says [LiveMessages.BYE] (if [bye]) and closes for good. */
    fun close(bye: Boolean = true) {
        val m: WebSocket?
        val p: WebSocket?
        val wasOpen: Boolean
        synchronized(this) {
            if (closed) return
            closed = true
            m = main.socket; p = pics.socket
            wasOpen = main.open
            main.socket = null; pics.socket = null
            main.open = false; pics.open = false
        }
        if (m != null) {
            if (bye && wasOpen) m.send(LiveMessages.BYE)
            m.close(1000, "bye")
        }
        p?.close(1000, "bye")
        setViewers(0)
        connected = false
        state(State.Closed)
        timer.shutdown()
    }

    private fun connect(c: Conn) {
        val url = if (c.pictures) picturesUrl else mainUrl
        synchronized(this) {
            if (closed || c.socket != null) return
            c.startedAt = clock()
        }
        val request = runCatching {
            Request.Builder().url(url).header("Authorization", "Bearer $key").build()
        }.getOrElse { state(State.Unreachable); return }   // not a usable address: nothing to retry
        val s = client.newWebSocket(request, Watcher(c))
        synchronized(this) { if (closed || c.socket != null) s.cancel() else c.socket = s }
    }

    /** Pings, notices dead connections, opens the pictures connection when it is wanted. On [timer]. */
    private fun tick() {
        val now = clock()
        val dead = ArrayList<Pair<Conn, String>>()
        val ping = ArrayList<WebSocket>()
        var openPictures = false
        synchronized(this) {
            if (closed) return
            for (c in listOf(main, pics)) {
                val s = c.socket ?: continue
                if (!c.open) continue
                if (now - c.heardAt > timing.deadMs) { dead += c to "nothing heard for ${now - c.heardAt} ms"; continue }
                val since = c.waitingSince
                if (c.pictures && c.unanswered > 0 && since != null && now - since > timing.gotMs) {
                    dead += c to "no answer to ${c.unanswered} pictures for ${now - since} ms"; continue
                }
                if (now - c.pingedAt >= timing.pingMs) {
                    c.pingedAt = now
                    if (c.pingWaitingSince == null) c.pingWaitingSince = now
                    ping += s
                }
            }
            if (way == PictureWay.OnMain && oldServerUntil in 1..now) {
                way = PictureWay.Separate
                silentPictureLinks = 0
            }
            openPictures = way == PictureWay.Separate && main.open && viewers > 0 && pics.socket == null && now >= pics.nextAttemptAt
        }
        for (s in ping) s.send(PING)
        for ((c, why) in dead) {
            val s = synchronized(this) { c.socket } ?: continue
            listener.safeNote("${c.name} connection dead: $why")
            s.cancel()
            lost(c, s, null, null)
        }
        if (openPictures) connect(pics)
    }

    /** [c]'s socket [s] is gone ([code]: the close code, if it was closed; [response]: the refusal, if any). */
    private fun lost(c: Conn, s: WebSocket, code: Int?, response: Response?, failure: Throwable? = null) {
        var dropPictures: WebSocket? = null
        var dropPicturesOpen = false
        var newState: State? = null
        var note: String? = null
        synchronized(this) {
            if (c.socket !== s) return
            val wasOpen = c.open
            c.socket = null
            c.open = false
            c.pingWaitingSince = null
            val now = clock()
            if (!c.pictures) {
                connected = false
                // (The 4000 can arrive before the pictures connection's own answer, so "began", not "opened".)
                if (code == 4000 && pics.socket != null && !pics.everGot && now - pics.startedAt < timing.oldServerWindowMs) {
                    // A 1.0 server took the pictures connection for a new publisher: pictures go on main again.
                    way = PictureWay.OnMain
                    oldServerUntil = now + timing.oldServerRetryMs
                    dropPictures = pics.socket
                    dropPicturesOpen = pics.open
                    pics.socket = null; pics.open = false
                    pics.sent = 0; pics.got = 0; pics.waitingSince = null
                    note = "the Fitboard is on protocol 1.0: pictures go on the main connection"
                }
                refused = response?.code == 401 || response?.code == 403
                newState = when {
                    refused -> State.Refused
                    wasOpen -> State.Connecting
                    noInternet(failure) -> State.NoInternet
                    else -> State.Unreachable
                }
                val delay = if (refused) timing.refusedRetryMs else timing.retryMs[minOf(c.attempt, timing.retryMs.lastIndex)]
                c.attempt++
                runCatching { timer.schedule({ connect(c) }, delay, TimeUnit.MILLISECONDS) }
                if (!wasOpen && response != null) note = "main connection refused: HTTP ${response.code}"
            } else {
                if (response != null && response.code != 401 && response.code != 403) {
                    // Answered, but not with a WebSocket: a server that does not know the pictures connection.
                    way = PictureWay.OnMain
                    oldServerUntil = now + timing.oldServerRetryMs
                    note = "pictures connection refused (HTTP ${response.code}): pictures go on the main connection"
                } else if (wasOpen && !c.everGot && c.sent > 0 && ++silentPictureLinks >= 2) {
                    way = PictureWay.OnMain
                    oldServerUntil = now + timing.oldServerRetryMs
                    note = "no answers on the pictures connection: pictures go on the main connection"
                }
                if (c.everGot) silentPictureLinks = 0
                c.sent = 0; c.got = 0; c.everGot = false; c.waitingSince = null
                c.nextAttemptAt = now + timing.retryMs[minOf(c.attempt, timing.retryMs.lastIndex)]
                c.attempt++
            }
        }
        dropPictures?.let { if (dropPicturesOpen) it.close(1000, "not supported") else it.cancel() }
        note?.let { listener.safeNote(it) }
        if (!c.pictures) {
            listener.safeNote("main connection lost: ${failure ?: response?.code?.let { "HTTP $it" } ?: code?.let { "closed $it" } ?: "no answer"}")
            setViewers(0)
            newState?.let { state(it) }
        }
    }

    private fun noInternet(t: Throwable?): Boolean =
        t is UnknownHostException || t?.message?.let { "ENETUNREACH" in it || "Network is unreachable" in it } == true

    private fun setViewers(n: Int) {
        if (viewers == n) return
        viewers = n
        runCatching { listener.viewers(n) }
    }

    private fun state(s: State) {
        synchronized(stateLock) {
            if (lastState == s) return
            lastState = s
            runCatching { listener.state(s) }
        }
    }

    private fun Listener.safeNote(text: String) = runCatching { note(text) }

    private inner class Watcher(private val c: Conn) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val now = clock()
            synchronized(this@FitboardLive) {
                if (c.socket !== webSocket) return
                c.open = true
                c.attempt = 0
                c.heardAt = now; c.pingedAt = now
                if (!c.pictures) refused = false
            }
            if (c.pictures) return
            connected = true
            state(State.Live)
            runCatching { listener.connected() }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val now = clock()
            synchronized(this@FitboardLive) {
                if (c.socket !== webSocket) return
                c.heardAt = now
            }
            val m = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            when (runCatching { m["t"]?.jsonPrimitive?.content }.getOrNull()) {
                "pong" -> synchronized(this@FitboardLive) { c.pingWaitingSince = null }
                "viewers" -> runCatching { m["n"]!!.jsonPrimitive.int }.getOrNull()?.let { setViewers(it.coerceAtLeast(0)) }
                "ping" -> webSocket.send(LiveMessages.PONG)
                "got" -> runCatching { m["n"]!!.jsonPrimitive.int }.getOrNull()?.let { n -> got(webSocket, n, now) }
                "pic" -> runCatching { m["bytes"]!!.jsonPrimitive.double }.getOrNull()?.takeIf { it.isFinite() }?.let { pic(it) }
            }
        }

        private fun got(webSocket: WebSocket, n: Int, now: Long) = synchronized(this@FitboardLive) {
            if (!c.pictures || c.socket !== webSocket || n <= c.got || c.sent == 0) return@synchronized
            c.got = minOf(n, c.sent)
            if (!c.everGot) { c.everGot = true; silentPictureLinks = 0 }
            gotMs = now - c.sentAt[(c.got - 1) % c.sentAt.size]
            c.waitingSince = if (c.unanswered > 0) now else null
        }

        /** 1.2's `pic`, from either connection (both are this publisher's, so no need to tell them apart). */
        private fun pic(bytes: Double) {
            val n = bytes.coerceIn(MIN_PICTURE_BYTES.toDouble(), MAX_PICTURE_BYTES.toDouble()).toInt()
            pictureBytes = n
            runCatching { listener.pictureBytes(n) }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            lost(c, webSocket, code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(c, webSocket, code, null)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(c, webSocket, null, response, t)
    }

    companion object {
        /** Exactly these 12 bytes: Cloudflare answers them itself, without waking the relay. */
        const val PING = """{"t":"ping"}"""
        /** Bytes waiting to go out on the main connection above which samples are dropped. */
        const val MAX_QUEUE_TEXT = 64 * 1024L
        /** The range of the server's `pic` (protocol 1.2). */
        const val MIN_PICTURE_BYTES = 3_000
        const val MAX_PICTURE_BYTES = 40_000
        /** A 1.0 server: a picture goes on the main connection only while less than this waits there. */
        const val MAX_QUEUE_PICTURES = 16 * 1024L

        val shared: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                // Every message leaves at once: by default the last part of a picture, and a number sent while one is on
                // its way, wait for the server's acknowledgement of what went before (Nagle), a round trip each.
                .socketFactory(NoDelaySockets)
                // No OkHttp ping: the connections ping themselves every 1.5 s with the protocol's own ping, which
                // notices a dead connection in 5 s instead of 15–30.
                .build()
        }

        /** `https://host` → `wss://host/api/live/publish?v=1` (http → ws, for a Fitboard on the home network). */
        fun publishUrl(base: String): String {
            val b = base.trim().trimEnd('/')
            val ws = when {
                b.startsWith("https://") -> "wss://" + b.removePrefix("https://")
                b.startsWith("http://") -> "ws://" + b.removePrefix("http://")
                b.startsWith("wss://") || b.startsWith("ws://") -> b
                else -> "wss://$b"
            }
            return "$ws/api/live/publish?v=1"
        }
    }
}

/** Plain sockets with TCP_NODELAY set: what is written goes out now, not when the last packet has been acknowledged. */
private object NoDelaySockets : javax.net.SocketFactory() {
    private val base = javax.net.SocketFactory.getDefault()
    private fun java.net.Socket.now(): java.net.Socket = apply { runCatching { tcpNoDelay = true } }
    override fun createSocket(): java.net.Socket = base.createSocket().now()
    override fun createSocket(host: String, port: Int): java.net.Socket = base.createSocket(host, port).now()
    override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int): java.net.Socket =
        base.createSocket(host, port, localHost, localPort).now()
    override fun createSocket(host: java.net.InetAddress, port: Int): java.net.Socket = base.createSocket(host, port).now()
    override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int): java.net.Socket =
        base.createSocket(address, port, localAddress, localPort).now()
}
