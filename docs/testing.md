# Lead 1.0.0-beta.1 验证报告

## 共享授权与断线重连回归

- Android 独立模拟器使用模拟信令和系统录屏。编码画面可见 Lead 和系统无障碍设置。收到申请后首次开启服务即允许本次控制，服务已开启时需单独确认。断线期间撤销控制后，恢复连接时 controlEnabled 为 false，录屏启动时间未变。停止协助后系统录屏结束。
- Go 与本地 GOST 连续 10 轮通过。测试直接切断主连接，检查旧媒体通道关闭、原网页重连、视频恢复与主动停止。为覆盖 GOST 半开连接，集成测试把心跳超时缩至 2 秒。正式参数为 35 秒，另用正式参数验证了一次。重连有效期默认 15 分钟，单元测试将其缩至 500 毫秒验证过期。
- Edge 验证 WebRTC、DataChannel、H.264 和 JPEG。模拟第一次重连失败后恢复画面与控制，第二次断线期间撤销控制，恢复后只能查看。

## 单 APK 初版的本地验证结果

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

浏览器测试使用本机另一端的合成画面及 FFmpeg 测试帧。GOST 集成测试里的媒体负载是测试字节。两者未与手机硬件编码器串联。Android 项目当前没有 JVM 单元测试源集，Gradle 的 testReleaseUnitTest 为 NO-SOURCE。

## 可重复验证

1. 先在根目录运行 npm ci --prefix web 和 npm run build --prefix web，让 go:embed 可以找到网页。在 core 目录执行 go test ./... 和 go vet ./...。
2. 需要运行 TestGOST 时，将 GOST 示例配置复制到临时目录，将公开监听地址改成 127.0.0.1:19443 与 127.0.0.1:19444，保留内部 18080 和 18443。将示例密码替换为测试文件里的 loopback-integration-pass。仅限回环环境。配置测试证书，SAN 包含模板中三个域名，私钥仅交给测试进程。启动 GOST 后将 LEAD_TEST_CERT 环境变量设为本次测试的 PEM 证书路径。运行 go test -timeout 80s -count=10 ./...，结束后关闭测试进程。
3. 浏览器测试需要 playwright-core 1.66.1 和 FFmpeg。可将 playwright-core 安装到临时 npm 项目，把 NODE_PATH 指向该项目的 node_modules。将 BROWSER_BIN、FFMPEG_BIN 指向 Chromium 系浏览器及 FFmpeg 的可执行文件，根目录运行 node web/tests/browser.mjs。

## 仍需真机和真实网络验收

- Android 8、14、15 或更高版本分别验证首次导入、覆盖升级、重置、拒绝、录屏授权被系统撤销和前台停止通知。旧账号不应被用于建立连接。
- 同一 Wi-Fi、移动网络、跨运营商及受限 UDP 各一次。记录首帧时间、直连结果与中继恢复时间。确认 P2P 切换时系统只申请一次录屏授权，横竖屏切换后坐标准确。
- 用 Android Chrome、桌面 Chrome 和 iPhone Safari 验收三种视频路径。验证本人撤回权限后，任何通道均不能继续执行手势。
- Android 端实际连续启停 50 次，持续运行两小时，检查内存、耗电、温度、前台服务、录屏与隧道资源。此项与本地 GOST 的 50 轮独立测试分开记录。
- 弱网 1%、3%、5% 丢包下对比 TLS 和 QUIC。均衡画质且带宽高于 5 Mbps 时，画面 P95 目标分别为 P2P 200 ms、H.264 中继 400 ms、JPEG 800 ms。中继操作确认 P95 目标为 250 ms。这些均为待测指标。
- GitHub Actions 及实际版本发布尚未触发。
