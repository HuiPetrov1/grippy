// SPDX-License-Identifier: MPL-2.0
// Grippy, camera phone: after each set, what the camera measured (the set's trace) and its few stills ([Stills]) are
// sent in the background to the person's own Fitboard, so the counting can be tuned on real sets. Only with "keep
// what the camera measured" on. Not part of upstream.

package app.grippy.camera

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPOutputStream

/**
 * The outbox: one folder per finished set (`trace-outbox/<stamp>/`, named like the trace), holding the trace's two
 * files gzipped (made when the set ends: the phone's own copy in `traces/` stays as it is), the stills and
 * `set.json`. A set is sent once, file by file in parts of [PART_BYTES] (the Fitboard keeps each part as one database
 * row), then marked complete; a file already sent is not sent again after an interruption. Sent sets leave the outbox.
 *
 * When: on its own low-priority thread, after a set ends, when the camera screen opens and when the app starts; never
 * while a set is being counted (it stops between two parts when one begins, and goes on after it). Without a network
 * or a Fitboard that answers it tries again after 1, 2, 5, 10, 20 and then every 30 minutes while the app runs, and
 * at the next camera open, set end or app start. Without a TV link from the main phone the sets wait (at most
 * [WAITING] of them, the newest). With the switch off nothing is sent and the outbox is emptied.
 */
object TraceUpload {
    private const val TAG = "GrippyTraceUpload"
    /** 1 MiB: a Fitboard (Cloudflare D1) row holds at most 2,000,000 bytes. */
    const val PART_BYTES = 1 shl 20
    const val WAITING = 10
    /** The set's summary and what each still showed ([Stills]). */
    const val NOTES = "set.json"
    /** Marks a set whose files are all in its folder. */
    const val READY = ".ready"
    /** The files of a set already sent whole, one name a line. */
    const val SENT = ".sent"
    private val RETRY_MS = longArrayOf(60_000, 120_000, 300_000, 600_000, 1_200_000, 1_800_000)
    /** A set began while sending: look again after this long (the set's end sends at once anyway). */
    private const val PAUSED_MS = 120_000L

    /** Where the camera phone keeps its files (the same place as `traces/`). */
    fun base(context: Context): File = context.getExternalFilesDir(null) ?: context.filesDir

    fun outbox(context: Context): File = File(base(context), "trace-outbox")

    private val runner by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "grippy-trace-upload").apply { priority = Thread.MIN_PRIORITY } }
    }
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }
    private val queued = AtomicBoolean(false)
    @Volatile private var retry: ScheduledFuture<*>? = null
    private var failures = 0

    /** Sends whatever waits, soon, on the upload thread. Does nothing on a phone that is not the camera. */
    fun kick(context: Context) {
        if (!CameraRole.isCamera(context)) return
        val app = context.applicationContext
        if (queued.compareAndSet(false, true)) runner.execute { queued.set(false); runCatching { run(app) }.onFailure { Log.w(TAG, "send failed", it) } }
    }

    /**
     * Stills thread, when a set ended: [dir] holds its stills and `set.json`; the trace (`traces/<stamp>.*`) is
     * gzipped in beside them, then it is sent.
     */
    fun ready(context: Context, stamp: String, dir: File) {
        val app = context.applicationContext
        runner.execute {
            runCatching {
                prepare(File(base(app), "traces"), stamp, dir)
                File(dir, READY).createNewFile()
                trim(outbox(app))
                run(app)
            }.onFailure { Log.w(TAG, "could not send $stamp", it) }
        }
    }

    /** The switch went off: nothing waiting is sent. */
    fun forget(context: Context) {
        val app = context.applicationContext
        runner.execute { outbox(app).deleteRecursively() }
    }

    private fun counting() = CamHub.status.value.state == CamState.Counting

    private fun run(app: Context) {
        if (!CameraRole.isCamera(app)) return
        if (!CameraRole.keepTraces(app)) { outbox(app).deleteRecursively(); return }
        val sets = outbox(app).listFiles { f -> f.isDirectory && File(f, READY).exists() }?.sortedBy { it.name }.orEmpty()
        if (sets.isEmpty()) return
        val (url, key) = CameraRole.tvLink(app) ?: return
        val sender = TraceSender(client, url, key)
        for (dir in sets) {
            when (val r = sender.send(dir) { counting() || !CameraRole.keepTraces(app) }) {
                TraceSender.Outcome.Sent -> { dir.deleteRecursively(); failures = 0; Log.i(TAG, "sent ${dir.name}") }
                TraceSender.Outcome.Paused -> { later(app, PAUSED_MS); return }
                is TraceSender.Outcome.Failed -> {
                    Log.w(TAG, "${dir.name}: ${r.why}")
                    if (!r.again) { dir.deleteRecursively(); continue }
                    later(app, RETRY_MS[failures.coerceAtMost(RETRY_MS.lastIndex)])
                    failures++
                    return
                }
            }
        }
    }

    private fun later(app: Context, ms: Long) {
        retry?.cancel(false)
        retry = runner.schedule({ kick(app) }, ms, TimeUnit.MILLISECONDS)
    }

    /**
     * The trace's two files ([traces]`/<stamp>.json` and `.bin`) gzipped into [dir] as `<stamp>.json.gz` and
     * `<stamp>.bin.gz`. A file the phone no longer has is left out.
     */
    fun prepare(traces: File, stamp: String, dir: File) {
        for (ext in listOf("json", "bin")) {
            val src = File(traces, "$stamp.$ext")
            if (!src.exists()) continue
            val tmp = File(dir, ".$stamp.$ext.gz.tmp")
            GZIPOutputStream(tmp.outputStream().buffered(1 shl 16), 1 shl 16).use { out -> src.inputStream().use { it.copyTo(out, 1 shl 16) } }
            tmp.renameTo(File(dir, "$stamp.$ext.gz"))
        }
    }

    /** At most [WAITING] sets wait on the phone: the oldest go first. */
    fun trim(outbox: File) {
        outbox.listFiles { f -> f.isDirectory }?.sortedByDescending { it.name }?.drop(WAITING)?.forEach { it.deleteRecursively() }
    }
}

/**
 * Sends one set's folder to a Fitboard ([base]: its address, [key]: the write key): each file not sent yet in parts
 * (`PUT /api/traces/<set>/<file>?part=N`), then `POST /api/traces/<set>/done` with every file's size and the set's
 * summary from `set.json` (without the per-still notes). Blocking; no Android in it, so it is tested on its own.
 */
class TraceSender(private val client: OkHttpClient, base: String, private val key: String) {
    private val base = base.trimEnd('/')

    sealed interface Outcome {
        data object Sent : Outcome
        /** [stop] said so (a set began): nothing lost, goes on next time. */
        data object Paused : Outcome
        /** [again]: worth trying later (no network, the server busy, the key refused); else never (refused for good). */
        data class Failed(val again: Boolean, val why: String) : Outcome
    }

    fun send(dir: File, stop: () -> Boolean = { false }): Outcome {
        val set = dir.name
        val files = dir.listFiles { f -> f.isFile && !f.name.startsWith(".") && f.length() > 0 }.orEmpty()
            .sortedWith(compareBy({ order(it.name) }, { it.name }))
        if (files.isEmpty()) return Outcome.Failed(false, "nothing to send")
        val sentList = File(dir, TraceUpload.SENT)
        val sent = if (sentList.exists()) sentList.readLines().toMutableSet() else mutableSetOf()
        val buffer = ByteArray(TraceUpload.PART_BYTES)
        for (f in files) {
            if (f.name in sent) continue
            RandomAccessFile(f, "r").use { raf ->
                val parts = ((f.length() + TraceUpload.PART_BYTES - 1) / TraceUpload.PART_BYTES).toInt()
                for (i in 0 until parts) {
                    if (stop()) return Outcome.Paused
                    raf.seek(i.toLong() * TraceUpload.PART_BYTES)
                    val n = minOf(TraceUpload.PART_BYTES.toLong(), f.length() - i.toLong() * TraceUpload.PART_BYTES).toInt()
                    raf.readFully(buffer, 0, n)
                    val request = Request.Builder().url("$base/api/traces/${enc(set)}/${enc(f.name)}?part=$i")
                        .header("Authorization", "Bearer $key")
                        .put(buffer.toRequestBody(OCTET, 0, n)).build()
                    val code = call(request) ?: return Outcome.Failed(true, "no connection")
                    if (code !in 200..299) return failed(code, "${f.name} part $i")
                }
            }
            sentList.appendText(f.name + "\n")
        }
        if (stop()) return Outcome.Paused
        val info = runCatching { Json.parseToJsonElement(File(dir, TraceUpload.NOTES).readText()).jsonObject }.getOrNull()
        val body = buildJsonObject {
            putJsonObject("files") { for (f in files) put(f.name, f.length()) }
            put("info", info?.let { JsonObject(it - "stills") } ?: buildJsonObject { put("set", set) })
        }
        val done = Request.Builder().url("$base/api/traces/${enc(set)}/done").header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody(JSON)).build()
        val code = call(done) ?: return Outcome.Failed(true, "no connection")
        if (code == 409) {
            // A part went missing on the way (or the Fitboard let an unfinished upload go): all of it again.
            sentList.delete()
            return Outcome.Failed(true, "incomplete on the Fitboard, sending again")
        }
        return if (code in 200..299) Outcome.Sent else failed(code, "done")
    }

    /** The HTTP status, or null when the Fitboard was not reached. */
    private fun call(request: Request): Int? = try {
        client.newCall(request).execute().use { it.code }
    } catch (e: IOException) {
        null
    }

    private fun failed(code: Int, what: String): Outcome.Failed =
        Outcome.Failed(code !in REFUSED_FOR_GOOD, "$what: HTTP $code")

    companion object {
        private val OCTET = "application/octet-stream".toMediaType()
        private val JSON = "application/json".toMediaType()
        /** The Fitboard will never take it (a name it does not allow, a set too large). A 404 is tried again: a Fitboard not yet updated. */
        private val REFUSED_FOR_GOOD = setOf(400, 413)

        /** The trace first, the stills, the notes last. */
        private fun order(name: String) = when {
            name.endsWith(".json.gz") -> 0
            name.endsWith(".bin.gz") -> 1
            name == TraceUpload.NOTES -> 3
            else -> 2
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
