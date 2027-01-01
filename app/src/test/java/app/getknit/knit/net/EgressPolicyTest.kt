package app.getknit.knit.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** fork 路径控制规则的纯 JVM 测试：白名单、官方域硬阻止、私网/VPN 直连、ICE 过滤。 */
class EgressPolicyTest {
    private val rules =
        EgressPolicy.Rules(
            relayHosts = setOf("my-relay.tail1234.ts.net", "relay.lan"),
        )

    @Test
    fun privateRelayHostAllowed() {
        assertTrue(EgressPolicy.allows("wss://my-relay.tail1234.ts.net/spool/v1?k=abc", rules))
        assertTrue(EgressPolicy.allows("my-relay.tail1234.ts.net", rules))
        assertTrue(EgressPolicy.allows("relay.lan:8443", rules))
        assertEquals(EgressPolicy.Destination.PRIVATE, EgressPolicy.classify("wss://MY-RELAY.tail1234.ts.net./spool/v1", rules))
    }

    @Test
    fun officialHostsAlwaysBlocked() {
        assertEquals(EgressPolicy.Destination.OFFICIAL, EgressPolicy.classify("https://hosted.getknit.app/api/v1/public-spools", rules))
        assertEquals(EgressPolicy.Destination.OFFICIAL, EgressPolicy.classify("https://getknit.app/models/stt/x", rules))
        assertEquals(EgressPolicy.Destination.OFFICIAL, EgressPolicy.classify("api.getknit.app", rules))
        assertTrue(EgressPolicy.isOfficial("GETKNIT.APP"))
        assertTrue(EgressPolicy.isOfficial("https://x.getknit.app:443/"))
        assertFalse(EgressPolicy.allows("https://getknit.app/c#card", rules))
        // 即使有人在白名单里塞了官方域也必须拒绝
        assertFalse(EgressPolicy.allows("getknit.app", EgressPolicy.Rules(relayHosts = setOf("getknit.app"))))
    }

    @Test
    fun thirdPartyDeniedByDefault() {
        assertEquals(EgressPolicy.Destination.THIRD_PARTY, EgressPolicy.classify("https://example.com/x", rules))
        assertEquals(EgressPolicy.Destination.THIRD_PARTY, EgressPolicy.classify("https://stun.l.google.com:19302", rules))
        assertFalse(EgressPolicy.allows(null, rules))
        assertFalse(EgressPolicy.allows("", rules))
        assertFalse(EgressPolicy.allows("not a url :: ??", rules))
    }

    @Test
    fun vpnPrivateAddressesAllowedForDirect() {
        // Tailscale CGNAT 100.64.0.0/10 与 RFC1918 私网：VPN 内允许直连
        assertTrue(EgressPolicy.allows("http://100.89.108.41:9470", rules))
        assertTrue(EgressPolicy.allows("100.112.226.27", rules))
        assertTrue(EgressPolicy.allows("192.168.1.10:8080", rules))
        assertTrue(EgressPolicy.allows("10.0.0.5", rules))
        assertTrue(EgressPolicy.allows("172.20.1.1", rules))
        assertTrue(EgressPolicy.allows("127.0.0.1", rules))
        assertTrue(EgressPolicy.allows("localhost:9470", rules))
        // 公网 IP 不在白名单：拒绝
        assertFalse(EgressPolicy.allows("8.8.8.8", rules))
        assertFalse(EgressPolicy.allows("172.32.0.1", rules))
        assertFalse(EgressPolicy.allows("100.128.0.1", rules))
        assertTrue(EgressPolicy.isPrivateIpv4("100.64.0.1"))
        assertTrue(EgressPolicy.isPrivateIpv4("100.127.255.254"))
        assertFalse(EgressPolicy.isPrivateIpv4("100.63.255.255"))
        assertFalse(EgressPolicy.isPrivateIpv4("example.com"))
        assertFalse(EgressPolicy.isPrivateIpv4("256.1.1.1"))
    }

    @Test
    fun hostParsing() {
        assertEquals("my-relay.tail1234.ts.net", EgressPolicy.hostOf("wss://my-relay.tail1234.ts.net:443/spool/v1?k=secret#frag"))
        assertEquals("relay.lan", EgressPolicy.hostOf("https://user:pass@relay.lan/x"))
        assertEquals("fd7a:115c:a1e0::1", EgressPolicy.hostOf("https://[fd7a:115c:a1e0::1]:443/"))
        assertEquals("example.com", EgressPolicy.hostOf("https://example.com."))
        assertNull(EgressPolicy.hostOf("   "))
        assertNull(EgressPolicy.hostOf(null))
    }

    @Test
    fun iceUrlsFilteredToTrustedOrPrivate() {
        val trusted = setOf("my-relay.tail1234.ts.net")
        // 可信中继域名（spool 自己签发的 TURN）允许
        assertTrue(EgressPolicy.allowsIceUrl("turn:my-relay.tail1234.ts.net:3478?transport=udp", trusted))
        assertTrue(EgressPolicy.allowsIceUrl("turns:my-relay.tail1234.ts.net:5349?transport=tcp", trusted))
        // 私网 IP 的 STUN/TURN 允许（VPN 内直连/中继）
        assertTrue(EgressPolicy.allowsIceUrl("stun:100.89.108.41:3478", trusted))
        assertTrue(EgressPolicy.allowsIceUrl("turn:192.168.1.20:3478?transport=udp", trusted))
        // 官方域与第三方公网 STUN 拒绝
        assertFalse(EgressPolicy.allowsIceUrl("stun:stun.l.google.com:19302", trusted))
        assertFalse(EgressPolicy.allowsIceUrl("turn:turn.example.net:3478", trusted))
        assertFalse(EgressPolicy.allowsIceUrl("stun:hosted.getknit.app:3478", trusted))
        assertFalse(EgressPolicy.allowsIceUrl("garbage", trusted))
        assertFalse(EgressPolicy.allowsIceUrl(null, trusted))
        assertEquals("my-relay.tail1234.ts.net", EgressPolicy.hostOfIce("turns:my-relay.tail1234.ts.net:5349?transport=tcp"))
        assertEquals("fd7a:115c:a1e0::2", EgressPolicy.hostOfIce("stun:[fd7a:115c:a1e0::2]:3478"))
        // Tailscale IPv6 ULA 属于 VPN 内部，允许直连/ICE；文档前缀与公网 IPv6 拒绝。
        assertTrue(EgressPolicy.isPrivateIpv6("fd7a:115c:a1e0::1"))
        assertTrue(EgressPolicy.allows("https://[fd7a:115c:a1e0::1]:9470", rules))
        assertTrue(EgressPolicy.allowsIceUrl("stun:[fd7a:115c:a1e0::2]:3478", emptySet()))
        assertFalse(EgressPolicy.isPrivateIpv6("2001:db8::1"))
        assertFalse(EgressPolicy.allowsIceUrl("stun:[2001:db8::1]:3478", trusted))
    }
}
