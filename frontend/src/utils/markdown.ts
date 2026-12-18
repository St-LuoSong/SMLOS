import DOMPurify, { type Config as DomPurifyConfig } from 'dompurify'
import katex from 'katex'
import hljs from 'highlight.js/lib/core'
import bash from 'highlight.js/lib/languages/bash'
import c from 'highlight.js/lib/languages/c'
import cpp from 'highlight.js/lib/languages/cpp'
import css from 'highlight.js/lib/languages/css'
import diff from 'highlight.js/lib/languages/diff'
import go from 'highlight.js/lib/languages/go'
import java from 'highlight.js/lib/languages/java'
import javascript from 'highlight.js/lib/languages/javascript'
import json from 'highlight.js/lib/languages/json'
import markdownLang from 'highlight.js/lib/languages/markdown'
import plaintext from 'highlight.js/lib/languages/plaintext'
import python from 'highlight.js/lib/languages/python'
import rust from 'highlight.js/lib/languages/rust'
import shell from 'highlight.js/lib/languages/shell'
import sql from 'highlight.js/lib/languages/sql'
import typescript from 'highlight.js/lib/languages/typescript'
import xml from 'highlight.js/lib/languages/xml'
import yaml from 'highlight.js/lib/languages/yaml'

hljs.registerLanguage('python', python)
hljs.registerLanguage('py', python)
hljs.registerLanguage('javascript', javascript)
hljs.registerLanguage('js', javascript)
hljs.registerLanguage('typescript', typescript)
hljs.registerLanguage('ts', typescript)
hljs.registerLanguage('java', java)
hljs.registerLanguage('cpp', cpp)
hljs.registerLanguage('c++', cpp)
hljs.registerLanguage('c', c)
hljs.registerLanguage('go', go)
hljs.registerLanguage('rust', rust)
hljs.registerLanguage('bash', bash)
hljs.registerLanguage('sh', bash)
hljs.registerLanguage('zsh', bash)
hljs.registerLanguage('shell', shell)
hljs.registerLanguage('sql', sql)
hljs.registerLanguage('json', json)
hljs.registerLanguage('yaml', yaml)
hljs.registerLanguage('yml', yaml)
hljs.registerLanguage('xml', xml)
hljs.registerLanguage('html', xml)
hljs.registerLanguage('vue', xml)
hljs.registerLanguage('css', css)
hljs.registerLanguage('markdown', markdownLang)
hljs.registerLanguage('md', markdownLang)
hljs.registerLanguage('diff', diff)
hljs.registerLanguage('plaintext', plaintext)
hljs.registerLanguage('text', plaintext)
hljs.registerLanguage('txt', plaintext)

const COPY_ICON_SVG =
  '<svg xmlns="http://www.w3.org/2000/svg" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="14" height="14" x="8" y="8" rx="2" ry="2"/><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"/></svg>'

/**
 * 轻量、XSS 安全的 Markdown 渲染器（专为流式 RAG 问答、知识文档连贯阅读与预览设计）。
 * 支持标题、段落、粗体/斜体/删除线/高亮(==text==)、行内代码、围栏代码块（highlight.js 语法高亮 + 顶部语言栏与复制按钮）、
 * 引用块、列表、表格、图片、分隔线、KaTeX 行内/块级 LaTeX 公式（含 SSE 流式未闭合自动补全）以及可点击/可悬停 [1] 来源引用角标。
 */
function renderKatexSafe(rawLatex: string, displayMode: boolean): string {
  const trimmed = rawLatex.trim()
  if (!trimmed) return ''
  try {
    return katex.renderToString(trimmed, {
      displayMode,
      throwOnError: false,
      strict: 'ignore',
      trust: false,
    })
  } catch {
    return prettifyLatexSymbols(escapeHtml(trimmed))
  }
}

function unescapeHtmlEntities(raw: string): string {
  return raw
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&')
}

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/**
 * 将常见 LaTeX 符号做轻量排版美化（KaTeX 异常兜底）
 */
function prettifyLatexSymbols(escapedLatex: string): string {
  return escapedLatex
    .replace(/\\times/g, '×')
    .replace(/\\cdot/g, '·')
    .replace(/\\pm/g, '±')
    .replace(/\\leq|\\le\b/g, '≤')
    .replace(/\\geq|\\ge\b/g, '≥')
    .replace(/\\neq|\\ne\b/g, '≠')
    .replace(/\\approx/g, '≈')
    .replace(/\\infty/g, '∞')
    .replace(/\\rightarrow|\\to\b/g, '→')
    .replace(/\\Rightarrow/g, '⇒')
    .replace(/\\leftarrow/g, '←')
    .replace(/\\sum/g, '∑')
    .replace(/\\prod/g, '∏')
    .replace(/\\int/g, '∫')
    .replace(/\\partial/g, '∂')
    .replace(/\\nabla/g, '∇')
    .replace(/\\alpha/g, 'α')
    .replace(/\\beta/g, 'β')
    .replace(/\\gamma/g, 'γ')
    .replace(/\\delta/g, 'δ')
    .replace(/\\Delta/g, 'Δ')
    .replace(/\\epsilon|\\varepsilon/g, 'ε')
    .replace(/\\theta/g, 'θ')
    .replace(/\\lambda/g, 'λ')
    .replace(/\\mu/g, 'μ')
    .replace(/\\pi/g, 'π')
    .replace(/\\sigma/g, 'σ')
    .replace(/\\Sigma/g, 'Σ')
    .replace(/\\omega/g, 'ω')
    .replace(/\\Omega/g, 'Ω')
    .replace(/\\in\b/g, '∈')
    .replace(/\\subset/g, '⊂')
    .replace(/\\forall/g, '∀')
    .replace(/\\exists/g, '∃')
}

/**
 * SSE 流式输出兼容：在解析前自动检测未闭合的代码围栏（奇数个 ```）和未闭合的块级公式（奇数个 $$），
 * 在渲染层临时补全闭合标记，防止流式吐字过程中代码块与公式闪烁或破坏气泡布局。
 */
export function balanceStreamingMarkdown(source: string): string {
  if (!source) return ''
  let text = source.replace(/\r\n/g, '\n')

  // 1. 统计围栏代码块开闭状态（按行扫描）
  const lines = text.split('\n')
  let inFence = false
  let nonFenceBuffer = ''
  for (const line of lines) {
    if (/^\s*```/.test(line)) {
      inFence = !inFence
    } else if (!inFence) {
      nonFenceBuffer += `${line}\n`
    }
  }

  if (inFence) {
    text = `${text}\n\`\`\``
    return text
  }

  // 2. 在非代码围栏文本中检测未闭合的块级公式 $$ 或 \[（先剥离行内反引号避免误判）
  const strippedInlineCode = nonFenceBuffer.replace(/`[^`\n]+`/g, '')
  const dollarBlockMatches = strippedInlineCode.match(/\$\$/g)
  if (dollarBlockMatches && dollarBlockMatches.length % 2 === 1) {
    text = text.endsWith('\n') ? `${text}$$` : `${text}\n$$`
  } else {
    const openBrackets = (strippedInlineCode.match(/\\\[/g) || []).length
    const closeBrackets = (strippedInlineCode.match(/\\\]/g) || []).length
    if (openBrackets > closeBrackets) {
      text = text.endsWith('\n') ? `${text}\\]` : `${text}\n\\]`
    }
  }

  return text
}

function highlightCodeSafe(rawCode: string, lang: string): { html: string; displayLang: string } {
  const cleanCode = rawCode.replace(/\n$/, '')
  const normalizedLang = lang.trim().toLowerCase()
  if (normalizedLang && hljs.getLanguage(normalizedLang)) {
    try {
      const res = hljs.highlight(cleanCode, { language: normalizedLang, ignoreIllegals: true })
      return { html: res.value, displayLang: normalizedLang }
    } catch {
      return { html: escapeHtml(cleanCode), displayLang: normalizedLang }
    }
  }
  if (!normalizedLang && cleanCode.trim().length >= 8) {
    try {
      const auto = hljs.highlightAuto(cleanCode, [
        'python',
        'javascript',
        'typescript',
        'java',
        'cpp',
        'bash',
        'sql',
        'json',
        'html',
        'css',
      ])
      if (auto.relevance >= 4) {
        return { html: auto.value, displayLang: auto.language || 'text' }
      }
    } catch {
      // fall through
    }
  }
  return { html: escapeHtml(cleanCode), displayLang: normalizedLang || 'text' }
}

function renderInline(escaped: string, enableCitations: boolean): string {
  // 暂存行内代码与 LaTeX 公式片段，避免内部符号被斜体/粗体误替换
  const codeSlots: string[] = []
  let out = escaped.replace(/`([^`\n]+)`/g, (_m, code: string) => {
    const idx = codeSlots.length
    codeSlots.push(`<code class="md-inline-code">${code}</code>`)
    return `\u0000CODE${idx}\u0000`
  })
  // 支持行内 $$ ... $$ 与 \[ ... \]
  out = out.replace(/\$\$([^$\n]+)\$\$/g, (_m, expr: string) => {
    const idx = codeSlots.length
    const rendered = renderKatexSafe(unescapeHtmlEntities(expr), true)
    codeSlots.push(`<span class="md-math-block">${rendered}</span>`)
    return `\u0000CODE${idx}\u0000`
  })
  out = out.replace(/\\\[([^\n]+?)\\\]/g, (_m, expr: string) => {
    const idx = codeSlots.length
    const rendered = renderKatexSafe(unescapeHtmlEntities(expr), true)
    codeSlots.push(`<span class="md-math-block">${rendered}</span>`)
    return `\u0000CODE${idx}\u0000`
  })
  // 支持行内 $ ... $ 与 \( ... \)
  out = out.replace(/(?<!\$)\$([^$\n]+)\$(?!\$)/g, (_m, expr: string) => {
    const idx = codeSlots.length
    const rendered = renderKatexSafe(unescapeHtmlEntities(expr), false)
    codeSlots.push(`<span class="md-math-inline">${rendered}</span>`)
    return `\u0000CODE${idx}\u0000`
  })
  out = out.replace(/\\\(([^\n]+?)\\\)/g, (_m, expr: string) => {
    const idx = codeSlots.length
    const rendered = renderKatexSafe(unescapeHtmlEntities(expr), false)
    codeSlots.push(`<span class="md-math-inline">${rendered}</span>`)
    return `\u0000CODE${idx}\u0000`
  })

  // 图片 ![alt](url)（仅放行受信任协议与站内鉴权资源路径）
  out = out.replace(
    /!\[([^\]]*)\]\(((?:https?:\/\/|\/api\/v1\/|blob:|data:image\/)[^\s)]+)\)/g,
    (_m, alt: string, url: string) => {
      const idx = codeSlots.length
      const safeAlt = alt || '知识文档图片'
      if (url.startsWith('/api/v1/')) {
        codeSlots.push(
          `<figure class="md-img-figure"><img class="md-img-asset" data-auth-src="${url}" alt="${safeAlt}" />${alt ? `<figcaption>${safeAlt}</figcaption>` : ''}</figure>`,
        )
      } else {
        codeSlots.push(
          `<figure class="md-img-figure"><img class="md-img-asset" src="${url}" alt="${safeAlt}" />${alt ? `<figcaption>${safeAlt}</figcaption>` : ''}</figure>`,
        )
      }
      return `\u0000CODE${idx}\u0000`
    },
  )

  // 链接 [text](https://...)
  out = out.replace(
    /\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g,
    '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>',
  )
  // 高亮 ==text==
  out = out.replace(/==([^=\n]+)==/g, '<mark class="md-highlight">$1</mark>')
  // 删除线 ~~text~~
  out = out.replace(/~~([^~\n]+)~~/g, '<del>$1</del>')
  // 粗体与斜体
  out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  out = out.replace(/(?<!\*)\*([^*\n]+)\*(?!\*)/g, '<em>$1</em>')

  // 将 [1]、[2] 转为紧凑可点击/悬停来源引用徽标
  if (enableCitations) {
    out = out.replace(
      /\[(\d{1,2})\]/g,
      '<button type="button" class="md-cite-badge" data-cite-index="$1">[$1]</button>',
    )
  }

  out = out.replace(/\u0000CODE(\d+)\u0000/g, (_m, i: string) => codeSlots[Number(i)] || '')
  return out
}

const CALLOUT_META: Record<string, { label: string; cls: string; icon: string }> = {
  NOTE: {
    label: '说明 / 关键提示',
    cls: 'is-note',
    icon: '<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><path d="M12 16v-4"/><path d="M12 8h.01"/></svg>',
  },
  TIP: {
    label: '要点提示',
    cls: 'is-tip',
    icon: '<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M15 14c.2-1 .7-1.7 1.5-2.5 1-.9 1.5-2.2 1.5-3.5A6 6 0 0 0 6 8c0 1 .2 2.2 1.5 3.5.7.7 1.3 1.5 1.5 2.5"/><path d="M9 18h6"/><path d="M10 22h4"/></svg>',
  },
  IMPORTANT: {
    label: '重要结论',
    cls: 'is-important',
    icon: '<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m12 3-1.912 5.813a2 2 0 0 1-1.275 1.275L3 12l5.813 1.912a2 2 0 0 1 1.275 1.275L12 21l1.912-5.813a2 2 0 0 1 1.275-1.275L21 12l-5.813-1.912a2 2 0 0 1-1.275-1.275L12 3Z"/></svg>',
  },
  WARNING: {
    label: '注意事项',
    cls: 'is-warning',
    icon: '<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3Z"/><path d="M12 9v4"/><path d="M12 17h.01"/></svg>',
  },
  CAUTION: {
    label: '警示提醒',
    cls: 'is-caution',
    icon: '<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="7.86 2 16.14 2 22 7.86 22 16.14 16.14 22 7.86 22 2 16.14 2 7.86 7.86 2"/><line x1="12" x2="12" y1="8" y2="12"/><line x1="12" x2="12.01" y1="16" y2="16"/></svg>',
  },
}

const ALLOWED_TABLE_TAGS = new Set([
  'table',
  'caption',
  'thead',
  'tbody',
  'tfoot',
  'tr',
  'th',
  'td',
  'colgroup',
  'col',
  'br',
  'strong',
  'em',
  'code',
  'sup',
  'sub',
])

/**
 * 严格白名单清洗语义干净的 HTML 复杂合并表（含 rowspan / colspan），防止 XSS 同时完整保留多级表头结构。
 */
function sanitizeHtmlTable(rawTableHtml: string, enableCitations: boolean): string {
  const tokenRe = /(<\/?[a-zA-Z][a-zA-Z0-9]*\b[^>]*>)/g
  const parts = rawTableHtml.split(tokenRe)
  const out: string[] = []
  let skipDepth = 0

  for (const part of parts) {
    if (!part) continue
    if (part.startsWith('<') && part.endsWith('>')) {
      const m = part.match(/^<\s*(\/?)\s*([a-zA-Z][a-zA-Z0-9]*)\b([\s\S]*?)(\/?)\s*>$/)
      if (!m) continue
      const isClose = m[1] === '/'
      const tag = m[2].toLowerCase()
      const attrRaw = m[3] || ''
      const isSelfClose = m[4] === '/' || tag === 'br' || tag === 'col'

      if (tag === 'script' || tag === 'style' || tag === 'iframe') {
        skipDepth = isClose ? Math.max(0, skipDepth - 1) : skipDepth + 1
        continue
      }
      if (skipDepth > 0 || !ALLOWED_TABLE_TAGS.has(tag)) {
        continue
      }
      if (isClose) {
        out.push(`</${tag}>`)
        continue
      }
      const attrs: string[] = []
      if (tag === 'table') {
        attrs.push('class="md-table is-html-table"')
      }
      if (tag === 'td' || tag === 'th') {
        const cs = attrRaw.match(/\bcolspan\s*=\s*["']?(\d{1,3})["']?/i)
        const rs = attrRaw.match(/\browspan\s*=\s*["']?(\d{1,3})["']?/i)
        const sc = attrRaw.match(/\bscope\s*=\s*["']?(col|row|colgroup|rowgroup)["']?/i)
        if (cs && Number(cs[1]) > 1) attrs.push(`colspan="${Number(cs[1])}"`)
        if (rs && Number(rs[1]) > 1) attrs.push(`rowspan="${Number(rs[1])}"`)
        if (sc) attrs.push(`scope="${sc[1].toLowerCase()}"`)
      }
      const attrStr = attrs.length > 0 ? ` ${attrs.join(' ')}` : ''
      out.push(isSelfClose ? `<${tag}${attrStr} />` : `<${tag}${attrStr}>`)
    } else if (skipDepth === 0) {
      const trimmed = part
      if (!trimmed.trim()) {
        out.push(trimmed)
      } else {
        out.push(renderInline(escapeHtml(unescapeHtmlEntities(trimmed)), enableCitations))
      }
    }
  }
  return `<div class="md-table-wrap is-complex-table">${out.join('')}</div>`
}

function isTableSeparatorLine(line: string): boolean {
  const trimmed = line.trim()
  if (!trimmed.includes('|') || !trimmed.includes('-')) return false
  const cleaned = trimmed.replace(/^\|/, '').replace(/\|$/, '')
  const cells = cleaned.split('|').map((c) => c.trim())
  return cells.length >= 2 && cells.every((c) => /^:?-{2,}:?$/.test(c))
}

function splitTableRow(line: string): string[] {
  return line
    .trim()
    .replace(/^\|/, '')
    .replace(/\|$/, '')
    .split('|')
    .map((cell) => cell.trim())
}

const MARKDOWN_RENDER_CACHE_MAX = 320
const markdownRenderCache = new Map<string, string>()

export function renderSafeMarkdown(
  source: string,
  enableCitations = true,
  options?: { streaming?: boolean },
): string {
  if (!source) return ''
  const streamingFlag = options?.streaming === false ? '0' : '1'
  const cacheKey = `${enableCitations ? '1' : '0'}:${streamingFlag}:${source}`
  const cached = markdownRenderCache.get(cacheKey)
  if (cached !== undefined) {
    // LRU 刷新位置
    markdownRenderCache.delete(cacheKey)
    markdownRenderCache.set(cacheKey, cached)
    return cached
  }
  const rendered = renderSafeMarkdownInternal(source, enableCitations, options)
  if (markdownRenderCache.size >= MARKDOWN_RENDER_CACHE_MAX) {
    const oldestKey = markdownRenderCache.keys().next().value
    if (oldestKey !== undefined) {
      markdownRenderCache.delete(oldestKey)
    }
  }
  markdownRenderCache.set(cacheKey, rendered)
  return rendered
}

function renderSafeMarkdownInternal(
  source: string,
  enableCitations = true,
  options?: { streaming?: boolean },
): string {
  // 流式阶段或未闭合文本均自动补全闭合围栏与块级公式，避免闪烁与结构破坏
  const normalized =
    options?.streaming === false ? source.replace(/\r\n/g, '\n') : balanceStreamingMarkdown(source)

  // 1. 提取围栏代码块（带顶部语言栏 + 复制按钮 + highlight.js 语法高亮）
  const fencedBlocks: string[] = []
  let textWithPlaceholders = normalized.replace(
    /```([a-zA-Z0-9_+#.-]*)[ \t]*\n([\s\S]*?)```/g,
    (_match, lang: string, code: string) => {
      const idx = fencedBlocks.length
      const { html: highlighted, displayLang } = highlightCodeSafe(code, lang)
      const safeLang = escapeHtml(displayLang)
      fencedBlocks.push(
        `<div class="md-code-wrap"><div class="md-code-header"><span class="md-code-lang">${safeLang}</span><button type="button" class="md-code-copy-btn" data-copy-code="1">${COPY_ICON_SVG}<span>复制代码</span></button></div><pre class="md-code-block"><code class="hljs language-${safeLang}">${highlighted}</code></pre></div>`,
      )
      return `\n\u0000FENCE${idx}\u0000\n`
    },
  )

  // 2. 提取多行/独立块级公式（$$...$$ 或 \[...\]）
  const mathBlocks: string[] = []
  const pushMathBlock = (expr: string) => {
    const idx = mathBlocks.length
    const rendered = renderKatexSafe(expr, true)
    mathBlocks.push(
      `<div class="md-math-card"><div class="md-math-formula">${rendered}</div></div>`,
    )
    return `\n\u0000MATH${idx}\u0000\n`
  }

  textWithPlaceholders = textWithPlaceholders.replace(
    /\$\$\s*\n([\s\S]*?)\n\s*\$\$/g,
    (_match, expr: string) => pushMathBlock(expr),
  )
  textWithPlaceholders = textWithPlaceholders.replace(
    /^\s*\$\$([^\n]+?)\$\$\s*$/gm,
    (_match, expr: string) => pushMathBlock(expr),
  )
  textWithPlaceholders = textWithPlaceholders.replace(
    /\\\[\s*\n([\s\S]*?)\n\s*\\\]/g,
    (_match, expr: string) => pushMathBlock(expr),
  )

  // 3. 提取独立语义 HTML 复杂合并表 <table>...</table>（严格白名单防 XSS）
  const htmlTableBlocks: string[] = []
  textWithPlaceholders = textWithPlaceholders.replace(
    /<table\b[^>]*>[\s\S]*?<\/table>/gi,
    (tableHtml: string) => {
      const idx = htmlTableBlocks.length
      htmlTableBlocks.push(sanitizeHtmlTable(tableHtml, enableCitations))
      return `\n\u0000HTMLTABLE${idx}\u0000\n`
    },
  )

  const lines = textWithPlaceholders.split('\n')
  const html: string[] = []
  let inUl = false
  let inOl = false
  let quoteLines: string[] = []
  let paragraphLines: string[] = []

  const flushParagraph = () => {
    if (paragraphLines.length === 0) return
    const joined = paragraphLines
      .map((l) => renderInline(escapeHtml(l), enableCitations))
      .join('<br />')
    html.push(`<p>${joined}</p>`)
    paragraphLines = []
  }
  const closeLists = () => {
    if (inUl) {
      html.push('</ul>')
      inUl = false
    }
    if (inOl) {
      html.push('</ol>')
      inOl = false
    }
  }
  const closeQuote = () => {
    if (quoteLines.length === 0) return
    const first = quoteLines[0].trim()
    const calloutMatch = first.match(/^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\](?:\s+(.*))?$/i)
    if (calloutMatch) {
      const kind = calloutMatch[1].toUpperCase()
      const meta = CALLOUT_META[kind] || CALLOUT_META.NOTE
      const customTitle = (calloutMatch[2] || '').trim()
      const titleText = customTitle || meta.label
      const bodyLines = quoteLines.slice(1)
      const bodyHtml = bodyLines
        .filter((l) => l.trim().length > 0)
        .map((l) => `<p>${renderInline(escapeHtml(l), enableCitations)}</p>`)
        .join('')
      html.push(
        `<div class="md-callout ${meta.cls}"><div class="md-callout-title">${meta.icon}<span>${escapeHtml(titleText)}</span></div><div class="md-callout-body">${bodyHtml}</div></div>`,
      )
    } else {
      const inner = quoteLines
        .map((l) => `<p>${renderInline(escapeHtml(l), enableCitations)}</p>`)
        .join('')
      html.push(`<blockquote>${inner}</blockquote>`)
    }
    quoteLines = []
  }

  for (let i = 0; i < lines.length; i++) {
    const rawLine = lines[i]
    const trimmed = rawLine.trim()
    if (!trimmed) {
      flushParagraph()
      closeLists()
      closeQuote()
      continue
    }

    const fenceMatch = trimmed.match(/^\u0000FENCE(\d+)\u0000$/)
    if (fenceMatch) {
      flushParagraph()
      closeLists()
      closeQuote()
      html.push(fencedBlocks[Number(fenceMatch[1])] || '')
      continue
    }

    const mathMatch = trimmed.match(/^\u0000MATH(\d+)\u0000$/)
    if (mathMatch) {
      flushParagraph()
      closeLists()
      closeQuote()
      html.push(mathBlocks[Number(mathMatch[1])] || '')
      continue
    }

    const htmlTableMatch = trimmed.match(/^\u0000HTMLTABLE(\d+)\u0000$/)
    if (htmlTableMatch) {
      flushParagraph()
      closeLists()
      closeQuote()
      html.push(htmlTableBlocks[Number(htmlTableMatch[1])] || '')
      continue
    }

    // Markdown 表格检测（header + separator + rows）
    if (
      trimmed.includes('|') &&
      i + 1 < lines.length &&
      isTableSeparatorLine(lines[i + 1])
    ) {
      flushParagraph()
      closeLists()
      closeQuote()
      const headers = splitTableRow(trimmed)
      const bodyRows: string[][] = []
      i += 2
      while (i < lines.length && lines[i].trim().includes('|') && lines[i].trim() !== '') {
        bodyRows.push(splitTableRow(lines[i]))
        i++
      }
      i--
      const thHtml = headers
        .map((cell) => `<th>${renderInline(escapeHtml(cell), enableCitations)}</th>`)
        .join('')
      const trHtml = bodyRows
        .map(
          (row) =>
            `<tr>${headers
              .map((_, colIdx) => `<td>${renderInline(escapeHtml(row[colIdx] || ''), enableCitations)}</td>`)
              .join('')}</tr>`,
        )
        .join('')
      html.push(
        `<div class="md-table-wrap"><table class="md-table"><thead><tr>${thHtml}</tr></thead><tbody>${trHtml}</tbody></table></div>`,
      )
      continue
    }

    if (/^(-{3,}|\*{3,}|_{3,})$/.test(trimmed)) {
      flushParagraph()
      closeLists()
      closeQuote()
      html.push('<hr />')
      continue
    }

    const headingMatch = trimmed.match(/^(#{1,6})\s+(.+)$/)
    if (headingMatch) {
      flushParagraph()
      closeLists()
      closeQuote()
      const level = headingMatch[1].length
      html.push(
        `<h${level}>${renderInline(escapeHtml(headingMatch[2]), enableCitations)}</h${level}>`,
      )
      continue
    }

    if (trimmed.startsWith('>')) {
      flushParagraph()
      closeLists()
      const content = trimmed.replace(/^>\s?/, '')
      quoteLines.push(content)
      continue
    } else {
      closeQuote()
    }

    const ulMatch = trimmed.match(/^[-*+]\s+(.+)$/)
    if (ulMatch) {
      flushParagraph()
      if (inOl) {
        html.push('</ol>')
        inOl = false
      }
      if (!inUl) {
        html.push('<ul>')
        inUl = true
      }
      html.push(`<li>${renderInline(escapeHtml(ulMatch[1]), enableCitations)}</li>`)
      continue
    }

    const olMatch = trimmed.match(/^\d+\.\s+(.+)$/)
    if (olMatch) {
      flushParagraph()
      if (inUl) {
        html.push('</ul>')
        inUl = false
      }
      if (!inOl) {
        html.push('<ol>')
        inOl = true
      }
      html.push(`<li>${renderInline(escapeHtml(olMatch[1]), enableCitations)}</li>`)
      continue
    }

    closeLists()
    paragraphLines.push(rawLine)
  }

  flushParagraph()
  closeLists()
  closeQuote()

  return sanitizeMarkdownOutputHtml(html.join('\n'))
}

/**
 * 安全渲染单条 LaTeX 公式（供 MathLiveModal、SlideDeckEditor 等独立公式预览复用）。
 * 强制 trust: false、catch 分支 HTML 转义，并经 DOMPurify 白名单兜底，杜绝公式报错回退直出 XSS。
 */
export function renderSafeLatex(latex: string, displayMode = true): string {
  const cleaned = (latex || '').trim()
  if (!cleaned) return ''
  try {
    const rendered = katex.renderToString(cleaned, {
      displayMode,
      throwOnError: false,
      strict: 'ignore',
      trust: false,
    })
    return sanitizeRichHtml(rendered)
  } catch {
    return `<code>${escapeHtml(cleaned)}</code>`
  }
}

/**
 * 提取纯文本摘要（用于对话节点圆点导航器悬停卡片 2 行预览，剔除 Markdown 与代码块语法符号）
 */
export function extractMarkdownSummary(source: string, maxLen = 110): string {
  if (!source) return ''
  const cleaned = source
    .replace(/```[\s\S]*?```/g, ' [代码示例] ')
    .replace(/\$\$[\s\S]*?\$\$/g, ' [数学公式] ')
    .replace(/!\[([^\]]*)\]\([^)]+\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
    .replace(/^#{1,6}\s+/gm, '')
    .replace(/^>\s?/gm, '')
    .replace(/[*_`~]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
  if (cleaned.length <= maxLen) return cleaned
  return `${cleaned.slice(0, maxLen)}…`
}

const RICH_HTML_DROP_TAGS = new Set([
  'script',
  'style',
  'iframe',
  'object',
  'embed',
  'applet',
  'link',
  'meta',
  'base',
  'form',
  'input',
  'textarea',
  'select',
  'option',
  'foreignobject',
  'use',
  'animate',
  'set',
  'audio',
  'video',
  'source',
])

const RICH_HTML_ALLOWED_TAGS = new Set([
  'p',
  'div',
  'span',
  'br',
  'hr',
  'h1',
  'h2',
  'h3',
  'h4',
  'h5',
  'h6',
  'strong',
  'b',
  'em',
  'i',
  'u',
  's',
  'del',
  'mark',
  'sup',
  'sub',
  'code',
  'pre',
  'blockquote',
  'ul',
  'ol',
  'li',
  'a',
  'img',
  'figure',
  'figcaption',
  'table',
  'caption',
  'thead',
  'tbody',
  'tfoot',
  'tr',
  'th',
  'td',
  'colgroup',
  'col',
  'font',
  // KaTeX / 矢量符号安全子集
  'math',
  'semantics',
  'mrow',
  'mi',
  'mo',
  'mn',
  'msup',
  'msub',
  'msubsup',
  'mfrac',
  'msqrt',
  'mroot',
  'mspace',
  'mtext',
  'mtable',
  'mtr',
  'mtd',
  'mover',
  'munder',
  'munderover',
  'mpadded',
  'mstyle',
  'menclose',
  'annotation',
  'svg',
  'path',
  'line',
  'rect',
  'circle',
  'polygon',
  'g',
])

const RICH_HTML_ALLOWED_ATTRS = new Set([
  'class',
  'title',
  'alt',
  'href',
  'target',
  'rel',
  'src',
  'width',
  'height',
  'colspan',
  'rowspan',
  'scope',
  'align',
  'style',
  'face',
  'size',
  'color',
  'aria-hidden',
  'encoding',
  'xmlns',
  'viewbox',
  'viewBox',
  'preserveaspectratio',
  'preserveAspectRatio',
  'd',
  'fill',
  'stroke',
  'stroke-width',
  'stroke-linecap',
  'stroke-linejoin',
  'x',
  'y',
  'x1',
  'y1',
  'x2',
  'y2',
  'r',
  'cx',
  'cy',
  'rx',
  'ry',
  'points',
  'transform',
  'data-auth-src',
  'data-width-pct',
  'data-caption',
  'data-copy-code',
  'data-cite-index',
  'data-latex',
  'data-block',
])

const MARKDOWN_OUTPUT_ALLOWED_TAGS = [...Array.from(RICH_HTML_ALLOWED_TAGS), 'button']
const MARKDOWN_OUTPUT_ALLOWED_ATTRS = [...Array.from(RICH_HTML_ALLOWED_ATTRS), 'type', 'aria-label']

const RICH_HTML_PURIFY_CONFIG: DomPurifyConfig = {
  ALLOWED_TAGS: Array.from(RICH_HTML_ALLOWED_TAGS),
  ALLOWED_ATTR: Array.from(RICH_HTML_ALLOWED_ATTRS),
  FORBID_TAGS: Array.from(RICH_HTML_DROP_TAGS),
  ALLOW_DATA_ATTR: false,
  KEEP_CONTENT: true,
}

const MARKDOWN_OUTPUT_PURIFY_CONFIG: DomPurifyConfig = {
  ALLOWED_TAGS: MARKDOWN_OUTPUT_ALLOWED_TAGS,
  ALLOWED_ATTR: MARKDOWN_OUTPUT_ALLOWED_ATTRS,
  FORBID_TAGS: Array.from(RICH_HTML_DROP_TAGS),
  ALLOW_DATA_ATTR: false,
  KEEP_CONTENT: true,
}

let purifyHooksInstalled = false

function ensureDomPurifyHooks() {
  if (purifyHooksInstalled || typeof window === 'undefined') return
  DOMPurify.removeAllHooks()

  DOMPurify.addHook('uponSanitizeAttribute', (_node, data) => {
    const attrName = (data.attrName || '').toLowerCase()
    if (attrName.startsWith('on')) {
      data.keepAttr = false
      return
    }
    if (attrName === 'href') {
      if (!isSafeRichUrl(data.attrValue || '', true)) {
        data.keepAttr = false
      }
      return
    }
    if (attrName === 'src' || attrName === 'data-auth-src') {
      if (!isSafeRichUrl(data.attrValue || '', false)) {
        data.keepAttr = false
      }
      return
    }
    if (attrName === 'style') {
      const safeStyle = sanitizeInlineStyle(data.attrValue || '')
      if (!safeStyle) {
        data.keepAttr = false
      } else {
        data.attrValue = safeStyle
      }
      return
    }
    if (attrName === 'target') {
      const val = (data.attrValue || '').toLowerCase()
      if (val !== '_blank' && val !== '_self') {
        data.keepAttr = false
      }
    }
  })

  DOMPurify.addHook('afterSanitizeAttributes', (node) => {
    if (!('tagName' in node) || typeof node.tagName !== 'string') return
    const tag = node.tagName.toLowerCase()
    if (tag === 'a' && node.getAttribute('href')) {
      node.setAttribute('rel', 'noopener noreferrer')
    }
    if (tag === 'button') {
      const isAllowedUiButton =
        node.hasAttribute('data-copy-code') || node.hasAttribute('data-cite-index')
      if (!isAllowedUiButton) {
        node.parentNode?.removeChild(node)
      } else {
        node.setAttribute('type', 'button')
      }
    }
  })

  purifyHooksInstalled = true
}

function sanitizeMarkdownOutputHtml(renderedHtml: string): string {
  if (!renderedHtml) return ''
  if (typeof window === 'undefined' || !DOMPurify.isSupported) {
    return renderedHtml
  }
  ensureDomPurifyHooks()
  return String(DOMPurify.sanitize(renderedHtml, MARKDOWN_OUTPUT_PURIFY_CONFIG))
}

function isSafeRichUrl(rawUrl: string, allowHash = false): boolean {
  const cleaned = rawUrl.replace(/[\u0000-\u0020]+/g, '').toLowerCase()
  if (!cleaned) return false
  if (allowHash && cleaned.startsWith('#')) return true
  if (cleaned.startsWith('/api/v1/')) return true
  if (cleaned.startsWith('https://') || cleaned.startsWith('http://') || cleaned.startsWith('blob:')) {
    return true
  }
  // 仅放行位图 data URI，显式禁止 data:image/svg+xml 与 data:text/html
  return (
    cleaned.startsWith('data:image/png;') ||
    cleaned.startsWith('data:image/jpeg;') ||
    cleaned.startsWith('data:image/jpg;') ||
    cleaned.startsWith('data:image/webp;') ||
    cleaned.startsWith('data:image/gif;')
  )
}

function sanitizeInlineStyle(rawStyle: string): string {
  const lowered = rawStyle.toLowerCase()
  if (
    lowered.includes('expression(') ||
    lowered.includes('javascript:') ||
    lowered.includes('vbscript:') ||
    lowered.includes('url(') ||
    lowered.includes('@import') ||
    lowered.includes('behavior:') ||
    lowered.includes('-moz-binding')
  ) {
    return ''
  }
  return rawStyle
}

/**
 * 基于 DOMPurify 的富文本白名单 XSS 清洗器（用于清洗 DOCX 预览、富文本草稿与受信任 HTML 片段）。
 * 抵御 mXSS / 命名空间绕过，彻底剥离 script/iframe/事件处理器 on* / 危险协议与 CSS 注入，
 * 同时保留排版、表格、图片、站内鉴权资源 data-auth-src 与 KaTeX 公式结构。
 */
export function sanitizeRichHtml(rawHtml: string): string {
  if (!rawHtml) return ''
  if (typeof window === 'undefined' || !DOMPurify.isSupported) {
    return escapeHtml(rawHtml)
  }
  ensureDomPurifyHooks()
  return String(DOMPurify.sanitize(rawHtml, RICH_HTML_PURIFY_CONFIG))
}
