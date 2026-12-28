# 隧道配置

同一个 APK 根据导入的 JSON 选择隧道。已有 `version: 1` 配置继续使用 GOST，覆盖安装可保留原邀请链接。`version: 2` 必须提供 `provider`，支持 `cloudflare` 和 `gost`。重新导入配置会更换邀请链接。

## 多部手机同时使用

**每部手机使用独立的 `lead.json`、网页域名和媒体域名。** 邀请链接中 `#/r/` 后的邀请码由手机在信令连接建立后校验。浏览器发起 HTTP 请求时不会发送 `#` 及其后的内容，隧道入口无法据此选择手机。

- **Cloudflare Tunnel** 每部手机[创建独立的 Tunnel](#cloudflare-tunnel)，使用对应的 `tunnelToken`。同一 Tunnel 的多个连接器会被 Cloudflare 当作副本，流量可能转到另一部手机。
- **GOST（配置 v1 和 v2）** 多部手机可共用服务器、进程和监听端口。为每部手机[配置两条 Ingress 规则](#在同一台-gost-服务器上添加第二部手机)，分别指向独立的 `tunnelID` 和 `mediaID`。多部手机绑定同一个 ID 时，GOST 会在可用连接器之间分配连接。

如果共用配置的手机同时开启等待，即使各自生成了不同的邀请链接，也可能提示「邀请链接无效」、视频中继失败或断线后无法恢复。可让两部手机同时等待，分别打开各自的邀请链接，确认只有目标手机收到授权请求，再用「仅使用中继」检查各自的画面。

## Cloudflare Tunnel

1. 在 Cloudflare 托管的域名下[创建远程管理的 Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/get-started/create-remote-tunnel/)，选择 Cloudflared 类型。每部手机单独创建一个隧道、两个域名，避免[多个副本](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/configure-tunnels/tunnel-availability/)分流到其他设备。连接器由 APK 运行，可以直接进入路由配置。
2. 在该隧道的 Published application routes 添加以下两条路由。将 `example.com` 换为自己的域名，路径留空，服务类型选 HTTP，保留原始 Host。确认两个域名的 DNS 记录指向此隧道，启用 WebSockets 和边缘 HTTPS，给两个域名绕过缓存。

   | 公网域名 | 服务 URL | 用途 |
   | --- | --- | --- |
   | `lead.example.com` | `http://127.0.0.1:18080` | 网页、信令、控制 |
   | `lead-media.example.com` | `http://127.0.0.1:18081` | WSS 视频中继 |

   Lead 用这两个服务地址核对路由，在进程内处理请求。手机无需监听或开放这两个端口。连接器只处理表中两个域名，其他服务、私网和任意 TCP/UDP 转发均不可用。

3. 复制该隧道的 [Tunnel Token](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/configure-tunnels/remote-tunnel-permissions/)。在项目根目录执行以下命令，按提示粘贴令牌本身。脚本在新的私有目录生成 `lead.json`。

   ```powershell
   ./deploy/New-LeadConfig.ps1 -Provider cloudflare -Domain example.com -OutputDirectory "$HOME/Lead-CF"
   ```

   也可复制 [Cloudflare 手机模板](../deploy/lead.cloudflare.example.json)，填写两个小写 HTTPS 源地址和 `tunnelToken`。地址使用默认 HTTPS 端口，省略端口、路径和结尾斜线。`stun` 可省略。令牌持有者可以运行此隧道，泄露后需在 Cloudflare 轮换令牌、断开旧连接并重新导入。

   添加第二部手机时，可在新 Tunnel 中使用 `lead-b.example.com` 和 `lead-media-b.example.com`，服务 URL 沿用上表。为新 Tunnel 生成配置后，将 JSON 中的 `origin` 和 `mediaOrigin` 同步改为这两个域名对应的 HTTPS 地址。脚本的 `-OutputDirectory` 只指定输出目录。

4. 在手机[导入配置](#向手机传递配置)。导入时短暂注册连接器并检查两条路由，验证通过才保存。点击「开始等待」，从其他网络打开邀请链接，再临时启用「仅使用中继」检查视频。停止协助后连接器随会话关闭。

`transport` 设为 `auto` 时先尝试 QUIC，连接失败后尝试 HTTP/2。也可指定 `quic` 或 `http2`。手机网络需允许相应的 [7844 出站流量](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/configure-tunnels/tunnel-with-firewall/)，QUIC 使用 UDP，HTTP/2 使用 TCP。若导入成功但网页不可用，检查 DNS、边缘证书及访问策略。若只有中继失败，检查媒体域名和 WebSocket 规则。

## GOST v3

生成脚本默认输出 v1。手动使用 v2 时，把 GOST 手机模板的 `version` 改为 `2` 并增加 `"provider": "gost"`，其他字段沿用 v1。

模板以 GOST 3.3.3 为基线，在同一进程里定义多个监听器。服务器管理员能看到 TLS 终止后的页面、信令和中继画面。只使用自己信任的服务器，关闭请求体、WebSocket 内容记录与调试日志。

### 快速生成配置

在项目根目录用 PowerShell 7.3 或更高版本执行以下命令，将 `example.com` 换成自己的基础域名。

```powershell
./deploy/New-LeadConfig.ps1 -Domain example.com
```

脚本在用户目录下新建 `Lead-Private`，生成配对的 `gost-lead.yaml` 和 `lead.json`，包含两个随机 UUID 和专用密码。已有目录不会被覆盖。只将 YAML 合并到现有 GOST 配置，JSON 仅导入本人手机。

也可以手动复制 [GOST 模板](../deploy/gost.example.yaml) 和 [手机模板](../deploy/lead.example.json) 到项目外的私有目录。同步替换两份配置中的示例域名、两个 UUID 和专用密码。密码按 UTF-8 编码须为 **16–255 字节**，建议使用 32 个随机 ASCII 字符。手机在连接前会拒绝长度不符的密码和模板占位密码。

### 在同一台 GOST 服务器上添加第二部手机

假设手机 A 已使用生成脚本的默认域名。下表前两行是 A 的已有路由，后两行是为 B 新增的路由。四个 UUID 各不相同。

| 手机 | 手机配置中的地址 | `lead-ingress` 的 `hostname` | `endpoint` 取值 |
| --- | --- | --- | --- |
| A | `origin` | `lead.example.com` | A 的 `tunnelID` |
| A | `mediaOrigin` | `lead-media.example.com` | A 的 `mediaID` |
| B | `origin` | `lead-b.example.com` | B 的 `tunnelID` |
| B | `mediaOrigin` | `lead-media-b.example.com` | B 的 `mediaID` |

1. 给 B 的两个域名配置[DNS 和证书](#gost-的-cloudflare-dns-和证书)。已有泛域名解析和证书可覆盖这两个域名时，仍需在 GOST 中逐条配置映射。
2. 在私有目录中复制 A 的 `lead.json` 给 B。将 `origin` 和 `mediaOrigin` 中的域名换成表中 B 的域名，保留 `https://` 和原有端口。运行两次 PowerShell 命令 `[guid]::NewGuid().ToString()`，分别填入 B 的 `tunnelID` 和 `mediaID`。沿用同一监听器的 `server`、`serverName`、`username` 和 `password`。重新运行生成脚本会生成新密码，且同一基础域名会生成相同的网页和媒体域名。
3. 在服务器的 `gost-lead.yaml` 中找到名为 `lead-ingress` 的条目，在其 `rules` 列表末尾追加 B 的两条规则。`hostname` 只填域名，`endpoint` 填 B 对应的 UUID。
4. 按原有方式[加载 GOST 配置](#加载-gost-配置)，在 B 上导入新 JSON 并分享 B 的邀请链接。

## 向手机传递配置

在首次启动页面或「设置」中选择「导入配置」。三种方式均在隧道验证通过后保存配置并生成新的邀请链接。

- **从文件导入** 选择 UTF-8 编码的 `lead.json`，最多 16384 个字符。
- **从链接导入** 粘贴直接返回同一 JSON 的 HTTPS 地址，或粘贴自带配置的 `lead://config/…` 链接。
- **扫码导入** 用本地二维码工具将配置链接或 JSON 原文编码为二维码，在手机上扫码后确认导入。配置较大时可将 HTTPS 地址制成二维码。

通过粘贴或扫码导入 HTTPS 直链后，Lead 会加密保存原地址，每次启动时在后台下载一次配置，也可以在「设置 → 检查配置更新」中手动检查。Lead 比较本次与上次成功保存的配置原文的 SHA-256，内容有变化且隧道验证通过后才更新。更新保留邀请令牌和手机上手动选择的控制权限。若 `origin` 变更，需重新分享邀请链接。旧版未保存来源地址，需重新导入一次 HTTPS 直链。

无需托管文件时，在 `lead.json` 所在目录运行以下 PowerShell 命令，将 UTF-8 JSON 编码成 Base64URL 配置链接并复制到剪贴板。

```powershell
$json = Get-Content -Raw -Encoding utf8 ./lead.json
$encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
Set-Clipboard "lead://config/$encoded"
```

配置链接和二维码包含或可获取隧道密码或 Tunnel Token，请通过私密渠道传递。日常远程协助只分享首页生成的邀请链接。

## 分发时预设 Lead 的控制权限

生成配置时加上 `-BlockSelfControl`，或在手机端 `lead.json` 的顶层设置 `"blockSelfControl": true`。导入后，Lead 在前台时对方只能查看，手机切到其他应用后可继续远程操作。省略该字段或设为 `false` 时，授权后也可直接操作 Lead。

手机可在「设置 → 禁止远程操作 Lead」中随时更改，立即生效并保留邀请链接。重新导入时使用新文件的设置。

## GOST 的 Cloudflare DNS 和证书

以下域名与生成脚本一致，均指向 GOST 服务器的公网地址。

| 域名 | Cloudflare 代理状态 | 用途 |
| --- | --- | --- |
| `lead.example.com` | 已代理（橙云） | 网页、信令和控制 |
| `lead-media.example.com` | 已代理（橙云），也可仅 DNS 直连 | WebSocket 视频中继 |
| `lead-tunnel.example.com` | **仅 DNS（灰云）** | Android 直连 GOST 原生 TLS / QUIC 隧道 |

Cloudflare 普通代理支持 [WebSocket](https://developers.cloudflare.com/network/websockets/)。即使 `8443` 在 HTTPS 代理端口列表中，普通橙云也无法转发该端口上的 GOST 原生隧道。灰云记录会公开源站 IP。

- **Cloudflare 面板**：启用 Universal SSL 和 WebSockets，将 SSL/TLS 加密模式设为[完全（严格）](https://developers.cloudflare.com/ssl/origin-configuration/ssl-modes/full-strict/)。若已有强制缓存规则，给网页和媒体域名设置绕过缓存。
- **GOST 证书**：建议用 Let's Encrypt 通过 Cloudflare DNS-01 申请 `*.example.com`，三个监听器 `lead-https`、`lead-tls`、`lead-quic` 共用证书。在各自的 `listener.tls` 中将 `certFile` 和 `keyFile` 指向实际完整证书链和私钥，续期后让 GOST 重新加载证书。私钥仅保存在服务器上。
- **证书范围**：Android 会直接校验 `serverName` 对应的证书，隧道入口不能只用 [Cloudflare Origin CA](https://developers.cloudflare.com/ssl/origin-configuration/origin-ca/)。手动模板里的 `media.lead.example.com` 也超出 `*.example.com` 和常规 Universal SSL 的覆盖范围，建议同步改为上表的同级域名。

## Nginx 已占用 443 时改用 2053

**保留 Nginx 的 443，给 GOST 的网页和媒体入口使用 2053/TCP。** 无需修改 Nginx 或重新构建 APK。若 443 空闲，沿用模板默认值即可，手机端无需添加端口。

1. 在 `gost-lead.yaml` 中找到 `lead-https`，仅将该服务的 `addr` 从 `":443"` 改为 `":2053"`。保留原有 `listener`、`handler` 和 `forwarder`。两个 Ingress 的 `hostname` 仍只填域名。
2. 在 `lead.json` 中同步修改以下两个字段，保留其余字段。地址使用小写 HTTPS 源地址，不带路径或末尾斜线。

   ```json
   {
     "origin": "https://lead.example.com:2053",
     "mediaOrigin": "https://lead-media.example.com:2053"
   }
   ```

3. 在防火墙和云安全组放行 `2053/TCP`。若使用 Docker 桥接网络，在已有 `ports` 列表中映射 `"2053:2053/tcp"`，并保留隧道端口映射。

Cloudflare [支持的 HTTPS 代理端口](https://developers.cloudflare.com/fundamentals/reference/network-ports/)包括 `443`、`2053`、`2083`、`2087`、`2096` 和 `8443`。若 2053 也被占用，可选其他空闲端口并同步修改以上三处。本方案已将 8443 分配给手机隧道。

## 加载 GOST 配置

1. 按名称合并 `services` 和 `ingresses`，避免覆盖已有规则。若希望保留无端口的邀请链接，也可省略 `lead-https`，由现有 Nginx 在 443 终止 HTTPS，按两个域名反代到 `http://127.0.0.1:18080`，保留原始 Host、HTTP/1.1 Upgrade 和长连接。
2. 对外开放 `8443/TCP`。手机配置中的 `server` 保持 `lead-tunnel.example.com:8443`，`serverName` 保持 `lead-tunnel.example.com`。`auto` 和 `tls` 使用 TLS，`quic` 需另放行 `8443/UDP`，连接失败时回退 TLS。`18080` 和 `18443` 仅在服务器回环地址监听，无需对公网开放。
3. 按原有运维方式加载 GOST 配置，将私有 JSON 安全传给手机并导入，移除下载目录和云盘中的多余副本。**重新导入配置会更换邀请链接**，请重新分享。导入成功只说明隧道绑定通过，网页和媒体入口仍需分别验证。

## 上线检查

在手机点「开始等待」，再从其他网络打开完整邀请链接。确认能看到手机的授权请求。可在手机设置中临时选择「仅使用中继」检查媒体域名、H.264 与 JPEG。结束后改回「优先直连」。

- 若手机提示导入失败，核对隧道证书、用户名、密码、UUID 和 8443 端口。
- 若等待期间访问网页返回 503，核对入口 Host、Ingress 主机名与主隧道 UUID。
- 若直连正常但视频中继失败，核对媒体证书、媒体 UUID、WebSocket Upgrade 和服务器出口带宽。
- 若一直走 GOST WSS，先确认「仅使用中继」已关闭，再看浏览器「连接监控」中的直连结果。若显示某端无 srflx，说明未观察到该端的 STUN 映射候选，可检查该端到 STUN 的 UDP 连通性。若显示「已连接，无首帧」，优先检查录屏、编码和浏览器解码。两端都有映射仍可能因 NAT 或防火墙限制而无法直连。
- 手机和浏览器共用 `stun` 列表。默认将芒果 TV、小米、哔哩哔哩的国内节点排在 Cloudflare、Google 前面。WebRTC 可并行查询多个地址，最先返回有效映射的节点取决于各端网络。STUN 只用于发现地址，视频和控制指令不经过 STUN 节点。
- 空列表、仅含 `stun:stun.cloudflare.com:3478` 的旧模板，以及在其后加上 `stun:stun.l.google.com:19302` 的旧模板，升级后自动使用上述五个节点。其他自定义列表按原配置使用。覆盖安装可继续使用原邀请链接，重新导入配置会更换链接。
- 共享开始后应能看到 Lead 界面。若只有部分页面发黑，可能是系统或应用对该页面限制了录屏。
- 泄露邀请时在手机重置链接。泄露配置时应同时轮换服务端隧道认证并重新导入，单独重置邀请无法撤销隧道凭据。
