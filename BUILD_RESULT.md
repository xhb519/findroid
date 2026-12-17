# Findroid 编译结果

## 状态：✅ 成功

- 构建目标：`:app:phone:assembleLibreDebug`
- 结果：`BUILD SUCCESSFUL`，全部任务完成，无错误
- 日期：2026-12-17

## APK 产物

目录：`app/phone/build/outputs/apk/libre/debug/`

| 文件 | ABI |
|------|-----|
| `phone-libre-arm64-v8a-debug.apk` | arm64-v8a（主流手机） |
| `phone-libre-armeabi-v7a-debug.apk` | armeabi-v7a（32 位旧机） |
| `phone-libre-x86-debug.apk` | x86（模拟器） |
| `phone-libre-x86_64-debug.apk` | x86_64（模拟器） |

签名：Android Debug 证书（debug 构建默认签名，可直接安装，不能上架）。

## 环境与源码说明

- 需要 JDK 17 与项目所需版本的 Android SDK / Build Tools。
- 源码为本 fork 的定制分支，相对上游快照的改动见 [CHANGES.md](CHANGES.md)。
- 重新编译：在仓库根目录运行 `./gradlew :app:phone:assembleLibreDebug`（Windows 用 `gradlew.bat`）；首次全量编译较慢，后续通常为增量编译。
- 本机专用构建脚本不纳入版本库，请自行配置 `JAVA_HOME` 与 `ANDROID_HOME`。
