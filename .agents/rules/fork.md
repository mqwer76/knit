# Fork rules — 微信化交互与视频通话（仅 `wechat-fork` 分支）

本文件约束 fork 分支上的每一次改动。上游 `AGENTS.md` 的全部路由与规则继续有效；
本文件只补充 fork 的硬边界，冲突时上游的 wire/测试/许可规则优先。

## 不可协商的边界

- **许可**：保持 GPL-3.0-or-later（根 `COPYING`）；提交带 DCO sign-off（`git commit -s`）；新依赖必须
  GPL 兼容并同步更新 `THIRD-PARTY-NOTICES.md`；不引入 GMS、闭源 SDK 或任何遥测。
- **不碰商标**：不使用微信/WeChat 的名称、Logo、图标、字体等腾讯素材；"像微信"只指交互结构。
- **线路协议加法式**：任何帧/协议改动先读 `docs/WIRE_COMPAT.md` 与 `docs/SPOOL_PROTOCOL.md`；
  spool 协议冻结，不做任何报文变更；必须破坏 wire 时写进 `docs/NEXT_WIRE_BREAK.md` 而不是直接改。
- **中继兼容**：所有新能力必须能在现有私有中继（`knit-spool` + Caddy TLS + TURN，连接形态
  `wss://HOST/spool/v1?k=<TOKEN>`）下工作；视频媒体流不进 spool，只走 WebRTC（P2P/TURN）。
- **旧端降级**：视频呼叫对旧版本客户端必须降级为语音或明确拒绝，不能崩溃、卡死或静默丢失消息。
- **安全不减弱**：E2EE、前向保密、DTLS-SRTP、权限最小化（摄像头只在通话中开启）不得放宽；
  新增权限弹窗须有明确触发点。
- **隐私**：不新增网络请求、不上报崩溃/统计；离线上限保持（无账号、无手机号）。

## 改动的落点

- **UI 微信化**：先读 `.agents/context/ui.md` 与 `.agents/rules/coding.md`；新屏幕进 `ui/` 既有分包，
  文案进资源文件（英文 `values` 为主，同步 `values-zh-rCN`），不硬编码中文；新增 `@Preview` 按
  `.agents/context/testing.md` 处理截图测试。
- **视频通话**：先读 `.agents/context/calls.md` 与 `docs/VOICE_CALLS.md`；媒体缝扩展保持纯音频路径
  零回归；信令只做加法；实现前用 `scripts/adr.py new` 立一条 ADR，方案总览见 `docs/FORK_WECHAT.md`。
- **文档**：改 `.agents/` 或 `docs/` 的 Markdown 后运行 `scripts/doc-lint.py`（本机无 python 时人工核对：
  反引号里的路径/符号必须真实存在）。
- **构建**：遵 `.agents/rules/build-and-test.md`；Windows 本机一键脚本 `build-apk.cmd`。

## 流程

- 工作在 `wechat-fork` 分支；`main` 只跟随上游，不提交。
- 一个主题一个提交，提交信息沿用上游风格（`feat(...): ...` / `docs(...): ...`），带 `Signed-off-by`。
- 改动前先在本文件与 `docs/FORK_WECHAT.md` 里确认所属阶段（M1–M4），不越阶段扩 scope。
