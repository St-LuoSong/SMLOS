import type { PptxSlideOutlineItem } from '@/services/knowledge'
import type { AggregatedDoc } from '@/utils/knowledgeDocAggregator'

export type NativeDocFormat = 'RICH_TEXT' | 'SPREADSHEET' | 'SLIDE_DECK' | 'MINDMAP' | 'FLOWCHART'

/* ============================================================================
 * 1. 思维导图（MINDMAP / simple-mind-map）数据结构与双向转换
 * ============================================================================ */

export interface MindmapNode {
  data: {
    text: string
    expand?: boolean
    note?: string
    tag?: string[]
    [key: string]: unknown
  }
  children: MindmapNode[]
}

export type MindmapLayoutType =
  | 'logicalStructure'
  | 'mindMap'
  | 'organizationStructure'
  | 'catalogOrganization'
  | 'fishbone'

export interface MindmapDocJson {
  layout: MindmapLayoutType
  theme: string
  root: MindmapNode
}

export function buildBlankMindmapDoc(title = '中心主题'): MindmapDocJson {
  return {
    layout: 'logicalStructure',
    theme: 'default',
    root: {
      data: { text: title || '中心主题' },
      children: [
        { data: { text: '核心分支 1' }, children: [{ data: { text: '关键要点 1.1' }, children: [] }] },
        { data: { text: '核心分支 2' }, children: [{ data: { text: '关键要点 2.1' }, children: [] }] },
        { data: { text: '核心分支 3' }, children: [] },
      ],
    },
  }
}

function sanitizeMindNode(raw: any, fallbackText = '未命名节点'): MindmapNode {
  const text = String(raw?.data?.text ?? raw?.text ?? fallbackText).trim() || fallbackText
  const childrenRaw = Array.isArray(raw?.children) ? raw.children : []
  return {
    data: {
      ...(raw?.data && typeof raw.data === 'object' ? raw.data : {}),
      text,
    },
    children: childrenRaw.map((c: any) => sanitizeMindNode(c, '子节点')),
  }
}

export function normalizeMindmapDoc(raw: unknown, fallbackTitle = '中心主题'): MindmapDocJson {
  if (!raw || typeof raw !== 'object') {
    return buildBlankMindmapDoc(fallbackTitle)
  }
  const obj = raw as Record<string, any>
  const validLayouts: MindmapLayoutType[] = [
    'logicalStructure',
    'mindMap',
    'organizationStructure',
    'catalogOrganization',
    'fishbone',
  ]
  const layout = validLayouts.includes(obj.layout) ? (obj.layout as MindmapLayoutType) : 'logicalStructure'
  const theme = typeof obj.theme === 'string' && obj.theme.trim() ? obj.theme.trim() : 'default'
  if (obj.root && typeof obj.root === 'object') {
    return {
      layout,
      theme,
      root: sanitizeMindNode(obj.root, fallbackTitle),
    }
  }
  if (obj.data && typeof obj.data === 'object') {
    return {
      layout,
      theme,
      root: sanitizeMindNode(obj, fallbackTitle),
    }
  }
  return buildBlankMindmapDoc(fallbackTitle)
}

function stripHtmlTags(text: string): string {
  return text
    .replace(/<br\s*\/?>/gi, ' ')
    .replace(/<[^>]+>/g, '')
    .replace(/&nbsp;/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
}

/**
 * 将思维导图树提取为干净的层级 Markdown，供保存后自动增量同步 Qdrant 向量检索。
 */
export function extractMindmapMarkdown(doc: MindmapDocJson, fallbackTitle = '思维导图'): string {
  const rootText = stripHtmlTags(doc.root?.data?.text || fallbackTitle) || fallbackTitle
  const lines: string[] = [`# ${rootText}`, '']

  const walk = (node: MindmapNode, depth: number) => {
    const label = stripHtmlTags(node.data?.text || '')
    const note = typeof node.data?.note === 'string' ? node.data.note.trim() : ''
    if (depth === 1) {
      lines.push(`## ${label || '核心分支'}`)
      if (note) lines.push(`> ${note}`)
    } else if (depth >= 2) {
      const indent = '  '.repeat(depth - 2)
      lines.push(`${indent}- ${label || '子节点'}${note ? `（${note}）` : ''}`)
    }
    for (const child of node.children || []) {
      walk(child, depth + 1)
    }
    if (depth === 1) lines.push('')
  }

  for (const child of doc.root?.children || []) {
    walk(child, 1)
  }
  return lines.join('\n').trim() + '\n'
}

/**
 * 将 Markdown 标题 / 缩进列表转为标准 simple-mind-map 树，支持从 AI 对话/大纲一键导入导图。
 */
export function markdownToMindmapRoot(markdown: string, fallbackRootTitle = '思维导图'): MindmapNode {
  const rawLines = markdown
    .split(/\r?\n/)
    .map((l) => l.replace(/\t/g, '  '))
    .filter((l) => l.trim().length > 0)

  let rootTitle = fallbackRootTitle
  const root: MindmapNode = { data: { text: rootTitle }, children: [] }
  const stack: Array<{ level: number; node: MindmapNode }> = [{ level: -1, node: root }]

  for (const line of rawLines) {
    const trimmed = line.trim()
    const headingMatch = trimmed.match(/^(#{1,6})\s+(.+)$/)
    if (headingMatch) {
      const hLevel = headingMatch[1].length
      const text = headingMatch[2].replace(/\*\*/g, '').trim()
      if (hLevel === 1 && root.children.length === 0 && root.data.text === fallbackRootTitle) {
        root.data.text = text
        continue
      }
      const depth = Math.max(0, hLevel - 2)
      const newNode: MindmapNode = { data: { text }, children: [] }
      while (stack.length > 1 && stack[stack.length - 1].level >= depth) {
        stack.pop()
      }
      stack[stack.length - 1].node.children.push(newNode)
      stack.push({ level: depth, node: newNode })
      continue
    }

    const listMatch = line.match(/^(\s*)[-*•+]\s+(.+)$/) || line.match(/^(\s*)\d+[.)]\s+(.+)$/)
    if (listMatch) {
      const indentSpaces = listMatch[1].length
      const text = listMatch[2].replace(/\*\*/g, '').trim()
      const depth = Math.floor(indentSpaces / 2) + 1
      const newNode: MindmapNode = { data: { text }, children: [] }
      while (stack.length > 1 && stack[stack.length - 1].level >= depth) {
        stack.pop()
      }
      stack[stack.length - 1].node.children.push(newNode)
      stack.push({ level: depth, node: newNode })
    }
  }

  if (root.children.length === 0) {
    return buildBlankMindmapDoc(root.data.text).root
  }
  return root
}

/**
 * 将文档去重聚合结果直接转换为原生可编辑 MINDMAP 文档 JSON（供 KnowledgeMindmapDialog 一键落库）。
 */
export function aggregatedDocToMindmapJson(doc: AggregatedDoc): MindmapDocJson {
  const rootTitle = doc.filename.replace(/\.[^.]+$/, '') || doc.filename
  const children: MindmapNode[] = []
  let currentGroup: MindmapNode | null = null

  for (const sec of doc.sections.slice(0, 120)) {
    const label = sec.pageRangeLabel ? `${sec.title} (${sec.pageRangeLabel})` : sec.title
    if (sec.level === 1 || !currentGroup) {
      currentGroup = { data: { text: label }, children: [] }
      children.push(currentGroup)
    } else if (sec.level === 2) {
      currentGroup.children.push({ data: { text: label }, children: [] })
    } else {
      const parentL2 = currentGroup.children[currentGroup.children.length - 1]
      if (parentL2) {
        parentL2.children.push({ data: { text: label }, children: [] })
      } else {
        currentGroup.children.push({ data: { text: label }, children: [] })
      }
    }
  }

  return {
    layout: 'logicalStructure',
    theme: 'default',
    root: {
      data: { text: rootTitle },
      children: children.length > 0 ? children : buildBlankMindmapDoc(rootTitle).root.children,
    },
  }
}

/* ============================================================================
 * 2. 自由流程图（FLOWCHART / @vue-flow/core）数据结构与转换
 * ============================================================================ */

export type FlowNodeKind = 'start' | 'process' | 'decision' | 'data' | 'note' | 'end'
export type FlowNodeColor = 'indigo' | 'sky' | 'emerald' | 'amber' | 'violet' | 'rose'

export interface FlowNodeItem {
  id: string
  type: 'smlos'
  position: { x: number; y: number }
  data: {
    label: string
    description?: string
    kind: FlowNodeKind
    color: FlowNodeColor
  }
}

export interface FlowEdgeItem {
  id: string
  source: string
  target: string
  label?: string
  animated?: boolean
}

export interface FlowchartDocJson {
  nodes: FlowNodeItem[]
  edges: FlowEdgeItem[]
  viewport?: { x: number; y: number; zoom: number }
}

export function buildBlankFlowchartDoc(title = '开始节点'): FlowchartDocJson {
  return {
    nodes: [
      {
        id: 'n-1',
        type: 'smlos',
        position: { x: 240, y: 50 },
        data: { label: title || '开始节点', description: '点击节点可在右侧面板编辑文本与类型', kind: 'start', color: 'indigo' },
      },
      {
        id: 'n-2',
        type: 'smlos',
        position: { x: 240, y: 190 },
        data: { label: '核心处理步骤', description: '从底部圆点拖拽即可连接其他节点', kind: 'process', color: 'sky' },
      },
      {
        id: 'n-3',
        type: 'smlos',
        position: { x: 240, y: 330 },
        data: { label: '结果输出', description: '完成流程闭环', kind: 'end', color: 'emerald' },
      },
    ],
    edges: [
      { id: 'e-1', source: 'n-1', target: 'n-2', label: '进入', animated: false },
      { id: 'e-2', source: 'n-2', target: 'n-3', label: '完成', animated: false },
    ],
    viewport: { x: 0, y: 0, zoom: 1 },
  }
}

export function normalizeFlowchartDoc(raw: unknown, fallbackTitle = '流程图'): FlowchartDocJson {
  if (!raw || typeof raw !== 'object') {
    return buildBlankFlowchartDoc(fallbackTitle)
  }
  const obj = raw as Record<string, any>
  const nodesRaw = Array.isArray(obj.nodes) ? obj.nodes : []
  const edgesRaw = Array.isArray(obj.edges) ? obj.edges : []
  if (nodesRaw.length === 0) {
    return buildBlankFlowchartDoc(fallbackTitle)
  }
  const nodes: FlowNodeItem[] = nodesRaw.map((n: any, idx: number) => ({
    id: String(n?.id || `n-${idx + 1}`),
    type: 'smlos',
    position: {
      x: Number.isFinite(Number(n?.position?.x)) ? Number(n.position.x) : 120 + (idx % 3) * 220,
      y: Number.isFinite(Number(n?.position?.y)) ? Number(n.position.y) : 60 + Math.floor(idx / 3) * 140,
    },
    data: {
      label: String(n?.data?.label || n?.label || `节点 ${idx + 1}`),
      description: typeof n?.data?.description === 'string' ? n.data.description : '',
      kind: (['start', 'process', 'decision', 'data', 'note', 'end'].includes(n?.data?.kind)
        ? n.data.kind
        : 'process') as FlowNodeKind,
      color: (['indigo', 'sky', 'emerald', 'amber', 'violet', 'rose'].includes(n?.data?.color)
        ? n.data.color
        : 'indigo') as FlowNodeColor,
    },
  }))
  const nodeIdSet = new Set(nodes.map((n) => n.id))
  const edges: FlowEdgeItem[] = edgesRaw
    .filter((e: any) => e && nodeIdSet.has(String(e.source)) && nodeIdSet.has(String(e.target)))
    .map((e: any, idx: number) => ({
      id: String(e.id || `e-${idx + 1}`),
      source: String(e.source),
      target: String(e.target),
      label: typeof e.label === 'string' ? e.label : '',
      animated: Boolean(e.animated),
    }))
  return {
    nodes,
    edges,
    viewport: obj.viewport && typeof obj.viewport === 'object' ? obj.viewport : { x: 0, y: 0, zoom: 1 },
  }
}

export function extractFlowchartMarkdown(doc: FlowchartDocJson, title = '流程图'): string {
  const lines: string[] = [`# ${title}`, '', '## 节点清单']
  const labelMap = new Map<string, string>()
  for (const n of doc.nodes) {
    labelMap.set(n.id, n.data.label)
    const desc = n.data.description?.trim() ? `：${n.data.description.trim()}` : ''
    lines.push(`- **${n.data.label}** [${n.data.kind}]${desc}`)
  }
  if (doc.edges.length > 0) {
    lines.push('', '## 流向与连接关系')
    for (const e of doc.edges) {
      const from = labelMap.get(e.source) || e.source
      const to = labelMap.get(e.target) || e.target
      const edgeLbl = e.label?.trim() ? ` --[${e.label.trim()}]--> ` : ' -> '
      lines.push(`- ${from}${edgeLbl}${to}`)
    }
  }
  return lines.join('\n').trim() + '\n'
}

/* ============================================================================
 * 3. 卡片式轻演示文稿（SLIDE_DECK）数据结构与转换
 * ============================================================================ */

export type SlideLayoutKind = 'cover' | 'bullets' | 'two_column' | 'formula' | 'summary'
export type SlideDeckTheme = 'academic_handout' | 'modern_tech' | 'fresh_study' | 'minimal_dark'

export interface SlideCardItem {
  id: string
  layout: SlideLayoutKind
  title: string
  subtitle: string
  bullets: string[]
  formula: string
  imageUrl: string
  leftTitle: string
  leftBullets: string[]
  rightTitle: string
  rightBullets: string[]
  speakerNotes: string
}

export interface SlideDeckDocJson {
  theme: SlideDeckTheme
  aspectRatio: '16:9'
  slides: SlideCardItem[]
}

export function createEmptySlideCard(layout: SlideLayoutKind = 'bullets', index = 1): SlideCardItem {
  return {
    id: `slide-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    layout,
    title: layout === 'cover' ? '演示文稿封面标题' : layout === 'summary' ? '核心总结与 Q&A' : `第 ${index} 页核心主题`,
    subtitle: layout === 'cover' ? '汇报人 · 课程名称 · 日期' : '填写本页核心结论或副标题',
    bullets: layout === 'two_column' ? [] : ['第一条核心要点', '第二条核心要点', '第三条核心要点'],
    formula: layout === 'formula' ? 'E = mc^2' : '',
    imageUrl: '',
    leftTitle: layout === 'two_column' ? '方案 A / 传统视角' : '',
    leftBullets: layout === 'two_column' ? ['要点 1', '要点 2'] : [],
    rightTitle: layout === 'two_column' ? '方案 B / 改进视角' : '',
    rightBullets: layout === 'two_column' ? ['优势 1', '优势 2'] : [],
    speakerNotes: '',
  }
}

export function buildBlankSlideDeckDoc(title = '未命名演示文稿'): SlideDeckDocJson {
  return {
    theme: 'academic_handout',
    aspectRatio: '16:9',
    slides: [
      {
        id: 's-1',
        layout: 'cover',
        title: title || '未命名演示文稿',
        subtitle: '课程专题分享 · SMLOS 卡片式演示文稿',
        bullets: ['支持 5 种结构化版式卡片', '支持全屏演示与一键导出真 .pptx'],
        formula: '',
        imageUrl: '',
        leftTitle: '',
        leftBullets: [],
        rightTitle: '',
        rightBullets: [],
        speakerNotes: '',
      },
      {
        id: 's-2',
        layout: 'bullets',
        title: '核心要点梳理',
        subtitle: '点击右侧面板随时调整版式与内容',
        bullets: ['核心概念与问题背景', '关键方法与技术路径', '实证结果与复盘总结'],
        formula: '',
        imageUrl: '',
        leftTitle: '',
        leftBullets: [],
        rightTitle: '',
        rightBullets: [],
        speakerNotes: '',
      },
    ],
  }
}

export function normalizeSlideDeckDoc(raw: unknown, fallbackTitle = '演示文稿'): SlideDeckDocJson {
  if (!raw || typeof raw !== 'object') {
    return buildBlankSlideDeckDoc(fallbackTitle)
  }
  const obj = raw as Record<string, any>
  const validThemes: SlideDeckTheme[] = ['academic_handout', 'modern_tech', 'fresh_study', 'minimal_dark']
  const theme: SlideDeckTheme = validThemes.includes(obj.theme) ? obj.theme : 'academic_handout'
  const slidesRaw = Array.isArray(obj.slides) ? obj.slides : []
  if (slidesRaw.length === 0) {
    return buildBlankSlideDeckDoc(fallbackTitle)
  }
  const validLayouts: SlideLayoutKind[] = ['cover', 'bullets', 'two_column', 'formula', 'summary']
  const slides: SlideCardItem[] = slidesRaw.map((s: any, idx: number) => ({
    id: String(s?.id || `s-${idx + 1}`),
    layout: (validLayouts.includes(s?.layout) ? s.layout : 'bullets') as SlideLayoutKind,
    title: String(s?.title || `第 ${idx + 1} 页`),
    subtitle: String(s?.subtitle || ''),
    bullets: Array.isArray(s?.bullets) ? s.bullets.map((b: any) => String(b)) : [],
    formula: String(s?.formula || ''),
    imageUrl: String(s?.imageUrl || s?.image_url || ''),
    leftTitle: String(s?.leftTitle || s?.left_title || ''),
    leftBullets: Array.isArray(s?.leftBullets ?? s?.left_bullets)
      ? (s.leftBullets ?? s.left_bullets).map((b: any) => String(b))
      : [],
    rightTitle: String(s?.rightTitle || s?.right_title || ''),
    rightBullets: Array.isArray(s?.rightBullets ?? s?.right_bullets)
      ? (s.rightBullets ?? s.right_bullets).map((b: any) => String(b))
      : [],
    speakerNotes: String(s?.speakerNotes || s?.speaker_notes || ''),
  }))
  return {
    theme,
    aspectRatio: '16:9',
    slides,
  }
}

export function extractSlideDeckMarkdown(doc: SlideDeckDocJson, fallbackTitle = '演示文稿'): string {
  const lines: string[] = [`# ${fallbackTitle}`, '']
  doc.slides.forEach((s, idx) => {
    lines.push(`## ${idx + 1}. ${s.title}`)
    if (s.subtitle.trim()) lines.push(`*${s.subtitle.trim()}*`)
    if (s.layout === 'two_column') {
      if (s.leftTitle.trim() || s.leftBullets.length > 0) {
        lines.push(`### ${s.leftTitle.trim() || '左侧内容'}`)
        s.leftBullets.filter((b) => b.trim()).forEach((b) => lines.push(`- ${b.trim()}`))
      }
      if (s.rightTitle.trim() || s.rightBullets.length > 0) {
        lines.push(`### ${s.rightTitle.trim() || '右侧内容'}`)
        s.rightBullets.filter((b) => b.trim()).forEach((b) => lines.push(`- ${b.trim()}`))
      }
    } else {
      s.bullets.filter((b) => b.trim()).forEach((b) => lines.push(`- ${b.trim()}`))
    }
    if (s.formula.trim()) {
      lines.push('', `$$${s.formula.trim()}$$`, '')
    }
    if (s.speakerNotes.trim()) {
      lines.push(`> 演讲备注：${s.speakerNotes.trim()}`)
    }
    lines.push('')
  })
  return lines.join('\n').trim() + '\n'
}

export function slideDeckToExportSlides(doc: SlideDeckDocJson): PptxSlideOutlineItem[] {
  return doc.slides.map((s, idx) => ({
    slideNo: idx + 1,
    layout: s.layout,
    title: s.title.trim() || `第 ${idx + 1} 页`,
    subtitle: s.subtitle.trim(),
    bullets: s.bullets.map((b) => b.trim()).filter(Boolean),
    formula: s.formula.trim(),
    imageUrl: s.imageUrl.trim() || undefined,
    leftTitle: s.leftTitle.trim() || undefined,
    leftBullets: s.leftBullets.map((b) => b.trim()).filter(Boolean),
    rightTitle: s.rightTitle.trim() || undefined,
    rightBullets: s.rightBullets.map((b) => b.trim()).filter(Boolean),
    speakerNotes: s.speakerNotes.trim(),
  }))
}
