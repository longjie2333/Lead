# Lead 单 APK 远程协助

手机端安装一个 APK，协助人用浏览器打开长期邀请链接。配置可选 Cloudflare Tunnel 或自建 GOST v3。两种方式都优先通过 WebRTC 直连，直连失败时通过所选隧道中继视频。

## 第一次使用

1. 在 Cloudflare 管理的域名下创建 [Cloudflare Tunnel](docs/deployment.md#cloudflare-tunnel)，手机直接连接 Cloudflare，无需自建服务器。也可使用[自建 GOST](docs/deployment.md#gost-v3)。已导入的 v1 配置支持直接覆盖升级。
2. 安装 ARM Android 8.0 及以上版本的 APK，首次启动选择「导入配置」，可选择 JSON 文件、粘贴[配置链接](docs/deployment.md#向手机传递配置)或扫描配置二维码。配置含隧道凭据，请仅私下传给需要配置的设备。协助人只需邀请链接。
3. 可以先复制或分享链接，再点「开始等待」并保持 Lead 在前台。对方打开链接后，手机选择「允许共享屏幕」，完成系统录屏授权。
4. 共享开始后，对方可以看到 Lead 界面。首次收到控制申请时，如果 Lead 在前台且无障碍服务未开启，会打开系统无障碍设置。手机本人在此流程中开启「Lead Remote Assist」即允许本次控制。如果服务早已开启，需在 Lead 点击「允许本次控制」。授权后默认可直接操作 Lead。开启「设置 → 禁止远程操作 Lead」后，手机切到其他应用时对方才能操作。手机本人可随时在 Lead 点击「撤销控制」。
5. 共享开始后，断网或在原标签页刷新都会自动重连。手机从断线起等待 15 分钟，重连沿用本次录屏和手机当前的控制授权。请保留原标签页，另开页面无法恢复会话。若已关闭标签页或浏览器禁用了网站存储，可在手机停止协助后重新开始。
6. 通过手机的「停止协助」或前台通知随时结束。设置中可重置邀请链接并断开会话。邀请在本机保存，清除应用数据、重装或重新导入配置会更换链接。

链接是固定入口。手机未开启等待或协助已经结束时，访问网页可能返回网关错误。只把邀请发给可信的协助人。公网 HTTPS 在 Cloudflare 或 GOST 终止。

## 构建

本地安装 Node 24、Go 1.27.5、JDK 17、Android SDK 36、Build Tools 35.0.0 和 NDK 28.2.13676358。使用仓库中的 Gradle wrapper。设置 ANDROID_HOME、ANDROID_NDK_HOME、JAVA_HOME，把 Go 安装工具的 bin 目录加入 PATH。使用项目原有签名时保留未跟踪的 app/signing.properties 和密钥库。

```powershell
./build.ps1
```

脚本先生成 Web 资源，然后运行 Go 测试和 gomobile，最后调用 Gradle。产物在 app/app/build/outputs/apk/release。修改 Web 或 Go 后须重新生成 AAR，直接运行 Gradle 不会代为更新。首次切换到单 APK 需重新导入配置，旧账号不迁移。旧版代码可从 9d61947 找回。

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

## 维护

- [执行计划](docs/execution-plan.md)
- [架构和数据流](docs/architecture.md)
- [会话及媒体协议](docs/protocol.md)
- [验证结果和真机清单](docs/testing.md)
