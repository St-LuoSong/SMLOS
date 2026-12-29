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
