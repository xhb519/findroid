# Findroid-zc

> **非官方定制分支**，基于 [Findroid](https://github.com/jarnedemeulemeester/findroid) 修改，仅用于个人使用，与原作者及原项目无关。

[English README](README.md) · [详细更新记录（中文）](CHANGES.md) · [Detailed changelog (English)](CHANGES.en.md)

Findroid 是 Jellyfin 的第三方原生 Android 客户端，可直接浏览和播放电影、剧集，无需使用网页版界面。需要 **Jellyfin 12.0 或更高版本**的服务端。

当前分支版本为 **Findroid-zc V1.0**（`versionName 1.0`，`versionCode 36`）。debug 构建的包名是 `dev.jdtech.jellyfin.debug`，可与官方 Findroid 同时安装，不会发生签名冲突。

## 本分支的改动

### 剧集季页面：批量下载与批量删除
- 在季页面的剧集列表中新增 **批量下载** 和 **批量删除** 按钮。
- 按钮后显示可操作数量；竖屏窄屏下自动上下排列，避免数字被裁切。
- 下载按钮的可用条件改为「未下载且未在下载中」，不再依赖上游的 `canDownload` 字段。
- 两个操作均有二次确认和结果提示（成功 / 失败数量）。

### 自研下载服务（替代系统 DownloadManager）
- 下载改在 App 进程内用 **OkHttp + WorkManager** 完成，不再交给系统 `DownloadManager`。
- 使用 `.part` 临时文件，支持 **HTTP Range 断点续传**。
- 前台通知 + `PARTIAL_WAKE_LOCK` + Wi-Fi 锁，保证切后台后长时间下载不被中断。
- 完成后重命名文件、去掉 `.download` 后缀并更新数据库，条目能正确变为「已下载」。
- 启动时一次性迁移历史 `.download` 记录。

### 下载队列
- 最多 **5 个文件同时下载**，其余按 FIFO 顺序排队等待。
- 下载页新增「查看下载任务」入口，进入下载队列页面。
- 每个任务显示标题、状态（下载中 / 等待中 / 失败）、进度条、百分比、已下载/总大小和实时速度。
- 每秒刷新一次，按**添加先后顺序（先进先出）**排列。
- 已完成的任务不出现在队列页，可在普通下载列表中查看。

### 取消下载
- 队列卡片中可单独取消某个文件，并清理对应数据库记录，不留「下载中」僵尸状态。
- 「全部取消」只取消当前队列中**活跃/排队中**的任务，不会删除已下载完成的内容。

### 失败重试
- 网络/IO 类错误会先**自动重试 2 次**（指数退避），并保留 `.part` 文件从断点续传。
- 最终失败的任务在队列卡片上有**重试按钮**，无需删除后重新添加。

### 字幕与弹幕
- 外挂流（字幕/弹幕）下载时带上 Jellyfin 认证（`X-Emby-Token` 头 + `api_key` 查询参数双重保障），不再因 401 而失败。
- 下载队列只显示视频主文件；外挂流随视频一起下载，但不在队列中单独显示。旧版本遗留的外挂流任务也会通过数据库 downloadId 关联被隐藏。

### 问题修复
- 修复 Android 14+ 上前台服务类型不匹配导致的启动/下载崩溃。
- 修复下载完成后剧集未显示为已下载状态。
- 修复竖屏下按钮数字被裁切。
- 修复取消后显示「下载失败」或残留队列。
- 修复「全部取消」误删已完成下载。
- 修复取消后重新下载同一剧集不显示在队列中。

完整明细（含排障结论）见 [CHANGES.md](CHANGES.md)；英文版见 [CHANGES.en.md](CHANGES.en.md)。

## 保留的上游功能

本分支保留上游的主要能力，包括：

- 电影、剧集、季、剧集条目的原生界面（静态直连播放，不转码）
- ExoPlayer 与 mpv 播放器，支持广泛的视频、音频、字幕编码
- 离线播放、画中画、章节、缩略图预览、片头/片尾跳过
- 通过 Weblate 维护的多语言界面

下方截图来自上游项目，可能不包含本分支新增的界面元素。

| 首页 | 媒体库 | 电影 | 季 | 剧集 |
|------|--------|------|----|------|
| ![首页](fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png) | ![媒体库](fastlane/metadata/android/en-US/images/phoneScreenshots/2_en-US.png) | ![电影](fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png) | ![季](fastlane/metadata/android/en-US/images/phoneScreenshots/4_en-US.png) | ![剧集](fastlane/metadata/android/en-US/images/phoneScreenshots/5_en-US.png) |

## 编译

需要 **JDK 17** 和项目所需版本的 Android SDK / Build Tools。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:phone:assembleLibreDebug
```

Windows：

```bat
set JAVA_HOME=C:\path\to\jdk17
set ANDROID_HOME=C:\path\to\android-sdk
gradlew.bat :app:phone:assembleLibreDebug
```

debug APK 输出路径：

```text
app/phone/build/outputs/apk/libre/debug/phone-libre-arm64-v8a-debug.apk
```

使用 `adb install -r <apk>` 安装。debug 构建使用 Android 默认 debug 签名，适合个人使用，**不建议作为公开正式版分发**。若要公开发布 APK，请用你自己的签名密钥构建 release 版本。

包含本机路径的本地构建脚本不会纳入版本库；请自行配置 `JAVA_HOME` 和 `ANDROID_HOME`。

## 网络与 VPN 说明

下载是否走 VPN，取决于设备的路由表和 App 内配置的 Jellyfin 地址，而不是由哪个进程发起下载决定。在分流 VPN 下，只有落在隧道网段内的地址才会走隧道。Android 14+ 还可能要求授予「本地网络 / 附近设备」权限，App 才能访问局域网服务器；重装或清除数据后需要重新授权。

详细分析与安全评估见 [下载链路说明](ENCRYPTION_ASSESSMENT.md)。

## 许可证

本项目沿用上游的 [GPLv3](LICENSE) 许可证。如果你分发修改后的 APK，必须以相同许可证提供对应源码。

Findroid-zc 是独立分支。Jellyfin 是 Jellyfin 项目的商标；Android 与 Google Play 是 Google LLC 的商标。使用上游名称或标识不代表获得其背书。
