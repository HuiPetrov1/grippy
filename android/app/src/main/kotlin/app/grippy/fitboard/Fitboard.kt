// SPDX-License-Identifier: MPL-2.0
// Grippy: sends what was measured to the person's Fitboard (their TV dashboard). Not part of upstream.

package app.grippy.fitboard

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import app.grippy.measure.MeasureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId

/**
 * The Fitboard link: its address and write key, pasted once in Settings → TV dashboard. While one is
 * set, every change to the measurements sends the whole list (it is small), so deleted and corrected
 * sets are right on the TV too. A send that fails is tried again a minute later, and at the next start.
 */
object Fitboard {
    private const val TAG = "GrippyFitboard"
    private const val PREFS = "grippy-fitboard"
    private const val SOURCE = "grippy"

    data class Link(val url: String, val key: String)
    data class Status(val sentAt: Long = 0, val sets: Int = 0, val error: String? = null)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()
    private var started = false
    private var store: MeasureStore? = null
    private var appContext: Context? = null

    fun link(context: Context): Link? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val url = p.getString("url", null) ?: return null
        val key = p.getString("key", null) ?: return null
        return Link(url, key)
    }

    /**
     * Reads a link as the Fitboard shows it for phones: `https://…/connect#w=KEY` (also takes `?w=`
     * and `?k=`). Null when it is not one.
     */
    fun parse(text: String): Link? = runCatching {
        val uri = Uri.parse(text.trim())
        if (uri.scheme != "https" && uri.scheme != "http") return null
        val host = uri.host ?: return null
        val fragment = uri.fragment.orEmpty().split("&").associate { it.substringBefore("=") to it.substringAfter("=", "") }
        val key = fragment["w"] ?: uri.getQueryParameter("w") ?: uri.getQueryParameter("k") ?: return null
        if (key.isBlank()) return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        Link("${uri.scheme}://$host$port", key)
    }.getOrNull()

    fun connect(context: Context, link: Link?) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (link == null) p.remove("url").remove("key") else p.putString("url", link.url).putString("key", link.key)
        p.apply()
        _status.value = Status()
        if (link != null) sendSoon()
    }

    /** Called once the measure store exists: watch it, and send whenever it changes. */
    @OptIn(FlowPreview::class)
    @Synchronized
    fun start(context: Context, store: MeasureStore) {
        if (Build.FINGERPRINT == "robolectric") return
        this.store = store
        appContext = context.applicationContext
        if (started) return
        started = true
        store.scope.launch {
            combine(store.measurements, store.exercises) { _, _ -> Unit }.drop(1).debounce(3_000).collect { send() }
        }
        sendSoon()
    }

    private fun sendSoon() {
        val s = store ?: return
        s.scope.launch { delay(4_000); send() }
    }

    private var retrying = false

    private suspend fun send() {
        val context = appContext ?: return
        val s = store ?: return
        val link = link(context) ?: return
        val exercises = s.currentExercises().associate { it.id to it.name }
        val rows = s.allMeasurements()
        val zone = ZoneId.systemDefault()
        val sets = JSONArray()
        for (m in rows) {
            val name = exercises[m.exerciseId] ?: continue
            sets.put(
                JSONObject()
                    .put("id", "grippy:${m.id}")
                    .put("exercise", name)
                    .put("reps", m.reps)
                    .put("kg", if (m.reps > 0) m.loadKg ?: JSONObject.NULL else m.maxKg)
                    .put("side", m.hand)
                    .put("seconds", m.durationSec)
                    .put("at", m.takenAt)
                    .put("day", Instant.ofEpochMilli(m.takenAt).atZone(zone).toLocalDate().toString()),
            )
        }
        val result = withContext(Dispatchers.IO) {
            runCatching { put(link, JSONObject().put("sets", sets).toString()) }
        }
        _status.value = result.fold(
            onSuccess = { Status(System.currentTimeMillis(), sets.length()) },
            onFailure = { Log.w(TAG, "send failed", it); Status(_status.value.sentAt, _status.value.sets, it.message ?: "Could not reach it") },
        )
        if (result.isFailure && !retrying) {
            retrying = true
            s.scope.launch { delay(60_000); retrying = false; send() }
        }
    }

    private fun put(link: Link, body: String) {
        val connection = URL(link.url.trimEnd('/') + "/api/sources/" + SOURCE).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PUT"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("authorization", "Bearer ${link.key}")
            connection.setRequestProperty("content-type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code == 401 || code == 403) error("The key was not accepted")
            if (code !in 200..299) error("The dashboard answered $code")
        } finally {
            connection.disconnect()
        }
    }
}
