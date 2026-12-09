import { mergeAttributes, Node, type JSONContent } from '@tiptap/core'
import Image from '@tiptap/extension-image'
import { Table, TableCell, TableHeader } from '@tiptap/extension-table'
import katex from 'katex'
import { resolveAuthorizedKbImageUrl } from '@/services/knowledge'

function renderKatexHtml(latex: string, displayMode: boolean): string {
  const expr = (latex || '').trim()
  if (!expr) {
    return `<span class="smlos-math-placeholder">${displayMode ? '点击编辑 LaTeX 公式块' : 'f(x)'}</span>`
  }
  try {
    return katex.renderToString(expr, {
      displayMode,
      throwOnError: false,
      strict: 'ignore',
      trust: false,
    })
  } catch {
    return `<code>${expr.replace(/</g, '&lt;')}</code>`
  }
}

export interface MathEditDetail {
  mode: 'block' | 'inline'
  latex: string
  pos: number
}

export interface ImageEditNodeDetail {
  pos: number
  src: string
  assetUrl: string
  widthPct: number
  caption: string
}

/**
 * 块级 LaTeX 数学公式节点（KaTeX 实时渲染，点击唤起 MathLive 可视化公式编辑器）
 */
export const MathBlock = Node.create({
  name: 'mathBlock',
  group: 'block',
  atom: true,
  selectable: true,
  draggable: true,

  addAttributes() {
    return {
      latex: {
        default: '',
        parseHTML: (el) => el.getAttribute('data-latex') || el.textContent || '',
        renderHTML: (attrs) => ({ 'data-latex': attrs.latex || '' }),
      },
    }
  },

  parseHTML() {
    return [{ tag: 'div[data-type="math-block"]' }]
  },

  renderHTML({ HTMLAttributes }) {
    return [
      'div',
      mergeAttributes(HTMLAttributes, { 'data-type': 'math-block', class: 'smlos-math-block' }),
      HTMLAttributes['data-latex'] || '',
    ]
  },

  addNodeView() {
    return ({ node, getPos, editor }) => {
      const dom = document.createElement('div')
      dom.className = 'smlos-math-block'
      dom.setAttribute('data-type', 'math-block')
      dom.setAttribute('contenteditable', 'false')

      const badge = document.createElement('span')
      badge.className = 'smlos-math-tag'
      badge.textContent = 'LaTeX · 点击用 MathLive 编辑'

      const body = document.createElement('div')
      body.className = 'smlos-math-render'

      const render = (latex: string) => {
        dom.setAttribute('data-latex', latex)
        body.innerHTML = renderKatexHtml(latex, true)
      }
      render(String(node.attrs.latex || ''))

      dom.appendChild(badge)
      dom.appendChild(body)

      dom.addEventListener('click', (e) => {
        e.preventDefault()
        e.stopPropagation()
        const pos = typeof getPos === 'function' ? getPos() : -1
        if (typeof pos === 'number' && pos >= 0) {
          editor.view.dom.dispatchEvent(
            new CustomEvent<MathEditDetail>('smlos-edit-math', {
              bubbles: true,
              detail: { mode: 'block', latex: String(node.attrs.latex || ''), pos },
            }),
          )
        }
      })

      return {
        dom,
        update(updatedNode) {
          if (updatedNode.type.name !== 'mathBlock') return false
          render(String(updatedNode.attrs.latex || ''))
          return true
        },
      }
    }
  },
})

/**
 * 行内 LaTeX 公式节点（KaTeX 渲染，点击唤起 MathLive 编辑）
 */
export const MathInline = Node.create({
  name: 'mathInline',
  group: 'inline',
  inline: true,
  atom: true,
  selectable: true,

  addAttributes() {
    return {
      latex: {
        default: '',
        parseHTML: (el) => el.getAttribute('data-latex') || el.textContent || '',
        renderHTML: (attrs) => ({ 'data-latex': attrs.latex || '' }),
      },
    }
  },

  parseHTML() {
    return [{ tag: 'span[data-type="math-inline"]' }]
  },

  renderHTML({ HTMLAttributes }) {
    return [
      'span',
      mergeAttributes(HTMLAttributes, { 'data-type': 'math-inline', class: 'smlos-math-inline' }),
      HTMLAttributes['data-latex'] || '',
    ]
  },

  addNodeView() {
    return ({ node, getPos, editor }) => {
      const dom = document.createElement('span')
      dom.className = 'smlos-math-inline'
      dom.setAttribute('data-type', 'math-inline')
      dom.setAttribute('contenteditable', 'false')
      dom.title = '点击使用 MathLive 编辑公式'

      const render = (latex: string) => {
        dom.setAttribute('data-latex', latex)
        dom.innerHTML = renderKatexHtml(latex, false)
      }
      render(String(node.attrs.latex || ''))

      dom.addEventListener('click', (e) => {
        e.preventDefault()
        e.stopPropagation()
        const pos = typeof getPos === 'function' ? getPos() : -1
        if (typeof pos === 'number' && pos >= 0) {
          editor.view.dom.dispatchEvent(
            new CustomEvent<MathEditDetail>('smlos-edit-math', {
              bubbles: true,
              detail: { mode: 'inline', latex: String(node.attrs.latex || ''), pos },
            }),
          )
        }
      })

      return {
        dom,
        update(updatedNode) {
          if (updatedNode.type.name !== 'mathInline') return false
          render(String(updatedNode.attrs.latex || ''))
          return true
        },
      }
    }
  },
})

/**
 * 扩展 Tiptap Image 节点：支持 MinIO 鉴权 URL 自动 blob 加载、展示宽度百分比、图片说明文字与点击唤起内置图片编辑器
 */
export const SmlosImage = Image.extend({
  addAttributes() {
    return {
      ...this.parent?.(),
      assetUrl: {
        default: '',
        parseHTML: (el) => el.getAttribute('data-asset-url') || el.getAttribute('src') || '',
        renderHTML: (attrs) => (attrs.assetUrl ? { 'data-asset-url': attrs.assetUrl } : {}),
      },
      widthPct: {
        default: 85,
        parseHTML: (el) => {
          const raw = el.getAttribute('data-width-pct')
          const num = raw ? Number(raw) : 85
          return Number.isFinite(num) && num >= 15 && num <= 100 ? num : 85
        },
        renderHTML: (attrs) => ({ 'data-width-pct': String(attrs.widthPct || 85) }),
      },
      caption: {
        default: '',
        parseHTML: (el) => el.getAttribute('data-caption') || el.getAttribute('alt') || '',
        renderHTML: (attrs) => (attrs.caption ? { 'data-caption': attrs.caption } : {}),
      },
    }
  },

  addNodeView() {
    return ({ node, getPos, editor }) => {
      const figure = document.createElement('figure')
      figure.className = 'smlos-image-figure'
      figure.setAttribute('contenteditable', 'false')

      const img = document.createElement('img')
      img.className = 'smlos-image-el'
      img.title = '点击打开内置图片编辑器（裁剪/旋转/调色/说明）'

      const captionEl = document.createElement('figcaption')
      captionEl.className = 'smlos-image-caption'

      const editHint = document.createElement('span')
      editHint.className = 'smlos-image-edit-badge'
      editHint.textContent = '点击裁剪/编辑图片'

      figure.appendChild(img)
      figure.appendChild(editHint)
      figure.appendChild(captionEl)

      let currentResolvedSrc = ''

      const syncView = (targetNode: typeof node) => {
        const assetUrl = String(targetNode.attrs.assetUrl || targetNode.attrs.src || '')
        const widthPct = Number(targetNode.attrs.widthPct || 85)
        const caption = String(targetNode.attrs.caption || targetNode.attrs.alt || '')

        img.style.width = `${Math.max(15, Math.min(100, widthPct))}%`
        img.alt = caption || '知识文档图片'
        captionEl.textContent = caption
        captionEl.style.display = caption ? 'block' : 'none'

        if (assetUrl.startsWith('/api/v1/')) {
          void resolveAuthorizedKbImageUrl(assetUrl).then((blobUrl) => {
            currentResolvedSrc = blobUrl
            img.src = blobUrl
          })
        } else {
          currentResolvedSrc = assetUrl
          img.src = assetUrl
        }
      }

      syncView(node)

      const openModal = (e: Event) => {
        e.preventDefault()
        e.stopPropagation()
        const pos = typeof getPos === 'function' ? getPos() : -1
        if (typeof pos === 'number' && pos >= 0) {
          editor.view.dom.dispatchEvent(
            new CustomEvent<ImageEditNodeDetail>('smlos-edit-image', {
              bubbles: true,
              detail: {
                pos,
                src: currentResolvedSrc || String(node.attrs.src || ''),
                assetUrl: String(node.attrs.assetUrl || node.attrs.src || ''),
                widthPct: Number(node.attrs.widthPct || 85),
                caption: String(node.attrs.caption || node.attrs.alt || ''),
              },
            }),
          )
        }
      }
      img.addEventListener('click', openModal)
      editHint.addEventListener('click', openModal)

      return {
        dom: figure,
        update(updatedNode) {
          if (updatedNode.type.name !== 'image') return false
          syncView(updatedNode)
          return true
        },
      }
    }
  },
})

/**
 * 扩展 Tiptap Table / TableHeader / TableCell：持久化边框风格与单元格底色
 */
export const SmlosTable = Table.extend({
  addAttributes() {
    return {
      ...this.parent?.(),
      borderStyle: {
        default: 'solid',
        parseHTML: (el) => el.getAttribute('data-border-style') || 'solid',
        renderHTML: (attrs) => ({ 'data-border-style': attrs.borderStyle || 'solid' }),
      },
    }
  },
})

export const SmlosTableHeader = TableHeader.extend({
  addAttributes() {
    return {
      ...this.parent?.(),
      backgroundColor: {
        default: null,
        parseHTML: (el) => el.style.backgroundColor || null,
        renderHTML: (attrs) =>
          attrs.backgroundColor ? { style: `background-color: ${attrs.backgroundColor}` } : {},
      },
    }
  },
})

export const SmlosTableCell = TableCell.extend({
  addAttributes() {
    return {
      ...this.parent?.(),
      backgroundColor: {
        default: null,
        parseHTML: (el) => el.style.backgroundColor || null,
        renderHTML: (attrs) =>
          attrs.backgroundColor ? { style: `background-color: ${attrs.backgroundColor}` } : {},
      },
    }
  },
})

/* ============================================================================
 * Markdown <-> Tiptap HTML / JSON 双向无损转换器
 * ============================================================================ */

function escapeHtmlAttr(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
}

function escapeHtmlText(raw: string): string {
  return raw.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

function inlineMdToTiptapHtml(line: string): string {
  const slots: string[] = []
  let out = escapeHtmlText(line)

  // 行内代码
  out = out.replace(/`([^`\n]+)`/g, (_m, code: string) => {
    const idx = slots.length
    slots.push(`<code>${code}</code>`)
    return `\u0000S${idx}\u0000`
  })

  // 单行块级公式 $$...$$
  out = out.replace(/\$\$([^$\n]+)\$\$/g, (_m, expr: string) => {
    const idx = slots.length
    const unescaped = expr
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&amp;/g, '&')
      .trim()
    slots.push(`<span data-type="math-inline" data-latex="${escapeHtmlAttr(unescaped)}"></span>`)
    return `\u0000S${idx}\u0000`
  })

  // 行内公式 $...$
  out = out.replace(/(?<!\$)\$([^$\n]+)\$(?!\$)/g, (_m, expr: string) => {
    const idx = slots.length
    const unescaped = expr
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&amp;/g, '&')
      .trim()
    slots.push(`<span data-type="math-inline" data-latex="${escapeHtmlAttr(unescaped)}"></span>`)
    return `\u0000S${idx}\u0000`
  })

  // 图片 ![caption](url)
  out = out.replace(/!\[([^\]]*)\]\(([^)\s]+)\)/g, (_m, alt: string, url: string) => {
    const idx = slots.length
    const cleanUrl = url.replace(/&amp;/g, '&')
    slots.push(
      `<img src="${escapeHtmlAttr(cleanUrl)}" data-asset-url="${escapeHtmlAttr(cleanUrl)}" alt="${escapeHtmlAttr(alt)}" data-caption="${escapeHtmlAttr(alt)}" data-width-pct="85" />`,
    )
    return `\u0000S${idx}\u0000`
  })

  // 高亮、粗体、斜体
  out = out.replace(/==([^=\n]+)==/g, '<mark>$1</mark>')
  out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  out = out.replace(/(?<!\*)\*([^*\n]+)\*(?!\*)/g, '<em>$1</em>')

  return out.replace(/\u0000S(\d+)\u0000/g, (_m, i: string) => slots[Number(i)] || '')
}

/**
 * 将后端已存的纯 Markdown 字符串转为 Tiptap 可直接解析的富语义 HTML（保留数学公式节点、表格与图片）
 */
export function markdownToTiptapHtml(markdown: string): string {
  if (!markdown || !markdown.trim()) {
    return '<p></p>'
  }
  const normalized = markdown.replace(/\r\n/g, '\n')
  const blocks: string[] = []

  // 先提取围栏代码块
  let work = normalized.replace(/```([a-zA-Z0-9_-]*)\n([\s\S]*?)```/g, (_m, _lang: string, code: string) => {
    const idx = blocks.length
    blocks.push(`<pre><code>${escapeHtmlText(code.replace(/\n$/, ''))}</code></pre>`)
    return `\n\u0000BLK${idx}\u0000\n`
  })

  // 提取块级公式 $$\n...\n$$
  work = work.replace(/\$\$\s*\n([\s\S]*?)\n\s*\$\$/g, (_m, expr: string) => {
    const idx = blocks.length
    blocks.push(`<div data-type="math-block" data-latex="${escapeHtmlAttr(expr.trim())}"></div>`)
    return `\n\u0000BLK${idx}\u0000\n`
  })

  const lines = work.split('\n')
  const htmlParts: string[] = []
  let inUl = false
  let inOl = false
  let paraBuf: string[] = []

  const flushPara = () => {
    if (!paraBuf.length) return
    htmlParts.push(`<p>${paraBuf.map((l) => inlineMdToTiptapHtml(l)).join('<br>')}</p>`)
    paraBuf = []
  }
  const closeLists = () => {
    if (inUl) {
      htmlParts.push('</ul>')
      inUl = false
    }
    if (inOl) {
      htmlParts.push('</ol>')
      inOl = false
    }
  }

  for (let i = 0; i < lines.length; i++) {
    const trimmed = lines[i].trim()
    if (!trimmed) {
      flushPara()
      closeLists()
      continue
    }

    const blkMatch = trimmed.match(/^\u0000BLK(\d+)\u0000$/)
    if (blkMatch) {
      flushPara()
      closeLists()
      htmlParts.push(blocks[Number(blkMatch[1])] || '')
      continue
    }

    // 独立成行的 $$formula$$
    const singleMath = trimmed.match(/^\$\$([^$]+)\$\$$/)
    if (singleMath) {
      flushPara()
      closeLists()
      htmlParts.push(`<div data-type="math-block" data-latex="${escapeHtmlAttr(singleMath[1].trim())}"></div>`)
      continue
    }

    // 独立成行的图片 ![alt](url)
    const singleImg = trimmed.match(/^!\[([^\]]*)\]\(([^)\s]+)\)$/)
    if (singleImg) {
      flushPara()
      closeLists()
      htmlParts.push(
        `<img src="${escapeHtmlAttr(singleImg[2])}" data-asset-url="${escapeHtmlAttr(singleImg[2])}" alt="${escapeHtmlAttr(singleImg[1])}" data-caption="${escapeHtmlAttr(singleImg[1])}" data-width-pct="85" />`,
      )
      continue
    }

    // GFM 表格
    if (
      trimmed.includes('|') &&
      i + 1 < lines.length &&
      /^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?$/.test(lines[i + 1].trim())
    ) {
      flushPara()
      closeLists()
      const splitRow = (row: string) =>
        row
          .trim()
          .replace(/^\|/, '')
          .replace(/\|$/, '')
          .split('|')
          .map((c) => c.trim())
      const headers = splitRow(trimmed)
      i += 1
      const rows: string[][] = []
      while (i + 1 < lines.length && lines[i + 1].trim().includes('|')) {
        i += 1
        rows.push(splitRow(lines[i]))
      }
      const ths = headers.map((h) => `<th><p>${inlineMdToTiptapHtml(h)}</p></th>`).join('')
      const trs = rows
        .map(
          (r) =>
            `<tr>${headers.map((_, ci) => `<td><p>${inlineMdToTiptapHtml(r[ci] || '')}</p></td>`).join('')}</tr>`,
        )
        .join('')
      htmlParts.push(`<table><tbody><tr>${ths}</tr>${trs}</tbody></table>`)
      continue
    }

    const heading = trimmed.match(/^(#{1,3})\s+(.+)$/)
    if (heading) {
      flushPara()
      closeLists()
      const lvl = heading[1].length
      htmlParts.push(`<h${lvl}>${inlineMdToTiptapHtml(heading[2])}</h${lvl}>`)
      continue
    }

    if (/^---+$/.test(trimmed)) {
      flushPara()
      closeLists()
      htmlParts.push('<hr>')
      continue
    }

    if (trimmed.startsWith('>')) {
      flushPara()
      closeLists()
      htmlParts.push(`<blockquote><p>${inlineMdToTiptapHtml(trimmed.replace(/^>\s?/, ''))}</p></blockquote>`)
      continue
    }

    const ul = trimmed.match(/^[-*+]\s+(.+)$/)
    if (ul) {
      flushPara()
      if (inOl) {
        htmlParts.push('</ol>')
        inOl = false
      }
      if (!inUl) {
        htmlParts.push('<ul>')
        inUl = true
      }
      htmlParts.push(`<li><p>${inlineMdToTiptapHtml(ul[1])}</p></li>`)
      continue
    }

    const ol = trimmed.match(/^\d+\.\s+(.+)$/)
    if (ol) {
      flushPara()
      if (inUl) {
        htmlParts.push('</ul>')
        inUl = false
      }
      if (!inOl) {
        htmlParts.push('<ol>')
        inOl = true
      }
      htmlParts.push(`<li><p>${inlineMdToTiptapHtml(ol[1])}</p></li>`)
      continue
    }

    paraBuf.push(lines[i])
  }

  flushPara()
  closeLists()
  return htmlParts.join('') || '<p></p>'
}

function serializeInlineNodes(nodes?: JSONContent[]): string {
  if (!nodes || !nodes.length) return ''
  return nodes
    .map((node) => {
      if (node.type === 'text') {
        let text = node.text || ''
        const marks = node.marks || []
        for (const mark of marks) {
          if (mark.type === 'code') text = `\`${text}\``
          else if (mark.type === 'bold') text = `**${text}**`
          else if (mark.type === 'italic') text = `*${text}*`
          else if (mark.type === 'highlight') text = `==${text}==`
        }
        return text
      }
      if (node.type === 'hardBreak') return '\n'
      if (node.type === 'mathInline') {
        const latex = String(node.attrs?.latex || '').trim()
        return latex ? `$${latex}$` : ''
      }
      if (node.type === 'image') {
        const url = String(node.attrs?.assetUrl || node.attrs?.src || '')
        const alt = String(node.attrs?.caption || node.attrs?.alt || '图片')
        return url ? `![${alt}](${url})` : ''
      }
      return serializeInlineNodes(node.content)
    })
    .join('')
}

function serializeTableNode(table: JSONContent): string {
  const rows = (table.content || []).filter((n) => n.type === 'tableRow')
  if (!rows.length) return ''
  const matrix = rows.map((row) =>
    (row.content || []).map((cell) =>
      (cell.content || [])
        .map((p) => serializeInlineNodes(p.content))
        .join(' ')
        .replace(/\|/g, '\\|')
        .replace(/\n+/g, ' ')
        .trim(),
    ),
  )
  const colCount = Math.max(...matrix.map((r) => r.length), 1)
  const padRow = (r: string[]) => Array.from({ length: colCount }, (_, i) => r[i] || '')
  const header = padRow(matrix[0])
  const lines = [
    `| ${header.join(' | ')} |`,
    `| ${header.map(() => '---').join(' | ')} |`,
    ...matrix.slice(1).map((r) => `| ${padRow(r).join(' | ')} |`),
  ]
  return lines.join('\n')
}

/**
 * 将 Tiptap ProseMirror JSON 序列化为干净的结构化 Markdown，供后端持久化、Qdrant 增量 RAG 检索与导出复用
 */
export function tiptapJsonToMarkdown(doc: JSONContent | null | undefined): string {
  if (!doc || !doc.content) return ''
  const parts: string[] = []

  const walkBlock = (node: JSONContent, listPrefix = ''): string => {
    switch (node.type) {
      case 'heading': {
        const level = Math.min(Math.max(Number(node.attrs?.level || 2), 1), 6)
        return `${'#'.repeat(level)} ${serializeInlineNodes(node.content).trim()}`
      }
      case 'paragraph':
        return serializeInlineNodes(node.content)
      case 'mathBlock': {
        const latex = String(node.attrs?.latex || '').trim()
        return latex ? `$$\n${latex}\n$$` : ''
      }
      case 'codeBlock': {
        const lang = String(node.attrs?.language || '')
        const code = (node.content || []).map((c) => c.text || '').join('')
        return `\`\`\`${lang}\n${code}\n\`\`\``
      }
      case 'blockquote': {
        const inner = (node.content || []).map((c) => walkBlock(c)).filter(Boolean).join('\n')
        return inner
          .split('\n')
          .map((l) => `> ${l}`)
          .join('\n')
      }
      case 'bulletList':
        return (node.content || [])
          .map((item) => {
            const text = (item.content || []).map((c) => walkBlock(c, '  ')).filter(Boolean).join('\n')
            return `${listPrefix}- ${text}`
          })
          .join('\n')
      case 'orderedList':
        return (node.content || [])
          .map((item, idx) => {
            const text = (item.content || []).map((c) => walkBlock(c, '   ')).filter(Boolean).join('\n')
            return `${listPrefix}${idx + 1}. ${text}`
          })
          .join('\n')
      case 'horizontalRule':
        return '---'
      case 'table':
        return serializeTableNode(node)
      case 'image': {
        const url = String(node.attrs?.assetUrl || node.attrs?.src || '')
        const alt = String(node.attrs?.caption || node.attrs?.alt || '图片')
        return url ? `![${alt}](${url})` : ''
      }
      default:
        return serializeInlineNodes(node.content)
    }
  }

  for (const child of doc.content) {
    const rendered = walkBlock(child).trim()
    if (rendered) {
      parts.push(rendered)
    }
  }
  return parts.join('\n\n')
}
