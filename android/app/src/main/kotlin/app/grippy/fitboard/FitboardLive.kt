// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: the WebSocket to the person's Fitboard that carries the set live to the TV.
// No Android in here (OkHttp only), so it is tested against a WebSocket server on the JVM. Not part of upstream.

package app.grippy.fitboard

import kotlinx.serialization.json.Json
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
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * One publisher connection (protocol: fitboard docs/live-protocol.md). It connects at once, and again by itself
 * after any loss (1 s, 2 s, 5 s, then every 5 s; every 30 s while the key is refused), until [close].
 *
 * Nothing here ever waits on the network: sending only queues (OkHttp writes on its own thread), and what is only
 * worth sending fresh (samples, pictures) is dropped when the queue is behind, so a slow or dead network can never
 * hold up the camera. Pictures go only while the server says someone is watching ([viewers]).
 */
class FitboardLive(
    /** The Fitboard's address as pasted on the main phone: `https://host[:port]`. */
    baseUrl: String,
    private val key: String,
    private val listener: Listener,
    private val client: OkHttpClient = shared,
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "grippy-live").apply { isDaemon = true } },
) : LiveSink {
    interface Listener {
        /** Connected (again): the current set and reference should be sent. On OkHttp's thread. */
        fun connected() {}
        /** How many TVs watch now (0 also when the connection is gone). */
        fun viewers(n: Int) {}
    }

    private val url = publishUrl(baseUrl)
    private var socket: WebSocket? = null
    private var open = false
    private var closed = false
    private var attempt = 0
    private var refused = false

    /** TVs watching right now, as the server last said. */
    @Volatile var viewers = 0
        private set
    @Volatile var connected = false
        private set
    /** Pictures and samples dropped because the network was behind, for the screen's diagnostics. */
    @Volatile var dropped = 0
        private set

    init { timer.execute { connect() } }

    override fun text(json: String, droppable: Boolean) {
        val s = synchronized(this) { if (open) socket else null } ?: return
        if (droppable && s.queueSize() > MAX_QUEUE_TEXT) { dropped++; return }
        s.send(json)
    }

    /** One JPEG. False when it was not sent (nobody watching, not connected, or the network is behind). */
    fun picture(jpeg: ByteArray): Boolean {
        if (viewers <= 0) return false
        val s = synchronized(this) { if (open) socket else null } ?: return false
        if (s.queueSize() > MAX_QUEUE_PICTURES) { dropped++; return false }
        return s.send(jpeg.toByteString())
    }

    /** Whether a picture would be taken now: someone watches and the last ones have gone out. */
    val wantsPicture: Boolean
        get() = viewers > 0 && synchronized(this) { open && (socket?.queueSize() ?: Long.MAX_VALUE) <= MAX_QUEUE_PICTURES }

    /** Says [LiveMessages.BYE] (if [bye]) and closes for good. */
    fun close(bye: Boolean = true) {
        val s: WebSocket?
        synchronized(this) {
            if (closed) return
            closed = true
            s = socket
            socket = null
        }
        if (s != null) {
            if (bye && open) s.send(LiveMessages.BYE)
            s.close(1000, "bye")
        }
        open = false
        setViewers(0)
        connected = false
        timer.shutdown()
    }

    private fun connect() {
        synchronized(this) { if (closed || socket != null) return }
        val request = runCatching {
            Request.Builder().url(url).header("Authorization", "Bearer $key").build()
        }.getOrElse { return }   // not a usable address: nothing to retry
        val s = client.newWebSocket(request, Watcher())
        synchronized(this) { if (closed) s.cancel() else socket = s }
    }

    private fun lost(s: WebSocket) {
        synchronized(this) {
            if (socket !== s) return
            socket = null
            open = false
            connected = false
        }
        setViewers(0)
        if (closed) return
        val delay = if (refused) REFUSED_RETRY_MS else RETRY_MS[minOf(attempt, RETRY_MS.lastIndex)]
        attempt++
        runCatching { timer.schedule({ connect() }, delay, TimeUnit.MILLISECONDS) }
    }

    private fun setViewers(n: Int) {
        if (viewers == n) return
        viewers = n
        runCatching { listener.viewers(n) }
    }

    private inner class Watcher : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(this@FitboardLive) {
                if (socket !== webSocket) return
                open = true
                attempt = 0
                refused = false
            }
            connected = true
            runCatching { listener.connected() }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val m = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            when (runCatching { m["t"]?.jsonPrimitive?.content }.getOrNull()) {
                "viewers" -> runCatching { m["n"]!!.jsonPrimitive.int }.getOrNull()?.let { setViewers(it.coerceAtLeast(0)) }
                "ping" -> webSocket.send(LiveMessages.PONG)
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            lost(webSocket)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(webSocket)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            refused = response?.code == 401 || response?.code == 403
            lost(webSocket)
        }
    }

    companion object {
        /** Reconnect after 1 s, 2 s, 5 s, then every 5 s (the protocol's "Keeping the connection"). */
        val RETRY_MS = longArrayOf(1_000, 2_000, 5_000)
        /** A refused key will not start working by itself; the main phone sends the link at every wake. */
        const val REFUSED_RETRY_MS = 30_000L
        /** Bytes waiting to go out above which samples are dropped… */
        const val MAX_QUEUE_TEXT = 256 * 1024L
        /** …and above which no picture is sent: about two pictures. */
        const val MAX_QUEUE_PICTURES = 80 * 1024L

        val shared: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                // WebSocket pings keep phone networks from dropping a quiet connection, and notice a dead one.
                .pingInterval(15, TimeUnit.SECONDS)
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
