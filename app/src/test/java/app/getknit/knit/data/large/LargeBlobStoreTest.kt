package app.getknit.knit.data.large

import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom

/** The disk ciphertext repository and the random-access chunk sealer a resumed upload needs. */
class LargeBlobStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val keys =
        ScopeCrypto.SealKeys(
            sealKey = ByteArray(32) { it.toByte() },
            nonceKey = ByteArray(32) { (it * 11).toByte() },
        )
    private val scopeId = ByteArray(16) { (it + 2).toByte() }
    private val iv = ByteArray(12) { (it * 5 + 1).toByte() }

    @Test
    fun saveVerifiesHashAndServesStreamingReads() {
        val plain = ByteArray(300_000).also { SecureRandom().nextBytes(it) }
        val staging = tmp.newFile("stage")
        val stage = LargeFileSealer(keys, scopeId).sealTo(ByteArrayInputStream(plain), staging, iv)
        assertTrue(stage is LargeFileSealer.Stage.Sealed)
        val sealed = stage as LargeFileSealer.Stage.Sealed

        val store = LargeBlobStore(tmp.newFolder("large"))
        assertFalse(store.exists(sealed.manifest.aHash))
        assertNull(store.open(sealed.manifest.aHash))

        val stored = store.save(sealed.manifest.aHash, staging)
        assertTrue(store.exists(sealed.manifest.aHash))
        assertEquals(sealed.manifest.aHash, LargeBlobStore.sha256File(stored))
        assertFalse(staging.exists())
        val bytes = store.open(sealed.manifest.aHash)?.use { it.readBytes() }
        assertNotNull(bytes)
        assertArrayEquals(stored.readBytes(), bytes)

        assertTrue(store.delete(sealed.manifest.aHash))
        assertFalse(store.exists(sealed.manifest.aHash))
    }

    @Test
    fun saveRefusesMismatchedHashAndDropsTheSource() {
        val staging = tmp.newFile("bad")
        staging.writeBytes(ByteArray(1024) { 0x42 })
        val store = LargeBlobStore(tmp.newFolder("large"))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            store.save("00".repeat(32), staging)
        }
        assertFalse(staging.exists())
    }

    @Test
    fun randomAccessChunkSealMatchesTheSequentialRun() {
        val plain = ByteArray(200_000).also { SecureRandom().nextBytes(it) } // 5 片
        val ctFile = tmp.newFile("ct")
        val sealer = LargeFileSealer(keys, scopeId)
        val sealed = sealer.sealTo(ByteArrayInputStream(plain), ctFile, iv) as LargeFileSealer.Stage.Sealed
        val manifest = sealed.manifest
        assertEquals(5, manifest.chunkTotal)

        val sequential = sealer.chunks(ctFile, manifest).toList()
        for (chunk in sequential) {
            val direct =
                LargeFileSealer.sealedChunkAt(ctFile, manifest.aHash, chunk.index, manifest.chunkTotal, keys, scopeId)
            assertArrayEquals("chunk ${chunk.index}", chunk.blob, direct)
        }
    }
}
