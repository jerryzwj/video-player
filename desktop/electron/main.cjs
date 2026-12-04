// 简·视频 —— Windows 桌面端外壳
// 职责：起内置 Express 本地服务 → 等就绪后开窗口；关窗收托盘，退出时一并停掉服务。
// 服务监听 0.0.0.0，同局域网设备可用本机 IP + 端口访问。
const { app, BrowserWindow, Menu, Tray, nativeImage, shell, dialog, ipcMain } = require('electron')
const path = require('node:path')
const fs = require('node:fs')
const os = require('node:os')
const net = require('node:net')
const http = require('node:http')
const { spawn, execFile } = require('node:child_process')

const APP_NAME = '简·视频'
const APP_ID = 'com.jerryzwj.jian-video'
const DEFAULT_PORT = 28318
const GITHUB_URL = 'https://github.com/jerryzwj/video-player'

if (process.env.ELECTRON_RUN_AS_NODE) delete process.env.ELECTRON_RUN_AS_NODE
app.setAppUserModelId(APP_ID)

// ---------- 数据目录：可自定义到非系统盘；引导路径记录在 userData 下的极小 bootstrap.json ----------
// 库 / 封面缓存 / 已下载视频整体落在所选目录；覆盖安装、卸载都不清除所选目录内的数据。
// 优先级：环境变量 JIAN_VIDEO_DATA_DIR > bootstrap 记录 > 默认 userData/data。
function bootstrapPath() {
  return path.join(app.getPath('userData'), 'bootstrap.json')
}

function readBootstrap() {
  try {
    const raw = fs.readFileSync(bootstrapPath(), 'utf8')
    const j = JSON.parse(raw)
    return typeof j.dataDir === 'string' && j.dataDir ? j.dataDir : ''
  } catch (_) {
    return ''
  }
}

function writeBootstrap(dir) {
  fs.writeFileSync(bootstrapPath(), JSON.stringify({ dataDir: dir }, null, 2))
}

function defaultDataDir() {
  return path.join(app.getPath('userData'), 'data')
}

function resolveDataDir() {
  const envDir = process.env.JIAN_VIDEO_DATA_DIR
  if (envDir) {
    fs.mkdirSync(envDir, { recursive: true })
    return envDir
  }
  const saved = readBootstrap()
  if (saved) {
    fs.mkdirSync(saved, { recursive: true })
    return saved
  }
  return defaultDataDir()
}

// 递归复制数据目录（库 + WAL/SHM + 封面缓存 + 已下载视频），迁移时先复制不删除旧目录，便于回退。
function copyDataDir(from, to) {
  fs.mkdirSync(to, { recursive: true })
  fs.cpSync(from, to, { recursive: true, force: true, errorOnExist: false })
}

// 旧版本曾把安装版数据误判为便携、写到 exe 同目录 data/，覆盖安装会被清；
// 一次性把旧便携库迁到当前数据目录，避免老用户升级后丢库。
function migrateLegacyPortableData(dataDir) {
  if (!app.isPackaged) return
  try {
    const legacy = path.join(path.dirname(app.getPath('exe')), 'data')
    const legacyDb = path.join(legacy, 'library.sqlite')
    const targetDb = path.join(dataDir, 'library.sqlite')
    if (fs.existsSync(legacyDb) && !fs.existsSync(targetDb)) {
      fs.mkdirSync(dataDir, { recursive: true })
      for (const f of ['library.sqlite', 'library.sqlite-wal', 'library.sqlite-shm']) {
        const src = path.join(legacy, f)
        if (fs.existsSync(src)) fs.copyFileSync(src, path.join(dataDir, f))
      }
    }
  } catch (_) { /* 迁移失败不阻断启动 */ }
}

let serverProcess = null
let mainWindow = null
let tray = null
let serverPort = DEFAULT_PORT
let coverPort = DEFAULT_PORT + 1
let quitting = false
let logStream = null
const paths = {}

function initPaths() {
  paths.runtime = app.isPackaged
    ? path.join(process.resourcesPath, 'runtime')
    : path.join(__dirname, '..', 'runtime')
  paths.data = resolveDataDir()
  migrateLegacyPortableData(paths.data)
  paths.logs = path.join(app.getPath('userData'), 'logs')
  for (const p of [paths.data, paths.logs]) fs.mkdirSync(p, { recursive: true })
}

function openLog() {
  try {
    const logPath = path.join(paths.logs, 'server.log')
    logStream = fs.createWriteStream(logPath, { flags: 'a' })
    logStream.write(`\n===== ${new Date().toISOString()} 启动 ${APP_NAME} =====\n`)
  } catch (_) {
    logStream = null
  }
}

function writeLog(chunk) {
  if (logStream) logStream.write(chunk)
}

// ---------- 端口选择：首选默认端口，被占用则顺延 ----------
function isPortFree(port) {
  return new Promise((resolve) => {
    const srv = net.createServer()
    srv.once('error', () => resolve(false))
    srv.once('listening', () => srv.close(() => resolve(true)))
    srv.listen(port, '0.0.0.0')
  })
}

async function pickPairPort() {
  // 主端口与封面端口需连续两个都空闲：封面走独立端口，避免回源/缓存挤占主 API 连接
  for (let p = DEFAULT_PORT; p < DEFAULT_PORT + 19; p += 1) {
    if (await isPortFree(p) && await isPortFree(p + 1)) return { main: p, cover: p + 1 }
  }
  return new Promise((resolve) => {
    const srv = net.createServer()
    srv.once('listening', () => {
      const p = srv.address().port
      srv.close(() => resolve({ main: p, cover: p + 1 }))
    })
    srv.listen(0)
  })
}

function localIps() {
  const list = []
  const ifs = os.networkInterfaces()
  for (const name of Object.keys(ifs)) {
    for (const it of ifs[name] || []) {
      if (it.family === 'IPv4' && !it.internal) list.push(it.address)
    }
  }
  return list
}

function startServer(main, cover) {
  const entry = path.join(paths.runtime, 'dist', 'index.js')
  if (!fs.existsSync(entry)) throw new Error(`缺少运行文件：${entry}`)

  const env = {
    ...process.env,
    NODE_ENV: 'production',
    PORT: String(main),
    COVER_PORT: String(cover),
    HOST: '0.0.0.0',
    DATA_DIR: paths.data,
    ELECTRON_RUN_AS_NODE: '1'
  }

  serverProcess = spawn(process.execPath, [entry], {
    cwd: paths.runtime,
    env,
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'pipe']
  })

  serverProcess.stdout.on('data', (d) => writeLog(d.toString()))
  serverProcess.stderr.on('data', (d) => writeLog(`[err] ${d.toString()}`))
  serverProcess.on('exit', (code, signal) => {
    writeLog(`\n[server] 退出 code=${code} signal=${signal}\n`)
    if (!quitting && mainWindow) {
      dialog
        .showMessageBox(mainWindow, {
          type: 'error',
          title: `${APP_NAME} 服务已退出`,
          message: '本地服务意外退出。',
          buttons: ['退出']
        })
        .then(() => app.quit())
    }
  })
}

function waitForServer(port, timeoutMs = 120000) {
  const started = Date.now()
  return new Promise((resolve, reject) => {
    const tick = () => {
      if (quitting) return reject(new Error('已取消启动'))
      if (Date.now() - started > timeoutMs) return reject(new Error('本地服务启动超时'))
      const req = http.get({ host: '127.0.0.1', port, path: '/api/health', timeout: 4000 }, (res) => {
        res.resume()
        if (res.statusCode && res.statusCode < 500) return resolve()
        setTimeout(tick, 1000)
      })
      req.on('error', () => setTimeout(tick, 1000))
      req.on('timeout', () => req.destroy())
    }
    tick()
  })
}

function localUrl(path = '/') {
  return `http://127.0.0.1:${serverPort}${path}`
}

function createWindow(port) {
  writeLog('[win] 创建 BrowserWindow\n')
  mainWindow = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 960,
    minHeight: 600,
    title: APP_NAME,
    backgroundColor: '#0b0f14',
    autoHideMenuBar: true,
    show: false,
    icon: path.join(__dirname, '..', 'build', 'icon.png'),
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: false,
      backgroundThrottling: false,
      preload: path.join(__dirname, 'preload.cjs')
    }
  })
  writeLog('[win] BrowserWindow 构造完成\n')

  mainWindow.once('ready-to-show', () => {
    writeLog('[win] ready-to-show，显示窗口\n')
    mainWindow.show()
    mainWindow.focus()
    writeLog(`[win] show 后 visible=${mainWindow.isVisible()} size=${mainWindow.getSize().join('x')} minimized=${mainWindow.isMinimized()}\n`)
  })
  mainWindow.on('page-title-updated', (e) => e.preventDefault())

  mainWindow.webContents.on('did-finish-load', () => writeLog('[win] 页面加载完成\n'))
  mainWindow.webContents.on('did-fail-load', (_e, ec, desc) => writeLog(`[win] 页面加载失败 ${ec} ${desc}\n`))

  // 关窗收进托盘，服务继续跑；真正退出走托盘菜单
  mainWindow.on('close', (e) => {
    if (quitting) return
    e.preventDefault()
    mainWindow.hide()
  })

  mainWindow.loadURL(localUrl('/'))
  writeLog(`[win] 已加载 ${localUrl('/')}\n`)
  mainWindow.on('closed', () => { mainWindow = null })

  // 站内跳转留在窗口，外链交系统浏览器
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (!url.startsWith(`http://127.0.0.1:${port}`) && !url.startsWith(`http://localhost:${port}`)) {
      shell.openExternal(url)
      return { action: 'deny' }
    }
    return { action: 'allow' }
  })
}

// 向后端查询当前下载目录（主进程不直接读库，避免与子进程 DB 连接竞争）
function fetchDownloadDir() {
  return new Promise((resolve) => {
    http.get(
      { host: '127.0.0.1', port: serverPort, path: '/api/downloads/dir', timeout: 4000 },
      (res) => {
        let raw = ''
        res.on('data', (d) => (raw += d))
        res.on('end', () => {
          try { resolve(JSON.parse(raw).dir || '') } catch { resolve('') }
        })
      }
    ).on('error', () => resolve(''))
  })
}

ipcMain.handle('desktop:pick-download-dir', async () => {
  const r = await dialog.showOpenDialog(mainWindow, {
    title: '选择视频下载目录',
    properties: ['openDirectory', 'createDirectory']
  })
  return r.canceled ? null : r.filePaths[0]
})

ipcMain.handle('desktop:open-download-dir', async () => {
  const dir = await fetchDownloadDir()
  if (dir) await shell.openPath(dir)
})

// ---------- 数据目录（库 / 封面缓存 / 已下载视频）自定义与迁移 ----------
ipcMain.handle('desktop:get-data-dir', () => {
  return { dir: paths.data, isDefault: paths.data === defaultDataDir() }
})

ipcMain.handle('desktop:open-data-dir', async () => {
  if (paths.data) await shell.openPath(paths.data)
})

ipcMain.handle('desktop:pick-data-dir', async () => {
  const r = await dialog.showOpenDialog(mainWindow, {
    title: '选择数据目录（库、封面缓存与已下载视频将迁移到此处）',
    properties: ['openDirectory', 'createDirectory']
  })
  if (r.canceled) return { canceled: true }
  const target = r.filePaths[0]
  if (!target) return { canceled: true }
  const norm = (p) => p.replace(/\\/g, '/').toLowerCase()
  if (norm(target) === norm(paths.data)) return { error: '新目录与当前目录相同' }
  try {
    copyDataDir(paths.data, target)
    writeBootstrap(target)
    return { dir: target }
  } catch (err) {
    return { error: err && err.message ? err.message : '迁移失败，请检查目录权限' }
  }
})

ipcMain.handle('desktop:restart-app', () => {
  app.relaunch()
  app.quit()
})

function showWindow() {
  if (!mainWindow) {
    createWindow(serverPort)
    buildMenu(serverPort)
    return
  }
  if (mainWindow.isMinimized()) mainWindow.restore()
  mainWindow.show()
  mainWindow.focus()
}

function quitApp() {
  quitting = true
  app.quit()
}

function createTray(port) {
  let image = nativeImage.createFromPath(path.join(__dirname, '..', 'build', 'icon.png'))
  if (!image.isEmpty()) image = image.resize({ width: 16, height: 16 })
  tray = new Tray(image)
  tray.setToolTip(`${APP_NAME}（本地服务 ${port}）`)
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: `显示 ${APP_NAME}`, click: showWindow },
    { label: '在浏览器打开', click: () => shell.openExternal(localUrl('/')) },
    { label: '项目主页（GitHub）', click: () => shell.openExternal(GITHUB_URL) },
    { label: '打开数据目录', click: () => shell.openPath(paths.data) },
    { label: '打开日志目录', click: () => shell.openPath(paths.logs) },
    { type: 'separator' },
    { label: '退出（停止本地服务）', click: quitApp }
  ]))
  tray.on('click', showWindow)
  tray.on('double-click', showWindow)
}

function buildMenu(port) {
  const ips = localIps()
  const lanText = ips.length ? ips.map((ip) => `http://${ip}:${port}`).join('\n') : '（未检测到局域网地址）'
  const template = [
    {
      label: '应用',
      submenu: [
        { label: '显示窗口', accelerator: 'Alt+M', click: showWindow },
        { label: '重新加载', accelerator: 'F5', click: () => mainWindow && mainWindow.reload() },
        { label: '在浏览器打开', click: () => shell.openExternal(localUrl('/')) },
        { label: '打开数据目录', click: () => shell.openPath(paths.data) },
        { type: 'separator' },
        { label: '最小化到托盘', click: () => mainWindow && mainWindow.hide() },
        { label: '退出', click: quitApp }
      ]
    },
    { role: 'editMenu', label: '编辑' },
    {
      label: '帮助',
      submenu: [
        {
          label: '关于',
          click: () => dialog.showMessageBox(mainWindow, {
            type: 'info',
            title: `关于 ${APP_NAME}`,
            message: `${APP_NAME} ${app.getVersion()}`,
            detail: `本机访问：${localUrl('/')}\n局域网访问：\n${lanText}\n数据目录：${paths.data}\n项目主页：${GITHUB_URL}`,
            buttons: ['知道了']
          })
        },
        { label: '项目主页（GitHub）', click: () => shell.openExternal(GITHUB_URL) }
      ]
    }
  ]
  Menu.setApplicationMenu(Menu.buildFromTemplate(template))
}

function killServer() {
  if (!serverProcess || serverProcess.killed) return
  const pid = serverProcess.pid
  serverProcess.kill()
  if (process.platform === 'win32' && pid) {
    try {
      execFile('taskkill', ['/pid', String(pid), '/T', '/F'], { windowsHide: true }, () => {})
    } catch (_) { /* 忽略 */ }
  }
  serverProcess = null
}

async function boot() {
  initPaths()
  openLog()
  const pair = await pickPairPort()
  serverPort = pair.main
  coverPort = pair.cover
  writeLog(`[main] 使用端口 ${serverPort}，封面端口 ${coverPort}，数据目录 ${paths.data}\n`)
  startServer(serverPort, coverPort)
  writeLog('[main] 服务子进程已拉起\n')
  await waitForServer(serverPort)
  writeLog('[main] 本地服务就绪\n')
  createWindow(serverPort)
  createTray(serverPort)
  buildMenu(serverPort)
  writeLog('[main] 窗口与托盘已创建\n')
}

const gotLock = app.requestSingleInstanceLock()
if (!gotLock) {
  app.quit()
} else {
  app.on('second-instance', () => showWindow())

  app.whenReady().then(() => {
    boot().catch((err) => {
      dialog.showMessageBoxSync({
        type: 'error',
        title: `${APP_NAME} 启动失败`,
        message: String(err && err.message ? err.message : err),
        buttons: ['确定']
      })
      quitting = true
      killServer()
      app.quit()
    })
  })

  app.on('window-all-closed', () => {})
  app.on('before-quit', () => { quitting = true; killServer() })
  app.on('will-quit', () => { killServer(); if (logStream) logStream.end() })
}
