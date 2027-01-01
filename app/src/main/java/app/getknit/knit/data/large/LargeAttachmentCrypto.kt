package app.getknit.knit.data.large

import java.io.File
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * fork B（5GB 大文件）的流式解密：把 [LargeFileSealer] 产出的 `iv ‖ ct ‖ tag` 密文文件
 * 解密到 [target] 明文文件，内存恒定（一个 64 KiB 缓冲），与 [app.getknit.knit.mesh.crypto.AttachmentCrypto.open]
 * 逐字节等价，且同样在 GCM tag 校验失败时拒绝整份明文。
 *
 * 发送方预览与接收方落盘都走这里：大文件从不以 ByteArray 形态进内存，也就不存在 2 GiB 数组上限。
 * 失败（坏 key、密文被改、文件截断）时删掉 [target] 并返回 false，绝不留下未验真的明文。
 */
object LargeAttachmentCrypto {
    const val READ_BUFFER = 64 * 1024

    fun decryptTo(
        ctFile: File,
        key: ByteArray,
        target: File,
        onProgress: (
            done: Long,
            total: Long,
        ) -> Unit = { _, _ -> },
    ): Boolean {
        val total = ctFile.length()
        if (total <= LargeFileSealer.AES_IV_BYTES.toLong() + LargeFileSealer.AES_TAG_BYTES) return false
        val iv = ByteArray(LargeFileSealer.AES_IV_BYTES)
        RandomAccessFile(ctFile, "r").use { it.read(iv) }
        val cipher =
            Cipher.getInstance(LargeFileSealer.AES_TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(LargeFileSealer.TAG_BITS, iv))
                updateAAD(ByteArray(0))
            }
        var ok = false
        try {
            RandomAccessFile(ctFile, "r").use { raf ->
                raf.seek(LargeFileSealer.AES_IV_BYTES.toLong())
                val ctBytes = total - LargeFileSealer.AES_IV_BYTES
                val buf = ByteArray(READ_BUFFER)
                var tail = ByteArray(0)
                var handled = 0L
                target.outputStream().use { out ->
                    while (true) {
                        val n = raf.read(buf)
                        if (n < 0) break
                        handled += n
                        val chunk = tail + buf.copyOf(n)
                        val toUpdate = chunk.size - LargeFileSealer.AES_TAG_BYTES
                        if (toUpdate > 0) {
                            val plain = cipher.update(chunk, 0, toUpdate)
                            if (plain != null && plain.isNotEmpty()) out.write(plain)
                            tail = chunk.copyOfRange(toUpdate, chunk.size)
                        } else {
                            tail = chunk
                        }
                        onProgress(handled, ctBytes)
                    }
                    // doFinal verifies the 16-byte GCM tag; a bad key or a single flipped bit throws here.
                    val last = cipher.doFinal(tail)
                    if (last.isNotEmpty()) out.write(last)
                    ok = handled == ctBytes && tail.size == LargeFileSealer.AES_TAG_BYTES
                }
            }
        } catch (_: Exception) {
            ok = false
        } finally {
            if (!ok) target.delete()
        }
        return ok
    }
}
