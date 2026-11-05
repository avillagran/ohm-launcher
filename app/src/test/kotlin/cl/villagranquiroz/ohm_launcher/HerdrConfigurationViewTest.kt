package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class HerdrConfigurationViewTest {
    private fun leaves(root: View): List<View> = if (root is ViewGroup) (0 until root.childCount).flatMap { leaves(root.getChildAt(it)) } else listOf(root)
    private fun button(view: HerdrConfigurationView, text: String) = leaves(view).filterIsInstance<Button>().first { it.text.toString() == text }
    private fun input(view: HerdrConfigurationView, hint: String) = leaves(view).filterIsInstance<EditText>().first { it.hint.toString() == hint }
    private fun text(view: HerdrConfigurationView, value: String) = leaves(view).filterIsInstance<TextView>().firstOrNull { it.text.toString() == value }
    private fun fixture(): Pair<Activity, HerdrConfigurationDraftStore> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        return activity to HerdrConfigurationDraftStore(activity)
    }

    @Test fun savedDraftsReloadInASecondViewAndShowLocalUnsyncedState() {
        val (activity, store) = fixture()
        try {
            store.saveDraft(null, "Studio", "#123ABC")
            val view = HerdrConfigurationView(activity, store)
            assertNotNull(text(view, "Studio"))
            assertNotNull(text(view, activity.getString(R.string.herdr_config_local_unsynced)))
        } finally { activity.finish() }
    }

    @Test fun addThenEditSelectedUpdatesOnlyThatDraft() {
        val (activity, store) = fixture()
        try {
            val view = HerdrConfigurationView(activity, store)
            button(view, activity.getString(R.string.herdr_config_add)).performClick()
            input(view, activity.getString(R.string.herdr_config_name_hint)).setText("Studio")
            input(view, activity.getString(R.string.herdr_config_color_hint)).setText("#123ABC")
            button(view, activity.getString(R.string.herdr_config_save)).performClick()
            val original = store.listDrafts().single()
            val savedFeedback = text(view, activity.getString(R.string.herdr_config_saved))
            assertNotNull(savedFeedback)
            assertEquals(View.VISIBLE, savedFeedback?.visibility)
            assertEquals("Studio", original.name)
            button(view, "Studio").performClick()
            button(view, activity.getString(R.string.herdr_config_edit)).performClick()
            input(view, activity.getString(R.string.herdr_config_name_hint)).setText("Studio 2")
            button(view, activity.getString(R.string.herdr_config_save)).performClick()
            assertEquals(listOf(original.draftId), store.listDrafts().map { it.draftId })
            assertEquals("Studio 2", store.listDrafts().single().name)
            assertEquals(2L, store.listDrafts().single().revision)
        } finally { activity.finish() }
    }

    @Test fun invalidInputShowsLocalizedErrorAndPreservesExistingDrafts() {
        val (activity, store) = fixture()
        try {
            val existing = store.saveDraft(null, "Keep", "#123ABC")
            val view = HerdrConfigurationView(activity, store)
            button(view, activity.getString(R.string.herdr_config_add)).performClick()
            input(view, activity.getString(R.string.herdr_config_name_hint)).setText("New")
            input(view, activity.getString(R.string.herdr_config_color_hint)).setText("blue")
            button(view, activity.getString(R.string.herdr_config_save)).performClick()
            assertEquals(listOf(existing), store.listDrafts())
            assertNotNull(text(view, activity.getString(R.string.herdr_config_validation_error)))
        } finally { activity.finish() }
    }

    @Test fun deleteRemovesOnlyTheSelectedDraft() {
        val (activity, store) = fixture()
        try {
            val first = store.saveDraft(null, "First", "#123ABC")
            val second = store.saveDraft(null, "Second", "#654321")
            val view = HerdrConfigurationView(activity, store)
            button(view, "Second").performClick()
            button(view, activity.getString(R.string.herdr_config_delete)).performClick()
            assertEquals(listOf(first), store.listDrafts())
        } finally { activity.finish() }
    }

    @Test fun savesExactHumanTextWithoutTrimming() {
        val (activity, store) = fixture()
        try {
            val view = HerdrConfigurationView(activity, store)
            button(view, activity.getString(R.string.herdr_config_add)).performClick()
            input(view, activity.getString(R.string.herdr_config_name_hint)).setText(" Studio ")
            input(view, activity.getString(R.string.herdr_config_color_hint)).setText("#aBc123")
            button(view, activity.getString(R.string.herdr_config_save)).performClick()
            assertEquals(" Studio ", store.listDrafts().single().name)
            assertEquals("#aBc123", store.listDrafts().single().color)
        } finally { activity.finish() }
    }

    @Test fun openingCorruptStorageShowsErrorWithoutReplacingIt() {
        val (activity, store) = fixture()
        try {
            val prefs = activity.getSharedPreferences(HerdrConfigurationDraftStore.PREFERENCES, android.content.Context.MODE_PRIVATE)
            val corrupt = "{\"schema\":99,\"drafts\":[]}"
            prefs.edit().putString("document", corrupt).commit()
            val view = HerdrConfigurationView(activity, store)
            assertEquals(View.VISIBLE, text(view, activity.getString(R.string.herdr_config_validation_error))?.visibility)
            assertEquals(corrupt, prefs.getString("document", null))
        } finally { activity.finish() }
    }

    @Test fun missingThemeGeometryUsesSquareOmarchySurface() {
        val (activity, store) = fixture()
        try {
            OmarchyThemeShapeState.apply(null)
            val view = HerdrConfigurationView(activity, store)
            val status = text(view, activity.getString(R.string.herdr_config_local_unsynced))!!
            assertEquals(0f, (status.background as android.graphics.drawable.GradientDrawable).cornerRadius, 0f)
        } finally { activity.finish() }
    }

    @Test fun englishAndSpanishResolveAndAllNineteenLocaleFilesHaveIdenticalKeys() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val keys = setOf("herdr_config_title", "herdr_config_description", "herdr_config_add", "herdr_config_edit", "herdr_config_delete", "herdr_config_save", "herdr_config_cancel", "herdr_config_name", "herdr_config_color", "herdr_config_name_hint", "herdr_config_color_hint", "herdr_config_local_unsynced", "herdr_config_empty", "herdr_config_select_first", "herdr_config_validation_error", "herdr_config_saved", "herdr_config_deleted")
        try {
            for (key in keys) assertTrue("English resource must resolve: $key", activity.resources.getIdentifier(key, "string", activity.packageName) != 0)
            val config = android.content.res.Configuration(activity.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("es")) }
            val spanish = activity.createConfigurationContext(config)
            for (key in keys) assertTrue("Spanish resource must resolve: $key", spanish.resources.getIdentifier(key, "string", activity.packageName) != 0)
            val root = File("src/main/res")
            val localeDirs = root.listFiles { f -> f.isDirectory && (f.name == "values" || (f.name.startsWith("values-") && !f.name.matches(Regex("values-v\\d+")))) }.orEmpty()
            assertEquals(19, localeDirs.size)
            val sets = localeDirs.associate { dir ->
                val file = File(dir, "herdr_configuration.xml")
                assertTrue("Missing ${file.path}", file.isFile)
                val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                dir.name to (0 until doc.getElementsByTagName("string").length).map { i -> doc.getElementsByTagName("string").item(i).attributes.getNamedItem("name").nodeValue }.toSet()
            }
            assertTrue("Locale resource key sets differ: $sets", sets.values.all { it == keys })
        } finally { activity.finish() }
    }
}
