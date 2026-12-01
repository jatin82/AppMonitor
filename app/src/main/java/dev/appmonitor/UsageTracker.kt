package dev.appmonitor

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class Transition { RESUME, PAUSE, SCREEN_ON, SCREEN_OFF, UNLOCK, LOCK, RESET }

internal data class UsageChange(
    val time: Long,
    val transition: Transition,
    val app: String = "",
    val activity: String = "",
)

internal data class DailyTotals(val day: LocalDate, val used: Map<String, Long>)

internal class UsageTracker(
    start: Long,
    var limits: Map<String, Long>,
    totals: DailyTotals,
    private var screenOn: Boolean,
    private var unlocked: Boolean,
    var locked: Set<String> = emptySet(),
) {
    var time = start
        private set
    private var day = totals.day
    private val used = totals.used.toMutableMap()
    private val resumed = mutableSetOf<Pair<String, String>>()

    private val foreground: String?
        get() {
            if (!screenOn || !unlocked) return null
            val first = resumed.firstOrNull()?.first ?: return null
            return first.takeIf { resumed.all { (pkg, _) -> pkg == first } }
        }

    val lockedApp: String?
        get() = foreground?.takeIf { it in locked }

    val blockedApp: String?
        get() = foreground?.takeIf { pkg ->
            val limit = limits[pkg]
            limit != null && used.getOrDefault(pkg, 0L) >= limit
        }

    fun snapshot() = DailyTotals(day, used.toMap())

    fun copy() = UsageTracker(time, limits, snapshot(), screenOn, unlocked, locked).also {
        it.resumed.addAll(resumed)
    }

    fun advance(until: Long, zone: ZoneId) {
        require(until >= time)
        val today = Instant.ofEpochMilli(until).atZone(zone).toLocalDate()
        if (today != day) {
            day = today
            used.clear()
        }
        val since = maxOf(time, today.atStartOfDay(zone).toInstant().toEpochMilli())
        val pkg = foreground
        val limit = limits[pkg]
        if (pkg != null && pkg !in locked && limit != null && until > since) {
            val prior = used.getOrDefault(pkg, 0L)
            // Do not charge time spent behind the blocker, or erase use if the limit was lowered.
            if (prior < limit) used[pkg] = minOf(limit, prior + (until - since))
        }
        time = until
    }

    fun apply(change: UsageChange, zone: ZoneId) {
        advance(change.time, zone)
        when (change.transition) {
            Transition.RESUME -> resumed.add(change.app to change.activity)
            Transition.PAUSE -> resumed.remove(change.app to change.activity)
            Transition.SCREEN_ON -> screenOn = true
            Transition.SCREEN_OFF -> screenOn = false
            Transition.UNLOCK -> unlocked = true
            Transition.LOCK -> unlocked = false
            Transition.RESET -> resumed.clear()
        }
    }
}

/** Re-read a short trailing window: usage events can arrive after their timestamp. */
internal class UsageWindow(private val settled: UsageTracker) {
    val queryFrom get() = settled.time

    fun setLocked(packages: Set<String>) {
        settled.locked = packages
    }

    fun setLimits(newLimits: Map<String, Long>) {
        settled.limits = newLimits
    }

    fun evaluate(now: Long, zone: ZoneId, changes: List<UsageChange>): UsageTracker {
        val cutoff = maxOf(queryFrom, now - 3_000)
        var index = 0
        while (index < changes.size && changes[index].time < cutoff) {
            settled.apply(changes[index++], zone)
        }
        settled.advance(cutoff, zone)
        val live = settled.copy()
        while (index < changes.size) live.apply(changes[index++], zone)
        live.advance(now, zone)
        return live
    }
}
