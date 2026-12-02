// SPDX-License-Identifier: MPL-2.0
// Grippy: the camera phone's shared state, and whether this phone IS the camera. Not part of upstream.

package app.grippy.camera

import android.content.Context
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Where the camera phone's two halves meet: the Bluetooth service hears the main phone, the camera
 * screen does the counting. Both live in one process, so this is plain shared memory.
 */
object CamHub {
    /** What the camera is doing right now; the service answers "Hello" with it. */
    val status = MutableStateFlow(CamEvent.Status(CamState.Idle, Tracking.None, 0, 0))

    /** Commands for the camera screen. Buffered, so one that arrives while the screen is still opening waits. */
    val commands = Channel<CamCommand>(32, BufferOverflow.DROP_OLDEST)

    /** Everything the camera screen wants the main phone to know. */
    val events = MutableSharedFlow<CamEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** How many main phones are listening. */
    val listeners = MutableStateFlow(0)

    /** Is the Bluetooth service up and visible to the main phone? */
    val advertising = MutableStateFlow(false)

    /** Why the service could not start, in words for the setup screen. Empty = fine. */
    val problem = MutableStateFlow("")

    /** True while the camera screen is on top. */
    val screenOpen = MutableStateFlow(false)

    fun clearCommands() { while (commands.tryReceive().isSuccess) Unit }
}

/** This phone's part: the main phone (default) or the stationary camera. Remembered across restarts. */
object CameraRole {
    private const val PREFS = "grippy-camera"
    private const val IS_CAMERA = "isCamera"
    private const val FRONT = "frontCamera"
    private const val KEEP_CLIPS = "keepTraces"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isCamera(context: Context): Boolean = prefs(context).getBoolean(IS_CAMERA, false)

    fun setCamera(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(IS_CAMERA, on).apply()
        if (on) CameraLinkService.start(context) else { CameraLinkService.stop(context); ScreenOff.release(context) }
    }

    /** The back camera by default (the better one); the front one lets you read the camera phone's screen. */
    fun frontCamera(context: Context): Boolean = prefs(context).getBoolean(FRONT, false)

    fun setFrontCamera(context: Context, on: Boolean) = prefs(context).edit().putBoolean(FRONT, on).apply()

    /**
     * Keeps what the camera measured for each set so the counting can be tuned: the numbers on this phone
     * ([SetTrace]), and those numbers with a few full-size pictures of each set sent to the person's own Fitboard
     * ([Stills], [TraceUpload]). Off: nothing is kept or sent.
     */
    fun keepTraces(context: Context): Boolean = prefs(context).getBoolean(KEEP_CLIPS, true)

    fun setKeepTraces(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEEP_CLIPS, on).apply()

    /**
     * The person's Fitboard, as the main phone last sent it ([CamCommand.Tv]): address and write key. Null when
     * none arrived (or the main phone has none any more).
     */
    fun tvLink(context: Context): Pair<String, String>? {
        val p = prefs(context)
        val url = p.getString(TV_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        val key = p.getString(TV_KEY, null)?.takeIf { it.isNotBlank() } ?: return null
        return url to key
    }

    fun setTvLink(context: Context, url: String, key: String) {
        val p = prefs(context).edit()
        if (url.isBlank() || key.isBlank()) p.remove(TV_URL).remove(TV_KEY) else p.putString(TV_URL, url).putString(TV_KEY, key)
        p.apply()
    }

    /** Show sets live on the TV (pictures included, only while a TV watches). On unless switched off. */
    fun tvLive(context: Context): Boolean = prefs(context).getBoolean(TV_LIVE, true)

    fun setTvLive(context: Context, on: Boolean) = prefs(context).edit().putBoolean(TV_LIVE, on).apply()

    private const val TV_URL = "tvUrl"
    private const val TV_KEY = "tvKey"
    private const val TV_LIVE = "tvLive"
}
