# 简·影视库（本地端）

本地部署的影视库后端：把采集源的分类、影片、选集拉取后存入本地 SQLite 单文件，所有浏览与搜索都基于本地库，可手动触发采集增量更新。

- 运行时：Node 22+（使用内置 `node:sqlite`，无需单独安装数据库服务）
- 语言：TypeScript + Express
- 数据库：`data/library.sqlite` 单文件，位于程序安装目录下的 `data/` 子目录，随目录备份即可

## 目录

```
desktop/
  src/
    config.ts      端口、数据库路径、分页与默认翻页数
    db.ts          建表、FTS5 全文索引、连接实例
    parse.ts       采集协议解析纯函数（FFZY / 苹果 CMS）
    collector.ts   采集器：拉分类/列表，限页，增量入库，错误隔离
    repo.ts        数据读写：源/分类/影片/线路/选集，列表与搜索
    http.ts        API 路由 + 媒体反代
    index.ts       服务入口，托管 public/ 静态前端
  public/
    index.html     前端入口（原生 JS + hash 路由，无构建链）
    style.css      主题样式
    app.js         浏览 / 搜索 / 详情选集 / 观影记录 / 源管理采集
  data/            SQLite 数据文件（不入库）
```

## 启动与构建

```bash
npm install

# 开发
npm run dev

# 编译到 dist/ 后运行
npm run build
npm start
```

启动后浏览器访问 `http://127.0.0.1:28318/`，前端页面与本地后端同源：首页分类浏览、关键词搜索、详情播放与选集、收藏与播放历史、源管理与手动采集。

## Windows 安装版打包（Electron + NSIS）

```bash
npm install

# 组装运行时（dist 编译产物 + public 前端 + 生产依赖 → runtime/）
npm run prep

# 打目录版（免安装解压目录，校验用）
npm run dir

# 打 NSIS 安装版（产出 dist-installer/简·视频-<version>-安装版.exe）
npm run dist
```

- 内置 Express 本地服务监听 `0.0.0.0:28318`，同局域网设备可用本机 IP + 端口访问。
- 数据目录：安装版落 `%APPDATA%\<应用名>\data`；解压版若所在目录可写则随程序目录 `data/`。
- 打包需联网下载 Electron 二进制，国内可设镜像：`ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/`。

环境变量（可选）：

| 变量 | 默认 | 说明 |
|---|---|---|
| `PORT` | `28318` | 服务端口 |
| `DATA_DIR` | `./data` | 数据库目录（程序目录下） |
| `MAX_PAGES` | `1` | 单次采集每个分类默认翻页数；`0` 表示全量 |
| `PAGE_SIZE` | `24` | 列表分页大小 |
| `COLLECT_CONCURRENCY` | `3` | 采集分类级并发数，避免压垮上游源站 |

## API

### 源管理
- `GET /api/sources` 源列表
- `POST /api/sources` 新增/更新源，body：`{ name, url }`
- `DELETE /api/sources/:id` 删除源（级联删除其影片与选集）

### 采集
- `POST /api/collect` 手动触发采集，body：`{ sourceId, maxPages, days }`
  - `days > 0` 只采集该天数内更新的影片（按源站更新时间过滤）；`0` 表示全部
  - `maxPages > 0` 限制每个分类翻页数；`0` 不限
  - 列表按时间倒序，遇到过期片即提前结束该分类翻页，不必每次全量
  - 返回分类数、页数、新增/更新影片数、选集数、跳过过期数、错误列表，以及库内总量与库体积

### 浏览与搜索
- `GET /api/videos?wd=&sourceId=&typeId=&page=&size=` 本地库列表 / 关键词搜索 / 分类筛选
- `GET /api/videos/:id` 详情：影片信息 + 线路 + 选集
- `GET /api/categories?sourceId=` 分类列表
- `GET /api/health` 健康检查与库统计（源/影片/选集数量、库文件字节数）
- `GET /proxy?src=` 媒体反代：同源转发 m3u8/ts/mp4 直链，绕开采集站 CORS 与防盗链

## 口径说明

- 视频流不落库，只保存剧集地址；播放时在线拉流。
- 采集源由使用者自行添加并自负其责，本端不内置任何影视源。
- 增量更新以源内影片 ID 比对：新增入库，已有片更新封面/备注/选集与元信息。
- 常规采集按「近 1 / 3 / 7 / 30 天」增量拉取，仅在需要补全历史时选「全部」。
