package app.getknit.knit.data.large

import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.random.Random

/**
 * fork B 发送侧流式封装器的纯 JVM 测试：往返、与一次性 [AttachmentCrypto.seal] 的逐字节
 * 一致性、续传跳片、边界拒绝、进度单调。
 */
class LargeFileSealerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val keys =
        ScopeCrypto.SealKeys(
            sealKey = ByteArray(32) { it.toByte() },
            nonceKey = ByteArray(32) { (it * 7).toByte() },
        )
    private val scopeId = ByteArray(16) { (it + 1).toByte() }
    private val iv = ByteArray(12) { (it * 3 + 1).toByte() }

    private fun sealer(maxFileBytes: Long = Long.MAX_VALUE) = LargeFileSealer(keys, scopeId, maxFileBytes)

    private fun randomPlain(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hex(digest: ByteArray): String = digest.joinToString("") { "%02x".format(it) }

    private fun ct(file: File): ByteArray = file.readBytes()

    @Test
    fun roundTripSealedThenChunkedRecoversPlaintext() {
        val plain = randomPlain(100_007) // 非 48 KiB 整倍：3 片，尾片短
        val file = tmp.newFile("ct")
        val stage = sealer().sealTo(ByteArrayInputStream(plain), file, iv)
        assertTrue(stage is LargeFileSealer.Stage.Sealed)
        val sealed = stage as LargeFileSealer.Stage.Sealed

        assertEquals(plain.size.toLong(), sealed.manifest.plainBytes)
        assertEquals((plain.size + 12 + 16).toLong(), sealed.manifest.sealedBytes)
        assertEquals(3, sealed.manifest.chunkTotal)
        assertEquals(hex(sha256(ct(file))), sealed.manifest.aHash)

        val chunks = sealer().chunks(file, sealed.manifest).toList()
        assertEquals(listOf(0, 1, 2), chunks.map { it.index })
        assertEquals(ScopeCrypto.SEALED_CHUNK_BYTES, chunks[0].blob.size)
        assertEquals(ScopeCrypto.SEALED_CHUNK_BYTES, chunks[1].blob.size)

        // 拼回密文，逐头开块，再过 AttachmentCrypto.open 还原明文
        val resealed = chunks.flatMap { ScopeCrypto.openChunk(keys, scopeId, it.blob).data.asList() }
        assertEquals(sealed.manifest.sealedBytes, resealed.size.toLong())
        assertEquals(sealed.manifest.aHash, hex(sha256(resealed.toByteArray())))
        val recovered = AttachmentCrypto.open(resealed.toByteArray(), sealed.key)
        assertTrue(recovered != null)
        assertTrue(plain.contentEquals(recovered))
    }

    @Test
    fun streamingSealIsByteIdenticalToAttachmentCryptoOneShot() {
        val plain = randomPlain(70_000)
        val file = tmp.newFile("ct")
        val stage = sealer().sealTo(ByteArrayInputStream(plain), file, iv)
        val sealed = stage as LargeFileSealer.Stage.Sealed

        val (oneShotIv, oneShotCt) = AesGcmOneShot.encrypt(sealed.key, plain, iv)
        assertTrue((oneShotIv + oneShotCt).contentEquals(ct(file)))
    }

    @Test
    fun resumeSkipsHeldChunksButYieldsTheRest() {
        val plain = randomPlain(200_000) // 5 片
        val file = tmp.newFile("ct")
        val sealed = sealer().sealTo(ByteArrayInputStream(plain), file, iv) as LargeFileSealer.Stage.Sealed
        assertEquals(5, sealed.manifest.chunkTotal)

        val rest = sealer().chunks(file, sealed.manifest, held = setOf(0, 2, 4)).toList()
        assertEquals(listOf(1, 3), rest.map { it.index })
        // 跳过的片读过即弃，但整圈读完的进度仍走满
        var lastDone = 0L
        sealer().chunks(file, sealed.manifest, held = setOf(0, 2, 4)) { done, total ->
            assertTrue(done >= lastDone)
            lastDone = done
            assertEquals(sealed.manifest.sealedBytes, total)
        }.forEach { _ -> }
        assertEquals(sealed.manifest.sealedBytes, lastDone)
    }

    @Test
    fun refusesEmptyAndOverLimitAndCleansTheFile() {
        val file = tmp.newFile("ct-empty")
        val stage = sealer().sealTo(ByteArrayInputStream(ByteArray(0)), file, iv)
        assertTrue(stage is LargeFileSealer.Stage.Refused)
        assertEquals(LargeFileSealer.Reason.Empty, (stage as LargeFileSealer.Stage.Refused).reason)
        assertFalse(file.exists())

        val big = tmp.newFile("ct-big")
        val over = sealer(maxFileBytes = 1024).sealTo(ByteArrayInputStream(randomPlain(2048)), big, iv)
        assertEquals(LargeFileSealer.Reason.TooLarge, (over as LargeFileSealer.Stage.Refused).reason)
        assertFalse(big.exists())
    }

    @Test
    fun chunkBudgetAtTheSixGibCeilingStaysInsideInt() {
        val plainLimit = 6L * 1024 * 1024 * 1024
        val total = LargeFileSealer.chunkTotalForPlain(plainLimit)
        assertTrue(total in 1..Int.MAX_VALUE)
        assertEquals(131_073, total)
    }

    private companion object {
        // 不再需要本地常量：线上片长取 ScopeCrypto.SEALED_CHUNK_BYTES。
    }
}

/** 测试缝：用指定 iv 走一次性 [AttachmentCrypto] 的同款加密，比字节。 */
private object AesGcmOneShot {
    fun encrypt(
        key: ByteArray,
        plain: ByteArray,
        iv: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val cipher =
            javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
                updateAAD(ByteArray(0))
            }
        return iv to cipher.doFinal(plain)
    }
}
