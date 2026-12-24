# Lead 架构

Vue 编译到 core/public，Go 通过 go:embed 编入 AAR。Go 直接调用 GOST Tunnel 连接器的 Binder.Bind，得到远程 net.Listener 后交给 http.Server.Serve。没有手机本地 Web 端口，没有空转发链的本地绑定回退。公网 HTTPS 在可信 GOST 服务器终止，服务器回环上的入口按域名路由，两条出站隧道分别经过 TLS 或 QUIC 加密。

Kotlin 通过 gomobile 回调收取信令。每次启动关联独立代次，旧会话回调无法重新获得授权。手机本人通过系统授权后，前台服务创建一个 ScreenCapturerAndroid 和 VideoTrack。WebRTC 首选直连，ICE 可以使用配置中的 STUN。默认均衡画质长边 1280、24 FPS、2 Mbps。流畅与高清的上限分别为 960/15/0.9 和 1600/30/3。

5 秒无首帧、连接失败或断开持续 3 秒时，浏览器通过已获准的主连接申请 WSS 中继。手机将 VideoSink 加到同一个 VideoTrack，通过 EGL 输出到 MediaCodec 输入 Surface。JPEG 使用 I420 转 NV21，最大长边 960。中继模式不再自动反复尝试直连。视频队列上限两帧，JPEG 替换旧帧，H.264 丢帧后等待关键帧。编码速率和采样率根据积压调整。

无障碍服务仅在本次控制获准、连接有效且已离开 Lead 时执行指令。主连接中断时关闭旧媒体通道并暂停控制，前台服务保留录屏和当前授权 15 分钟。原网页重连后重新协商媒体并同步最新授权状态。主动停止、重连超时或系统撤销录屏会清理当前会话。
