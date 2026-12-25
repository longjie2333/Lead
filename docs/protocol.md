# 会话与视频协议 v1

- 浏览器请求根页面，读取 #/r/ 后的 43 个 Base64URL 字符，连接同源 WSS /ws。首条 JSON 的 token 为邀请凭据。5 秒内完成验证，Origin 必须匹配网页源。每分钟最多 20 次申请。第二个申请返回忙碌。
- waiting 表示等待手机确认。超时 90 秒或拒绝时关闭。本次共享获得系统授权后下发 config 和 stream-info。手机发 offer，浏览器回 answer，双方交换 candidate，支持早到的 ICE 候选排队。
- waiting 和 config 携带本次随机生成的 resume 凭据。网页收到 config 后按邀请在当前标签页的 sessionStorage 暂存重连凭据。刷新原网页时读取，连接中断后再次刷新沿用原截止时间。已批准的主连接断开后，手机在 15 分钟内校验首条 JSON 中的 token 和 resume。恢复时创建新的连接 ID，重新发送 config 和 stream-info，重新协商视频并同步当前授权。旧连接尚未释放时返回关闭码 4001，网页继续重试。手机主动结束时发送 4000，拒绝时发送 4003。网页在结束、拒绝或超时后清除凭据。
- control-permission-request 申请操作，control-permission-status 返回本次授权状态。直连时 control 和 control-ack 优先经 DataChannel，中继时走主连接。requestId 关联指令与回执。Android 串行执行手势，在系统完成或取消后回复。直连回执超时后，接下来 5 秒的新指令走主连接，避免重放。控制动作支持 tap、longPress、swipe、multiSwipe、back、home 和 recents。位置按实际视频内容归一化。quality-mode 支持 speed、balanced、quality。
- relay 可在 WebRTC 协商期间发出。收到 WebRTC 首帧后浏览器发送 direct 释放临时中继资源。relay-only 表示本次连接结束直连尝试，手机释放 PeerConnection。
- relay 申请或替换媒体连接，relay-ready 包含 url 和 ticket。视频源为独立域名的 WSS /video，首条 JSON 的 token 为有效 20 秒的单次票据。旧票据拒绝，视频关闭后通过主通道请求新票据。keyframe 请求关键帧，jpeg 请求切到图片模式。主连接终止时所有票据失效。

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
