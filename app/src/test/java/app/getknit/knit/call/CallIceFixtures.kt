package app.getknit.knit.call

/**
 * ICE hosts used by upstream call fixtures. fork 路径控制默认拒绝一切公网第三方 STUN/TURN；
 * 这些测试专测 URL 解析/票据/连通流程而非出口封锁，因此在 @Before 里临时标为可信中继 ICE，
 * @After 恢复，生产策略与 EgressPolicyTest 保持不变。
 */
internal val TEST_ICE_HOSTS =
    setOf(
        "lab.example",
        "other.example",
        "third.example",
        "fourth.example",
        "fifth.example",
        "old.example",
        "old2.example",
        "pay.example",
        "stun.example",
        "turn.example",
        "stun.example.org",
        "turn.example.org",
        "t.example.org",
        "a.example.org",
    ) + (0..24).map { "s$it.example.org" } + (1..24).map { "t$it.example.org" }
