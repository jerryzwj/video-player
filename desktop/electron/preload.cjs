// 简·视频 —— 渲染进程桥接
// contextIsolation / sandbox 下，页面无法直接访问 Electron；这里只暴露最小必要的目录能力。
const { contextBridge, ipcRenderer } = require('electron')

contextBridge.exposeInMainWorld('desktop', {
  /** 弹系统目录选择框，返回选中的绝对路径；取消返回 null */
  pickDownloadDir: () => ipcRenderer.invoke('desktop:pick-download-dir'),
  /** 在系统文件管理器中打开当前下载目录 */
  openDownloadDir: () => ipcRenderer.invoke('desktop:open-download-dir'),
  /** 获取当前数据目录（库 / 封面缓存 / 已下载视频） */
  getDataDir: () => ipcRenderer.invoke('desktop:get-data-dir'),
  /** 在系统文件管理器中打开当前数据目录 */
  openDataDir: () => ipcRenderer.invoke('desktop:open-data-dir'),
  /** 选择新的数据目录并迁移现有数据；返回 { dir } 或 { error } / { canceled } */
  pickDataDir: () => ipcRenderer.invoke('desktop:pick-data-dir'),
  /** 重启应用（切换数据目录后生效） */
  restartApp: () => ipcRenderer.invoke('desktop:restart-app')
})
