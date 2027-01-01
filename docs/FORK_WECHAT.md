# FORK_WECHAT — 微信化改造与视频通话评估（fork 专属）

本文是 fork 分支 `wechat-fork` 的总纲：基线评估、许可边界、协议约束、差距清单与路线图。
它是 fork 自己的文档，不改变上游任何规范；与上游规则冲突时，以上游规则为准（除 fork 明确声明放宽的项外）。

## 1. 目标

1. **交互与功能尽量接近微信**：会话列表、聊天页输入栏、通讯录、通话入口、二维码加好友等日常路径的
   信息架构与操作习惯向微信靠拢（**只借鉴交互模式，不使用腾讯/微信的商标、图标、素材或专有协议**）。
2. **完全兼容现有中继能力**：不改 `docs/SPOOL_PROTOCOL.md` 描述的线路协议；私有中继
   `knit-spool`（0.9.0-dev.3 Win10，自建 Caddy TLS + TURN）继续可用，客户端连接形态
   `wss://HOST/spool/v1?k=<TOKEN>` 与既有邀请/票据流程不变。
3. **新增视频通话**：在现有 1:1 语音通话的基础上扩展媒体层与界面，先做 1:1 视频，旧端自动降级语音。
4. **合规**：全程遵守 GPL-3.0-or-later（`COPYING`）与上游贡献规范（`CONTRIBUTING.md`、DCO）。

## 2. 基线快照（评估时）

| 项 | 值 |
|---|---|
| 上游仓库 | getknit/knit，分支 `main`，评估时 HEAD `d47b89d`（2.14.0 Unreleased，shallow clone） |
| 许可 | GPL-3.0-or-later（根 `COPYING`）；中继 `getknit/knit-spool` 为 AGPL-3.0-or-later |
| 语言/UI | Kotlin 2.5.0 · Jetpack Compose（Material 3） |
| 构建 | AGP 9.5.3 / Gradle 9.9.3 / JDK 21 · minSdk 29 · targetSdk 36 · compileSdk 37.1 |
| 关键依赖 | Koin、Room 3 + SQLCipher、Tink、OkHttp、Coil 3、Media3、WebRTC `150.7871.10`（见 `gradle/libs.versions.toml`） |
| 源码规模 | app 主源约 2700 个 `.kt`，另有 wear / watchface / watchface-monogram / baselineprofile / detekt-rules 等模块 |
| 本地化 | `app/src/main/res/values-zh-rCN` 等 8 种语言 |

## 3. 现有功能盘点（Knit vs 微信）

**已有、可直接对标微信的部分**

| 微信能力 | Knit 现状 | 说明 |
|---|---|---|
| 会话列表 | 已有 | 未读、草稿（`Draft:` 前缀）、置顶消息、免打扰、搜索 |
| 单聊 / 群聊 | 已有 | 1:1 DM 与多人群聊，E2E 加密 + 前向保密 |
| 消息类型 | 已有 | 文本、表情回应、@提及、引用（quotes）、图片、视频、文件、语音条、位置、链接预览 |
| 已读/送达 | 已有 | ✓ / ✓✓ / 已读圆点，可全局关闭 |
| 加好友 | 已有 | 二维码 / 分享链接（contact card），安全号校验 |
| 群能力 | 部分 | 群头像、@全体、群聊加密；不见群公告/踢人/转让群主 |
| 语音通话 | 已有 | 1:1 语音（WebRTC，Wi-Fi Direct 直连或经 TURN）+ 语音对讲机；群语音（mesh 通话） |
| 朋友圈 / 动态 | 无 | 无此概念 |
| 贴纸/表情包 | 已有 | 第三方贴纸包机制，见 `docs/STICKER_PACKS.md` |
| 多端/账号 | 无 | 无账号、无手机号；身份=本机密钥；有加密备份/恢复 |
| 语音转文字/翻译 | 已有 | 端侧 Moonshine 转写与离线翻译 |

**缺口（按相对微信的感知排序）**

1. **视频通话** —— 完全没有：`app/src/main/java/app/getknit/knit/call/CallMedia.kt` 明确写着
   "audio only"，`call/` 下没有任何 video/camera 相关符号（`ui/camera` 只用于聊天拍照）。
2. **外围信息架构** —— 缺微信式底部四栏（会话/通讯录/发现/我）的聚焦结构；首页以聊天列表+附近广播为主。
3. **聊天输入栏形态** —— 缺微信式"按住说话 / 输入框 / 表情 / 加号面板"的固定布局（语音条已有，入口不同）。
4. **会话级操作** —— 会话置顶（目前只有消息置顶）、多选转发、撤回（本地无撤回动作，需新增加密控制帧）、
   消息引用入口体验。
5. **群管理** —— 群公告、成员管理、群昵称。
6. **朋友圈/动态** —— 无；工程量大且与"无服务器"原则冲突（只能做成 mesh 广播式动态），列为远期可选。

**明确非目标（不做）**

- 支付/红包/小程序/公众号/视频号等需要服务端生态的能力；
- 手机号注册、云端消息漫游、服务端好友关系；
- 引入 GMS/闭源 SDK/任何遥测。

## 4. 协议与兼容性约束（硬边界）

1. **Mesh 线路不可破坏**：任何帧格式变更都要按 `docs/WIRE_COMPAT.md` 走加法式演进；若必须破坏，
   记入 `docs/NEXT_WIRE_BREAK.md` 留待上游合并，不在 fork 里私自破坏。改 wire 要走 `vectors/` 向量与
   mesh/lab 场景测试。
2. **中继 (spool) 协议冻结**：`docs/SPOOL_PROTOCOL.md` 是规范文本；fork 不新增也不修改中继报文类型。
   视频通话不经过 spool 转发媒体流（spool 是存储转发消息/附件的中转，不是媒体服务器）。
3. **通话信令复用现状**：语音通话已经通过加密 DM 信令交换 SDP（offer/answer）、candidate、ICE 重启
   （见 `docs/VOICE_CALLS.md` 与 `app/src/main/java/app/getknit/knit/ui/call/WebRtcCallMedia.kt`）。
   视频通话在同一信令上扩展 SDP 的 video m-line 与呼叫类型标记，属于**加法**：旧端只协商音频即为
   语音通话，必须验证旧端不会崩溃或卡死。
4. **TURN 容量**：视频通话（约 0.5–2 Mbps/路）经自建 TURN 中继时服务器带宽是上行+下行双份，
   部署侧需评估；「Relay all calls」开关语义保持：开启即全部走 TURN，视频仍受 TURN UDP/TLS 端口支持。
5. **安全语义不变**：媒体仍走 DTLS-SRTP，E2EE 不被削弱；不上传任何遥测；权限仅在通话时申请。

## 5. 视频通话方案（方案级，实现前需补 ADR）

现状：`CallMedia` → `CallSession` 是纯音频媒体缝（seam），实现为 `ui/call/WebRtcCallMedia.kt`
（libwebrtc 150.7871.10，Opus over DTLS-SRTP）；`CallManager` 负责呼叫状态机（振铃/接听/挂断/ICE 重启/
Wi-Fi Direct 直连腿/对讲机兜底）。

改造点（由内向外）：

1. **媒体层扩展**（核心）：在媒体缝上加视频轨能力——本地采集（Camera2/CameraX → 纹理）、远端/本地渲染
   （SurfaceViewRenderer 小窗）、开关摄像头、前后摄切换、编解码交由 libwebrtc 内置（优先硬件 H.264/VP8）。
   既有纯音频调用路径保持零回归。
2. **信令加法**：呼叫邀请里增加"视频/语音"类型标记；SDP 里带 video m-line 的条件协商；
   旧端只答音频 → 自动降级语音（WebRTC 标准 m-line 协商天然支持，需在 SDP 守卫里白名单校验）。
3. **界面**：全屏通话页（本地小窗、远端全屏、底部 挂断/静音/扬声器/摄像头/切换镜头 按钮）、来电视频预览、
   通话最小化横条；振铃/铃声沿用现有 `CallTones`。
4. **权限与合规**：CAMERA / RECORD_AUDIO 运行时授权时机改为"视频通话发起/接听时"；前台服务类型补齐。
5. **测试**：JVM 侧信令/SDP 单测 + 现有的通话状态机测试扩展；真机双机联调清单。

## 6. 分阶段路线图

| 阶段 | 内容 | 验收 |
|---|---|---|
| M0（本轮完成） | 源码基线、评估文档、fork 规则、构建脚本、工作区清理 | 文档提交到 `wechat-fork`；可一键构建 debug APK |
| M1 | 微信式信息架构：底部四栏与聊天页输入栏改版（纯 UI 层，不动协议） | 截图对比；现有测试通过 |
| M2 | 聊天细节：会话置顶、多选转发、撤回（加法控制帧或本地）、群公告 | 双机 mesh + 中继回归 |
| M3 | **1:1 视频通话**（媒体缝扩展 + 信令加法 + 全屏通话页） | 同局域网直连 / TURN 中继 / Wi-Fi Direct 三路径各验一次；旧端降级语音 |
| M4 | 群视频（谨慎评估）/ 朋友圈式动态（可选） | 视 M3 结果决定 |

## 7. 许可与合规清单

- **GPL-3.0-or-later**：fork 整体继续 GPL；对外分发 APK/二进制时须同时提供对应源码（Corresponding
  Source），保留 `COPYING` 与版权声明，修改文件保留原声明并注明变更。
- **上游署名**：保留 `README.md` 上游来源与作者信息；fork 的改动自我标注在 `FORK.md`。
- **新增依赖**：仅允许 GPL 兼容许可（Apache-2.0/BSD/MIT 等）；同步更新 `THIRD-PARTY-NOTICES.md`；
  禁止闭源 SDK、禁止 GMS。
- **商标**：不得使用 "微信/WeChat" 名称、Logo、对话气泡图标等腾讯素材；"接近微信"仅指交互形态。
- **发布隔离**：fork 使用独立 applicationId 与自签名（不与上游官方 APK 混装/覆盖），避免冒充上游发布。
- **中继侧**：`knit-spool` 为 AGPL-3.0-or-later 独立仓库，本 fork 不改其代码；客户端仍按原方式连。

## 8. 仓库治理（fork 结构）

- **分支**：`main` 仅跟随上游（镜像，不提交）；`wechat-fork` 为开发分支，初始提交含本文档、
  `.agents/rules/fork.md`、`FORK.md`、`build-apk.cmd`。
- **目录**：沿用上游布局；fork 文档不进入上游 `docs/` 的既有规范体系之外的文件名，不修改上游规范文本。
- **冗余清理**：工作区删除损坏的半拷贝目录（旧 broken 备份、残缺 knit-spool 两份、旧构建日志）；
  上游仓库内部文件不做删除（增加上游面最小化）。
- **同步上游**：定期 `git fetch upstream && git rebase upstream/main wechat-fork`；冲突优先保协议/测试文件。

## 9. 附：本轮评估的验证记录

- `git clone --depth 1 https://github.com/getknit/knit.git`（LFS 参考图未拉取，`screenshotTest` 的 PNG 为指针，
  不影响构建；`local.properties` 指向本机 SDK）。
- 源码结构核对：`app/src/main/java/app/getknit/knit/` 下 25 个包；`call/` 48 个文件，无 video/camera 符号。
- 通话规格：`docs/VOICE_CALLS.md` §1–5（Overview / Spool side: TURN provisioning / Signaling (client) /
  Tests / Open questions）。
- 许可：`COPYING` 为 GPLv3 全文；`CONTRIBUTING.md` 要求 DCO sign-off 与 GPL-3.0-or-later 贡献授权。
