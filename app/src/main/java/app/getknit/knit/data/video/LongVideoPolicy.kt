package app.getknit.knit.data.video

import app.getknit.knit.data.LargeTransferPolicy
import kotlin.math.roundToInt

/**
 * fork C（≤1 小时、≥2 GB 长视频自动压缩）的纯策略层：判定是否需要压缩、按续航档位给出编码计划、
 * 以及"等充电/空闲"的电源门控。无 Android 依赖，JVM 可测。
 *
 * 与短视频 [VideoEncodePolicy] 分工：61 秒内的聊天短视频仍走 480p / ≤4.5 MB 的内存 muxer；
 * 这里管 61 秒以上、最长 1 小时、走大文件磁盘通道的视频——源文件小就原样发，
 * 达到 [AUTO_COMPRESS_BYTES] 就自动压到约 1.3 GB（720p@30fps / ~3 Mbps，HEVC 优先、H.264 兜底），
 * 输出落在应用缓存文件而非内存。超过 [MAX_DURATION_MS] 或 [LargeTransferPolicy.MAX_FILE_BYTES]
 * 则拒绝并提示裁剪，不静默截断用户的片子。
 */
object LongVideoPolicy {
    /** 最长支持的视频时长：1 小时；再长请用户先裁剪。 */
    const val MAX_DURATION_MS = 60 * 60 * 1000L

    /** 自动压缩触发阈值：2 GiB（需求"数 GB 自动压缩"的保守档）。 */
    const val AUTO_COMPRESS_BYTES = 2L * 1024 * 1024 * 1024

    /** 压缩后目标：720p@30fps，~3 Mbps 视频 + 96 kbps 音频 → 1 小时约 1.39 GB。 */
    const val BALANCED_SHORT_SIDE = 720
    const val BALANCED_FPS = 30f
    const val BALANCED_VIDEO_BITRATE = 3_000_000
    const val AUDIO_BITRATE = 96_000

    /** 省电档：480p@24fps / 1.8 Mbps，编码耗时与发热更低。 */
    const val SAVER_SHORT_SIDE = 480
    const val SAVER_FPS = 24f
    const val SAVER_VIDEO_BITRATE = 1_800_000

    /** 画质档：1080p@30fps / 5 Mbps，仅在充电且用户选择时使用。 */
    const val QUALITY_SHORT_SIDE = 1080
    const val QUALITY_FPS = 30f
    const val QUALITY_VIDEO_BITRATE = 5_000_000

    /** 电源门控的低电量线：未充电且低于它时默认等充电/空闲。 */
    const val LOW_BATTERY_PERCENT = 30

    /** 续航/性能档位，默认 [BALANCED]；每档限定了输出短边、帧率和视频码率上限。 */
    enum class PowerTier(
        val shortSide: Int,
        val maxFrameRate: Float,
        val videoBitrate: Int,
    ) {
        QUALITY(QUALITY_SHORT_SIDE, QUALITY_FPS, QUALITY_VIDEO_BITRATE),
        BALANCED(BALANCED_SHORT_SIDE, BALANCED_FPS, BALANCED_VIDEO_BITRATE),
        BATTERY_SAVER(SAVER_SHORT_SIDE, SAVER_FPS, SAVER_VIDEO_BITRATE),
    }

    /** 一个源视频该走哪条路。 */
    enum class Decision {
        /** 在时长/大小上限内且不足 2 GiB：原样走大文件通道，不重编码。 */
        KeepOriginal,

        /** 在时长上限内且 ≥ 2 GiB：硬件自动压缩后再走大文件通道。 */
        Compress,

        /** 超过 1 小时：拒绝并提示用户裁剪。 */
        TooLong,

        /** 超过 6 GiB 单文件上限：拒绝并提示用户裁剪/分段。 */
        TooLarge,

        /** 时长或大小读不出来：无法判定。 */
        Invalid,
    }

    class Plan(
        val targetMime: String,
        val shortSide: Int?,
        val maxFrameRate: Float,
        val videoBitrate: Int,
        val audioBitrate: Int = AUDIO_BITRATE,
        val tier: PowerTier,
    ) {
        /** 按目标码率估算的输出字节数（容器开销忽略，留作进度/中继配额预判）。 */
        fun estimatedBytes(durationMs: Long): Long =
            ((videoBitrate.toLong() + audioBitrate) * durationMs / 8_000L)
    }

    /** 时长与大小的纯判定，按下限到上限的顺序，拒绝优先于压缩。 */
    fun decide(
        durationMs: Long,
        sizeBytes: Long,
    ): Decision =
        when {
            durationMs <= 0 || sizeBytes <= 0 -> Decision.Invalid
            durationMs > MAX_DURATION_MS -> Decision.TooLong
            sizeBytes > LargeTransferPolicy.MAX_FILE_BYTES -> Decision.TooLarge
            sizeBytes >= AUTO_COMPRESS_BYTES -> Decision.Compress
            else -> Decision.KeepOriginal
        }

    /**
     * [Decision.Compress] 的编码计划：硬件 HEVC 优先、H.264 兜底；[tier] 决定上限，
     * 小分辨率源永不放大，码率按像素占比下调（不低于 800 kbps），以免把 360p 片子硬推到 3 Mbps。
     */
    fun plan(
        source: VideoSource,
        hevcEncoder: Boolean,
        tier: PowerTier = PowerTier.BALANCED,
    ): Plan {
        val scaled = source.shortSide > tier.shortSide
        val outShort = if (scaled) tier.shortSide else source.shortSide
        val referencePixels = tier.shortSide * (tier.shortSide * 16L / 9L).toInt()
        val pixelShare = if (scaled) 1.0 else (outShort.toLong() * source.longSide).toDouble() / referencePixels
        val rate = (tier.videoBitrate * pixelShare.coerceAtMost(1.0)).roundToInt().coerceAtLeast(MIN_BITRATE)
        return Plan(
            targetMime = if (hevcEncoder) VideoEncodePolicy.MIME_HEVC else VideoEncodePolicy.MIME_H264,
            shortSide = if (scaled) tier.shortSide else null,
            maxFrameRate = minOf(source.frameRate ?: tier.maxFrameRate, tier.maxFrameRate),
            videoBitrate = rate,
            audioBitrate = if (source.hasAudio) AUDIO_BITRATE else 0,
            tier = tier,
        )
    }

    /** 默认等充电/空闲：未充电且电量低于 [LOW_BATTERY_PERCENT] 时推迟后台自动压缩。 */
    fun shouldWaitForPower(
        batteryPercent: Int?,
        charging: Boolean,
    ): Boolean = !charging && batteryPercent != null && batteryPercent < LOW_BATTERY_PERCENT

    /** 估算输出能否经当前中继上传：中继未广播配额时按不支持附件处理。 */
    fun fitsRelay(
        estimatedBytes: Long,
        relayMaxAttachBytes: Long?,
    ): Boolean = relayMaxAttachBytes != null && relayMaxAttachBytes > 0 && estimatedBytes <= relayMaxAttachBytes

    private const val MIN_BITRATE = 800_000
}
