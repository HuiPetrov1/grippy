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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Ties the camera screen to the person's Fitboard: the set's phases and measurements ([LiveSession]) go over one
 * WebSocket ([FitboardLive]), and while a TV watches, ~14 pictures a second ([LivePicture]) cut around the arm and
 * the weight ([LiveCrop]). Runs only with a TV link from the main phone and the switch on (Settings → Camera
 * phone). Safe from the main thread and the analysis thread; nothing here waits on the network.
 */
class TvStream(context: Context) {
    private val app = context.applicationContext
    @Volatile private var publisher: FitboardLive? = null
    private var link: Pair<String, String>? = null
    private val session = LiveSession(object : LiveSink {
        override fun text(json: String, droppable: Boolean) { publisher?.text(json, droppable) }
    }) { SystemClock.elapsedRealtime() }
    private val ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "grippy-tv-tick").apply { isDaemon = true } }
    private val picture = LivePicture { jpeg -> publisher?.picture(jpeg) }
    @Volatile private var crop: LiveCrop? = null
    private var lastPictureAt = 0.0

    /** Whether the camera should look at more pixels for the TV's picture: a link is there and the switch is on. */
    val wanted: Boolean get() = CameraRole.tvLive(app) && CameraRole.tvLink(app) != null

    init {
        ticker.scheduleWithFixedDelay({ runCatching { session.tick() } }, 200, 200, TimeUnit.MILLISECONDS)
    }

    /** The camera opened (main thread). */
    fun start(exercise: String) {
        connect()
        session.opened(exercise)
    }

    /** A new link from the main phone (it has been saved already). */
    fun linkChanged() = connect()

    private fun connect() {
        val now = if (CameraRole.tvLive(app)) CameraRole.tvLink(app) else null
        if (now == link && (publisher != null || now == null)) return
        publisher?.close(bye = true)
        publisher = null
        link = now
        if (now == null) return
        publisher = runCatching {
            FitboardLive(now.first, now.second, object : FitboardLive.Listener {
                override fun connected() = session.reconnected()
                override fun viewers(n: Int) { session.viewers = n }
            })
        }.onFailure { Log.w(TAG, "no live link", it) }.getOrNull()
    }

    fun plan(info: CamCommand.Info) =
        session.plan(info.exercise, info.kg, info.hand?.key, info.index, info.of, info.countdownMs)

    fun counting(exercise: String) = session.counting(exercise)

    fun status(tracking: Tracking, fps: Int) = session.status(tracking.name.lowercase(), fps)

    /** Analysis thread: the set's measurements. */
    fun live(outs: List<LiveOut>) { if (outs.isNotEmpty()) session.live(outs) }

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
        val cut = c.update(t, LiveCrop.group(tiles, weightBox, rotation), weight, session.counting)
        if (t - lastPictureAt < PICTURE_EVERY_SEC || !p.wantsPicture || !picture.free) return
        if (picture.offer(image, t, rotation, cut, weight)) lastPictureAt = t
    }

    /** The camera is closing: "bye", and everything stops. */
    fun close() {
        runCatching { session.close() }
        publisher?.close(bye = false)   // the session said bye already
        publisher = null
        ticker.shutdown()
        picture.close()
    }

    companion object {
        private const val TAG = "GrippyTv"
        /** About 14 pictures a second. */
        const val PICTURE_EVERY_SEC = 1.0 / 14
    }
}
