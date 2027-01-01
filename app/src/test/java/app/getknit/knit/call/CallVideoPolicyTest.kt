package app.getknit.knit.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** fork D：30/45/60fps 阶梯、电量封顶与旧端音频降级策略的纯 JVM 测试。 */
class CallVideoPolicyTest {
    private val audioOnlySdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"
    private val videoSdp = "$audioOnlySdp" + "m=video 9 UDP/TLS/RTP/SAVPF 96\r\n"

    @Test
    fun autoLadderFollowsThePath() {
        val direct = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.AUTO, CallVideoPolicy.NetworkTier.WIFI_DIRECT)
        assertEquals(60, direct.fps)
        assertEquals(1280, direct.width)
        assertEquals(2_400_000, direct.bitrateBps)

        val private = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.AUTO, CallVideoPolicy.NetworkTier.PRIVATE_LOW_RTT, rttMs = 40)
        assertEquals(45, private.fps)
        assertEquals(960, private.width)

        val highRtt = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.AUTO, CallVideoPolicy.NetworkTier.PRIVATE_LOW_RTT, rttMs = 180)
        assertEquals(30, highRtt.fps)

        val relay = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.AUTO, CallVideoPolicy.NetworkTier.RELAY)
        assertEquals(30, relay.fps)
        assertTrue(relay.bitrateBps < highRtt.bitrateBps)
    }

    @Test
    fun lowBatteryCapsAtThirtyAndChargingLiftsIt() {
        val low = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.FPS_60, CallVideoPolicy.NetworkTier.WIFI_DIRECT, batteryPercent = 18, charging = false)
        assertEquals(30, low.fps)
        assertEquals(640, low.width)

        val charged = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.FPS_60, CallVideoPolicy.NetworkTier.WIFI_DIRECT, batteryPercent = 18, charging = true)
        assertEquals(60, charged.fps)

        val explicit30 = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.FPS_30, CallVideoPolicy.NetworkTier.WIFI_DIRECT, batteryPercent = 90, charging = true)
        assertEquals(30, explicit30.fps)
    }

    @Test
    fun remoteAudioOnlyFallsBackToVoice() {
        assertTrue(CallVideoPolicy.hasVideoMline(videoSdp))
        assertFalse(CallVideoPolicy.hasVideoMline(audioOnlySdp))
        val settings = CallVideoPolicy.select(CallVideoPolicy.FpsPreference.AUTO, CallVideoPolicy.NetworkTier.PRIVATE_LOW_RTT)
        assertTrue(settings.forRemote(videoSdp).enabled)
        assertFalse(settings.forRemote(audioOnlySdp).enabled)
        assertFalse(settings.forRemote(null).enabled)
    }

    @Test
    fun constraintAcceptsOnlyTheThreeLadderSteps() {
        assertEquals("max-framerate=30", CallVideoPolicy.maxFramerateConstraint(30))
        assertEquals("max-framerate=45", CallVideoPolicy.maxFramerateConstraint(45))
        assertEquals("max-framerate=60", CallVideoPolicy.maxFramerateConstraint(60))
        assertEquals(null, CallVideoPolicy.maxFramerateConstraint(24))
    }
}
