package dev.appmonitor

import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import android.telecom.TelecomManager

internal const val CHANNEL_ID = "monitor"
internal const val PLAY_STORE_PACKAGE = "com.android.vending"
internal data class AppChoice(val pkg: String, val label: String)
internal data class Access(val usage: Boolean, val overlay: Boolean, val notification: Boolean) {
    val ready get() = usage && overlay && notification
}

internal fun Context.createChannel() {
    getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
    )
}

internal fun Context.access(): Access {
    val notifications = getSystemService(NotificationManager::class.java)
    val usageMode = getSystemService(AppOpsManager::class.java).checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName
    )
    return Access(
        usageMode == AppOpsManager.MODE_ALLOWED,
        Settings.canDrawOverlays(this),
        notifications.areNotificationsEnabled() &&
            (notifications.getNotificationChannel(CHANNEL_ID)?.importance ?: 0) > 0,
    )
}

internal fun Context.settingsPackages(): Set<String> {
    val resolved = packageManager.queryIntentActivities(Intent(Settings.ACTION_SETTINGS), 0)
        .map { it.activityInfo.packageName }
        .toSet()
    return resolved.ifEmpty { setOf("com.android.settings") }
}

internal fun Context.appLabel(pkg: String, fallback: String): String = try {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
} catch (_: Exception) {
    fallback
}

internal fun Context.eligibleApps(): List<AppChoice> {
    val pm = packageManager
    val protected = mutableSetOf(packageName, "android", "com.android.systemui")
    val telecom = getSystemService(TelecomManager::class.java)
    telecom?.defaultDialerPackage?.let(protected::add)
    telecom?.systemDialerPackage?.let(protected::add)
    listOf(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
        Intent(Settings.ACTION_SETTINGS),
        Intent(Intent.ACTION_DIAL),
        Intent("android.intent.action.DIAL_EMERGENCY"),
    ).forEach { intent ->
        pm.queryIntentActivities(intent, 0).forEach { protected.add(it.activityInfo.packageName) }
    }
    return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filterNot { it.activityInfo.packageName in protected }
        .distinctBy { it.activityInfo.packageName }
        .map { AppChoice(it.activityInfo.packageName, it.activityInfo.applicationInfo.loadLabel(pm).toString()) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { app: AppChoice -> app.label }.thenBy { it.pkg })
}
