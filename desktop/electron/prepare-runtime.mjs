// 组装 Electron 打包所需的 runtime 目录：
// dist/（编译后的后端）+ public/（前端静态资源）+ 生产依赖 node_modules。
// 开发模式 `electron .` 与 electron-builder 打包都复用这份 runtime。
import { cpSync, rmSync, writeFileSync, readFileSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawnSync } from 'node:child_process'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const pkg = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'))
const runtime = join(root, 'runtime')

rmSync(runtime, { recursive: true, force: true })
cpSync(join(root, 'dist'), join(runtime, 'dist'), { recursive: true })
cpSync(join(root, 'public'), join(runtime, 'public'), { recursive: true })

writeFileSync(
  join(runtime, 'package.json'),
  JSON.stringify(
    {
      name: 'jian-video-runtime',
      version: pkg.version,
      private: true,
      type: 'module',
      dependencies: pkg.dependencies
    },
    null,
    2
  )
)

const npmCmd = process.platform === 'win32' ? 'npm.cmd' : 'npm'
const install = spawnSync(
  npmCmd,
  ['install', '--omit=dev', '--no-audit', '--no-fund'],
  { stdio: 'inherit', cwd: runtime, shell: process.platform === 'win32' }
)
if (install.status !== 0) {
  console.error('[prepare-runtime] 生产依赖安装失败', install.error)
  process.exit(install.status ?? 1)
}
console.log('[prepare-runtime] runtime 就绪：', runtime)
