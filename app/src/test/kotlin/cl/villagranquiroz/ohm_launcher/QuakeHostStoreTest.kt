package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QuakeHostStoreTest {
    @Test fun savedHostsSurviveRecreationWithoutCredentialsOrLinkTrust() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(QuakeHostStore.PREFERENCES, 0).edit().clear().commit()
        val host = QuakeSshHost("MacBook.local", "andres", 2222, QuakeSshMode.HERDR)
        val saved = QuakeHostStore(context).save("Laptop", host)
        assertEquals(listOf(saved), QuakeHostStore(context).list())
        assertEquals(host, saved.endpoint)
        assertEquals(saved.id, QuakeHostStore(context).save("Renamed laptop", host).id)
        assertEquals("Renamed laptop", QuakeHostStore(context).list().single().name)
        QuakeHostStore(context).delete(saved.id)
        assertTrue(QuakeHostStore(context).list().isEmpty())
    }

    @Test fun corruptOrCredentialBearingMetadataCannotBeOverwrittenBySaving() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(QuakeHostStore.PREFERENCES, 0)
        val host = QuakeSshHost("host.example", "fixture", 22, QuakeSshMode.SHELL)
        for (document in listOf("not-json", "{\"schema\":2,\"hosts\":[]}",
            "{\"schema\":1,\"hosts\":[],\"password\":\"fixture-not-a-secret\"}")) {
            prefs.edit().putString("document", document).commit()
            try { QuakeHostStore(context).save("Fixture", host); fail("Overwrote invalid state") }
            catch (_: IllegalStateException) { }
            assertEquals(document, prefs.getString("document", null))
        }
    }

    @Test fun invalidNamesAndHostLimitPreserveThePreviousList() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(QuakeHostStore.PREFERENCES, 0).edit().clear().commit()
        val store = QuakeHostStore(context)
        for (index in 1..32) store.save("Host $index", QuakeSshHost("host$index.example", "fixture", 22, QuakeSshMode.SHELL))
        val before = store.list()
        for (name in listOf("", "   ", "line\nnext", "x".repeat(81))) {
            try { store.save(name, QuakeSshHost("extra.example", "fixture", 22, QuakeSshMode.SHELL)); fail("Invalid name") }
            catch (_: IllegalArgumentException) { }
        }
        try { store.save("Extra", QuakeSshHost("extra.example", "fixture", 22, QuakeSshMode.SHELL)); fail("Unbounded host list") }
        catch (_: IllegalArgumentException) { }
        assertEquals(before, store.list())
    }
}
