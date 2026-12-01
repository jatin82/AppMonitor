package dev.appmonitor

import android.content.Context
import android.os.Build
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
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

internal data class AppSyncEntry(
    val usedMinutes: Long,
    val thresholdMinutes: Int?,
)

internal data class ControlState(
    val monitor: Boolean,
    val settings: Boolean,
    val playStore: Boolean,
    val apps: Map<String, AppSyncEntry>? = null,
)

internal object ControlSync {
    private const val BASE_URL = "https://edrive.blackmushroom-4418eafb.southindia.azurecontainerapps.io/public"
    private const val PARENT = "device"
    private const val TIMEOUT_MS = 10_000
    internal const val POLL_INTERVAL_MS = 30_000L
    internal const val PUSH_INTERVAL_MS = 60 * 60 * 1_000L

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

    internal fun buildUploadPayload(fileName: String, state: ControlState): String {
        val appsJson = JSONObject()
        state.apps.orEmpty().forEach { (appName, entry) ->
            appsJson.put(
                appName,
                JSONObject()
                    .put("used", entry.usedMinutes.toString())
                    .put("threshold", entry.thresholdMinutes?.toString() ?: JSONObject.NULL),
            )
        }
        return JSONObject()
            .put("fileName", fileName)
            .put("parent", PARENT)
            .put(
                "content",
                JSONObject()
                    .put("monitor", state.monitor.toString())
                    .put("settings", state.settings.toString())
                    .put("playStore", state.playStore.toString())
                    .put("apps", appsJson),
            )
            .toString()
    }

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
        val appsObj = content.optJSONObject("apps")
        val apps = appsObj?.let { obj ->
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val entry = obj.optJSONObject(name) ?: continue
                    val used = parseLongField(entry, "used") ?: 0L
                    val threshold = parseLongField(entry, "threshold")?.takeIf { it > 0L }?.coerceAtMost(1440L)?.toInt()
                    put(name, AppSyncEntry(usedMinutes = used, thresholdMinutes = threshold))
                }
            }
        }
        return ControlState(monitor = monitor, settings = settings, playStore = playStore, apps = apps)
    }

    internal fun buildAppsSnapshot(
        eligible: List<AppChoice>,
        limitsMinutes: Map<String, Int>,
        usedMillis: Map<String, Long>,
    ): Map<String, AppSyncEntry> {
        val result = LinkedHashMap<String, AppSyncEntry>(eligible.size)
        for (app in eligible) {
            val key = if (app.label !in result) app.label else "${app.label} (${app.pkg})"
            val usedMinutes = (usedMillis[app.pkg] ?: 0L) / 60_000L
            val thresholdMinutes = limitsMinutes[app.pkg]
            result[key] = AppSyncEntry(usedMinutes = usedMinutes, thresholdMinutes = thresholdMinutes)
        }
        return result
    }

    internal fun applyRemoteThresholds(
        eligible: List<AppChoice>,
        remoteApps: Map<String, AppSyncEntry>,
        store: LocalStore,
    ) {
        val byExactKey = mutableMapOf<String, String>()
        val byLowerLabel = mutableMapOf<String, String>()
        for (app in eligible) {
            if (app.label !in byExactKey) {
                byExactKey[app.label] = app.pkg
            } else {
                byExactKey["${app.label} (${app.pkg})"] = app.pkg
            }
            byExactKey.putIfAbsent(app.pkg, app.pkg)
            byLowerLabel.putIfAbsent(app.label.lowercase(), app.pkg)
        }
        for ((key, entry) in remoteApps) {
            val pkg = byExactKey[key] ?: byLowerLabel[key.lowercase()] ?: continue
            val minutes = entry.thresholdMinutes?.takeIf { it > 0 }?.coerceIn(1, 1440)
            store.setLimit(pkg, minutes)
        }
    }

    private fun parseLongField(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val value = obj.opt(key)) {
            is Number -> value.toLong()
            is String -> {
                val trimmed = value.trim()
                if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) null
                else trimmed.toLongOrNull()
            }
            else -> null
        }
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
        val appContext = context.applicationContext
        val version = localVersion.incrementAndGet()
        syncedState.value = state
        scope.launch {
            mutex.withLock {
                // If a newer local edit already occurred, skip uploading the stale snapshot.
                if (localVersion.get() != version) return@withLock
                val store = LocalStore(appContext)
                val eligible = appContext.eligibleApps()
                val appsSnapshot = buildAppsSnapshot(
                    eligible = eligible,
                    limitsMinutes = store.limits(),
                    usedMillis = store.totals(LocalDate.now()).used,
                )
                pushBlocking(fileName(), state.copy(apps = appsSnapshot))
            }
        }
    }

    internal suspend fun pushCurrent(context: Context): Boolean {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val store = LocalStore(appContext)
                val state = store.controls()
                val appsSnapshot = buildAppsSnapshot(
                    eligible = appContext.eligibleApps(),
                    limitsMinutes = store.limits(),
                    usedMillis = store.totals(LocalDate.now()).used,
                )
                pushBlocking(fileName(), state.copy(apps = appsSnapshot))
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
                val store = LocalStore(appContext)
                store.applyControls(remote)
                remote.apps?.let { applyRemoteThresholds(appContext.eligibleApps(), it, store) }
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
