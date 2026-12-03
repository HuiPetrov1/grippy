// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: the set live on the person's TV while the camera is open. Not part of upstream.

package app.grippy.camera

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import app.grippy.fitboard.FitboardLive
import app.grippy.fitboard.LiveSession
import app.grippy.fitboard.LiveSink
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Ties the camera screen to the person's Fitboard: the set's phases, the count and the measurements
 * ([LiveSession]) go over the main WebSocket and the pictures ([LivePicture]) over their own ([FitboardLive]).
 * In `ready` and `countdown` a picture is the camera's whole view (for aiming); while counting it is cut around the
 * arm and the weight ([LiveCrop]). Runs only with a TV link from the main phone and the switch on (Settings →
 * Camera phone). Safe from the main thread and the analysis thread; nothing here waits on the network.
 *
 * [onLine]: one short line for the camera phone's screen saying whether the TV is being reached ("" when there is
 * no TV link at all). From any thread.
 */
class TvStream(context: Context, private val onLine: (String) -> Unit = {}) {
    private val app = context.applicationContext
    @Volatile private var publisher: FitboardLive? = null
    private var link: Pair<String, String>? = null
    private val session = LiveSession(object : LiveSink {
        override fun text(json: String, droppable: Boolean) { publisher?.text(json, droppable) }
    }) { SystemClock.elapsedRealtime() }
    private val ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "grippy-tv-tick").apply { isDaemon = true } }
    private val picture = LivePicture { jpeg -> publisher?.picture(jpeg) == true }
    @Volatile private var crop: LiveCrop? = null
    private var lastPictureAt = 0.0
    @Volatile private var state = FitboardLive.State.Connecting
    @Volatile private var line = ""
    /** Pictures due while the network had not taken the last ones yet (since the last [report]). */
    @Volatile private var held = 0
    /** The person has locked the weight: its mark on the pictures says so. */
    @Volatile var locked = false
    private var lastHeldAt = 0.0
    private var reportedAt = SystemClock.elapsedRealtime()

    /** Whether the camera should look at more pixels for the TV's picture: a link is there and the switch is on. */
    val wanted: Boolean get() = CameraRole.tvLive(app) && CameraRole.tvLink(app) != null

    init {
        ticker.scheduleWithFixedDelay({ runCatching { session.tick() } }, LiveSession.TICK_MS, LiveSession.TICK_MS, TimeUnit.MILLISECONDS)
        ticker.scheduleWithFixedDelay({ runCatching { report() } }, REPORT_MS, REPORT_MS, TimeUnit.MILLISECONDS)
    }

    /** The camera opened (main thread). */
    fun start(exercise: String) {
        connect()
        session.opened(exercise)
    }

    /** A new link from the main phone (it has been saved already). */
    fun linkChanged() = connect()

    private fun connect() {
        val saved = CameraRole.tvLink(app)
        val now = if (CameraRole.tvLive(app)) saved else null
        if (now == link && (publisher != null || now == null)) { showLine(); return }
        listening?.gone = true
        publisher?.close(bye = true)
        publisher = null
        link = now
        // Another Fitboard (or none): its wish for the pictures' size is not known yet.
        picture.size.server = null
        state = FitboardLive.State.Connecting
        if (now == null) { showLine(); return }
        val l = Listening().also { listening = it }
        val made = runCatching { FitboardLive(now.first, now.second, l) }.onFailure { Log.w(TAG, "no live link", it) }.getOrNull()
        publisher = made
        // A quick server can open the connection before [publisher] is set, and that first resend went nowhere.
        if (made?.connected == true) session.reconnected()
        showLine()
    }

    @Volatile private var listening: Listening? = null

    /** One publisher's news; ignored once that publisher has been replaced (its last words come late). */
    private inner class Listening : FitboardLive.Listener {
        @Volatile var gone = false
        override fun connected() { if (!gone) session.reconnected() }
        override fun viewers(n: Int) { if (!gone) { session.viewers = n; showLine() } }
        override fun state(state: FitboardLive.State) { if (!gone) { this@TvStream.state = state; showLine() } }
        /** Protocol 1.2: the server says how big a picture the TV can take; from the next picture on. */
        override fun pictureBytes(bytes: Int) {
            if (gone) return
            if (picture.size.server != bytes) Log.i(TAG, "the TV takes pictures of $bytes bytes")
            picture.size.server = bytes
        }
        override fun note(text: String) { Log.i(TAG, text) }
    }

    /** What the screen says about the TV, in plain words. */
    private fun showLine() {
        val text = when {
            CameraRole.tvLink(app) == null -> ""
            !CameraRole.tvLive(app) -> "TV: off (Settings → Camera phone)"
            publisher == null -> "TV: the link from the main phone does not work"
            else -> when (state) {
                FitboardLive.State.Live -> if (session.viewers > 0) "TV: live" else "TV: connected · no TV watching"
                FitboardLive.State.Connecting -> "TV: connecting…"
                FitboardLive.State.NoInternet -> "TV: no internet on this phone"
                FitboardLive.State.Refused -> "TV: key refused · set the TV link again on the main phone"
                FitboardLive.State.Unreachable -> "TV: can't reach your Fitboard · trying again"
                FitboardLive.State.Closed -> ""
            }
        }
        if (text == line) return
        line = text
        runCatching { onLine(text) }
    }

    fun plan(info: CamCommand.Info) =
        session.plan(info.exercise, info.kg, info.hand?.key, info.index, info.of, info.countdownMs)

    fun counting(exercise: String) = session.counting(exercise)

    /**
     * How the camera stands. Protocol 1.1: only the weight is followed, so anything else is `none`. [seen]: whether
     * the weight is in the picture right now (null: cannot tell); [hint]: one plain line when the person has to do
     * something.
     */
    fun status(tracking: Tracking, fps: Int, seen: Boolean? = null, hint: String? = null) =
        session.status(if (tracking == Tracking.Weight) "weight" else "none", fps, seen, hint)

    /** Analysis thread: the set's measurements, and the count the phone shows after this frame (the TV's count). */
    fun live(outs: List<LiveOut>, count: Int? = null) {
        if (outs.isNotEmpty() || count != null) session.live(outs, count)
    }

    fun ended(live: Pair<List<LiveOut>, LiveSummary>?, count: Int, durationMs: Int) {
        val (outs, summary) = live ?: (emptyList<LiveOut>() to LiveSummary(emptyList(), null, null, null, null, null, "Set done"))
        session.ended(outs, summary, count, durationMs)
    }

    /**
     * Analysis thread, every frame before it is closed: a picture now and then, if someone watches. [rotation]:
     * clockwise degrees that make the buffer upright; [aspect]: the upright picture's width ÷ height.
     */
    fun frame(image: ImageProxy, t: Double, rotation: Int, aspect: Float, tiles: DoubleArray?, weightBox: DoubleArray?) {
        val p = publisher ?: return
        val c = crop?.takeIf { it.aspect == aspect.toDouble() } ?: LiveCrop(aspect.toDouble()).also { crop = it }
        val weight = weightBox?.let {
            LiveCrop.toUpright(rotation, 0.5 * (it[0] + it[2]) / WeightTuning.FLOW_W, 0.5 * (it[1] + it[3]) / WeightTuning.FLOW_H)
        }?.let { doubleArrayOf(it.first, it.second) }
        val counting = session.counting
        val followed = c.update(t, LiveCrop.group(tiles, weightBox, rotation), weight, counting)
        // Before the set (ready, countdown) the TV shows the whole view, so the camera can be aimed from the couch.
        val cut = if (counting) followed else c.whole()
        if (t - lastPictureAt < PICTURE_EVERY_SEC || p.viewers <= 0) return
        if (!p.wantsPicture) {
            // Counted once per picture that should have gone, not once per frame.
            if (t - lastHeldAt >= PICTURE_EVERY_SEC) { held++; lastHeldAt = t }
            return
        }
        if (!picture.free) return
        // On the picture clock rather than at t: frames come every 33 ms, so this alternates between every 2nd and
        // 3rd frame when frames come late, and averages 15 a second.
        if (picture.offer(image, t, rotation, cut, weight, frameAge(image), locked)) lastPictureAt = maxOf(lastPictureAt + PICTURE_EVERY_SEC, t - PICTURE_EVERY_SEC)
    }

    /** How long ago the camera took [image] (ns), or 0 when its clock cannot be told. */
    private fun frameAge(image: ImageProxy): Long {
        val ts = image.imageInfo.timestamp
        val boot = SystemClock.elapsedRealtimeNanos() - ts
        val mono = System.nanoTime() - ts
        // CameraX stamps frames with one of the two clocks, depending on the phone.
        return when {
            boot in 0..AGE_LIMIT_NS -> boot
            mono in 0..AGE_LIMIT_NS -> mono
            else -> 0
        }
    }

    /**
     * Every few seconds while pictures go: how quick they were (camera frame → handed to the socket, and from there
     * to the server's `got`), for the log; and the network's limit on the picture size follows it, smaller while it
     * lags (the server's `pic` is the other limit; the smaller wins, see [PictureSize]).
     */
    private fun report() {
        val p = publisher ?: return
        val s = picture.stats()
        val wasHeld = held.also { held = 0 }
        val now = SystemClock.elapsedRealtime()
        val sec = (now - reportedAt).coerceAtLeast(1) / 1000.0
        reportedAt = now
        if (s.sent == 0 && s.refused == 0 && wasHeld == 0) return
        // The network's limit on the picture size follows what got out ([PictureSize.sent]).
        val size = picture.size
        size.sent(s.sent / sec, wasHeld + s.refused)
        val line = "pictures %.1f/s sent (%d held back by the network, %d refused), %d KB, %d×%d q%d (limit %d, server %s, network %d), copy %.1f ms, JPEG %.1f ms, camera→socket %.0f ms (max %.0f), socket→got %d ms, %s".format(
            s.sent / sec, wasHeld, s.refused, s.bytes / 1024, s.w, s.h, s.quality, s.limit, size.server ?: "-", size.network,
            s.copyMs, s.makeMs, s.wholeMs, s.wholeMaxMs, p.gotMs,
            if (p.pictureWay == FitboardLive.PictureWay.Separate) "own connection" else "on the main connection (Fitboard 1.0)",
        )
        Log.i(TAG, line)
        // Every few of these also to the person's Fitboard, next to the TV's own lines: the delay of the picture is
        // the phone's part (camera to socket, socket to server) plus the TV's, and only together do they say where
        // a second went (3 Dec 2026: "a 1 second delay", and nothing on record of the phone's share).
        if (++reports % REPORT_HOME_EVERY == 0) home(line)
    }

    private var reports = 0
    private val version: String by lazy { runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?" }
    private val poster by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "grippy-tv-log").apply { isDaemon = true } } }

    /** One line into the Fitboard's log (`POST /api/log`), off every other thread; lost without a word when it fails. */
    private fun home(line: String) {
        val (url, key) = link ?: return
        runCatching {
            poster.execute {
                runCatching {
                    val body = buildJsonObject {
                        put("key", key); put("message", "phone, ${if (session.counting) "counting" else "aiming"}: $line"); put("ua", "Grippy $version")
                    }.toString().toRequestBody("application/json".toMediaType())
                    FitboardLive.shared.newCall(Request.Builder().url(url.trimEnd('/') + "/api/log").post(body).build()).execute().close()
                }
            }
        }
    }

    /** The camera is closing: "bye", and everything stops. */
    fun close() {
        listening?.gone = true
        runCatching { session.close() }
        publisher?.close(bye = false)   // the session said bye already
        publisher = null
        ticker.shutdown()
        runCatching { poster.shutdown() }
        picture.close()
    }

    companion object {
        private const val TAG = "GrippyTv"
        /**
         * At most 15 pictures a second (fewer when the network or the phone cannot keep up): every second camera
         * frame. The TV took 9 to 10 a second of 480 × 640 without trouble (3 Dec 2026), all the phone sent.
         */
        const val PICTURE_EVERY_SEC = 1.0 / 15
        private const val REPORT_MS = 5_000L
        /** Every this many reports (20 s) one goes to the Fitboard's log, which keeps only its last few hundred lines. */
        private const val REPORT_HOME_EVERY = 4
        private const val AGE_LIMIT_NS = 2_000_000_000L
    }
}
