# Findroid-zc 修改说明

基于 `xhb519/findroid` fork 的定制版本。本文档记录相对上游主分支（2026-12-17 快照）的全部改动。

[English version](CHANGES.en.md) · [English README](README.md) · [中文说明](README.zh-CN.md)

- 应用名：**Findroid-zc**
- 版本：**V1.0**（versionCode 36）
- 调试包名：`dev.jdtech.jellyfin.debug`
- 目标产物：`phone-libre-arm64-v8a-debug.apk`

---

## 一、功能新增

### 1. 剧集季页面：批量下载 / 批量删除
在剧集季（Season）页面新增两个批量操作按钮，可一次性下载或删除本季所有剧集：
- 按钮后显示可操作数量；竖屏窄屏（<480dp）下按钮自动上下排列，避免数字被裁切。
- 下载/删除带结果提示（成功/失败集数）、存储位置选择、二次确认弹窗。
- 批量下载不依赖原本的 `canDownload` 字段，改用「未下载且未在下载中」判断，并对取源失败做兜底。

### 2. 自研下载服务（替代系统 DownloadManager）
完全改为 App 内的下载实现，解决切后台下载中断的问题：
- `FileDownloadWorker`（`core/.../utils/`）：基于 OkHttp 流式写入 `.part` 临时文件，支持 **HTTP Range 断点续传**。
- 前台服务通知 + `PARTIAL_WAKE_LOCK` + WIFI Lock，保证切后台、长时间下载不被系统杀死。
- 完成后 `.part` → 去 `.download` 后缀重命名，并更新数据库路径，使 `isDownloaded()` 正确翻转为已下载状态。
- 配套 Manifest：新增 `WAKE_LOCK`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC` 权限，并覆盖声明 WorkManager 的 `SystemForegroundService` 为 `dataSync` 类型（见修复章节）。

### 3. 下载并发队列（最多 5 个）
- Worker 内用协程 `Semaphore(5)` 做并发闸门，视频主文件和外挂字幕统一计入，超过 5 个的任务挂起排队，前面完成/失败即释放名额。
- 排队任务先进入前台服务状态（持通知不持唤醒锁），避免被 WorkManager 10 分钟超时中止。

### 4. 下载队列查看页面
- 下载页顶栏新增「查看下载任务」入口按钮，进入「下载队列」页面。
- 队列页展示每个文件的标题、状态（下载中／等待中／失败）、进度条 + 百分比、已下载/总大小、**实时下载速度**（Worker 每 500ms 按滑动窗口计算并上报）。
- 每秒自动刷新，按**添加先后顺序（FIFO，先进在上）**排序（入队时打单调递增序号 tag）。
- 已完成的任务不进队列（在下载清单里查看）。

### 5. 取消下载
- 单个取消：每个任务卡片带删除按钮，确认后取消该文件并级联清理数据库（视频源清理 movie/episode，字幕只清字幕），不留「下载中」僵尸状态。
- 全部取消：顶栏按钮，确认后取消**当前队列中所有活跃任务**；不影响已下载完成的内容。

### 6. 下载失败重试
- Worker 遇到网络/IO 异常时先**自动重试 2 次**（指数退避，10 秒起），超过上限才标记失败；`.part` 文件保留，重试时通过 Range 从断点继续。
- 最终失败的任务在队列卡片上新增**重试按钮**，点击后复用原 URL/路径重新入队，并排到队列末尾；不需要删除再重新添加。
- 重试会清除该任务的旧取消标记，避免被误过滤。

### 7. 外挂字幕/弹幕下载认证 + 队列隐藏外挂流
- 字幕、弹幕等外挂媒体流的下载地址是手动拼的 `服务器地址 + deliveryUrl`，此前未带认证信息，OkHttp 裸请求返回 401 导致这类任务总是下载失败。现在为外挂流请求加上 `X-Emby-Token` 头（token 从当前服务器用户读取），并通过 tag 传递以便重试时保留。
- 外挂流不再单独显示在下载队列中：队列页过滤掉带外挂流标记的任务，只显示视频主文件，避免字幕/弹幕失败被误看成下载故障。外挂流仍会随主视频一起下载，并计入并发闸门。
- 修复历史遗留任务仍显示的问题：旧版本创建的外挂流任务没有外挂流标记 tag，此前无法被隐藏。现在改用「downloadId 关联 mediastreams 数据库记录」来判断，新旧外挂流任务一律不在队列中显示。
- 认证双保险：外挂流请求同时带 `X-Emby-Token` 头和 `api_key` 查询参数（兼容不同 Jellyfin 版本 / 反向代理只认其中一种的情况），若 deliveryUrl 已含 `api_key` 则不重复添加。
- 清理无法重试的历史 FAILED 僵尸任务：重试功能上线前创建的失败任务缺少 URL/路径 tag，点重试无反应且一直留在队列里。队列现在会自动隐藏并从 WorkManager 中清除这类无法重试的旧失败任务；新任务始终带完整 tag，不受影响。

### 8. 应用名与版本
- `app_name` 改为 `Findroid-zc`（中英文及 debug 资源）。
- versionName `1.0`、versionCode `36`（高于原版避免降级安装失败）。
- APK 输出文件名改为 `Findroid-zc-v1.0-...`。

---

## 二、问题修复

1. **启动/下载闪退**：自研 Worker 前台通知指定了 `DATA_SYNC` 类型，但 Manifest 中 WorkManager 的 `SystemForegroundService` 未声明该类型，Android 14+ 抛 `IllegalArgumentException` 杀进程；崩溃前的残留任务还会导致启动即崩。已在 Manifest 覆盖声明 `android:foregroundServiceType="dataSync"` 修复。
2. **下载完成但状态不显示**：自研 Worker 原本只做 `.part → .download` 重命名，漏掉「去 `.download` 后缀 + 更新数据库」步骤，导致文件已下完却一直显示下载中。已修正完成逻辑，并新增一次性历史数据迁移（`LegacyDownloadMigrator`，仅处理 `.download` 文件本体存在的记录，不误伤进行中任务）。
3. **竖屏按钮数字被裁切**：批量按钮改用 `BoxWithConstraints` 做窄屏换行布局。
4. **取消后显示「下载失败」且残留队列**：取消状态 `CANCELLED` 被误映射为失败且未过滤；Worker 的 `catch (Exception)` 吞掉了 `CancellationException`。已改为跳过 `CANCELLED`、按取消时记录的 id 过滤、并让取消异常向上传播。
5. **全部取消误删已完成下载**：原实现按 tag 取全部历史 work（含已完成 `SUCCEEDED`）一起清理。已统一「活跃任务」判定（队列显示与全部取消共用），只清理真正在下载/排队/失败的任务。
6. **取消全部后重新下载同一剧集不显示**：downloadId 基于 source.id 稳定生成，旧的取消标记未清除导致新任务被误过滤。已在入队时清除对应 id 的取消标记。

---

## 三、排障结论（非代码问题）

- **局域网连接超时**：改版为独立包名且曾清数据，Android 16 / targetSdk 37 的运行时权限 `ACCESS_LOCAL_NETWORK`（本地网络／附近设备）未授予，导致 app 访问局域网 IP 被系统静默拦截，OkHttp 报 6 秒超时；开 VPN 走另一网络接口则不受限。解决：给 Findroid-zc 授予「附近设备／本地网络」权限（重装/清数据后需重新授权）。
- **下载链路协议**：静态直连流（不转码），http/https 取决于 App 内配置的服务器地址。详见 `ENCRYPTION_ASSESSMENT.md`。

---

## 四、改动文件清单

### 新增文件
| 文件 | 说明 |
|------|------|
| `core/.../utils/FileDownloadWorker.kt` | 自研下载 Worker（OkHttp + Range 续传 + 并发闸门 + 前台服务） |
| `core/.../utils/DownloadTaskInfo.kt` | 队列任务数据模型 |
| `core/.../utils/LegacyDownloadMigrator.kt` | 历史下载状态一次性迁移 |
| `core/.../core/presentation/downloader/DownloadQueueViewModel.kt` | 下载队列轮询 ViewModel |
| `app/phone/.../presentation/film/DownloadQueueScreen.kt` | 下载队列页面 |
| `build_local.bat` / `build_release.bat` | 本地编译脚本 |
| `BUILD_RESULT.md` / `ENCRYPTION_ASSESSMENT.md` / `CHANGES.md` | 编译结果、加密评估、本文档 |

### 主要修改文件
| 文件 | 说明 |
|------|------|
| `core/.../utils/DownloaderImpl.kt` | 下载入队、进度/队列查询、并发、取消逻辑（改动最多） |
| `core/.../utils/Downloader.kt` | 新增队列查询、取消接口 |
| `modes/film/.../season/SeasonViewModel.kt` / `SeasonAction.kt` / `SeasonState.kt` | 批量下载/删除逻辑 |
| `app/phone/.../SeasonScreen.kt` | 批量按钮与竖屏布局 |
| `app/phone/.../DownloadsScreen.kt` | 队列入口按钮 |
| `app/phone/.../NavigationRoot.kt` / `NavigationRoutes.kt` | 队列页导航 |
| `app/phone/.../BaseApplication.kt` | WorkManager 工厂保留 + 迁移触发 |
| `app/phone/src/main/AndroidManifest.xml` | 下载相关权限 + 前台服务类型声明 |
| `data/.../database/ServerDatabaseDao.kt` | 迁移与清理所需 DAO 方法 |
| `buildSrc/.../Versions.kt`、`app/phone/build.gradle.kts` | 版本、应用名、产物文件名 |
| `core/src/main/res/values/strings.xml`、`values-zh-rCN/strings.xml`、`core/src/debug/res/values/strings.xml` | 新增字符串与应用名 |

---

## 五、编译与安装

- 环境：JDK 17 + 项目所需版本的 Android SDK / Build Tools。
- 编译：仓库根目录运行 `./gradlew :app:phone:assembleLibreDebug`（Windows 用 `gradlew.bat`）。
- 产物：`app/phone/build/outputs/apk/libre/debug/phone-libre-arm64-v8a-debug.apk`。
- 安装：`adb install -r <apk>`；覆盖安装时手机需确认「允许通过 USB 安装」。
- 签名：Android Debug 默认签名，与正式版包名/签名不同，可与原版共存；不适合公开正式分发，公开发布请用自有 release 签名密钥。

> 注意：并发上限目前写死为 `MAX_CONCURRENT_DOWNLOADS = 5`（`FileDownloadWorker.kt`）；如需做成设置项可再改。
