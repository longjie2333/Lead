# Lead 架构

[首页](../README.md) · [贡献指南](../CONTRIBUTING.md) · [部署与配置](deployment.md)

## 组件与数据流

Vite 将 React 和 Tailwind CSS 编译到 core/public，Go 通过 go:embed 编入 AAR。Web 组件按安卓端 Miuix 0.8.8 的主题和布局实现。两种隧道共用 HTTP、信令和视频处理逻辑，均无需手机本地 Web 端口。

GOST 模式直接调用连接器的 Binder.Bind，得到远程 net.Listener 后交给 http.Server.Serve。公网 HTTPS 在可信 GOST 服务器终止，服务器回环上的入口按域名路由，两条出站隧道分别经过 TLS 或 QUIC 加密。

Cloudflare 模式使用 cloudflared 的连接和注册模块，向边缘节点建立一条 QUIC 或 HTTP/2 连接。连接器完成注册并核对远程下发的两个域名及服务地址后才报告就绪。导入探测期间拒绝访问。运行时通过 net.Pipe 将请求交给应用内 HTTP 服务，视频入口按当前会话的媒体上下文及一次性票据放行。公网 HTTPS 在 Cloudflare 终止。

Kotlin 通过 gomobile 回调收取信令。每次启动关联独立代次，旧会话回调按代次丢弃。手机本人通过系统授权后，前台服务创建一个 ScreenCapture 和 VideoTrack，共用一个 MediaProjection、VirtualDisplay 和 Surface。输出 Surface 持续绑定，尺寸变化更新纹理和同一虚拟显示的尺寸，采集时间随帧保留。设备静止且停止产出新帧时，两秒源画面期限到达后暂停控制，新采集帧呈现并获得有效租约后恢复。WebRTC 首选直连，浏览器缺少可用采集时间时复用 RelaySink 编码，通过独立 video DataChannel 直传带手机源时间的 H.264/JPEG 帧。首帧呈现后停用原生视频发送及临时中继。原生视频与时间戳直传共用画面时效和操作资格检查，ICE 可以使用配置中的 STUN。默认均衡画质长边 1280、24 FPS、2 Mbps。流畅与高清的上限分别为 960/15/0.9 和 1600/30/3。

收到配置 4 秒仍无画面时，浏览器申请 WSS 中继，同时等待 WebRTC 首帧。等待 offer 的上限为 15 秒，收到 offer 后给协商和解码首帧 15 秒。直连出画后关闭媒体隧道并移除中继编码器。协商失败、超时或直连断开持续 3 秒时释放 WebRTC，使用中继。开启「仅使用中继」时直接申请 WSS。

手机将中继 VideoSink 加到同一个 VideoTrack，通过 EGL 输出到 MediaCodec 输入 Surface。JPEG 使用 I420 转 NV21，最大长边 960。视频队列上限两帧，JPEG 和 H.264 新关键帧替换待发旧帧，H.264 丢帧后等待关键帧。限帧时为静止画面安排一次补帧。编码速率和采样率根据积压调整。

无障碍服务仅在本次控制获准且连接有效时执行指令。开启 `blockSelfControl` 后，Lead 界面可见时拒绝远程指令，返回 Lead 或开启保护时清空待执行队列。切到其他应用后沿用当前授权。

主连接中断时关闭旧媒体通道并暂停控制，前台服务保留录屏和当前授权 15 分钟。原网页重连后重新协商媒体并同步最新授权状态。主动停止、重连超时或系统撤销录屏会清理当前会话。

## 会话与视频协议

- 浏览器请求根页面，读取 #/r/ 后的 43 个 Base64URL 字符，连接同源 WSS /ws。首条 JSON 的 token 为邀请凭据。5 秒内完成验证，Origin 必须匹配网页源。每分钟最多 20 次申请。第二个申请返回忙碌。
- waiting 表示等待手机确认。超时 90 秒或拒绝时关闭。本次共享获得系统授权后下发 config 和 stream-info。手机发 offer，浏览器回 answer，双方交换 candidate，支持早到的 ICE 候选排队。
- waiting 和 config 携带本次随机生成的 resume 凭据。网页收到 config 后按邀请在当前标签页的 sessionStorage 暂存重连凭据。刷新原网页时读取，连接中断后再次刷新沿用原截止时间。已批准的主连接断开后，手机在 15 分钟内校验首条 JSON 中的 token 和 resume。恢复时创建新的连接 ID，重新发送 config 和 stream-info，重新协商视频并同步当前授权。旧连接尚未释放时返回关闭码 4001，网页继续重试。手机主动结束时发送 4000，拒绝时发送 4003。网页在结束、拒绝或超时后清除凭据。
- control-permission-request 申请操作，control-permission-status 返回本次授权状态和 controlEpoch。直连时 control 和 control-ack 优先经 DataChannel，中继时走主连接。控制动作支持 tap、longPress、swipe、multiSwipe、back、home 和 recents。位置按实际视频内容归一化。quality-mode 支持 speed、balanced、quality。
- relay 可在 WebRTC 协商期间发出。收到 WebRTC 首帧后浏览器发送 direct 释放临时中继资源。relay-only 表示本次连接结束直连尝试，手机释放 PeerConnection。
- relay 申请或替换媒体连接，relay-ready 包含 url 和 ticket。视频源为独立域名的 WSS /video，首条 JSON 的 token 为有效 20 秒的单次票据。旧票据拒绝，视频关闭后通过主通道请求新票据。keyframe 请求关键帧，jpeg 请求切到图片模式。主连接终止时所有票据失效。

### 控制有效范围与结果

- stream-info 同步 controlEpoch、geometryId、geometrySinceUs 和 stateSynced。控制许可改变时生成新 controlEpoch。连接与许可构成动作身份范围，requestId 从 1 连续递增，使用 JavaScript 安全正整数。Android 在两条通道共同入口占用身份并缓存最多 64 项记录，淘汰后仍保留序号高水位。相同身份和相同内容复用已有结果，内容冲突、重复旧号及缺序均拒绝。缺序使当前范围停止接收新动作，重新授权或恢复连接后重新开始。
- 浏览器同时保留一个未决动作。收到对应终态前后续输入丢弃。缺少回执或发送抛出异常后显示操作未确认，并等待该动作结果或新的许可范围。超时只影响后续新动作的通道选择。control-ack 回显 requestId、controlEpoch、action、ok、result 和 message。result 使用 completed、cancelled、rejected、unknown，ok 仅在 completed 时为 true。
- 控制开启期间，浏览器每 250 毫秒发送 control-context-request。手机以单调时钟签发 control-context，携带随机 contextId、controlEpoch、phoneTimeMs。租约从签发起有效 1000 毫秒，手机最多保存 8 项。control 必须携带当前 contextId，手机在接收和系统提交前检查期限。租约先于动作生成，保守覆盖往返传输、主线程投递和队列等待。
- control 同时携带 geometryId、videoMode 和源画面依据。direct 使用 frameAgeMs，浏览器根据 requestVideoFrameCallback.captureTime 计算采集年龄，手机再加自租约签发以来的时间。relay 和 direct-frames 使用 frameTimeUs，沿用二进制帧内手机单调源时间。系统提交时源画面年龄须小于 2000 毫秒，且采集时间属于当前几何。页面隐藏、明确播放失效或画面过期时丢弃未完成手势，通过 input-reset 清除手机租约和待执行队列。恢复后只接收新输入。
- 浏览器持续两秒缺少 captureTime，或缺少帧回调 API 时，通过 direct-frames 申请 WebRTC video DataChannel 视频。该通道可靠、有序，与 control 通道独立，复用下述 H.264/JPEG 帧格式。浏览器完成首帧呈现后发送带 frames=true 的 direct，手机停用原生视频发送，Go 停止临时中继。查看和操作均保持直连，缺少时间依据期间暂停输入。视频通道中断或十五秒没有首帧时按既有流程恢复中继。
- video 通道将一个完整帧拆成至多 16384 字节的二进制消息。每片使用 12 字节大端头，依次为帧序号、完整帧字节数、片在完整帧中的偏移，均为 uint32。完整帧最大 2 MiB，浏览器只保留一个未完成帧，要求偏移连续，偏移为零的新帧替换旧分片。手机发送前核对通道积压和整帧大小的总和至多 2 MiB，发送失败后请求编码器重新同步。数据通道中的真实源时间与中继采用相同校验。
- 手机持续绑定同一虚拟显示输出 Surface，尺寸变化通过纹理尺寸更新及 VirtualDisplay.resize 完成。forceFrame 重复纹理保留原时间。设备静止且停止产出新帧时，两秒源画面期限到达后暂停控制，新采集帧呈现并获得有效租约后恢复。静止采集行为与停止延迟按平台验收。横竖屏、180 度旋转改变 geometryId，浏览器在同映射的新画面到达后恢复输入。缩放尺寸允许偶数像素取整误差。
- 坐标必须为 0..1 的有限数值，缺失及非法值拒绝。手势时长为整数，最大 2000 毫秒。浏览器将单指及多指滑动的高精度计时限幅后四舍五入为整数毫秒。tap 最小 1 毫秒，longPress 最小 550 毫秒，swipe 和 multiSwipe 最小 60 毫秒。多指范围为 1..5，全部轨迹均需合法。缺省时长分别为 tap/swipe 120、longPress 650、multiSwipe 180 毫秒。
- 系统回调在声明时长加 1000 毫秒后仍未到达时，结果为 unknown，手机撤销控制并保留活动动作，直到系统给出终态。已提交动作按 Android 实际完成或取消结果处理。缺少必要控制字段的旧页面收到刷新提示，更新页面连接旧手机时显示更新应用提示。

### 恢复提交

恢复候选沿用原 outage 截止时间。收到 config 后继续等待手机当前 stream-info.stateSynced，手机状态同步成功才重置本轮恢复期限。候选活跃时第二连接使用 4001 重试，部分恢复后再断开继续原截止。Go 在业务同步前拦截候选上的控制与媒体请求，截止回调复核当前连接及期限归属。

### 视频帧格式

每个二进制消息使用 18 字节大端头，接一个完整视频访问单元或 JPEG 文件。

| 偏移 | 长度 | 字段 |
|---|---|---|
| 0 | 1 | 1 为 Annex B H.264，2 为 JPEG |
| 1 | 1 | 关键帧标志 |
| 2 | 4 | 递增序号 |
| 6 | 8 | 微秒时间戳 |
| 14 | 2 | 宽度 |
| 16 | 2 | 高度 |
| 18 | 可变 | 图像数据，H.264 关键帧带 SPS/PPS |
