package app.getknit.knit.mesh.spool

import app.getknit.knit.data.large.LargeBlobStore
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.sha256Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import kotlin.random.Random

/** Disk-backed reassembly for attachments past the 8 MiB in-memory ceiling. */
class DiskAssemblyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** Five 48 KiB chunks + a short tail: the shape of a > 8 MiB attachment's final window. */
    private fun ciphertext(): ByteArray {
        val chunk = ScopeCrypto.ATTACH_CHUNK_BYTES
        return ByteArray(chunk * ScopeAttachments.INLINE_MAX_CHUNKS + 1000).also { SecureRandom().nextBytes(it) }
    }

    @Test
    fun outOfOrderPutsReassembleToTheHashedAttachment() {
        val bytes = ciphertext()
        val aHash = sha256Hex(bytes)
        val total = ScopeAttachments.chunkCount(bytes.size.toLong())
        assertTrue(total > ScopeAttachments.INLINE_MAX_CHUNKS)

        val scratch = tmp.newFile("work")
        val target = File(tmp.root, "final")
        val assembly = ScopeAttachments.DiskAssembly(aHash, total, scratch)
        val indices = (0 until total).toList().shuffled(Random(7))
        for (i in indices) {
            assertTrue(assembly.put(i, ScopeAttachments.sliceAt(bytes, i)))
        }
        assertTrue(assembly.isComplete())
        assertEquals(total, assembly.held.size)
        assertEquals(bytes.size.toLong(), assembly.bytes)
        assertTrue(assembly.finishTo(target))
        assertEquals(bytes.size.toLong(), target.length())
        assertEquals(aHash, LargeBlobStore.sha256File(target))
        assertFalse(scratch.exists())
    }

    @Test
    fun rejectsDuplicatesShortInteriorChunksAndBounds() {
        val bytes = ciphertext()
        val aHash = sha256Hex(bytes)
        val total = ScopeAttachments.chunkCount(bytes.size.toLong())
        val scratch = tmp.newFile("work")
        val assembly = ScopeAttachments.DiskAssembly(aHash, total, scratch)
        val full = ScopeAttachments.sliceAt(bytes, 0)

        assertTrue(assembly.put(0, full))
        assertFalse(assembly.put(0, full)) // duplicate
        assertFalse(assembly.put(-1, full))
        assertFalse(assembly.put(total, full))
        assertFalse(assembly.put(1, ByteArray(100))) // short interior
        assertFalse(assembly.put(1, ByteArray(ScopeCrypto.ATTACH_CHUNK_BYTES + 1)))
        assertFalse(assembly.finishTo(File(tmp.root, "too-early")))
        assertEquals(setOf(0), assembly.held)
        assembly.delete()
        assertFalse(scratch.exists())
    }

    @Test
    fun rejectsCorruptedBytesWhoseHashDoesNotMatchTheAddress() {
        val bytes = ciphertext()
        val wrongHash = "00".repeat(32)
        val total = ScopeAttachments.chunkCount(bytes.size.toLong())
        val assembly = ScopeAttachments.DiskAssembly(wrongHash, total, tmp.newFile("work"))
        for (i in 0 until total) assertTrue(assembly.put(i, ScopeAttachments.sliceAt(bytes, i)))
        val target = File(tmp.root, "bad")
        assertFalse(assembly.finishTo(target))
        assertFalse(target.exists())
    }

    @Test
    fun inlineSizedTotalIsRejectedHere() {
        assertThrows(IllegalArgumentException::class.java) {
            ScopeAttachments.DiskAssembly("00".repeat(32), ScopeAttachments.INLINE_MAX_CHUNKS, tmp.newFile("work-a"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScopeAttachments.DiskAssembly("00".repeat(32), ScopeAttachments.MAX_CHUNKS + 1, tmp.newFile("work-b"))
        }
    }
}
