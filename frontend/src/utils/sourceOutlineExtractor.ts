/**
 * 原件真实结构目录提取器（DOCX / Markdown）：
 * - 严守「仅展示原件真实结构目录，不暴露后台 RAG 切片文本」原则；
 * - 统一输出兼容 PdfOutlineNode 的多级嵌套树（title / pageNo / level / anchorId / locationBadge / children）；
 * - 按 contentSha256 在内存中做 LRU 缓存，避免切回大文件时重复全量扫描 XML / Markdown。
 */

export interface SourceOutlineNode {
  title: string
  pageNo: number
  level?: number
  anchorId?: string
  locationBadge?: string
  children: SourceOutlineNode[]
}

export interface FlatOutlineEntry {
  anchorId: string
  title: string
  level: number
  index: number
}

export interface ExtractedOutlineResult {
  tree: SourceOutlineNode[]
  flat: FlatOutlineEntry[]
}

const OUTLINE_CACHE_MAX = 60
const outlineCache = new Map<string, ExtractedOutlineResult>()

function getCachedOutline(key?: string): ExtractedOutlineResult | null {
  if (!key) return null
  const hit = outlineCache.get(key)
  if (!hit) return null
  outlineCache.delete(key)
  outlineCache.set(key, hit)
  return hit
}

function setCachedOutline(key: string | undefined, value: ExtractedOutlineResult): void {
  if (!key) return
  if (outlineCache.size >= OUTLINE_CACHE_MAX) {
    const oldest = outlineCache.keys().next().value
    if (oldest !== undefined) outlineCache.delete(oldest)
  }
  outlineCache.set(key, value)
}

function buildNestedOutlineTree(flat: FlatOutlineEntry[]): SourceOutlineNode[] {
  const roots: SourceOutlineNode[] = []
  const stack: Array<{ level: number; node: SourceOutlineNode }> = []

  for (const item of flat) {
    const node: SourceOutlineNode = {
      title: item.title,
      pageNo: item.index,
      level: item.level,
      anchorId: item.anchorId,
      locationBadge: `H${item.level}`,
      children: [],
    }
    while (stack.length > 0 && stack[stack.length - 1].level >= item.level) {
      stack.pop()
    }
    if (stack.length === 0) {
      roots.push(node)
    } else {
      stack[stack.length - 1].node.children.push(node)
    }
    stack.push({ level: item.level, node })
  }
  return roots
}

function stripInlineMdForHeading(raw: string): string {
  return raw
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/(\*\*|__|\*|_|~~|==)/g, '')
    .replace(/\s+#+\s*$/, '')
    .replace(/\s+/g, ' ')
    .trim()
}

function slugifyHeading(title: string): string {
  const base = title
    .toLowerCase()
    .replace(/[^\u4e00-\u9fffa-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 36)
  return base || 'sec'
}

/**
 * 解析 Markdown 原生目录树：
 * - 严格维护围栏代码块状态机（``` / ~~~），彻底跳过代码块中的 # 注释行；
 * - 同时支持 ATX（# ~ ######）与 Setext（=== / ---）标题；
 * - 对重名标题自动附加唯一序号后缀，保证 anchorId 精准跳转不冲突。
 */
export function extractMarkdownOutline(
  source: string,
  cacheKey?: string,
): ExtractedOutlineResult {
  const fullKey = cacheKey ? `md:${cacheKey}` : undefined
  const cached = getCachedOutline(fullKey)
  if (cached) return cached

  const lines = (source || '').replace(/\r\n/g, '\n').split('\n')
  const flat: FlatOutlineEntry[] = []
  const slugCounts = new Map<string, number>()

  let inFence = false
  let fenceChar = ''
  let fenceLen = 0

  const pushHeading = (rawTitle: string, level: number) => {
    const title = stripInlineMdForHeading(rawTitle)
    if (!title) return
    const safeLevel = Math.max(1, Math.min(6, level))
    const slug = slugifyHeading(title)
    const count = (slugCounts.get(slug) || 0) + 1
    slugCounts.set(slug, count)
    const anchorId = count === 1 ? `md-h-${slug}` : `md-h-${slug}-${count}`
    flat.push({
      anchorId,
      title,
      level: safeLevel,
      index: flat.length + 1,
    })
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const trimmed = line.trim()

    // 围栏代码块状态机（``` 或 ~~~）
    const fenceMatch = trimmed.match(/^(`{3,}|~{3,})/)
    if (fenceMatch) {
      const marker = fenceMatch[1]
      if (!inFence) {
        inFence = true
        fenceChar = marker[0]
        fenceLen = marker.length
        continue
      }
      if (marker[0] === fenceChar && marker.length >= fenceLen && trimmed === marker) {
        inFence = false
        fenceChar = ''
        fenceLen = 0
        continue
      }
    }
    if (inFence) continue

    // 1. 标准 ATX 标题（# ~ ######）
    const atx = trimmed.match(/^(#{1,6})\s+(.+)$/)
    if (atx) {
      pushHeading(atx[2], atx[1].length)
      continue
    }

    // 2. Setext 标题（下一行全为 === 或 ---，且当前行非列表/引用/表格/分隔线）
    if (
      trimmed &&
      i + 1 < lines.length &&
      !/^([-*+]\s|\d+\.\s|>|\||---+|===+|\*\*\*+)/.test(trimmed)
    ) {
      const nextTrimmed = lines[i + 1].trim()
      if (/^={3,}$/.test(nextTrimmed)) {
        pushHeading(trimmed, 1)
        i += 1
        continue
      }
      if (/^-{3,}$/.test(nextTrimmed) && !trimmed.includes('|')) {
        pushHeading(trimmed, 2)
        i += 1
        continue
      }
    }
  }

  const result: ExtractedOutlineResult = {
    tree: buildNestedOutlineTree(flat),
    flat,
  }
  setCachedOutline(fullKey, result)
  return result
}

const HEADING_STYLE_NAME_RE = /^(?:heading|标题)\s*([1-6])$/i
const HEADING_STYLE_ID_RE = /^(?:heading|toc|标题)\s*([1-6])$/i
const HEURISTIC_CHAPTER_RE =
  /^(?:第[一二三四五六七八九十百千万\d]+[章节篇部分讲]|附\s*录\s*[A-Z\d]?|\d+(?:\.\d+){0,3}\s+\S|[一二三四五六七八九十]+[、.]\s*\S)/
const SENTENCE_END_RE = /[。！？；，,.;!?：:]$/

interface DocxParagraphInfo {
  text: string
  styleId: string
  directOutlineLvl: number | null
  bold: boolean
  fontSizeHalfPt: number | null
  inTable: boolean
}

function parseStyleHeadingLevels(stylesXml: string): Map<string, number> {
  const parser = new DOMParser()
  const doc = parser.parseFromString(stylesXml, 'application/xml')
  const styles = doc.getElementsByTagNameNS('*', 'style')

  const metaById = new Map<
    string,
    { name: string; basedOn: string; directLvl: number | null }
  >()

  for (let i = 0; i < styles.length; i++) {
    const s = styles[i]
    const styleId = s.getAttribute('w:styleId') || s.getAttribute('styleId') || ''
    if (!styleId) continue
    const nameEl = s.getElementsByTagNameNS('*', 'name')[0]
    const basedOnEl = s.getElementsByTagNameNS('*', 'basedOn')[0]
    const outlineEl = s.getElementsByTagNameNS('*', 'outlineLvl')[0]

    const name = nameEl?.getAttribute('w:val') || nameEl?.getAttribute('val') || ''
    const basedOn = basedOnEl?.getAttribute('w:val') || basedOnEl?.getAttribute('val') || ''
    const rawLvl = outlineEl?.getAttribute('w:val') ?? outlineEl?.getAttribute('val')
    let directLvl: number | null = null
    if (rawLvl !== null && rawLvl !== undefined && /^\d+$/.test(rawLvl)) {
      const n = Number(rawLvl)
      if (n >= 0 && n <= 5) directLvl = n + 1
    }
    if (directLvl === null) {
      const mName = name.trim().match(HEADING_STYLE_NAME_RE)
      if (mName) directLvl = Number(mName[1])
      else {
        const mId = styleId.trim().match(HEADING_STYLE_ID_RE)
        if (mId) directLvl = Number(mId[1])
        else if (/^[1-6]$/.test(styleId.trim())) directLvl = Number(styleId.trim())
      }
    }
    metaById.set(styleId, { name, basedOn, directLvl })
  }

  const resolved = new Map<string, number>()
  for (const [id] of metaById) {
    let cur: string | undefined = id
    let guard = 0
    while (cur && guard++ < 10) {
      const m = metaById.get(cur)
      if (!m) break
      if (m.directLvl !== null) {
        resolved.set(id, m.directLvl)
        break
      }
      cur = m.basedOn
    }
  }
  return resolved
}

function inferHeuristicLevel(text: string): number {
  if (/^第[一二三四五六七八九十百千万\d]+[篇部章]/.test(text) || /^附\s*录/.test(text)) return 1
  if (/^[一二三四五六七八九十]+[、.]\s*/.test(text)) return 1
  const numMatch = text.match(/^(\d+(?:\.\d+){0,3})\s+/)
  if (numMatch) {
    const depth = numMatch[1].split('.').length
    return Math.max(1, Math.min(4, depth))
  }
  return 2
}

/**
 * 解析 DOCX 原生结构目录：
 * 1. 优先读取 Word 原生 Heading 1~6 样式（含样式继承链）与 XML outlineLvl；
 * 2. 若文档几乎未设规范样式（原生标题 < 2 条），启用轻量章节编号 + 加粗/大字号启发式兜底，
 *    严格过滤表格内段落与长句，避免正文误判为目录；
 * 3. 构建多级嵌套目录树并按 SHA-256 缓存。
 */
export async function extractDocxOutlineFromBuffer(
  arrayBuffer: ArrayBuffer,
  cacheKey?: string,
): Promise<ExtractedOutlineResult> {
  const fullKey = cacheKey ? `docx:${cacheKey}` : undefined
  const cached = getCachedOutline(fullKey)
  if (cached) return cached

  try {
    const JSZipMod: any = await import('jszip')
    const JSZip = JSZipMod.default || JSZipMod
    const zip = await JSZip.loadAsync(arrayBuffer)
    const docEntry = zip.files['word/document.xml']
    if (!docEntry) {
      return { tree: [], flat: [] }
    }

    const stylesEntry = zip.files['word/styles.xml']
    const styleLevels = stylesEntry
      ? parseStyleHeadingLevels(await stylesEntry.async('string'))
      : new Map<string, number>()

    const docXml = await docEntry.async('string')
    const parser = new DOMParser()
    const doc = parser.parseFromString(docXml, 'application/xml')
    const pNodes = doc.getElementsByTagNameNS('*', 'p')

    const paragraphs: DocxParagraphInfo[] = []
    const fontSizes: number[] = []

    for (let i = 0; i < pNodes.length; i++) {
      const p = pNodes[i]
      // 跳过表格内段落，避免把表格字段误识别为章节标题
      let inTable = false
      let parent: Node | null = p.parentNode
      while (parent && parent.nodeType === 1) {
        const local = (parent as Element).localName?.toLowerCase()
        if (local === 'tc' || local === 'tbl') {
          inTable = true
          break
        }
        parent = parent.parentNode
      }

      const textParts: string[] = []
      const tNodes = p.getElementsByTagNameNS('*', 't')
      for (let j = 0; j < tNodes.length; j++) {
        const val = tNodes[j].textContent || ''
        if (val) textParts.push(val)
      }
      const text = textParts.join('').replace(/\s+/g, ' ').trim()
      if (!text) continue

      let styleId = ''
      let directOutlineLvl: number | null = null
      let bold = false
      let maxSz: number | null = null

      const pPr = Array.from(p.childNodes).find(
        (n) => n.nodeType === 1 && (n as Element).localName === 'pPr',
      ) as Element | undefined

      if (pPr) {
        const pStyleEl = pPr.getElementsByTagNameNS('*', 'pStyle')[0]
        styleId = pStyleEl?.getAttribute('w:val') || pStyleEl?.getAttribute('val') || ''
        const olEl = pPr.getElementsByTagNameNS('*', 'outlineLvl')[0]
        const olVal = olEl?.getAttribute('w:val') ?? olEl?.getAttribute('val')
        if (olVal !== null && olVal !== undefined && /^\d+$/.test(olVal)) {
          const n = Number(olVal)
          if (n >= 0 && n <= 5) directOutlineLvl = n + 1
        }
      }

      const rNodes = p.getElementsByTagNameNS('*', 'r')
      for (let r = 0; r < rNodes.length; r++) {
        const rPr = rNodes[r].getElementsByTagNameNS('*', 'rPr')[0]
        if (!rPr) continue
        const bEl = rPr.getElementsByTagNameNS('*', 'b')[0]
        if (bEl) {
          const bVal = bEl.getAttribute('w:val') ?? bEl.getAttribute('val')
          if (bVal !== '0' && bVal !== 'false') bold = true
        }
        const szEl = rPr.getElementsByTagNameNS('*', 'sz')[0]
        const szVal = szEl?.getAttribute('w:val') ?? szEl?.getAttribute('val')
        if (szVal && /^\d+$/.test(szVal)) {
          const num = Number(szVal)
          if (num > 0 && (maxSz === null || num > maxSz)) maxSz = num
        }
      }
      if (!inTable && maxSz !== null && text.length >= 12) {
        fontSizes.push(maxSz)
      }

      paragraphs.push({ text, styleId, directOutlineLvl, bold, fontSizeHalfPt: maxSz, inTable })
    }

    // 1. 优先提取 Word 原生 Heading 样式与 XML outlineLvl
    const nativeFlat: FlatOutlineEntry[] = []
    for (const p of paragraphs) {
      if (p.inTable) continue
      const lvl = p.directOutlineLvl ?? styleLevels.get(p.styleId) ?? null
      if (lvl !== null && lvl >= 1 && lvl <= 6 && p.text.length <= 120) {
        nativeFlat.push({
          anchorId: `docx-h-${nativeFlat.length + 1}`,
          title: p.text,
          level: lvl,
          index: nativeFlat.length + 1,
        })
      }
    }

    let finalFlat = nativeFlat

    // 2. 若文档未规范使用 Word 标题样式（原生提取不足 2 条），启用轻量启发式兜底
    if (finalFlat.length < 2) {
      fontSizes.sort((a, b) => a - b)
      const medianBodySz = fontSizes.length > 0 ? fontSizes[Math.floor(fontSizes.length / 2)] : 21
      const heuristicFlat: FlatOutlineEntry[] = []
      for (const p of paragraphs) {
        if (p.inTable) continue
        if (p.text.length < 2 || p.text.length > 48) continue
        if (SENTENCE_END_RE.test(p.text)) continue
        const looksNumbered = HEURISTIC_CHAPTER_RE.test(p.text)
        const isLargerFont = p.fontSizeHalfPt !== null && p.fontSizeHalfPt >= medianBodySz + 3
        if ((looksNumbered && (p.bold || isLargerFont || p.text.length <= 30)) || (isLargerFont && p.bold)) {
          heuristicFlat.push({
            anchorId: `docx-h-${heuristicFlat.length + 1}`,
            title: p.text,
            level: inferHeuristicLevel(p.text),
            index: heuristicFlat.length + 1,
          })
          if (heuristicFlat.length >= 80) break
        }
      }
      if (heuristicFlat.length > finalFlat.length) {
        finalFlat = heuristicFlat
      }
    }

    const result: ExtractedOutlineResult = {
      tree: buildNestedOutlineTree(finalFlat),
      flat: finalFlat,
    }
    setCachedOutline(fullKey, result)
    return result
  } catch {
    return { tree: [], flat: [] }
  }
}
