package app.getknit.knit.net

/**
 * Fork: 通信路径控制（默认拒绝）。
 *
 * 所有出站连接（spool 拨号、TURN/STUN、模型下载、更新检查、链接预览抓取、公共中继目录）在建立前都要问这里。
 * 只有用户显式配置的**私有中继域名**（及其 TURN/STUN）与本机回环被允许；官方 Knit 域名和任何第三方主机一律拒绝。
 *
 * 规则纯函数、无 Android 依赖，JVM 可测（见 docs/FORK_PATH_CONTROL.md）。
 */
object EgressPolicy {
    /** 官方 Knit 域名（含全部子域，例如 hosted.getknit.app）：任何情况下都阻止。 */
    val OFFICIAL_DOMAINS: List<String> = listOf("getknit.app")

    /** 一个出口目标的分类。 */
    enum class Destination {
        /** 用户授权的私有通道：私有中继域名、其 TURN/STUN、本机回环。 */
        PRIVATE,

        /** 官方 Knit 服务器：公共中继目录、模型下载、更新检查等。 */
        OFFICIAL,

        /** 其它任何第三方主机（链接预览抓取、通用外网访问）。 */
        THIRD_PARTY,
    }

    /**
     * 用户允许的私有通道目标。[relayHosts] 是私有中继域名（小写、无端口），例如自己的 tailnet 域名；
     * [turnHosts] 是允许的 TURN/STUN 域名，默认与中继相同。
     */
    data class Rules(
        val relayHosts: Set<String> = emptySet(),
        val turnHosts: Set<String> = relayHosts,
    ) {
        companion object {
            /** 什么也没配置时：不信任任何可路由域名（只剩回环可用）。 */
            val NONE = Rules()
        }
    }

    /**
     * 是否允许访问 [target]（域名、host:port 或完整 URL 均可）。
     * 默认拒绝：只有 [Rules.relayHosts]/[Rules.turnHosts] 内的私有域名与回环返回 true。
     */
    fun allows(
        target: String?,
        rules: Rules,
    ): Boolean = classify(target, rules) == Destination.PRIVATE

    /** 把 [target] 归入 [Destination]；解析不出主机名一律算第三方（拒绝）。 */
    fun classify(
        target: String?,
        rules: Rules,
    ): Destination {
        val host = hostOf(target) ?: return Destination.THIRD_PARTY
        if (isOfficial(host)) return Destination.OFFICIAL
        // VPN（tailnet）内部：回环、私网段、CGNAT（Tailscale 100.64.0.0/10）都算私有通道，允许直连。
        if (isLoopback(host) || isPrivateIpv4(host) || isPrivateIpv6(host)) return Destination.PRIVATE
        return if (host in rules.relayHosts || host in rules.turnHosts) Destination.PRIVATE else Destination.THIRD_PARTY
    }

    /** 是否为官方 Knit 域名或其一子域（大小写不敏感、忽略尾部点）。 */
    fun isOfficial(target: String?): Boolean {
        val host = hostOf(target) ?: return false
        return OFFICIAL_DOMAINS.any { host == it || host.endsWith(".$it") }
    }

    /** 从任意写法里取出主机名（小写，去掉 scheme、userinfo、端口、路径、IPv6 方括号）；无法解析返回 null。 */
    fun hostOf(input: String?): String? {
        if (input.isNullOrBlank()) return null
        var s = input.trim().lowercase()
        val schemeAt = s.indexOf("://")
        if (schemeAt >= 0) s = s.substring(schemeAt + 3)
        val slash = s.indexOf('/')
        if (slash >= 0) s = s.substring(0, slash)
        val query = s.indexOf('?')
        if (query >= 0) s = s.substring(0, query)
        val hash = s.indexOf('#')
        if (hash >= 0) s = s.substring(0, hash)
        val at = s.lastIndexOf('@')
        if (at >= 0) s = s.substring(at + 1)
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            return if (end > 1) s.substring(1, end) else null
        }
        val firstColon = s.indexOf(':')
        if (firstColon >= 0 && firstColon == s.lastIndexOf(':')) s = s.substring(0, firstColon)
        s = s.trimEnd('.')
        return s.ifEmpty { null }
    }

    private fun isLoopback(host: String): Boolean = host == "localhost" || host == "127.0.0.1" || host == "::1"

    /**
     * 由中继配置（spool 主机名）注入的可信 ICE 域名：只有这些域名 + 私网 IP + 回环的 TURN/STUN 才被采用。
     * 官方域名始终拒绝；公网第三方 TURN/STUN（如 stun.l.google.com）因不在可信集合内被过滤。
     */
    @Volatile
    var trustedIceHosts: Set<String> = emptySet()

    /** 从 ICE URL（`stun:`/`stuns:`/`turn:`/`turns:host:port?transport=...`）取出主机名；解析失败返回 null。 */
    fun hostOfIce(url: String?): String? {
        if (url.isNullOrBlank()) return null
        var s = url.trim().lowercase()
        val colon = s.indexOf(':')
        if (colon >= 0) s = s.substring(colon + 1)
        val end = s.indexOfFirst { it == '?' || it == '/' }
        if (end >= 0) s = s.substring(0, end)
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            return if (close > 1) s.substring(1, close) else null
        }
        if (s.count { it == ':' } == 1) s = s.substringBefore(':')
        s = s.trimEnd('.')
        return s.ifEmpty { null }
    }

    /**
     * 是否允许该 ICE（TURN/STUN）URL：官方域一律拒绝；允许回环/私网 IP/可信中继域名（[trustedHosts]）。
     * 默认拒绝：第三方公网 STUN/TURN 不在可信集合内会被丢弃。
     */
    fun allowsIceUrl(
        url: String?,
        trustedHosts: Set<String> = trustedIceHosts,
    ): Boolean {
        val host = hostOfIce(url) ?: return false
        if (isOfficial(host)) return false
        return isLoopback(host) || isPrivateIpv4(host) || isPrivateIpv6(host) || host in trustedHosts
    }

    /**
     * VPN/局域网内的 IPv6：回环 `::1`、唯一本地地址 `fc00::/7`（含 Tailscale 的 `fd7a:115c:a1e0::/48`）
     * 与链路本地 `fe80::/10`。文档前缀 `2001:db8::/32` 与公网 IPv6 不在其中。
     */
    fun isPrivateIpv6(host: String): Boolean {
        val h = host.lowercase()
        if (h == "::1") return true
        if (!h.contains(':')) return false
        val first = h.substringBefore(':')
        val prefix = first.toIntOrNull(16) ?: return false
        return prefix in 0xfc00..0xfdff || prefix in 0xfe80..0xfebf
    }

    /**
     * 私网 IPv4（含 VPN/tailnet 的 CGNAT 段 100.64.0.0/10）：10/8、172.16/12、192.168/16、127/8、169.254/16、100.64/10。
     * 这些地址只在 VPN/局域网内可达，不能在公网路由。
     */
    fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127) ||
            a == 127 ||
            (a == 169 && b == 254)
    }
}
