package dev.appmonitor

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppLockTest {
    @Test fun onlyAnAcceptedPasswordUnlocksTheCurrentVisit() = runBlocking {
        val lock = AppLock { it == "test-only" }
        assertFalse(lock.unlocked)
        assertFalse(lock.unlock("wrong", lock.visit))
        assertFalse(lock.unlocked)
        assertTrue(lock.unlock("test-only", lock.visit))
        assertTrue(lock.unlocked)
        lock.lock()
        assertFalse(lock.unlocked)
    }

    @Test fun anOldPasswordSubmissionCannotUnlockANewVisit() = runBlocking {
        val lock = AppLock { true }
        val previous = lock.visit
        lock.lock()
        assertFalse(lock.unlock("test-only", previous))
        assertFalse(lock.unlocked)
        assertTrue(lock.unlock("test-only", lock.visit))
    }
}
