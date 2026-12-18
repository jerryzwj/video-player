# 简·视频播放器（安卓 TV 版）

第四个版本，跟在线版 / Windows 本地版 / 安卓手机版**完全隔离**，独立工程、独立包名，改这一版不会影响那三版。

TV 版的定位很简单：**只做采集和播放，不做下载和合并**。遥控器按到某一集，就在 App 内直接播，不跳浏览器、不跳别的播放器。

- 应用名：简·视频播放器
- 包名：`com.jerryzwj.videoplayer`（手机版是 `...videocollector`，两个可以同机共存）
- 版本：1.0.49（versionCode 50）
- minSdk 26 / targetSdk 34 / compileSdk 34
- 语言：Kotlin + 经典 View + RecyclerView（不用 Compose，TV 焦点控制更确定）
- 播放器：androidx.media3 ExoPlayer 1.4.1（m3u8 / mp4 都在 App 内解码）
- 网络：OkHttp 4.12（首页 `DNS` 按钮可切换自定义 DNS），JSON 用系统自带 `org.json`

## 与另外三版的差别

| | 在线版 | Windows 本地版 | 安卓手机版 | 安卓 TV 版 |
|---|---|---|---|---|
| 页面 | Web（Cloudflare Pages） | Web + 本地 Node 服务 | WebView + 本机小服务 | 原生界面 |
| 下载 / 合并 | 无 | 有（本机 node） | 有（本机服务） | **无** |
| 播放 | 浏览器播放页 / 直链 | 复制直链到外部播放器 | 跳浏览器 | **App 内 ExoPlayer** |
| 操作方式 | 鼠标键盘 | 鼠标键盘 | 触屏 | **遥控器方向键 + 确定键** |
| 采集源 | 浏览器 localStorage | `data/sources.json` | `filesDir/sources.json` | 不内置任何源，全部由用户自行添加（单条手填 / JSON 清单导入） |

三个板块的视觉规范（「简·」命名、扁平绿底圆角方块图标 `#34C759`、深色底、绿框焦点）与另外三版一致。

## 遥控器怎么操作

- **上下键**：顶栏「换源 / 搜索 / 设置」→ 第二行「收藏 / 历史 / 分类」→ 剧集网格，走法在代码里用 `nextFocusUpId` / `nextFocusDownId` 写死，不会乱跳
- **左右键**：同一行里横向移动；分类条和剧集网格都是横向换位
- **搜索**：进搜索页。设备有输入法时直接聚焦输入框，遥控器操作系统输入法；设备没有输入法时，
  页面自己铺一套 8 列的字母 / 数字键盘（方向键选、确定输入，另有 ⌫ / 清空 / 搜索三个功能键）。
- 搜索页下面还有「最近搜索」，遥控器选一条就能直接重搜（本机存最近 8 条）。
- **确定键**：打开采集源列表 / 进选集 / 开始播放
- **返回键**：从播放页回选集页，从选集页回浏览页，从搜索页回浏览页
- 剧集网格滚到倒数第 4 个位置就自动请求下一页，一直按右键 / 下键可以不断出内容；**翻页后焦点留在新加载的那一页**，不会被打回上一页顶部
- **播放页控制条在电视上常驻**（内嵌播放框和同页全屏都一样）。自动隐藏会把焦点一起带走，遥控器之后就整屏按不动，所以电视模式不自动收
- **进度条能被选中**：焦点走到「暂停 / 进度 / 倍速 / 全屏」那一行，落在进度条上时描一圈品牌绿框，此时左右键 **10 秒一档**快退快进，按住连发变成 **30 秒一档**，确定键播放 / 暂停；上下键回到别的按钮
- 遥控器上的**播放暂停 / 快进 / 快退**硬按键不管焦点在哪都直接作用于播放器；投屏中这几条命令发给电视
- **进全屏后焦点直接落在全屏控制条的播放键上**（等覆盖层测量完才要焦点，不会失败），退出全屏把焦点还给内嵌框的「全屏」按钮
- 全屏时按**返回键**先退出全屏，不直接离开选集页
- **暂停时**左上角浮出「剧名 · 集名」，继续播放自动淡出；只有真的播起来过才会出现，
  刚进来缓冲不会闪一下
- 播放页按**菜单键**在「铺满」和「完整画面」之间切（默认铺满，不留黑边）
- 选集页顶部的 `☆ 收藏` 用左右键选中后按确定键切换
- 电视上这些按钮都允许在**触摸模式**下拿焦点 —— 盒子接了鼠标、或者调试时点过屏，焦点链路也不会失灵

<img src="../docs/images/tv-seek.jpg" width="440" alt="遥控器选中进度条快进 10 秒，剧名下面给出目标时间">

进度条被选中时框中描品牌绿，左右键各跳 10 秒，跳完在剧名下面回一句「快进 → 02:24」，1.8 秒后自动换回原来的提示。

## 播放历史与收藏（只存本机）

都存在 `SharedPreferences`（`vc_tv_shelf`），没有远程同步，卸载即清空。

- **播放历史**：开播那一刻就写入，记剧名、集名、播放地址、所属采集源、vod_id、封面和时间。
  最多留最近 60 条，同一部剧的同一集重复播放只保留最新一条（置顶）。
  历史里点一条**直接续播**保存的直链，不再请求接口；直链过期时播放页会提示回选集页重新解析。
- **收藏**：在选集页右上角按 `☆ 收藏` / `★ 已收藏` 切换，收藏的是整部剧（vod_id + 名称 + 封面 + 源）。
  收藏最多 200 部，主页左上角「收藏」按钮进列表，点一部进选集页重新解析线路（所以不会有失效问题）。
- 两个列表顶部都有「清空」，会二次确认。

## 设置（顶部右边「设置」按钮）

| 项 | 作用 |
|---|---|
| 界面模式（当前：自动识别） | 一键切 自动 / TV 遥控器 / 手机触屏，选完立刻重建界面，见下节 |
| 外观主题（当前：浅色） | 浅色 / 深色 / 跟随系统，两套配色共用一份样式表 |
| 播放缓冲（当前：加大） | 标准 / 加大 / 最大三档，缓冲时长和缓冲内存一起变，见下节 |
| 采集源（当前：N 个源） | 进采集源页增删改、批量导入 |
| 下载保存目录 | 系统文件选择器选一个目录，文件写在那里，不需要存储权限 |
| 检查更新（当前 x.y.z） | 手动查一次更新，发现新版本就进站内下载 |
| 项目主页 | 跳浏览器打开仓库 |
| 当前版本 x.y.z（code） | 本机版本号，连点五次可导入远程源清单 |

## 倍速、缓冲与本地播放

**倍速**：控制条上的 `1.0×` 按钮点开七档 —— 0.5× / 0.75× / 1.0× / 1.25× / 1.5× / 2.0× / 3.0×。
选完立刻生效并写进本机偏好（`vc_tv` 的 `play_speed`），换集、退出再进来都沿用。
全屏控制条上也有同一个按钮。手机上长按画面是临时 3 倍速，松手回到用户自己选的档，不再固定回 1 倍。

![倍速选择](../docs/images/android-speed.jpg)

**缓冲**：设置里三档，写进 `buffer_mode`，下次打开播放器生效。

| 档位 | 起播缓冲 | 缓冲上限 | 缓冲内存池 | 单块粒度 |
|---|---|---|---|---|
| 标准 | 4s | 30s | 32MB | 128KB |
| 加大（默认） | 15s | 60s | 64MB | 256KB |
| 最大 | 30s | 120s | 128MB | 512KB |

缓冲池和单块内存一起放大是为了弱网少卡顿；内存紧的老盒子可以退到「标准」。

![播放缓冲档位](../docs/images/android-buffer.jpg)

**下载后直接播放**：下载落到用户选的 SAF 目录（`content://` 文档 URI）。
「下载」页里完成的行整行可点，右侧按钮是「播放 / 删除」，点播放直接用本地文件播，不走网络 ——
播放器统一走 `Playback.build()`，数据源是 `DefaultDataSource` 包一层：http(s) 用 OkHttp（DNS 设置照旧生效），
`content://` 交给 ContentResolver。文件被系统或别的 App 删了会提示，不会白屏。

**删记录问一句**：点「删除」弹窗选「只删记录（保留本地文件）」或「记录和本地文件一起删」；
没下完的任务仍然是「取消」，取消会顺手删掉写了一半的文件。

![下载页直接播放与删除确认](../docs/images/android-download.jpg)

![删记录时问一句](../docs/images/android-delete.jpg)

### 采集源：全部由用户自行添加

App **不内置任何影视采集源**，出厂为空。在采集源页点「添加」：

- **单个源**：手填名称（可空，默认取域名）和接口地址；
- **集合清单**：粘贴 GitHub JSON 链接（`{"sources":[{"name","url"}]}`），后台拉取解析后批量导入，只导当前快照、不记订阅地址。

已添加的源可点选切换，右侧「修改」改名称/地址，「删除」移除；「测速」探测连通与取分类能力。所有源只保存在本机。

## 应用内更新（站内下载，不跳浏览器）

更新清单与源码都在公共仓库：**https://github.com/jerryzwj/video-player**；打包 APK 只作为 Release 资产分发，不进仓库目录。

### 什么时候查

| 时机 | 行为 |
|---|---|
| App 起来 1.5 秒后 | 自动查一次（不打扰首屏加载，也不弹「已是最新」） |
| 设置 → 检查更新 | 手动查，会明确提示「已是最新版本」 |

拿到的 `versionCode` 比本机大才提示，相等或更小一律安静。所以自己装的就是最新版时不会弹窗，
要看到弹窗得等下一次发版。

### 清单读哪个地址

`Update.LIST_URLS` 按顺序试，每个地址只给 8 秒（清单才一两百字节，一条不通就赶紧换下一条）：

```
1. https://ghfast.top/https://raw.githubusercontent.com/jerryzwj/video-player/main/version.json
2. https://gh-proxy.com/https://raw.githubusercontent.com/jerryzwj/video-player/main/version.json
3. https://ghproxy.net/https://raw.githubusercontent.com/jerryzwj/video-player/main/version.json
4. https://github.com/jerryzwj/video-player/releases/latest/download/version.json
5. https://cdn.jsdelivr.net/gh/jerryzwj/video-player@main/version.json
6. https://raw.githubusercontent.com/jerryzwj/video-player/main/version.json
7. https://raw.gitmirror.com/jerryzwj/video-player/main/version.json
```

各条的实测表现（这台机器上真的挨个试过）：

| 地址 | 结果 |
|---|---|
| ghfast.top / gh-proxy.com / ghproxy.net | 实时，返回最新版本，国内基本可达 → 排前面 |
| `releases/latest/download/version.json` | 实时且不吃 CDN 缓存，但 github.com 有时整条连不上（超时），靠 8 秒短超时快速跳过 |
| jsDelivr `@main` | 快，但缓存可能停在很早的版本（实测见过发完 1.0.7 还返回 1.0.1），只当补充 |
| raw 直连 | 本机常读超时 |
| raw.gitmirror.com | 本机曾 DNS 解析失败 |

`Update.check(curCode)` 的定论规则：

- 某条清单版本号 **> 本机** → 立刻返回（有新版）
- 某条清单版本号 **== 本机** → 立刻返回（这条是新鲜的，已经最新，不用再等后面会超时的地址）
- 某条 **< 本机** → 判定为缓存没刷新，继续往后找
- 全部失败 → 抛异常；全部都是旧值 → 返回其中最大的一份（`checkUpdate` 见到 `<= 当前` 就提示「已是最新版本 当前版本号」，不会被旧清单带偏）

发版时清单写到仓库根 `version.json`（给 jsDelivr / raw / 镜像读），并同步一份到
Release 的 `version.json` 资产（给 latest 直链读）；仓库目录内不再存放打包好的 APK。

字段：

| 字段 | 说明 |
|---|---|
| `versionCode` | 整数比对，比本机大才算有新版本 |
| `versionName` | 弹窗标题用 |
| `apkUrl` | 下载地址（GitHub Release 的 asset 直链） |
| `mirrors` | 可选，更多备用数组 |
| `size` | APK 字节数，下载完校验 |
| `md5` | 下载完校验，不匹配就当失败换下一个地址 |
| `notes` | 更新说明，直接拼进弹窗 |

解析用 `org.json`，`optString()` 会把 JSON `null` 读成字符串 `"null"`，所以 `Update.txt()` 统一收敛成空串。

### 下载与安装

1. 弹窗「发现新版本」（版本号 + 体积 + 说明），确定就开下
2. 进度弹窗（百分比 + 进度条 + 取消），`Http.download()` 流式写 `cacheDir/update/app-new.apk`，
   边下边回调，**同样享受 DNS 自动切换**
3. 下完校验 `size` / `md5`，不匹配自动换下一个镜像重下
4. 没开「安装未知来源应用」时，先跳 `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` 让用户放行，不放行就不硬装
5. 放行了走 FileProvider（`content://com.jerryzwj.videoplayer.fileprovider/update/...`）
   发 `ACTION_VIEW` 拉起系统安装器，**全程不出 App、不跳浏览器**

相关文件：

- `Update.kt` 清单地址 + 解析
- `Updater.kt` 下载 / 校验 / 判断安装权限 / 拉起安装器
- `res/xml/file_paths.xml` 只暴露 `cache/update/` 一个目录
- Manifest 里 `REQUEST_INSTALL_PACKAGES` + FileProvider

### 发新版本怎么做

1. `app/build.gradle.kts` 里 `versionCode` +1、`versionName` 改号，打包出 APK（产物名自动跟着版本号）
2. 仓库建 Release：tag `tv-v<版本号>`，标题 `简·视频播放器 v<版本号>`，把 APK 作为资产传上去
3. 改仓库根 `version.json`（`versionCode` / `apkUrl` / `size` / `md5` / `notes`）

仓库内 `update/version.json`、`update/README.md` 是这两份文件的本地副本，改完记得两边同步；仓库目录内不再存放打包好的 APK。

## 界面模式（自动 / TV / 手机）

同一个包装在电视和手机上都能用，设置 → 第一项「界面模式」一键切，选完立刻重建界面，不用退出重进。
选择存在 `SharedPreferences`（key `ui_mode`），下次打开沿用。

| 档位 | 判定 | 表现 |
|---|---|---|
| 自动识别（默认） | 有触屏且系统不是 Leanback（电视框架）→ 手机；否则 TV | 装机后不用手调就是对的 |
| TV 遥控器模式 | 强制 | 隐藏系统栏、全屏沉浸、列数按大屏分档 |
| 手机触屏模式 | 强制 | 保留状态栏和导航栏、外层留白 32dp→16dp、网格列数减少、允许左右翻转 |

两种模式共用同一套布局，只在三处（系统栏行为、留白、列数）分档，代码里由 `UiMode.isPhoneNow(ctx)` 判定。
手机模式的下限是"能装能用、手指点得中"，不是重做一套手机 UI —— 真要手机形态请用独立的手机版 App。

**两个模式都保持横屏**：列表是网格排版，竖屏（360dp 宽）会把顶栏的标题、源名、换源、搜索、设置挤成一团，
所以手机模式只是额外允许左右翻转（`SCREEN_ORIENTATION_SENSOR_LANDSCAPE`）。要看竖屏得走另一套布局。

详情页内嵌播放器即主播放器；点全屏在**同页覆盖层**放大——复用同一个 ExoPlayer，只把 PlayerView 从内嵌框解绑绑到覆盖层，缓冲 / 进度 / 播放状态全部保留，不重新拉流；覆盖层强制沉浸（`applyImmersive(force = true)`）。

## 电视横屏的详情页布局

详情页分两栏：左边播放器 + 信息，右边选集网格。电视屏幕宽但矮（1080p 电视只有约 1080dp 高，
横过来的手机更矮），固定高度写死会两头挤，所以播放框尺寸是算出来的：

- 先量「信息区要放下封面、标题、共几集、按钮、年份地区、主演、简介（收起 2 行）」需要多少高度；
- 剩下的高度给播放框，最多占左栏 62%，最少 150dp，宽度始终铺满左栏；
- 只压高度不压宽度：控制条（播放 / 进度 / 倍速 / 全屏）是按整栏宽度排的，框一收窄「全屏」就被裁掉；
  由 `PlayerView` 的 `fit` 自己居中留黑边，16:9 电视上几乎没有黑边，20:9 的手机横屏才会出现左右黑边。

信息区整块放在 `ScrollView`（`svInfo`）里，底部有渐隐提示还能往下滚；简介默认 2 行，遥控器聚焦时描一圈绿边，
按 OK 展开全文、再按 OK 收起，展开后只滚「刚好看到简介末尾」的距离，标题不会被顶出屏幕。

<p>
<img src="../docs/images/tv-detail.jpg" width="420" alt="电视横屏详情页：播放框 + 信息 + 选集">
<img src="../docs/images/tv-intro.jpg" width="420" alt="遥控器聚焦简介并按 OK 展开全文">
</p>

## 投屏到电视（DLNA）

播放器右上角常驻一颗「投屏」按钮（内嵌框和全屏覆盖层各一颗，共用同一份会话），把当前这一集的**直链**
交给电视，让电视自己去拉流——视频一个字节都不走手机，所以手机和电视必须在同一个局域网，且电视能直接
访问这个直链。协议手写在 `Dlna.kt`，没有引第三方 UPnP 库：

1. **发现**：每个非回环 IPv4 网卡各开一个 socket，向 `239.255.255.250:1900` 发 SSDP `M-SEARCH`
   （`ST: urn:schemas-upnp-org:device:MediaRenderer:1`），同一网卡发两次防丢包，2.6 秒收包窗口；
2. **描述**：读设备 `desc.xml`，取 `friendlyName` 和 AVTransport 服务的 `controlURL`；
3. **控制**：对 `controlURL` POST SOAP——`SetAVTransportURI`（带 DIDL-Lite 元数据，按后缀猜 mime：m3u8 →
   `application/vnd.apple.mpegurl`、ts → `video/mp2t`、mkv → `video/x-matroska`、其余 mp4）+ `Play`。

搜不到设备时给「手动输入 IP」兜底：先单播 M-SEARCH 到这台机器，收不到就直接按 `IP:端口` 试读
`/desc.xml`、`/description.xml`、`/rootDesc.xml`、`/`（不写端口试 80 / 49152 / 8080）。路由器开了 AP 隔离、
或电视自己屏蔽了组播，都只能走这条路。

投屏期间两套控制条（内嵌 / 全屏）都改成显示**电视那边**的时间和播放状态：每 900ms 发一次
`GetTransportInfo` + `GetPositionInfo`（上一次没回来就跳过这轮，过期回包直接丢弃）。点播放/暂停、拖进度
发的都是电视的命令；换集则把新地址重新 `SetAVTransportURI` 推过去，本机播放器不动；存进度也以电视的
位置为准。点「切回本机」会发 `Stop`，并把电视那边的进度接回本机继续播；直接退出详情页则静默 `Stop`，
不留电视在后台独自播放。

<img src="../docs/images/cast-detail.jpg" width="380" alt="投屏中：右上角变「切回本机」，进度显示电视那边的时间">

**限制**：投的是在线直链，本地下载好的文件（`content://`）投不了；部分电视不吃 m3u8、或者要 Referer/UA
才能拉流，这两种情况会失败并给出提示。真机电视兼容性只在虚拟渲染器上验过协议格式。

## 全屏与列数


沉浸式全屏（`Immersive.kt`）：`WindowCompat.setDecorFitsSystemWindows(false)` 关掉按系统栏留白，
再 `hide(systemBars())` 收掉状态栏和导航栏，并把 `layoutInDisplayCutoutMode` 设成 `shortEdges`
——手机横屏时左右那两条黑边就是刘海区没被内容占用，只写 `windowFullscreen` 是铺不过去的。

网格列数按屏幕宽度分档，卡片宽度 `match_parent` 由 GridLayoutManager 均分：

| 屏宽（dp） | TV 模式：剧集卡 / 集数按钮 | 手机模式：剧集卡 / 集数按钮 |
|---|---|---|
| ≥ 1200（4K 电视） | 6 / 8 | — |
| ≥ 900 | 5 / 7 | 4 / 6 |
| ≥ 880（1080p 电视） | 5 / 6 | 4 / 6 |
| ≥ 620（普通手机横屏） | 4 / 5 | 3 / 5 |
| < 620 | 3 / 4 | 2 / 4 |

播放默认 `RESIZE_MODE_ZOOM`：等比放大到铺满屏幕，不留 letterbox 黑边；代价是画面四周会被轻微裁掉，
要看完整画面就按菜单键切 `RESIZE_MODE_FIT`。

## 目录结构

```
app/src/main/java/com/jerryzwj/videoplayer/
  Net.kt            兼容层：保留 UA 与 text/bytes 签名，实际走 Http
  Api.kt            采集接口：源列表 / ac=detail 列表 / 分类表 / 播放地址解析
  Http.kt           网络层：OkHttp + 自定义 DNS（自己发 UDP 查询绕开劫持）
                    另外负责 DNS 劫持预检、失败后自动换 DNS、APK 流式下载
  Update.kt         更新清单：三个镜像地址 + JSON 解析
  Updater.kt        站内下载 / 校验 / 拉起系统安装器
  TvApp.kt          Application：把自动换 DNS 的结果写回本机
  Immersive.kt      全屏沉浸：收系统栏 + 铺满刘海区
  Shelf.kt          播放历史 / 收藏的本机存储（SharedPreferences）
  AppInfo.kt        取本机版本号（设置页显示「当前版本」）
  DetailCache.kt    列表页解析好的播放列表，内存里传给选集页
  TvStore.kt        采集源 / 当前源 / DNS 选择持久化（SharedPreferences）
  ImageCache.kt     封面异步加载（ac=detail 会带 vod_pic）
  Adapters.kt       分类条 / 剧集网格 / 集数按钮三个 Adapter
  MainActivity.kt   浏览页：源、搜索、分类、剧集网格、翻页、设置入口
  EpisodesActivity.kt 选集/详情合一页：解析播放列表、多线路切换、集数网格、收藏、内嵌播放器与同页全屏覆盖层
  SearchActivity.kt 搜索页：输入法 / 内置字母键盘 / 最近搜索
  ShelfActivity.kt  播放历史 / 我的收藏 列表
  PlayerActivity.kt 历史直链兜底播放页：ExoPlayer + PlayerView（无详情线路时单集直链直开）
app/src/test/java/com/jerryzwj/videoplayer/
  ApiParseTest.kt   播放地址解析的 JVM 单测（7 个用例）
  HttpDnsTest.kt    DNS 报文 / 模式轮换 / 劫持判定（12 个用例）
  UpdateParseTest.kt 更新清单解析（6 个用例）
```

## 采集源格式

App 不内置任何源，出厂为空；源全部由用户自行添加，只保存在本机。添加方式有两种：单条手填、导入 JSON 集合清单。

### 单条源（手填）

| 字段 | 必填 | 说明 |
|---|---|---|
| `name` | 否 | 源名称；留空时默认取接口域名 |
| `url` | 是 | 采集接口地址（FFZY / 苹果 CMS 协议），形如 `https://xxx.com/api.php/provide/vod`；缺 `http://` / `https://` 前缀时自动补 `https://` |

### 集合清单（JSON 链接导入）

粘贴一个可公开访问的 JSON 链接（如 GitHub raw），App 拉取后批量导入，**只导当前快照**，不保存订阅地址、不做后续订阅更新。

顶层为 JSON 对象，`sources` 为数组，每条元素含 `name` / `url`：

```json
{
  "sources": [
    { "name": "示例源 A", "url": "https://example.com/api.php/provide/vod" },
    { "name": "示例源 B", "url": "https://demo.tv/api.php/provide/vod" }
  ]
}
```

解析与校验规则（`Api.kt` 的 `parseSources`）：

- `url` 必填，且必须是 `https://` 开头；`http://` 地址跳过不收
- 按 `url` 去重，重复地址只保留第一条
- `name` 留空时用 `url` 顶替
- 顶层取不到 `sources` 数组、或清单解析不出可用源时，导入失败并提示格式不对

### 源站接口约定（FFZY / 苹果 CMS）

### 列表（走 ac=detail，不走 ac=list）

```
{源地址}?ac=detail&pg=1            # 全部
{源地址}?ac=detail&pg=1&t=31       # 按子分类
{源地址}?ac=detail&pg=1&wd=关键词   # 搜索
```

为什么不用 `ac=list`：`ac=list` 返回的 `list` 里 **`vod_pic` 恒为 JSON null**，卡片因此没有封面。
`ac=detail` 支持 `pg` 分页，一次返回 20 条，**带 `vod_pic` 也带 `vod_play_url`**，所以：

- 封面能直接显示（实测封面站无防盗链，带 UA 就能取，返回 200 / 约 23KB）
- 播放地址在列表页就解析好了，放进 `DetailCache`（内存），点进选集页不用再请求一次接口
- `pagecount` / `total` 与 `ac=list` 一致（FFZY 实测 4956 页 / 99111 条）

分类表是例外：**`ac=detail` 的响应里没有 `class`**，所以每个源第一次进来时另外用 `ac=list&pg=1` 取一次 `class`。

另一个坑：`org.json` 的 `optString()` 会把 JSON `null` 读成字符串 `"null"`，直接拼进图片地址就是一个必失败的请求。`Api.kt` 里统一用 `str()` 收敛成空串。

### 分类只有子类有效

苹果 CMS 的分类是两级，`class` 里带 `type_id` + `type_pid`：`type_pid=0` 是父类（电影片 / 连续剧 / 综艺片 / 动漫片），其余是子类。实测：

```
?ac=list&pg=1&t=1    （电影片）  → 0 条
?ac=list&pg=1&t=2    （连续剧）  → 0 条
?ac=list&pg=1&t=6    （动作片）  → 20 条，total 4591
?ac=list&pg=1&t=31   （欧美动漫）→ 20 条，total 1471
```

父类在这个源上查不到数据，所以分类条**只显示子类**（`type_pid` 非 0 的那些），父类不出现；像「动作片 / 国产剧 / 欧美动漫」这样直接就是有内容的分类。

`t=6,7,8` 这种多值写法也不支持（只认第一个），所以没有做父类合并。

分类表会顺手缓存在本地（`TvStore.catsCache(url)`，存的是 `class` 那段原始 JSON，按源 URL 区分）。
取分类失败时会重试一次，还失败就用缓存顶上；连缓存都没有就只渲染「全部」，
**分类条不会整条消失**（之前失败直接 `return`，横条是空的，看着就像没分类）。

### 详情

```
{源地址}?ac=detail&ids=100386
```

`vod_play_from` 用 `$$$` 分线路，`vod_play_url` 同样 `$$$` 分线路，线路内 `#` 分集，集内 `名称$链接`。真实样本：

```
feifan$$$ffm3u8
HD中字$https://super.ffzy-online6.com/share/3c5fee37...$$$HD中字$https://super.ffzy-online6.com/20261114/45609_3c5fee37/index.m3u8
```

第一条线路给的是网页分享页（**播不了**），第二条才是 m3u8。所以：

- `playableOf()` 优先取 `.m3u8`，其次 `.mp4`，兜底只认明确媒体扩展名（`.ts/.flv/.mkv/.mov/.mpd/.m4s`），**不把任意 http 链接当可播**
- `detail()` 返回前把「一集都播不了」的线路直接过滤掉，选集页不会出现点了没反应的线路

跨域限制不存在（原生直接请求接口），所以没有 `/api/proxy` 那套东西。

## 编译

工程路径里**不要有中文**（AGP 会报错）。本机开发时的做法是复制到英文目录再编：

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
.\build.ps1                       # 同步到 D:\code\video-player\android 并 assembleRelease
```

`build.ps1` 里的 JDK / SDK / Gradle 路径按自己机器改。产物名跟着 `build.gradle.kts` 里的 `versionName` 走：

```
dist\video-player-androidtv-v1.0.1.apk
```

或者直接用 Android Studio 打开本目录构建。release 用的是本机 debug keystore 签名（跟另外几版一样，自用安装包，不上架）。

单测：

```powershell
gradle :app:testReleaseUnitTest       # 25 个用例：解析 7 + DNS 12 + 更新清单 6
```

注意 JVM 单测里 `org.json` 是 stub，会抛 `not mocked`，所以 `build.gradle.kts` 里加了
`testImplementation("org.json:json:20240303")`。

## DNS 设置（防域名劫持）

在「设置」里点 `DNS 防域名劫持（当前：…）` 这一项，可选：

| 选项 | 服务器 |
|---|---|
| 系统默认 | 跟系统走（可能被运营商劫持） |
| 阿里 | 223.5.5.5 |
| 腾讯 | 119.29.29.29 |
| 114 | 114.114.114.114 |

选了之后 App 自己向该服务器发 UDP DNS 查询（`IpDns`，见 `Http.kt`），拿回真实 A 记录，
再交给 OkHttp 建连接；TLS 仍然用域名做 SNI，证书校验不受影响。查询失败会自动回退系统解析，
不会因为 DNS 挂了完全上不了网。

播放链路也走同一个 OkHttp 客户端（`OkHttpDataSource`），所以 DNS 对采集接口和视频直链同时生效。
切换后会自动重新加载当前源。

实测（本机）：系统解析 `cj.ffzyapi.com` → `180.109.0.221`（移动节点，443 不通）；
走 `223.5.5.5` → `23.225.145.238 / .147.245 / .147.246 / .148.118 / .148.117`（真实 CDN，可用）。

### 换 DNS：默认跟随系统，失败靠重试，切换交给用户

早期版本做过「请求失败就自动换 DNS，一路系统 → 阿里 → 腾讯 → 114」，实测在真机上判错得很厉害：
系统 DNS 明明能用，只要偶发一次超时或连接被掐，就会被一路换到最后一档，而那档恰好不通，
于是后面所有请求都从一个坏 DNS 开始。自动判断的输入（一次请求的失败）根本不足以确定是 DNS 的问题。

现在的策略：

- **默认系统 DNS**，不主动换，也不做任何自动判断、不在网络变化时自动复位
- **失败就是重试**：同一请求最多 5 次，间隔 600ms / 1.2s / 2.0s / 3.0s；
  只有「解析失败 / 连不上 / 超时 / 5xx」才重试，HTTP 4xx 直接失败（重试也是同样结果）
- **首页加载还多一层兜底**：整轮拉取失败先重试 4 次（停 1.2s / 2.4s / 3.6s / 4.8s），
  还不出来就弹「没加载出来」对话框让你手动点重试。**不会自动换源**，换源只能自己点右上角「换源」
- **换 DNS 由用户决定**：设置 →「DNS 手动切换」里可选 系统默认 / 阿里 223.5.5.5 /
  腾讯 119.29.29.29 / 114.114.114.114，选完记住，重启沿用
- **只提示、不擅自动手**：首页首次加载时用系统 DNS 解析一次源站域名，
  若解析结果为空或全是回环 / 私网地址（`127.` `10.` `192.168.` `169.254.` `172.16-31.` `0.`），
  在底部提示「系统 DNS 可能被劫持，可在 设置 → DNS 手动换一个」，不改任何设置

播放页同理：`onPlayerError` 命中网络类错误时，同一条直链重试 5 次（间隔 0.7s / 1.4s / 2.1s / 2.8s / 3.5s），
真的播起来后重试额度复位；5 次都失败才报错，并在错误文案里写明当前 DNS、提示可去设置手动换。

### 加载失败会弹重试

首页只要没拿到数据（不管是连不上、源站 5xx 还是解析失败），底部提示之外还会弹一个
「没加载出来」对话框：显示具体错误、一个「重试」按钮（遥控器 OK 直接触发重新拉取）和一个「取消」。
只保留一个弹窗实例，不会因为连续失败叠一堆。


## 源连不上怎么办

**App 不会自动换源、也不会自动换 DNS**，两者都只有你手动操作才会变：

- 换源：点右上角「换源」，自己从列表里挑一个
- 换 DNS：设置 → DNS 手动切换，自己挑一档

当前源连不上时，App 只做两件事：同一源按退避重试（首页 4 次），还不行就弹「没加载出来」让你手动点重试。
不会有任何"自己跳到下一个源"或"自己切到别的 DNS"的行为。

常见的连不上有两种，都不是 App 的问题：

- **域名被运营商解析到不通的节点**。例如 `cj.ffzyapi.com` 在移动网络下会被解析到移动的某个节点，443 不通；换成 `223.5.5.5` 或 `119.29.29.29` 这类公共 DNS 后恢复正常。可以在手机 / 路由器上改 DNS 试。
- **源站自己挂了或被墙**。远程列表里实测 42 个源长期只有一部分可用，所以「换源」是正常操作，不必当成故障。

## 已知限制

- **不含下载与合并**。要下载/合并请用 Windows 本地版或安卓手机版，配合 [M3U8DL](https://github.com/jerryzwj/M3U8DL) 使用。
- 浏览器类源里有的条目 `vod_pic` 仍为空，那种卡片会收起图片位显示成纯文字卡。
- 搜索：设备没有输入法时用页内字母键盘，**只能搜英文片名和数字**。实测接口只认中文关键词
  （`wd=年轻` → 31 条），拼音和首字母都不认（`wd=nianqing`、`wd=nq` 都是 0 条），`wd=love` → 21 条。
  所以中文片名还是得靠设备自带输入法（手机、多数电视盒子都有）。- 部分源的播放直链有时效，隔一段时间会失效，重进选集页重新解析即可。
- 播放记录只看「播过什么」，**不记进度**：从历史点进去是从第 0 秒重新开始，不会接着上次的时间点播；也没有数字键跳集。
- TV 桌面 banner 是 `tv_banner.xml`（layer-list，绿底 + 居中图标）而不是标准 320×180 png，不同电视的 Launcher 显示效果可能有差异。
