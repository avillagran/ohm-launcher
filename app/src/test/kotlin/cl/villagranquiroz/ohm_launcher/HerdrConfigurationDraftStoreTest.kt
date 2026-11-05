package cl.villagranquiroz.ohm_launcher

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HerdrConfigurationDraftStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    @Test fun enforcesRegistryNameBoundAndMaximumDraftCount() {
        val store=HerdrConfigurationDraftStore(context)
        val sixty="N".repeat(60)
        assertEquals(sixty,store.saveDraft(null,sixty,"#aBc123").name)
        assertThrows(IllegalArgumentException::class.java) { store.saveDraft(null,sixty+"N","#aBc123") }
        repeat(31) { store.saveDraft(null,"Draft $it","#aBc123") }
        assertEquals(32,store.listDrafts().size)
        assertThrows(IllegalArgumentException::class.java) { store.saveDraft(null,"Extra","#aBc123") }
        assertEquals("#aBc123",store.listDrafts().first().color)
    }
    @Test fun corruptSchemaAndUnknownFieldsFailClosed() {
        val prefs=context.getSharedPreferences(HerdrConfigurationDraftStore.PREFERENCES,Context.MODE_PRIVATE)
        prefs.edit().putString("document", "{\"schema\":99,\"drafts\":[]}").commit()
        assertThrows(IllegalStateException::class.java) { HerdrConfigurationDraftStore(context).listDrafts() }
        prefs.edit().putString("document", "{\"schema\":1,\"drafts\":[],\"extra\":true}").commit()
        assertThrows(IllegalStateException::class.java) { HerdrConfigurationDraftStore(context).listDrafts() }
    }
    @Test fun persistsStableIdsAndIncrementsRevisionOnlyWhenValuesChange() {
        val store=HerdrConfigurationDraftStore(context)
        val first=store.saveDraft(null,"Local","#123ABC")
        assertEquals(1,first.revision)
        assertEquals(first,store.saveDraft(first.draftId,"Local","#123ABC"))
        val changed=store.saveDraft(first.draftId,"Updated","#123ABC")
        assertEquals(2,changed.revision)
        assertEquals(changed,HerdrConfigurationDraftStore(context).listDrafts().single())
    }
    @Test fun validatesWithoutMutatingAndRejectsUnknownIds() {
        val store=HerdrConfigurationDraftStore(context)
        assertThrows(IllegalArgumentException::class.java) { store.saveDraft(null,"  ","#123ABC") }
        assertThrows(IllegalArgumentException::class.java) { store.saveDraft(null,"Valid","red") }
        assertTrue(store.listDrafts().isEmpty())
        assertThrows(IllegalArgumentException::class.java) { store.saveDraft("00000000-0000-0000-0000-000000000000","A","#123ABC") }
    }
    @Test fun deletesOnlySelectedDraft() {
        val store=HerdrConfigurationDraftStore(context)
        val a=store.saveDraft(null,"A","#123ABC"); val b=store.saveDraft(null,"B","#abcdef")
        store.deleteDraft(a.draftId); assertEquals(listOf(b),store.listDrafts())
    }
}
