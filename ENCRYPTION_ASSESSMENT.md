# Findroid 下载链路安全与网络评估

日期：2026-12-17
对象：`xhb519/findroid` 定制分支（批量下载 + 自研下载服务）

本文档记录下载链路的协议、加密现状、可选加固方案，以及 VPN / 局域网连接问题的排障结论。文中不再包含任何具体服务器地址或本机路径。

## 一、结论摘要

| 层面 | 现状 | 是否值得做 | 成本 |
|------|------|-----------|------|
| 传输加密（HTTPS） | 取决于 App 里填的服务器地址 | **优先做** | 低，主要是服务端配置 |
| Token 隐藏 | `api_key` 明文放在 URL 查询参数里 | 顺带做 | 中，需改下载引擎 |
| 本地文件加密 | 原始视频明文，仅后缀伪装 | **不建议** | 高，侵入下载/播放全链路 |

**最重要的判断**：下载文件“明文”的风险被夸大了。现代 Android 默认启用基于文件的加密（FBE），锁屏状态下闪存数据本身就是密文。真正能拿到明文的场景基本只有：手机处于解锁状态 + root 或 adb 拷文件。除非有明确的“解锁后被他人拷走”威胁模型，本地文件加密收益很小，还会破坏播放链路。

## 二、下载链路与协议现状（代码已核实）

1. **触发**：`SeasonViewModel` → `Downloader.downloadItem()`（批量就是循环调用）。
2. **取源**：`DownloaderImpl` 调 `jellyfinRepository.getMediaSources(item.id, true)`，其中 `includePath=true` 触发 `getStreamUrl()` → `videoApi.getVideoStreamUrl(itemId, static=true, mediaSourceId)`。
3. **下载地址**：Jellyfin SDK 生成的 `/Videos/{ID}/stream?Static=true&mediaSourceId=...&api_key={token}` —— **静态直连流，不转码**，即原始文件字节流。
4. **下载引擎**：本分支已改为 App 进程内 **OkHttp + WorkManager**（`FileDownloadWorker`），写入 `.part` 临时文件，完成后去掉 `.download` 后缀并更新数据库。早期版本使用系统 `DownloadManager`。
5. **落盘**：`{外部私有目录}/downloads/{itemId}.{sourceId}.download`，内容是原始视频字节流，仅后缀用于识别。
6. **播放**：`PlaylistManager` 取 `FindroidSourceType.LOCAL` 的 `path` 直接喂给播放器；播放器靠探测文件内容识别格式，不依赖后缀。

关键点：**协议是 http 还是 https，完全取决于 App 中配置的服务器地址**。App 不会强制升级或降级。

## 三、安全现状逐层评估

### 3.1 传输层
- 若服务器地址是 `http://`：同一局域网可抓包看到完整视频流和 URL 中的 token。**这是当前最实际的风险。**
- 若是 `https://`：TLS 保护传输内容，抓包看不到明文。
- Jellyfin 客户端在局域网常配 `http://`，因为内网“看起来安全”，但公共 Wi-Fi 未必可信。

### 3.2 Token 暴露面
- Jellyfin SDK 把 `accessToken` 作为 `api_key` 查询参数拼进 URL（因为该 URL 要给外部播放器使用，无法设置 Header）。
- 后果：即使走 HTTPS，完整 URL（含 token）也会被**服务端访问日志、反向代理日志**记录。
- 本分支改用 OkHttp 后，已具备自行拼接干净 URL 并添加 `X-Emby-Token` Header 的条件，不再受系统 `DownloadManager` 的限制。

### 3.3 本地文件
- 文件位于 App 私有目录 `Android/data/<包名>/files/downloads/`，Android 11+ 下其他 App 无直接读取权限。
- 物理接触 + USB/adb，或 root 后仍可拷走；拷走后改回正常视频后缀即可播放。
- 系统 FBE 已在锁屏时加密闪存数据，因此“被拷走”的前提基本是手机处于解锁状态。

## 四、可选方案对比

### 方案 A：全链路 HTTPS（推荐，收益最大）
- **做法**：给 Jellyfin 配置 HTTPS 入口（公网可用反向代理 + Let's Encrypt；纯内网可自签证书并导入手机），然后把 App 里的服务器地址改成 `https://`。
- **App 改动**：0 行。
- **效果**：传输内容加密，彻底防局域网抓包。
- **残留风险**：token 仍在 URL 里，会进服务器/代理日志。若介意，配合方案 B。

### 方案 B：Token 改走 Header（可选增强）
- **做法**：不再直接使用 SDK 生成的带 `api_key` 的 URL；由 App 拼出干净的 `/Videos/{id}/stream?Static=true&mediaSourceId=...`，并在 OkHttp 请求里加 `X-Emby-Token: <token>`。
- **App 改动**：中（改 `DownloaderImpl` 与取 token 逻辑）。
- **效果**：token 不进 URL，日志不再泄露。
- **前提**：Jellyfin 服务端接受 `X-Emby-Token` Header（标准支持）。

### 方案 C：本地文件 AES 加密（不推荐）
- **做法**：下载时边下边加密，或完成后读文件 → AES-GCM 加密覆写；播放前解密到临时文件。
- **App 改动**：大，侵入下载、播放、删除、进度查询全链路。
- **副作用**：
  - 下载完成到加密之间有明文窗口期；
  - 大文件播放前解密耗时明显；
  - 临时解密文件仍是明文（受 FBE 保护）；
  - 播放器无法直接读加密流，需要临时文件或自定义数据源。
- **结论**：投入产出比差，除非有强需求否则不做。

### 方案 D：用组网替代公网暴露（视部署环境）
- 若 Jellyfin 在内网且没有 HTTPS，可用 WireGuard / Tailscale / OpenVPN 等组网，App 通过加密隧道访问，等价于传输加密。
- 注意：分流模式下只有落在隧道网段内的地址才走隧道。

## 五、推荐路线

1. 先确认 App 里配置的 Jellyfin 地址（内网 IP / 域名、http 还是 https）。
2. 能上 HTTPS 就上 HTTPS（方案 A），App 零改动，一次配置长期受益。
3. 介意日志泄露 token 再做方案 B，与 A 叠加，改动可控。
4. 方案 C 搁置，除非能说清具体威胁模型。

## 六、VPN 与局域网连接问题排障结论

### 6.1 核心结论
**是否走 VPN 由设备路由表决定，不由发起请求的进程决定。** 目标 IP 落在 VPN 路由内就走隧道，否则直连。早期“下载不走 VPN”的现象主要来自两个独立因素：系统 `DownloadManager` 的分应用代理问题，以及分流 VPN 的路由规则。

### 6.2 系统 DownloadManager 与分应用代理（历史问题）
- 早期版本用系统 `DownloadManager`，它运行在 `system_server` 进程，不在很多 VPN 客户端的“分应用代理”勾选列表里，因此出现“刷列表走 VPN、唯独下载不走”的现象。
- 此外，VPN 常见的“绕过局域网 IP”规则会让私网地址永远直连。
- 本分支已改为进程内 OkHttp + WorkManager，这一层原因已消除；若仍出现类似现象，优先检查路由表与本地网络权限。

### 6.3 分流 VPN 与隧道地址
- 系统级 VPN（如 OpenVPN Connect）属于全局 `VpnService`，会接管整设备路由；但“全局客户端”不等于“全局路由”。客户端配置若没有 `redirect-gateway`，仍可能是分流模式，只路由服务端推送的网段。
- 因此：访问内网 IP 时，如果手机本身就在同一局域网，走的是直连而不是隧道；访问隧道内网地址时，只有连上 VPN 后才有对应路由，否则不通。
- 这类现象都是预期的路由行为，不是 App 的下载 bug。

### 6.4 Android 本地网络权限
- 在较新的 Android / targetSdk 版本上，App 访问局域网服务器需要运行时授予 **ACCESS_LOCAL_NETWORK（本地网络 / 附近设备）** 权限。
- 重装 App、清除数据或改用独立包名后，该权限不会自动保留；未授予时访问局域网 IP 会被系统静默拦截，OkHttp 约 6 秒超时。
- 表现很容易误判：开 VPN 后从另一网络接口访问同一地址反而正常，于是看起来像“只有开 VPN 才能连”。解决：在系统设置里给本 App 授予「附近设备 / 本地网络」权限。

### 6.5 验证方法
1. 手机关闭 Wi-Fi，只用移动数据并保持 VPN 连接；此时访问仅隧道内可达的地址若能刷出列表，说明确实走隧道。
2. 对照：同一移动数据环境下访问纯局域网地址应连不上。
3. 下载时观察 VPN 客户端的 rx/tx 是否增长。
4. 在服务端日志中确认请求来源 IP 是隧道地址还是本地宽带地址。

---

> 本文档只记录通用结论，不包含任何个人服务器地址、域名、账号或本机路径。
