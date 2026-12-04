// SPDX-License-Identifier: MPL-2.0
// Grippy: the camera phone's screen — it finds the weight, follows it and counts. Not part of upstream.

package app.grippy.camera

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.grippy.measure.Hand
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import run.nuri.getagrip.R
import run.nuri.getagrip.ui.theme.GetAGripTheme
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** What the camera screen shows. Written on the main thread only. */
class CameraUi {
    var state by mutableStateOf(CamState.Starting)
    var tracking by mutableStateOf(Tracking.None)
    var count by mutableIntStateOf(0)
    /** The followed hand, already mirrored for the screen when the front camera is used. */
    var hand by mutableStateOf<FloatArray?>(null)
    /** The weight's box (left, top, right, bottom, fractions of the picture as shown), while it is followed. */
    var weight by mutableStateOf<FloatArray?>(null)
    /** The weight is in the picture. */
    var seen by mutableStateOf(false)
    /** What the person has to do so the weight can be seen, or "". */
    var hint by mutableStateOf("")
    var aspect by mutableFloatStateOf(0.75f)
    var fps by mutableIntStateOf(0)
    /** How many frames a second the hand model gets through. */
    var handFps by mutableIntStateOf(0)
    var exercise by mutableStateOf("")
    var side by mutableStateOf<Hand?>(null)
    var elapsed by mutableDoubleStateOf(0.0)
    var signal by mutableIntStateOf(0)
    var front by mutableStateOf(true)
    var problem by mutableStateOf("")
    /** The last finished set, shown until the next one starts. */
    var last by mutableStateOf<CamEvent.Summary?>(null)
    var byLink by mutableStateOf(false)
    /** Whether the TV is being reached, one short line ("" without a TV link). */
    var tv by mutableStateOf("")
}

class CameraActivity : ComponentActivity() {
    private val ui = CameraUi()
    /** Counting and the picture: every camera frame, in order. */
    private lateinit var analysisExecutor: ExecutorService
    /** The hand model, slower than the camera: it takes the newest frame whenever it is free. Its own thread. */
    private lateinit var handExecutor: ExecutorService
    private val handBusy = AtomicBoolean(false)
    @Volatile private var tracker: HandTracker? = null
    private var session: RepSession? = null
    /** The set live on the person's TV (Fitboard), when the main phone sent a link and it is allowed. */
    private lateinit var tv: TvStream
    /** Screen rotation in degrees, for turning the picture upright by gravity ([Upright.rotation]). */
    @Volatile private var displayDegrees = 0
    private var trace: SetTrace? = null
    /** A few full-size pictures of each kept set, sent after it with its trace to the person's Fitboard ([TraceUpload]). */
    private lateinit var stills: Stills
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var preview: Preview? = null
    private var previewView: PreviewView? = null
    private var tones: ToneGenerator? = null
    private val startNanos = System.nanoTime()
    private var lastFrameSentAt = 0.0
    private var lastViewSentAt = 0.0
    private var lastWeightSentAt = 0.0
    private var sentSeen = false
    private var sentLocked = false
    private var lastHandAt = 0.0
    /** The camera buffer's x axis runs along the phone's long side (true for nearly every phone's cameras). */
    @Volatile private var bufferXAlongDeviceY = true
    /** Gravity as the phone feels it (x across the screen, y along it, z out of it); zeros until known. */
    @Volatile private var gravityX = 0f
    @Volatile private var gravityY = 0f
    @Volatile private var gravityZ = 0f
    private val gravity = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            gravityX = event.values[0]; gravityY = event.values[1]; gravityZ = event.values[2]
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    private var lastStatusAt = 0.0
    private var frames = 0
    private var handFrames = 0
    private var fpsFrom = 0.0
    private var aloneSince = 0L
    private var countingFrom = 0.0
    /** End was asked for and the tally is being made. Main thread. */
    private var ending = false

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) bind() else ui.problem = "Grippy needs the camera to count reps. Allow it in Settings."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // On top of the lock screen, with the screen lit, without unlocking the phone.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        analysisExecutor = Executors.newSingleThreadExecutor()
        handExecutor = Executors.newSingleThreadExecutor()
        tones = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull()
        tv = TvStream(this) { line -> runOnUiThread { ui.tv = line } }
        stills = Stills(this)
        // Sets that could not be sent after they ended (no network then) go now.
        TraceUpload.kick(this)
        ui.byLink = intent.getBooleanExtra(BY_LINK, false)
        ui.front = CameraRole.frontCamera(this)
        CamHub.screenOpen.value = true
        // This phone is rarely opened as an app, so it would never see that there is an update: look now, and
        // the camera screen says when there is one.
        runCatching { app.grippy.update.UpdateManager.check(this) }
        getSystemService(NotificationManager::class.java)?.cancel(CameraLinkService.WAKE_ID)
        publish(CamState.Starting)
        tv.start(ui.exercise)
        // Which way is down decides which way "up and down" runs in the camera's picture.
        runCatching {
            val sensors = getSystemService(SensorManager::class.java)
            val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (sensor != null) sensors?.registerListener(gravity, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }

        setContent {
            GetAGripTheme {
                CameraScreen(
                    ui = ui,
                    onPreview = { view -> previewView = view; start() },
                    onStart = { begin(ui.side ?: Hand.Left) },
                    onStop = { end() },
                    onFlip = { flip() },
                    onClose = { finish() },
                )
            }
        }

        lifecycleScope.launch { CamHub.commands.receiveAsFlow().collect { handle(it) } }
        lifecycleScope.launch {
            // Opened by the main phone and then left alone: close again rather than hold the camera open.
            while (true) {
                delay(2_000)
                val alone = CamHub.listeners.value == 0 && ui.byLink && ui.state != CamState.Counting
                if (!alone) aloneSince = 0L else if (aloneSince == 0L) aloneSince = SystemClock.elapsedRealtime()
                if (aloneSince != 0L && SystemClock.elapsedRealtime() - aloneSince > ALONE_CLOSE_MS) finish()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(BY_LINK, false)) ui.byLink = true
        getSystemService(NotificationManager::class.java)?.cancel(CameraLinkService.WAKE_ID)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The activity is not recreated on rotation, so the camera has to be told which way is up.
        display?.rotation?.let { rotation ->
            analysis?.targetRotation = rotation
            preview?.targetRotation = rotation
            displayDegrees = rotation * 90
        }
    }

    override fun onDestroy() {
        CamHub.screenOpen.value = false
        runCatching { tv.close() }
        runCatching { getSystemService(SensorManager::class.java)?.unregisterListener(gravity) }
        runCatching { provider?.unbindAll() }
        val executor = analysisExecutor
        executor.execute {
            trace?.discard(); trace = null
            stills.close()
        }
        executor.shutdown()
        handExecutor.execute { tracker?.close(); tracker = null }
        handExecutor.shutdown()
        tones?.release()
        CamHub.status.value = CamEvent.Status(CamState.Idle, Tracking.None, 0, 0)
        CamHub.events.tryEmit(CamHub.status.value)
        super.onDestroy()
    }

    private fun start() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else askCamera.launch(Manifest.permission.CAMERA)
    }

    private fun bind() {
        val view = previewView ?: return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val cameras = runCatching { future.get() }.getOrElse { fail("The camera would not open."); return@addListener }
            provider = cameras
            handExecutor.execute {
                if (tracker == null) {
                    tracker = runCatching { HandTracker(this) }
                        .onFailure { Log.e(TAG, "hand model failed to load", it) }.getOrNull()
                }
            }
            val fourByThree = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            val selector = if (ui.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val chosen = if (runCatching { cameras.hasCamera(selector) }.getOrDefault(false)) selector else CameraSelector.DEFAULT_BACK_CAMERA
            // Quick reps need every frame the camera can give: ask for a steady 30 a second (in dim light
            // Android would otherwise drop to 15 or fewer to expose longer).
            val rate = runCatching {
                val ranges = cameras.getCameraInfo(chosen).supportedFrameRateRanges.filter { it.upper == 30 }
                ranges.maxByOrNull { it.lower }
            }.getOrNull()
            val show = Preview.Builder().setResolutionSelector(fourByThree.build())
                .apply { if (rate != null) setTargetFrameRate(Range(rate.lower, rate.upper)) }
                .build().also { it.setSurfaceProvider(view.surfaceProvider) }
            // 1280×960: the plates are followed at this resolution (a rep may be 10–20 of its pixels), and the TV's
            // zoomed picture is cut from it. The small pictures are made from every second pixel ([shrink]).
            val size = Size(1280, 960)
            val look = ImageAnalysis.Builder()
                .setResolutionSelector(
                    fourByThree.setResolutionStrategy(
                        ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            look.setAnalyzer(analysisExecutor, ::analyze)
            var used = show
            val bound = runCatching {
                cameras.unbindAll()
                cameras.bindToLifecycle(this, chosen, show, look)
            }.recoverCatching { first ->
                // Some cameras refuse the frame rate: open without asking for one.
                if (rate == null) throw first
                Log.w(TAG, "bind at $rate fps failed, retrying without", first)
                used = Preview.Builder().setResolutionSelector(fourByThree.build()).build().also { it.setSurfaceProvider(view.surfaceProvider) }
                cameras.unbindAll()
                cameras.bindToLifecycle(this, chosen, used, look)
            }
            if (bound.isFailure) { Log.e(TAG, "bind failed", bound.exceptionOrNull()); fail("The camera would not open."); return@addListener }
            preview = used
            analysis = look
            displayDegrees = (display?.rotation ?: 0) * 90
            bufferXAlongDeviceY = runCatching { cameras.getCameraInfo(chosen).getSensorRotationDegrees(Surface.ROTATION_0) % 180 != 0 }.getOrDefault(true)
            ui.problem = ""
            if (ui.state == CamState.Starting || ui.state == CamState.Failed) publish(CamState.Framing)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun fail(message: String) {
        ui.problem = message
        publish(CamState.Failed, message)
    }

    private fun flip() {
        if (ui.state == CamState.Counting) return
        ui.front = !ui.front
        CameraRole.setFrontCamera(this, ui.front)
        bind()
    }

    private fun handle(command: CamCommand) {
        when (command) {
            is CamCommand.Wake -> {
                ui.byLink = true
                ui.exercise = command.exercise
                ui.last = null
                tv.start(command.exercise)
                // Which camera is this phone's own choice (Settings → Camera phone, or the switch button):
                // the main phone's copy of that setting is ignored.
                publish(if (ui.state == CamState.Counting) CamState.Counting else if (provider == null) CamState.Starting else CamState.Framing)
            }
            is CamCommand.Begin -> begin(command.hand)
            CamCommand.End -> end()
            CamCommand.Sleep -> {
                // The main phone is done: close the camera and switch the screen off (if allowed to).
                finish()
                ScreenOff.soon(this)
            }
            CamCommand.Hello -> publish(ui.state)
            is CamCommand.Tv -> {
                CameraRole.setTvLink(this, command.url, command.key)
                tv.linkChanged()
            }
            is CamCommand.Info -> tv.plan(command)
            is CamCommand.Pick -> session?.pick(command.u.toDouble(), command.v.toDouble())
            is CamCommand.Lock -> session?.lock(command.on)
        }
    }

    private fun begin(hand: Hand) {
        if (ui.state != CamState.Framing && ui.state != CamState.Counting) return
        ending = false
        ui.side = hand
        ui.count = 0
        ui.elapsed = 0.0
        ui.last = null
        val now = seconds()
        countingFrom = now
        val exercise = ui.exercise
        val front = ui.front
        analysisExecutor.execute {
            val upDownIsX = verticalIsX()
            session?.begin(now)
            // Here, after the counter started again, so no count of the set before reaches the new one on the TV.
            tv.counting(exercise)
            trace?.discard()
            trace = if (CameraRole.keepTraces(this)) {
                SetTrace.open(this, exercise, hand, front, ui.aspect, upDownIsX, "[$gravityX,$gravityY,$gravityZ]", lastRotation)
            } else null
        }
        tones?.startTone(ToneGenerator.TONE_CDMA_HIGH_L, 250)
        publish(CamState.Counting)
    }

    private fun end() {
        if (ui.state != CamState.Counting) {
            // Asked again (the first answer got lost on the way): the same tally once more.
            ui.last?.let { CamHub.events.tryEmit(it) }
            return
        }
        // Already ending: the tally is on its way.
        if (ending) return
        ending = true
        analysisExecutor.execute {
            val summary = session?.end() ?: return@execute
            trace?.finish(summary, session?.liveEnd?.second, session?.facts() ?: ""); trace = null
            stills.finish()
            CamHub.events.tryEmit(summary)
            tv.ended(session?.liveEnd, summary.reps.size, summary.durationMs)
            runOnUiThread {
                ui.last = summary
                ui.count = summary.reps.size
                tones?.startTone(ToneGenerator.TONE_PROP_PROMPT, 300)
                publish(CamState.Framing)
            }
        }
    }

    private fun publish(state: CamState, note: String = "") {
        ui.state = state
        val status = CamEvent.Status(state, ui.tracking, ui.fps, 0, note = note)
        CamHub.status.value = status
        CamHub.events.tryEmit(status)
    }

    private fun seconds(): Double = (System.nanoTime() - startNanos) / 1e9

    @Volatile private var lastRotation = 90

    /** Clockwise degrees that make the camera buffer upright by gravity (see [Upright.rotation]). */
    private fun uprightRotation(cameraRotation: Int): Int =
        Upright.rotation(cameraRotation, displayDegrees, ui.front, gravityX, gravityY, gravityZ)

    /**
     * Whether the camera buffer's x axis is the real up-and-down. From gravity when the phone stands on a
     * side (whichever way the screen is locked); from the screen's rotation when it lies flat or gravity is
     * not known.
     */
    private fun verticalIsX(): Boolean {
        val gx = kotlin.math.abs(gravityX); val gy = kotlin.math.abs(gravityY); val gz = kotlin.math.abs(gravityZ)
        if (maxOf(gx, gy) < 3f || gz > 2f * maxOf(gx, gy)) return lastRotation % 180 != 0
        val deviceYIsVertical = gy >= gx
        return deviceYIsVertical == bufferXAlongDeviceY
    }

    /**
     * Runs on the analysis thread for every camera frame (a frame that arrives while this is busy is
     * skipped). The picture is counted straight away; the hand model gets the frame only when it is free
     * and answers later on this same thread ([found]), so the camera's speed is not tied to the model's.
     */
    private fun analyze(image: ImageProxy) {
        val t = seconds()
        val rotation = image.imageInfo.rotationDegrees
        val upright = if (rotation % 180 == 0) image.width.toFloat() / image.height else image.height.toFloat() / image.width
        lastRotation = rotation
        val turn = uprightRotation(rotation)
        val luma = runCatching { shrink(image) }.onFailure { Log.w(TAG, "shrink failed", it) }.getOrNull()
        val flow = if (luma != null) flowGrid() else null
        // The hand model is only a ruler for centimetres now, and its picture is a copy of the whole 1280×960
        // frame made on this thread: once a second is plenty, and leaves the thread to the plates.
        if (tracker != null && t - lastHandAt >= HAND_EVERY_SEC && handBusy.compareAndSet(false, true)) {
            lastHandAt = t
            val bitmap = runCatching { handPicture(image) }.getOrNull()
            val sent = bitmap != null && runCatching {
                handExecutor.execute {
                    val hands = runCatching { tracker?.find(bitmap, rotation, (t * 1000).toLong()) }.getOrNull() ?: emptyList()
                    bitmap.recycle()
                    handBusy.set(false)
                    runCatching { analysisExecutor.execute { found(t, hands, upright) } }
                }
            }.isSuccess
            if (!sent) { bitmap?.recycle(); handBusy.set(false) }
        }
        val reps = session ?: RepSession(upright).also { session = it }
        // The plates are found and followed in this frame while it is still open, at the camera's own resolution:
        // only a small window around each is read ([PlateTracker]), and the small picture made by [shrink].
        val out = if (luma == null) null else runCatching {
            val plane = image.planes[0]
            val grey = BufferGrey(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride, turn)
            val small = BufferGrey.upright(searchGrid(), SEARCH_W, SEARCH_H, turn)
            val sw = if (turn % 180 == 0) SEARCH_W else SEARCH_H
            val sh = if (turn % 180 == 0) SEARCH_H else SEARCH_W
            reps.picture(t, grey, small, sw, sh, image.width.toDouble() / SEARCH_W, turn).also { o ->
                if (reps.counting) trace?.plate(t - countingFrom, o.seen, reps.plates, reps.view, grey.width, grey.height, reps.hand, reps.framed)
            }
        }.onFailure { Log.w(TAG, "following failed", it) }.getOrNull()
        // The TV's picture is cut from this frame now (it is copied out; the rest happens on its own thread),
        // framed by the hand and the weight ([RepSession.frameBox]: from under the plates to above the hand).
        runCatching { tv.frame(image, t, turn, upright, reps.frameBox(), reps.weightBox()) }
        // A full-size still now and then while counting (a copy here; the JPEG is made on its own thread).
        if (reps.counting && out != null) trace?.let { kept -> runCatching { stills.frame(kept, image, t - countingFrom, turn, out) } }
        image.close()
        if (out == null) return
        if (reps.counting) {
            if (flow != null) trace?.flow(t - countingFrom, flow)
            reps.view?.reps?.forEachIndexed { i, r -> trace?.rep(t - countingFrom, out.count - reps.view!!.reps.size + 1 + i, r, countingFrom) }
            trace?.heights(out.live)
        }
        // The count shown here is the TV's count (the measured reps only add detail to it).
        tv.live(out.live, if (reps.counting) out.count else null)
        frames++
        show(out, upright)
        if (flow != null && t - lastViewSentAt >= VIEW_EVERY_SEC && CamHub.listeners.value > 0) {
            lastViewSentAt = t
            val tiles = weightTiles(reps.weightBox())
            // Upright as the plates are followed (by gravity, [turn]), not as the screen is locked: with the phone lying
            // on its side the main phone showed this picture on its side too, and a tap on it ([CamCommand.Pick])
            // landed a quarter turn away from what was meant.
            CamHub.events.tryEmit(CamEvent.View(((turn % 360 + 360) % 360) / 90, ui.front, flow, tiles))
        }
    }

    /** The hand model's answer for the frame taken at [t]. Analysis thread. */
    private fun found(t: Double, hands: List<SeenHand>, upright: Float) {
        val reps = session ?: return
        val out = reps.hands(t, hands)
        if (reps.counting && t >= countingFrom) trace?.hands(t - countingFrom, hands)
        tv.live(out.live, if (reps.counting) out.count else null)
        handFrames++
        show(out, upright)
    }

    private var lastSeen = false
    private var lastHint: String? = null
    private var lastFps = 0

    /** Sends what changed to the main phone and the screen. Analysis thread. */
    private fun show(out: RepSession.Output, upright: Float) {
        val now = seconds()
        if (now - fpsFrom >= 1.0) {
            val fps = Math.round(frames / (now - fpsFrom)).toInt()
            val handFps = Math.round(handFrames / (now - fpsFrom)).toInt()
            frames = 0; handFrames = 0; fpsFrom = now
            runOnUiThread { ui.fps = fps; ui.handFps = handFps }
            tv.status(out.tracking, fps, out.seen, out.hint)
            lastFps = fps
        } else if (out.seen != lastSeen || out.hint != lastHint) {
            // Aiming: "weight found" or the hint reaches the TV at once, not with the next second.
            tv.status(out.tracking, lastFps, out.seen, out.hint)
        }
        lastSeen = out.seen; lastHint = out.hint
        // For the main phone's lock button: whether the weight is seen, locked, and where (at once when that changes).
        if ((now - lastWeightSentAt >= WEIGHT_EVERY_SEC || out.seen != sentSeen || out.locked != sentLocked) && CamHub.listeners.value > 0) {
            lastWeightSentAt = now; sentSeen = out.seen; sentLocked = out.locked
            CamHub.events.tryEmit(CamEvent.Weight(out.seen, out.locked, out.weight?.let { b -> FloatArray(4) { b[it].toFloat() } }))
        }
        tv.locked = out.locked
        val front = ui.front
        val box = out.weight?.let { b -> if (front) floatArrayOf(1f - b[2].toFloat(), b[1].toFloat(), 1f - b[0].toFloat(), b[3].toFloat()) else FloatArray(4) { b[it].toFloat() } }
        val shown = out.hand?.points?.let { p -> if (front) FloatArray(p.size) { i -> if (i % 2 == 0) 1f - p[i] else p[i] } else p }
        val counting = session?.counting == true
        out.newReps.forEachIndexed { i, mark ->
            CamHub.events.tryEmit(CamEvent.Rep(out.count - (out.newReps.size - 1 - i), mark))
        }
        if (now - lastFrameSentAt >= FRAME_EVERY_SEC) {
            lastFrameSentAt = now
            CamHub.events.tryEmit(
                CamEvent.Frame(
                    tMs = if (counting) ((now - countingFrom) * 1000).toInt() else 0,
                    count = out.count, signal = out.signal, tracking = out.tracking,
                    aspect = (upright * 100).toInt(),
                    points = shown?.let { CamCodec.packHand(it) } ?: ByteArray(0),
                ),
            )
        }
        runOnUiThread {
            ui.hand = shown
            ui.weight = box
            ui.seen = out.seen
            ui.hint = out.hint ?: ""
            ui.aspect = upright
            ui.tracking = out.tracking
            ui.signal = out.signal
            if (counting) {
                if (out.newReps.isNotEmpty()) tones?.startTone(ToneGenerator.TONE_PROP_BEEP, 60)
                ui.count = out.count
                ui.elapsed = now - countingFrom
            }
            if (now - lastStatusAt >= STATUS_EVERY_SEC) {
                lastStatusAt = now
                val status = CamEvent.Status(ui.state, ui.tracking, ui.fps, 0)
                CamHub.status.value = status
                CamHub.events.tryEmit(status)
            }
        }
    }

    private val sums = IntArray(RepFeatures.GRID_DIM)
    private val counts = IntArray(RepFeatures.GRID_DIM)
    private val flowSums = IntArray(WeightTuning.FLOW_DIM)
    private val flowCounts = IntArray(WeightTuning.FLOW_DIM)
    private val searchSums = IntArray(SEARCH_W * SEARCH_H)
    private val searchCounts = IntArray(SEARCH_W * SEARCH_H)
    private var row = ByteArray(0)

    /** The frame [shrink] just read as [SEARCH_W]×[SEARCH_H] block means of [Blackness] (0…255), buffer orientation: for finding the plates. */
    private fun searchGrid(): FloatArray =
        FloatArray(SEARCH_W * SEARCH_H) { i -> if (searchCounts[i] == 0) 0f else searchSums[i] / (searchCounts[i] * 256f) }

    /** Which of the 64×48 picture's tiles the weight's box covers (255) — what the main phone's preview marks. */
    private fun weightTiles(box: DoubleArray?): ByteArray {
        if (box == null) return ByteArray(0)
        return ByteArray(WeightTuning.TILES) { k ->
            val x0 = (k % WeightTuning.TILES_X) * WeightTuning.TILE_STEP.toDouble()
            val y0 = (k / WeightTuning.TILES_X) * WeightTuning.TILE_STEP.toDouble()
            val over = x0 < box[2] && x0 + WeightTuning.TILE > box[0] && y0 < box[3] && y0 + WeightTuning.TILE > box[1]
            if (over) -1 else 0
        }
    }

    /** The frame [shrink] just read, at [WeightTuning.FLOW_W]×[WeightTuning.FLOW_H]: for following the weight. */
    private fun flowGrid(): ByteArray =
        ByteArray(WeightTuning.FLOW_DIM) { i -> if (flowCounts[i] == 0) 0 else (flowSums[i] / (flowCounts[i] * 256)).toByte() }

    /**
     * The frame for the hand model. When the camera looks at more pixels for the TV, half of them each way: the
     * model looks at a small picture anyway, and a smaller copy is quicker to make and to let go of.
     */
    private fun handPicture(image: ImageProxy): android.graphics.Bitmap {
        val full = image.toBitmap()
        if (image.width <= 800) return full
        return android.graphics.Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true).also { if (it !== full) full.recycle() }
    }

    /**
     * The frame as [RepFeatures.GRID_W]×[RepFeatures.GRID_H] brightness values, each the average of every
     * pixel in its block (like the counting lab's area shrink). Sampling a few pixels per block instead
     * turns a small movement into flicker and keeps all of the sensor's noise. When the camera looks at more
     * than 640×480 (for the TV's picture), every second pixel each way: as many per block as at 640×480.
     */
    private fun shrink(image: ImageProxy): ByteArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val w = image.width
        val h = image.height
        val stride = plane.rowStride
        val step = plane.pixelStride
        val gw = RepFeatures.GRID_W
        val gh = RepFeatures.GRID_H
        if (row.size < w * step) row = ByteArray(w * step)
        sums.fill(0); counts.fill(0); flowSums.fill(0); flowCounts.fill(0); searchSums.fill(0); searchCounts.fill(0)
        val fw = WeightTuning.FLOW_W
        val fh = WeightTuning.FLOW_H
        val column = IntArray(w) { x -> x * gw / w }
        val flowColumn = IntArray(w) { x -> x * fw / w }
        val searchColumn = IntArray(w) { x -> x * SEARCH_W / w }
        val skip = maxOf(1, w / 640)
        for (y in 0 until h step skip) {
            buffer.position(y * stride)
            buffer.get(row, 0, minOf(w * step, buffer.remaining()))
            val base = (y * gh / h) * gw
            val flowBase = (y * fh / h) * fw
            val searchBase = (y * SEARCH_H / h) * SEARCH_W
            var o = 0
            for (x in 0 until w step skip) {
                val r = row[o].toInt() and 0xFF
                val g = row[o + 1].toInt() and 0xFF
                val b = row[o + 2].toInt() and 0xFF
                val grey = r * 77 + g * 150 + b * 29
                val cell = base + column[x]
                sums[cell] += grey
                counts[cell]++
                val flowCell = flowBase + flowColumn[x]
                flowSums[flowCell] += grey
                flowCounts[flowCell]++
                // The plates are looked for in how far from black each pixel is, not in its brightness ([Blackness]).
                val searchCell = searchBase + searchColumn[x]
                searchSums[searchCell] += Blackness.of(r, g, b) shl 8
                searchCounts[searchCell]++
                o += step * skip
            }
        }
        buffer.rewind()
        return ByteArray(RepFeatures.GRID_DIM) { i -> if (counts[i] == 0) 0 else (sums[i] / (counts[i] * 256)).toByte() }
    }

    companion object {
        private const val TAG = "GrippyCamera"
        private const val BY_LINK = "byLink"
        private const val FRAME_EVERY_SEC = 0.1
        private const val STATUS_EVERY_SEC = 2.0
        private const val VIEW_EVERY_SEC = 1.0
        /** The weight's place and lock for the main phone: a few bytes, often enough for its ring to follow. */
        private const val WEIGHT_EVERY_SEC = 0.33
        private const val HAND_EVERY_SEC = 1.0
        private const val ALONE_CLOSE_MS = 90_000L
        /** The small picture the plates are looked for in: 160×120 cells (8×8 pixels of a 1280×960 frame). */
        private const val SEARCH_W = 160
        private const val SEARCH_H = 120

        fun intent(context: Context, byLink: Boolean): Intent =
            Intent(context, CameraActivity::class.java).putExtra(BY_LINK, byLink)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

        /**
         * Opens the camera screen. From the background Android may refuse a plain start, so a
         * full-screen notification goes up as well: on a locked or sleeping phone that opens it.
         */
        fun open(context: Context, byLink: Boolean) {
            runCatching { context.startActivity(intent(context, byLink)) }.onFailure { Log.w(TAG, "start refused", it) }
            if (!byLink) return
            CameraLinkService.channels(context)
            val pending = PendingIntent.getActivity(
                context, 1, intent(context, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, CameraLinkService.WAKE_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Grippy camera")
                .setContentText("Your main phone wants to count reps. Tap to open the camera.")
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setFullScreenIntent(pending, true)
                .setContentIntent(pending)
                .setAutoCancel(true).setTimeoutAfter(20_000)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java)?.notify(CameraLinkService.WAKE_ID, notification) }
        }
    }
}
