package dev.appmonitor

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class MonitorStatus(val running: Boolean = false, val message: Int? = null)

class MonitorService : Service() {
    companion object {
        internal const val STOP = "dev.appmonitor.STOP"
        private const val REPOST = "dev.appmonitor.REPOST"
        private val state = MutableStateFlow(MonitorStatus())
        internal val status = state.asStateFlow()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val store by lazy { LocalStore(this) }
    private val source by lazy { UsageSource(this) }
    private val overlay by lazy { LimitOverlay(this) }
    private var worker: Job? = null
    private var syncJob: Job? = null
    private var pushJob: Job? = null
    private var foregroundStarted = false
    private var window: UsageWindow? = null
    private var latest: DailyTotals? = null
    private var saved: DailyTotals? = null
    private var lastSave = 0L
    private var lastBlockLaunch = 0L
    private var lastWall = 0L
    private var lastElapsed = 0L
    private var lastScreenOn = false
    private var lastUnlocked = false
    private val observations = mutableListOf<UsageChange>()
    private var apps = emptyMap<String, AppChoice>()
    private var minutes = emptyMap<String, Int>()
    private var settingsPkgs = emptySet<String>()
    private var lockLabels = emptyMap<String, String>()

    override fun onBind(intent: Intent?): IBinder? = null

    private fun currentLocked(): Set<String> = buildSet {
        if (store.isSettingsLocked()) addAll(settingsPkgs)
        if (store.isPlayStoreLocked()) add(PLAY_STORE_PACKAGE)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            store.setMonitoringEnabled(false)
            if (foregroundStarted) {
                pauseEnforcement(null, flush = true)
                ensureSyncLoop()
                ensurePushLoop()
            } else {
                finishMonitoring(null, flush = true)
            }
        } else if (intent?.action == REPOST) {
            if (foregroundStarted) {
                getSystemService(NotificationManager::class.java).notify(1, notification())
            } else {
                stopSelf(startId)
            }
        } else {
            store.setMonitoringEnabled(true)
            startEnforcement()
            ensureSyncLoop()
            ensurePushLoop()
        }
        return START_NOT_STICKY
    }

    internal fun applyRemoteMonitor(enabled: Boolean) {
        if (enabled) {
            startEnforcement()
        } else {
            pauseEnforcement(null, flush = true)
        }
    }

    private fun ensureForeground() {
        createChannel()
        if (!foregroundStarted) {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            startForeground(1, notification(), type)
            foregroundStarted = true
        } else {
            getSystemService(NotificationManager::class.java).notify(1, notification())
        }
    }

    private fun ensureSyncLoop() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            while (isActive) {
                delay(ControlSync.POLL_INTERVAL_MS)
                val remote = ControlSync.pullAndApply(this@MonitorService) ?: continue
                applyRemoteMonitor(remote.monitor)
            }
        }
    }

    private fun ensurePushLoop() {
        if (pushJob?.isActive == true) return
        pushJob = scope.launch {
            while (isActive) {
                delay(ControlSync.PUSH_INTERVAL_MS)
                save()
                ControlSync.pushCurrent(this@MonitorService)
            }
        }
    }

    private fun startEnforcement() {
        if (worker?.isActive == true) return
        state.value = MonitorStatus(running = true)
        ensureForeground()
        worker = scope.launch {
            try {
                if (!access().ready) { finishMonitoring(R.string.access_lost); return@launch }
                apps = withContext(Dispatchers.IO) { eligibleApps().associateBy { it.pkg } }
                settingsPkgs = withContext(Dispatchers.IO) { settingsPackages() }
                lockLabels = withContext(Dispatchers.IO) {
                    buildMap {
                        settingsPkgs.forEach { put(it, appLabel(it, getString(R.string.settings_app))) }
                        put(PLAY_STORE_PACKAGE, appLabel(PLAY_STORE_PACKAGE, getString(R.string.play_store_app)))
                    }
                }
                minutes = store.limits().filterKeys { it in apps }
                while (isActive) {
                    if (!access().ready) { finishMonitoring(R.string.access_lost); return@launch }
                    val now = System.currentTimeMillis()
                    val elapsed = SystemClock.elapsedRealtime()
                    val zone = ZoneId.systemDefault()
                    val locked = currentLocked()
                    minutes = store.limits().filterKeys { it in apps }
                    if (window == null || now < lastWall || abs((now - lastWall) - (elapsed - lastElapsed)) > 5_000) {
                        val history = withContext(Dispatchers.IO) { source.read(now - 300_000, now) }
                        if (history == null) { finishMonitoring(R.string.events_unavailable); return@launch }
                        seed(now, zone, history, locked)
                    } else {
                        val activeWindow = checkNotNull(window)
                        activeWindow.setLocked(locked)
                        activeWindow.setLimits(minutes.mapValues { it.value * 60_000L })
                    }
                    val from = checkNotNull(window).queryFrom
                    val changes = withContext(Dispatchers.IO) { source.read(from, now) }
                    if (changes == null) { finishMonitoring(R.string.events_unavailable); return@launch }
                    val live = evaluate(now, zone, changes)
                    lastWall = now
                    lastElapsed = elapsed
                    val interactive = lastScreenOn && lastUnlocked
                    val lockedPkg = live.lockedApp?.takeIf { interactive }
                    val blockedPkg = live.blockedApp?.takeIf { interactive }
                    when {
                        lockedPkg != null && lockedPkg in settingsPkgs -> {
                            overlay.hide()
                            if (elapsed - lastBlockLaunch >= 500L) {
                                lastBlockLaunch = elapsed
                                val label = lockLabels[lockedPkg] ?: getString(R.string.settings_app)
                                startActivity(BlockActivity.intent(this@MonitorService, label))
                            }
                        }
                        lockedPkg != null -> overlay.showLocked(
                            lockedPkg,
                            lockLabels[lockedPkg] ?: apps[lockedPkg]?.label ?: lockedPkg,
                        )
                        blockedPkg != null -> overlay.show(apps.getValue(blockedPkg), minutes.getValue(blockedPkg))
                        else -> overlay.hide()
                    }
                    if (elapsed - lastSave >= 5_000) {
                        save()
                        lastSave = elapsed
                    }
                    delay(if (interactive) 400L else 2_000L)
                }
            } catch (e: SecurityException) {
                Log.w("AppMonitor", "Monitoring access denied", e)
                finishMonitoring(R.string.access_lost)
            } catch (e: WindowManager.BadTokenException) {
                Log.w("AppMonitor", "Cannot attach the limit overlay", e)
                finishMonitoring(R.string.access_lost)
            }
        }
    }

    private fun seed(now: Long, zone: ZoneId, history: List<UsageChange>, locked: Set<String>) {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val totals = latest?.takeIf { it.day == today } ?: store.totals(today)
        lastScreenOn = getSystemService(PowerManager::class.java).isInteractive
        lastUnlocked = !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val tracker = UsageTracker(now, minutes.mapValues { it.value * 60_000L }, totals, lastScreenOn, lastUnlocked, locked)
        // Establish foreground activities, but never bill history from before Start.
        history.filter { it.transition in activityTransitions }.forEach { tracker.apply(it.copy(time = now), zone) }
        window = UsageWindow(tracker)
        observations.clear()
    }

    private fun evaluate(now: Long, zone: ZoneId, changes: List<UsageChange>): UsageTracker {
        val active = checkNotNull(window)
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        val unlocked = !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        observations.removeAll { it.time < active.queryFrom }
        if (screenOn != lastScreenOn) observations += UsageChange(now, if (screenOn) Transition.SCREEN_ON else Transition.SCREEN_OFF)
        if (unlocked != lastUnlocked) observations += UsageChange(now, if (unlocked) Transition.UNLOCK else Transition.LOCK)
        lastScreenOn = screenOn
        lastUnlocked = unlocked
        return active.evaluate(now, zone, (changes + observations).sortedBy { it.time }).also { latest = it.snapshot() }
    }

    private fun save() {
        latest?.takeIf { it != saved }?.let { store.save(it); saved = it }
    }

    private fun pauseEnforcement(reason: Int?, flush: Boolean = false) {
        worker?.cancel()
        overlay.hide()
        var message = reason
        val active = window
        if (flush && active != null) {
            // Only the small unsettled tail remains when monitoring stops.
            val now = System.currentTimeMillis()
            if (now >= lastWall && abs((now - lastWall) - (SystemClock.elapsedRealtime() - lastElapsed)) <= 5_000) {
                try {
                    if (access().ready) {
                        val changes = source.read(active.queryFrom, now)
                        if (changes != null) evaluate(now, ZoneId.systemDefault(), changes)
                        else message = R.string.events_unavailable
                    } else message = R.string.access_lost
                } catch (e: SecurityException) {
                    Log.w("AppMonitor", "Usage access lost on stop", e)
                    message = R.string.access_lost
                }
            }
        }
        save()
        worker = null
        window = null
        latest = null
        state.value = MonitorStatus(running = false, message = message)
        if (foregroundStarted) {
            getSystemService(NotificationManager::class.java).notify(1, notification())
        }
    }

    private fun finishMonitoring(reason: Int?, flush: Boolean = false) {
        syncJob?.cancel()
        syncJob = null
        pushJob?.cancel()
        pushJob = null
        pauseEnforcement(reason, flush)
        foregroundStarted = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(): Notification {
        val openControls = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).setAction(MainActivity.AUTHENTICATE_FOR_CONTROLS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val repost = PendingIntent.getService(
            this,
            2,
            Intent(this, MonitorService::class.java).setAction(REPOST),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val active = state.value.running
        val title = getString(if (active) R.string.notification_title else R.string.paused)
        val text = getString(if (active) R.string.notification_text else R.string.notification_paused_text)
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_monitor).setContentTitle(title)
            .setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setDeleteIntent(repost)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), openControls).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    override fun onDestroy() {
        scope.cancel()
        overlay.hide()
        save()
        if (state.value.running) state.value = MonitorStatus()
        super.onDestroy()
    }
}

private val activityTransitions = setOf(Transition.RESUME, Transition.PAUSE, Transition.RESET)
