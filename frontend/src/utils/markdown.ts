/**
 * 轻量、XSS 安全的 Markdown 渲染器（专为流式 RAG 问答与知识节点预览设计）。
 * 支持标题、段落、粗体/斜体、行内代码、围栏代码块、引用块、列表、分隔线及可点击 [1] 来源引用角标。
 */
function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function renderInline(escaped: string, enableCitations: boolean): string {
  // 暂存行内代码与 LaTeX 公式片段，避免内部符号被斜体/粗体误替换
  const codeSlots: string[] = []
  let out = escaped.replace(/`([^`\n]+)`/g, (_m, code: string) => {
    const idx = codeSlots.length
    codeSlots.push(`<code class="md-inline-code">${code}</code>`)
    return `\u0000CODE${idx}\u0000`
  })
  out = out.replace(/\$\$([^$\n]+)\$\$/g, (_m, expr: string) => {
    const idx = codeSlots.length
    codeSlots.push(`<span class="md-math-block">${expr.trim()}</span>`)
    return `\u0000CODE${idx}\u0000`
  })
  out = out.replace(/(?<!\$)\$([^$\n]+)\$(?!\$)/g, (_m, expr: string) => {
    const idx = codeSlots.length
    codeSlots.push(`<span class="md-math-inline">${expr.trim()}</span>`)
    return `\u0000CODE${idx}\u0000`
  })

  // 链接 [text](https://...)
  out = out.replace(
    /\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g,
    '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>',
  )
  // 粗体与斜体
  out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  out = out.replace(/(?<!\*)\*([^*\n]+)\*(?!\*)/g, '<em>$1</em>')

  // 将 [1]、[2] 转为可点击来源引用徽标
  if (enableCitations) {
    out = out.replace(
      /\[(\d{1,2})\]/g,
      '<button type="button" class="md-cite-badge" data-cite-index="$1">[$1]</button>',
    )
  }

  out = out.replace(/\u0000CODE(\d+)\u0000/g, (_m, i: string) => codeSlots[Number(i)] || '')
  return out
}

export function renderSafeMarkdown(source: string, enableCitations = true): string {
  if (!source) return ''
  const normalized = source.replace(/\r\n/g, '\n')

  // 先提取围栏代码块
  const fencedBlocks: string[] = []
  const textWithPlaceholders = normalized.replace(
    /```([a-zA-Z0-9_-]*)\n([\s\S]*?)```/g,
    (_match, lang: string, code: string) => {
      const idx = fencedBlocks.length
      const safeLang = escapeHtml(lang.trim())
      const safeCode = escapeHtml(code.replace(/\n$/, ''))
      const langTag = safeLang ? `<span class="md-code-lang">${safeLang}</span>` : ''
      fencedBlocks.push(
        `<div class="md-code-wrap">${langTag}<pre class="md-code-block"><code>${safeCode}</code></pre></div>`,
      )
      return `\n\u0000FENCE${idx}\u0000\n`
    },
  )

  const lines = textWithPlaceholders.split('\n')
  const html: string[] = []
  let inUl = false
  let inOl = false
  let inQuote = false
  let paragraphLines: string[] = []

  const flushParagraph = () => {
    if (paragraphLines.length === 0) return
    const joined = paragraphLines.map((l) => renderInline(escapeHtml(l), enableCitations)).join('<br />')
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
    if (inQuote) {
      html.push('</blockquote>')
      inQuote = false
    }
  }

  for (const rawLine of lines) {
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

    if (/^(-{3,}|\*{3,})$/.test(trimmed)) {
      flushParagraph()
      closeLists()
      closeQuote()
      html.push('<hr />')
      continue
    }

    const headingMatch = trimmed.match(/^(#{1,4})\s+(.+)$/)
    if (headingMatch) {
      flushParagraph()
      closeLists()
      closeQuote()
      const level = headingMatch[1].length
      html.push(`<h${level}>${renderInline(escapeHtml(headingMatch[2]), enableCitations)}</h${level}>`)
      continue
    }

    if (trimmed.startsWith('>')) {
      flushParagraph()
      closeLists()
      if (!inQuote) {
        html.push('<blockquote>')
        inQuote = true
      }
      const content = trimmed.replace(/^>\s?/, '')
      html.push(`<p>${renderInline(escapeHtml(content), enableCitations)}</p>`)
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

  return html.join('\n')
}
