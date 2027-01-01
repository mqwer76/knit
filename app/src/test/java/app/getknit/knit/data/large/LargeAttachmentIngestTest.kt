package app.getknit.knit.data.large

import app.getknit.knit.mesh.crypto.AttachmentCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * fork B 发送入口内核：流式 ingest → 内容寻址落库 → 流式验真解密；以及不可绕过的两道安全边界。
 */
class LargeAttachmentIngestTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = LargeBlobStore(tmp.newFolder("large"))

    private fun random(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

    @Test
    fun ingestStoresCiphertextAndStreamDecryptRecoversPlaintext() {
        val plain = random(9 * 1024 * 1024 + 37) // 超过 8 MiB 内存上限
        val s = store()
        val ingest = LargeAttachmentIngest(s)
        var last = 0L
        val result =
            ingest.ingest(ByteArrayInputStream(plain), name = "movie.mkv", mime = "video/x-matroska") { done, ceiling ->
                assertTrue(done >= last)
                last = done
                assertEquals(6L * 1024 * 1024 * 1024, ceiling)
            }
        assertTrue(result is LargeAttachmentIngest.Result.Ok)
        val d = (result as LargeAttachmentIngest.Result.Ok).descriptor
        assertEquals(plain.size.toLong(), d.plainBytes)
        assertEquals(plain.size + 28L, d.sealedBytes)
        assertEquals(LargeFileSealer.chunkTotalForPlain(plain.size.toLong()), d.chunkTotal)
        assertEquals("movie.mkv", d.name)
        assertEquals("video/x-matroska", d.mime)
        assertEquals(plain.size.toLong(), last)
        assertTrue(s.exists(d.aHash))
        assertEquals(d.aHash, LargeBlobStore.sha256File(s.path(d.aHash)))

        val key = Base64.getDecoder().decode(d.keyB64)
        assertEquals(32, key.size)
        val out = File(tmp.root, "recovered")
        assertTrue(LargeAttachmentCrypto.decryptTo(s.path(d.aHash), key, out))
        assertEquals(plain.size.toLong(), out.length())
        // 常量内存地流式解密，逐字节等于原文件
        org.junit.Assert.assertArrayEquals(plain, out.readBytes())
    }

    @Test
    fun keyAndLayoutMatchAttachmentCryptoOneShot() {
        val plain = random(70_000)
        val s = store()
        val d = (LargeAttachmentIngest(s).ingest(ByteArrayInputStream(plain), "doc.bin", "application/octet-stream") as LargeAttachmentIngest.Result.Ok).descriptor
        val stored = s.path(d.aHash).readBytes()
        assertArrayEquals(plain, AttachmentCrypto.open(stored, Base64.getDecoder().decode(d.keyB64)))
    }

    @Test
    fun refusesEmptyOversizeInstallableAndImages() {
        val s = store()
        val ingest = LargeAttachmentIngest(s)

        assertEquals(
            LargeAttachmentIngest.Reason.Empty,
            (ingest.ingest(ByteArrayInputStream(ByteArray(0)), "x.bin", null) as LargeAttachmentIngest.Result.Refused).reason,
        )
        assertEquals(
            LargeAttachmentIngest.Reason.TooLarge,
            (LargeAttachmentIngest(s, maxFileBytes = 1024L).ingest(ByteArrayInputStream(random(2048)), "x.bin", null) as LargeAttachmentIngest.Result.Refused).reason,
        )
        assertEquals(
            LargeAttachmentIngest.Reason.Installable,
            (ingest.ingest(ByteArrayInputStream(random(64)), "setup.apk", "application/vnd.android.package-archive") as LargeAttachmentIngest.Result.Refused).reason,
        )
        assertEquals(
            LargeAttachmentIngest.Reason.ImageMustBeScreened,
            (ingest.ingest(ByteArrayInputStream(random(64)), "photo.jpg", "image/jpeg") as LargeAttachmentIngest.Result.Refused).reason,
        )
        assertEquals(0, s.dir.listFiles { f -> f.isFile }?.size ?: 0)
    }

    @Test
    fun decryptRejectsWrongKeyAndTamperedCiphertextAndDeletesOutput() {
        val plain = random(120_000)
        val s = store()
        val d = (LargeAttachmentIngest(s).ingest(ByteArrayInputStream(plain), "doc.bin", null) as LargeAttachmentIngest.Result.Ok).descriptor
        val key = Base64.getDecoder().decode(d.keyB64)

        val out1 = File(tmp.root, "bad-key")
        assertFalse(LargeAttachmentCrypto.decryptTo(s.path(d.aHash), ByteArray(32), out1))
        assertFalse(out1.exists())

        // 翻转密文正文的一位：GCM tag 必挂，不留下任何明文
        val ct = s.path(d.aHash).readBytes()
        ct[ct.size / 2] = (ct[ct.size / 2].toInt() xor 1).toByte()
        val tampered = File(tmp.root, "tampered")
        tampered.writeBytes(ct)
        val out2 = File(tmp.root, "bad-ct")
        assertFalse(LargeAttachmentCrypto.decryptTo(tampered, key, out2))
        assertFalse(out2.exists())
    }
}
