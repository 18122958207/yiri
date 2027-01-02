const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('yiri', {
  info: () => ipcRenderer.invoke('app:info'),
  load: () => ipcRenderer.invoke('data:load'),
  save: (data) => ipcRenderer.invoke('data:save', data),
  setFloatEnabled: (on) => ipcRenderer.invoke('float:setEnabled', on),
  keepAliveStatus: () => ipcRenderer.invoke('app:keepAliveStatus'),
  setKeepAlive: (opts) => ipcRenderer.invoke('app:setKeepAlive', opts),
  pickAttachments: () => ipcRenderer.invoke('attachments:pick'),
  readText: (p) => ipcRenderer.invoke('attachments:readText', p),
  openPath: (p) => ipcRenderer.invoke('shell:openPath', p),
  showItem: (p) => ipcRenderer.invoke('shell:showItem', p),
  openDataDir: () => ipcRenderer.invoke('data:openDir'),
  exportData: (data) => ipcRenderer.invoke('data:export', data),
  importData: () => ipcRenderer.invoke('data:import'),
  syncStatus: () => ipcRenderer.invoke('sync:status'),
  syncNow: () => ipcRenderer.invoke('sync:now'),
  onSyncStatus: (cb) => {
    const fn = (event, st) => cb(st);
    ipcRenderer.on('sync:status', fn);
    return () => ipcRenderer.removeListener('sync:status', fn);
  },
  // 日记（明文只在主进程解锁后短暂返回给页面）
  diaryStatus: () => ipcRenderer.invoke('diary:status'),
  diarySetupPassword: (pw) => ipcRenderer.invoke('diary:setupPassword', pw),
  diaryUnlock: (pw) => ipcRenderer.invoke('diary:unlock', pw),
  diaryLock: () => ipcRenderer.invoke('diary:lock'),
  diaryList: () => ipcRenderer.invoke('diary:list'),
  diaryPickImages: () => ipcRenderer.invoke('diary:pickImages'),
  diarySave: (payload) => ipcRenderer.invoke('diary:save', payload),
  diaryDelete: (uuid) => ipcRenderer.invoke('diary:delete', uuid),
  diaryChangePassword: (payload) => ipcRenderer.invoke('diary:changePassword', payload),
  // 检查更新（电脑版）
  checkUpdate: () => ipcRenderer.invoke('updater:check'),
  downloadUpdate: (info) => ipcRenderer.invoke('updater:download', info),
  revealUpdate: (p) => ipcRenderer.invoke('updater:reveal', p),
  onUpdateProgress: (cb) => {
    const fn = (event, p) => cb(p);
    ipcRenderer.on('updater:progress', fn);
    return () => ipcRenderer.removeListener('updater:progress', fn);
  },
  // 悬浮窗专用
  floatComplete: (taskId) => ipcRenderer.send('float:complete', taskId),
  floatOpenMain: () => ipcRenderer.send('float:openMain'),
  floatHide: () => ipcRenderer.send('float:hide'),
  floatResize: (size) => ipcRenderer.send('float:resize', size),
  onDataChanged: (cb) => {
    const fn = (event, data) => cb(data);
    ipcRenderer.on('data:changed', fn);
    return () => ipcRenderer.removeListener('data:changed', fn);
  },
  onFloatVisible: (cb) => {
    const fn = (event, v) => cb(v);
    ipcRenderer.on('float:visible', fn);
    return () => ipcRenderer.removeListener('float:visible', fn);
  }
});