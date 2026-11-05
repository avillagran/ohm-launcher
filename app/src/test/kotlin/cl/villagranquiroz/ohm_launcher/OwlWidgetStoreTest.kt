package cl.villagranquiroz.ohm_launcher

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.CharacterCodingException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OwlWidgetStoreTest {
    @get:Rule val temporary = TemporaryFolder(File("/var/tmp/ohm-owl-store-tests").apply { mkdirs() })
    private fun store() = OwlWidgetStore(File(temporary.root, "imported"), syncDirectory = {})
    private fun source(name: String = "Imported clock") = """widget "$name" {
        size: 4x3; minSize: 2x2
        source now = clock every 1s
        Column { Text { text: fmtTime(now, "HH:mm") } }
    }""".trimIndent()

    @Test fun importPersistsByHashAndRecreatedStoreRetainsMetadataAndSource() {
        val text = source()
        val imported = store().importSource(text.byteInputStream())
        assertEquals("Imported clock", imported.name)
        assertEquals(4 to 3, imported.size)
        assertEquals(2 to 2, imported.minSize)
        assertTrue(OwlWidgetStore.validId(imported.id))
        assertEquals(OwlWidgetStore.id(text.toByteArray()), imported.id)
        val recreated = store()
        assertEquals(listOf(imported), recreated.entries())
        assertEquals(text, recreated.load(imported.id))
        assertEquals(listOf("${imported.id}.owl"), File(temporary.root, "imported").list()!!.toList())
    }

    @Test fun sameFileIsIdempotentAndDoesNotReplaceAnUnrelatedImport() {
        val first = store().importSource(source().byteInputStream())
        val other = store().importSource(source("Other clock").byteInputStream())
        assertEquals(first, store().importSource(source().byteInputStream()))
        assertEquals(setOf(first.id, other.id), store().entries().map { it.id }.toSet())
    }

    @Test fun invalidUtf8OversizedAndInvalidSyntaxPublishNothing() {
        assertThrows(CharacterCodingException::class.java) {
            store().importSource(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store().importSource(ByteArrayInputStream(ByteArray(OwlWidgetStore.MAX_BYTES + 1)))
        }
        assertThrows(RuntimeException::class.java) { store().importSource("not a widget {".byteInputStream()) }
        assertTrue(store().entries().isEmpty())
        assertFalse(File(temporary.root, "imported").exists())
    }

    @Test fun unsupportedCapabilityExplainsWhatIsMissingBeforePublication() {
        val failure = assertThrows(OwlWidgetCapabilityException::class.java) {
            store().importSource("""widget "Files" { meta { owl: 4 }; source x = file("~/synthetic"); Text { text: x } }""".byteInputStream())
        }
        assertEquals("Linux/comandos", failure.capability)
        assertFalse(File(temporary.root, "imported").exists())
    }

    @Test fun modifiedContentCannotBeLoadedOrListedAsTheOldHash() {
        val imported = store().importSource(source().byteInputStream())
        File(temporary.root, "imported/${imported.id}.owl").writeText(source("Altered"))
        assertThrows(IllegalStateException::class.java) { store().load(imported.id) }
        assertTrue(store().entries().isEmpty())
        for (id in listOf("../clock", "clock.owl", "imported-" + "A".repeat(64), "/clock")) {
            assertThrows(IllegalArgumentException::class.java) { store().load(id) }
        }
    }

    @Test fun publicationSyncsTheDirectoryAndDuplicateImportRetriesDurability() {
        var syncs = 0
        val store = OwlWidgetStore(File(temporary.root, "imported"), syncDirectory = { syncs++ })
        val imported = store.importSource(source().byteInputStream())
        store.importSource(source().byteInputStream())
        assertEquals(2, syncs)
        assertEquals(listOf(imported), store.entries())
    }
}
