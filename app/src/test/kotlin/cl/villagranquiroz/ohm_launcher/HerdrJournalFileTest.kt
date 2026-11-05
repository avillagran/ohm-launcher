package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

internal enum class JvmJournalFailure { WRITE, RENAME }

/** Host-only filesystem backend; Android's Os descriptor stat is not emulated by Robolectric. */
internal class JvmHerdrJournalIo : HerdrJournalIo {
    var failAt: JvmJournalFailure? = null

    override fun read(file: File, maximumBytes: Int): ByteArray? {
        val target = file.absoluteFile.toPath()
        val parent = target.parent
        if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) return null
        check(!Files.isSymbolicLink(parent)) { "Herdr journal parent is a symbolic link" }
        check(Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) { "Herdr journal parent is not a directory" }
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return null
        check(!Files.isSymbolicLink(target)) { "Herdr journal is a symbolic link" }
        val attributes = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        check(attributes.isRegularFile) { "Herdr journal is not a regular file" }
        require(attributes.size() <= maximumBytes.toLong()) { "Herdr journal is too large" }
        val output = ByteArrayOutputStream(attributes.size().toInt())
        Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, maximumBytes + 1 - total))
                if (count < 0) break
                if (count == 0) continue
                total += count
                require(total <= maximumBytes) { "Herdr journal is too large" }
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray()
    }

    override fun writeAtomically(file: File, content: ByteArray) {
        val target = file.absoluteFile.toPath()
        val parent = target.parent
        ensureParent(parent)
        checkTarget(target)
        val temporary = Files.createTempFile(parent, ".herdr-pending-", ".tmp",
            PosixFilePermissions.asFileAttribute(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)))
        var failure: Throwable? = null
        try {
            FileOutputStream(temporary.toFile()).use { stream ->
                if (failAt == JvmJournalFailure.WRITE) {
                    val partial = (content.size / 2).coerceAtLeast(1).coerceAtMost(content.size)
                    stream.write(content, 0, partial)
                    stream.fd.sync()
                    throw IOException("Synthetic journal write failure")
                }
                stream.write(content)
                stream.fd.sync()
            }
            if (failAt == JvmJournalFailure.RENAME) throw IOException("Synthetic journal rename failure")
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (error: Throwable) {
            failure = error
        } finally {
            try {
                Files.deleteIfExists(temporary)
            } catch (cleanupError: Throwable) {
                if (failure == null) failure = cleanupError else failure!!.addSuppressed(cleanupError)
            }
        }
        failure?.let { throw it }
    }

    private fun ensureParent(parent: java.nio.file.Path) {
        if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
            check(!Files.isSymbolicLink(parent)) { "Herdr journal parent is a symbolic link" }
            check(Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) { "Herdr journal parent is not a directory" }
            return
        }
        Files.createDirectories(parent)
        check(!Files.isSymbolicLink(parent) && Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            "Herdr journal parent is not a real directory"
        }
    }

    private fun checkTarget(target: java.nio.file.Path) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
        check(!Files.isSymbolicLink(target)) { "Herdr journal is a symbolic link" }
        val attributes = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        check(attributes.isRegularFile) { "Herdr journal is not a regular file" }
    }
}

class HerdrJournalFileTest {
    private val peer = HerdrPeer("fixture-desktop", "f".repeat(64))
    private val journalRow = HerdrDelivery(peer, "d".repeat(32), "a".repeat(32), "b".repeat(32),
        "synthetic-session", "c".repeat(64), "draft", "Synthetic draft\nwith unicode: ñ")

    private fun journal(file: File, io: JvmHerdrJournalIo = JvmHerdrJournalIo()) = HerdrJournalFile(file, io)
    private fun expectFailure(block: () -> Unit) {
        assertThrows(Exception::class.java, block)
    }
    private fun temporaryFiles(directory: File) = directory.listFiles()?.filter {
        it.name.startsWith(".herdr-pending-") && it.name.endsWith(".tmp")
    }.orEmpty()

    @Test fun absentJournalLoadsEmptyAndValidRowsRoundTrip() {
        val directory = Files.createTempDirectory("herdr-journal-roundtrip-").toFile()
        try {
            val file = directory.resolve("pending.json")
            val journal = journal(file)
            assertTrue(journal.load().isEmpty())
            assertFalse(file.exists())
            journal.save(listOf(journalRow))
            assertEquals(listOf(journalRow), journal.load())
            val permissions = Files.getPosixFilePermissions(file.toPath())
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), permissions)
        } finally {
            directory.deleteTreeNoFollow()
        }
    }

    @Test fun malformedOversizedAndOverRowLimitJournalsAreRejected() {
        val directory = Files.createTempDirectory("herdr-journal-bounds-").toFile()
        try {
            val file = directory.resolve("pending.json")
            val journal = journal(file)
            file.writeText("not-json")
            expectFailure { journal.load() }
            file.writeText("[{}]")
            expectFailure { journal.load() }
            file.writeText(" ".repeat(256 * 1024 + 1))
            val oversized = assertThrows(IllegalArgumentException::class.java) { journal.load() }
            assertTrue(oversized.message.orEmpty().contains("too large"))
            file.writeText((0..HerdrStore.MAX_DELIVERIES).joinToString(prefix = "[", postfix = "]") { "{}" })
            expectFailure { journal.load() }
            expectFailure { journal.save(List(HerdrStore.MAX_DELIVERIES + 1) { journalRow }) }
            val tooLarge = List(HerdrStore.MAX_DELIVERIES) { index ->
                journalRow.copy(id = "%032x".format(index), draft = "x".repeat(8000))
            }
            expectFailure { journal.save(tooLarge) }
        } finally {
            directory.deleteTreeNoFollow()
        }
    }

    @Test fun symlinkJournalAndSymlinkParentsIncludingDanglingOnesAreRejected() {
        val directory = Files.createTempDirectory("herdr-journal-links-").toFile()
        try {
            val target = directory.resolve("target.json").apply { writeText("[]") }
            val linkedFile = directory.resolve("linked.json")
            Files.createSymbolicLink(linkedFile.toPath(), target.toPath())
            val linkedJournal = journal(linkedFile)
            expectFailure { linkedJournal.load() }
            expectFailure { linkedJournal.save(listOf(journalRow)) }
            assertEquals("[]", target.readText())

            val danglingFile = directory.resolve("dangling.json")
            Files.createSymbolicLink(danglingFile.toPath(), directory.resolve("missing.json").toPath())
            expectFailure { journal(danglingFile).load() }
            expectFailure { journal(danglingFile).save(listOf(journalRow)) }

            val realParent = directory.resolve("real-parent").apply { mkdir() }
            val parentJournal = realParent.resolve("pending.json")
            parentJournal.writeText("[]")
            val parentLink = directory.resolve("linked-parent")
            Files.createSymbolicLink(parentLink.toPath(), realParent.toPath())
            expectFailure { journal(parentLink.resolve("pending.json")).load() }
            expectFailure { journal(parentLink.resolve("pending.json")).save(listOf(journalRow)) }

            val danglingParent = directory.resolve("dangling-parent")
            Files.createSymbolicLink(danglingParent.toPath(), directory.resolve("missing-parent").toPath())
            expectFailure { journal(danglingParent.resolve("pending.json")).load() }
            expectFailure { journal(danglingParent.resolve("pending.json")).save(listOf(journalRow)) }
        } finally {
            directory.deleteTreeNoFollow()
        }
    }

    @Test fun nonRegularJournalFilesAreRejected() {
        val directory = Files.createTempDirectory("herdr-journal-nonregular-").toFile()
        try {
            val journalPath = directory.resolve("pending.json").apply { mkdir() }
            val journal = journal(journalPath)
            expectFailure { journal.load() }
            expectFailure { journal.save(listOf(journalRow)) }
        } finally {
            directory.deleteTreeNoFollow()
        }
    }

    @Test fun failedWriteAndRenamePreservePreviousBytesAndRemoveTemporaryFiles() {
        val directory = Files.createTempDirectory("herdr-journal-atomic-").toFile()
        try {
            val file = directory.resolve("pending.json")
            val io = JvmHerdrJournalIo()
            val journal = HerdrJournalFile(file, io)
            journal.save(listOf(journalRow))
            val originalBytes = file.readBytes()
            val changed = journalRow.copy(status = "unconfirmed", draft = "")
            for (failure in JvmJournalFailure.values()) {
                io.failAt = failure
                val error = assertThrows(IOException::class.java) { journal.save(listOf(changed)) }
                assertTrue(error.message.orEmpty().contains(failure.name.lowercase()))
                assertArrayEquals(originalBytes, file.readBytes())
                assertTrue(temporaryFiles(directory).isEmpty())
            }
        } finally {
            directory.deleteTreeNoFollow()
        }
    }

    @Test fun failedDurableWriteMakesHerdrStoreFailClosedWithoutChangingDiskState() {
        val directory = Files.createTempDirectory("herdr-journal-store-fail-").toFile()
        try {
            val file = directory.resolve("pending.json")
            val io = JvmHerdrJournalIo()
            val journal = HerdrJournalFile(file, io)
            journal.save(emptyList())
            val originalBytes = file.readBytes()
            val agent = HerdrAgent("a".repeat(32), "b".repeat(32), "fixture-session", "Fixture",
                "blocked", true, true, "c".repeat(64), 2)
            val instance = HerdrInstance(agent.instance, "Fixture", "#123ABC", true, false, false, listOf(agent))
            val peer = HerdrPeer("fixture-desktop", "f".repeat(64))
            val transport = Any()
            val store = HerdrStore(journal) { 0L }
            store.attach(peer, transport, "Fixture PC")
            store.apply(peer, transport, HerdrEvent.State(true, true))
            store.apply(peer, transport, HerdrEvent.Catalog(listOf(instance)))
            io.failAt = JvmJournalFailure.RENAME
            assertThrows(IOException::class.java) { store.record(peer, transport, agent, "e".repeat(32)) }
            assertFalse(store.canReply(peer, transport, agent))
            assertTrue(store.views().single().deliveries.isEmpty())
            assertArrayEquals(originalBytes, file.readBytes())
            assertTrue(temporaryFiles(directory).isEmpty())
        } finally {
            directory.deleteTreeNoFollow()
        }
    }
}
