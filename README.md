# 简·视频播放器（video-player）

> 三端（安卓 / Windows / Web）的功能与界面对比见 **[CLIENTS.md](CLIENTS.md)**；三端源码分别在 `android/`、`desktop/`、`web/`。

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

## 采集源格式

App 不内置任何源，出厂为空；源全部由用户自行添加，只保存在本机。添加方式有两种：单条手填、导入 JSON 集合清单。

### 单条源（手填）

| 字段 | 必填 | 说明 |
|---|---|---|
| `name` | 否 | 源名称；留空时默认取接口域名 |
| `url` | 是 | 采集接口地址（FFZY / 苹果 CMS 协议），形如 `https://xxx.com/api.php/provide/vod`；缺 `http://` / `https://` 前缀时自动补 `https://` |

### 集合清单（JSON 链接导入）

粘贴一个可公开访问的 JSON 链接（如 GitHub raw），App 拉取后批量导入，**只导当前快照**，不保存订阅地址、不做后续订阅更新。

顶层为 JSON 对象，`sources` 为数组，每条元素含 `name` / `url` 两个字段：

```json
{
  "sources": [
    { "name": "示例源 A", "url": "https://example.com/api.php/provide/vod" },
    { "name": "示例源 B", "url": "https://demo.tv/api.php/provide/vod" }
  ]
}
```

解析与校验规则：

- `url` 必填，且必须是 `https://` 开头；`http://` 地址不收
- 按 `url` 去重，重复地址只保留第一条
- `name` 留空时用 `url` 顶替
- 清单里解析不出可用源时，导入失败并提示格式不对

### 源站需支持的接口约定

源站需遵循 FFZY / 苹果 CMS 协议，App 按下面的方式取数（工程细节见 `android/README.md`）：

- 列表：`{源地址}?ac=detail&pg=1`（带封面 `vod_pic` 与播放地址 `vod_play_url`）
- 分类：`{源地址}?ac=list&pg=1`（取 `class` 分类表）
- 详情：`{源地址}?ac=detail&ids=<vod_id>`
- 线路用 `$$$` 分隔，线路内用 `#` 分集，集内为 `名称$链接`
- 可播链接优先 `.m3u8`，其次 `.mp4`，兜底 `.ts / .flv / .mkv / .mov / .mpd / .m4s`；不把任意 http 链接当可播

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
