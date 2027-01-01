# Knit（fork）—— 微信化交互 + 视频通话

本仓库是 [getknit/knit](https://github.com/getknit/knit) 的 fork，目标：在**完全兼容现有中继能力**
（`getknit/knit-spool`，自建 TLS + TURN）与上游线路协议的前提下，把交互与功能做到尽量接近微信，
并新增视频通话。上游 Knit 是 Android 10+ 的离线网状通讯（Wi-Fi Aware + BLE + 可选 Internet relay）
开源项目，本 fork 继承其全部能力。

- **许可**：GPL-3.0-or-later（见 `COPYING`）。分发本 fork 的 APK 时必须同时提供对应源码，并保留版权声明。
- **上游所有权**：Knit 及其名称归原作者所有；本 fork 与上游官方发布无关联，使用独立签名与包名，
  不会覆盖官方安装。
- **"接近微信"的边界**：只借鉴交互结构与操作习惯；**不使用**腾讯/微信的商标、图标、素材或专有协议。

## 文档

| 文档 | 内容 |
|---|---|
| `docs/FORK_WECHAT.md` | **先读这个**：现状评估、微信化差距清单、视频通话方案、路线图、合规清单 |
| `.agents/rules/fork.md` | fork 开发规则（给编码代理/贡献者的硬约束） |
| `AGENTS.md` | 上游路由总纲，仍然有效；fork 规则已登记在路由里 |
| `CONTRIBUTING.md` | 上游贡献规范（DCO sign-off、GPL 授权）；fork 同样适用 |
| `docs/VOICE_CALLS.md` | 现有语音通话与信令规格（视频通话在其上做加法） |
| `docs/SPOOL_PROTOCOL.md` | 中继线路协议（**冻结，不改**） |
| `docs/WIRE_COMPAT.md` | wire 兼容契约（改任何帧前必读） |

## 分支

- `main`：上游镜像，不提交（便于 rebase/同步上游）。
- `wechat-fork`：开发分支，所有改动在这里；当前含评估文档、fork 规则与构建脚本。

## 构建（Windows，本机）

依赖：JDK 21、Android SDK（platform 37.1 + build-tools 37.0.0）、Gradle 9.9.3 —— 本工作区已备在
`../knit-runtime/`（`jdk-21.0.13.1+2`、`android-sdk`、`tools/gradle-9.9.3`）。

```bat
build-apk.cmd
```

等价于：

```bat
set JAVA_HOME=..\knit-runtime\jdk-21.0.13.1+2
set ANDROID_HOME=..\knit-runtime\android-sdk
..\knit-runtime\tools\gradle-9.9.3\bin\gradle.bat :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`；日志 `build-user.log`。
`local.properties`（git 忽略）里 `sdk.dir` 指向本机 Android SDK。
其他命令（测试、静态检查、瘦身开关 `-Pslim=true` / `-Pcalls=false` 等）见 `CONTRIBUTING.md` 与 `AGENTS.md`。

## 当前状态

- M0（本轮）：评估完成；fork 规则与项目说明已就位；工作区冗余已清理；APK 构建待执行。
- 下一步：M1 微信式信息架构 → M2 聊天细节 → M3 **1:1 视频通话**（详见 `docs/FORK_WECHAT.md`）。

## 贡献

沿用上游 `CONTRIBUTING.md`（行为准则、DCO 签名、GPL-3.0-or-later 贡献授权），并额外遵守
`.agents/rules/fork.md` 的硬边界：许可合规、wire 加法式、spool 协议冻结、旧端降级、隐私不减弱、不用微信素材。
