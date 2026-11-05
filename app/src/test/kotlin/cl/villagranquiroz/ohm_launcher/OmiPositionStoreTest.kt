package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OmiPositionStoreTest {
    @Test fun scopedOmiWritePreservesNewerSettingsPeerThemeAndExtensions() {
        val scratch = checkNotNull(System.getenv("TMPDIR"))
        val directory = File(scratch, "omi-store-test-${System.nanoTime()}")
        check(directory.mkdir())
        try {
            val file = File(directory, LauncherSettingsStore.FILE_NAME)
            file.writeText(
                """{"omiPos":{"dx":0.1,"dy":0.2},"textScale":1.0,"omarchyTheme":{"name":"old"},"omarchyPeer":{"id":"old"},"extension":{"keep":true}}""",
            )
            val store = LauncherSettingsStore(file)
            store.read() // The Activity snapshot predates the following independent settings update.
            store.updateRaw { root ->
                root.put("textScale", 1.3)
                root.put("omarchyTheme", JSONObject().put("name", "new"))
                root.put("omarchyPeer", JSONObject().put("id", "new"))
                root
            }

            val saved = store.updateOmiPosition(ControlPosition(.7, .8))
            val persisted = JSONObject(file.readText())

            assertEquals(ControlPosition(.7, .8), saved)
            assertEquals(1.3, persisted.getDouble("textScale"), 0.0)
            assertEquals("new", persisted.getJSONObject("omarchyTheme").getString("name"))
            assertEquals("new", persisted.getJSONObject("omarchyPeer").getString("id"))
            assertTrue(persisted.getJSONObject("extension").getBoolean("keep"))
        } finally {
            check(directory.deleteTreeNoFollow())
        }
    }

    @Test fun fullSettingsWriteCannotCommitOptimisticOmiPosition() {
        val scratch = checkNotNull(System.getenv("TMPDIR"))
        val directory = File(scratch, "omi-store-stale-write-${System.nanoTime()}")
        check(directory.mkdir())
        try {
            val file = File(directory, LauncherSettingsStore.FILE_NAME)
            file.writeText("""{"omiPos":{"dx":0.1,"dy":0.2},"omiVisible":true}""")
            val store = LauncherSettingsStore(file)
            val staleSnapshot = store.read().copy(
                omiPos = ControlPosition(.7, .8),
                omiVisible = false,
            )

            store.write(staleSnapshot)
            val persisted = JSONObject(file.readText())

            assertEquals(.1, persisted.getJSONObject("omiPos").getDouble("dx"), 0.0)
            assertEquals(.2, persisted.getJSONObject("omiPos").getDouble("dy"), 0.0)
            assertEquals(false, persisted.getBoolean("omiVisible"))
        } finally {
            check(directory.deleteTreeNoFollow())
        }
    }
}
