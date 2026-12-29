/**
 * 对话框临时附件纯客户端文本/视觉提取器（仅保留在当前会话记录，绝不上传或写入知识库）。
 * 复用前端已安装的 MIT/Apache-2.0 库懒加载提取：
 * - 图片（PNG/JPG/WEBP/GIF）：读取 DataURL 与尺寸供 Vision 模型解析
 * - 纯文本 / Markdown / 代码 / CSV / JSON：原生 File.text()
 * - PDF：懒加载 pdfjs-dist 提取前若干页文本
 * - DOCX：懒加载 mammoth.extractRawText
 * - PPTX：懒加载 jszip 解析 ppt/slides/slide*.xml 文本节点
 * - XLSX：懒加载 exceljs 读取前几个 Sheet 关键表格文本
 */

export interface SessionAttachment {
  id: string
  name: string
  ext: string
  sizeBytes: number
  kind: 'image' | 'document'
  status: 'reading' | 'ready' | 'error'
  /** 图片 DataURL（仅 kind === 'image'） */
  dataUrl?: string
  width?: number
  height?: number
  /** 提取后的纯文本摘要（仅用于当前会话发送上下文，不入知识库） */
  extractedText?: string
  /** 页数或行数等轻量提示 */
  metaLabel?: string
  errorMsg?: string
}

const MAX_EXTRACTED_CHARS = 12000
const MAX_PDF_PAGES = 25

export function formatFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(bytes < 10 * 1024 ? 1 : 0)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

export function getFileExt(filename: string): string {
  const idx = filename.lastIndexOf('.')
  if (idx < 0 || idx === filename.length - 1) return ''
  return filename.slice(idx + 1).toLowerCase()
}

export function isImageFile(file: File): boolean {
  const ext = getFileExt(file.name)
  return file.type.startsWith('image/') || ['png', 'jpg', 'jpeg', 'webp', 'gif', 'bmp'].includes(ext)
}

function readImageDataUrl(file: File): Promise<{ dataUrl: string; width: number; height: number }> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = () => reject(new Error('读取图片失败'))
    reader.onload = () => {
      const dataUrl = String(reader.result || '')
      const img = new Image()
      img.onload = () => resolve({ dataUrl, width: img.naturalWidth || 0, height: img.naturalHeight || 0 })
      img.onerror = () => resolve({ dataUrl, width: 0, height: 0 })
      img.src = dataUrl
    }
    reader.readAsDataURL(file)
  })
}

async function extractPdfText(file: File): Promise<{ text: string; metaLabel: string }> {
  const [pdfjsLib, workerUrlMod] = await Promise.all([
    import('pdfjs-dist/legacy/build/pdf.mjs'),
    import('pdfjs-dist/legacy/build/pdf.worker.min.mjs?url'),
  ])
  if (pdfjsLib.GlobalWorkerOptions) {
    pdfjsLib.GlobalWorkerOptions.workerSrc = workerUrlMod.default
  }
  const buf = await file.arrayBuffer()
  const loadingTask = pdfjsLib.getDocument({ data: new Uint8Array(buf) })
  const doc = await loadingTask.promise
  const totalPages = doc.numPages
  const limit = Math.min(totalPages, MAX_PDF_PAGES)
  const parts: string[] = []
  let totalChars = 0

  try {
    for (let p = 1; p <= limit; p += 1) {
      const page = await doc.getPage(p)
      const content = await page.getTextContent()
      const line = content.items
        .map((it) => ('str' in it ? String(it.str) : ''))
        .join(' ')
        .replace(/\s+/g, ' ')
        .trim()
      if (line) {
        const block = `[第 ${p} 页]\n${line}`
        parts.push(block)
        totalChars += block.length
      }
      if (totalChars >= MAX_EXTRACTED_CHARS) break
    }
  } finally {
    await loadingTask.destroy().catch(() => undefined)
  }

  const text = parts.join('\n\n').slice(0, MAX_EXTRACTED_CHARS)
  const metaLabel =
    totalPages > limit ? `${totalPages} 页 · 已提取前 ${limit} 页` : `${totalPages} 页`
  return {
    text: text || '（该 PDF 未检测到可复制文本层，可能为纯扫描图片 PDF）',
    metaLabel,
  }
}

async function extractDocxText(file: File): Promise<{ text: string; metaLabel: string }> {
  const mammothMod = (await import('mammoth')) as {
    default?: { extractRawText: (opts: { arrayBuffer: ArrayBuffer }) => Promise<{ value: string }> }
    extractRawText?: (opts: { arrayBuffer: ArrayBuffer }) => Promise<{ value: string }>
  }
  const mammoth = mammothMod.default || mammothMod
  const arrayBuffer = await file.arrayBuffer()
  if (!mammoth.extractRawText) {
    throw new Error('DOCX 解析器不可用')
  }
  const res = await mammoth.extractRawText({ arrayBuffer })
  const clean = (res.value || '').replace(/\n{3,}/g, '\n\n').trim()
  return {
    text: clean.slice(0, MAX_EXTRACTED_CHARS) || '（Word 文档正文为空）',
    metaLabel: formatFileSize(file.size),
  }
}

async function extractPptxText(file: File): Promise<{ text: string; metaLabel: string }> {
  const JSZipMod = (await import('jszip')) as { default?: typeof import('jszip') }
  const JSZip = JSZipMod.default || (JSZipMod as unknown as typeof import('jszip'))
  const zip = await JSZip.loadAsync(await file.arrayBuffer())
  const slideNames = Object.keys(zip.files)
    .filter((name) => /^ppt\/slides\/slide\d+\.xml$/i.test(name))
    .sort((a, b) => {
      const na = Number(a.match(/slide(\d+)\.xml/i)?.[1] || 0)
      const nb = Number(b.match(/slide(\d+)\.xml/i)?.[1] || 0)
      return na - nb
    })

  const parser = new DOMParser()
  const parts: string[] = []
  let totalChars = 0

  for (let i = 0; i < slideNames.length; i += 1) {
    const entry = zip.files[slideNames[i]!]
    if (!entry) continue
    const xmlStr = await entry.async('string')
    const xmlDoc = parser.parseFromString(xmlStr, 'application/xml')
    const nodes = Array.from(xmlDoc.getElementsByTagName('a:t'))
    const text = nodes
      .map((n) => n.textContent?.trim() || '')
      .filter(Boolean)
      .join(' ')
    if (text) {
      const block = `[幻灯片 ${i + 1}]\n${text}`
      parts.push(block)
      totalChars += block.length
    }
    if (totalChars >= MAX_EXTRACTED_CHARS) break
  }

  return {
    text: parts.join('\n\n').slice(0, MAX_EXTRACTED_CHARS) || '（PPTX 未提取到文本内容）',
    metaLabel: `${slideNames.length} 页幻灯片`,
  }
}

async function extractXlsxText(file: File): Promise<{ text: string; metaLabel: string }> {
  const ExcelJSMod = await import('exceljs')
  const Workbook = ExcelJSMod.Workbook || ExcelJSMod.default?.Workbook
  const wb = new Workbook()
  await wb.xlsx.load(await file.arrayBuffer())
  const parts: string[] = []
  let totalChars = 0
  let sheetCount = 0

  wb.eachSheet((sheet) => {
    sheetCount += 1
    if (totalChars >= MAX_EXTRACTED_CHARS || sheetCount > 5) return
    const rows: string[] = []
    sheet.eachRow({ includeEmpty: false }, (row, rowNum) => {
      if (rowNum > 80 || totalChars >= MAX_EXTRACTED_CHARS) return
      const vals = Array.isArray(row.values)
        ? row.values
            .slice(1)
            .map((v) => (v == null ? '' : typeof v === 'object' ? JSON.stringify(v) : String(v)))
        : []
      const line = vals.join(' | ').trim()
      if (line) {
        rows.push(line)
        totalChars += line.length
      }
    })
    if (rows.length > 0) {
      parts.push(`[工作表：${sheet.name}]\n${rows.join('\n')}`)
    }
  })

  return {
    text: parts.join('\n\n').slice(0, MAX_EXTRACTED_CHARS) || '（表格内容为空）',
    metaLabel: `${sheetCount} 个工作表`,
  }
}

/**
 * 仅在浏览器/桌面本地提取会话临时附件，绝不触发任何知识库入库接口。
 */
export async function extractSessionAttachment(file: File): Promise<SessionAttachment> {
  const id = `sess-att-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`
  const ext = getFileExt(file.name)

  if (isImageFile(file)) {
    if (file.size > 10 * 1024 * 1024) {
      return {
        id,
        name: file.name,
        ext: ext || 'png',
        sizeBytes: file.size,
        kind: 'image',
        status: 'error',
        errorMsg: '单张图片不能超过 10MB',
      }
    }
    const { dataUrl, width, height } = await readImageDataUrl(file)
    return {
      id,
      name: file.name,
      ext: ext || 'png',
      sizeBytes: file.size,
      kind: 'image',
      status: 'ready',
      dataUrl,
      width,
      height,
      metaLabel: width && height ? `${width}×${height}` : formatFileSize(file.size),
    }
  }

  if (file.size > 30 * 1024 * 1024) {
    return {
      id,
      name: file.name,
      ext,
      sizeBytes: file.size,
      kind: 'document',
      status: 'error',
      errorMsg: '会话临时文档请控制在 30MB 以内（大体积资料请前往「我的知识库」上传索引）',
    }
  }

  try {
    let text = ''
    let metaLabel = formatFileSize(file.size)

    if (ext === 'pdf') {
      const res = await extractPdfText(file)
      text = res.text
      metaLabel = res.metaLabel
    } else if (ext === 'docx') {
      const res = await extractDocxText(file)
      text = res.text
      metaLabel = res.metaLabel
    } else if (ext === 'pptx') {
      const res = await extractPptxText(file)
      text = res.text
      metaLabel = res.metaLabel
    } else if (ext === 'xlsx') {
      const res = await extractXlsxText(file)
      text = res.text
      metaLabel = res.metaLabel
    } else {
      const raw = (await file.text()).trim()
      text = raw.slice(0, MAX_EXTRACTED_CHARS) || '（文件内容为空）'
      metaLabel = `${formatFileSize(file.size)} · 会话临时`
    }

    return {
      id,
      name: file.name,
      ext: ext || 'txt',
      sizeBytes: file.size,
      kind: 'document',
      status: 'ready',
      extractedText: text,
      metaLabel,
    }
  } catch (err) {
    return {
      id,
      name: file.name,
      ext,
      sizeBytes: file.size,
      kind: 'document',
      status: 'error',
      errorMsg: err instanceof Error ? err.message : '本地读取失败',
    }
  }
}

/**
 * 将会话临时文档内容编排进当轮消息上下文（用户消息展示层可解析 `<!--SMLOS_ATTACH_META:...-->` 优雅显示文件芯片）。
 */
export function buildMessageWithSessionAttachments(
  userText: string,
  attachments: SessionAttachment[],
): { displayAndStoredText: string; attachmentSummaryNames: string[] } {
  const readyDocs = attachments.filter(
    (a) => a.kind === 'document' && a.status === 'ready' && a.extractedText,
  )
  const readyImgs = attachments.filter((a) => a.kind === 'image' && a.status === 'ready')
  const names = [...readyImgs.map((i) => i.name), ...readyDocs.map((d) => d.name)]

  if (readyDocs.length === 0) {
    return { displayAndStoredText: userText, attachmentSummaryNames: names }
  }

  // 控制总附带文本在 6200 字内，兼顾大模型上下文窗口与当前云端 V2 8000 字上限兼容
  const totalBudget = 6200
  const perDocLimit = Math.max(1200, Math.floor(totalBudget / readyDocs.length))
  const docBlocks = readyDocs
    .map((doc) => {
      const snippet = (doc.extractedText || '').slice(0, perDocLimit)
      return `【会话临时附件：${doc.name}（${doc.metaLabel || formatFileSize(doc.sizeBytes)}）】\n${snippet}`
    })
    .join('\n\n')

  const headerTags = readyDocs.map((d) => `📎 ${d.name}`).join('  ')
  const finalPrompt = `${userText}\n\n${headerTags}\n\n<details><summary>已附带会话临时文档上下文（仅当前会话有效，未写入知识库）</summary>\n\n${docBlocks}\n\n</details>`
  return {
    displayAndStoredText: finalPrompt,
    attachmentSummaryNames: names,
  }
}
