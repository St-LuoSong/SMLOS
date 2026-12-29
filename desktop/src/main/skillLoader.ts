import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { shell } from 'electron'
import { loadDesktopConfig, saveDesktopConfig } from './configStore'

export interface LocalSkillManifest {
  id: string
  name: string
  command: string
  description: string
  instructions: string
  allowedTools: string[]
  tags: string[]
  mode: 'agent' | 'rag'
  source: 'local'
  filePath: string
  enabled: boolean
}

export interface LocalSkillsSnapshot {
  skillsDir: string
  skills: LocalSkillManifest[]
  disabledSkillIds: string[]
}

export function getDefaultSkillsDir(): string {
  return path.join(os.homedir(), '.smlos', 'skills')
}

function unquoteYaml(raw: string): string {
  const s = raw.trim()
  if ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith("'") && s.endsWith("'"))) {
    return s.slice(1, -1).trim()
  }
  return s
}

function parseInlineArray(raw: string): string[] {
  const trimmed = raw.trim()
  if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) return []
  return trimmed
    .slice(1, -1)
    .split(',')
    .map((item) => unquoteYaml(item))
    .filter(Boolean)
}

/**
 * 零外部依赖的 SKILL.md YAML Frontmatter 解析器（兼容 Claude Code / Antigravity / OpenClaw 规范）。
 */
export function parseSkillMarkdown(
  rawText: string,
  fallbackId: string,
  filePath: string,
  enabled: boolean,
): LocalSkillManifest | null {
  const normalized = rawText.replace(/\r\n/g, '\n').trim()
  if (!normalized) return null

  const meta: Record<string, string | string[]> = {}
  let body = normalized

  if (normalized.startsWith('---\n')) {
    const closeIdx = normalized.indexOf('\n---', 4)
    if (closeIdx > 0) {
      const fmRaw = normalized.slice(4, closeIdx)
      body = normalized.slice(closeIdx + 4).replace(/^\n+/, '').trim()
      let currentListKey: string | null = null

      for (const rawLine of fmRaw.split('\n')) {
        const line = rawLine.trimEnd()
        const trimmed = line.trim()
        if (!trimmed || trimmed.startsWith('#')) continue

        if (/^\s*-\s+/.test(line) && currentListKey) {
          const itemVal = unquoteYaml(trimmed.replace(/^-\s+/, ''))
          if (itemVal) {
            const existing = Array.isArray(meta[currentListKey]) ? (meta[currentListKey] as string[]) : []
            existing.push(itemVal)
            meta[currentListKey] = existing
          }
          continue
        }

        const colonIdx = trimmed.indexOf(':')
        if (colonIdx <= 0) {
          currentListKey = null
          continue
        }
        const key = trimmed.slice(0, colonIdx).trim().toLowerCase().replace(/-/g, '_')
        const valRaw = trimmed.slice(colonIdx + 1).trim()
        if (!valRaw) {
          meta[key] = []
          currentListKey = key
        } else if (valRaw.startsWith('[') && valRaw.endsWith(']')) {
          meta[key] = parseInlineArray(valRaw)
          currentListKey = null
        } else {
          meta[key] = unquoteYaml(valRaw)
          currentListKey = null
        }
      }
    }
  }

  const rawId = typeof meta.id === 'string' && meta.id ? meta.id : fallbackId
  const safeId = rawId
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^-+|-+$/g, '') || fallbackId
  const name = (typeof meta.name === 'string' && meta.name) || safeId
  const commandRaw = (typeof meta.command === 'string' && meta.command) || safeId
  const command = commandRaw.replace(/^\/+/, '').replace(/\s+/g, '-').toLowerCase()
  const description =
    (typeof meta.description === 'string' && meta.description) ||
    body.split('\n').find((l) => l.trim() && !l.startsWith('#'))?.trim().slice(0, 140) ||
    '自定义本地学习技能'
  const allowedTools = Array.isArray(meta.allowed_tools)
    ? meta.allowed_tools
    : typeof meta.allowed_tools === 'string' && meta.allowed_tools
      ? meta.allowed_tools.split(',').map((s) => s.trim()).filter(Boolean)
      : []
  const tags = Array.isArray(meta.tags)
    ? meta.tags
    : typeof meta.tags === 'string' && meta.tags
      ? meta.tags.split(',').map((s) => s.trim()).filter(Boolean)
      : ['本地 SKILL']
  const modeVal = typeof meta.mode === 'string' ? meta.mode.toLowerCase() : 'agent'
  const mode: 'agent' | 'rag' = modeVal === 'rag' ? 'rag' : 'agent'

  return {
    id: safeId,
    name,
    command,
    description,
    instructions: body.slice(0, 6000),
    allowedTools,
    tags,
    mode,
    source: 'local',
    filePath,
    enabled,
  }
}

function scanDirectoryForSkills(dir: string, disabledSet: Set<string>, out: Map<string, LocalSkillManifest>): void {
  if (!dir || !fs.existsSync(dir)) return
  let entries: fs.Dirent[]
  try {
    entries = fs.readdirSync(dir, { withFileTypes: true })
  } catch {
    return
  }
  for (const entry of entries) {
    if (!entry.isDirectory()) continue
    const skillMd = path.join(dir, entry.name, 'SKILL.md')
    if (!fs.existsSync(skillMd)) continue
    try {
      const content = fs.readFileSync(skillMd, 'utf-8')
      const parsed = parseSkillMarkdown(content, entry.name, skillMd, !disabledSet.has(entry.name))
      if (parsed) {
        parsed.enabled = !disabledSet.has(parsed.id)
        out.set(parsed.id, parsed)
      }
    } catch {
      // skip unreadable skill file
    }
  }
}

export function listLocalSkillsSnapshot(): LocalSkillsSnapshot {
  const cfg = loadDesktopConfig()
  const disabledSet = new Set(cfg.disabledSkillIds ?? [])
  const defaultDir = getDefaultSkillsDir()
  const collected = new Map<string, LocalSkillManifest>()

  scanDirectoryForSkills(defaultDir, disabledSet, collected)
  for (const extra of cfg.extraSkillDirs ?? []) {
    scanDirectoryForSkills(extra, disabledSet, collected)
  }

  return {
    skillsDir: defaultDir,
    skills: Array.from(collected.values()).sort((a, b) => a.name.localeCompare(b.name)),
    disabledSkillIds: Array.from(disabledSet),
  }
}

export function toggleSkillEnabled(skillId: string, enabled: boolean): LocalSkillsSnapshot {
  const cfg = loadDesktopConfig()
  const disabled = new Set(cfg.disabledSkillIds ?? [])
  if (enabled) {
    disabled.delete(skillId)
  } else {
    disabled.add(skillId)
  }
  saveDesktopConfig({ disabledSkillIds: Array.from(disabled) })
  return listLocalSkillsSnapshot()
}

export async function openSkillsDirectory(): Promise<string> {
  const dir = getDefaultSkillsDir()
  fs.mkdirSync(dir, { recursive: true })
  await shell.openPath(dir)
  return dir
}

export function createSampleSkill(): LocalSkillsSnapshot {
  const dir = getDefaultSkillsDir()
  const sampleDir = path.join(dir, 'paper-precision-reader')
  const sampleFile = path.join(sampleDir, 'SKILL.md')
  fs.mkdirSync(sampleDir, { recursive: true })
  if (!fs.existsSync(sampleFile)) {
    const template = `---
name: 论文精读拆解师
command: paper-read
description: 按「核心问题 → 方法创新 → 实验结论 → 可复现要点」四段式精读课程论文或技术报告
mode: agent
allowed_tools:
  - search_kb_hybrid
  - read_kb_outline
  - create_kb_note
tags:
  - 论文精读
  - 示例 SKILL
---

# 论文精读拆解规范

1. 先调用 \`search_kb_hybrid\` 或 \`read_kb_outline\` 检索目标知识库中的论文原文片段，严禁脱离材料臆造数据。
2. 输出严格按以下 4 个部分组织，并保留 \`[1]\` 编号引用：
   - **研究动机与痛点**：一句话说清要解决什么问题；
   - **核心方法与架构**：拆解关键公式、模块或算法流程；
   - **实验验证与局限**：总结主要指标对比与作者提到的不足；
   - **考前/面试速记卡**：提炼 3 条可直接背诵的核心要点。
3. 若用户要求沉淀为笔记，汇总完素材后发起 \`create_kb_note\`（经用户确认后写入）。
`
    fs.writeFileSync(sampleFile, template, 'utf-8')
  }
  return listLocalSkillsSnapshot()
}
