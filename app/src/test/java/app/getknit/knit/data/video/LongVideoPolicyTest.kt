package app.getknit.knit.data.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** fork C（≤1h / ≥2GB 自动压缩）策略的纯 JVM 测试。 */
class LongVideoPolicyTest {
    private val hour = 60 * 60 * 1000L
    private val gib = 1024L * 1024 * 1024
    private val hd = VideoSource(width = 1920, height = 1080, rotationDegrees = 0, durationMs = hour, frameRate = 60f, hasAudio = true)

    @Test
    fun decisionBoundariesAreOneHourAndTwoGiB() {
        assertEquals(LongVideoPolicy.Decision.Invalid, LongVideoPolicy.decide(0, gib))
        assertEquals(LongVideoPolicy.Decision.Invalid, LongVideoPolicy.decide(hour, 0))
        assertEquals(LongVideoPolicy.Decision.TooLong, LongVideoPolicy.decide(hour + 1, 100 * 1024 * 1024))
        assertEquals(LongVideoPolicy.Decision.TooLarge, LongVideoPolicy.decide(hour, 6 * gib + 1))
        assertEquals(LongVideoPolicy.Decision.KeepOriginal, LongVideoPolicy.decide(hour, 2 * gib - 1))
        assertEquals(LongVideoPolicy.Decision.Compress, LongVideoPolicy.decide(hour, 2 * gib))
        assertEquals(LongVideoPolicy.Decision.Compress, LongVideoPolicy.decide(62_000L, 3 * gib))
        assertEquals(LongVideoPolicy.Decision.KeepOriginal, LongVideoPolicy.decide(62_000L, 20 * 1024 * 1024))
        // 两者都超限时，拒绝优先于压缩
        assertEquals(LongVideoPolicy.Decision.TooLong, LongVideoPolicy.decide(hour + 1, 7 * gib))
    }

    @Test
    fun balancedPlanTargets720p30AndAboutOnePointFourGiBPerHour() {
        val plan = LongVideoPolicy.plan(hd, hevcEncoder = true)
        assertEquals(VideoEncodePolicy.MIME_HEVC, plan.targetMime)
        assertEquals(720, plan.shortSide)
        assertEquals(30f, plan.maxFrameRate)
        assertEquals(3_000_000, plan.videoBitrate)
        assertEquals(96_000, plan.audioBitrate)
        // (3 Mbps + 96 kbps) * 3600 s / 8 ≈ 1.393 GB < 2 GiB 触发阈值
        assertTrue(plan.estimatedBytes(hour) < 2 * gib)
        assertTrue(plan.estimatedBytes(hour) > gib)
        assertTrue(LongVideoPolicy.fitsRelay(plan.estimatedBytes(hour), 6 * gib))
        assertFalse(LongVideoPolicy.fitsRelay(plan.estimatedBytes(hour), 512 * 1024 * 1024))
    }

    @Test
    fun h264FallbackAndPowerTiersScaleDownWithoutUpscaling() {
        val balanced = LongVideoPolicy.plan(hd, hevcEncoder = false)
        assertEquals(VideoEncodePolicy.MIME_H264, balanced.targetMime)

        val saver = LongVideoPolicy.plan(hd, hevcEncoder = true, tier = LongVideoPolicy.PowerTier.BATTERY_SAVER)
        assertEquals(480, saver.shortSide)
        assertEquals(24f, saver.maxFrameRate)
        assertEquals(1_800_000, saver.videoBitrate)
        assertTrue(saver.estimatedBytes(hour) < balanced.estimatedBytes(hour))

        val quality = LongVideoPolicy.plan(hd, hevcEncoder = true, tier = LongVideoPolicy.PowerTier.QUALITY)
        assertEquals(null, quality.shortSide) // 1080p 源不放大
        assertEquals(5_000_000, quality.videoBitrate)

        val sd = VideoSource(640, 360, 0, hour, 30f, false)
        val small = LongVideoPolicy.plan(sd, hevcEncoder = true)
        assertEquals(null, small.shortSide)
        assertEquals(0, small.audioBitrate)
        assertTrue(small.videoBitrate <= 3_000_000)
    }

    @Test
    fun powerGatingWaitsOnLowBatteryWhenNotCharging() {
        assertTrue(LongVideoPolicy.shouldWaitForPower(batteryPercent = 18, charging = false))
        assertFalse(LongVideoPolicy.shouldWaitForPower(batteryPercent = 18, charging = true))
        assertFalse(LongVideoPolicy.shouldWaitForPower(batteryPercent = 80, charging = false))
        assertFalse(LongVideoPolicy.shouldWaitForPower(batteryPercent = null, charging = false))
    }
}
