package app.getknit.knit.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B（5GB 大文件）策略的纯 JVM 测试。 */
class LargeTransferPolicyTest {
    private val mib = 1024L * 1024

    @Test
    fun streamingThresholdIsEightMib() {
        assertFalse(LargeTransferPolicy.needsStreaming(8 * mib))
        assertTrue(LargeTransferPolicy.needsStreaming(8 * mib + 1))
        assertTrue(LargeTransferPolicy.needsStreaming(5L * 1024 * mib))
        assertFalse(LargeTransferPolicy.needsStreaming(0))
    }

    @Test
    fun supportedLimitIsSixGibWhichCoversFiveGb() {
        assertTrue(LargeTransferPolicy.withinSupportedLimit(5L * 1024 * mib))
        assertTrue(LargeTransferPolicy.withinSupportedLimit(LargeTransferPolicy.MAX_FILE_BYTES))
        assertFalse(LargeTransferPolicy.withinSupportedLimit(LargeTransferPolicy.MAX_FILE_BYTES + 1))
        assertFalse(LargeTransferPolicy.withinSupportedLimit(0))
        assertFalse(LargeTransferPolicy.withinSupportedLimit(-1))
    }

    @Test
    fun chunkCountRoundsUp() {
        assertEquals(0, LargeTransferPolicy.chunkCount(0))
        assertEquals(1, LargeTransferPolicy.chunkCount(1))
        assertEquals(1, LargeTransferPolicy.chunkCount(LargeTransferPolicy.CHUNK_BYTES))
        assertEquals(2, LargeTransferPolicy.chunkCount(LargeTransferPolicy.CHUNK_BYTES + 1))
        assertEquals(5L * 1024, LargeTransferPolicy.chunkCount(5L * 1024 * mib))
    }

    @Test
    fun fitsRelayNeedsQuotaCoveringFile() {
        val fiveGb = 5L * 1024 * mib
        assertTrue(LargeTransferPolicy.fitsRelay(fiveGb, 6L * 1024 * mib))
        assertFalse(LargeTransferPolicy.fitsRelay(fiveGb, 128 * mib))
        assertFalse(LargeTransferPolicy.fitsRelay(fiveGb, null))
        assertFalse(LargeTransferPolicy.fitsRelay(fiveGb, 0))
        assertFalse(LargeTransferPolicy.fitsRelay(-5, 6L * 1024 * mib))
        assertFalse(LargeTransferPolicy.fitsRelay(LargeTransferPolicy.MAX_FILE_BYTES + 1, 12L * 1024 * mib))
    }
}
