package dev.appmonitor

import android.app.Application
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34])
class BootReceiverTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun monitoringIsEnabledByDefault() {
        assertTrue(LocalStore(context).isMonitoringEnabled())
    }

    @Test
    fun bootStartsMonitoringEvenAfterAnExplicitStop() {
        LocalStore(context).setMonitoringEnabled(false)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertTrue(LocalStore(context).isMonitoringEnabled())
        val started = shadowOf(context).nextStartedService
        assertNotNull(started)
        assertEquals(MonitorService::class.java.name, started.component?.className)
        assertNull(started.action)
    }

    @Test
    fun unrelatedBroadcastDoesNotEnableOrStartMonitoring() {
        LocalStore(context).setMonitoringEnabled(false)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_TIME_CHANGED))

        assertFalse(LocalStore(context).isMonitoringEnabled())
        assertNull(shadowOf(context).nextStartedService)
    }
}
