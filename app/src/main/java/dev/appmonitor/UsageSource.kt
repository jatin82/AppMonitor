package dev.appmonitor

import android.app.usage.UsageEvents.Event
import android.app.usage.UsageStatsManager
import android.content.Context

internal class UsageSource(context: Context) {
    private val manager = context.getSystemService(UsageStatsManager::class.java)

    fun read(from: Long, through: Long): List<UsageChange>? {
        val events = manager.queryEvents(from, through + 1) ?: return null
        val result = mutableListOf<UsageChange>()
        val event = Event()
        while (events.getNextEvent(event)) {
            if (event.timeStamp !in from..through) continue
            val type = when (event.eventType) {
                Event.ACTIVITY_RESUMED -> Transition.RESUME
                Event.ACTIVITY_PAUSED, Event.ACTIVITY_STOPPED -> Transition.PAUSE
                Event.SCREEN_INTERACTIVE -> Transition.SCREEN_ON
                Event.SCREEN_NON_INTERACTIVE -> Transition.SCREEN_OFF
                Event.KEYGUARD_SHOWN -> Transition.LOCK
                Event.KEYGUARD_HIDDEN -> Transition.UNLOCK
                Event.DEVICE_SHUTDOWN, Event.DEVICE_STARTUP -> Transition.RESET
                else -> continue
            }
            result += UsageChange(event.timeStamp, type, event.packageName.orEmpty(), event.className.orEmpty())
        }
        return result
    }
}
