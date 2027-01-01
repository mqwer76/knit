# B4 + C2 方案：UI 接入大文件与长视频自动压缩

> 范围：App 端 B4（>8 MiB 大文件从选择器到收发展示）与 C2（视频文件输出 muxer + ≥2 GiB 自动压缩），
> 与已推送的 B1–B3（`LargeFileSealer` / `LargeBlobStore` / `DiskAssembly` / `LargeAttachmentIngest` /
> `LargeAttachmentCrypto`）和 C1（`LongVideoPolicy`）对接。
> 原则：**单层 AES-256-GCM 不叠加密；不绕过图片筛查；只在私有通道内传输；不把多 GiB 读进内存。**

---

## 1. 现状接缝（可直接落手的位置）

| 层 | 现有入口 / 接缝 | 现状限制 | B4/C2 接法 |
|---|---|---|---|
| UI 视频选择 | `ui/chat/ChatViewModel.kt`: `attachVideo` (4693) → `_longVideo` ("Send the first 61 seconds?") → `encodeVideo` (4730) → `attachments.ingestVideo` | 只认 `VideoEncodePolicy.cuts` (>61 s)，只有"裁前 61 秒 / 取消"两选；`VideoTranscoder.export` 写死 `MemoryMp4Muxer.Factory(8 MiB)` + `UNUSED_OUTPUT_PATH` | 改为三分支：<61 s 原短视频路径；61 s–1 h 按大小选原样/压缩；>1 h 拒绝提示裁剪。C2 给 `export` 加文件输出模式 |
| UI 文件选择 | `ChatViewModel.attachFile` (4767) → `attachAsFile` (4814) → `attachments.ingestFile` → `stage` (5206) | `ingestFile` 在 `advertised > MAX_BYTES(8 MiB)` 处直接 `Failed(TooLarge)` | >8 MiB（≤6 GiB、非图片、非安装包）改走 `LargeAttachmentIngest`，返回带 `large` 描述符的 `IngestResult.Success` |
| UI 状态 | `_videoEncoding: StateFlow<Float?>`、`_longVideo`、`videoJob`、`_events`、`_pendingAttachment` | 只有一个百分比进度与一个 61 s 询问 | 增加一个统一的 `CompressionPrompt`（长视频处置询问）与 `BackgroundWork`（进度/取消/电量等待），沿用 `_videoEncoding` 与 `videoJob` 的取消语义 |
| 发送核心 | `mesh/MeshManager.kt`: `sealAttachment` (6282)、`MessageEntity` (4114–4135) | B3 已接：`attachment.large` 命中 `largeBlobs` 直接返回 `SealedAttachment`；`attachmentSize = large.plainBytes` | B4 只需在 UI 填入 `Ingested(large = descriptor, ...)`，消息体继续复用既有 `attachmentHash / attachmentKey / attachmentSize` |
| 视频编码策略 | `data/video/VideoEncodePolicy.kt`、`LongVideoPolicy.kt` (C1) | C1 已给决策/档位/电量门控；`VideoTranscoder` 尚无文件输出 | C2 给 `VideoTranscoder` 加 `File` 输出重载，保留短视频内存路径不动 |
| 接收与展示 | `ui/image/BlobFetcher.kt`、`ui/chat/AttachmentExport.kt`、`mesh/InboundPipeline.onObtained` | 都假设密文在 Room `blobs`、以 `ByteArray` 调 `AttachmentCrypto.open` | B4-B：按 `attachmentSize` 分流——>8 MiB 从 `LargeBlobStore` 取密文，`LargeAttachmentCrypto.decryptTo` 落明文文件供预览/导出，不进内存 |

---

## 2. 用户流程与决策矩阵

### 2.1 选择视频（`attachVideo`）

探测 `advertisedSize(uri)` + `videoDurationMs(uri)`，按 `LongVideoPolicy.decide` 分流：

| 时长 | 大小 | UI 行为 |
|---|---|---|
| ≤61 s | 任意 ≤8 MiB | 原路径：短视频压缩（480p/30 fps/≤4.5 MB 内存 muxer），不变 |
| ≤61 s | >8 MiB | 按大文件通道：不重编码，直接走 B4 文件分流（保持画质） |
| 61 s – 1 h | <2 GiB | **不重编码**，直接走 B4 大文件通道（原画质、原文件） |
| 61 s – 1 h | ≥2 GiB | 弹「自动压缩」询问（默认勾选，显示目标 720p30 / ~1.4 GB 与省电档选项）；用户确认后 C2 文件输出压缩 → B4 通道 |
| >1 h | 任意 | 拒绝并提示「超过 1 小时，请先裁剪再发送」，不提供静默截断 |
| 任意 | >6 GiB | 拒绝并提示「超过单文件 6 GiB 上限」 |

### 2.2 选择文件（`attachFile`）

1. `FileTypes.isInstallable` → 拒绝安装包的现有提示不变；
2. 图片（含伪装扩展名的图片签名）→ 仍走 `AttachmentStore` 图片缩放 + NSFW 筛查，**不进大文件通道**；
3. ≤8 MiB → 原 `ingestFile` 路径不变；
4. >8 MiB 且 ≤6 GiB → `LargeAttachmentIngest.ingest(context.contentResolver.openInputStream(uri), ...)`，进度接到 `_videoEncoding`（复用进度条），取消即关闭流并删临时文件；
5. 中继配额不足（`LargeTransferPolicy.fitsRelay(size, relayMaxAttachBytes)` false）→ 明确提示「当前私有中继单附件上限不足，文件只会在 VPN 内直连时可达」，不静默失败。

### 2.3 压缩期间 UI 与续航（`LongVideoPolicy.shouldWaitForPower`）

- 用户显式触发 + 前台服务通知（进度 + 取消按钮）；同一时刻只允许一个转码任务（`videoJob` 单一句柄 + 全局单任务锁）。
- 默认档 `BALANCED`（720p30@3 Mbps，HEVC 优先/H.264 兜底）；低电量（<30%）且未充电时弹出「电量较低，是否等充电后再压缩 / 仍要现在压缩（省电档）」；省电档 480p24@1.8 Mbps。
- 进度可取消：取消即 `transformer.cancel()` + 删除输出缓存文件 + 清 `_videoEncoding`，不留下半成品。

---

## 3. 工程改动清单

### C2：`VideoTranscoder` 文件输出 muxer
1. `data/video/VideoTranscoder.kt`：
   - `export(...)` 增加 `outputFile: File? = null` 参数；`outputFile == null` 走原 `MemoryMp4Muxer.Factory(OUTPUT_MAX_BYTES)` + `UNUSED_OUTPUT_PATH`，**短视频行为逐字节不变**；
   - 非 null 时使用 Media3 默认文件 muxer，`built.start(composition(...), outputFile.absolutePath)`，进度仍由 `ProgressHolder` 轮询（250 ms），取消时 `transformer.cancel()` 并删 `outputFile`；
   - 新增 `transcodeTo(source: Uri, plan: LongVideoPolicy.Plan, outputFile: File, onProgress)`，返回 `File?`，按 `LongVideoPolicy` 档位写 `VideoEncoderSettings`（HEVC 优先），硬件编码优先。
2. `data/AttachmentStore.kt`：`ingestVideoLarge(uri, tier, onProgress)` — 探测时长/大小 → `LongVideoPolicy.decide(Compress)` → `VideoTranscoder.transcodeTo` 落到 cache 文件 → `LargeAttachmentIngest.ingest` 流式加密入 `LargeBlobStore` → 返回带 `large` 描述符的 `IngestResult.Success`；临时明文文件随即删除。
3. 单测：`VideoTranscoder` 文件输出路径与取消/失败清理（Android instrumented 或 Robolectric 可用时）；`LongVideoPolicy` + `AttachmentStore` 决策路径 JVM 单测。

### B4：UI 与消息层接通
1. `ui/chat/ChatViewModel.kt`：
   - `attachVideo` / `encodeVideo` 接入第 2.1 节决策矩阵与 `CompressionPrompt`；
   - `attachAsFile` 接入第 2.2 节大文件分流；进度与取消复用 `_videoEncoding` / `videoJob`；
   - `stage()` 对 `Ingested.large` 不调用 `blobs.deleteIfUnreferenced(result.ingested.hash)`（大文件没有 Room 明文 blob）。
2. `ui/chat/ChatScreen.kt`：新增两个可组合提示（自动压缩询问、低电量等待询问），文案与现状 `_longVideo` 提示风格一致。
3. 接收与展示（B4-B）：
   - `mesh/InboundPipeline.onObtained(hash)`：若 `blobs.bytes(hash) == null` 且 `largeBlobs.exists(hash)`，从加密消息体取 `attachmentKey`，用 `LargeAttachmentCrypto.decryptTo` 落明文文件，再按同一筛查/入库路径交给现有消息行；
   - `ui/chat/AttachmentExport.kt` / `ui/image/BlobFetcher.kt`：>8 MiB 时读取明文文件流而不是 ByteArray，导出用文件流复制；
   - `ui/chat/ChatScreen.kt` 文件气泡：显示 `attachmentName` + `attachmentSize`（既有字段），不预加载整文件。

### 红线检查
- **不叠加密**：`LargeAttachmentIngest` 只做 `AttachmentCrypto` 同款单层 GCM；`sealChunk` 是 spool 传输封装，与附件密钥分离。
- **图片筛查**：大文件通道拒 `image/` 前缀；接收侧落盘后对 keyed 附件仍按 MIME 盲筛（沿用 `InboundPipeline.onObtained`）。
- **路径控制**：所有出口仍经 `EgressPolicy`，官方域与公网第三方一律拒绝；中继配额不足要给清晰提示。
- **Windows / Android 文件句柄**：删除临时文件前必须关闭所有流（本会话已踩过两次）。

---

## 4. 分步里程碑与验证

| 步 | 内容 | 验证 |
|---|---|---|
| C2-A | `VideoTranscoder` 文件输出模式 + `transcodeTo` | 短视频内存路径回归全绿；文件模式非空输出、进度、取消清理 |
| B4-A | `AttachmentStore` 大文件分流 + `ChatViewModel` 决策/进度/取消 + `stage()` 适配 | UI 决策矩阵单测 + 编译/安装；选 9 MiB 文件显示进度并可取消 |
| B4-B | 接收侧 `InboundPipeline`/`AttachmentExport`/`BlobFetcher` 流式分流 | ≥2 GiB 收发不触发 `OutOfMemoryError`，导出与原件 SHA-256 一致 |
| C2-B | `ingestVideoLarge` 端到端（≥2 GiB → 720p30 → ~1.4 GB） | 1 小时样片转码 + 低电量门控提示实测 |

> 与中继/PC 的关系：中继 `SPOOL_MAX_ATTACH_BYTES=6 GiB`（`attach-limits-long` 分支）与 PC 的
> `SpoolSession` 已就绪；本方案只补 App 的最后一段 UI 与文件 muxer，不改动线上协议。
