package cl.villagranquiroz.ohm_launcher

import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Immutable local OWL sources. No URI, executable path or external grant is persisted. */
internal class OwlWidgetStore(
    directory: File,
    private val syncDirectory: (File) -> Unit = ::syncOwlDirectory,
) {
    private val directory = directory.canonicalFile

    data class Entry(val id: String, val name: String, val size: Pair<Int, Int>?, val minSize: Pair<Int, Int>)

    @Synchronized fun importSource(input: InputStream): Entry {
        val bytes = readBounded(input)
        val source = decode(bytes)
        val program = OwlWidgetProgram.compile(source).program
        val id = id(bytes)
        val entry = entry(id, program)
        check(directory.isDirectory || directory.mkdirs()) { "No se pudo crear el catálogo OWL" }
        val target = file(id)
        if (target.exists()) {
            check(load(id) == source) { "El contenido OWL guardado no coincide con su identificador" }
            syncDirectory(directory)
            return entry
        }
        check(directory.listFiles().orEmpty().count { validId(it.name.removeSuffix(".owl")) && it.name.endsWith(".owl") } < MAX_IMPORTED) {
            "El catálogo admite hasta $MAX_IMPORTED widgets importados"
        }
        val temporary = File.createTempFile(".owl-", ".pending", directory)
        try {
            check(temporary.setReadable(false, false) && temporary.setWritable(false, false) &&
                temporary.setReadable(true, true) && temporary.setWritable(true, true)) { "No se pudo proteger el archivo OWL" }
            FileOutputStream(temporary).use { output -> output.write(bytes); output.fd.sync() }
            check(temporary.renameTo(target)) { "No se pudo guardar el widget OWL" }
            syncDirectory(directory)
        } finally { temporary.delete() }
        return entry
    }

    @Synchronized fun entries(): List<Entry> = directory.listFiles().orEmpty().asSequence()
        .filter { it.name.endsWith(".owl") && validId(it.name.removeSuffix(".owl")) }
        .sortedBy { it.name }.take(MAX_IMPORTED)
        .mapNotNull { stored -> runCatching {
            val id = stored.name.removeSuffix(".owl")
            entry(id, OwlWidgetProgram.compile(load(id)).program)
        }.getOrNull() }.toList()

    @Synchronized fun load(id: String): String {
        val stored = file(id)
        check(stored.isFile && stored.canonicalFile == stored.absoluteFile) { "Archivo OWL no disponible" }
        val bytes = stored.inputStream().use(::readBounded)
        check(OwlWidgetStore.id(bytes) == id) { "El archivo OWL no coincide con su SHA-256" }
        return decode(bytes)
    }

    @Synchronized fun installedIdForSha(sha256: String): String? {
        val candidate = "imported-${sha256.lowercase()}"
        if (!validId(candidate)) return null
        val stored = File(directory, "$candidate.owl")
        return if (stored.isFile && stored.canonicalFile == stored.absoluteFile) candidate else null
    }

    @Synchronized fun remove(id: String): Boolean {
        if (!validId(id)) return false
        val stored = file(id)
        if (!stored.isFile || stored.canonicalFile != stored.absoluteFile) return false
        val deleted = stored.delete()
        if (deleted) runCatching { syncDirectory(directory) }
        return deleted
    }

    private fun file(id: String): File {
        require(validId(id)) { "Identificador OWL inválido" }
        return File(directory, "$id.owl")
    }

    companion object {
        /** Upstream store review limit (Review.MAX_BYTES, 1 MiB). */
        const val MAX_BYTES = dev.omalauncher.widgets.market.Review.MAX_BYTES
        const val MAX_IMPORTED = 64
        fun validId(id: String): Boolean = Regex("imported-[0-9a-f]{64}").matches(id)
        fun id(bytes: ByteArray): String = "imported-" + MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        fun entry(id: String, program: dev.omalauncher.widgets.lang.Program): Entry = Entry(
            id, program.name.replace(Regex("[\\p{Cntrl}]"), " ").trim().take(120).ifBlank { "OWL" },
            program.size, program.minSize,
        )
        fun readBounded(input: InputStream): ByteArray {
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - result.size()))
                if (count < 0) break
                if (count == 0) continue
                require(result.size() + count <= MAX_BYTES) { "El archivo OWL supera 1 MiB" }
                result.write(buffer, 0, count)
            }
            return result.toByteArray()
        }
        private fun decode(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    }
}

private fun syncOwlDirectory(directory: File) {
    val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
    try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
}
