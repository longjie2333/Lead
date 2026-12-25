# Lead 单 APK 远程协助

手机端安装一个 APK。控制端打开浏览器里的长期邀请链接。现有 GOST v3 进程提供公网入口，手机直连失败时也负责转发加密隧道中的视频流。无需部署 Lead 后端或维护用户数据库。

## 第一次使用

1. 按[部署指南](docs/deployment.md)配置已有 GOST。准备好域名、证书和仅供自己使用的 JSON 配置。
2. 安装 ARM Android 8.0 及以上版本的 APK，首次启动选择「导入配置」，可选择 JSON 文件、粘贴[配置链接](docs/deployment.md#向手机传递配置)或扫描配置二维码。配置含隧道密码，请仅私下传给需要配置的设备。协助人只需邀请链接。
3. 可以先复制或分享链接，再点「开始等待」并保持 Lead 在前台。对方打开链接后，手机选择「允许共享屏幕」，完成系统录屏授权。
4. 共享开始后，对方可以看到 Lead 界面。首次收到控制申请时，如果 Lead 在前台且无障碍服务未开启，会打开系统无障碍设置。手机本人在此流程中开启「Lead Remote Assist」即允许本次控制。如果服务早已开启，需在 Lead 点击「允许本次控制」。授权后默认可直接操作 Lead。开启「设置 → 禁止远程操作 Lead」后，手机切到其他应用时对方才能操作。手机本人可随时在 Lead 点击「撤销控制」。
5. 共享开始后，断网或在原标签页刷新都会自动重连。手机从断线起等待 15 分钟，重连沿用本次录屏和手机当前的控制授权。请保留原标签页，另开页面无法恢复会话。若已关闭标签页或浏览器禁用了网站存储，可在手机停止协助后重新开始。
6. 通过手机的「停止协助」或前台通知随时结束。设置中可重置邀请链接并断开会话。邀请在本机保存，清除应用数据、重装或重新导入配置会更换链接。

链接是固定入口。手机未开启等待或协助已经结束时，访问网页可能返回网关错误。不要将邀请发送给不信任的人。公网 GOST 终止 HTTPS，应由可信人员管理。

## 构建

本地安装 Node 24、Go 1.27.4、JDK 17、Android SDK 36、Build Tools 35.0.0 和 NDK 28.2.13676358。使用仓库中的 Gradle wrapper。设置 ANDROID_HOME、ANDROID_NDK_HOME、JAVA_HOME，把 Go 安装工具的 bin 目录加入 PATH。使用项目原有签名时保留未跟踪的 app/signing.properties 和密钥库。

```powershell
./build.ps1 -VersionCode 1000 -VersionName 1.0.0-beta.1
```

脚本先生成 Web 资源，然后运行 Go 测试和 gomobile，最后调用 Gradle。产物在 app/app/build/outputs/apk/release。修改 Web 或 Go 后须重新生成 AAR，直接运行 Gradle 不会代为更新。GitHub Actions 仅在推送 v 开头的版本标签时发布 APK 和校验文件。首次切换到单 APK 需重新导入配置，旧账号不迁移。旧版代码可从 9d61947 找回。

## 维护

- [执行计划](docs/execution-plan.md)
- [架构和数据流](docs/architecture.md)
- [会话及媒体协议](docs/protocol.md)
- [验证结果和真机清单](docs/testing.md)
