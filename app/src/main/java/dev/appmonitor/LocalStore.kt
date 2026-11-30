package dev.appmonitor

import android.content.Context
import java.time.LocalDate

internal class LocalStore(context: Context) {
    private val config = context.getSharedPreferences("limits", Context.MODE_PRIVATE)
    private val usage = context.getSharedPreferences("daily_usage", Context.MODE_PRIVATE)
    private val locks = context.getSharedPreferences("app_locks", Context.MODE_PRIVATE)
    private val monitoring = context.getSharedPreferences("monitoring", Context.MODE_PRIVATE)

    fun isMonitoringEnabled(): Boolean = monitoring.getBoolean("enabled", true)

    fun setMonitoringEnabled(enabled: Boolean) {
        monitoring.edit().putBoolean("enabled", enabled).apply()
    }

    fun isSettingsLocked(): Boolean = locks.getBoolean("settings", true)

    fun setSettingsLocked(locked: Boolean) {
        locks.edit().putBoolean("settings", locked).apply()
    }

    fun isPlayStoreLocked(): Boolean = locks.getBoolean("play_store", true)

    fun setPlayStoreLocked(locked: Boolean) {
        locks.edit().putBoolean("play_store", locked).apply()
    }

    fun controls(): ControlState = ControlState(
        monitor = isMonitoringEnabled(),
        settings = isSettingsLocked(),
        playStore = isPlayStoreLocked(),
    )

    fun applyControls(state: ControlState) {
        setMonitoringEnabled(state.monitor)
        setSettingsLocked(state.settings)
        setPlayStoreLocked(state.playStore)
    }

    fun limits(): Map<String, Int> = config.all.keys.associateWith { config.getInt(it, 0) }

    fun setLimit(pkg: String, minutes: Int?) {
        require(minutes == null || minutes in 1..1440)
        config.edit().apply {
            if (minutes == null) remove(pkg) else putInt(pkg, minutes)
        }.apply()
    }

    fun totals(today: LocalDate): DailyTotals {
        if (usage.getString("date", null) != today.toString()) return DailyTotals(today, emptyMap())
        val used = usage.all.keys.filter { it.startsWith("used:") }
            .associate { it.removePrefix("used:") to usage.getLong(it, 0L) }
        return DailyTotals(today, used)
    }

    fun save(totals: DailyTotals) {
        usage.edit().apply {
            clear()
            putString("date", totals.day.toString())
            totals.used.forEach { (pkg, ms) -> putLong("used:$pkg", ms) }
        }.apply()
    }
}
