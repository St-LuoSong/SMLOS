import { contextBridge, ipcRenderer } from 'electron'

const desktopBridge = {
  getMeta: () => ipcRenderer.invoke('smlos:get-meta'),
  setServerConfig: (patch: Record<string, unknown>) =>
    ipcRenderer.invoke('smlos:set-server-config', patch),
  windowControl: (action: 'minimize' | 'maximize' | 'close') =>
    ipcRenderer.invoke('smlos:window-control', action),
  setWindowMode: (mode: 'auth' | 'workspace') =>
    ipcRenderer.invoke('smlos:set-window-mode', mode),
  pingServer: (url?: string) => ipcRenderer.invoke('smlos:ping-server', url),
  openSpotlight: () => ipcRenderer.invoke('smlos:open-spotlight'),
  hideSpotlight: () => ipcRenderer.invoke('smlos:hide-spotlight'),
  resizeSpotlight: (height: number) => ipcRenderer.invoke('smlos:resize-spotlight', height),
  focusMainWindow: (routePath?: string) => ipcRenderer.invoke('smlos:focus-main', routePath),
  startRegionCapture: () => ipcRenderer.invoke('smlos:start-region-capture'),
  listLocalSkills: () => ipcRenderer.invoke('smlos:list-skills'),
  reloadLocalSkills: () => ipcRenderer.invoke('smlos:reload-skills'),
  toggleLocalSkill: (skillId: string, enabled: boolean) =>
    ipcRenderer.invoke('smlos:toggle-skill', skillId, enabled),
  openSkillsDir: () => ipcRenderer.invoke('smlos:open-skills-dir'),
  createSampleSkill: () => ipcRenderer.invoke('smlos:create-sample-skill'),
  mcpGetState: () => ipcRenderer.invoke('smlos:mcp-get-state'),
  mcpSaveServer: (input: Record<string, unknown>) =>
    ipcRenderer.invoke('smlos:mcp-save-server', input),
  mcpDeleteServer: (serverId: string) =>
    ipcRenderer.invoke('smlos:mcp-delete-server', serverId),
  mcpAddBuiltinStudy: () => ipcRenderer.invoke('smlos:mcp-add-builtin-study'),
  mcpConnect: (serverId: string) => ipcRenderer.invoke('smlos:mcp-connect', serverId),
  mcpDisconnect: (serverId: string) => ipcRenderer.invoke('smlos:mcp-disconnect', serverId),
  mcpPickDir: () => ipcRenderer.invoke('smlos:mcp-pick-dir'),
  mcpRemoveDir: (dirPath: string) => ipcRenderer.invoke('smlos:mcp-remove-dir', dirPath),
  mcpCallTool: (toolName: string, args?: Record<string, unknown>) =>
    ipcRenderer.invoke('smlos:mcp-call-tool', { toolName, args: args || {} }),
  syncAuthToken: (token: string | null) => ipcRenderer.invoke('smlos:sync-auth-token', token),
  watchGetState: () => ipcRenderer.invoke('smlos:watch-get-state'),
  watchPickDir: () => ipcRenderer.invoke('smlos:watch-pick-dir'),
  watchAddBinding: (input: { kbId: string; kbName: string; localDir: string; autoStage2?: boolean }) =>
    ipcRenderer.invoke('smlos:watch-add', input),
  watchToggleBinding: (bindingId: string, enabled: boolean) =>
    ipcRenderer.invoke('smlos:watch-toggle', bindingId, enabled),
  watchRemoveBinding: (bindingId: string) => ipcRenderer.invoke('smlos:watch-remove', bindingId),
  watchSyncNow: (bindingId: string) => ipcRenderer.invoke('smlos:watch-sync-now', bindingId),
  onFolderSyncEvent: (cb: (snap: unknown) => void) => {
    const listener = (_evt: Electron.IpcRendererEvent, snap: unknown) => cb(snap)
    ipcRenderer.on('smlos:folder-sync-event', listener)
    return () => ipcRenderer.removeListener('smlos:folder-sync-event', listener)
  },
  getCacheStats: () => ipcRenderer.invoke('smlos:get-cache-stats'),
  clearPreviewCache: () => ipcRenderer.invoke('smlos:clear-preview-cache'),
  setAutoLaunch: (enabled: boolean) => ipcRenderer.invoke('smlos:set-auto-launch', enabled),
  checkUpdate: () => ipcRenderer.invoke('smlos:check-update'),
  downloadUpdate: (downloadUrl: string, assetName?: string | null) =>
    ipcRenderer.invoke('smlos:download-update', { downloadUrl, assetName: assetName ?? null }),
  openDownloadedUpdate: (filePath: string, launchDirectly = false) =>
    ipcRenderer.invoke('smlos:open-downloaded-update', { filePath, launchDirectly }),
  openExternal: (url: string) => ipcRenderer.invoke('smlos:open-external', url),
  onUpdateProgress: (cb: (payload: unknown) => void) => {
    const listener = (_evt: Electron.IpcRendererEvent, payload: unknown) => cb(payload)
    ipcRenderer.on('smlos:update-progress', listener)
    return () => ipcRenderer.removeListener('smlos:update-progress', listener)
  },
  onCapturedImage: (
    cb: (payload: { dataUrl: string; width: number; height: number }) => void,
  ) => {
    const listener = (
      _evt: Electron.IpcRendererEvent,
      payload: { dataUrl: string; width: number; height: number },
    ) => cb(payload)
    ipcRenderer.on('smlos:captured-image', listener)
    return () => ipcRenderer.removeListener('smlos:captured-image', listener)
  },
  onNavigateMain: (cb: (routePath: string) => void) => {
    const listener = (_evt: Electron.IpcRendererEvent, routePath: string) => cb(routePath)
    ipcRenderer.on('smlos:navigate-main', listener)
    return () => ipcRenderer.removeListener('smlos:navigate-main', listener)
  },
}

contextBridge.exposeInMainWorld('smlosDesktop', desktopBridge)
