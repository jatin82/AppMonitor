package dev.appmonitor

import android.content.Context
import android.os.Build
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ControlState(
    val monitor: Boolean,
    val settings: Boolean,
    val playStore: Boolean,
)

internal object ControlSync {
    private const val BASE_URL = "https://edrive.blackmushroom-4418eafb.southindia.azurecontainerapps.io/public"
    private const val PARENT = "device"
    private const val TIMEOUT_MS = 10_000
    internal const val POLL_INTERVAL_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val localVersion = AtomicLong(0L)
    private val syncedState = MutableStateFlow<ControlState?>(null)
    internal val latest = syncedState.asStateFlow()

    internal fun fileName(model: String = Build.MODEL.orEmpty()): String {
        val safeModel = model.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "unknown" }
        return "am_${safeModel}.json"
    }

    internal fun uploadUrl(): String = "$BASE_URL/upload-content"

    internal fun downloadUrl(fileName: String): String {
        val encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8.name())
        return "$BASE_URL/download/$encoded?parent=$PARENT"
    }

    internal fun buildUploadPayload(fileName: String, state: ControlState): String =
        JSONObject()
            .put("fileName", fileName)
            .put("parent", PARENT)
            .put(
                "content",
                JSONObject()
                    .put("monitor", state.monitor.toString())
                    .put("settings", state.settings.toString())
                    .put("playStore", state.playStore.toString()),
            )
            .toString()

    internal fun parseDownloadedControls(body: String): ControlState? {
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        val content = when (val raw = root.opt("content")) {
            is JSONObject -> raw
            is String -> try {
                JSONObject(raw)
            } catch (_: Exception) {
                return null
            }
            else -> root
        }
        val monitor = parseBooleanField(content, "monitor") ?: return null
        val settings = parseBooleanField(content, "settings") ?: return null
        val playStore = parseBooleanField(content, "playStore") ?: return null
        return ControlState(monitor = monitor, settings = settings, playStore = playStore)
    }

    private fun parseBooleanField(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val value = obj.opt(key)) {
            is Boolean -> value
            is String -> when {
                value.equals("true", ignoreCase = true) -> true
                value.equals("false", ignoreCase = true) -> false
                else -> null
            }
            else -> null
        }
    }

    internal fun pushAsync(context: Context, state: ControlState) {
        val version = localVersion.incrementAndGet()
        syncedState.value = state
        scope.launch {
            mutex.withLock {
                // If a newer local edit already occurred, skip uploading the stale snapshot.
                if (localVersion.get() != version) return@withLock
                pushBlocking(fileName(), state)
            }
        }
    }

    internal suspend fun pullAndApply(context: Context): ControlState? {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val versionBefore = localVersion.get()
                val remote = fetchBlocking(fileName()) ?: return@withLock null
                if (localVersion.get() != versionBefore) return@withLock null
                LocalStore(appContext).applyControls(remote)
                syncedState.value = remote
                remote
            }
        }
    }

    private fun pushBlocking(fileName: String, state: ControlState): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(uploadUrl()).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = buildUploadPayload(fileName, state).toByteArray(StandardCharsets.UTF_8)
            connection.outputStream.use { it.write(payload) }
            val code = connection.responseCode
            if (code !in 200..299) {
                Log.w("AppMonitor", "Control upload failed with HTTP $code for $fileName")
                false
            } else {
                true
            }
        } catch (e: Exception) {
            Log.w("AppMonitor", "Control upload failed for $fileName", e)
            false
        } finally {
            connection?.disconnect()
        }
    }

    private fun fetchBlocking(fileName: String): ControlState? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(downloadUrl(fileName)).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                Log.w("AppMonitor", "Control download returned HTTP $code for $fileName")
                return null
            }
            val body = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            parseDownloadedControls(body)
        } catch (e: Exception) {
            Log.w("AppMonitor", "Control download failed for $fileName", e)
            null
        } finally {
            connection?.disconnect()
        }
    }
}
