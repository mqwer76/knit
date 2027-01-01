package app.getknit.knit.data.large

import app.getknit.knit.mesh.isValidBlobHash
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * fork B（5GB 大文件）的磁盘附件仓库：内容寻址的 `iv ‖ ct ‖ tag` 密文文件落在专属目录里，
 * 不进 Room `blobs` 表（其 `size: Int` 与内存 ByteArray 装不下 6 GiB）。
 *
 * 命名与校验沿用现有协议：[aHash] 就是线上 `attachmentHash`（整包密文的 SHA-256），
 * 与 [app.getknit.knit.mesh.crypto.AttachmentCrypto] 解密用的 key 配对；本仓库只管密文文件，
 * 密钥仍随加密消息体走，文件名不泄露内容。
 *
 * 发送侧：[LargeFileSealer.sealTo] 把密文写进临时文件，[save] 校验哈希后移入本仓库；
 * 上传时由 [LargeFileSealer.sealedChunkAt] 按索引随机读取并封装。
 * 接收侧：[app.getknit.knit.mesh.spool.ScopeAttachments.DiskAssembly] 拼好密文后 [save] 落库。
 */
class LargeBlobStore(
    val dir: File,
) {
    init {
        dir.mkdirs()
        require(dir.isDirectory) { "large blob directory unusable: $dir" }
    }

    /** 密文文件的落点：64 位小写 hex + `.bin`。 */
    fun path(aHash: String): File {
        require(isValidBlobHash(aHash)) { "malformed attachment hash" }
        return File(dir, "$aHash.bin")
    }

    fun exists(aHash: String): Boolean = path(aHash).isFile

    /**
     * Moves a locally produced ciphertext [source] into the store under [aHash], after verifying
     * that its SHA-256 really is [aHash] (the same content-address proof `Assembly` performs).
     * Returns the stored file; deletes [source] on failure. When the store already holds [aHash],
     * the existing file wins (content-addressed dedup) and [source] is discarded.
     */
    fun save(
        aHash: String,
        source: File,
    ): File {
        val target = path(aHash)
        if (!source.isFile || sha256File(source) != aHash) {
            source.delete()
            throw IllegalArgumentException("ciphertext does not hash to $aHash")
        }
        if (target.isFile) {
            source.delete()
            return target
        }
        // Rename is O(1) on the same filesystem; a copy handles a temp file on another mount.
        if (!source.renameTo(target)) {
            source.copyTo(target)
            source.delete()
        }
        return target
    }

    /** Opens the stored ciphertext for streaming decryption; null when absent. */
    fun open(aHash: String): InputStream? = path(aHash).takeIf { it.isFile }?.let { FileInputStream(it) }

    fun delete(aHash: String): Boolean = path(aHash).delete()

    companion object {
        /** Incremental SHA-256 of a file of any size (constant heap). */
        fun sha256File(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
