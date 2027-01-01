# FORK_PATH_CONTROL — 通信路径控制（仅私有通道）

目标：App **不向官方服务器上传/同步任何用户数据，不访问任何接收他人信息的官方服务**；
仅允许本方成员之间经私有通道（**VPN/tailnet 内部**：可直连、也可走自有中继 + 本地 mesh 无线）通信。
策略对象：`app/src/main/java/app/getknit/knit/net/EgressPolicy.kt`（默认拒绝）。

## 0. 通道模型（VPN 内：直连或中继均可）

```
       VPN（tailnet，私有地址 100.64/10 等）
   ┌────────────────────────────────────────────┐
   │   ┌─────────┐   ①直连(对等/VPN内IP)   ┌─────────┐  │
   │   │ 手机 App │◄──────────────────────►│ PC 客户端 │  │
   │   └────┬────┘   (经 VPN 隧道的对等直连)   └────┬────┘  │
   │        │ ②经中继                      │          │
   │        └──────► ┌────────────┐ ◄──────┘          │
   │                 │ 自有 spool 中继│                 │
   │                 │ (+TURN 中继)  │                 │
   └─────────────────┴────────────┴─────────────────┘
```

- **私有通道 = VPN（tailnet）**：VPN 内部所有私网地址（`100.64.0.0/10` CGNAT、RFC1918 `10/8`、`172.16/12`、`192.168/16`、回环、链路本地）都允许；`EgressPolicy.isPrivateIpv4` 判定。
- **VPN 内两种路径都允许**：① 对等直连（走 VPN 内私有 IP，数据不过中继）；② 走自有中继（spool 转发，以及通话 TURN 中继）。
- VPN 外：只允许域名白名单（私有中继域名本身可能是 tailnet MagicDNS 域名）——除此之外一律拒绝。
- 官方域名（`getknit.app` 及所有子域）任何情况下阻止。

## 1. 数据传输规则

| 数据流 | 允许的路径 | 禁止的路径 |
|---|---|---|
| 文字/附件/通话信令 | ① 自有私有中继：`wss://<私有域名>/spool/v1`（443）<br>② 本地 mesh：Wi-Fi Aware / BLE / Wi-Fi Direct（不经 IP 网络）<br>③ 局域网直连 / 私有 TURN（该域名的 3478、5349） | 任何官方中继、任何第三方服务器 |
| 媒体（音频/视频通话） | 直连（同网 P2P）或私有 TURN 中继 | 第三方/公共 STUN-TURN（一律过滤） |
| 链接预览抓取 | **不允许**（严格模式整体禁用） | 任意第三方 URL（现 `linkpreview/OkHttpPreviewFetcher`） |
| 语音转写 / 翻译模型下载 | **不允许**（功能不提供在线下载） | `getknit.app/models/...`（官方模型站） |
| 公共中继目录 | **不允许** | `hosted.getknit.app/api/v1/public-spools` |
| 应用更新检查 | **不允许** | `update/` 包的官方更新端点 |
| 统计/遥测/崩溃上报 | 不存在，也不得新增 | — |

原则：**默认拒绝**（fail-closed）。`EgressPolicy.classify` 只把两类判为 PRIVATE：用户配置的私有中继域名
（`Rules.relayHosts` / `Rules.turnHosts`）与回环；解析不出主机的输入一律拒绝。

## 2. 连接目标限制（必须阻止的官方通信范围）

对官方域名 `getknit.app` 及所有子域一律硬阻止（`EgressPolicy.isOfficial`）：

1. `hosted.getknit.app` —— 公共中继目录 API（枚举/发现官方及第三方的公共 spool）
2. `getknit.app/models/...` —— 官方模型下载站（STT `moonshine`、翻译模型等）
3. 官方网页/落地页域名 `getknit.app` 的元数据抓取（App Links 卡片解析不发起请求；外跳浏览器属用户主动行为）
4. `update/` 包的任何版本检查与下载（应用更新）

同时对 **任意第三方主机**（不在 `relayHosts`/`turnHosts` 内）一律拒绝：包括链接预览抓取、任何未列入白名单的 TURN/STUN。

## 3. 失败处理

- **被策略拒绝**：调用点立即失败并抛出/返回「路径受限」错误，**不重试、不降级到其他服务器、不静默改走官方地址**。
- **私有中继不可达**：只对私有中继做现有退避重连；重连目标必须仍在白名单，绝不回退到官方/公共目录。
- **链接预览**：不抓取，消息仍显示纯文本 URL（不阻塞收发）。
- **模型类功能**（转写/翻译下载）：入口置灰/隐藏并提示「严格模式已禁用官方下载」。
- **更新检查**：直接跳过，不提示错误。
- **TURN**：过滤后若没有可用私有 TURN，通话按既有逻辑降级（仅直连/对讲机）。
- 所有拒绝事件写入 field log（不含目标内容），便于排查。

## 4. 后台行为约束

- 不新增任何后台轮询/上报；App 进程内**唯一**的常驻外联是已配置私有中继的 spool 连接（现有退避策略不变）。
- Wi-Fi Aware/BLE/Wi-Fi Direct 本地 mesh 通道照旧（不经过 IP 外网，不受 DNS 策略影响）。
- 应用更新 Worker、模型下载 Worker、公共目录查询在严格模式下不注册/直接返回。

## 5. 落地清单（实施时）

1. `EgressPolicy`（已新增，纯逻辑可测）：白名单判定 + 官方域名硬阻止。
2. 拨号点接入：`OkHttpSpoolDialer`（拨号前 `allows(host)`；不通过则失败并提示）、TURN/STUN 列表过滤
   （`call/StunServers.kt`、`call/OwnIceStore.kt` 等来源统一走 `allows`）。
3. 禁用点：`net/AndroidPublicSpoolDirectory`、`linkpreview/OkHttpPreviewFetcher`、模型下载
   （`SttModelStore` / 翻译模型存储）、`update/AndroidAppUpdate` —— 严格模式下直接短路，不创建请求。
4. 设置项：默认开启（不可通过界面关闭；仅调试构建可改）；界面提示当前为「仅私有通道」。
5. 测试：`EgressPolicyTest`（白名单/官方子域/畸形输入/端口/IPv6 解析）。
