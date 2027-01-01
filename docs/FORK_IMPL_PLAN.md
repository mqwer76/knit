# FORK_IMPL_PLAN — 实施计划（R1–R6）

对应用户需求（2027-01-01）：电脑端使用；文件传输 ≥5GB 且不叠多层加密；≤1 小时视频、数 GB 自动压缩；
续航/性能平衡；视频通话 30/45/60fps 自适应、语音优先、AEC/降噪；应急开关默认关并有清晰提示。

## 0. 基线事实（代码实查）

| 项 | 事实 | 出处 |
|---|---|---|
| 附件加密 | 单层 AES-256-GCM：每 blob 随机 key，`iv \|\| ciphertext`，key 随加密 MessageContent 走；blob 以 SHA-256 内容寻址；TLS/Tailscale 只是中继传输层 | `app/src/main/java/app/getknit/knit/mesh/crypto/AttachmentCrypto.kt` |
| 聊天附件上限 | 8 MiB 内存上限（`AttachmentStore.MAX_BYTES`）；中继附件额度由 spool 广播（`maxAttachBytes`），自建中继现配 128 MiB | `.../data/AttachmentStore.kt`、`.../mesh/spool/ScopeAttachments.kt`、`.../mesh/spool` |
| 近场整文件直传 | `transfer/`：Wi-Fi Direct 一次性组网 VIP 传整个文件，无硬性字节上限常量；受剩余空间（NoSpace 拒绝）与 2 小时唤醒锁约束 | `.../transfer/TransferManager.kt`、`.../transfer/DirectWifi.kt` |
| 短视频策略 | ≤61 秒、480p、30fps、≤4.5MB；内存 muxer 上限 8 MiB；超出回退 "Direct file send" | `.../data/video/VideoEncodePlan.kt`、`.../data/video/VideoTranscoder.kt` |
| 通话 | 纯音频（Opus/DTLS-SRTP）；无 video/camera 代码；硬件 AEC/NS 已接（`setUseHardwareAcousticEchoCanceler` / `setUseHardwareNoiseSuppressor`） | `.../ui/call/WebRtcCallMedia.kt`、`.../call/CallMedia.kt` |
| 质量观测 | 调用统计/质量已有独立文件，可作为自适应帧率的输入源 | `.../call/CallStats.kt`、`.../call/CallQuality.kt` |
| 设置行模式 | 开关行 + 标题/副标题说明（如 "Relay all calls" 默认关） | `.../ui/callsettings/CallSettingsScreen.kt` |

## 1. R2 文件传输 ≥5GB（推荐方案：两条腿、单层加密、零中间层）

**结论**：不引入新协议、不加第二层加密、不设中转服务器。

- **加密保持现状**：`AttachmentCrypto` 单层 AES-256-GCM（硬件 AES 加速下数百 MB/s，不是吞吐瓶颈）；TLS 是传输保护，不算"叠加密"。
- **近场大文件** → 现有 Wi-Fi Direct 整文件直传（`transfer/`）：加分块窗口、断点续传、SHA-256 校验；上限 5GB+ 仅由磁盘空间决定。
- **跨网大文件** → 现有中继分块（`ScopeAttachments`，spool 只存密文块）：把自建中继 `SPOOL_MAX_ATTACH_BYTES` 提到 ≥5 GiB；客户端把 8 MiB 内存附件改造成**磁盘流式分块**（边读边加密边传，块尺寸沿用现有 chunk 约定），消息体加法式加一份 chunk 清单。

**任务**
- T2.1 `AttachmentStore` 流式化：Uri→分块读→AES-GCM→临时文件；图片/表情仍守 8 MiB。
- T2.2 分块清单（加法字段）+ 中继配额对齐 ≥5 GiB（`spool.env` 配置，不改 spool 协议）。
- T2.3 `transfer/` 分块 + 续传 + 校验 + 唤醒锁生命周期（2 小时上限内覆盖 5GB 传输）。
- T2.4 磁盘预检 / 取消 / 续传 / 进度文案（en + zh-rCN）。

## 2. R3 视频：≤1 小时，数 GB 自动压缩

- **≤61 秒**：保持现策略（480p/30fps/≤4.5MB，内存 muxer 不动）。
- **61s < 时长 ≤ 1h**：源文件小 → 原样走大文件通道不重编码；**源文件达数 GB（建议阈值 2 GB）→ 自动压缩**：720p@30fps 硬件编码（HEVC 优先，H.264 兜底）、视频 ~3 Mbps → 1 小时约 1.3 GB，输出到应用缓存文件。
- **>1 小时**：拒绝并提示裁剪。
- **工程改造**：`VideoTranscoder` 增加文件输出模式（现仅 8 MiB 内存 muxer）；`VideoEncodePolicy` 增加长视频/大文件分支；进度 + 可取消。

## 3. R5 视频通话（1:1 先行）

- **媒体缝扩展**：`CallMedia`/`CallSession` 增加视频轨（offer/answer 带 video m-line，本地采集 + 远端/本地渲染）；旧端只答音频即自动降级语音。
- **帧率自适应 30/45/60**：由带宽估计/丢包/RTT 驱动（数据源 `CallStats`/`CallQuality`）；降级顺序 **帧率 → 分辨率 → 码率**，语音轨独立 Opus 始终优先；省电模式封顶 30fps。
- **AEC/NS**：默认沿用 WebRTC 硬件 AEC/NS（现状），加软件兜底开关；设置项默认开启。
- **信令**：复用现有加密 SDP 信令，仅加法呼叫类型字段（遵守 `docs/WIRE_COMPAT.md`）。
- 群视频留 M4。

## 4. R1 电脑端使用（两步走）

1. **大屏/键鼠适配（短期，改 UI 层）**：响应式布局、鼠标悬停/滚轮、Ctrl+Enter 发送、拖拽文件进窗口、外接显示器/平板模式。
2. **真 PC 客户端（中期，独立里程碑 + ADR）**：利用已有互联网中继（spool WSS + TURN），PC 端无需 Wi-Fi Aware/BLE 电台——做 Compose Desktop 轻客户端直连 spool（复用 `protocol/` 与 crypto 的 Kotlin 代码与 spool 协议），与手机同 scope 互通；不产生第二套加密/协议栈。

## 5. R4 续航与性能约束

- 长视频压缩：用户显式触发 + 前台服务通知（可取消）；默认等充电/空闲；硬件编码优先；同时只跑一个转码任务。
- 通话自适应看电量：省电模式压回 30fps。
- 大文件传输：前台服务、不强制网络类型、可暂停/续传。
- 不新增常驻服务或轮询；所有新能力仅按需启动。

## 6. R6 应急开关（默认不推荐开 + 界面清晰提示）

- 新增「应急（不推荐）」设置分组，沿用现有 ToggleRow 模式：默认 **关** + 副标题写明何时用、副作用（en + values-zh-rCN）。
- 已符合现状：`Relay all calls` 默认关。
- 新增项：视频通话帧率上限（自动 30/45/60 / 固定某档）、回声消除与降噪（默认开）、长视频自动压缩（默认开，注明阈值）。

## 7. 实施顺序

| 步骤 | 内容 | 验收 |
|---|---|---|
| M1.1 | 附件流式 + 分块清单 + 中继配额 ≥5GB | 单测 + 编译 + 双机大文件实测 |
| M1.2 | 长视频文件输出 muxer + 自动压缩策略 | 单测 + 1h 视频实测 |
| M1.3 | 视频通话视频轨 + fps 阶梯 + AEC/NS 开关 | 三路径实测 + 旧端降级 |
| M1.4 | 大屏/键鼠适配 | 截图对比 |
| M1.5 | PC 轻客户端（ADR 先行） | 中继互通演示 |

每步要求：strings（en + zh-rCN）、测试、`wechat-fork` 提交推送、APK 构建验证。
注：改动前应按仓库规范用 `scripts/adr.py` 建 ADR（需在带 Python 的环境执行）。

## 8. 三层配套：App + 自有中继 + 电脑端

新能力不是 App 单方面能完成的：必须 **自有中继（knit-spool fork：`mqwer76/knit-spool`，AGPL-3.0-or-later）配合**，
并且 **电脑端（PC）也要覆盖**，三端共用同一私有通道（`EgressPolicy` 只放行私有域名）。

### 8.1 中继侧（knit-spool，仅自有部署）

| 支持项 | 现在 | 要做的 |
|---|---|---|
| 大附件配额 | `SPOOL_MAX_ATTACH_BYTES=128 MiB` | 部署配置提到 **≥5 GiB**（配置项，不改 spool 报文协议） |
| 存储水位 | `SPOOL_MAX_BYTES=512 MiB` | 至少 `6 GiB+`（否则 5GB 上传会被水位顶掉/驱逐旧 scope） |
| 分块上限 | 沿用现有 ScopeAttachments 分块 | 核对单 scope 分块总数/单块上限能否覆盖 5GiB；不足则在 **knit-spool fork 里加法放宽**（不改既有 wire 语义） |
| 路径控制配合 | Caddy 只开 `/spool/v1 /healthz /source` | 保持；**不向官方公共目录（hosted.getknit.app）登记**；`/source` 保留版本与许可声明 |
| 通话 | 自建 pion TURN（udp/3478 + tls/5349，REST 密钥） | 继续由中继提供 TURN；视频通话沿用同一 TURN 与 TTL/TURN_SECRET |
| 许可 | AGPL-3.0-or-later | fork 公开源码即满足 AGPL §13（网络服务须提供对应源）；改动走分支，不破坏上游协议 |

### 8.2 电脑端（PC 客户端）

PC 端定位为 **"中继在线客户端"**：不需要 Wi-Fi Aware / BLE 电台，直连自有 `wss://<私有域名>/spool/v1`，
复用 `protocol/` 与 crypto 的 Kotlin 实现，同 scope 与手机互通；同样受 `EgressPolicy` 约束（只允许私有域名）。

- **PC 承担的能力**：大文件收发（磁盘流式分块、直落盘，无 8 MiB 内存限制）；长视频自动压缩
  （ffmpeg/硬件编码，阈值同 App：≥2GB 自动压）；1:1 视频通话的桌面端渲染与摄像头采集。
- **第一步（P0）**：中继在线文字/文件互通 + 5GB 大文件传输；**P1**：长视频压缩与视频通话桌面端。
- **交付形态**：`knit-pc/` 独立仓库（或 fork 的 `desktop/` 分支），Compose Desktop 或轻量 JVM 客户端；
  许可与主 fork 一致（GPL-3.0-or-later）。

### 8.3 三端责任矩阵

| 能力 | App | 自有中继（knit-spool fork） | PC 客户端 |
|---|---|---|---|
| 5GB 文件 | 流式分块上传 | 配额 ≥5GiB + 水位/分块上限 | 磁盘流式，直落盘 |
| ≤1h 视频自动压缩 | Media3 硬编 → 文件 muxer | 配额 | ffmpeg / 硬件编码 |
| 视频通话 30/45/60fps | 视频轨 + 帧率阶梯 + AEC/NS | TURN 中继 | 桌面渲染 + 摄像头 |
| 通信路径控制 | `EgressPolicy` 白名单 | 仅私有 Caddy，不登记公共目录 | 同策略 |
| 应急开关 | 设置默认关 + 清晰提示 | `SPOOL_*` 配置开关 | 同上 |
