# 简·视频播放器（video-player）

「简·视频播放器」安卓工程源码与应用内更新分发仓库。App 启动后读根目录 `version.json`，发现有更高的 `versionCode` 就在应用内下载并拉起系统安装器，不跳浏览器。

- 仓库：https://github.com/jerryzwj/video-player （public）
- 包名：`com.jerryzwj.videoplayer`
- 合规：App **不内置任何影视采集源**，出厂为空；源由用户自行添加（单条手填 / JSON 清单导入），使用责任由用户自行承担。

## 目录结构

```
android/                Gradle 工程源码
  app/src/main/java/...  Kotlin 界面、网络、播放器、更新逻辑
  app/src/test/...       JVM 单测
  update/version.json    清单本地副本（与根 version.json 保持同步）
version.json            应用内更新清单（App 实际读取的是仓库根这份）
```

打包成品（APK）**不进源码仓库**，只作为 GitHub Release 资产分发。

## 命名口径（统一）

| 项 | 格式 | 示例 |
|---|---|---|
| Release tag | `tv-v<版本号>` | `tv-v1.0.49` |
| Release 标题 | `简·视频播放器 v<版本号>` | `简·视频播放器 v1.0.49` |
| APK 文件名 | `video-player-androidtv-v<版本号>.apk` | `video-player-androidtv-v1.0.49.apk` |

## version.json 字段

| 字段 | 说明 |
|---|---|
| `versionCode` | 整数，App 拿它比对，比本机大才算有新版本 |
| `versionName` | 显示用，如 `1.0.49` |
| `apkUrl` | 下载地址，GitHub Release 的 asset 直链 |
| `mirrors` | 可选，更多备用地址数组 |
| `size` | APK 字节数，下载后校验 |
| `md5` | 可选，下载后校验 |
| `notes` | 更新说明，直接显示在更新弹窗里 |

## 发新版流程

1. `android/app/build.gradle.kts` 里 `versionCode` +1、`versionName` 改新版号，打包出 APK
2. 建 Release：tag `tv-v<版本号>`，标题 `简·视频播放器 v<版本号>`，把 APK 作为资产传上去
3. 改根 `version.json` 的 `versionCode` / `versionName` / `apkUrl` / `size` / `md5` / `notes`，并同步 `android/update/version.json`
4. 仓库内不再存放打包好的 APK 镜像
