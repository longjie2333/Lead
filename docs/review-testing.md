# Lead 审查验证记录

[首页](../README.md) · [贡献指南](../CONTRIBUTING.md) · [审查报告](review-report.md)

本文保留各轮执行结果、构建产物和证据缺口。可重复测试步骤、真机验收方法与屏幕传输统计见[贡献指南](../CONTRIBUTING.md#按改动选择测试)。

## R03 滑动拒绝与录屏闪黑修复验证

代码提交为 2f78b07 和 b3f16c5，分支为 review/architecture-safety-fixes。版本沿用 1.0.0-beta.7，versionCode 为 10000207。构建顺序为 Web、三 ABI Go Mobile AAR、签名 Release APK 和 Debug APK。

| 检查 | 结果与证据范围 |
| --- | --- |
| 回归复现 | 新增单指/多指测试在修复前分别得到 237.375 和 283.625 毫秒并失败，修复后通过 |
| Web | Vite 生产构建及 16 项模块回归通过，覆盖滑动时长取整及边界、点击/长按/滚轮、静止超期/旧帧拒绝/新帧恢复 |
| 浏览器 | 12 组真实 Edge 集成通过，原生直连及时间戳直连新增实际鼠标拖动，检查控制 DataChannel 上的整数时长、视频模式和几何 |
| Go | go test -count=3 ./... 及 go vet ./... 通过，三 ABI AAR 重建成功 |
| Android 单元测试 | Debug/Release 各 20 项通过，新增浏览器手势整数时长及多指轨迹被实际参数解析器接受的回归 |
| 录屏产物 | Debug/Release 的 ScreenCapture 字节码均无 setSurface、postDelayed 和 refresh，保留 VirtualDisplay.resize |
| Android Lint | Debug/Release 均为 0 错误、8 警告 |
| APK 与资源 | assembleRelease/assembleDebug 通过，AAR 三 ABI、Debug 三 ABI 和 Release 两 ABI 的 libgojni.so 均含当前 Web 资源 index-6gRKjjzN.js |
| 发布校验 | 使用本地已有发布签名，apksigner verify 及 zipalign -c -P 16 4 通过，核对版本号与 versionCode |

Release APK 位于 app/app/build/outputs/apk/release/LeadRemoteAssist-1.0.0-beta.7.apk，大小为 73,546,782 字节，SHA-256 为 aa7fbe54f4e312588955f26cfaa37bbe1b2e0798a93fd10e180d1e197da4ea4e，同目录已生成 .sha256 文件。Debug APK 位于 app/app/build/outputs/apk/debug/LeadRemoteAssist-1.0.0-beta.7.apk。

本轮通过持续绑定 Surface 移除周期性录屏输出中断。设备静止且停止产出新帧时，两秒源画面期限后控制暂停，新采集帧呈现并获得有效租约后恢复。浏览器集成使用真实 Edge 和 WebRTC，手机信令、编码输入及执行回执由测试替身提供。adb devices 无连接设备，真实黑屏消失、静止采集、旋转及无障碍执行尚待设备验收。C02 · P1 继续按用户要求暂缓。

## R02 直连兼容性修复验证

源代码提交为 91350db，分支为 review/architecture-safety-fixes，版本沿用 1.0.0-beta.7。构建遵循 Web → Go Mobile AAR → APK 的资源链路。

| 检查 | 结果与证据范围 |
| --- | --- |
| Web | Vite 构建与 12 项原模块回归通过，新增时间元数据短暂/持续缺失、直连帧源时间、分片边界/超限/缺片、过期/隐藏/旧几何拒绝 |
| 浏览器 | 真实 Edge 的 12 组集成通过，新增原始采集元数据缺失时的 H.264/JPEG 直传、缺少帧回调、晚直连升级及视频通道关闭恢复；操作通过独立控制 DataChannel |
| Go | go test -count=3 ./... 与 go vet ./... 通过，增加 direct-frames 信令的授权及会话归属回归 |
| Android 单元测试 | Debug/Release 各 19 项通过，其中新增三项视频分片边界及大小校验测试 |
| Android Lint | Debug/Release 均为 0 错误、8 警告 |
| 资源链路 | 三 ABI AAR、Debug APK 的三个 Go 库及 Release APK 的两个 Go 库均包含当前 Web 资源 index-Df8TW0jD.js |
| 打包 | assembleRelease 与 assembleDebug 通过，Release 使用本地已有发布签名，apksigner verify 与 zipalign -c -P 16 4 通过 |

Release APK 位于 app/app/build/outputs/apk/release/LeadRemoteAssist-1.0.0-beta.7.apk，大小为 73,546,782 字节，SHA-256 为 f2e75824b790d2410be09146fe0ede96b9f08da55301b7be0c3d6810d2b5c892，同目录保存 .sha256 校验文件。Debug APK 位于 app/app/build/outputs/apk/debug/LeadRemoteAssist-1.0.0-beta.7.apk。

本轮浏览器兼容路径使用真实 WebRTC DataChannel、SCTP 分片和 H.264/JPEG 解码，手机信令和编码输入由测试替身提供。Android 分片测试运行在 JVM。adb devices 无连接设备，Android 实际采集/编码、设备间网络延迟、功耗及耐久仍待真机验证。C02 · P1 继续按用户要求暂缓。

## R01 审查修复验证

本轮源代码位于 review/architecture-safety-fixes 分支，功能版本沿用 1.0.0-beta.7。工具链使用 Go 1.27.5、Node 24.22.2、JDK 17、Gradle 8.14.3、Android SDK 36 和 NDK 28.2.13676358。详细发现与修复状态见 [审查报告](review-report.md)。

| 检查 | 结果与证据范围 |
| --- | --- |
| Web 构建 | Vite build 通过 |
| Web 原模块回归 | control.mjs 的 8 项通过，覆盖许可/租约、双通道串行、未知/异常发送、隐藏/冻结、缓存帧、几何及部分恢复 |
| 浏览器集成 | Edge 的 9 组场景通过，覆盖邀请、直连、晚直连升级、缺少采集时间回退、iPhone/iPad 标识下的 JPEG、H.264、重连和固定期限 |
| Go | go test -count=10 ./... 与 go vet ./... 通过，覆盖新增恢复和 v1/v2 双 provider STUN 回归；外部 GOST 场景按现有条件跳过 |
| Go Mobile | 三 ABI 的 AAR 重新绑定成功，每个 libgojni.so 均核对含当前构建的 Web 资源名 |
| Android 单元测试 | Debug 与 Release 各 16 项通过，包括去重/缺序/淘汰、动作参数范围/整数时长/全部多指轨迹、UTF-8/BOM/大小、三次 HTTPS 跳转、降级拒绝、解压上限及真实 30 秒慢正文预算 |
| Android 构建 | assembleDebug 通过，使用本轮 AAR |
| Android Lint | Debug 与 Release 均为 0 错误、8 警告，涉及版本可更新、ChromeOS ABI 和既有资源/代码建议 |

浏览器测试使用真实 Edge WebRTC、DataChannel 与像素解码，信令/媒体服务器由 Playwright 模拟。直连能力场景为本机合成视频显式提供受控 captureTime，另一个场景保留浏览器实际元数据，验证缺失时切换中继。iPhone/iPad 场景为标识及能力替身。Android 单元测试使用 JVM，下载测试使用内存 HTTPS 连接。

adb devices 当前为空。系统录屏授权/撤销、虚拟显示静止刷新、无障碍实际提交/取消/接管、完整真实隧道、签名发布、平台时限、50 次启停和两小时耐久仍按评审计划第 8 层验收。C02 · P1 按用户要求暂缓。

## 1.0.0-beta.1 历史验证报告

### 共享授权与断线重连回归

- Android 独立模拟器使用模拟信令和系统录屏。编码画面可见 Lead 和系统无障碍设置。收到申请后首次开启服务即允许本次控制，服务已开启时需单独确认。断线期间撤销控制后，恢复连接时 controlEnabled 为 false，录屏启动时间未变。停止协助后系统录屏结束。
- Go 与本地 GOST 连续 10 轮通过。测试直接切断主连接，检查旧媒体通道关闭、原网页重连、视频恢复与主动停止。为覆盖 GOST 半开连接，集成测试把心跳超时缩至 2 秒。正式参数为 35 秒，另用正式参数验证了一次。重连有效期默认 15 分钟，单元测试将其缩至 500 毫秒验证过期。
- Edge 验证 WebRTC、DataChannel、H.264 和 JPEG。模拟第一次重连失败后恢复画面与控制，第二次断线期间撤销控制，恢复后只能查看。

### 单 APK 初版的本地验证结果

验证环境为 Windows、Go 1.27.4、GOST 3.3.3、Node 24、Edge 156、JDK 17、NDK 28.2.13676358。实际公网 GOST 配置没有改动。没有连接 Android 或 iPhone 真机，以下结果只覆盖构建、本机协议和桌面浏览器。

| 项目 | 结果 |
|---|---|
| 构建 | build.ps1 从 npm ci 到签名与校验通过，APK 52,260,158 字节，versionCode 1000 |
| 签名与对齐 | apksigner 验证 v2 签名通过，zipalign -P 16 通过，ARM64 的三个原生库全部 LOAD 段对齐 0x4000 |
| Android Lint | 0 个错误、9 个警告，涉及依赖更新、未打包 ChromeOS x86_64、资源目录和 KTX 建议。升级 AGP 至 8.13.2 后 R8 元数据警告消失 |
| Go | go vet 通过，空配置、Origin、无效邀请、并发占用、未授权输入隔离、拒绝和主动停止通过 |
| 本地 GOST | 经真实进程完成 TLS、QUIC 绑定、HTTPS 页面、WSS 信令、二进制视频通道、视频重连、过期票据拒绝和主会话关闭。包含这些场景的测试连续运行 50 次通过 |
| Edge | 合成画面建立真实本机 WebRTC 和 DataChannel，授权前不发送控制，授权后可收到 home 消息。模拟信令和媒体 WebSocket，5 秒超时后实际解码 H.264，在禁用 WebCodecs 时解码 JPEG。两种模式均检查了渲染像素 |
| 配置生成器 | 使用示例域名生成两份临时配置，核对两个隧道 ID、密码与域名一致 |

浏览器测试使用本机另一端的合成画面及 FFmpeg 测试帧。GOST 集成测试里的媒体负载是测试字节。两者未与手机硬件编码器串联。该版本 Android 项目当时没有 JVM 单元测试源集，Gradle 的 testReleaseUnitTest 为 NO-SOURCE。

## 1.0.0-beta.1 历史待验项

以下为该版本记录的证据缺口，后续各轮的补充结果见上文；验收步骤及统计方法统一见[贡献指南](../CONTRIBUTING.md#真机和真实网络验收)。

| 范围 | 当时状态 |
| --- | --- |
| Android 8、14、15 及以上版本的导入、覆盖升级、权限与停止 | 待真机验收 |
| 同 Wi-Fi、移动网络、跨运营商、UDP 受限与媒体切换 | 待真实网络验收 |
| Android Chrome、桌面 Chrome、iPhone Safari 的视频与撤权 | 待跨设备验收 |
| 手机连续启停 50 次、持续运行两小时及资源状态 | 待真机耐久验证；本地 GOST 50 轮结果单独记录 |
| 1%、3%、5% 丢包下 TLS/QUIC、画面及操作确认 P95 | 待实测，目标值与测量方法见贡献指南 |
| GitHub Actions 与实际版本发布 | 当时尚未触发 |
