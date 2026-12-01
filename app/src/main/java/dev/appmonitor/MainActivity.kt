package dev.appmonitor

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    companion object {
        internal const val AUTHENTICATE_FOR_CONTROLS = "dev.appmonitor.AUTHENTICATE_FOR_CONTROLS"
    }

    private val appLock by viewModels<AppLock>()
    private var grants by mutableStateOf(Access(false, false, false))
    private var resumeTick by mutableIntStateOf(0)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshAccess()
    }

    private fun refreshAccess() {
        grants = access()
        if (grants.ready && LocalStore(this).isMonitoringEnabled() && !MonitorService.status.value.running) {
            startForegroundService(Intent(this, MonitorService::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAccess()
        resumeTick++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == AUTHENTICATE_FOR_CONTROLS) appLock.lock()
    }

    override fun onStop() {
        if (!isChangingConfigurations) appLock.lock()
        super.onStop()
    }

    private fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun notificationSetup() {
        val asked = getPreferences(MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            (!asked.getBoolean("asked", false) || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
        ) {
            asked.edit().putBoolean("asked", true).apply()
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val channelOff = getSystemService(NotificationManager::class.java).let {
                it.areNotificationsEnabled() && it.getNotificationChannel(CHANNEL_ID)?.importance == 0
            }
            val action = if (channelOff) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS
            openSettings(Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        createChannel()
        val store = LocalStore(this)
        setContent {
            MaterialTheme {
                LaunchedEffect(resumeTick) {
                    val remote = ControlSync.pullAndApply(this@MainActivity) ?: return@LaunchedEffect
                    val intent = Intent(this@MainActivity, MonitorService::class.java)
                    if (remote.monitor && grants.ready && !MonitorService.status.value.running) {
                        startForegroundService(intent)
                    } else if (!remote.monitor && MonitorService.status.value.running) {
                        startService(intent.setAction(MonitorService.STOP))
                    }
                }
                if (!appLock.unlocked) {
                    val visit = appLock.visit
                    key(visit) { UnlockScreen { password -> appLock.unlock(password, visit) } }
                    return@MaterialTheme
                }
                val status by MonitorService.status.collectAsState()
                val synced by ControlSync.latest.collectAsState()
                var limits by remember { mutableStateOf(store.limits()) }
                var settingsLocked by remember { mutableStateOf(store.isSettingsLocked()) }
                var playStoreLocked by remember { mutableStateOf(store.isPlayStoreLocked()) }
                var apps by remember { mutableStateOf<List<AppChoice>?>(null) }
                var editing by remember { mutableStateOf<AppChoice?>(null) }
                LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { eligibleApps() } }
                LaunchedEffect(synced) {
                    synced?.let {
                        settingsLocked = it.settings
                        playStoreLocked = it.playStore
                        limits = store.limits()
                    }
                }
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier.safeDrawingPadding(),
                        contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item {
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                            Text(stringResource(if (status.running) R.string.running else R.string.paused),
                                style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.instructions))
                        }
                        item {
                            status.message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                            Button(
                                enabled = status.running || grants.ready,
                                onClick = {
                                    val intent = Intent(this@MainActivity, MonitorService::class.java)
                                    if (status.running) {
                                        store.setMonitoringEnabled(false)
                                        ControlSync.pushAsync(this@MainActivity, store.controls())
                                        startService(intent.setAction(MonitorService.STOP))
                                    } else {
                                        store.setMonitoringEnabled(true)
                                        ControlSync.pushAsync(this@MainActivity, store.controls())
                                        startForegroundService(intent)
                                    }
                                },
                            ) { Text(stringResource(if (status.running) R.string.stop else R.string.start)) }
                        }
                        item { Text(stringResource(R.string.setup), style = MaterialTheme.typography.titleLarge) }
                        item { AccessRow(R.string.usage_access, R.string.usage_detail, grants.usage) {
                            openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        } }
                        item { AccessRow(R.string.overlay_access, R.string.overlay_detail, grants.overlay) {
                            openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        } }
                        item { AccessRow(R.string.notifications, R.string.notification_detail, grants.notification, ::notificationSetup) }
                        item {
                            Text(stringResource(R.string.locked_apps), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(R.string.locked_apps_detail), style = MaterialTheme.typography.bodyMedium)
                        }
                        item {
                            LockRow(R.string.settings_app, settingsLocked) { locked ->
                                store.setSettingsLocked(locked)
                                settingsLocked = locked
                                ControlSync.pushAsync(this@MainActivity, store.controls())
                            }
                        }
                        item {
                            LockRow(R.string.play_store_app, playStoreLocked) { locked ->
                                store.setPlayStoreLocked(locked)
                                playStoreLocked = locked
                                ControlSync.pushAsync(this@MainActivity, store.controls())
                            }
                        }
                        item {
                            Text(stringResource(R.string.apps), style = MaterialTheme.typography.titleLarge)
                            if (status.running) Text(stringResource(R.string.edit_paused))
                        }
                        if (apps == null || apps?.isEmpty() == true) {
                            item { Text(stringResource(if (apps == null) R.string.loading else R.string.no_apps)) }
                        }
                        items(apps.orEmpty(), key = { it.pkg }) { app ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(app.label, Modifier.weight(1f))
                                OutlinedButton(onClick = { editing = app }, enabled = !status.running) {
                                    Text(limits[app.pkg]?.let { stringResource(R.string.edit_minutes, it) }
                                        ?: stringResource(R.string.no_limit))
                                }
                            }
                        }
                    }
                }
                editing?.let { app ->
                    LimitDialog(app, limits[app.pkg], onDismiss = { editing = null }) { minutes ->
                        store.setLimit(app.pkg, minutes)
                        limits = store.limits()
                        editing = null
                        ControlSync.pushAsync(this@MainActivity, store.controls())
                    }
                }
            }
        }
    }
}

@Composable
private fun LockRow(title: Int, locked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(checked = locked, onCheckedChange = onToggle)
    }
}

@Composable
private fun AccessRow(title: Int, detail: Int, granted: Boolean, enable: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium)
        }
        if (granted) Text(stringResource(R.string.granted))
        else OutlinedButton(onClick = enable) { Text(stringResource(R.string.enable)) }
    }
}

@Composable
private fun LimitDialog(app: AppChoice, existing: Int?, onDismiss: () -> Unit, save: (Int?) -> Unit) {
    var input by rememberSaveable(app.pkg) { mutableStateOf(existing?.toString() ?: "") }
    val minutes = input.toIntOrNull()?.takeIf { it in 1..1440 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(app.label) },
        text = {
            Column {
                OutlinedTextField(
                    value = input, onValueChange = { input = it }, singleLine = true,
                    label = { Text(stringResource(R.string.minutes)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = input.isNotEmpty() && minutes == null,
                    supportingText = { Text(stringResource(R.string.valid_minutes)) },
                )
                if (existing != null) TextButton(onClick = { save(null) }) { Text(stringResource(R.string.remove)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { minutes?.let(save) }, enabled = minutes != null) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
