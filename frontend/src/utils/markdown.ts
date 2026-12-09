import katex from 'katex'

/**
 * 轻量、XSS 安全的 Markdown 渲染器（专为流式 RAG 问答、知识文档连贯阅读与预览设计）。
 * 支持标题、段落、粗体/斜体/高亮(==text==)、行内代码、围栏代码块、引用块、列表、表格、
 * 图片、分隔线、KaTeX 行内/多行块级 LaTeX 公式以及可点击 [1] 来源引用角标。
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
 * 将常见 LaTeX 符号做轻量排版美化（在未引入外部字体包时仍能提供清晰优雅的公式阅读体验）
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
    const rendered = renderKatexSafe(unescapeHtmlEntities(expr), true)
    codeSlots.push(`<span class="md-math-block">${rendered}</span>`)
    return `\u0000CODE${idx}\u0000`
  })
  out = out.replace(/(?<!\$)\$([^$\n]+)\$(?!\$)/g, (_m, expr: string) => {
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

export function renderSafeMarkdown(source: string, enableCitations = true): string {
  if (!source) return ''
  const normalized = source.replace(/\r\n/g, '\n')

  // 先提取围栏代码块
  const fencedBlocks: string[] = []
  let textWithPlaceholders = normalized.replace(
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

  // 提取多行块级公式 $$\n...\n$$
  const mathBlocks: string[] = []
  textWithPlaceholders = textWithPlaceholders.replace(
    /\$\$\s*\n([\s\S]*?)\n\s*\$\$/g,
    (_match, expr: string) => {
      const idx = mathBlocks.length
      const rendered = renderKatexSafe(expr, true)
      mathBlocks.push(
        `<div class="md-math-card"><span class="md-math-badge">Formula</span><div class="md-math-formula">${rendered}</div></div>`,
      )
      return `\n\u0000MATH${idx}\u0000\n`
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
    if (inQuote) {
      html.push('</blockquote>')
      inQuote = false
    }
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
      i-- // 循环结束后会 i++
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
      html.push(
        `<h${level}>${renderInline(escapeHtml(headingMatch[2]), enableCitations)}</h${level}>`,
      )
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
