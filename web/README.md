# 简·影视 Web

原生「简·视频播放器」的 Web 版本，基于 Vue 3 + Vite + TypeScript，可部署到 Cloudflare（Pages / Workers）。

> 合规声明：本应用**不内置任何影视源**，采集源由你自行添加并自负其责。

## 一期功能（当前版本）

- 采集源管理：单个添加、集合 JSON 导入、修改、删除、切换当前源、本地测速
- 首页浏览：分类横条筛选、海报网格、分页
- 关键词搜索：本地关键词归一化过滤；识别「站点忽略检索」时直接提示「该站点不支持搜索」，不再逐页翻找；连续空页 / 总页数兜底
- 详情选集：多线路切换、分集网格、续播定位到上次看到的集
- 在线播放：hls.js 播放 m3u8，直链 mp4 直接播放
- 收藏 / 历史：本地浏览器存储，进详情自动续播
- 下载队列：多集并发排队，单条 / 全部取消，面板查看进度与下载历史；失败 / 取消可重试
- 单集下载：拉取 m3u8 清单 → 有限并发逐片下载 → AES-128 前端解密 → 流式拼接落盘；mp4 直链直接保存
- 本地存储：设置页查看占用容量，可清除缓存或清空全部本地数据

## 技术栈

- Vue 3（`<script setup>` SFC）+ Vue Router 4（hash 路由，便于静态部署刷新兜底）
- Vite 8 + TypeScript
- hls.js
- 不使用数据库 / 后端存储，全部数据存浏览器本地（localStorage + IndexedDB），不做账号与跨设备同步

## 本地开发

```bash
npm install
npm run dev      # 开发服务器，默认 http://localhost:28317/
npm run build    # 类型检查 + 生产构建，产物在 dist/
npm run preview  # 预览生产构建
```

## 目录结构

```
web/
├── index.html
├── vite.config.ts          # dev 动态反代中间件 /proxy
├── functions/proxy.js       # Cloudflare Pages Functions 反代 /proxy
├── worker/worker.js         # 独立 Cloudflare Worker 反代备选（同 dev 逻辑）
└── src/
    ├── main.ts / App.vue / router.ts
    ├── api/                # 协议解析、取数客户端
    ├── store/              # 本地状态与持久化（localStorage）
    ├── db/                 # IndexedDB 封装：浏览缓存、封面图
    ├── download/           # m3u8 分片下载 / 解密 / 合并
    ├── components/         # 海报卡片、源选择器
    └── views/              # 首页 / 搜索 / 详情 / 书架 / 源管理 / 设置
```

## 代理与部署

浏览器直连采集源会被 CORS 拦截，前端一律走同源 `/proxy`：

```
/proxy?src=<URL 编码的采集接口地址>&ac=detail&pg=1&wd=关键词
```

- **本地开发**：`vite.config.ts` 内的中间件动态转发，补 `Access-Control-Allow-Origin: *`。
- **Cloudflare Pages（推荐）**：静态产物 `web/dist` 直接托管；`web/functions/proxy.js` 自动作为 `/proxy` 路由。仓库根 `.github/workflows/deploy-web.yml` 在推送到 `main` 后用 Wrangler Action 部署到 Pages 项目 `jian-video-web`。
- **独立 Worker（备选）**：用 `worker/worker.js`，静态资源挂 ASSETS binding。

### Pages 首次部署（二选一）

**方式 A：GitHub Actions（仓库已有工作流）**
1. 在 video-player 仓库 `Settings → Secrets and variables → Actions` 新增：
   - `CLOUDFLARE_API_TOKEN`（Token 权限含 `Account → Cloudflare Pages → Edit`）
   - `CLOUDFLARE_ACCOUNT_ID`（控制台右侧或域名概览页）
2. 推送 `main` 触发工作流；或在 Actions 页手动 `Run workflow`。

**方式 B：控制台连接 Git（无需配 Secrets）**
1. Cloudflare 控制台 → `Workers & Pages → Create → Pages → Connect to Git`，选 video-player 仓库。
2. 构建命令：`cd web && npm ci && npm run build`；输出目录：`web/dist`。
3. `web/functions/proxy.js` 会被自动识别为 Functions 路由。

## 存储边界

- **localStorage**（命名空间 `jian_vw_`）：源列表、当前源、搜索记录、收藏、历史、下载历史快照等小体量文本记录。
- **IndexedDB**：分类表 / 列表结果缓存、封面图 Blob，容量更大、可存二进制；条目超上限按最旧淘汰。
- 数据**仅存当前浏览器**，换设备 / 清浏览器数据后不共享，不提供云端同步。
- 设置页按存储类型展示占用与条目数：「清除缓存」清浏览缓存、封面图、最近搜索与下载历史（保留源 / 收藏 / 播放历史）；「清空全部数据」二次确认后清除所有本地数据。

## 下载限制（Web 已知）

- 关闭页面 / 切后台会中断下载；不支持断点续传。
- TS 分片直接拼接；mp4 转封装（ffmpeg.wasm）暂不做。

## 可选增强（未排期）

- 断点续传、下载队列持久化到 IndexedDB
