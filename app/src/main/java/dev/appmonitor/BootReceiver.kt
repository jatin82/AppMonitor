package dev.appmonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        LocalStore(context).setMonitoringEnabled(true)
        try {
            context.startForegroundService(Intent(context, MonitorService::class.java))
        } catch (e: IllegalStateException) {
            Log.w("AppMonitor", "Android prevented monitoring from starting after reboot", e)
        } catch (e: SecurityException) {
            Log.w("AppMonitor", "Monitoring access denied after reboot", e)
        }
    }
}
