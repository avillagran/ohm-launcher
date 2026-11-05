package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OwlStoreClientTest {
    private val clock = """
        widget "tiny clock" {
          source now = clock every 1s
          Text { text: fmtTime(now, "HH:mm") }
        }
    """.trimIndent().toByteArray()
    private val tapping = """
        widget "tapper" {
          meta { owl: 2 }
          Terminal { command: "true" }
        }
    """.trimIndent().toByteArray()

    private fun entry(id: String, path: String, sha: String, extra: String = "") =
        """{"id":"$id","name":"${id.substringAfter('/')}","author":"${id.substringBefore('/')}","version":"1",
           "path":"$path","sha256":"$sha"$extra}"""

    private fun client(files: Map<String, ByteArray>, requests: MutableList<String> = mutableListOf()): OwlStoreClient {
        val index = """{"format":1,"widgets":[
            ${entry("ana/tiny-clock", "widgets/ana/tiny-clock/widget.owl", OwlStoreClient.sha256(clock))},
            ${entry("bo/tapper", "widgets/bo/tapper/widget.owl", OwlStoreClient.sha256(tapping))},
            ${entry("cy/shell", "widgets/cy/shell/widget.owl", OwlStoreClient.sha256(clock), ",\"commands\":[\"python3 x.py\"]")},
            ${entry("di/future", "widgets/di/future/widget.owl", OwlStoreClient.sha256(clock), ",\"owl\":99")},
            ${entry("ed/forged", "widgets/ed/forged/widget.owl", OwlStoreClient.sha256(clock))}
        ]}""".toByteArray()
        val dir = Files.createTempDirectory("owl-store-test").toFile()
        return OwlStoreClient(dir, fetch = { url, max ->
            requests += url
            val path = url.removePrefix(OwlStoreClient.BASE)
            val bytes = if (path == "index.json") index else checkNotNull(files[path]) { "404 $path" }
            require(bytes.size <= max) { "too big" }
            bytes
        })
    }

    @Test fun reportsWhatOhmCanRunAndOrdersCompatibleFirst() {
        val files = mapOf(
            "widgets/ana/tiny-clock/widget.owl" to clock,
            "widgets/bo/tapper/widget.owl" to tapping,
            "widgets/ed/forged/widget.owl" to tapping, // does not match the catalog hash
        )
        val items = client(files).items().associate { it.entry.id to it.status }

        assertEquals(OwlStoreClient.Status.Compatible, items["ana/tiny-clock"])
        assertTrue(items["bo/tapper"] is OwlStoreClient.Status.Unsupported)
        assertEquals(OwlStoreClient.Status.NeedsLinux, items["cy/shell"])
        assertEquals(OwlStoreClient.Status.NeedsNewerLauncher(99), items["di/future"])
        assertTrue(items["ed/forged"] is OwlStoreClient.Status.Failed)
        assertEquals("ana/tiny-clock", client(files).items().first().entry.id)
    }

    @Test fun reusesTheCatalogAndVerifiedSourcesFromCache() {
        val requests = mutableListOf<String>()
        val store = client(mapOf("widgets/ana/tiny-clock/widget.owl" to clock), requests)
        val entry = store.catalog().first { it.id == "ana/tiny-clock" }
        store.source(entry)
        store.source(entry)
        store.catalog()

        assertEquals(listOf("index.json", "widgets/ana/tiny-clock/widget.owl"), requests.map { it.removePrefix(OwlStoreClient.BASE) })
    }

    @Test fun rejectsPathsThatLeaveTheStore() {
        val store = client(emptyMap())
        val escaped = store.catalog().first().copy(path = "../secrets/widget.owl")
        val failure = runCatching { store.source(escaped) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(File("/").exists())
    }
}
