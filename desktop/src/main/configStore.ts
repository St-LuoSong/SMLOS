import fs from 'node:fs'
import path from 'node:path'
import { app } from 'electron'

export interface McpServerConfig {
  id: string
  name: string
  command: string
  args: string[]
  env?: Record<string, string>
  enabled: boolean
  autoConnect?: boolean
  requireApproval?: boolean
  builtinKind?: 'local-study'
}

export interface FolderWatchBinding {
  id: string
  kbId: string
  kbName: string
  localDir: string
  enabled: boolean
  autoStage2: boolean
  createdAt: string
}

export interface WindowBoundsConfig {
  width: number
  height: number
  x?: number
  y?: number
  maximized?: boolean
}

export interface DesktopServerConfig {
  serverBaseUrl: string
  preset: 'cloud' | 'local' | 'custom'
  spotlightShortcut: string
  captureShortcut: string
  autoLaunch?: boolean
  windowBounds?: WindowBoundsConfig
  disabledSkillIds?: string[]
  extraSkillDirs?: string[]
  mcpServers?: McpServerConfig[]
  mcpAllowedDirs?: string[]
  folderWatches?: FolderWatchBinding[]
}

export const CLOUD_DEFAULT_URL = 'http://120.26.141.112'
export const LOCAL_DEFAULT_URL = 'http://127.0.0.1:8080'

const DEFAULT_CONFIG: DesktopServerConfig = {
  serverBaseUrl: (process.env.SMLOS_DESKTOP_SERVER_URL || CLOUD_DEFAULT_URL).replace(/\/+$/, ''),
  preset: process.env.SMLOS_DESKTOP_SERVER_URL ? 'custom' : 'cloud',
  spotlightShortcut: 'Alt+Space',
  captureShortcut: 'Alt+Shift+A',
  autoLaunch: false,
  disabledSkillIds: [],
  extraSkillDirs: [],
  mcpServers: [],
  mcpAllowedDirs: [],
  folderWatches: [],
}

function getConfigFilePath(): string {
  return path.join(app.getPath('userData'), 'smlos-desktop-config.json')
}

export function normalizeServerUrl(raw: string): string {
  const trimmed = (raw || '').trim().replace(/\/+$/, '')
  if (!trimmed) return CLOUD_DEFAULT_URL
  if (!/^https?:\/\//i.test(trimmed)) {
    return `http://${trimmed}`
  }
  return trimmed
}

export function loadDesktopConfig(): DesktopServerConfig {
  try {
    const file = getConfigFilePath()
    if (!fs.existsSync(file)) {
      return { ...DEFAULT_CONFIG }
    }
    const parsed = JSON.parse(fs.readFileSync(file, 'utf-8')) as Partial<DesktopServerConfig>
    return {
      serverBaseUrl: normalizeServerUrl(parsed.serverBaseUrl || DEFAULT_CONFIG.serverBaseUrl),
      preset:
        parsed.preset === 'cloud' || parsed.preset === 'local' || parsed.preset === 'custom'
          ? parsed.preset
          : DEFAULT_CONFIG.preset,
      spotlightShortcut: (parsed.spotlightShortcut || DEFAULT_CONFIG.spotlightShortcut).trim(),
      captureShortcut: (parsed.captureShortcut || DEFAULT_CONFIG.captureShortcut).trim(),
      autoLaunch: Boolean(parsed.autoLaunch),
      windowBounds:
        parsed.windowBounds && typeof parsed.windowBounds.width === 'number' && typeof parsed.windowBounds.height === 'number'
          ? parsed.windowBounds
          : undefined,
      disabledSkillIds: Array.isArray(parsed.disabledSkillIds)
        ? parsed.disabledSkillIds.map((x) => String(x)).filter(Boolean)
        : [],
      extraSkillDirs: Array.isArray(parsed.extraSkillDirs)
        ? parsed.extraSkillDirs.map((x) => String(x)).filter(Boolean)
        : [],
      mcpServers: Array.isArray(parsed.mcpServers) ? parsed.mcpServers : [],
      mcpAllowedDirs: Array.isArray(parsed.mcpAllowedDirs)
        ? parsed.mcpAllowedDirs.map((x) => String(x)).filter(Boolean)
        : [],
      folderWatches: Array.isArray(parsed.folderWatches) ? parsed.folderWatches : [],
    }
  } catch {
    return { ...DEFAULT_CONFIG }
  }
}

export function saveDesktopConfig(patch: Partial<DesktopServerConfig>): DesktopServerConfig {
  const current = loadDesktopConfig()
  const nextPreset =
    patch.preset === 'cloud' || patch.preset === 'local' || patch.preset === 'custom'
      ? patch.preset
      : current.preset
  const resolvedBaseUrl =
    patch.serverBaseUrl !== undefined && patch.serverBaseUrl.trim()
      ? normalizeServerUrl(patch.serverBaseUrl)
      : nextPreset === 'cloud'
        ? CLOUD_DEFAULT_URL
        : nextPreset === 'local'
          ? LOCAL_DEFAULT_URL
          : current.serverBaseUrl
  const next: DesktopServerConfig = {
    serverBaseUrl: resolvedBaseUrl,
    preset: nextPreset,
    spotlightShortcut:
      patch.spotlightShortcut !== undefined && patch.spotlightShortcut.trim()
        ? patch.spotlightShortcut.trim()
        : current.spotlightShortcut,
    captureShortcut:
      patch.captureShortcut !== undefined && patch.captureShortcut.trim()
        ? patch.captureShortcut.trim()
        : current.captureShortcut,
    autoLaunch: patch.autoLaunch !== undefined ? Boolean(patch.autoLaunch) : Boolean(current.autoLaunch),
    windowBounds: patch.windowBounds !== undefined ? patch.windowBounds : current.windowBounds,
    disabledSkillIds:
      patch.disabledSkillIds !== undefined
        ? patch.disabledSkillIds.map((x) => String(x)).filter(Boolean)
        : (current.disabledSkillIds ?? []),
    extraSkillDirs:
      patch.extraSkillDirs !== undefined
        ? patch.extraSkillDirs.map((x) => String(x)).filter(Boolean)
        : (current.extraSkillDirs ?? []),
    mcpServers:
      patch.mcpServers !== undefined
        ? patch.mcpServers
        : (current.mcpServers ?? []),
    mcpAllowedDirs:
      patch.mcpAllowedDirs !== undefined
        ? patch.mcpAllowedDirs.map((x) => String(x)).filter(Boolean)
        : (current.mcpAllowedDirs ?? []),
    folderWatches:
      patch.folderWatches !== undefined
        ? patch.folderWatches
        : (current.folderWatches ?? []),
  }
  try {
    const file = getConfigFilePath()
    fs.mkdirSync(path.dirname(file), { recursive: true })
    fs.writeFileSync(file, JSON.stringify(next, null, 2), 'utf-8')
  } catch {
    // ignore write errors in restricted env
  }
  return next
}
