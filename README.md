# Findroid-zc

> **Unofficial customized fork** of [Findroid](https://github.com/jarnedemeulemeester/findroid). Maintained for personal use and not affiliated with the original author or project.

[中文说明](README.zh-CN.md) · [详细更新记录（中文）](CHANGES.md) · [Detailed changelog (English)](CHANGES.en.md)

Findroid is a third-party native Android application for Jellyfin that lets you browse and play movies and series without using the Jellyfin web UI. A Jellyfin server **12.0 or newer** is required.

This branch is **Findroid-zc V1.0** (`versionName 1.0`, `versionCode 36`). The debug build uses the package name `dev.jdtech.jellyfin.debug`, so it can be installed alongside the official Findroid app without a signature conflict.

## What is different in this fork

### Season page: batch download and batch delete
- Added **Batch download** and **Batch delete** buttons on a season's episode list.
- The buttons show how many episodes can be acted on, and stack vertically on narrow/portrait screens so the counts are never clipped.
- The download button is enabled based on "not downloaded and not downloading" rather than the upstream `canDownload` flag.
- A confirmation dialog and a result summary (succeeded / failed) are shown for both actions.

### Self-hosted download engine (replaces Android `DownloadManager`)
- Downloads are performed inside the app process with **OkHttp** and **WorkManager**, instead of the system `DownloadManager`.
- Uses a `.part` temporary file and supports **HTTP Range resume** after interruption.
- Foreground notification, `PARTIAL_WAKE_LOCK` and Wi-Fi lock keep long downloads alive in the background.
- On completion the file is renamed, the `.download` suffix is removed and the database is updated, so the item correctly flips to the downloaded state.
- Legacy `.download` records are migrated once on startup.

### Download queue
- At most **5 files download concurrently**; the rest wait in a FIFO queue.
- A new **Download queue** screen is reachable from the Downloads page.
- Each queued item shows title, status (downloading / waiting / failed), progress bar, percentage, downloaded/total size and live speed.
- The queue refreshes once per second and is ordered by **add order (first in, first out)**.
- Completed items are not shown in the queue; they appear in the normal downloads list.

### Cancellation
- Cancel a single file from its queue card, with database cleanup so no "downloading" zombie state remains.
- **Cancel all** cancels only active/queued downloads and never touches already completed files.

### Failure retry
- Transient network/IO errors are retried automatically (2 retries with exponential backoff) and resume from the retained `.part` file.
- A permanently failed task shows a **Retry** button in the queue, so you no longer need to delete it and add it again.

### Subtitles and danmaku
- External streams (subtitles/danmaku) are downloaded with Jellyfin auth (both `X-Emby-Token` header and `api_key` query parameter), so they no longer fail with 401.
- The queue only lists main video files; external streams are downloaded alongside the video but hidden from the queue. Legacy external-stream tasks from older versions are hidden too, via their database `downloadId` linkage.

### Fixes
- Fixed a startup/download crash on Android 14+ caused by a mismatched foreground service type.
- Fixed the completed-download state not being reflected in the library.
- Fixed clipped button counts on portrait screens.
- Fixed cancelled tasks being shown as failed or left in the queue.
- Fixed "Cancel all" deleting completed downloads.
- Fixed re-downloading a previously cancelled item not appearing in the queue.

See [CHANGES.en.md](CHANGES.en.md) for the full detailed list, including troubleshooting notes.

## Upstream features retained

The fork keeps the upstream feature set, including:

- Native interface for movies, series, seasons and episodes (direct play, no transcoding)
- ExoPlayer and mpv players with a wide range of video/audio/subtitle codecs
- Offline playback, picture-in-picture, chapters, trickplay and intro/credits skip
- Multi-language UI via Weblate

Screenshots below are from the upstream project and may not reflect this fork's additions.

| Home | Library | Movie | Season | Episode |
|------|---------|-------|--------|---------|
| ![Home](fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png) | ![Library](fastlane/metadata/android/en-US/images/phoneScreenshots/2_en-US.png) | ![Movie](fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png) | ![Season](fastlane/metadata/android/en-US/images/phoneScreenshots/4_en-US.png) | ![Episode](fastlane/metadata/android/en-US/images/phoneScreenshots/5_en-US.png) |

## Build

Requirements: **JDK 17** and an Android SDK with the build tools/platform used by the project.

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:phone:assembleLibreDebug
```

On Windows:

```bat
set JAVA_HOME=C:\path\to\jdk17
set ANDROID_HOME=C:\path\to\android-sdk
gradlew.bat :app:phone:assembleLibreDebug
```

The debug APK is written to:

```text
app/phone/build/outputs/apk/libre/debug/phone-libre-arm64-v8a-debug.apk
```

Install with `adb install -r <apk>`. The debug build is signed with the Android debug key: it is convenient for personal use but **should not be distributed as a public release**. If you publish an APK, build the release variant with your own signing key.

Machine-specific local build scripts are intentionally not tracked; configure `JAVA_HOME` and `ANDROID_HOME` in your own environment.

## Network and VPN note

Whether downloads go through a VPN is decided by the device routing table and the Jellyfin address you configured, not by which process performs the download. With a split-tunnel VPN, only addresses inside the tunnel subnet are routed through it. Android 14+ may also require the **Local network / Nearby devices** permission for an app to reach a LAN server; grant it after installing or clearing app data.

Details and a security assessment are in the [download notes](ENCRYPTION_ASSESSMENT.md).

## License

This project is licensed under the [GPLv3](LICENSE), inherited from the upstream project. If you distribute a modified APK, you must make the corresponding source available under the same license.

Findroid-zc is an independent fork. Jellyfin is a trademark of the Jellyfin project; Android and Google Play are trademarks of Google LLC. Use of upstream names or logos does not imply endorsement.
