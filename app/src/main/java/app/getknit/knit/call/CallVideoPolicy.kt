package app.getknit.knit.call

/**
 * fork D（1:1 视频通话）的帧率与降级策略：30 / 45 / 60 fps 阶梯，按通话路径、电量与用户偏好
 * 选出采集/编码参数；旧端只答音频（SDP 无 `m=video`）时自动降级语音。纯 Kotlin，JVM 可测。
 *
 * 与 [CaptureHealth] / AEC-NS 的关系：音频消除与降噪由 WebRtcCallMedia 的 AudioDeviceModule 负责
 * （标准档硬件 AEC/NS、回退档 WebRTC 软件），本策略只决定视频轨的开与档位，不改音频链路。
 */
object CallVideoPolicy {
    /** 用户在通话里选的帧率档：AUTO 按路径/电量自适应，其余为固定上限。 */
    enum class FpsPreference {
        AUTO,
        FPS_30,
        FPS_45,
        FPS_60,
    }

    /** 当前媒体路径：直连/私网低延迟/高延迟/经中继。 */
    enum class NetworkTier {
        WIFI_DIRECT,
        PRIVATE_LOW_RTT,
        PRIVATE_HIGH_RTT,
        RELAY,
    }

    data class VideoSettings(
        val enabled: Boolean,
        val fps: Int,
        val width: Int,
        val height: Int,
        val bitrateBps: Int,
    ) {
        /** 另一端的 SDP 没有视频 m-line 时，自动降级为纯语音，且不启动摄像头。 */
        fun forRemote(remoteSdp: String?): VideoSettings =
            if (remoteSdp == null || !hasVideoMline(remoteSdp)) copy(enabled = false) else this
    }

    const val LOW_BATTERY_PERCENT = 30
    const val LOW_RTT_MS = 80L

    private const val BASE_30 = 1_200_000
    private const val BASE_45 = 1_800_000
    private const val BASE_60 = 2_400_000

    /** SDP 是否声明了视频 m-line（旧端只答音频时没有）。 */
    fun hasVideoMline(sdp: String): Boolean =
        sdp.lineSequence().any { it.trim().startsWith("m=video ", ignoreCase = true) }

    /** 按路径抖动/电量/[pref] 选档；低电量且未充电时封顶 30fps 以保续航。 */
    fun select(
        pref: FpsPreference,
        network: NetworkTier,
        batteryPercent: Int? = null,
        charging: Boolean = false,
        rttMs: Long? = null,
    ): VideoSettings {
        val lowBattery = !charging && batteryPercent != null && batteryPercent < LOW_BATTERY_PERCENT
        val cap =
            if (lowBattery) {
                30
            } else {
                when (pref) {
                    FpsPreference.FPS_30 -> 30
                    FpsPreference.FPS_45 -> 45
                    FpsPreference.FPS_60 -> 60
                    FpsPreference.AUTO ->
                        when (network) {
                            NetworkTier.WIFI_DIRECT -> 60
                            NetworkTier.PRIVATE_LOW_RTT ->
                                if (rttMs != null && rttMs > LOW_RTT_MS) 30 else 45
                            NetworkTier.PRIVATE_HIGH_RTT -> 30
                            NetworkTier.RELAY -> 30
                        }
                }
            }
        val (width, height, baseRate) =
            when (cap) {
                60 -> Triple(1280, 720, BASE_60)
                45 -> Triple(960, 540, BASE_45)
                else -> Triple(640, 360, BASE_30)
            }
        // 经中继的带宽更紧，码率下调，帧率不变（画面流畅优先于分辨率）。
        val rate = if (network == NetworkTier.RELAY) (baseRate * 0.75).toInt() else baseRate
        return VideoSettings(enabled = true, fps = cap, width = width, height = height, bitrateBps = rate)
    }

    /** 把采集/编码参数写进 WebRTC 的 SDP（若需要调整最大帧率）；只允许 30/45/60 三档。 */
    fun maxFramerateConstraint(fps: Int): String? =
        when (fps) {
            30, 45, 60 -> "max-framerate=$fps"
            else -> null
        }
}
