/**
 * SMLOS 内置标准 Stdio MCP Server（TASK-034 / ADR-023）。
 * 基于官方 `@modelcontextprotocol/sdk` 实现真实 JSON-RPC 2.0 Stdio 服务端，
 * 严格受 `SMLOS_MCP_ALLOWED_DIRS` 白名单沙箱约束，只读浏览与摘取用户授权本地课程资料。
 */
import fs from 'node:fs'
import path from 'node:path'
import { Server } from '@modelcontextprotocol/sdk/server/index.js'
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js'
import { CallToolRequestSchema, ListToolsRequestSchema } from '@modelcontextprotocol/sdk/types.js'

const TEXT_EXTENSIONS = new Set([
  '.md',
  '.txt',
  '.csv',
  '.json',
  '.yml',
  '.yaml',
  '.py',
  '.java',
  '.ts',
  '.tsx',
  '.js',
  '.jsx',
  '.vue',
  '.sql',
  '.html',
  '.css',
  '.xml',
  '.tex',
])

function loadAllowedDirs(): string[] {
  try {
    const raw = process.env.SMLOS_MCP_ALLOWED_DIRS || '[]'
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed
      .map((p) => String(p || '').trim())
      .filter(Boolean)
      .map((p) => {
        try {
          return fs.realpathSync(path.resolve(p))
        } catch {
          return path.resolve(p)
        }
      })
  } catch {
    return []
  }
}

function isPathInsideDir(candidate: string, allowedRoot: string): boolean {
  const normCand = path.resolve(candidate)
  const normRoot = path.resolve(allowedRoot)
  const rel = path.relative(normRoot, normCand)
  return rel === '' || (!rel.startsWith('..') && !path.isAbsolute(rel))
}

function resolveAuthorizedPath(inputPath: string, allowedDirs: string[]): string {
  if (allowedDirs.length === 0) {
    throw new Error('尚未在「系统设置 → MCP 工具扩展」中授权任何本地学习目录')
  }
  const resolved = path.resolve(inputPath)
  const canonical = fs.existsSync(resolved) ? fs.realpathSync(resolved) : resolved
  const ok = allowedDirs.some((dir) => isPathInsideDir(canonical, dir))
  if (!ok) {
    throw new Error(`安全沙箱拦截：路径「${inputPath}」不在已授权本地目录白名单内`)
  }
  return canonical
}

const server = new Server(
  {
    name: 'smlos-local-study-mcp',
    version: '3.0.0',
  },
  {
    capabilities: {
      tools: {},
    },
  },
)

server.setRequestHandler(ListToolsRequestSchema, async () => {
  return {
    tools: [
      {
        name: 'list_local_study_files',
        description:
          '列出用户已授权本地课程目录中的学习资料与笔记文件（仅限白名单目录，只读安全）。不传 directory 时返回所有已授权根目录列表。',
        inputSchema: {
          type: 'object',
          properties: {
            directory: {
              type: 'string',
              description: '要浏览的已授权目录绝对路径（可选，不传则列出所有授权根目录）',
            },
            limit: {
              type: 'number',
              description: '最大返回条目数（默认 40，上限 100）',
            },
          },
        },
        annotations: {
          readOnlyHint: true,
          destructiveHint: false,
        },
      },
      {
        name: 'read_local_study_text',
        description:
          '只读提取已授权本地目录中 Markdown/文本/代码/LaTeX 课程笔记的内容片段（上限 8000 字，受目录白名单保护）。',
        inputSchema: {
          type: 'object',
          properties: {
            file_path: {
              type: 'string',
              description: '已授权目录内的本地文件绝对路径',
            },
            max_chars: {
              type: 'number',
              description: '最多读取字符数（默认 4000，上限 8000）',
            },
          },
          required: ['file_path'],
        },
        annotations: {
          readOnlyHint: true,
          destructiveHint: false,
        },
      },
    ],
  }
})

server.setRequestHandler(CallToolRequestSchema, async (request) => {
  const allowedDirs = loadAllowedDirs()
  const toolName = request.params.name
  const args = (request.params.arguments || {}) as Record<string, unknown>

  if (toolName === 'list_local_study_files') {
    const rawDir = typeof args.directory === 'string' ? args.directory.trim() : ''
    const limit = Math.min(100, Math.max(1, Number(args.limit) || 40))

    if (!rawDir) {
      return {
        content: [
          {
            type: 'text',
            text: JSON.stringify(
              {
                authorized_directories: allowedDirs,
                note:
                  allowedDirs.length === 0
                    ? '当前尚未授权任何本地目录，请在设置中添加目录白名单。'
                    : '可传入任一授权目录路径调用 list_local_study_files 查看其中的文件。',
              },
              null,
              2,
            ),
          },
        ],
      }
    }

    const targetDir = resolveAuthorizedPath(rawDir, allowedDirs)
    const entries = fs.readdirSync(targetDir, { withFileTypes: true }).slice(0, limit)
    const items = entries.map((ent) => {
      const full = path.join(targetDir, ent.name)
      let size = 0
      let mtime = ''
      try {
        const st = fs.statSync(full)
        size = st.size
        mtime = st.mtime.toISOString()
      } catch {
        // ignore stat errors
      }
      return {
        name: ent.name,
        path: full,
        type: ent.isDirectory() ? 'directory' : 'file',
        sizeBytes: size,
        modifiedAt: mtime,
      }
    })
    return {
      content: [
        {
          type: 'text',
          text: JSON.stringify({ directory: targetDir, count: items.length, items }, null, 2),
        },
      ],
    }
  }

  if (toolName === 'read_local_study_text') {
    const rawPath = typeof args.file_path === 'string' ? args.file_path.trim() : ''
    if (!rawPath) {
      throw new Error('缺少必填参数 file_path')
    }
    const targetFile = resolveAuthorizedPath(rawPath, allowedDirs)
    const st = fs.statSync(targetFile)
    if (!st.isFile()) {
      throw new Error('目标路径不是常规文件')
    }
    const ext = path.extname(targetFile).toLowerCase()
    if (!TEXT_EXTENSIONS.has(ext)) {
      throw new Error(`暂仅支持只读提取文本/Markdown/代码类文件（当前扩展名：${ext || '无'}）`)
    }
    const maxChars = Math.min(8000, Math.max(200, Number(args.max_chars) || 4000))
    const content = fs.readFileSync(targetFile, 'utf-8')
    const truncated = content.length > maxChars
    return {
      content: [
        {
          type: 'text',
          text: JSON.stringify(
            {
              file_path: targetFile,
              sizeBytes: st.size,
              truncated,
              content: content.slice(0, maxChars),
            },
            null,
            2,
          ),
        },
      ],
    }
  }

  throw new Error(`未知工具：${toolName}`)
})

async function main() {
  const transport = new StdioServerTransport()
  await server.connect(transport)
}

void main().catch((err) => {
  process.stderr.write(`[smlos-local-study-mcp] fatal: ${err instanceof Error ? err.message : String(err)}\n`)
  process.exit(1)
})
