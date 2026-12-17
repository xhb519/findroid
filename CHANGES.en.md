# Findroid-zc Change Log

This fork is based on `xhb519/findroid`. This document records all changes relative to the upstream branch snapshot from 2026-12-17.

- Application name: **Findroid-zc**
- Version: **V1.0** (`versionName 1.0`, `versionCode 36`)
- Debug package: `dev.jdtech.jellyfin.debug`
- Main build target: `phone-libre-arm64-v8a-debug.apk`

[中文版](CHANGES.md) · [English README](README.md) · [中文说明](README.zh-CN.md)

---

## 1. New features

### 1.1 Season page: batch download / batch delete
Two batch actions were added to a season's episode list to download or delete all episodes at once.

- The buttons show the number of actionable episodes and stack vertically on narrow screens (<480 dp) so the counts are never clipped.
- Both actions show a confirmation dialog and a result summary (succeeded / failed counts), plus storage-location selection for downloads.
- The download button is enabled based on "not downloaded and not downloading" instead of the upstream `canDownload` field, with a fallback when the media source cannot be resolved.

### 1.2 Self-hosted download service (replaces Android `DownloadManager`)
Downloads now run inside the app process to solve background interruptions.

- `FileDownloadWorker` (`core/.../utils/`): OkHttp streams into a `.part` temporary file and supports **HTTP Range resume**.
- Foreground notification + `PARTIAL_WAKE_LOCK` + Wi-Fi lock keep long downloads running in the background.
- On completion the `.part` file is renamed, the `.download` suffix is removed and the database path is updated, so `isDownloaded()` correctly reports the item as downloaded.
- Manifest additions: `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and an override declaring WorkManager's `SystemForegroundService` as `dataSync` (see fixes below).

### 1.3 Concurrent download queue (max 5)
- A coroutine `Semaphore(5)` in the worker limits parallel downloads. Main video files and external subtitle streams share the limit; excess tasks wait and a slot is released when a task finishes or fails.
- Queued work still enters the foreground-service state (notification held, wake lock not held) to avoid the WorkManager 10-minute timeout.

### 1.4 Download queue screen
- A "View download tasks" button was added to the Downloads page.
- The queue screen shows each file's title, status (downloading / waiting / failed), progress bar with percentage, downloaded/total size and **live speed** (reported by the worker every 500 ms using a sliding window).
- It refreshes every second and is sorted by **add order (FIFO, oldest first)**, using a monotonically increasing tag assigned at enqueue time.
- Completed tasks are not shown in the queue; they appear in the normal downloads list.

### 1.5 Cancellation
- Single cancel: each card has a delete button; after confirmation the file is cancelled and the database is cleaned up (movie/episode source or subtitle only), leaving no "downloading" zombie record.
- Cancel all: cancels **all active tasks in the current queue**; already completed downloads are untouched.

### 1.6 Download failure retry
- On network/IO errors the worker now performs **2 automatic retries** (exponential backoff starting at 10 seconds) before marking the task FAILED. The `.part` file is kept, so a retry resumes via HTTP Range instead of restarting.
- A permanently failed task gets a **Retry** button on its queue card, which re-enqueues the same URL/path at the end of the queue — no need to delete and add it again.
- Retrying also clears any stale cancellation marker for that task so it is not filtered out.

### 1.7 External subtitle/danmaku authentication + hiding external streams from the queue
- External media streams (subtitles, danmaku) have hand-built URLs (`server address + deliveryUrl`) that previously carried no authentication, so plain OkHttp requests returned 401 and these tasks always failed. The worker now adds an `X-Emby-Token` header (token read from the current server user) and carries it in a tag so retries keep the auth.
- External streams are no longer shown as standalone rows in the download queue: the queue filters out tasks tagged as external streams, leaving only the main video. They are still downloaded alongside the video and still count toward the concurrency limit.
- Fixed legacy tasks still showing up: external-stream tasks created by older versions lack the external-stream tag and could not be hidden. The queue now identifies them by their `downloadId` linkage to a `mediastreams` database record, so both old and new external-stream tasks are hidden.
- Authentication is now dual-channel: external-stream requests send both the `X-Emby-Token` header and the `api_key` query parameter (covering Jellyfin versions / reverse proxies that honour only one), without duplicating `api_key` when the delivery URL already contains it.
- Clean up stale unretryable FAILED tasks: failures created before the retry feature lack URL/path tags, so Retry does nothing and they linger in the queue forever. The queue now hides and prunes such unretryable legacy failures from WorkManager; new tasks always carry complete tags and are unaffected.

### 1.8 Application name and version
- `app_name` changed to `Findroid-zc` in default, Chinese and debug resources.
- `versionName 1.0`, `versionCode 36` (higher than the original to avoid a downgrade install failure).
- Debug package name is `dev.jdtech.jellyfin.debug`, allowing side-by-side installation with the official app.

---

## 2. Bug fixes

1. **Startup/download crash**: the custom worker declared the `DATA_SYNC` foreground service type, but WorkManager's `SystemForegroundService` did not declare it in the Manifest. Android 14+ threw `IllegalArgumentException` and killed the process; leftover tasks could even cause a crash immediately on launch. Fixed by overriding `android:foregroundServiceType="dataSync"` in the Manifest.
2. **Downloaded but state not shown**: the worker renamed `.part` to `.download` but skipped removing the `.download` suffix and updating the database, so an item stayed "downloading" forever. Fixed the completion logic and added a one-time migration (`LegacyDownloadMigrator`) that only touches records whose `.download` file actually exists, so in-progress tasks are not affected.
3. **Clipped counts on portrait screens**: batch buttons now use `BoxWithConstraints` to wrap on narrow screens.
4. **Cancelled task shown as failed / left in queue**: `CANCELLED` was mapped to failure and not filtered, and the worker's `catch (Exception)` swallowed `CancellationException`. The mapping now skips `CANCELLED`, filters by recorded cancellation IDs, and lets cancellation propagate.
5. **Cancel all deleted completed downloads**: the old code took all work infos by tag, including `SUCCEEDED`. A shared "active task" predicate is now used by both the queue display and cancel-all.
6. **Re-download after cancel-all not visible**: `downloadId` is derived stably from `source.id`, so stale cancellation markers kept filtering the new task. The marker is now removed when a task is enqueued.

---

## 3. Troubleshooting conclusions (not code defects)

- **LAN connection timeout**: after installing this fork as a separate package and clearing data, Android's runtime `ACCESS_LOCAL_NETWORK` (Local network / Nearby devices) permission was not granted, so LAN IPs were silently blocked and OkHttp timed out after ~6 seconds. Connecting over VPN used another network interface and worked. Fix: grant the "Nearby devices / Local network" permission to the app after install or data clear.
- **Download protocol**: static direct stream (no transcoding); HTTP vs HTTPS depends entirely on the server address configured in the app. See `ENCRYPTION_ASSESSMENT.md`.
- **VPN routing**: with a split-tunnel VPN, only addresses inside the tunnel subnet go through it. A LAN address normally stays on the local network; this is expected behavior, not a downloader bug.

---

## 4. Changed files

### Added
| File | Description |
|------|-------------|
| `core/.../utils/FileDownloadWorker.kt` | Custom download worker (OkHttp + Range resume + concurrency gate + foreground service) |
| `core/.../utils/DownloadTaskInfo.kt` | Queue task data model |
| `core/.../utils/LegacyDownloadMigrator.kt` | One-time migration for legacy download state |
| `core/.../core/presentation/downloader/DownloadQueueViewModel.kt` | Queue polling ViewModel |
| `app/phone/.../presentation/film/DownloadQueueScreen.kt` | Download queue screen |
| `README.zh-CN.md`, `CHANGES.en.md` | Bilingual documentation |

### Main modifications
| File | Description |
|------|-------------|
| `core/.../utils/DownloaderImpl.kt` | Enqueue, progress/queue queries, concurrency and cancellation (most changes) |
| `core/.../utils/Downloader.kt` | New queue query and cancellation interfaces |
| `modes/film/.../season/SeasonViewModel.kt` / `SeasonAction.kt` / `SeasonState.kt` | Batch download/delete logic |
| `app/phone/.../SeasonScreen.kt` | Batch buttons and portrait layout |
| `app/phone/.../DownloadsScreen.kt` | Queue entry button |
| `app/phone/.../NavigationRoot.kt` / `NavigationRoutes.kt` | Queue screen navigation |
| `app/phone/.../BaseApplication.kt` | WorkManager factory retained + migration trigger |
| `app/phone/src/main/AndroidManifest.xml` | Download permissions and foreground service type |
| `data/.../database/ServerDatabaseDao.kt` | DAO methods for migration and cleanup |
| `buildSrc/.../Versions.kt`, `app/phone/build.gradle.kts` | Version, app name and output filename |
| `core/src/main/res/values/strings.xml`, `values-zh-rCN/strings.xml`, `core/src/debug/res/values/strings.xml` | New strings and app name |

---

## 5. Build and install

- Requirements: JDK 17 and the Android SDK/build tools used by the project.
- Build: `./gradlew :app:phone:assembleLibreDebug` (or `gradlew.bat` on Windows).
- Output: `app/phone/build/outputs/apk/libre/debug/phone-libre-arm64-v8a-debug.apk`.
- Install: `adb install -r <apk>`; confirm "allow install via USB" on the device if prompted.
- Signing: Android debug key, which differs from the official package/signature so the two apps can coexist. It is not suitable for a public release; use your own release signing key if distributing.

> Note: the concurrency limit is currently hardcoded as `MAX_CONCURRENT_DOWNLOADS = 5` in `FileDownloadWorker.kt`. It can be turned into a setting if needed.
