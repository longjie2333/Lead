# Lead 单 APK 迁移执行计划

目标是单用户、本人确认、只更新 APK。现有 GOST v3 承担公网入口，手机仅主动连接，不绑定本地 Web 端口。旧版基线为 9d61947。

| 顺序 | 交付 | 验收 |
| --- | --- | --- |
| 1 | 远程监听与 Go Mobile 原型 | Tunnel Bind 返回的 Listener 能处理 HTTP 和 WS，空配置拒绝启动 |
| 2 | Go 核心 | 两条独立隧道，单会话，邀请验证、撤销与断线清理 |
| 3 | Android | 首次导入，手机进入等待，本次共享和控制分开确认，随时停止 |
| 4 | WebRTC | 首选 P2P，控制使用 DataChannel，5 秒无首帧或中断 3 秒进入中继 |
| 5 | 视频中继 | 单次采集，H.264 Annex B 走 WSS，解码失败降级 JPEG，限制积压 |
| 6 | 浏览器 | React + Tailwind CSS 单页，Chrome、Edge、Android、iPhone Safari 触控与旋转 |
| 7 | 发布 | Vite → go:embed → AAR → 签名 APK 和 SHA256，保留原包名 |
| 8 | 验收 | 同网、跨网、UDP 受限、三档丢包、连续两小时及 50 次启停 |

默认 TLS。弱网下 QUIC 控制 P95 降低至少 10% 且成功率不降，才考虑改默认值。无独立 TURN、离线唤醒、常驻等待或无人值守控制。实测状态见 testing.md。
