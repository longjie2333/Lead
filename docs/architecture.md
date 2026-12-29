# Lead 架构

Vite 将 React 和 Tailwind CSS 编译到 core/public，Go 通过 go:embed 编入 AAR。Web 组件按安卓端 Miuix 0.8.8 的主题和布局实现。两种隧道共用 HTTP、信令和视频处理逻辑，均无需手机本地 Web 端口。

GOST 模式直接调用连接器的 Binder.Bind，得到远程 net.Listener 后交给 http.Server.Serve。公网 HTTPS 在可信 GOST 服务器终止，服务器回环上的入口按域名路由，两条出站隧道分别经过 TLS 或 QUIC 加密。

Cloudflare 模式使用 cloudflared 的连接和注册模块，向边缘节点建立一条 QUIC 或 HTTP/2 连接。连接器完成注册并核对远程下发的两个域名及服务地址后才报告就绪。导入探测期间拒绝访问。运行时通过 net.Pipe 将请求交给应用内 HTTP 服务，视频入口按当前会话的媒体上下文及一次性票据放行。公网 HTTPS 在 Cloudflare 终止。

Kotlin 通过 gomobile 回调收取信令。每次启动关联独立代次，旧会话回调按代次丢弃。手机本人通过系统授权后，前台服务创建一个 ScreenCapture 和 VideoTrack，共用一个 MediaProjection、VirtualDisplay 和 Surface。输出 Surface 持续绑定，尺寸变化更新纹理和同一虚拟显示的尺寸，采集时间随帧保留。设备静止且停止产出新帧时，两秒源画面期限到达后暂停控制，新采集帧呈现并获得有效租约后恢复。WebRTC 首选直连，浏览器缺少可用采集时间时复用 RelaySink 编码，通过独立 video DataChannel 直传带手机源时间的 H.264/JPEG 帧。首帧呈现后停用原生视频发送及临时中继。原生视频与时间戳直传共用画面时效和操作资格检查，ICE 可以使用配置中的 STUN。默认均衡画质长边 1280、24 FPS、2 Mbps。流畅与高清的上限分别为 960/15/0.9 和 1600/30/3。

收到配置 4 秒仍无画面时，浏览器申请 WSS 中继，同时等待 WebRTC 首帧。等待 offer 的上限为 15 秒，收到 offer 后给协商和解码首帧 15 秒。直连出画后关闭媒体隧道并移除中继编码器。协商失败、超时或直连断开持续 3 秒时释放 WebRTC，使用中继。开启「仅使用中继」时直接申请 WSS。

手机将中继 VideoSink 加到同一个 VideoTrack，通过 EGL 输出到 MediaCodec 输入 Surface。JPEG 使用 I420 转 NV21，最大长边 960。视频队列上限两帧，JPEG 和 H.264 新关键帧替换待发旧帧，H.264 丢帧后等待关键帧。限帧时为静止画面安排一次补帧。编码速率和采样率根据积压调整。

无障碍服务仅在本次控制获准且连接有效时执行指令。开启 `blockSelfControl` 后，Lead 界面可见时拒绝远程指令，返回 Lead 或开启保护时清空待执行队列。切到其他应用后沿用当前授权。

主连接中断时关闭旧媒体通道并暂停控制，前台服务保留录屏和当前授权 15 分钟。原网页重连后重新协商媒体并同步最新授权状态。主动停止、重连超时或系统撤销录屏会清理当前会话。
