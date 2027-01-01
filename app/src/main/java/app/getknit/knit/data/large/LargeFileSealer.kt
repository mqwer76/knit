package app.getknit.knit.data.large

import app.getknit.knit.data.LargeTransferPolicy
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * fork B（5GB 大文件）发送侧：把一个超过内存上限的文件**磁盘流式**地走完现有附件管线，
 * 全程内存占用只有常量级（一个读缓冲 + 一个 chunk），与 [app.getknit.knit.mesh.crypto.AttachmentCrypto]
 * 的单层 AES-256-GCM 逐字节兼容，与 [ScopeCrypto.sealChunk] 的 48 KiB 分块约定完全一致。
 *
 * 两段式，与现有内存路径的一步式对应：
 *
 * 1. [sealTo] —— 边读边加密：源流按 [READ_BUFFER] 段喂给一个 GCM cipher（fresh key、空 AAD、
 *    `iv ‖ ct ‖ tag` 布局与 [app.getknit.knit.mesh.crypto.AttachmentCrypto.seal] 相同），
 *    密文写到调用方给的临时文件 [File]；写出的同时增量计算整包 SHA-256，得到线上
 *    `attachmentHash`（[Manifest.aHash]，即密文哈希，DB v19 先例）。**明文从不整块进内存。**
 * 2. [chunks] —— 按现有 chunk 约定切密文文件：48 KiB 一片（[ScopeCrypto.ATTACH_CHUNK_BYTES]），
 *    逐片 [ScopeCrypto.sealChunk] 成待上传密文块；已持有的片（[held]，续传）读过即弃、不再封装。
 *    密文临时文件就是续传状态本体：传完由调用方删除，中途死了下次重跑同一对
 *    （同一 key、同一 iv）即可按 `ahave` 位图接着传。
 *
 * 边界按 [LargeTransferPolicy] 执行：空流拒绝（[Reason.Empty]）、超 [maxFileBytes] 拒绝
 * （[Reason.TooLarge]）且不读完整流——读过一个字节即停，密文文件清掉。
 *
 * 块序号仍是 `Int`（6 GiB ÷ 48 KiB ≈ 131 073 片，远在 `Int` 内）；分块总数 [chunkTotalOf]
 * 供调用方在发送前对照中继 `maxAttachBytes` 与未来的接收端 `MAX_CHUNKS` 扩容做预算。
 */
class LargeFileSealer(
    // Only [chunks] and [sealedChunkAt] need the scope's sealing context; [sealTo] (the ingest-side
    // stage) can run before any scope is chosen, so both default to unset here.
    private val keys: ScopeCrypto.SealKeys? = null,
    private val scopeId: ByteArray = ByteArray(0),
    private val maxFileBytes: Long = LargeTransferPolicy.MAX_FILE_BYTES,
) {
    /** [sealTo] 的结局：封好了（[Sealed.key] 随加密消息体走，跟今天一样），或以 [Reason] 拒绝。 */
    sealed interface Stage {
        /** 封装完成：密文在临时文件里，[key] 与 [Manifest] 一起构成消息体要带的原信息。 */
        data class Sealed(
            val key: ByteArray,
            val manifest: Manifest,
        ) : Stage

        data class Refused(
            val reason: Reason,
        ) : Stage
    }

    /** 为什么一个流式封装什么都没产出。 */
    enum class Reason {
        /** 源流一字节都没有。 */
        Empty,

        /** 超过 [maxFileBytes]——比内存路径的 [Reason] 语义相同，只是上限换成了大文件档。 */
        TooLarge,

        /** 源流中途读不动了（provider 断开、权限被收走）。 */
        Unreadable,
    }

    /**
     * 密文文件的事实清单：[aHash] 是**整个** sealed blob（`iv ‖ ct ‖ tag`）的 SHA-256 十六进制
     * 小写——线上 `attachmentHash`，也是 chunk 封装头里的 `aHash`；[plainBytes] 是明文长度
     * （气泡显示、接收方落盘都用它）；[sealedBytes] 是密文文件长度；[chunkTotal] 是 48 KiB
     * 分块数。key 不在清单里——它随加密消息体走，与 [app.getknit.knit.mesh.crypto.AttachmentCrypto] 的现行约定一致。
     */
    class Manifest(
        val aHash: String,
        val plainBytes: Long,
        val sealedBytes: Long,
        val chunkTotal: Int,
    )

    /** 一个封装好的待上传块：[index] 是它在密文里的片序，[blob] 是 `sealChunk` 的产物。 */
    class Chunk(
        val index: Int,
        val blob: ByteArray,
    )

    /**
     * 第一段：把 [source] 流式加密进 [ctFile]。布局与一次性 [app.getknit.knit.mesh.crypto.AttachmentCrypto.seal]
     * 逐字节相同（`iv ‖ ct ‖ tag`，空 AAD）；[iv] 参数是测试缝，生产走 fresh random。
     * 进度回调 (已读明文字节, 0 上限) 以明文计。拒绝时密文文件保证删净；[Unreadable] 时也删净。
     */
    fun sealTo(
        source: InputStream,
        ctFile: File,
        iv: ByteArray = ByteArray(AES_IV_BYTES).also { SecureRandom().nextBytes(it) },
        onProgress: (done: Long, ceiling: Long) -> Unit = { _, _ -> },
    ): Stage {
        val key = newKey()
        val cipher =
            Cipher.getInstance(AES_TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
                updateAAD(ByteArray(0))
            }
        val md = MessageDigest.getInstance("SHA-256")
        var plain = 0L
        var sealed = 0L
        // 拒绝原因先记后删：删文件必须等所有流关闭（Windows 上开着句柄删不掉）。
        var refused: Reason? = null
        try {
            ctFile.outputStream().use { out ->
                out.write(iv)
                md.update(iv)
                sealed += iv.size.toLong()
                val buf = ByteArray(READ_BUFFER)
                source.use { stream ->
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        plain += n
                        if (plain > maxFileBytes) {
                            refused = Reason.TooLarge
                            break
                        }
                        val seg = cipher.update(buf, 0, n)
                        if (seg != null && seg.isNotEmpty()) {
                            out.write(seg)
                            md.update(seg)
                            sealed += seg.size.toLong()
                        }
                        onProgress(plain, maxFileBytes)
                    }
                }
                if (refused == null) {
                    val tail = cipher.doFinal()
                    out.write(tail)
                    md.update(tail)
                    sealed += tail.size.toLong()
                }
            }
        } catch (_: java.io.IOException) {
            ctFile.delete()
            return Stage.Refused(Reason.Unreadable)
        }
        val reason = refused
        when {
            reason != null -> {
                ctFile.delete()
                return Stage.Refused(reason)
            }

            plain == 0L -> {
                ctFile.delete()
                return Stage.Refused(Reason.Empty)
            }
        }
        return Stage.Sealed(
            key = key,
            manifest = Manifest(hex(md.digest()), plain, sealed, chunkTotalOf(sealed)),
        )
    }

    /**
     * 第二段：把密文文件按 48 KiB 逐片封装成待上传块，**惰性**序列——调用方（上传循环）拉多少
     * 封多少。跳过 [held] 里的片序（续传）：字节照读、不封装、不产出，所以续传轮次的 CPU/网络
     * 都省在封装与上传上。进度回调 (已封装/已跳过的密文字节, 总密文字节)。序号仍是 `Int`。
     */
    fun chunks(
        ctFile: File,
        manifest: Manifest,
        held: Set<Int> = emptySet(),
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): Sequence<Chunk> =
        sequence {
            val sealKeys = requireNotNull(keys) { "scope sealing keys are required for chunks()" }
            val aHashBytes = hashBytes(manifest.aHash)
            val total = manifest.chunkTotal
            var done = 0L
            ctFile.inputStream().use { stream ->
                val buf = ByteArray(WIRE_CHUNK_BYTES)
                for (index in 0 until total) {
                    val want = if (index == total - 1) lastChunkDataBytes(manifest) else WIRE_CHUNK_BYTES
                    val filled = readExactly(stream, buf, want)
                    if (index != total - 1 && filled != WIRE_CHUNK_BYTES) {
                        throw IllegalStateException("ciphertext file truncated at chunk $index")
                    }
                    done += filled
                    if (index in held) {
                        onProgress(done, manifest.sealedBytes)
                        continue
                    }
                    yield(
                        Chunk(
                            index = index,
                            blob = ScopeCrypto.sealChunk(sealKeys, scopeId, aHashBytes, index, total, buf.copyOf(filled)),
                        ),
                    )
                    onProgress(done, manifest.sealedBytes)
                }
            }
        }

    companion object {
        /** 与 [app.getknit.knit.mesh.crypto.AttachmentCrypto] 的 GCM 布局对齐的常量（JDK 默认即同一套）。 */
        const val AES_TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val AES_IV_BYTES = 12
        const val AES_TAG_BYTES = 16
        const val AES_KEY_BYTES = 32

        /** 线上 chunk 数据段：[ScopeCrypto.ATTACH_CHUNK_BYTES]（48 KiB，结构性，勿调）。 */
        const val WIRE_CHUNK_BYTES = ScopeCrypto.ATTACH_CHUNK_BYTES

        /** 流式加密的读缓冲：一段一喂，内存占用恒定。 */
        const val READ_BUFFER = 64 * 1024

        /**
         * [sealedBytes] 的 48 KiB 分块数（向上取整），发送前预算用：对照中继单附件配额、
         * 对照接收端 `MAX_CHUNKS`。6 GiB 档 ≈ 131 073 片，`Int` 内无忧。
         */
        fun chunkTotalOf(sealedBytes: Long): Int =
            (((sealedBytes + WIRE_CHUNK_BYTES - 1) / WIRE_CHUNK_BYTES).toInt())

        /** 一次性算清一个明文长度的密文分块数：密文只比明文多 iv + tag。 */
        fun chunkTotalForPlain(plainBytes: Long): Int = chunkTotalOf(plainBytes + AES_IV_BYTES + AES_TAG_BYTES)

        /**
         * Random-access counterpart of [LargeFileSealer.chunks], for a resumed upload whose missing
         * chunk indices came from a spool's `ahave` bitmap: reads exactly chunk [index] of the sealed
         * ciphertext [ctFile] and returns its `sealChunk` blob. No earlier chunks are read or sealed.
         */
        fun sealedChunkAt(
            ctFile: File,
            aHash: String,
            index: Int,
            total: Int,
            keys: ScopeCrypto.SealKeys,
            scopeId: ByteArray,
        ): ByteArray {
            require(total in 1..app.getknit.knit.mesh.spool.ScopeAttachments.MAX_CHUNKS) { "total $total outside 1..MAX_CHUNKS" }
            require(index in 0 until total) { "index $index outside 0 until $total" }
            val remainder = (ctFile.length() % WIRE_CHUNK_BYTES).toInt()
            val want = if (index == total - 1) if (remainder == 0) WIRE_CHUNK_BYTES else remainder else WIRE_CHUNK_BYTES
            val data = ByteArray(want)
            RandomAccessFile(ctFile, "r").use { raf ->
                raf.seek(index.toLong() * WIRE_CHUNK_BYTES)
                var filled = 0
                while (filled < want) {
                    val n = raf.read(data, filled, want - filled)
                    if (n < 0) throw IllegalStateException("ciphertext file truncated at chunk $index")
                    filled += n
                }
            }
            return ScopeCrypto.sealChunk(keys, scopeId, hashBytes(aHash), index, total, data)
        }

        private fun lastChunkDataBytes(manifest: Manifest): Int {
            val remainder = (manifest.sealedBytes % WIRE_CHUNK_BYTES).toInt()
            return if (remainder == 0) WIRE_CHUNK_BYTES else remainder
        }

        /** 48 KiB 常量块的一字不差读取：少一字节都是密文文件损坏，抛出而不是产出短块。 */
        private fun readExactly(
            stream: InputStream,
            buf: ByteArray,
            want: Int,
        ): Int {
            var filled = 0
            while (filled < want) {
                val n = stream.read(buf, filled, want - filled)
                if (n < 0) break
                filled += n
            }
            return filled
        }

        private fun hashBytes(aHash: String): ByteArray =
            ByteArray(aHash.length / 2) { aHash.substring(it * 2, it * 2 + 2).toInt(HEX_RADIX).toByte() }

        private fun hex(digest: ByteArray): String =
            digest.joinToString(EMPTY) { "%02x".format(Locale.ROOT, it) }

        private fun newKey(): ByteArray = ByteArray(AES_KEY_BYTES).also { SecureRandom().nextBytes(it) }

        private const val HEX_RADIX = 16
        private const val EMPTY = ""
    }
}
