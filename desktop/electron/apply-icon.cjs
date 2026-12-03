// 打包后把多尺寸 ico 写入 win-unpacked 主 exe。
// 背景：本机未提权、无开发者模式，electron-builder 下载 winCodeSign 时会因创建
// macOS 符号链接失败而中断；故 signAndEditExecutable=false 跳过自动编辑，由本脚本
// 用内置 rcedit 补写图标。在具备签名/编辑权限的环境可直接用 electron-builder 自动写。
const { spawnSync } = require('node:child_process')
const path = require('node:path')
const fs = require('node:fs')

const root = path.join(__dirname, '..')
const exeDir = path.join(root, 'dist-installer', 'win-unpacked')
const exeName = fs.readdirSync(exeDir).find((f) => f.toLowerCase().endsWith('.exe'))
if (!exeName) throw new Error('win-unpacked 下未找到 exe，请先执行 electron-builder --win dir')

const rcedit = path.join(root, 'build', 'tools', 'rcedit-x64.exe')
const ico = path.join(root, 'build', 'icon.ico')

const r = spawnSync(rcedit, [path.join(exeDir, exeName), '--set-icon', ico], { stdio: 'inherit' })
if (r.status !== 0) process.exit(r.status ?? 1)
console.log(`[icon] 图标已写入 ${exeName}`)
