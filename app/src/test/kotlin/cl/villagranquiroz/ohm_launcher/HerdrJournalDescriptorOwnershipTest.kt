package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream

class HerdrJournalDescriptorOwnershipTest {
    @Test fun negativeBoundStillClosesTheOwnedDescriptorBeforeFailing() {
        var closeCalls = 0
        var statCalls = 0
        var streamOpens = 0
        val failure = assertThrows(IllegalArgumentException::class.java) {
            AndroidHerdrJournalIo.readOpenedDescriptor(
                descriptor = FileDescriptor(),
                maximumBytes = -1,
                openedSize = { statCalls++; 0L },
                openStream = {
                    streamOpens++
                    ByteArrayInputStream(ByteArray(0))
                },
                closeDescriptor = { closeCalls++ },
            )
        }

        assertEquals("Failed requirement.", failure.message)
        assertEquals(0, statCalls)
        assertEquals(0, streamOpens)
        assertEquals(1, closeCalls)
    }

    @Test fun successfulReadClosesTheDescriptorOpenedByItsOwner() {
        var closeCalls = 0
        val bytes = AndroidHerdrJournalIo.readOpenedDescriptor(
            descriptor = FileDescriptor(),
            maximumBytes = 16,
            openedSize = { 2L },
            openStream = { ByteArrayInputStream("[]".toByteArray()) },
            closeDescriptor = { closeCalls++ },
        )

        assertArrayEquals("[]".toByteArray(), bytes)
        assertEquals(1, closeCalls)
    }

    @Test fun streamReadFailureStillClosesTheDescriptorOpenedByItsOwner() {
        var closeCalls = 0
        val failure = assertThrows(IOException::class.java) {
            AndroidHerdrJournalIo.readOpenedDescriptor(
                descriptor = FileDescriptor(),
                maximumBytes = 16,
                openedSize = { 1L },
                openStream = {
                    object : InputStream() {
                        override fun read(): Int = throw IOException("Synthetic read failure")
                    }
                },
                closeDescriptor = { closeCalls++ },
            )
        }

        assertEquals("Synthetic read failure", failure.message)
        assertEquals(1, closeCalls)
    }

    @Test fun descriptorValidationFailureStillClosesBeforeStreamCreation() {
        var closeCalls = 0
        var streamOpens = 0
        val failure = assertThrows(IOException::class.java) {
            AndroidHerdrJournalIo.readOpenedDescriptor(
                descriptor = FileDescriptor(),
                maximumBytes = 16,
                openedSize = { throw IOException("Synthetic fstat failure") },
                openStream = {
                    streamOpens++
                    ByteArrayInputStream(ByteArray(0))
                },
                closeDescriptor = { closeCalls++ },
            )
        }

        assertEquals("Synthetic fstat failure", failure.message)
        assertEquals(0, streamOpens)
        assertEquals(1, closeCalls)
    }

    @Test fun descriptorCloseFailureIsSuppressedBehindTheReadFailure() {
        var closeCalls = 0
        val readFailure = IOException("Synthetic fstat failure")
        val closeFailure = IOException("Synthetic close failure")
        val thrown = assertThrows(IOException::class.java) {
            AndroidHerdrJournalIo.readOpenedDescriptor(
                descriptor = FileDescriptor(),
                maximumBytes = 16,
                openedSize = { throw readFailure },
                openStream = { error("Stream must not be opened") },
                closeDescriptor = {
                    closeCalls++
                    throw closeFailure
                },
            )
        }

        assertSame(readFailure, thrown)
        assertArrayEquals(arrayOf(closeFailure), thrown.suppressed)
        assertEquals(1, closeCalls)
    }

    @Test fun failedWriterPrecommitCloseIsNotRepeatedByFailureCleanup() {
        val descriptor = FileDescriptor()
        val closeFailure = IOException("Synthetic writer close failure")
        val repeatedCloseFailure = IOException("Synthetic repeated writer close")
        var closeCalls = 0
        val owner = HerdrJournalWriteDescriptorOwner {
            assertSame(descriptor, it)
            closeCalls++
            throw if (closeCalls == 1) closeFailure else repeatedCloseFailure
        }
        owner.own(descriptor)

        val thrown = assertThrows(IOException::class.java) { owner.closeBeforeCommit() }
        val finalFailure = owner.closeDuringCleanup(thrown)

        assertSame(closeFailure, thrown)
        assertSame(closeFailure, finalFailure)
        assertEquals(1, closeCalls)
        assertTrue(thrown.suppressed.isEmpty())
        assertEquals(false, owner.isOpen)
    }

    @Test fun writerCloseDuringCleanupIsSuppressedBehindAnEarlierWriteFailure() {
        val descriptor = FileDescriptor()
        val writeFailure = IOException("Synthetic writer write failure")
        val closeFailure = IOException("Synthetic writer close failure")
        var closeCalls = 0
        val owner = HerdrJournalWriteDescriptorOwner {
            assertSame(descriptor, it)
            closeCalls++
            throw closeFailure
        }
        owner.own(descriptor)

        val finalFailure = owner.closeDuringCleanup(writeFailure)

        assertSame(writeFailure, finalFailure)
        assertArrayEquals(arrayOf(closeFailure), writeFailure.suppressed)
        assertEquals(1, closeCalls)
        assertEquals(false, owner.isOpen)
    }

    @Test fun successfulWriterPrecommitCloseRelinquishesOwnershipBeforeCleanup() {
        val descriptor = FileDescriptor()
        var closeCalls = 0
        val owner = HerdrJournalWriteDescriptorOwner {
            assertSame(descriptor, it)
            closeCalls++
        }
        owner.own(descriptor)

        owner.closeBeforeCommit()
        val finalFailure = owner.closeDuringCleanup(null)

        assertEquals(null, finalFailure)
        assertEquals(1, closeCalls)
        assertEquals(false, owner.isOpen)
    }
}
