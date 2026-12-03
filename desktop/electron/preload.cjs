// 简·视频 —— 渲染进程桥接
// contextIsolation / sandbox 下，页面无法直接访问 Electron；这里只暴露最小必要的目录能力。
const { contextBridge, ipcRenderer } = require('electron')

contextBridge.exposeInMainWorld('desktop', {
  /** 弹系统目录选择框，返回选中的绝对路径；取消返回 null */
  pickDownloadDir: () => ipcRenderer.invoke('desktop:pick-download-dir'),
  /** 在系统文件管理器中打开当前下载目录 */
  openDownloadDir: () => ipcRenderer.invoke('desktop:open-download-dir')
})
