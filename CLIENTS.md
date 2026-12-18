# 简·视频 · 三端总览

同一套采集协议（FFZY / 苹果 CMS）、同一套视觉规范，拆成三个独立工程：**安卓原生端**、**Windows 桌面端**、**Web 在线端**。三端互不依赖，改一端不影响另外两端；采集源都不内置，由使用者自行添加。

| | 安卓（`android/`） | Windows（`desktop/`） | Web（`web/`） |
|---|---|---|---|
| 形态 | 原生 Kotlin，TV + 手机同一包 | Electron 壳 + Express 本地服务 | 纯前端，Cloudflare Pages 托管 |
| 数据落点 | 本机 SharedPreferences | 本地 SQLite 单文件 | 浏览器 localStorage + IndexedDB |
| 离线影视库 | 无，现拉现播 | **有**，采集入库后可离线检索 | 无，但有列表/分类/封面缓存 |
| 下载 | 有，存到自选 SAF 目录，下完当场播 | 有，后端直连落盘、分片续传 | 有，浏览器内下载 |
| 播放 | App 内 ExoPlayer | 前端播放器 + `/proxy` 反代 | 浏览器 hls.js + `/proxy` 反代 |
| 投屏 | **有**，DLNA 直链投到电视（手写 SOAP） | 无 | 无 |
| 操作 | 遥控器 / 触屏 | 鼠标键盘 | 鼠标键盘 / 移动端触屏 |
| 版本 | 1.1.09（code 65） | 1.0.5 | 1.0.0 |

---

## 一、安卓端（`android/`）

原生 Kotlin + 经典 View（不用 Compose，TV 焦点链路更可控），播放器是 androidx.media3 ExoPlayer，m3u8 / mp4 都在 App 内解码，不跳外部播放器。一套包支持两种界面模式：**自动识别 / TV 遥控器 / 手机触屏**，设置里可手动锁定。

<img src="docs/images/android-home.jpg" width="260" alt="安卓首页">

首页是顶栏（换源 / 搜索）+ 分类横条 + 3 列海报网格，滚到倒数第 4 个自动拉下一页。采集源按钮在左上角，当前源名字直接显示在品牌下方。

<img src="docs/images/android-detail.jpg" width="260" alt="安卓详情与播放">

选集页顶部内嵌播放器，下面是片名、共几集、收藏 / 下载 / 分享，再往下是剧集按钮。刚修过的浮层配色：进度条上下那圈的按钮和文字，在浅色主题下也保证是白字压深色蒙版。

电视横屏是另一套分栏布局：左边播放框 + 信息（封面、标题、按钮、年份地区、主演、简介），右边选集网格。播放框高度按「信息区要放得下标题到简介」算出来，最多占左栏 62%；信息区整体可滚动，简介收起 2 行，遥控器聚焦后按 OK 展开全文。

<p>
<img src="docs/images/tv-detail.jpg" width="400" alt="电视横屏详情页">
<img src="docs/images/tv-intro.jpg" width="400" alt="电视上遥控器展开简介">
</p>

主要功能：

- **分类浏览**：分类条横向滑动，无限翻页
- **搜索**：设备有输入法直接调系统输入法；没有输入法（TV 盒子）时页面自带 8 列字母数字键盘，遥控器方向键选字；最近搜索存 8 条
- **换源**：单条手填，或贴一个 JSON 清单链接批量导入（只导当前快照，不做订阅）
- **收藏 / 历史**：整部剧收藏（上限 200）、播放历史（上限 60，同集只留最新），存 `SharedPreferences`，卸载即清
- **DNS 切换**：默认跟随系统，可选阿里 / 腾讯 / 114 / 8.8.8.8 / 1.1.1.1，防域名劫持
- **倍速播放**：0.5× / 0.75× / 1.0× / 1.25× / 1.5× / 2.0× / 3.0×，控制条上一键切，选完记住，换集和下次打开都沿用；长按画面临时 3 倍速，松手回到自己选的档
- **播放缓冲**：设置里三档 —— 标准（4s 起播 · 30s · 32MB）/ 加大（15s 起播 · 60s · 64MB，默认）/ 最大（30s 起播 · 120s · 128MB），缓冲池和单块粒度一起放大，弱网不容易卡
- **下载后直接播**：下载存到自选的 SAF 目录，完成的任务在「下载」页点一下就用本地文件播，不走网络；文件被外部删掉会给提示
- **删记录可带文件**：删下载记录时弹窗问「只删记录（保留本地文件）」还是「记录和本地文件一起删」
- **遥控器操作播放**：电视上控制条常驻，上下键在「暂停 / 进度 / 倍速 / 全屏 / 投屏」之间走，进度条能被选中（描品牌绿框），左右键 10 秒一档快退快进、按住连发 30 秒一档，确定键播放 / 暂停；遥控器上的播放暂停、快进、快退硬键直接作用播放器，投屏中这些命令发给电视；进全屏后焦点落在全屏控制条播放键上，遥控器不会再「按不动」；列表翻页加载下一页后焦点保持
- **应用内更新**：读仓库根 `version.json`，比本机 `versionCode` 大就下载并拉起系统安装器，不跳浏览器

<img src="docs/images/android-speed.jpg" width="260" alt="安卓倍速选择">

倍速弹窗就是控制条那颗 `1.5×` 开的，七档带当前项打点；同一条控制条上还有「全屏」，横竖屏都能用。

<img src="docs/images/android-download.jpg" width="260" alt="安卓下载页直接播放">

下载页完成的行整行可点，绿色「播放」直接用本地文件起播，「删除」会先问一句要不要连文件一起删。

构建（无 gradlew，走本机 Gradle 8.2.1 + JDK 17）：

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
C:\Users\Administrator\.gradle\wrapper\dists\gradle-8.2.1-all\d8pvvlun5bx6sdtwqhf8y9z4b\gradle-8.2.1\bin\gradle.bat assembleRelease
```

发版口径：Release tag `tv-v<版本号>`，APK 名 `video-player-androidtv-v<版本号>.apk`，同步更新根 `version.json` 与 `android/update/version.json`。

---

## 二、Windows 端（`desktop/`）

定位是**本地影视库**，不是简单的播放器壳。Node 22 内置 `node:sqlite`，Express 起一个本地服务，前端页面由同一个服务托管，Electron 只是给它套了个窗口和托盘。

<img src="docs/images/desktop-home.jpg" alt="Windows 首页">

首页顶栏是品牌 + 导航（首页 / 观影记录 / 源管理 / 设置）+ 搜索框，下面是地区 / 年份 / 评分 / 排序筛选，再是 5 列海报墙。所有内容来自本地库，不联网也能翻。

<img src="docs/images/desktop-detail.jpg" alt="Windows 详情与播放">

详情页是左侧播放器 + 右侧选集栏，播放器直连上游优先、失败回退 `/proxy` 反代；下方是片名卡和「下载本集 / 收藏」。

<img src="docs/images/desktop-settings.jpg" alt="Windows 设置">

设置页是本地存储、数据目录（可迁移到别的盘）、下载目录（走 Electron IPC 目录选择器）、收藏 / 历史 / 页面偏好。

主要能力：

- **采集入库**：手动触发，按分类并发拉取，按「近 1 / 3 / 7 / 30 天」增量，遇到过期片提前结束翻页；支持多选分类、分类归并映射
- **本地检索**：SQLite + FTS5（含 trigram），搜索片名和简介
- **播放**：直链优先、代理兜底；视频流不落库
- **下载**：后端直连落盘、分片续传、任务恢复，任务里显示落盘路径
- **局域网**：服务监听 `0.0.0.0:28318`，同网段手机 / 平板用本机 IP 就能看

运行与打包：

```powershell
cd desktop
npm install
npm run dev          # 源码直跑

npm run build; npm start   # 编译到 dist/ 后跑，127.0.0.1:28318
npm run dist         # NSIS 安装包 → dist-installer/简·视频-<版本>-安装版.exe
```

数据目录：安装版在 `%APPDATA%\<应用名>\data`；解压版所在目录可写就随程序目录。当前安装包：`D:\code\已编译\video-player\windows\简·视频-1.0.5-安装版.exe`。

---

## 三、Web 端（`web/`）

Vue 3 + TypeScript + Vite 8，hash 路由，部署在 Cloudflare Pages（`https://video.wenjun.eu.org`）。没有任何账号体系，一切都存在浏览器里。

<img src="docs/images/web-home-dark.jpg" alt="Web 深色首页">

深色是液态玻璃那套：22px 模糊、半透明面板、绿色强调，海报角标只留白字和一点描边阴影，不再压深色底块。

<img src="docs/images/web-home-light.jpg" alt="Web 浅色首页">

浅色是霜白玻璃，顶栏和卡片的层次靠透明度和描边区分，同一份 token 换主题，不是两套样式表。

<img src="docs/images/web-detail.jpg" alt="Web 详情页">

详情页是左播放器 + 右选集，下面一行线路标签和「收藏 / 下载本集」按钮。

<img src="docs/images/web-settings.jpg" alt="Web 设置页">

设置页把双主题卡片放在最上面，下面是本地存储三项：文本记录（localStorage）、浏览缓存（IndexedDB）、封面图（IndexedDB），每一项能单独清。

<img src="docs/images/web-mobile.jpg" width="300" alt="Web 移动端">

窄屏自动落成 3 列网格，导航胶囊换行，顶栏只留图标。

主要能力：

- **双主题**：`jian_vw_theme` 持久化 + 首屏内联防闪脚本 + `theme-color` meta
- **浏览**：分类筛选、分页、无限预取下一页，列表 / 分类走 IndexedDB 缓存并在后台静默刷新
- **下载**：浏览器内分片下载，历史存 `jian_vw_dl_history`，支持单条取消 / 删除、全部取消
- **封面**：海报浏览器直连源站，代理只在需要时兜底
- **隐藏入口**：设置页连点 5 次导入远程源清单

开发与部署：

```powershell
cd web
npm install
npm run dev -- --port 28317
npm run build        # vue-tsc + vite build
npm run deploy       # wrangler pages deploy
```

线上静态资源由 Cloudflare Pages 托管，采集接口走 Pages Functions 的 `/proxy` 转发（`/src/api/client.ts` 里统一拼 `?src=`），避免浏览器直连被 CORS 和防盗链拦。

---

## 怎么选

- **想在电视 / 手机上随手看**：装安卓端，遥控器和触屏都行，不用等采集。
- **片源多、想秒开、想本地存一份**：用 Windows 端，先采集入库，之后检索和翻页都不碰网络。
- **换设备、不想装东西**：开 Web 端，浏览器打开就能用，数据在本地浏览器里。

三端共同的约定：应用名统一「简·」前缀、扁平绿底圆角方块 + 白色描边线性图标、深色 / 浅色两套主题、**不内置任何影视采集源**。