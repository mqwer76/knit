package app.getknit.knit.data.large

import app.getknit.knit.data.FileTypes
import app.getknit.knit.data.LargeTransferPolicy
import app.getknit.knit.mesh.protocol.AttachmentName
import java.io.File
import java.io.InputStream
import java.util.Base64

/**
 * fork B（5GB 大文件）的发送入口内核：把一个超过 [LargeTransferPolicy.INLINE_LIMIT_BYTES] 的文件
 * **流式**加密、按内容哈希落进 [LargeBlobStore]，产出可直接填进 [app.getknit.knit.mesh.crypto.MessageContent]
 * 既有字段（[Descriptor.aHash] → `attachmentHash`、[Descriptor.keyB64] → `attachmentKey`、
 * [Descriptor.plainBytes] → `attachmentSize`）的清单——消息协议无需新增字段。
 *
 * 密钥仍是单次随机的 AES-256-GCM key（[app.getknit.knit.mesh.crypto.AttachmentCrypto] 同款单层加密），
 * 不叠中间层；密文文件就是 `iv ‖ ct ‖ tag`，接收侧 [LargeAttachmentCrypto.decryptTo] 流式验真解密，
 * spool 侧由 [ScopeSync] 以 48 KiB 分块搬运。全程只有常量级内存。
 *
 * 两道安全边界保持不变：
 * - 可安装应用包一律拒收（[FileTypes.isInstallable]）；
 * - 声明为 image/ 前缀的文件一律拒收，让它回到 [app.getknit.knit.data.AttachmentStore] 的图片管线接受
 *   缩放与内容筛查，不能靠"大文件"通道绕过 NSFW 审核。
 */
class LargeAttachmentIngest(
    private val store: LargeBlobStore,
    private val maxFileBytes: Long = LargeTransferPolicy.MAX_FILE_BYTES,
) {
    /** 填进消息体的清单；字段与 [app.getknit.knit.mesh.crypto.MessageContent] 一一对应。 */
    data class Descriptor(
        val aHash: String,
        val keyB64: String,
        val mime: String,
        val name: String?,
        val plainBytes: Long,
        val sealedBytes: Long,
        val chunkTotal: Int,
    )

    sealed interface Result {
        data class Ok(
            val descriptor: Descriptor,
        ) : Result

        data class Refused(
            val reason: Reason,
        ) : Result
    }

    enum class Reason {
        Empty,
        TooLarge,
        Installable,
        ImageMustBeScreened,
        Unreadable,
    }

    /**
     * 流式读取 [source]，加密并保存密文到 [store]。进度回调 (已读明文字节, 上限)。
     * 任何拒绝或失败都不会在 [store] 里留下孤儿密文。
     */
    fun ingest(
        source: InputStream,
        name: String?,
        mime: String?,
        onProgress: (done: Long, ceiling: Long) -> Unit = { _, _ -> },
    ): Result {
        val cleanName = AttachmentName.sanitize(name)
        if (FileTypes.isInstallable(mime, cleanName)) return Result.Refused(Reason.Installable)
        if (mime?.startsWith("image/", ignoreCase = true) == true) {
            return Result.Refused(Reason.ImageMustBeScreened)
        }
        val staging = File(store.dir, "ingest-${System.nanoTime()}.part")
        return try {
            when (
                val stage =
                    LargeFileSealer(maxFileBytes = maxFileBytes).sealTo(source, staging, onProgress = onProgress)
            ) {
                is LargeFileSealer.Stage.Refused ->
                    Result.Refused(
                        when (stage.reason) {
                            LargeFileSealer.Reason.Empty -> Reason.Empty
                            LargeFileSealer.Reason.TooLarge -> Reason.TooLarge
                            LargeFileSealer.Reason.Unreadable -> Reason.Unreadable
                        },
                    )

                is LargeFileSealer.Stage.Sealed -> {
                    val stored = store.save(stage.manifest.aHash, staging)
                    Result.Ok(
                        Descriptor(
                            aHash = stage.manifest.aHash,
                            keyB64 = Base64.getEncoder().encodeToString(stage.key),
                            mime = mime?.takeIf { it.isNotBlank() } ?: DEFAULT_MIME,
                            name = cleanName,
                            plainBytes = stage.manifest.plainBytes,
                            sealedBytes = stage.manifest.sealedBytes,
                            chunkTotal = stage.manifest.chunkTotal,
                        ),
                    )
                }
            }
        } catch (_: java.io.IOException) {
            staging.delete()
            Result.Refused(Reason.Unreadable)
        } finally {
            staging.delete()
        }
    }

    companion object {
        const val DEFAULT_MIME = "application/octet-stream"
    }
}
