# 参与 Lead 开发

[首页](README.md) · [架构与协议](docs/architecture.md) · [部署与配置](docs/deployment.md) · [审查验证记录](docs/review-testing.md)

## 找到相关代码

| 想修改的行为 | 从这里开始 |
| --- | --- |
| 手机启动、配置与授权 | [应用入口](app/app/src/main/java/com/lead/remoteassist/Lead.kt) · [配置存储](app/app/src/main/java/com/lead/remoteassist/ConfigStore.kt) · [共享服务](app/app/src/main/java/com/lead/remoteassist/ScreenShareService.kt) |
| 手势校验、去重与系统执行 | [动作参数](app/app/src/main/java/com/lead/remoteassist/ControlInput.kt) · [动作记录](app/app/src/main/java/com/lead/remoteassist/ControlLedger.kt) · [无障碍服务](app/app/src/main/java/com/lead/remoteassist/RemoteControlAccessibilityService.kt) |
| 采集、编码与时间戳直连 | [屏幕采集](app/app/src/main/java/com/lead/remoteassist/ScreenCapture.kt) · [中继编码](app/app/src/main/java/com/lead/remoteassist/RelaySink.kt) · [视频数据通道](app/app/src/main/java/com/lead/remoteassist/TimestampedVideoChannel.kt) |
| 会话、邀请、恢复与隧道 | [Go 服务](core/service.go) · [GOST 与配置解析](core/tunnel.go) · [Cloudflare](core/cloudflare.go) |
| 浏览器会话、输入与解码 | [会话](web/src/session.js) · [手势](web/src/gestures.js) · [媒体](web/src/relay.js) · [界面组件](web/src/components/) |
| 构建与发布 | [本地构建](build.ps1) · [Android 工作流](.github/workflows/android.build.yml) · [发布脚本](.github/scripts/publish-android.cjs) |

## 搭建开发环境

使用 Node 24、[Go 模块](core/go.mod)指定的工具链（当前 Go 1.27.5）、JDK 17、Android SDK 36、Build Tools 35.0.0 和 NDK 28.2.13676358，使用仓库中的 Gradle wrapper。设置 `ANDROID_HOME`、`ANDROID_NDK_HOME`、`JAVA_HOME`，将 Go 安装工具的 bin 目录加入 `PATH`。

从仓库根目录安装并构建 Web，供 Go 的 `go:embed` 使用：

```powershell
npm.cmd ci --prefix web
npm.cmd run build --prefix web
```

完整本地签名构建运行 `./build.ps1`，需保留本机未跟踪的 `app/signing.properties` 和密钥库。构建顺序为 Web → Go 测试及静态检查 → Go Mobile AAR → Gradle → APK 签名与对齐校验。修改 Web 或 Go 后必须重新生成 `core/lead.aar`，单独运行 Gradle 不会更新嵌入资源。

## 版本与发布

本地脚本、Gradle 和 GitHub Actions 默认读取根目录的 [VERSION](VERSION)。发布前更新并提交这个文件，从该提交推送与文件内容完全匹配的 `v` 前缀标签。推送到 `main`、面向 `main` 的 PR 和手动运行仅构建。

| VERSION 示例 | Git 标签 | GitHub Release |
|---|---|---|
| 1.0.0-alpha.1 | v1.0.0-alpha.1 | 预发布 |
| 1.0.0-beta.6 | v1.0.0-beta.6 | 预发布 |
| 1.0.0-rc.1 | v1.0.0-rc.1 | 预发布 |
| 1.0.0 | v1.0.0 | 正式版，标为 Latest |

Gradle 按主版本、次版本、补丁版本、发布阶段和预发布序号计算 `versionCode`。同一版本重复构建得到相同的值。次版本和补丁版本范围为 0–99，预发布序号为 1–99，各段使用十进制且无前导零。本地临时构建可用 `./build.ps1 -VersionName 1.0.0-rc.1`。显式指定的 `VersionCode` 必须与计算结果一致。

标签构建通过 APK 签名和对齐检查后，工作流创建草稿，上传 APK 和 `.apk.sha256`，核对 GitHub 返回的两个附件的大小及 SHA256 后公开。上传或校验失败时可重跑原任务继续处理草稿。已公开版本需要使用新版本号发布更新。

## 日常提交

主分支的日常提交习惯以现有历史为准，可用 `git log --first-parent --oneline main` 查看。

提交说明写清问题、行为变化、验证命令和未验证部分。提交前核对 `git status --short` 和 `git diff --cached`，排除邀请与恢复凭据、隧道密码、签名材料、真实配置及构建产物。

## 审查流程

采用先设计、后实现，从顶层架构逐层深入到代码细节的顺序。

1. 从实际使用场景确认目标、约束和成功标准，列清必须保留的能力、排除的场景及功能安全要求。沿用已确认的设计：A1 为当前申请流程中首次开启无障碍服务即允许本次控制；B1 为获准后默认允许操作 Lead 自身，可通过本机保护设置限制。变更这些取舍时先复核对应设计。
2. 依次审查产品目标与最终决定权、功能安全、系统边界与职责、会话与授权生命周期、远程操作与本机接管、画面与操作一致性、配置部署与演进、验证设计、实现架构，最后进入代码细节与验证。详细议程与既有决策见[分层评审计划](docs/review-plan.md)。
3. 每轮集中讨论一层，核对设计初衷、边界取舍、正常场景和失败路径。逐层检查硬编码的来源与单位、复杂或重复分支、死代码的真实依赖，以及状态来源、职责和清理责任是否漂移。默认经负责人确认后进入下一层；明确授权连续完成时，按授权范围完成并统一报告。
4. 将功能安全贯穿各层，检查授权与撤销、动作身份与顺序、画面时效、坐标几何、系统执行结果、异常恢复和资源清理，覆盖失败、超时、重试和并发交错。发现上层假设失效时，回到最早受影响的一层并复核依赖结论。
5. 新一轮审查结束后，先在专用审查分支提交结果文档，记录问题编号、优先级、触发条件、根因、影响、修复建议和验收要求，再开始对应修复。问题、实现和验证沿用同一编号，设计通过与实际验证通过分别记录。
6. 从根因修复，按优先级推进，同优先级按编号安排；有依赖时先完成被依赖的机制。完成后更新验证结果、残余风险和待验项，按交付要求提交与打包。

当前审查的 C02 · P1 按负责人要求保持暂缓，后续处理遵循新的明确指示。具体发现和状态见[审查报告](docs/review-report.md)，各轮执行证据见[审查验证记录](docs/review-testing.md)。

### 审查提交与合并

以下提交格式、专用分支和合并要求适用于审查及其修复工作。每个审查问题独立组织提交，标题使用以下格式：

```text
编号 · 优先级 · 具体变更
```

已有提交示例：

```text
C12 · P1 · 保持录屏输出连续绑定并移除周期重挂接
C10 · P2 · 将单指及多指滑动时长规范为整数毫秒
```

- 不同问题分别提交，便于审阅、定位和回退。同一问题可拆成多个提交，补充修复与验证继续沿用原编号和优先级。
- 每个修复提交包含该问题需要的实现、测试和直接相关文档；对应审查结果文档必须先于修复提交。
- 无具体问题归属的审查报告、综合验证和打包记录使用普通描述标题，例如“记录滑动拒绝与录屏闪黑回归审查”或“记录滑动与录屏修复验证及签名安装包”。这类提交无需附加问题编号和优先级。

审查和修复历史保存在专用分支。本次为 `review/architecture-safety-fixes`；每轮按“审查结果文档 → 高优先级问题的独立修复 → 后续问题的独立修复 → 综合验证与交付记录”的顺序追加历史。

审查分支合入 `main` 时使用 `git merge --no-ff`，创建双父节点合并提交，并保留、连接审查分支的逐项历史。本次审查分支的合并命令为：

```sh
git switch main
git merge --no-ff review/architecture-safety-fixes -m "合并架构与功能安全审查修复"
```

```text
main    ── 原主分支提交 ─────────────────── 合并提交
                    \                     /
review               审查 → 修复 → 验证记录
```

主分支第一父节点历史呈现一次整体合入，完整提交图可追溯每项发现、修复和验证。

## 按改动选择测试

| 改动 | 验证范围 |
| --- | --- |
| Web 输入、许可、租约、几何或媒体 | Web 构建、原模块回归及浏览器集成，同时覆盖成功、拒绝、失效和恢复路径 |
| Go 会话、恢复、配置或隧道 | Go 测试和 `go vet`；涉及 GOST 连接与媒体清理时补充本地 GOST 集成 |
| Android 参数、配置读取或动作记录 | Debug/Release JVM 单元测试；系统授权、采集和无障碍执行另做真机验证 |
| 采集、编码、媒体切换或性能 | 浏览器集成、真机及真实网络验收，并按下文采集传输统计 |
| 配置、兼容或发布 | 新配置与已存配置、重复升级和失败提交；按 Web → AAR → APK 重建并核对资源、版本、签名和对齐 |

### Web 与 Go

在根目录完成上文 Web 构建后执行：

```powershell
node --experimental-vm-modules --test web/tests/control.mjs
go -C core test -count=10 ./...
go -C core vet ./...
```

Go 测试中的 `TestGOST` 在缺少 `LEAD_TEST_CERT` 时跳过。记录通过与跳过的范围，需验证真实 GOST 进程时按下文配置后重跑。

### 浏览器集成

[浏览器脚本](web/tests/browser.mjs)需要 `playwright-core` 1.66.1、Chromium 系浏览器和 FFmpeg。可将依赖安装到临时 npm 项目，将 `NODE_PATH` 指向其 `node_modules`；在当前 PowerShell 会话将 `BROWSER_BIN`、`FFMPEG_BIN` 设为对应可执行文件的完整路径。完成 Web 构建后，从仓库根目录执行：

```powershell
node web/tests/browser.mjs
```

此测试使用真实浏览器、WebRTC、DataChannel 和像素解码，手机信令、编码输入及系统回执由测试替身提供。iPhone/iPad 场景使用浏览器标识和能力替身，另需真实 Safari 验收。

### 本地 GOST 集成

1. 将 [GOST 示例](deploy/gost.example.yaml)复制到临时目录。公开 HTTPS 监听改为 `127.0.0.1:19443`，TLS 与 QUIC 监听改为 `127.0.0.1:19444`，内部入口保留 `127.0.0.1:18080` 与 `127.0.0.1:18443`。
2. 将示例密码替换为测试夹具使用的 `loopback-integration-pass`，仅用于回环环境。配置测试证书，SAN 包含 `lead.example.com`、`media.lead.example.com`、`tunnel.example.com`，私钥仅交给测试进程。
3. 启动 GOST v3.3.3，将当前会话的 `LEAD_TEST_CERT` 环境变量设为本次测试的 PEM 证书路径，从仓库根目录执行以下命令。结束后关闭测试进程并清除该环境变量。

```powershell
go -C core test -timeout 80s -count=10 ./...
Remove-Item Env:LEAD_TEST_CERT
```

集成测试为覆盖半开连接将心跳超时缩至 2 秒，正式值为 35 秒。恢复窗口的快速测试也会缩短参数；正式参数和真实网络行为需单独留证。

### Android 与构建产物

重新构建 AAR 后，从 `app` 目录运行：

```powershell
./gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease
```

核对每个目标 ABI 的 `libgojni.so` 含本轮 Web 资源；记录 APK 版本、`versionCode`、大小、SHA-256、签名与 `zipalign -c -P 16 4` 结果。JVM 单元测试不能替代系统录屏、MediaCodec 或无障碍实际执行。完整签名构建与校验可使用 `./build.ps1`。

[当前 CI](.github/workflows/android.build.yml)构建 Web、运行 Go 测试和静态检查、生成 AAR，并执行 Release 单元测试、Lint 和打包。Web 原模块回归、浏览器集成、本地 GOST 环境及真机验收需另行执行。

## 记录验证证据

每轮将结果追加到[审查验证记录](docs/review-testing.md)，注明用例或问题编号、提交/APK 基线、设备和浏览器版本、provider、媒体路径、控制通道、前置状态、事件顺序、观测结果、通过判据与证据位置。区分静态检查、自动测试、浏览器集成、模拟器与 Android 真机证据，结果标记通过、失败、待验或有理由的不适用，明确残余风险与设计取舍。旧结果按当时版本和环境引用。

功能安全用例 V01–V14、时间与容量基线及覆盖矩阵见[评审计划第 8 层](docs/review-plan.md#第-8-层决策记录--验收用例与证据计划)。缺少设备、凭据或平台证据时保留待验状态；一次可复现的越权、失效后执行、重复提交或无法停止即可形成失败发现。

## 真机和真实网络验收

- Android 8、14、15 或更高版本分别验证首次导入、覆盖升级、重置、拒绝、录屏授权被系统撤销和前台停止通知。旧账号不应被用于建立连接。
- 同一 Wi-Fi、移动网络、跨运营商及受限 UDP 各一次。记录首帧时间、直连结果与中继恢复时间。确认 P2P 切换时系统只申请一次录屏授权，横竖屏切换后坐标准确。
- 用 Android Chrome、桌面 Chrome 和 iPhone Safari 验收三种视频路径。验证本人撤回权限后，任何通道均不能继续执行手势。
- Android 端实际连续启停 50 次，持续运行两小时，检查内存、耗电、温度、前台服务、录屏与隧道资源。此项与本地 GOST 的 50 轮独立测试分开记录。
- 弱网 1%、3%、5% 丢包下对比 TLS 和 QUIC。均衡画质且带宽高于 5 Mbps 时，画面 P95 目标分别为 P2P 200 ms、H.264 中继 400 ms、JPEG 800 ms。中继操作确认 P95 目标为 250 ms。这些均为待测指标。
- GitHub Actions 与实际版本发布分别记录触发提交、任务结果、附件校验和实际安装结果。

每个性能组合建议采集至少 200 次有效测量，报告全部尝试数、成功数、超时数、拒绝数、P50、P95、最大值和测量方法。稳定阶段与首帧、切换阶段分开记录，保留失败与超时。操作确认从浏览器发送计至完成回执，长手势另记动作持续时间；跨设备画面延迟使用可关联的源时间或同一外部时基，并报告测量误差。

## 屏幕传输统计

在手机开始共享前开启日志。首条作为基线，之后约每 10 秒采样一次。统计只写本机日志。测试后执行 `adb shell setprop log.tag.LeadVideo INFO` 关闭。

```sh
adb shell setprop log.tag.LeadVideo DEBUG
adb logcat -s LeadVideo:D
```

按 `elapsedMs` 对齐各行。用同一连接内相邻两次的累计值之差除以间隔秒数，得到帧/秒或字节/秒。主连接重连后重新取基线，换 SSRC 或中继编码器实例时分别重取对应基线。静止和持续滑动各测 60 秒，直连和强制中继分开测，切换时两路可能同时发送。

| 阶段 | 读数 |
|---|---|
| 采集 | `captured` 是采集回调次数，包含补帧。`peerRefreshes`、`relayStarts`、`refresh` 分别记录直连建立、中继启动和中继内部主动请求补帧的次数。请求可能合并，无法逐一抵扣采集帧。 |
| 中继编码 | `limited` 为限帧或忙时跳过的输入。H.264 的 `submitted`、`encoded`、`keys` 分别为提交、实际输出和其中的关键帧数。`keyB` 含随帧附带的参数集，`deltaB` 含等待同步时丢弃的预测帧。`syncRequests`、`syncSkipped` 记录同步请求及等待同步时跳过的帧。JPEG 整帧数与字节单列为 `jpeg`、`jpegB`。 |
| 中继写出 | `wss.Written` 和 `wss.Bytes` 只计成功写入 WebSocket 的帧和字节。`KeyFrames/KeyBytes` 与 `JpegFrames/JpegBytes` 为其中的 H.264 关键帧和 JPEG。每帧含 18 字节应用头。`Replaced` 为队列中被替换的帧，`Rejected` 为队满拒绝，后者已包含在 `pushFailed` 中。 |
| WebRTC | 按视频 SSRC 读 `framesEncoded`、`keyFramesEncoded`、`framesSent` 和 `packetsSent`。`bytesSent` 是 RTP 负载，`headerBytesSent` 是头和填充。`retransmittedBytesSent` 为重传子集，避免重复相加。缺字段表示实现未提供。 |
| 手机流量 | `uidTxB`、`uidRxB` 是 Android 对应用 UID 统计的网络层实际收发字节增量，系统无法计数时显示 `unavailable`。 |

同一时间段内，中继图像净字节为 `Δwss.Bytes − 18 × Δwss.Written`。用 `ΔuidTxB − Δwss.Bytes − Σ(ΔbytesSent + ΔheaderBytesSent)` 估算其余上行流量。只扣除本段活跃的视频流。差额还包含信令、心跳、隧道、网络协议及应用其他流量，异步采样和发送缓冲会使短窗口出现偏差。
