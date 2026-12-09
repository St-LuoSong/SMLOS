/**
 * 知识库文档前端清洗、PDF 原始目录噪声过滤、同名连续切片合并与整文连贯流聚合引擎。
 * 无需修改后端 /api/v1/knowledge-bases/{kbId}/nodes 契约，在前端完成：
 * 1. 按原件分组 + 按 sortOrder / 页码排序拼接为连续整文；
 * 2. 合并相邻相同标题的碎片切片（消除左侧重复同名节点刷屏）；
 * 3. 自动识别并折叠 PDF 原始目录页（密集点线 ...... 182 / 纯页码索引）；
 * 4. 保留每个切片的 chunkId / pageNo / locationLabel 锚点用于 RAG 溯源与段落级 AI 交互；
 * 5. 支持编辑态 Markdown 标题实时同步大纲、学习状态与重点本本地持久化。
 */
import type { FileChunkItem, KbNodeItem, KbSourceFileItem } from '@/services/knowledge'

export type SectionStudyStatus = 'UNREAD' | 'READING' | 'MASTERED'

export interface DocChunkItem {
  chunkId: string
  nodeId: string
  chunkIndex: number
  title: string
  rawMarkdown: string
  cleanedMarkdown: string
  fileId: string
  filename: string
  pageNo: number | null
  locationLabel: string
  wordCount: number
  userEdited: boolean
  sourceFileRemoved: boolean
}

export interface DocSection {
  id: string
  anchorChunkId: string
  title: string
  normalizedTitle: string
  level: 1 | 2 | 3
  chunks: DocChunkItem[]
  pageStart: number | null
  pageEnd: number | null
  pageRangeLabel: string
  wordCount: number
  userEdited: boolean
  sourceFileRemoved: boolean
}

export interface AggregatedDoc {
  docKey: string
  fileId: string | null
  rootNodeId: string | null
  filename: string
  fileExt: string
  pageCount: number | null
  fileSizeBytes: number
  stage1Status: string
  stage2Status: string
  sourceFileRemoved: boolean
  sections: DocSection[]
  filteredTocChunks: DocChunkItem[]
  filteredTocPageCount: number
  totalChunks: number
  deduplicatedSectionCount: number
  wordCount: number
  readingMinutes: number
  takeaways: string[]
  coreTheme: string
}

export interface EditableOutlineHeading {
  id: string
  title: string
  level: 1 | 2 | 3
  lineIndex: number
}

export interface KbHighlightBookmark {
  id: string
  kbId: string
  docKey: string
  filename: string
  sectionId: string
  sectionTitle: string
  chunkId: string
  pageNo: number | null
  locationLabel: string
  excerpt: string
  createdAt: string
}

export interface LocalDocDraft {
  markdown: string
  html?: string
  updatedAt: string
}

/** 规范化标题用于连续切片去重比较 */
export function normalizeSectionTitle(raw: string): string {
  return (raw || '')
    .replace(/^#{1,6}\s+/, '')
    .replace(/\s+/g, ' ')
    .replace(/[（(]\s*(续|cont\.?|continued|part\s*\d+)\s*[)）]$/i, '')
    .replace(/[\s·•—\-:：]+$/, '')
    .trim()
    .toLowerCase()
}

/** 清理用于展示的标题（去除前导 # 号与多余空白） */
export function cleanDisplayTitle(raw: string): string {
  const cleaned = (raw || '')
    .replace(/^#{1,6}\s+/, '')
    .replace(/\s+/g, ' ')
    .trim()
  return cleaned || '未命名章节'
}

/** 统计中英文有效字数 */
export function countReadableWords(text: string): number {
  if (!text) return 0
  const plain = text
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/[#>*`_\-|]/g, ' ')
    .trim()
  if (!plain) return 0
  const cjkCount = (plain.match(/[\u4e00-\u9fa5]/g) || []).length
  const latinWords = plain
    .replace(/[\u4e00-\u9fa5]/g, ' ')
    .split(/\s+/)
    .filter((w) => /[a-zA-Z0-9]/.test(w)).length
  return cjkCount + latinWords
}

/** 格式化字数（如 28.5k 字 / 1,240 字） */
export function formatWordCount(count: number): string {
  if (count >= 10000) {
    return `${(count / 1000).toFixed(1)}k`
  }
  if (count >= 1000) {
    return `${(count / 1000).toFixed(1)}k`
  }
  return String(count)
}

/**
 * 精准识别 PDF 原始目录页 / 索引页噪声切片：
 * 严格要求包含连续点线（如 ...... 182 / ······ 24 / . . . . .），绝不误伤正常章节正文。
 */
export function isTocNoiseChunk(title: string, content: string): boolean {
  const raw = (content || '').trim()
  if (!raw) return false

  // 1. 强信号：密集点线（至少出现 2 处连续点线，如 ...... / ······ / ……… / . . . . .）
  const dotLeaderMatches =
    raw.match(/(\.{5,}|·{5,}|…{3,}|_{8,}|(?:\.\s){4,}|(?:·\s){4,})/g) || []
  if (dotLeaderMatches.length >= 2) {
    return true
  }

  // 2. 单条及以上「点线 + 页码」目录行占比检查
  const lines = raw
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean)
  if (lines.length === 0) return false

  let leaderPageLines = 0
  for (const line of lines) {
    if (/(\.{4,}|·{4,}|…{2,}|(?:\.\s){4,})\s*[ivxlcdm\d]{1,5}$/i.test(line)) {
      leaderPageLines++
    }
  }
  if (leaderPageLines >= 2 && leaderPageLines / lines.length >= 0.3) {
    return true
  }

  const normTitle = normalizeSectionTitle(title)
  const titleLooksLikeToc = /^(目录|目\s*录|contents|table of contents|图目录|表目录)$/.test(
    normTitle,
  )
  return titleLooksLikeToc && dotLeaderMatches.length >= 1
}

/**
 * 去除正文中与章节标题重复渲染的首行冗余标题，避免连续阅读出现双标题
 */
export function stripDuplicateLeadingHeading(sectionTitle: string, markdown: string): string {
  if (!markdown) return ''
  const normSection = normalizeSectionTitle(sectionTitle)
  if (!normSection) return markdown.trim()

  const lines = markdown.replace(/\r\n/g, '\n').split('\n')
  let firstNonEmptyIdx = -1
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].trim()) {
      firstNonEmptyIdx = i
      break
    }
  }
  if (firstNonEmptyIdx === -1) return ''

  const firstLine = lines[firstNonEmptyIdx].trim()
  const normFirst = normalizeSectionTitle(firstLine)
  if (
    normFirst === normSection ||
    (firstLine.startsWith('#') &&
      (normFirst.includes(normSection) || normSection.includes(normFirst)) &&
      Math.abs(normFirst.length - normSection.length) <= 6)
  ) {
    lines.splice(firstNonEmptyIdx, 1)
    return lines.join('\n').trim()
  }
  return markdown.trim()
}

/**
 * 根据章节编号与语义启发式推断大纲层级（H1 / H2 / H3）
 */
export function inferHeadingLevel(title: string, depthHint = 0): 1 | 2 | 3 {
  const t = cleanDisplayTitle(title)
  if (
    /^第\s*[一二三四五六七八九十百零\d]+\s*[章篇部讲]/.test(t) ||
    /^(chapter|part|unit|module)\s+\d+/i.test(t) ||
    /^[一二三四五六七八九十]+[、.]\s*/.test(t)
  ) {
    return 1
  }
  if (/^\d+\.\d+\.\d+[\s.、]/.test(t)) {
    return 3
  }
  if (/^\d+\.\d+[\s.、]/.test(t) || /^第\s*\d+\s*节/.test(t)) {
    return 2
  }
  if (/^\d+[\s、.]+\S/.test(t)) {
    return 1
  }
  if (depthHint <= 1) return 1
  if (depthHint === 2) return 2
  return 3
}

/** 递归拍平一个文档根节点下的全部内容切片节点（保留原有树遍历顺序） */
function flattenDescendantNodes(
  nodes: KbNodeItem[],
  depth = 1,
  out: Array<{ node: KbNodeItem; depth: number }> = [],
): Array<{ node: KbNodeItem; depth: number }> {
  const sorted = [...nodes].sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
  for (const n of sorted) {
    const hasContent = Boolean((n.contentMarkdown || n.summary || '').trim())
    const hasChildren = Boolean(n.children && n.children.length > 0)
    if (hasContent || !hasChildren) {
      out.push({ node: n, depth })
    }
    if (hasChildren) {
      flattenDescendantNodes(n.children, depth + 1, out)
    }
  }
  return out
}

function getFileExt(filename: string, fallback = 'doc'): string {
  const idx = filename.lastIndexOf('.')
  if (idx >= 0 && idx < filename.length - 1) {
    return filename.slice(idx + 1).toLowerCase()
  }
  return fallback.toLowerCase()
}

/** 基于真实聚合正文提取 3 条核心要点与一句导读主题（无伪造内容） */
function extractDocDigest(
  filename: string,
  sections: DocSection[],
): { coreTheme: string; takeaways: string[] } {
  if (sections.length === 0) {
    return {
      coreTheme: `文档「${filename}」尚未提取出正文内容，请等待解析完成或进入编辑模式补充。`,
      takeaways: [],
    }
  }

  const takeaways: string[] = []
  for (const sec of sections) {
    if (takeaways.length >= 3) break
    const combinedText = sec.chunks
      .map((c) => c.cleanedMarkdown)
      .join('\n')
      .replace(/```[\s\S]*?```/g, '')
      .replace(/[#>*`_]/g, '')
      .replace(/\s+/g, ' ')
      .trim()

    if (!combinedText) {
      takeaways.push(`${sec.title}`)
      continue
    }
    // 截取首句作为可读要点
    const sentenceMatch = combinedText.match(/^[^。！？!?.\n]{12,110}[。！？!?.]?/)
    const snippet = sentenceMatch
      ? sentenceMatch[0].trim()
      : combinedText.slice(0, 88).trim() + (combinedText.length > 88 ? '…' : '')
    takeaways.push(`${sec.title}：${snippet}`)
  }

  const firstTitles = sections
    .slice(0, 3)
    .map((s) => s.title)
    .join('、')
  const coreTheme =
    sections.length === 1
      ? `本文聚焦「${sections[0].title}」，已整合为连贯阅读流供沉浸学习与溯源问答。`
      : `全文共去重整合为 ${sections.length} 个核心章节，涵盖「${firstTitles}」${sections.length > 3 ? '等主题' : ''}。`

  return { coreTheme, takeaways }
}

/**
 * 主聚合入口：将后端返回的 outlineTree + files 转为飞书文档阅读模型
 */
export function aggregateKbDocuments(
  outlineTree: KbNodeItem[],
  files: KbSourceFileItem[],
): AggregatedDoc[] {
  const fileById = new Map<string, KbSourceFileItem>()
  const fileByName = new Map<string, KbSourceFileItem>()
  for (const f of files) {
    fileById.set(f.id, f)
    fileByName.set(f.originalFilename, f)
  }

  const matchedFileIds = new Set<string>()
  const docs: AggregatedDoc[] = []

  const sortedRoots = [...outlineTree].sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))

  for (const root of sortedRoots) {
    const anchor = root.sourceAnchors?.[0]
    const matchedFile =
      (anchor?.fileId ? fileById.get(anchor.fileId) : undefined) ||
      fileByName.get(root.title) ||
      undefined
    if (matchedFile) {
      matchedFileIds.add(matchedFile.id)
    }

    const fileId = matchedFile?.id || anchor?.fileId || null
    const filename = matchedFile?.originalFilename || anchor?.filename || root.title
    const docKey = fileId ? `file:${fileId}` : `node:${root.id}`

    // 如果 root 自身没有 children（例如扁平节点或单节点），则把 root 自身作为一个切片
    const rawEntries =
      root.children && root.children.length > 0
        ? flattenDescendantNodes(root.children, 1)
        : [{ node: root, depth: 1 }]

    // 尽量保留原有 sortOrder，若存在明确页码且顺序合理则保持稳定顺序
    const tocChunks: DocChunkItem[] = []
    const contentChunks: Array<{ chunk: DocChunkItem; depth: number }> = []

    rawEntries.forEach(({ node, depth }, idx) => {
      const nodeAnchor = node.sourceAnchors?.[0]
      const rawMd = (node.contentMarkdown || node.summary || '').trim()
      const displayTitle = cleanDisplayTitle(node.title)
      const pageNo = nodeAnchor?.pageNo ?? null
      const locationLabel =
        nodeAnchor?.locationLabel || (pageNo ? `第 ${pageNo} 页` : `片段 ${idx + 1}`)

      const baseChunk: DocChunkItem = {
        chunkId: node.id,
        nodeId: node.id,
        chunkIndex: node.sortOrder ?? idx + 1,
        title: displayTitle,
        rawMarkdown: rawMd,
        cleanedMarkdown: rawMd,
        fileId: nodeAnchor?.fileId || fileId || '',
        filename: nodeAnchor?.filename || filename,
        pageNo,
        locationLabel,
        wordCount: countReadableWords(rawMd),
        userEdited: node.userEdited,
        sourceFileRemoved: node.sourceFileRemoved,
      }

      if (isTocNoiseChunk(displayTitle, rawMd)) {
        tocChunks.push(baseChunk)
      } else {
        contentChunks.push({ chunk: baseChunk, depth })
      }
    })

    // 如果文档全部切片恰好被判定为目录噪声（极端情况如纯目录测试文件），则回退保留，避免页面完全空白
    if (contentChunks.length === 0 && tocChunks.length > 0) {
      while (tocChunks.length > 0) {
        const recovered = tocChunks.shift()!
        contentChunks.push({ chunk: recovered, depth: 1 })
      }
    }

    // 合并相邻同名标题切片 -> 去重章节列表
    const sections: DocSection[] = []
    for (const { chunk, depth } of contentChunks) {
      const normTitle = normalizeSectionTitle(chunk.title)
      const cleanedBody = stripDuplicateLeadingHeading(chunk.title, chunk.rawMarkdown)
      const normalizedChunk: DocChunkItem = {
        ...chunk,
        cleanedMarkdown: cleanedBody || chunk.rawMarkdown,
        wordCount: countReadableWords(cleanedBody || chunk.rawMarkdown),
      }

      const prevSection = sections[sections.length - 1]
      if (prevSection && prevSection.normalizedTitle === normTitle) {
        prevSection.chunks.push(normalizedChunk)
        prevSection.wordCount += normalizedChunk.wordCount
        prevSection.userEdited = prevSection.userEdited || normalizedChunk.userEdited
        prevSection.sourceFileRemoved =
          prevSection.sourceFileRemoved && normalizedChunk.sourceFileRemoved
        if (normalizedChunk.pageNo !== null) {
          prevSection.pageStart =
            prevSection.pageStart === null
              ? normalizedChunk.pageNo
              : Math.min(prevSection.pageStart, normalizedChunk.pageNo)
          prevSection.pageEnd =
            prevSection.pageEnd === null
              ? normalizedChunk.pageNo
              : Math.max(prevSection.pageEnd, normalizedChunk.pageNo)
          prevSection.pageRangeLabel =
            prevSection.pageStart === prevSection.pageEnd
              ? `第 ${prevSection.pageStart} 页`
              : `第 ${prevSection.pageStart}–${prevSection.pageEnd} 页`
        }
      } else {
        const secIdx = sections.length
        const pageNo = normalizedChunk.pageNo
        sections.push({
          id: `doc-sec-${root.id}-${secIdx}`,
          anchorChunkId: normalizedChunk.chunkId,
          title: chunk.title,
          normalizedTitle: normTitle,
          level: inferHeadingLevel(chunk.title, depth),
          chunks: [normalizedChunk],
          pageStart: pageNo,
          pageEnd: pageNo,
          pageRangeLabel: pageNo ? `第 ${pageNo} 页` : normalizedChunk.locationLabel,
          wordCount: normalizedChunk.wordCount,
          userEdited: normalizedChunk.userEdited,
          sourceFileRemoved: normalizedChunk.sourceFileRemoved,
        })
      }
    }

    // 计算被过滤目录涉及的唯一页数
    const tocPageSet = new Set(tocChunks.map((c) => c.pageNo).filter((p): p is number => p !== null))
    const filteredTocPageCount = tocPageSet.size > 0 ? tocPageSet.size : tocChunks.length

    const totalWordCount = sections.reduce((sum, s) => sum + s.wordCount, 0)
    const { coreTheme, takeaways } = extractDocDigest(filename, sections)

    docs.push({
      docKey,
      fileId,
      rootNodeId: root.id,
      filename,
      fileExt: matchedFile?.fileExt || getFileExt(filename),
      pageCount: matchedFile?.pageCount ?? null,
      fileSizeBytes: matchedFile?.fileSizeBytes ?? 0,
      stage1Status: matchedFile?.stage1Status || (sections.length > 0 ? 'COMPLETED' : 'UPLOADED'),
      stage2Status: matchedFile?.stage2Status || 'PENDING',
      sourceFileRemoved: root.sourceFileRemoved && !matchedFile,
      sections,
      filteredTocChunks: tocChunks,
      filteredTocPageCount,
      totalChunks: contentChunks.length + tocChunks.length,
      deduplicatedSectionCount: sections.length,
      wordCount: totalWordCount,
      readingMinutes: Math.max(1, Math.ceil(totalWordCount / 380)),
      takeaways,
      coreTheme,
    })
  }

  // 把尚未产出目录节点的原件（例如刚上传或解析中）也追加到左侧手风琴树中
  for (const file of files) {
    if (matchedFileIds.has(file.id)) continue
    docs.push({
      docKey: `file:${file.id}`,
      fileId: file.id,
      rootNodeId: null,
      filename: file.originalFilename,
      fileExt: file.fileExt || getFileExt(file.originalFilename),
      pageCount: file.pageCount,
      fileSizeBytes: file.fileSizeBytes,
      stage1Status: file.stage1Status,
      stage2Status: file.stage2Status,
      sourceFileRemoved: false,
      sections: [],
      filteredTocChunks: [],
      filteredTocPageCount: 0,
      totalChunks: 0,
      deduplicatedSectionCount: 0,
      wordCount: 0,
      readingMinutes: 1,
      takeaways: [],
      coreTheme: `原件「${file.originalFilename}」当前处于「${file.stage1Status}」状态，解析完成后将自动生成连贯阅读流。`,
    })
  }

  return docs
}

/**
 * 去除历史回退切片相邻首尾重叠内容（chunk_overlap），避免半截单词重复拼接。
 */
function stripTrailingOverlap(prevText: string, nextText: string): string {
  const prev = prevText.trimEnd()
  const next = nextText.trimStart()
  if (!prev || !next) return nextText
  const maxCheck = Math.min(180, prev.length, next.length)
  for (let len = maxCheck; len >= 18; len--) {
    const suffix = prev.slice(-len)
    if (next.startsWith(suffix)) {
      return next.slice(len).trimStart()
    }
  }
  return nextText
}

/**
 * 仅用于兼容历史上受旧版 max_nodes=24 截断的超大旧 PDF 文档兜底升级；
 * 新版阶段 1 已将无重叠完整结构化正文直接写入 kb_node，默认无需用带 overlap 的 Qdrant 切片覆写阅读流。
 */
export function applyFullChunksToDoc(
  baseDoc: AggregatedDoc,
  fullChunks: FileChunkItem[],
): AggregatedDoc {
  if (!fullChunks || fullChunks.length === 0) {
    return baseDoc
  }

  const sorted = [...fullChunks].sort((a, b) => a.chunkIndex - b.chunkIndex)
  const tocChunks: DocChunkItem[] = []
  const contentChunks: DocChunkItem[] = []
  const fileIdStr = baseDoc.fileId || ''
  const idSeed = baseDoc.fileId || baseDoc.rootNodeId || 'doc'
  let prevRawText = ''

  for (let i = 0; i < sorted.length; i++) {
    const raw = sorted[i]
    const rawOriginal = (raw.text || '').trim()
    if (!rawOriginal) continue
    const rawText = prevRawText ? stripTrailingOverlap(prevRawText, rawOriginal) : rawOriginal
    prevRawText = rawOriginal
    if (!rawText) continue
    const displayTitle = cleanDisplayTitle(
      raw.sectionTitle || raw.locationLabel || (raw.pageNo ? `第 ${raw.pageNo} 页` : `片段 ${i + 1}`),
    )
    const pageNo = raw.pageNo ?? null
    const locationLabel = raw.locationLabel || (pageNo ? `第 ${pageNo} 页` : `片段 ${i + 1}`)
    const item: DocChunkItem = {
      chunkId: raw.chunkId || `${idSeed}-c-${raw.chunkIndex}`,
      nodeId: baseDoc.rootNodeId || raw.chunkId || `${idSeed}-c-${raw.chunkIndex}`,
      chunkIndex: raw.chunkIndex,
      title: displayTitle,
      rawMarkdown: rawText,
      cleanedMarkdown: rawText,
      fileId: fileIdStr,
      filename: baseDoc.filename,
      pageNo,
      locationLabel,
      wordCount: countReadableWords(rawText),
      userEdited: false,
      sourceFileRemoved: baseDoc.sourceFileRemoved,
    }
    if (isTocNoiseChunk(displayTitle, rawText)) {
      tocChunks.push(item)
    } else {
      contentChunks.push(item)
    }
  }

  if (contentChunks.length === 0 && tocChunks.length > 0) {
    while (tocChunks.length > 0) {
      contentChunks.push(tocChunks.shift()!)
    }
  }

  const sections: DocSection[] = []
  for (const chunk of contentChunks) {
    const normTitle = normalizeSectionTitle(chunk.title)
    const cleanedBody = stripDuplicateLeadingHeading(chunk.title, chunk.rawMarkdown)
    const normalizedChunk: DocChunkItem = {
      ...chunk,
      cleanedMarkdown: cleanedBody || chunk.rawMarkdown,
      wordCount: countReadableWords(cleanedBody || chunk.rawMarkdown),
    }
    const prev = sections[sections.length - 1]
    if (prev && prev.normalizedTitle === normTitle) {
      prev.chunks.push(normalizedChunk)
      prev.wordCount += normalizedChunk.wordCount
      if (normalizedChunk.pageNo !== null) {
        prev.pageStart =
          prev.pageStart === null
            ? normalizedChunk.pageNo
            : Math.min(prev.pageStart, normalizedChunk.pageNo)
        prev.pageEnd =
          prev.pageEnd === null
            ? normalizedChunk.pageNo
            : Math.max(prev.pageEnd, normalizedChunk.pageNo)
        prev.pageRangeLabel =
          prev.pageStart === prev.pageEnd
            ? `第 ${prev.pageStart} 页`
            : `第 ${prev.pageStart}–${prev.pageEnd} 页`
      }
    } else {
      const pageNo = normalizedChunk.pageNo
      sections.push({
        id: `doc-sec-${idSeed}-full-${sections.length}`,
        anchorChunkId: normalizedChunk.chunkId,
        title: chunk.title,
        normalizedTitle: normTitle,
        level: inferHeadingLevel(chunk.title, 1),
        chunks: [normalizedChunk],
        pageStart: pageNo,
        pageEnd: pageNo,
        pageRangeLabel: pageNo ? `第 ${pageNo} 页` : normalizedChunk.locationLabel,
        wordCount: normalizedChunk.wordCount,
        userEdited: false,
        sourceFileRemoved: baseDoc.sourceFileRemoved,
      })
    }
  }

  const tocPageSet = new Set(
    tocChunks.map((c) => c.pageNo).filter((p): p is number => p !== null),
  )
  const filteredTocPageCount = tocPageSet.size > 0 ? tocPageSet.size : tocChunks.length
  const totalWordCount = sections.reduce((sum, s) => sum + s.wordCount, 0)
  const { coreTheme, takeaways } = extractDocDigest(baseDoc.filename, sections)

  return {
    ...baseDoc,
    sections,
    filteredTocChunks: tocChunks,
    filteredTocPageCount,
    totalChunks: contentChunks.length + tocChunks.length,
    deduplicatedSectionCount: sections.length,
    wordCount: totalWordCount,
    readingMinutes: Math.max(1, Math.ceil(totalWordCount / 380)),
    coreTheme,
    takeaways,
  }
}

/** 将聚合后的整篇文档序列化为连贯 Markdown，供飞书式内联编辑器使用 */
export function serializeDocToMarkdown(doc: AggregatedDoc): string {
  if (doc.sections.length === 0) {
    return `# ${doc.filename}\n\n在此输入或粘贴文档内容，输入 \`/\` 可唤起快捷排版与 AI 辅助指令。\n`
  }
  const parts: string[] = []
  for (const sec of doc.sections) {
    const hashes = '#'.repeat(sec.level)
    parts.push(`${hashes} ${sec.title}`)
    const body = sec.chunks
      .map((c) => c.cleanedMarkdown.trim())
      .filter(Boolean)
      .join('\n\n')
    if (body) {
      parts.push(body)
    }
  }
  return parts.join('\n\n')
}

/** 从编辑中的 Markdown 实时解析 H1~H3 大纲树（用于左侧大纲实时同步） */
export function parseOutlineFromMarkdown(markdown: string): EditableOutlineHeading[] {
  const lines = (markdown || '').replace(/\r\n/g, '\n').split('\n')
  const headings: EditableOutlineHeading[] = []
  let inCodeFence = false

  lines.forEach((rawLine, lineIndex) => {
    const trimmed = rawLine.trim()
    if (trimmed.startsWith('```')) {
      inCodeFence = !inCodeFence
      return
    }
    if (inCodeFence) return
    const match = trimmed.match(/^(#{1,3})\s+(.+)$/)
    if (match) {
      const level = Math.min(3, Math.max(1, match[1].length)) as 1 | 2 | 3
      const title = cleanDisplayTitle(match[2])
      headings.push({
        id: `edit-h-${lineIndex}-${headings.length}`,
        title,
        level,
        lineIndex,
      })
    }
  })
  return headings
}

/* ============================================================================
 * 本地阅读状态、重点本与草稿持久化（按 kbId 隔离，刷新不丢失）
 * ============================================================================ */

const STUDY_STATUS_PREFIX = 'smlos_kb_study_status_v1_'
const HIGHLIGHTS_PREFIX = 'smlos_kb_highlights_v1_'
const DRAFTS_PREFIX = 'smlos_kb_doc_drafts_v1_'
const AI_DIGEST_PREFIX = 'smlos_kb_ai_digest_v1_'

export function loadStudyStatusMap(kbId: string): Record<string, SectionStudyStatus> {
  if (typeof window === 'undefined' || !kbId) return {}
  try {
    const raw = window.localStorage.getItem(`${STUDY_STATUS_PREFIX}${kbId}`)
    return raw ? (JSON.parse(raw) as Record<string, SectionStudyStatus>) : {}
  } catch {
    return {}
  }
}

export function saveStudyStatusMap(kbId: string, map: Record<string, SectionStudyStatus>): void {
  if (typeof window === 'undefined' || !kbId) return
  try {
    window.localStorage.setItem(`${STUDY_STATUS_PREFIX}${kbId}`, JSON.stringify(map))
  } catch {
    // ignore quota error
  }
}

export function loadKbHighlights(kbId: string): KbHighlightBookmark[] {
  if (typeof window === 'undefined' || !kbId) return []
  try {
    const raw = window.localStorage.getItem(`${HIGHLIGHTS_PREFIX}${kbId}`)
    return raw ? (JSON.parse(raw) as KbHighlightBookmark[]) : []
  } catch {
    return []
  }
}

export function saveKbHighlights(kbId: string, items: KbHighlightBookmark[]): void {
  if (typeof window === 'undefined' || !kbId) return
  try {
    window.localStorage.setItem(`${HIGHLIGHTS_PREFIX}${kbId}`, JSON.stringify(items))
  } catch {
    // ignore quota error
  }
}

export function loadLocalDocDrafts(kbId: string): Record<string, LocalDocDraft> {
  if (typeof window === 'undefined' || !kbId) return {}
  try {
    const raw = window.localStorage.getItem(`${DRAFTS_PREFIX}${kbId}`)
    return raw ? (JSON.parse(raw) as Record<string, LocalDocDraft>) : {}
  } catch {
    return {}
  }
}

export function saveLocalDocDrafts(kbId: string, drafts: Record<string, LocalDocDraft>): void {
  if (typeof window === 'undefined' || !kbId) return
  try {
    window.localStorage.setItem(`${DRAFTS_PREFIX}${kbId}`, JSON.stringify(drafts))
  } catch {
    // ignore quota error
  }
}

export function loadAiDigestCache(
  kbId: string,
): Record<string, { coreTheme: string; takeaways: string[]; updatedAt: string }> {
  if (typeof window === 'undefined' || !kbId) return {}
  try {
    const raw = window.localStorage.getItem(`${AI_DIGEST_PREFIX}${kbId}`)
    return raw
      ? (JSON.parse(raw) as Record<
          string,
          { coreTheme: string; takeaways: string[]; updatedAt: string }
        >)
      : {}
  } catch {
    return {}
  }
}

export function saveAiDigestCache(
  kbId: string,
  cache: Record<string, { coreTheme: string; takeaways: string[]; updatedAt: string }>,
): void {
  if (typeof window === 'undefined' || !kbId) return
  try {
    window.localStorage.setItem(`${AI_DIGEST_PREFIX}${kbId}`, JSON.stringify(cache))
  } catch {
    // ignore quota error
  }
}
