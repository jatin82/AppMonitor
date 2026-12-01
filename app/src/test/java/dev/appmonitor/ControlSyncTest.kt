package dev.appmonitor

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ControlSyncTest {
    @Test
    fun buildsDynamicFileNameAndDownloadUrl() {
        val fileName = ControlSync.fileName("SM-A346E")
        assertEquals("am_SM-A346E.json", fileName)
        assertEquals(
            "https://edrive.blackmushroom-4418eafb.southindia.azurecontainerapps.io/public/download/am_SM-A346E.json?parent=device",
            ControlSync.downloadUrl(fileName),
        )
        assertEquals("am_Pixel_8_Pro.json", ControlSync.fileName("Pixel 8 Pro"))
        assertEquals("am_unknown.json", ControlSync.fileName("  "))
    }

    @Test
    fun buildsExpectedUploadJsonPayload() {
        val apps = linkedMapOf(
            "YouTube" to AppSyncEntry(usedMinutes = 12L, thresholdMinutes = 30),
            "Clock" to AppSyncEntry(usedMinutes = 0L, thresholdMinutes = null),
        )
        val json = JSONObject(
            ControlSync.buildUploadPayload(
                "am_SM-A346E.json",
                ControlState(monitor = false, settings = true, playStore = false, apps = apps),
            )
        )
        assertEquals("am_SM-A346E.json", json.getString("fileName"))
        assertEquals("device", json.getString("parent"))
        val content = json.getJSONObject("content")
        assertEquals("false", content.getString("monitor"))
        assertEquals("true", content.getString("settings"))
        assertEquals("false", content.getString("playStore"))
        val appsJson = content.getJSONObject("apps")
        assertEquals("12", appsJson.getJSONObject("YouTube").getString("used"))
        assertEquals("30", appsJson.getJSONObject("YouTube").getString("threshold"))
        assertEquals("0", appsJson.getJSONObject("Clock").getString("used"))
        assertTrue(appsJson.getJSONObject("Clock").isNull("threshold"))
    }

    @Test
    fun parsesDirectAndWrappedDownloadResponses() {
        val direct = """{"monitor":"false","settings":"true","playStore":"false"}"""
        assertEquals(
            ControlState(monitor = false, settings = true, playStore = false, apps = null),
            ControlSync.parseDownloadedControls(direct),
        )

        val wrapped = """{
            "fileName":"am_SM-A346E.json",
            "parent":"device",
            "content":{
                "monitor":true,
                "settings":false,
                "playStore":"true",
                "apps":{
                    "YouTube":{"used":"5","threshold":"15"},
                    "Clock":{"used":"0","threshold":null}
                }
            }
        }"""
        val parsed = ControlSync.parseDownloadedControls(wrapped)
        assertNotNull(parsed)
        assertEquals(true, parsed!!.monitor)
        assertEquals(false, parsed.settings)
        assertEquals(true, parsed.playStore)
        assertEquals(
            mapOf(
                "YouTube" to AppSyncEntry(usedMinutes = 5L, thresholdMinutes = 15),
                "Clock" to AppSyncEntry(usedMinutes = 0L, thresholdMinutes = null),
            ),
            parsed.apps,
        )

        assertNull(ControlSync.parseDownloadedControls("""{"monitor":"true"}"""))
        assertNull(ControlSync.parseDownloadedControls("not-json"))
    }

    @Test
    fun snapshotsAllEligibleAppsInMinutesAndAppliesRemoteThresholds() {
        val eligible = listOf(
            AppChoice("com.google.android.youtube", "YouTube"),
            AppChoice("com.google.android.deskclock", "Clock"),
        )
        val snapshot = ControlSync.buildAppsSnapshot(
            eligible = eligible,
            limitsMinutes = mapOf("com.google.android.youtube" to 20),
            usedMillis = mapOf("com.google.android.youtube" to 125_000L),
        )
        assertEquals(
            mapOf(
                "YouTube" to AppSyncEntry(usedMinutes = 2L, thresholdMinutes = 20),
                "Clock" to AppSyncEntry(usedMinutes = 0L, thresholdMinutes = null),
            ),
            snapshot,
        )

        val store = LocalStore(RuntimeEnvironment.getApplication())
        store.setLimit("com.google.android.deskclock", 10)
        ControlSync.applyRemoteThresholds(
            eligible = eligible,
            remoteApps = mapOf(
                "YouTube" to AppSyncEntry(usedMinutes = 2L, thresholdMinutes = 45),
                "Clock" to AppSyncEntry(usedMinutes = 0L, thresholdMinutes = null),
            ),
            store = store,
        )
        assertEquals(mapOf("com.google.android.youtube" to 45), store.limits())
    }

    @Test
    fun appliesControlsToLocalStore() {
        val store = LocalStore(RuntimeEnvironment.getApplication())
        val updated = ControlState(monitor = false, settings = false, playStore = true)
        store.applyControls(updated)
        assertEquals(updated, store.controls())
    }
}
