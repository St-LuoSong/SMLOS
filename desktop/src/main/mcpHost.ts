/**
 * Electron 标准 MCP Host 管理器（TASK-034 / REQ-016 / ADR-023）。
 * - 使用官方 `@modelcontextprotocol/sdk` Client + StdioClientTransport 托管外部/内置 stdio MCP Server；
 * - 动态发现工具 Schema 并按 `mcp__<serverId>__<toolName>` 命名空间防冲突暴露给云端 Agent 控制面；
 * - 强制执行「目录白名单路径沙箱」防 `../` 路径穿越；
 * - 自动识别写/高危 MCP 工具并标记 `requiresApproval: true`，交由前端人工审批护栏放行。
 */
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { app, dialog } from 'electron'
import { Client } from '@modelcontextprotocol/sdk/client/index.js'
import { StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js'
import { loadDesktopConfig, saveDesktopConfig, type McpServerConfig } from './configStore'

export interface McpDiscoveredTool {
  qualifiedName: string
  rawName: string
  serverId: string
  serverName: string
  description: string
  parameters: Record<string, unknown>
  tier: 'TIER_CLIENT' | 'TIER2_WRITE'
  target: 'MCP'
  requiresApproval: boolean
}

export interface McpServerRuntimeInfo {
  config: McpServerConfig
  status: 'disconnected' | 'connecting' | 'connected' | 'error'
  lastError: string | null
  toolCount: number
  tools: McpDiscoveredTool[]
}

export interface McpHostStateSnapshot {
  servers: McpServerRuntimeInfo[]
  allowedDirs: string[]
  activeTools: McpDiscoveredTool[]
}

export interface McpToolExecutionResult {
  ok: boolean
  output?: unknown
  error?: string
  latencyMs: number
}

interface ActiveConnection {
  client: Client
  transport: StdioClientTransport
  tools: McpDiscoveredTool[]
  status: 'connecting' | 'connected' | 'error'
  lastError: string | null
}

const WRITE_RISK_HINTS = [
  'write',
  'edit',
  'create',
  'delete',
  'remove',
  'move',
  'rename',
  'append',
  'patch',
  'update',
  'insert',
  'exec',
  'run',
  'shell',
  'commit',
  'push',
  'post',
  'put',
]

const PATH_ARG_KEYS = new Set([
  'path',
  'filepath',
  'file_path',
  'dir',
  'directory',
  'folder',
  'root',
  'source',
  'target',
  'destination',
  'dest',
  'cwd',
])

const connections = new Map<string, ActiveConnection>()

function sanitizeSlug(raw: string): string {
  return (raw || 'srv')
    .toLowerCase()
    .replace(/[^a-z0-9_]+/g, '_')
    .replace(/^_+|_+$/g, '')
    .slice(0, 18) || 'srv'
}

function buildQualifiedToolName(serverId: string, rawToolName: string): string {
  const s = sanitizeSlug(serverId)
  const t = (rawToolName || 'tool').replace(/[^a-zA-Z0-9_-]+/g, '_').slice(0, 38)
  return `mcp__${s}__${t}`
}

function isWriteLikeTool(
  rawName: string,
  annotations?: { readOnlyHint?: boolean; destructiveHint?: boolean },
): boolean {
  if (annotations?.destructiveHint === true) return true
  if (annotations?.readOnlyHint === true) return false
  const low = (rawName || '').toLowerCase()
  return WRITE_RISK_HINTS.some((hint) => low.includes(hint))
}

function isPathInsideDir(candidate: string, allowedRoot: string): boolean {
  const normCand = path.resolve(candidate)
  const normRoot = path.resolve(allowedRoot)
  const rel = path.relative(normRoot, normCand)
  return rel === '' || (!rel.startsWith('..') && !path.isAbsolute(rel))
}

/**
 * 目录白名单路径沙箱校验：递归检查 MCP 工具入参中的所有路径字段，严防 `../` 越界访问。
 */
export function validateToolArgsAgainstSandbox(
  args: Record<string, unknown> | undefined,
  allowedDirs: string[],
): string | null {
  if (!args || typeof args !== 'object') return null

  const normalizedRoots = allowedDirs
    .map((d) => {
      try {
        return fs.existsSync(d) ? fs.realpathSync(path.resolve(d)) : path.resolve(d)
      } catch {
        return path.resolve(d)
      }
    })
    .filter(Boolean)

  function inspectObj(obj: unknown): string | null {
    if (!obj || typeof obj !== 'object') return null
    if (Array.isArray(obj)) {
      for (const item of obj) {
        const err = inspectObj(item)
        if (err) return err
      }
      return null
    }
    for (const [key, val] of Object.entries(obj as Record<string, unknown>)) {
      const lowKey = key.toLowerCase()
      if (PATH_ARG_KEYS.has(lowKey) && typeof val === 'string' && val.trim()) {
        const rawPath = val.trim()
        if (normalizedRoots.length === 0) {
          return `路径沙箱拦截：尚未授权任何本地白名单目录，拒绝访问「${rawPath}」`
        }
        const resolved = path.resolve(rawPath)
        let canonical = resolved
        try {
          if (fs.existsSync(resolved)) canonical = fs.realpathSync(resolved)
        } catch {
          // keep resolved
        }
        const ok = normalizedRoots.some((root) => isPathInsideDir(canonical, root))
        if (!ok) {
          return `路径沙箱拦截：路径「${rawPath}」超出已授权本地目录白名单范围`
        }
      } else if (val && typeof val === 'object') {
        const err = inspectObj(val)
        if (err) return err
      }
    }
    return null
  }

  return inspectObj(args)
}

function resolveBuiltinStudyServerScript(): string {
  return path.join(__dirname, 'localStudyMcpServer.js')
}

function buildRuntimeEnv(server: McpServerConfig, allowedDirs: string[]): Record<string, string> {
  const baseEnv: Record<string, string> = {}
  for (const [k, v] of Object.entries(process.env)) {
    if (typeof v === 'string') baseEnv[k] = v
  }
  if (server.env) {
    for (const [k, v] of Object.entries(server.env)) {
      baseEnv[k] = String(v)
    }
  }
  baseEnv.SMLOS_MCP_ALLOWED_DIRS = JSON.stringify(allowedDirs)
  if (server.builtinKind === 'local-study') {
    baseEnv.ELECTRON_RUN_AS_NODE = '1'
  }
  return baseEnv
}

export function getMcpStateSnapshot(): McpHostStateSnapshot {
  const cfg = loadDesktopConfig()
  const servers = cfg.mcpServers ?? []
  const allowedDirs = cfg.mcpAllowedDirs ?? []
  const activeTools: McpDiscoveredTool[] = []

  const runtimeList: McpServerRuntimeInfo[] = servers.map((srv) => {
    const conn = connections.get(srv.id)
    const status = conn?.status ?? 'disconnected'
    const tools = status === 'connected' ? (conn?.tools ?? []) : []
    if (srv.enabled && status === 'connected') {
      activeTools.push(...tools)
    }
    return {
      config: srv,
      status,
      lastError: conn?.lastError ?? null,
      toolCount: tools.length,
      tools,
    }
  })

  return {
    servers: runtimeList,
    allowedDirs,
    activeTools,
  }
}

export async function disconnectMcpServer(serverId: string): Promise<McpHostStateSnapshot> {
  const conn = connections.get(serverId)
  connections.delete(serverId)
  if (conn) {
    try {
      await conn.client.close()
    } catch {
      // ignore close errors
    }
    try {
      await conn.transport.close()
    } catch {
      // ignore transport errors
    }
  }
  return getMcpStateSnapshot()
}

export async function connectMcpServer(serverId: string): Promise<McpHostStateSnapshot> {
  const cfg = loadDesktopConfig()
  const servers = cfg.mcpServers ?? []
  const server = servers.find((s) => s.id === serverId)
  if (!server) {
    throw new Error(`未找到 MCP Server：${serverId}`)
  }

  await disconnectMcpServer(serverId)

  const allowedDirs = cfg.mcpAllowedDirs ?? []
  const command = server.builtinKind === 'local-study' ? process.execPath : server.command
  const args =
    server.builtinKind === 'local-study'
      ? [resolveBuiltinStudyServerScript()]
      : (server.args ?? [])

  const transport = new StdioClientTransport({
    command,
    args,
    env: buildRuntimeEnv(server, allowedDirs),
    stderr: 'pipe',
  })

  const client = new Client(
    {
      name: 'smlos-desktop-mcp-host',
      version: app.getVersion() || '3.0.0',
    },
    {
      capabilities: {},
    },
  )

  const connRecord: ActiveConnection = {
    client,
    transport,
    tools: [],
    status: 'connecting',
    lastError: null,
  }
  connections.set(serverId, connRecord)

  let stderrBuf = ''
  transport.stderr?.on('data', (chunk: Buffer) => {
    stderrBuf = (stderrBuf + chunk.toString('utf-8')).slice(-600)
  })
  transport.onclose = () => {
    const cur = connections.get(serverId)
    if (cur === connRecord && cur.status === 'connected') {
      connections.delete(serverId)
    }
  }

  try {
    await client.connect(transport)
    const listed = await client.listTools()
    const discovered: McpDiscoveredTool[] = (listed.tools ?? []).map((t) => {
      const writeRisk = isWriteLikeTool(t.name, t.annotations as { readOnlyHint?: boolean; destructiveHint?: boolean } | undefined)
      const requireApproval = writeRisk || Boolean(server.requireApproval)
      return {
        qualifiedName: buildQualifiedToolName(server.id, t.name),
        rawName: t.name,
        serverId: server.id,
        serverName: server.name,
        description: `[MCP · ${server.name}] ${t.description || t.name}`,
        parameters: (t.inputSchema as Record<string, unknown>) || { type: 'object', properties: {} },
        tier: writeRisk ? 'TIER2_WRITE' : 'TIER_CLIENT',
        target: 'MCP',
        requiresApproval: requireApproval,
      }
    })
    connRecord.tools = discovered
    connRecord.status = 'connected'
    connRecord.lastError = null
  } catch (err) {
    connRecord.status = 'error'
    const baseMsg = err instanceof Error ? err.message : String(err)
    connRecord.lastError = stderrBuf.trim() ? `${baseMsg} (${stderrBuf.trim()})` : baseMsg
    try {
      await transport.close()
    } catch {
      // ignore
    }
  }

  return getMcpStateSnapshot()
}

export async function saveMcpServerConfig(input: Partial<McpServerConfig> & { name: string; command: string }): Promise<McpHostStateSnapshot> {
  const cfg = loadDesktopConfig()
  const existing = [...(cfg.mcpServers ?? [])]
  const id = (input.id && input.id.trim()) || `${sanitizeSlug(input.name)}_${Date.now().toString(36).slice(-4)}`
  const nextItem: McpServerConfig = {
    id,
    name: input.name.trim(),
    command: input.command.trim(),
    args: Array.isArray(input.args) ? input.args.map((a) => String(a)) : [],
    env: input.env && typeof input.env === 'object' ? input.env : {},
    enabled: input.enabled !== false,
    autoConnect: input.autoConnect !== false,
    requireApproval: input.requireApproval !== false,
    builtinKind: input.builtinKind,
  }
  const idx = existing.findIndex((s) => s.id === id)
  if (idx >= 0) {
    existing[idx] = nextItem
  } else {
    existing.push(nextItem)
  }
  saveDesktopConfig({ mcpServers: existing })
  return getMcpStateSnapshot()
}

export async function deleteMcpServerConfig(serverId: string): Promise<McpHostStateSnapshot> {
  await disconnectMcpServer(serverId)
  const cfg = loadDesktopConfig()
  const next = (cfg.mcpServers ?? []).filter((s) => s.id !== serverId)
  saveDesktopConfig({ mcpServers: next })
  return getMcpStateSnapshot()
}

export async function addAndConnectBuiltinStudyServer(): Promise<McpHostStateSnapshot> {
  const cfg = loadDesktopConfig()
  const allowed = [...(cfg.mcpAllowedDirs ?? [])]
  if (allowed.length === 0) {
    const defaultDocs = path.join(os.homedir(), 'Documents')
    if (fs.existsSync(defaultDocs)) {
      allowed.push(defaultDocs)
      saveDesktopConfig({ mcpAllowedDirs: allowed })
    }
  }
  await saveMcpServerConfig({
    id: 'local_study',
    name: '内置本地课件库（沙箱只读）',
    command: 'electron-node',
    args: ['localStudyMcpServer.js'],
    enabled: true,
    autoConnect: true,
    requireApproval: false,
    builtinKind: 'local-study',
  })
  return connectMcpServer('local_study')
}

export async function pickAllowedDirectory(): Promise<McpHostStateSnapshot> {
  const res = await dialog.showOpenDialog({
    title: '选择授权给本地 MCP 工具访问的课程目录',
    properties: ['openDirectory'],
  })
  if (!res.canceled && res.filePaths.length > 0) {
    const picked = path.resolve(res.filePaths[0]!)
    const cfg = loadDesktopConfig()
    const set = new Set(cfg.mcpAllowedDirs ?? [])
    set.add(picked)
    saveDesktopConfig({ mcpAllowedDirs: Array.from(set) })
    // 若内置本地课件库正在运行，重启以刷新最新目录白名单环境变量
    if (connections.get('local_study')?.status === 'connected') {
      return connectMcpServer('local_study')
    }
  }
  return getMcpStateSnapshot()
}

export async function removeAllowedDirectory(dirPath: string): Promise<McpHostStateSnapshot> {
  const cfg = loadDesktopConfig()
  const next = (cfg.mcpAllowedDirs ?? []).filter((d) => d !== dirPath)
  saveDesktopConfig({ mcpAllowedDirs: next })
  if (connections.get('local_study')?.status === 'connected') {
    return connectMcpServer('local_study')
  }
  return getMcpStateSnapshot()
}

export async function callMcpTool(
  qualifiedName: string,
  args: Record<string, unknown> = {},
): Promise<McpToolExecutionResult> {
  const started = Date.now()
  const cfg = loadDesktopConfig()
  const allowedDirs = cfg.mcpAllowedDirs ?? []

  // 1. 强校验目录白名单沙箱（防止任何 MCP Server 被诱导越界读写）
  const sandboxViolation = validateToolArgsAgainstSandbox(args, allowedDirs)
  if (sandboxViolation) {
    return {
      ok: false,
      error: sandboxViolation,
      latencyMs: Date.now() - started,
    }
  }

  // 2. 定位对应的已连接 MCP Client 与原始工具名
  let targetConn: ActiveConnection | null = null
  let targetTool: McpDiscoveredTool | null = null
  for (const conn of connections.values()) {
    if (conn.status !== 'connected') continue
    const found = conn.tools.find((t) => t.qualifiedName === qualifiedName)
    if (found) {
      targetConn = conn
      targetTool = found
      break
    }
  }

  if (!targetConn || !targetTool) {
    return {
      ok: false,
      error: `MCP 工具「${qualifiedName}」未连接或已下线，请前往「系统设置 → MCP 工具扩展」检查连接状态`,
      latencyMs: Date.now() - started,
    }
  }

  try {
    const result = await targetConn.client.callTool({
      name: targetTool.rawName,
      arguments: args,
    })
    const isErr = Boolean((result as { isError?: boolean }).isError)
    const content = (result as { content?: Array<{ type?: string; text?: string }> }).content
    const textParts = Array.isArray(content)
      ? content
          .map((c) => (typeof c?.text === 'string' ? c.text : JSON.stringify(c)))
          .filter(Boolean)
      : []
    const combined = textParts.join('\n').trim()
    if (isErr) {
      return {
        ok: false,
        error: combined || 'MCP 工具返回执行失败',
        latencyMs: Date.now() - started,
      }
    }
    let parsedOutput: unknown = combined
    try {
      parsedOutput = JSON.parse(combined)
    } catch {
      // keep raw text
    }
    return {
      ok: true,
      output: parsedOutput,
      latencyMs: Date.now() - started,
    }
  } catch (err) {
    return {
      ok: false,
      error: err instanceof Error ? err.message : String(err),
      latencyMs: Date.now() - started,
    }
  }
}

export async function autoConnectEnabledMcpServers(): Promise<void> {
  const cfg = loadDesktopConfig()
  const targets = (cfg.mcpServers ?? []).filter((s) => s.enabled && s.autoConnect !== false)
  await Promise.allSettled(targets.map((s) => connectMcpServer(s.id)))
}

export async function shutdownAllMcpServers(): Promise<void> {
  const ids = Array.from(connections.keys())
  await Promise.allSettled(ids.map((id) => disconnectMcpServer(id)))
}
