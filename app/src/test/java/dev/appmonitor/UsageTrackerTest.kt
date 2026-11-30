package dev.appmonitor

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class UsageTrackerTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val start = Instant.parse("2026-03-10T12:00:00Z").toEpochMilli()
    private val minute = 60_000L
    private val limits = mapOf("a" to 10 * minute, "b" to 5 * minute)
    private fun empty(at: Long) = DailyTotals(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), emptyMap())
    private fun session(at: Long, totals: DailyTotals = empty(at)) = UsageTracker(at, limits, totals, true, true)
    private fun UsageTracker.event(at: Long, type: Transition, pkg: String = "") =
        apply(UsageChange(at, type, pkg, "Main"), zone)

    @Test fun visitsAccumulateAcrossStopWithoutChargingTheGapOrOtherApps() {
        val first = session(start)
        first.event(start, Transition.RESUME, "a")
        first.advance(start + 6 * minute, zone)
        val restart = start + 80 * minute
        val next = session(restart, first.snapshot())
        next.event(restart, Transition.RESUME, "a")
        next.advance(restart + 4 * minute - 1, zone)
        assertNull(next.blockedApp)
        next.advance(restart + 4 * minute, zone)
        assertEquals("a", next.blockedApp)
        next.advance(restart + 5 * minute, zone)
        assertEquals(10 * minute, next.snapshot().used.getValue("a"))
        next.event(next.time, Transition.PAUSE, "a")
        next.event(next.time, Transition.RESUME, "b")
        assertNull(next.blockedApp)
        next.event(next.time + minute, Transition.PAUSE, "b")
        next.event(next.time, Transition.RESUME, "a")
        assertEquals("a", next.blockedApp)
        assertEquals(minute, next.snapshot().used.getValue("b"))
    }

    @Test fun midnightUnblocksAnOpenAppAndCountsOnlyTheNewDay() {
        val midnight = Instant.parse("2026-03-10T18:30:00Z").toEpochMilli()
        val tracker = session(midnight - 12 * minute)
        tracker.event(tracker.time, Transition.RESUME, "a")
        tracker.advance(midnight - 1, zone)
        assertEquals("a", tracker.blockedApp)
        tracker.advance(midnight, zone)
        assertNull(tracker.blockedApp)
        tracker.advance(midnight + minute, zone)
        assertEquals(minute, tracker.snapshot().used.getValue("a"))
    }

    @Test fun screenOffKeyguardAndAmbiguousSplitScreenDoNotConsumeTime() {
        val tracker = session(start)
        tracker.event(start, Transition.RESUME, "a")
        tracker.event(start + minute, Transition.SCREEN_OFF)
        tracker.event(start + minute, Transition.LOCK)
        tracker.event(start + 10 * minute, Transition.SCREEN_ON)
        tracker.event(start + 15 * minute, Transition.UNLOCK)
        tracker.event(start + 16 * minute, Transition.RESUME, "b")
        tracker.advance(start + 30 * minute, zone)
        assertNull(tracker.blockedApp)
        assertEquals(mapOf("a" to 2 * minute), tracker.snapshot().used)
        tracker.event(tracker.time, Transition.PAUSE, "b")
        tracker.advance(tracker.time + minute, zone)
        assertEquals(3 * minute, tracker.snapshot().used.getValue("a"))
    }

    @Test fun trailingWindowCorrectsALateSwitchWithoutBillingTwice() {
        val window = UsageWindow(session(start))
        val resume = UsageChange(start, Transition.RESUME, "a", "Main")
        val pause = resume.copy(time = start + 1_000, transition = Transition.PAUSE)
        val preview = window.evaluate(start + 2_000, zone, listOf(resume))
        assertEquals(2_000L, preview.snapshot().used.getValue("a"))
        val corrected = window.evaluate(start + 4_000, zone, listOf(resume, pause))
        assertEquals(1_000L, corrected.snapshot().used.getValue("a"))
        val next = window.evaluate(start + 8_000, zone, listOf(pause))
        assertEquals(1_000L, next.snapshot().used.getValue("a"))
        assertNull(next.blockedApp)
    }

    @Test fun lockedAppsBlockImmediatelyWithoutConsumingAllowanceAndCanUnlockLive() {
        val window = UsageWindow(UsageTracker(start, limits, empty(start), true, true, setOf("a", "settings")))
        val openSettings = UsageChange(start, Transition.RESUME, "settings", "Main")
        val lockedSettings = window.evaluate(start + minute, zone, listOf(openSettings))
        assertEquals("settings", lockedSettings.lockedApp)

        window.setLocked(setOf("a"))
        val unlockedSettings = window.evaluate(start + 2 * minute, zone, emptyList())
        assertNull(unlockedSettings.lockedApp)

        val switchToA = listOf(
            UsageChange(start + 2 * minute, Transition.PAUSE, "settings", "Main"),
            UsageChange(start + 2 * minute, Transition.RESUME, "a", "Main"),
        )
        val lockedA = window.evaluate(start + 3 * minute, zone, switchToA)
        assertEquals("a", lockedA.lockedApp)
        assertNull(lockedA.blockedApp)
        assertEquals(0L, lockedA.snapshot().used.getOrDefault("a", 0L))

        window.setLocked(emptySet())
        val unlockedA = window.evaluate(start + 4 * minute, zone, emptyList())
        assertNull(unlockedA.lockedApp)
        assertTrue(unlockedA.snapshot().used.getValue("a") >= minute)
    }
}
