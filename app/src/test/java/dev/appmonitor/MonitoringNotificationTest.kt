package dev.appmonitor

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitoringNotificationTest {
    @Test
    fun stopActionRequiresANewUnlockAndDoesNotStopMonitoring() {
        val serviceController = Robolectric.buildService(MonitorService::class.java).create()
        val service = serviceController.get()
        val app = RuntimeEnvironment.getApplication()
        try {
            service.onStartCommand(Intent(app, MonitorService::class.java), 0, 1)
            val notification = shadowOf(service).lastForegroundNotification
            assertNull(notification.contentIntent)
            val stop = notification.actions.single { it.title == service.getString(R.string.stop) }
            stop.actionIntent.send()
            val opened = shadowOf(app).nextStartedActivity
            assertEquals(MainActivity::class.java.name, opened.component?.className)
            assertNull(shadowOf(app).nextStartedService)

            val activity = Robolectric.buildActivity(MainActivity::class.java).create()
            val factory = viewModelFactory { initializer { AppLock { it == "test-only" } } }
            val lock = ViewModelProvider(activity.get(), factory)[AppLock::class.java]
            try {
                assertTrue(runBlocking { lock.unlock("test-only", lock.visit) })
                activity.newIntent(opened)
                assertFalse(lock.unlocked)
                assertFalse(runBlocking { lock.unlock("incorrect", lock.visit) })
                assertTrue(runBlocking { lock.unlock("test-only", lock.visit) })
                assertTrue(MonitorService.status.value.running)
                assertNull(shadowOf(app).nextStartedService)
            } finally {
                activity.destroy()
            }
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun remoteMonitorTogglePausesAndResumesEnforcementWhileKeepingServiceAlive() {
        val serviceController = Robolectric.buildService(MonitorService::class.java).create()
        val service = serviceController.get()
        val app = RuntimeEnvironment.getApplication()
        try {
            service.onStartCommand(Intent(app, MonitorService::class.java), 0, 1)
            assertTrue(MonitorService.status.value.running)
            assertFalse(shadowOf(service).isStoppedBySelf)

            service.applyRemoteMonitor(false)
            assertFalse(MonitorService.status.value.running)
            assertFalse(shadowOf(service).isStoppedBySelf)

            service.applyRemoteMonitor(true)
            assertTrue(MonitorService.status.value.running)
            assertFalse(shadowOf(service).isStoppedBySelf)
        } finally {
            serviceController.destroy()
        }
    }
}