import { getDesktopBridge, type LocalSkillManifest } from '@/utils/desktop'
import type { ActiveSkillPayload } from './agent'

/**
 * SMLOS 统一 SKILL 适配接口与 / 快捷命令注册表（ADR-026）。
 * 兼容标准 SKILL.md（YAML Frontmatter + Markdown 指令正文 + allowed_tools），
 * 同时支持：
 *   1. 内置学习领域 Skills（开箱即用）；
 *   2. 桌面端 ~/.smlos/skills/<dir>/SKILL.md 本地热加载 Skills；
 *   3. 未来扩展的云端/插件 SkillAdapter 挂载。
 */
export interface SkillDefinition {
  id: string
  name: string
  command: string
  description: string
  instructions: string
  allowedTools: string[]
  tags: string[]
  mode: 'agent' | 'rag'
  source: 'builtin' | 'local'
  filePath?: string
  enabled: boolean
  defaultPromptHint?: string
}

export interface SlashCommandItem {
  id: string
  command: string
  label: string
  description: string
  kind: 'action' | 'skill'
  mode?: 'agent' | 'rag'
  badge: string
  skill?: SkillDefinition
  defaultGoal?: string
}

export interface SkillAdapter {
  readonly source: 'builtin' | 'local'
  loadSkills(): Promise<SkillDefinition[]>
}

const DISABLED_SKILLS_LS_KEY = 'smlos-disabled-skill-ids'

export const BUILTIN_SKILLS: ReadonlyArray<Omit<SkillDefinition, 'enabled'>> = [
  {
    id: 'exam-coach',
    name: '错题诊断与智能出卷',
    command: 'quiz',
    description: '扫描历史错题与薄弱知识点，经你确认后生成专项巩固练习卷',
    mode: 'agent',
    source: 'builtin',
    tags: ['内置 SKILL', '组卷'],
    allowedTools: [
      'query_mistake_book',
      'get_learning_diagnosis',
      'list_exam_templates',
      'search_kb_hybrid',
      'generate_targeted_exam',
    ],
    defaultPromptHint: '分析我近期错题并按薄弱点出一套专项巩固卷',
    instructions: [
      '1. 先调用 `query_mistake_book` 与 `get_learning_diagnosis` 获取真实薄弱知识点与高频错因；必要时调用 `list_exam_templates` 查看已有试卷模板。',
      '2. 输出清晰的薄弱点归因清单（附对应知识点与错题频率），然后向用户发起 `generate_targeted_exam` 写入审批请求。',
      '3. 严禁泄露任何未交卷试题的标准答案或评分细则。',
    ].join('\n'),
  },
  {
    id: 'mindmap-architect',
    name: '课程知识脑图架构师',
    command: 'mindmap',
    description: '基于课程知识库目录与核心片段，构建结构化三层思维导图文档',
    mode: 'agent',
    source: 'builtin',
    tags: ['内置 SKILL', '脑图'],
    allowedTools: ['list_user_kbs', 'read_kb_outline', 'search_kb_hybrid', 'create_kb_mindmap'],
    defaultPromptHint: '梳理当前课程知识库的核心概念并生成一份结构化思维导图',
    instructions: [
      '1. 优先调用 `read_kb_outline` 和 `search_kb_hybrid` 获取真实章节结构与核心概念定义。',
      '2. 组织为不超过 3~4 层的清晰逻辑树（主干章节 → 核心概念 → 关键公式/对比点），调用 `create_kb_mindmap` 经用户审批后落库。',
      '3. 回答中标明导图涵盖的章节范围与 `[1]` 编号出处。',
    ].join('\n'),
  },
  {
    id: 'exam-notes',
    name: '考前核心笔记精炼师',
    command: 'note',
    description: '将课程重点、公式推导与易混点沉淀为结构化复习笔记（支持 LaTeX）',
    mode: 'agent',
    source: 'builtin',
    tags: ['内置 SKILL', '笔记'],
    allowedTools: ['list_user_kbs', 'read_kb_outline', 'search_kb_hybrid', 'create_kb_note'],
    defaultPromptHint: '结合课程资料整理一份考前速记与易错公式总结笔记',
    instructions: [
      '1. 先通过 `search_kb_hybrid` 检索教材原文与公式细节，保留准确引用编号 `[1]`。',
      '2. 笔记结构遵循「核心定义 → 关键公式与条件 → 高频易混辨析 → 3 条速记口诀」。',
      '3. 整理完成后调用 `create_kb_note` 提交人工审批写入当前知识库。',
    ].join('\n'),
  },
  {
    id: 'feynman-tutor',
    name: '费曼学习法导师',
    command: 'feynman',
    description: '用直觉类比 + 渐进式反问帮你彻底讲透复杂概念与定理',
    mode: 'agent',
    source: 'builtin',
    tags: ['内置 SKILL', '深学'],
    allowedTools: ['search_kb_hybrid', 'read_kb_outline', 'save_learner_memory'],
    defaultPromptHint: '用费曼学习法由浅入深讲透这个核心概念，并给我 2 个自测追问',
    instructions: [
      '1. 若关联了知识库，先用 `search_kb_hybrid` 核对教材准确定义，杜绝概念偏差。',
      '2. 讲解严格按四步展开：① 一句话白话类比；② 严谨定义与核心机理；③ 常见误区反例；④ 2 个启发式自测小问题检验理解。',
      '3. 若发现明确的知识盲区，可在取得确认后调用 `save_learner_memory` 记录薄弱点。',
    ].join('\n'),
  },
  {
    id: 'vocab-booster',
    name: '学情与英语词库体检',
    command: 'vocab',
    description: '汇总到期复习单词、学习连续天数与薄弱科目，定制今日 30 分钟计划',
    mode: 'agent',
    source: 'builtin',
    tags: ['内置 SKILL', '英语'],
    allowedTools: ['get_learning_diagnosis', 'get_vocab_due_summary', 'add_words_to_vocab_book'],
    defaultPromptHint: '检查我的到期英语词汇和近期学习数据，制定今日 30 分钟高效复习计划',
    instructions: [
      '1. 并行或依次调用 `get_vocab_due_summary` 与 `get_learning_diagnosis` 获取真实到期词汇与学习统计。',
      '2. 输出简洁可执行的时间分块计划（背词复盘 + 薄弱点巩固），如用户提供专业生词可提交 `add_words_to_vocab_book` 审批入本。',
    ].join('\n'),
  },
]

function readDisabledFromLocalStorage(): Set<string> {
  if (typeof window === 'undefined') return new Set()
  try {
    const raw = localStorage.getItem(DISABLED_SKILLS_LS_KEY)
    if (!raw) return new Set()
    const arr = JSON.parse(raw)
    return new Set(Array.isArray(arr) ? arr.map((x) => String(x)) : [])
  } catch {
    return new Set()
  }
}

function writeDisabledToLocalStorage(ids: Set<string>): void {
  if (typeof window === 'undefined') return
  try {
    localStorage.setItem(DISABLED_SKILLS_LS_KEY, JSON.stringify(Array.from(ids)))
  } catch {
    // ignore storage errors
  }
}

export interface LoadedSkillsState {
  skills: SkillDefinition[]
  skillsDir: string
}

export async function loadAllSkills(forceReload = false): Promise<LoadedSkillsState> {
  const bridge = getDesktopBridge()
  let localSkills: LocalSkillManifest[] = []
  let skillsDir = '~/.smlos/skills'
  let disabledSet = readDisabledFromLocalStorage()

  if (bridge) {
    try {
      const snap = forceReload ? await bridge.reloadLocalSkills() : await bridge.listLocalSkills()
      localSkills = snap.skills || []
      skillsDir = snap.skillsDir || skillsDir
      disabledSet = new Set(snap.disabledSkillIds || [])
      writeDisabledToLocalStorage(disabledSet)
    } catch {
      // fallback gracefully to builtin skills
    }
  }

  const merged = new Map<string, SkillDefinition>()
  for (const b of BUILTIN_SKILLS) {
    merged.set(b.id, {
      ...b,
      enabled: !disabledSet.has(b.id),
    })
  }
  for (const loc of localSkills) {
    merged.set(loc.id, {
      id: loc.id,
      name: loc.name,
      command: loc.command,
      description: loc.description,
      instructions: loc.instructions,
      allowedTools: loc.allowedTools || [],
      tags: loc.tags?.length ? loc.tags : ['本地 SKILL'],
      mode: loc.mode === 'rag' ? 'rag' : 'agent',
      source: 'local',
      filePath: loc.filePath,
      enabled: !disabledSet.has(loc.id),
    })
  }

  return {
    skills: Array.from(merged.values()),
    skillsDir,
  }
}

export async function setSkillEnabledState(skillId: string, enabled: boolean): Promise<LoadedSkillsState> {
  const bridge = getDesktopBridge()
  if (bridge) {
    try {
      const snap = await bridge.toggleLocalSkill(skillId, enabled)
      const disabledSet = new Set(snap.disabledSkillIds || [])
      writeDisabledToLocalStorage(disabledSet)
      return loadAllSkills(false)
    } catch {
      // fall through to localStorage fallback
    }
  }
  const disabledSet = readDisabledFromLocalStorage()
  if (enabled) disabledSet.delete(skillId)
  else disabledSet.add(skillId)
  writeDisabledToLocalStorage(disabledSet)
  return loadAllSkills(false)
}

export function toActiveSkillPayload(skill: SkillDefinition | null | undefined): ActiveSkillPayload | null {
  if (!skill) return null
  return {
    id: skill.id,
    name: skill.name,
    description: skill.description,
    instructions: skill.instructions,
    allowedTools: skill.allowedTools,
    source: skill.source,
  }
}

/**
 * 构建输入框 `/` 快捷命令列表（统一内置动作命令 + 全部已启用 SKILL）。
 */
export function buildSlashCommands(skills: SkillDefinition[]): SlashCommandItem[] {
  const items: SlashCommandItem[] = []
  const seenCmds = new Set<string>()

  // 1. 已启用的 SKILL（本地 SKILL 优先展示在最前面，便于用户直观感知扩展生效）
  const orderedSkills = [...skills]
    .filter((s) => s.enabled)
    .sort((a, b) => {
      if (a.source !== b.source) return a.source === 'local' ? -1 : 1
      return a.name.localeCompare(b.name)
    })

  for (const s of orderedSkills) {
    const cmd = s.command.replace(/^\/+/, '').toLowerCase()
    if (!cmd || seenCmds.has(cmd)) continue
    seenCmds.add(cmd)
    items.push({
      id: `skill:${s.id}`,
      command: cmd,
      label: s.name,
      description: s.description,
      kind: 'skill',
      mode: s.mode,
      badge: s.source === 'local' ? '本地 SKILL' : 'SKILL',
      skill: s,
      defaultGoal: s.defaultPromptHint || `使用技能「${s.name}」完成当前学习任务`,
    })
  }

  // 2. 内置快捷操作命令
  const builtinActions: SlashCommandItem[] = [
    {
      id: 'action:review',
      command: 'review',
      label: '学情与薄弱点复盘',
      description: '综合分析近期答题正确率、错题分布与复习建议',
      kind: 'action',
      mode: 'agent',
      badge: '快捷命令',
      defaultGoal: '请诊断我近期的学习情况与薄弱知识点，并给出具体的复习优先级建议',
    },
    {
      id: 'action:rag',
      command: 'rag',
      label: '切换至快速知识库问答',
      description: '切到轻量直答模式，支持快速检索页码引用',
      kind: 'action',
      mode: 'rag',
      badge: '模式',
    },
    {
      id: 'action:agent',
      command: 'agent',
      label: '切换至自主 Agent 模式',
      description: '开启多步规划、工具调用、人工审批与成果交付',
      kind: 'action',
      mode: 'agent',
      badge: '模式',
    },
    {
      id: 'action:clear',
      command: 'clear',
      label: '开启新对话任务',
      description: '清空当前草稿与活动上下文，回到全新智学工作台',
      kind: 'action',
      badge: '动作',
    },
  ]

  for (const act of builtinActions) {
    if (!seenCmds.has(act.command)) {
      seenCmds.add(act.command)
      items.push(act)
    }
  }

  return items
}
