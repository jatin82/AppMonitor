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
        val json = JSONObject(
            ControlSync.buildUploadPayload(
                "am_SM-A346E.json",
                ControlState(monitor = false, settings = true, playStore = false),
            )
        )
        assertEquals("am_SM-A346E.json", json.getString("fileName"))
        assertEquals("device", json.getString("parent"))
        val content = json.getJSONObject("content")
        assertEquals("false", content.getString("monitor"))
        assertEquals("true", content.getString("settings"))
        assertEquals("false", content.getString("playStore"))
    }

    @Test
    fun parsesDirectAndWrappedDownloadResponses() {
        val direct = """{"monitor":"false","settings":"true","playStore":"false"}"""
        assertEquals(
            ControlState(monitor = false, settings = true, playStore = false),
            ControlSync.parseDownloadedControls(direct),
        )

        val wrapped = """{"fileName":"am_SM-A346E_id.json","parent":"device","content":{"monitor":true,"settings":false,"playStore":"true"}}"""
        assertEquals(
            ControlState(monitor = true, settings = false, playStore = true),
            ControlSync.parseDownloadedControls(wrapped),
        )

        assertNull(ControlSync.parseDownloadedControls("""{"monitor":"true"}"""))
        assertNull(ControlSync.parseDownloadedControls("not-json"))
    }

    @Test
    fun appliesControlsToLocalStore() {
        val store = LocalStore(RuntimeEnvironment.getApplication())
        val updated = ControlState(monitor = false, settings = false, playStore = true)
        store.applyControls(updated)
        assertEquals(updated, store.controls())
    }
}
