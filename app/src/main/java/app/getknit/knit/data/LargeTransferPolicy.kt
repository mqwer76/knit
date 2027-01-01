package app.getknit.knit.data

/**
 * fork B（5GB 大文件）策略：阈值与判定，纯 Kotlin 可 JVM 单测。
 *
 * - 聊天里图片/表情/小文件仍走原来的内存路径（[AttachmentStore.MAX_BYTES] = 8 MiB，不动）；
 * - 超过 [INLINE_LIMIT_BYTES] 的附件应走「磁盘流式分块」路径（不整块进内存）；
 * - 单文件上限按需求“至少 5GB”留余量定为 [MAX_FILE_BYTES]（6 GiB）；
 * - 中继配额由 spool 广播（`SPOOL_MAX_ATTACH_BYTES`），[fitsRelay] 判定能否经中继上传。
 *   自建中继推荐配额：[RECOMMENDED_RELAY_ATTACH_BYTES]（6 GiB）与 [RECOMMENDED_RELAY_STORE_BYTES]（12 GiB）。
 */
object LargeTransferPolicy {
    /** 内存附件上限，与 AttachmentStore.MAX_BYTES 保持一致。 */
    const val INLINE_LIMIT_BYTES = 8L * 1024 * 1024

    /** 单文件最大支持大小：6 GiB（>= 需求 5GB）。 */
    const val MAX_FILE_BYTES = 6L * 1024 * 1024 * 1024

    /** 流式分块的目标块大小（实现接入时与 ScopeAttachments 的分块常量对齐）。 */
    const val CHUNK_BYTES = 1L * 1024 * 1024

    /** 自建中继推荐配置：单附件上限与存储水位。 */
    const val RECOMMENDED_RELAY_ATTACH_BYTES = 6L * 1024 * 1024 * 1024
    const val RECOMMENDED_RELAY_STORE_BYTES = 12L * 1024 * 1024 * 1024

    /** 是否超过内存上限、必须走流式分块。 */
    fun needsStreaming(sizeBytes: Long): Boolean = sizeBytes > INLINE_LIMIT_BYTES

    /** 是否在本 fork 支持的单文件上限内（不含负数）。 */
    fun withinSupportedLimit(sizeBytes: Long): Boolean = sizeBytes in 1..MAX_FILE_BYTES

    /** 需要传输的块数（向上取整）；0 字节返回 0。 */
    fun chunkCount(sizeBytes: Long): Long {
        if (sizeBytes <= 0) return 0
        return (sizeBytes + CHUNK_BYTES - 1) / CHUNK_BYTES
    }

    /**
     * 该文件能否经当前中继上传：[relayMaxAttachBytes] 是 spool 广播的单附件上限（null 或 <=0 视为不支持附件）。
     * 必须同时满足：在支持上限内、中继配额足够。
     */
    fun fitsRelay(
        sizeBytes: Long,
        relayMaxAttachBytes: Long?,
    ): Boolean {
        if (!withinSupportedLimit(sizeBytes)) return false
        val quota = relayMaxAttachBytes ?: return false
        return quota > 0 && sizeBytes <= quota
    }
}
