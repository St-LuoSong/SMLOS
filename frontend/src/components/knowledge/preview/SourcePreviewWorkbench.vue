<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  Code2,
  Columns2,
  Copy,
  Crop,
  Download,
  Eye,
  FileText,
  Highlighter,
  Languages,
  Loader2,
  Maximize2,
  MessageSquareText,
  Minimize2,
  MoreHorizontal,
  NotebookPen,
  RefreshCw,
  RotateCw,
  Sparkles,
  Star,
  Volume2,
  ZoomIn,
  ZoomOut,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import DocxHtmlPreviewPane from './DocxHtmlPreviewPane.vue'
import PdfPreviewPane, { type PdfLayoutMode, type PdfOutlineNode } from './PdfPreviewPane.vue'
import SpreadsheetPreviewPane from './SpreadsheetPreviewPane.vue'

const PptxPreviewPane = defineAsyncComponent(() => import('./PptxPreviewPane.vue'))
import { extractApiError } from '@/services/http'
import {
  buildSourcePreviewStreamUrl,
  downloadKbSourceFile,
  explainPreviewCropVision,
  fetchKbSourceFileBlob,
  fetchSourcePreviewBlob,
  type KbSourceFileItem,
  type NormalizedRect,
  type SourceAnnotationColor,
  type SourceAnnotationItem,
  type VisionCropExplainResult,
} from '@/services/knowledge'
import { renderSafeMarkdown } from '@/utils/markdown'
import { extractMarkdownOutline, type FlatOutlineEntry } from '@/utils/sourceOutlineExtractor'

// 记住服务端是否未开启 LibreOffice 转换，避免每个 .docx / .pptx 都先吃一次 503 探测延迟
let officeServerPreviewUnavailable = false

export type CompanionTab = 'notes' | 'ai' | 'annotations'

const props = defineProps<{
  kbId: string
  file: KbSourceFileItem
  targetPage?: number | null
  highlightPulseSeq?: number
  isDark: boolean
  companionOpen: boolean
  companionTab: CompanionTab
  annotations: SourceAnnotationItem[]
  activeAnnotationId?: string | null
  canEditNotes: boolean
}>()

const emit = defineEmits<{
  (e: 'open-companion', tab: CompanionTab): void
  (e: 'toggle-companion', tab: CompanionTab): void
  (e: 'page-change', pageNo: number, totalPages: number): void
  (e: 'outline-loaded', fileId: string, outline: PdfOutlineNode[]): void
  (e: 'active-outline-change', fileId: string, anchorId: string): void
  (
    e: 'ask-ai',
    payload: {
      text: string
      fileId: string
      filename: string
      pageNo: number
      locationLabel: string
      mode?: 'explain' | 'translate'
    },
  ): void
  (
    e: 'add-highlight',
    payload: { text: string; fileId: string; filename: string; pageNo: number; locationLabel: string },
  ): void
  (
    e: 'excerpt-to-note',
    payload: { text: string; fileId: string; filename: string; pageNo: number; locationLabel: string },
  ): void
  (
    e: 'create-annotation',
    payload: {
      pageNo: number
      locationLabel: string
      annotationType: 'HIGHLIGHT' | 'NOTE' | 'AREA'
      color: SourceAnnotationColor
      quoteText?: string
      noteContent?: string
      rects: NormalizedRect[]
    },
  ): void
  (e: 'select-annotation', annotationId: string): void
  (
    e: 'insert-crop-to-note',
    payload: {
      dataUrl: string
      fileId: string
      filename: string
      pageNo: number
      locationLabel: string
      extraMarkdown?: string
    },
  ): void
}>()

const shellRef = ref<HTMLElement | null>(null)
const pdfPaneRef = ref<InstanceType<typeof PdfPreviewPane> | null>(null)
const pptxPaneRef = ref<any>(null)
const docxPaneRef = ref<InstanceType<typeof DocxHtmlPreviewPane> | null>(null)

// 预览状态
const previewState = ref<
  'IDLE' | 'LOADING' | 'CONVERTING' | 'READY' | 'DOCX_HTML' | 'PPTX_NATIVE' | 'UNAVAILABLE'
>('IDLE')
const previewBlob = ref<Blob | null>(null)
const pdfStreamUrl = ref<string | null>(null)
const downloadProgressText = ref('')
const downloadProgressPct = ref<number | null>(null)
const docxFallbackBlob = ref<Blob | null>(null)
const pptxFallbackBlob = ref<Blob | null>(null)
const previewError = ref('')
const retryCountdown = ref(0)
const currentPageNo = ref(1)
const totalPagesCount = ref(props.file.pageCount || 1)
const pdfLayoutMode = ref<PdfLayoutMode>('fit-width')
const isFullscreen = ref(false)

// 图片/MD 原生预览状态
const imageBlobUrl = ref<string | null>(null)
const imageScale = ref(1)
const imageRotate = ref(0)
const imageCropMode = ref(false)
const imageElRef = ref<HTMLImageElement | null>(null)
const imageCropStart = ref<{ x: number; y: number } | null>(null)
const imageCropCurrent = ref<{ x: number; y: number } | null>(null)
const textContent = ref('')
const textRawMode = ref(false)
const mdPaperTone = ref<'white' | 'warm' | 'sage' | 'dark'>(props.isDark ? 'dark' : 'white')

// 框选 Vision 推导弹窗
const visionDrawerOpen = ref(false)
const visionCropDataUrl = ref('')
const visionCropPageNo = ref(1)
const visionCropLocation = ref('第 1 页')
const visionQuestion = ref('')
const visionRunning = ref(false)
const visionResult = ref<VisionCropExplainResult | null>(null)
const visionError = ref('')

let activeAbortController: AbortController | null = null
let pollTimer: number | null = null
let loadSerial = 0

const fileExtLower = computed(() => (props.file.fileExt || '').toLowerCase())
const previewKind = computed<'pdf' | 'pptx' | 'sheet' | 'image' | 'text' | 'unsupported'>(() => {
  const ext = fileExtLower.value
  if (ext === 'pptx') return 'pptx'
  if (['pdf', 'docx'].includes(ext)) return 'pdf'
  if (['xlsx', 'csv'].includes(ext)) return 'sheet'
  if (['png', 'jpg', 'jpeg', 'webp'].includes(ext)) return 'image'
  if (['md', 'txt'].includes(ext)) return 'text'
  return 'unsupported'
})

const renderedTextSections = computed<string[]>(() => {
  const raw = textContent.value
  if (!raw) return []
  // 超长 Markdown 按顶级标题或段落组切段渲染，每段各自命中 markdown.ts 320 条 LRU 缓存
  if (raw.length <= 12000) {
    return [renderSafeMarkdown(raw)]
  }
  const blocks: string[] = []
  const lines = raw.replace(/\r\n/g, '\n').split('\n')
  let buf: string[] = []
  let bufChars = 0
  let inFence = false
  for (const line of lines) {
    const trimmed = line.trim()
    if (/^(`{3,}|~{3,})/.test(trimmed)) inFence = !inFence
    if (!inFence && /^#{1,2}\s+/.test(trimmed) && bufChars >= 3500) {
      blocks.push(buf.join('\n'))
      buf = [line]
      bufChars = line.length
    } else {
      buf.push(line)
      bufChars += line.length + 1
    }
  }
  if (buf.length > 0) blocks.push(buf.join('\n'))
  return blocks.map((b) => renderSafeMarkdown(b))
})

const mdViewportRef = ref<HTMLElement | null>(null)
const mdArticleRef = ref<HTMLElement | null>(null)
let mdScrollSpyObserver: IntersectionObserver | null = null
let mdFlashTimer: number | null = null
let mdFlatOutline: FlatOutlineEntry[] = []

function disconnectMdScrollSpy() {
  if (mdScrollSpyObserver) {
    mdScrollSpyObserver.disconnect()
    mdScrollSpyObserver = null
  }
}

function bindMdOutlineAndScrollSpy() {
  disconnectMdScrollSpy()
  if (fileExtLower.value !== 'md' || textRawMode.value || !textContent.value) return
  const extracted = extractMarkdownOutline(textContent.value, props.file.contentSha256 || props.file.id)
  mdFlatOutline = extracted.flat
  if (extracted.tree.length > 0) {
    emit('outline-loaded', props.file.id, extracted.tree)
  }
  void nextTick(() => {
    const article = mdArticleRef.value
    if (!article || mdFlatOutline.length === 0) return
    const headingEls = Array.from(article.querySelectorAll('h1, h2, h3, h4, h5, h6')) as HTMLElement[]
    const boundEls: HTMLElement[] = []
    headingEls.forEach((el, idx) => {
      const entry = mdFlatOutline[idx]
      if (!entry) return
      el.setAttribute('id', entry.anchorId)
      el.setAttribute('data-outline-anchor', entry.anchorId)
      boundEls.push(el)
    })
    if (boundEls.length === 0 || typeof IntersectionObserver === 'undefined') return
    mdScrollSpyObserver = new IntersectionObserver(
      (entries) => {
        const visible = entries
          .filter((e) => e.isIntersecting)
          .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top)
        if (visible.length > 0) {
          const anchorId = (visible[0].target as HTMLElement).getAttribute('data-outline-anchor') || ''
          if (anchorId) {
            emit('active-outline-change', props.file.id, anchorId)
          }
        }
      },
      {
        root: mdViewportRef.value || null,
        rootMargin: '-12% 0px -72% 0px',
        threshold: 0.01,
      },
    )
    boundEls.forEach((el) => mdScrollSpyObserver?.observe(el))
  })
}

const renderedVisionHtml = computed(() =>
  visionResult.value?.explanationMarkdown ? renderSafeMarkdown(visionResult.value.explanationMarkdown) : '',
)

const layoutLabelText = computed(() => {
  if (previewState.value === 'DOCX_HTML') return 'Word 原貌排版'
  if (previewState.value === 'PPTX_NATIVE' || previewKind.value === 'pptx') return '16:9 幻灯片放映'
  if (previewKind.value !== 'pdf') return fileExtLower.value.toUpperCase()
  if (pdfLayoutMode.value === 'spread') return '双页视图'
  if (pdfLayoutMode.value === 'fit-width') return '适合页宽'
  return '单页视图'
})

function cleanupPreviewResources() {
  if (pollTimer) {
    window.clearTimeout(pollTimer)
    pollTimer = null
  }
  if (activeAbortController) {
    activeAbortController.abort()
    activeAbortController = null
  }
  if (imageBlobUrl.value) {
    URL.revokeObjectURL(imageBlobUrl.value)
    imageBlobUrl.value = null
  }
}

function updateDownloadProgress(mySerial: number, loaded: number, total: number) {
  if (mySerial !== loadSerial) return
  const totalHint = total > 0 ? total : Number(props.file.fileSizeBytes || 0)
  if (totalHint > 0) {
    const pct = Math.min(100, Math.round((loaded / totalHint) * 100))
    downloadProgressPct.value = pct
    downloadProgressText.value = `已加载 ${formatDownloadSize(loaded)} / ${formatDownloadSize(totalHint)} · ${pct}%`
  } else if (loaded > 0) {
    downloadProgressText.value = `已加载 ${formatDownloadSize(loaded)}...`
  }
}

async function tryLoadDocxMammothFallback(mySerial: number) {
  downloadProgressPct.value = 0
  downloadProgressText.value = `正在下载 Word 原件（0 / ${formatDownloadSize(Number(props.file.fileSizeBytes || 0))}）...`
  try {
    const rawBlob = await fetchKbSourceFileBlob(
      props.kbId,
      props.file.id,
      activeAbortController?.signal,
      (loaded, total) => updateDownloadProgress(mySerial, loaded, total),
    )
    if (mySerial !== loadSerial) return
    docxFallbackBlob.value = rawBlob
    previewState.value = 'DOCX_HTML'
  } catch (err: any) {
    if (err?.code === 'ERR_CANCELED' || err?.name === 'AbortError') return
    if (mySerial !== loadSerial) return
    previewState.value = 'UNAVAILABLE'
    previewError.value = extractApiError(err, 'Word 文档预览加载失败，请下载原件查看')
  }
}

async function tryLoadPptxNativeFallback(mySerial: number) {
  downloadProgressPct.value = 0
  downloadProgressText.value = `正在下载 PPTX 原件（0 / ${formatDownloadSize(Number(props.file.fileSizeBytes || 0))}）...`
  try {
    const rawBlob = await fetchKbSourceFileBlob(
      props.kbId,
      props.file.id,
      activeAbortController?.signal,
      (loaded, total) => updateDownloadProgress(mySerial, loaded, total),
    )
    if (mySerial !== loadSerial) return
    pptxFallbackBlob.value = rawBlob
    previewState.value = 'PPTX_NATIVE'
  } catch (err: any) {
    if (err?.code === 'ERR_CANCELED' || err?.name === 'AbortError') return
    if (mySerial !== loadSerial) return
    previewState.value = 'UNAVAILABLE'
    previewError.value = extractApiError(err, 'PPTX 演示文稿预览加载失败，请下载原件查看')
  }
}

function formatDownloadSize(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  if (bytes >= 1024) return `${Math.round(bytes / 1024)} KB`
  return `${bytes} B`
}

async function loadPreview(serial?: number) {
  const mySerial = serial ?? ++loadSerial
  cleanupPreviewResources()
  previewBlob.value = null
  pdfStreamUrl.value = null
  downloadProgressText.value = ''
  downloadProgressPct.value = null
  docxFallbackBlob.value = null
  pptxFallbackBlob.value = null
  textContent.value = ''
  previewError.value = ''
  imageScale.value = 1
  imageRotate.value = 0
  imageCropMode.value = false

  if (previewKind.value === 'unsupported') {
    previewState.value = 'UNAVAILABLE'
    previewError.value = `暂不支持在线高保真预览 .${fileExtLower.value} 文件，请下载原件查看`
    return
  }

  // 原生 PDF 直接走 HTTP 206 Range 分片流式预览，不再整包等待下载整份文件（300+ 页大文件在低带宽下可数秒首屏开屏）
  if (fileExtLower.value === 'pdf') {
    pdfStreamUrl.value = buildSourcePreviewStreamUrl(props.kbId, props.file.id)
    previewState.value = 'READY'
    return
  }

  previewState.value = 'LOADING'
  activeAbortController = new AbortController()

  // 若已知后端未开启 LibreOffice 转换且非已缓存 READY，直接走前端专属原貌渲染，跳过冗余 503 探测与 136B 误报进度
  if (
    officeServerPreviewUnavailable &&
    (fileExtLower.value === 'docx' || fileExtLower.value === 'pptx') &&
    props.file.previewStatus !== 'READY'
  ) {
    if (fileExtLower.value === 'docx') {
      await tryLoadDocxMammothFallback(mySerial)
    } else {
      await tryLoadPptxNativeFallback(mySerial)
    }
    return
  }

  try {
    const res = await fetchSourcePreviewBlob(
      props.kbId,
      props.file.id,
      activeAbortController.signal,
      (loaded, total) => {
        // 避免把 503 错误 JSON（约 136 B）误写进大文件进度条
        if (loaded < 512 && (fileExtLower.value === 'docx' || fileExtLower.value === 'pptx')) return
        updateDownloadProgress(mySerial, loaded, total)
      },
    )
    if (mySerial !== loadSerial) return

    if (res.status === 'CONVERTING') {
      previewState.value = 'CONVERTING'
      retryCountdown.value = res.retryAfterSec
      pollTimer = window.setTimeout(() => {
        if (mySerial === loadSerial) {
          void loadPreview(mySerial)
        }
      }, res.retryAfterSec * 1000)
      return
    }

    if (res.status === 'UNAVAILABLE') {
      if (res.statusCode === 503) {
        officeServerPreviewUnavailable = true
      }
      // 双保险：当后端未开启 LibreOffice 转换返回 503 时，.docx / .pptx 自动切换前端专属原貌渲染
      if (fileExtLower.value === 'docx') {
        await tryLoadDocxMammothFallback(mySerial)
        return
      }
      if (fileExtLower.value === 'pptx') {
        await tryLoadPptxNativeFallback(mySerial)
        return
      }
      previewState.value = 'UNAVAILABLE'
      previewError.value = res.message
      return
    }

    previewBlob.value = res.blob
    if (previewKind.value === 'image') {
      imageBlobUrl.value = URL.createObjectURL(res.blob)
    } else if (previewKind.value === 'text') {
      textContent.value = await res.blob.text()
    }
    previewState.value = 'READY'
    if (previewKind.value === 'text' && fileExtLower.value === 'md') {
      bindMdOutlineAndScrollSpy()
    }
  } catch (err: any) {
    if (err?.code === 'ERR_CANCELED' || err?.name === 'CanceledError' || err?.name === 'AbortError') {
      return
    }
    if (mySerial !== loadSerial) return
    if (fileExtLower.value === 'docx') {
      await tryLoadDocxMammothFallback(mySerial)
      return
    }
    if (fileExtLower.value === 'pptx') {
      await tryLoadPptxNativeFallback(mySerial)
      return
    }
    previewState.value = 'UNAVAILABLE'
    previewError.value = extractApiError(err, '原件预览加载失败，请下载原件查看')
  }
}

async function handleDownloadOriginal() {
  try {
    await downloadKbSourceFile(props.kbId, props.file.id, props.file.originalFilename)
  } catch (err) {
    ElMessage.error(extractApiError(err, '下载原件失败'))
  }
}

async function toggleFullscreen() {
  const el = shellRef.value
  if (!el) return
  try {
    if (!document.fullscreenElement) {
      await el.requestFullscreen()
      isFullscreen.value = true
    } else {
      await document.exitFullscreen()
      isFullscreen.value = false
    }
  } catch {
    isFullscreen.value = !isFullscreen.value
  }
}

function handleFullscreenChange() {
  isFullscreen.value = Boolean(document.fullscreenElement)
}

function handlePageChange(pageNo: number, total: number) {
  currentPageNo.value = pageNo
  totalPagesCount.value = total
  emit('page-change', pageNo, total)
}

function handleTopbarMoreCommand(cmd: string) {
  if (cmd === 'fullscreen') {
    void toggleFullscreen()
  } else if (cmd === 'download') {
    void handleDownloadOriginal()
  } else if (cmd === 'reload') {
    void loadPreview()
  }
}

function jumpToPage(pageNo: number) {
  if (pdfPaneRef.value) {
    void pdfPaneRef.value.jumpToPage(pageNo, true)
  } else if (pptxPaneRef.value?.jumpToPage) {
    void pptxPaneRef.value.jumpToPage(pageNo)
  } else if (docxPaneRef.value?.jumpToPage) {
    docxPaneRef.value.jumpToPage(pageNo)
  } else if (previewKind.value === 'text' && mdFlatOutline[pageNo - 1]) {
    jumpToAnchor(mdFlatOutline[pageNo - 1].anchorId)
  }
}

function jumpToAnchor(anchorId: string) {
  if (!anchorId) return
  if (docxPaneRef.value?.jumpToAnchor) {
    docxPaneRef.value.jumpToAnchor(anchorId)
    return
  }
  if (previewKind.value === 'text' && mdArticleRef.value) {
    const target = mdArticleRef.value.querySelector(`[id="${CSS.escape(anchorId)}"]`) as HTMLElement | null
    if (target) {
      target.scrollIntoView({ behavior: 'smooth', block: 'start' })
      target.classList.remove('is-outline-flash')
      void target.offsetWidth
      target.classList.add('is-outline-flash')
      if (mdFlashTimer !== null) window.clearTimeout(mdFlashTimer)
      mdFlashTimer = window.setTimeout(() => {
        target.classList.remove('is-outline-flash')
        mdFlashTimer = null
      }, 1400)
      emit('active-outline-change', props.file.id, anchorId)
    }
  }
}

/* ============================================================================
 * 文本原件划词 & 图片框选
 * ============================================================================ */

function triggerTextSelection(action: 'explain' | 'translate' | 'highlight' | 'excerpt' | 'annotate' | 'speak') {
  const text = window.getSelection()?.toString().replace(/\s+/g, ' ').trim() || ''
  if (!text) {
    ElMessage.info('请先在正文区域划选一段文字')
    return
  }
  if (action === 'speak') {
    if (!('speechSynthesis' in window)) {
      ElMessage.warning('当前浏览器不支持原生语音朗读')
      return
    }
    window.speechSynthesis.cancel()
    const utter = new SpeechSynthesisUtterance(text.slice(0, 600))
    utter.lang = /[\u4e00-\u9fa5]/.test(text) ? 'zh-CN' : 'en-US'
    window.speechSynthesis.speak(utter)
    ElMessage.success('正在朗读所选内容')
    return
  }
  const base = {
    text,
    fileId: props.file.id,
    filename: props.file.originalFilename,
    pageNo: 1,
    locationLabel: '全文',
  }
  if (action === 'explain' || action === 'translate') {
    emit('ask-ai', { ...base, mode: action })
  } else if (action === 'highlight') {
    emit('add-highlight', base)
  } else if (action === 'excerpt') {
    emit('excerpt-to-note', base)
  } else {
    emit('create-annotation', {
      pageNo: 1,
      locationLabel: '全文',
      annotationType: 'HIGHLIGHT',
      color: 'amber',
      quoteText: text,
      rects: [],
    })
  }
}

function handleImageCropDown(evt: MouseEvent) {
  if (!imageCropMode.value || !imageElRef.value || evt.button !== 0) return
  const rect = imageElRef.value.getBoundingClientRect()
  imageCropStart.value = {
    x: Math.max(0, Math.min(rect.width, evt.clientX - rect.left)),
    y: Math.max(0, Math.min(rect.height, evt.clientY - rect.top)),
  }
  imageCropCurrent.value = { ...imageCropStart.value }
}

function handleImageCropMove(evt: MouseEvent) {
  if (!imageCropStart.value || !imageElRef.value) return
  const rect = imageElRef.value.getBoundingClientRect()
  imageCropCurrent.value = {
    x: Math.max(0, Math.min(rect.width, evt.clientX - rect.left)),
    y: Math.max(0, Math.min(rect.height, evt.clientY - rect.top)),
  }
}

function handleImageCropUp() {
  if (!imageCropStart.value || !imageCropCurrent.value || !imageElRef.value) return
  const start = imageCropStart.value
  const end = imageCropCurrent.value
  imageCropStart.value = null
  imageCropCurrent.value = null

  const img = imageElRef.value
  const rect = img.getBoundingClientRect()
  const x = Math.min(start.x, end.x)
  const y = Math.min(start.y, end.y)
  const w = Math.abs(end.x - start.x)
  const h = Math.abs(end.y - start.y)
  if (w < 16 || h < 16 || rect.width <= 0 || rect.height <= 0) return

  const sx = Math.floor((x / rect.width) * img.naturalWidth)
  const sy = Math.floor((y / rect.height) * img.naturalHeight)
  const sw = Math.max(1, Math.floor((w / rect.width) * img.naturalWidth))
  const sh = Math.max(1, Math.floor((h / rect.height) * img.naturalHeight))

  const canvas = document.createElement('canvas')
  canvas.width = sw
  canvas.height = sh
  const ctx = canvas.getContext('2d')
  if (!ctx) return
  ctx.drawImage(img, sx, sy, sw, sh, 0, 0, sw, sh)
  const dataUrl = canvas.toDataURL('image/png')
  imageCropMode.value = false
  openVisionDrawer({ pageNo: 1, locationLabel: '原图框选', dataUrl })
}

/* ============================================================================
 * 框选区域 AI Vision 推导浮层
 * ============================================================================ */

function openVisionDrawer(payload: { pageNo: number; locationLabel: string; dataUrl: string }) {
  visionCropDataUrl.value = payload.dataUrl
  visionCropPageNo.value = payload.pageNo
  visionCropLocation.value = payload.locationLabel
  visionQuestion.value = ''
  visionResult.value = null
  visionError.value = ''
  visionDrawerOpen.value = true
  void runVisionExplain()
}

async function runVisionExplain() {
  if (!visionCropDataUrl.value) return
  visionRunning.value = true
  visionError.value = ''
  try {
    visionResult.value = await explainPreviewCropVision(props.kbId, props.file.id, {
      pageNo: visionCropPageNo.value,
      locationLabel: visionCropLocation.value,
      imageDataUrl: visionCropDataUrl.value,
      prompt: visionQuestion.value.trim() || undefined,
    })
  } catch (err) {
    visionError.value = extractApiError(
      err,
      'AI Vision 解析失败（请确认已在【AI 模型配置中心】配置可用的 VISION 多模态模型）',
    )
  } finally {
    visionRunning.value = false
  }
}

async function copyVisionMarkdown() {
  if (!visionResult.value?.explanationMarkdown) return
  try {
    await navigator.clipboard.writeText(visionResult.value.explanationMarkdown)
    ElMessage.success('已复制推导 Markdown')
  } catch {
    ElMessage.warning('剪贴板写入失败')
  }
}

function insertVisionResultToNote() {
  if (!visionCropDataUrl.value) return
  emit('insert-crop-to-note', {
    dataUrl: visionCropDataUrl.value,
    fileId: props.file.id,
    filename: props.file.originalFilename,
    pageNo: visionCropPageNo.value,
    locationLabel: visionCropLocation.value,
    extraMarkdown: visionResult.value?.explanationMarkdown || '',
  })
  visionDrawerOpen.value = false
}

function followUpVisionInTutor() {
  const md = visionResult.value?.explanationMarkdown || ''
  emit('ask-ai', {
    text: md || `[第 ${visionCropPageNo.value} 页框选截图]`,
    fileId: props.file.id,
    filename: props.file.originalFilename,
    pageNo: visionCropPageNo.value,
    locationLabel: visionCropLocation.value,
    mode: 'explain',
  })
  visionDrawerOpen.value = false
}

watch(
  () => [props.kbId, props.file.id] as const,
  () => {
    currentPageNo.value = props.targetPage || 1
    totalPagesCount.value = props.file.pageCount || 1
    void loadPreview()
  },
  { immediate: true },
)

watch(
  () => props.isDark,
  (dark) => {
    if (dark && mdPaperTone.value === 'white') mdPaperTone.value = 'dark'
    else if (!dark && mdPaperTone.value === 'dark') mdPaperTone.value = 'white'
  },
)

if (typeof document !== 'undefined') {
  document.addEventListener('fullscreenchange', handleFullscreenChange)
}

watch(textRawMode, (raw) => {
  if (!raw && fileExtLower.value === 'md' && textContent.value) {
    bindMdOutlineAndScrollSpy()
  } else {
    disconnectMdScrollSpy()
  }
})

onBeforeUnmount(() => {
  disconnectMdScrollSpy()
  if (mdFlashTimer !== null) window.clearTimeout(mdFlashTimer)
  cleanupPreviewResources()
  if (typeof document !== 'undefined') {
    document.removeEventListener('fullscreenchange', handleFullscreenChange)
  }
})

defineExpose({
  jumpToPage,
  jumpToAnchor,
})
</script>

<template>
  <!-- 透明无框预览壳层：不设置任何外框与不透明卡片底色 -->
  <div
    ref="shellRef"
    class="spw-borderless-shell"
    :class="{ 'is-dark': isDark, 'is-fullscreen': isFullscreen }"
  >
    <!-- 顶部极简透明信息栏：仅外露核心高频动作，其余小组件收纳至更多菜单 -->
    <header class="spw-topbar">
      <div class="spw-title-wrap">
        <slot name="topbar-leading" />
        <DocTypeIcon :ext="fileExtLower" :size="18" />
        <h3 class="spw-filename" :title="file.originalFilename">{{ file.originalFilename }}</h3>
        <span class="spw-readonly-pill">只读</span>
        <span class="spw-meta-chip">{{ totalPagesCount }} 页</span>
        <span class="spw-meta-chip">{{ layoutLabelText }}</span>
      </div>

      <div class="spw-actions">
        <button
          v-if="canEditNotes"
          type="button"
          class="spw-btn"
          :class="{ 'is-active': companionOpen && companionTab === 'notes' }"
          title="展开/收起右侧分屏对照笔记（60% / 40%）"
          @click="emit('toggle-companion', 'notes')"
        >
          <Columns2 :size="14" />
          <span>分屏笔记</span>
        </button>

        <button
          type="button"
          class="spw-btn"
          :class="{ 'is-active': companionOpen && companionTab === 'ai' }"
          title="展开/收起右侧 AI 本页助教"
          @click="emit('toggle-companion', 'ai')"
        >
          <Sparkles :size="14" />
          <span>AI 助教</span>
        </button>

        <button
          type="button"
          class="spw-btn"
          :class="{ 'is-active': companionOpen && companionTab === 'annotations' }"
          title="查看或管理该原件的批注与高亮"
          @click="emit('toggle-companion', 'annotations')"
        >
          <Highlighter :size="14" />
          <span>批注 ({{ annotations.length }})</span>
        </button>

        <el-dropdown trigger="click" placement="bottom-end" @command="handleTopbarMoreCommand">
          <button type="button" class="spw-btn is-icon-only" title="更多预览操作（沉浸全屏 / 下载原件 / 重新加载）">
            <MoreHorizontal :size="15" />
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="fullscreen">
                <span class="spw-dd-item">
                  <Minimize2 v-if="isFullscreen" :size="14" />
                  <Maximize2 v-else :size="14" />
                  <span>{{ isFullscreen ? '退出沉浸全屏' : '沉浸全屏阅读' }}</span>
                </span>
              </el-dropdown-item>
              <el-dropdown-item command="download">
                <span class="spw-dd-item">
                  <Download :size="14" />
                  <span>下载原始文件</span>
                </span>
              </el-dropdown-item>
              <el-dropdown-item command="reload" divided>
                <span class="spw-dd-item">
                  <RefreshCw :size="14" />
                  <span>重新加载预览</span>
                </span>
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </header>

    <!-- 主舞台（完全透明，无边界框） -->
    <div class="spw-stage">
      <div v-if="previewState === 'LOADING'" class="spw-state-panel">
        <Loader2 :size="28" class="spw-spin is-accent" />
        <p class="spw-state-title">正在加载原件预览流...</p>
        <p v-if="downloadProgressText" class="spw-state-desc">{{ downloadProgressText }}</p>
        <div v-if="downloadProgressPct !== null" class="spw-progress-track">
          <div class="spw-progress-fill" :style="{ width: `${downloadProgressPct}%` }" />
        </div>
      </div>

      <div v-else-if="previewState === 'CONVERTING'" class="spw-state-panel">
        <Loader2 :size="30" class="spw-spin is-accent" />
        <p class="spw-state-title">正在为 Office 文档生成高保真预览 PDF</p>
        <p class="spw-state-desc">
          后台单并发转换队列处理中，将于 {{ retryCountdown || 3 }} 秒后自动刷新；首次生成后将永久缓存复用。
        </p>
        <div class="spw-state-actions">
          <button type="button" class="spw-btn" @click="loadPreview()">
            <RefreshCw :size="14" />
            <span>立即刷新</span>
          </button>
          <button type="button" class="spw-btn is-primary" @click="handleDownloadOriginal">
            <Download :size="14" />
            <span>直接下载原件</span>
          </button>
        </div>
      </div>

      <div v-else-if="previewState === 'UNAVAILABLE'" class="spw-state-panel">
        <AlertTriangle :size="30" class="is-warn" />
        <p class="spw-state-title">当前原件暂无法在线渲染</p>
        <p class="spw-state-desc">{{ previewError }}</p>
        <div class="spw-state-actions">
          <button type="button" class="spw-btn" @click="loadPreview()">
            <RefreshCw :size="14" />
            <span>重新尝试</span>
          </button>
          <button type="button" class="spw-btn is-primary" @click="handleDownloadOriginal">
            <Download :size="14" />
            <span>下载原件查看</span>
          </button>
        </div>
      </div>

      <!-- DOCX 前端 mammoth 自动降级完整排版预览 -->
      <DocxHtmlPreviewPane
        v-else-if="previewState === 'DOCX_HTML' && docxFallbackBlob"
        ref="docxPaneRef"
        :blob="docxFallbackBlob"
        :filename="file.originalFilename"
        :file-hash="file.contentSha256"
        :is-dark="isDark"
        @outline-loaded="(outline) => emit('outline-loaded', file.id, outline)"
        @active-outline-change="(anchorId) => emit('active-outline-change', file.id, anchorId)"
        @ask-ai="emit('ask-ai', { ...$event, fileId: file.id, filename: file.originalFilename })"
        @add-highlight="
          emit('add-highlight', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @excerpt-to-note="
          emit('excerpt-to-note', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @create-annotation="
          emit('create-annotation', {
            pageNo: $event.pageNo,
            locationLabel: $event.locationLabel,
            annotationType: 'HIGHLIGHT',
            color: 'amber',
            quoteText: $event.text,
            rects: [],
          })
        "
      />

      <!-- PPTX 专属 16:9 幻灯片放映式预览（同时支持前端原生 .pptx 降级渲染 & 后端 LibreOffice PDF 高保真渲染） -->
      <PptxPreviewPane
        v-else-if="
          (previewState === 'PPTX_NATIVE' && pptxFallbackBlob) ||
          (previewKind === 'pptx' && previewBlob)
        "
        ref="pptxPaneRef"
        :blob="previewState === 'PPTX_NATIVE' ? pptxFallbackBlob : previewBlob"
        :render-source="previewState === 'PPTX_NATIVE' ? 'pptx' : 'pdf'"
        :filename="file.originalFilename"
        :target-page="targetPage"
        :is-dark="isDark"
        @page-change="handlePageChange"
        @outline-loaded="(outline) => emit('outline-loaded', file.id, outline)"
        @ask-ai="emit('ask-ai', { ...$event, fileId: file.id, filename: file.originalFilename })"
        @add-highlight="
          emit('add-highlight', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @excerpt-to-note="
          emit('excerpt-to-note', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @create-annotation="
          emit('create-annotation', {
            pageNo: $event.pageNo,
            locationLabel: $event.locationLabel,
            annotationType: 'HIGHLIGHT',
            color: 'amber',
            quoteText: $event.text,
            rects: [],
          })
        "
      />

      <!-- PDF / DOCX(PDF流) 统一无框 pdf.js 书籍阅读器预览（PDF 原件原生 206 Range 按页流式加载） -->
      <PdfPreviewPane
        v-else-if="previewKind === 'pdf' && (pdfStreamUrl || previewBlob)"
        ref="pdfPaneRef"
        :stream-url="pdfStreamUrl"
        :blob="previewBlob"
        :filename="file.originalFilename"
        :target-page="targetPage"
        :highlight-pulse-seq="highlightPulseSeq"
        :annotations="annotations"
        :active-annotation-id="activeAnnotationId"
        :is-dark="isDark"
        :companion-open="companionOpen"
        @page-change="handlePageChange"
        @outline-loaded="(outline) => emit('outline-loaded', file.id, outline)"
        @layout-change="pdfLayoutMode = $event"
        @ask-ai="emit('ask-ai', { ...$event, fileId: file.id, filename: file.originalFilename })"
        @add-highlight="
          emit('add-highlight', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @excerpt-to-note="
          emit('excerpt-to-note', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @create-annotation="emit('create-annotation', $event)"
        @select-annotation="emit('select-annotation', $event)"
        @vision-crop="openVisionDrawer"
        @insert-crop-to-note="
          emit('insert-crop-to-note', {
            ...$event,
            fileId: file.id,
            filename: file.originalFilename,
          })
        "
      />

      <!-- XLSX / CSV 只读多 Sheet 表格视图 -->
      <SpreadsheetPreviewPane
        v-else-if="previewKind === 'sheet' && previewBlob"
        :blob="previewBlob"
        :file-ext="fileExtLower"
        :filename="file.originalFilename"
        :is-dark="isDark"
        :has-split-editor="companionOpen"
        @ask-ai="emit('ask-ai', { ...$event, fileId: file.id, filename: file.originalFilename })"
        @add-highlight="
          emit('add-highlight', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
        @excerpt-to-note="
          emit('excerpt-to-note', { ...$event, fileId: file.id, filename: file.originalFilename })
        "
      />

      <!-- 图片原生预览 + 框选 AI Vision -->
      <div v-else-if="previewKind === 'image' && imageBlobUrl" class="spw-borderless-sub">
        <div class="spw-float-pill">
          <button
            type="button"
            class="spw-pill-btn"
            @click="imageScale = Math.max(0.4, Number((imageScale - 0.15).toFixed(2)))"
          >
            <ZoomOut :size="14" />
          </button>
          <span class="spw-zoom-text">{{ Math.round(imageScale * 100) }}%</span>
          <button
            type="button"
            class="spw-pill-btn"
            @click="imageScale = Math.min(2.5, Number((imageScale + 0.15).toFixed(2)))"
          >
            <ZoomIn :size="14" />
          </button>
          <button type="button" class="spw-pill-btn" @click="imageRotate = (imageRotate + 90) % 360">
            <RotateCw :size="14" />
            <span>旋转</span>
          </button>
          <button
            type="button"
            class="spw-pill-btn"
            :class="{ 'is-active': imageCropMode }"
            @click="imageCropMode = !imageCropMode"
          >
            <Crop :size="14" />
            <span>{{ imageCropMode ? '退出框选' : '框选 AI 解析' }}</span>
          </button>
        </div>
        <div class="spw-image-stage" :class="{ 'is-crop': imageCropMode }">
          <div
            class="spw-image-frame"
            @mousedown="handleImageCropDown"
            @mousemove="handleImageCropMove"
            @mouseup="handleImageCropUp"
          >
            <img
              ref="imageElRef"
              :src="imageBlobUrl"
              :alt="file.originalFilename"
              class="spw-image-el"
              :style="{ transform: `scale(${imageScale}) rotate(${imageRotate}deg)` }"
              draggable="false"
            />
            <div
              v-if="imageCropStart && imageCropCurrent"
              class="spw-img-crop-box"
              :style="{
                left: `${Math.min(imageCropStart.x, imageCropCurrent.x)}px`,
                top: `${Math.min(imageCropStart.y, imageCropCurrent.y)}px`,
                width: `${Math.abs(imageCropCurrent.x - imageCropStart.x)}px`,
                height: `${Math.abs(imageCropCurrent.y - imageCropStart.y)}px`,
              }"
            />
          </div>
        </div>
      </div>

      <!-- MD / TXT 完整原貌无框阅读 -->
      <div v-else-if="previewKind === 'text'" class="spw-borderless-sub">
        <div class="spw-float-pill">
          <button
            type="button"
            class="spw-pill-btn"
            :class="{ 'is-active': !textRawMode }"
            @click="textRawMode = false"
          >
            <Eye :size="13" />
            <span>完整排版</span>
          </button>
          <button
            type="button"
            class="spw-pill-btn"
            :class="{ 'is-active': textRawMode }"
            @click="textRawMode = true"
          >
            <Code2 :size="13" />
            <span>源码</span>
          </button>
          <span class="spw-pill-sep" />
          <div class="spw-tone-dots">
            <button
              type="button"
              class="tone-dot is-white"
              :class="{ 'is-active': mdPaperTone === 'white' }"
              title="洁白"
              @click="mdPaperTone = 'white'"
            />
            <button
              type="button"
              class="tone-dot is-warm"
              :class="{ 'is-active': mdPaperTone === 'warm' }"
              title="暖纸"
              @click="mdPaperTone = 'warm'"
            />
            <button
              type="button"
              class="tone-dot is-sage"
              :class="{ 'is-active': mdPaperTone === 'sage' }"
              title="豆沙绿"
              @click="mdPaperTone = 'sage'"
            />
            <button
              type="button"
              class="tone-dot is-dark"
              :class="{ 'is-active': mdPaperTone === 'dark' }"
              title="深色"
              @click="mdPaperTone = 'dark'"
            />
          </div>
          <span class="spw-pill-sep" />
          <button type="button" class="spw-pill-btn" @click="triggerTextSelection('explain')">
            <MessageSquareText :size="13" />
            <span>AI 解释</span>
          </button>
          <button type="button" class="spw-pill-btn" @click="triggerTextSelection('translate')">
            <Languages :size="13" />
            <span>翻译</span>
          </button>
          <button type="button" class="spw-pill-btn" @click="triggerTextSelection('speak')">
            <Volume2 :size="13" />
            <span>朗读</span>
          </button>
          <button type="button" class="spw-pill-btn" @click="triggerTextSelection('highlight')">
            <Star :size="13" />
            <span>重点本</span>
          </button>
          <button type="button" class="spw-pill-btn" @click="triggerTextSelection('annotate')">
            <Highlighter :size="13" />
            <span>批注</span>
          </button>
          <button type="button" class="spw-pill-btn is-accent" @click="triggerTextSelection('excerpt')">
            <NotebookPen :size="13" />
            <span>摘录笔记</span>
          </button>
        </div>

        <div ref="mdViewportRef" class="spw-text-viewport">
          <div class="spw-md-paper" :class="'paper-' + mdPaperTone">
            <pre v-if="textRawMode || fileExtLower === 'txt'" class="spw-raw-pre">{{ textContent }}</pre>
            <article v-else ref="mdArticleRef" class="spw-md-article markdown-body">
              <div v-for="(secHtml, idx) in renderedTextSections" :key="idx" v-html="secHtml" />
            </article>
          </div>
        </div>
      </div>
    </div>

    <!-- 框选截图 AI Vision 推导弹窗 -->
    <el-dialog
      v-model="visionDrawerOpen"
      title="框选区域 AI Vision 推导解析"
      width="720px"
      destroy-on-close
      class="spw-vision-dialog"
    >
      <div class="spw-vision-body">
        <div class="spw-vision-crop-preview">
          <img v-if="visionCropDataUrl" :src="visionCropDataUrl" alt="框选区域截图" />
          <span class="spw-vision-loc">
            <FileText :size="13" />
            <span>《{{ file.originalFilename }}》· {{ visionCropLocation }}</span>
          </span>
        </div>

        <div class="spw-vision-prompt-row">
          <el-input
            v-model="visionQuestion"
            placeholder="可选：补充提问（例如“请一步步推导这个矩阵变换”）"
            clearable
            @keydown.enter="runVisionExplain"
          />
          <el-button type="primary" :loading="visionRunning" @click="runVisionExplain">
            <Sparkles :size="14" style="margin-right: 4px" />
            <span>{{ visionResult ? '重新解析' : '开始解析' }}</span>
          </el-button>
        </div>

        <div v-if="visionRunning" class="spw-vision-loading">
          <Loader2 :size="20" class="spw-spin is-accent" />
          <span>正在调用已配置的 Vision 多模态模型识别公式与推导原理...</span>
        </div>
        <div v-else-if="visionError" class="spw-vision-error">{{ visionError }}</div>
        <div v-else-if="visionResult" class="spw-vision-result">
          <div class="spw-vision-meta">
            <span>模型：{{ visionResult.modelName }}</span>
            <span>Token：{{ visionResult.totalTokens }}</span>
          </div>
          <div class="spw-vision-md markdown-body" v-html="renderedVisionHtml" />
        </div>
      </div>

      <template #footer>
        <div class="spw-vision-footer">
          <el-button :disabled="!visionResult" @click="copyVisionMarkdown">
            <Copy :size="14" style="margin-right: 4px" />
            <span>复制 Markdown</span>
          </el-button>
          <el-button :disabled="!visionResult" @click="followUpVisionInTutor">
            <MessageSquareText :size="14" style="margin-right: 4px" />
            <span>发给 AI 本页助教</span>
          </el-button>
          <el-button
            v-if="canEditNotes"
            type="primary"
            :disabled="!visionCropDataUrl"
            @click="insertVisionResultToNote"
          >
            <NotebookPen :size="14" style="margin-right: 4px" />
            <span>截图与解析插入笔记</span>
          </el-button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 透明无框视口壳层：完全融入页面底色 */
.spw-borderless-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 580px;
  background: transparent;
  border: none;
  box-shadow: none;
  overflow: hidden;
}

.spw-borderless-shell.is-fullscreen {
  background: #f8fafc;
  padding: 14px 18px;
}

.spw-borderless-shell.is-dark.is-fullscreen {
  background: #0b1120;
  color: #e2e8f0;
}

.spw-topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 2px 4px 10px;
  background: transparent;
  border: none;
}

.spw-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.spw-readonly-pill {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  color: #dc2626;
  background: rgba(239, 68, 68, 0.12);
}

.spw-borderless-shell.is-dark .spw-readonly-pill {
  color: #fca5a5;
  background: rgba(239, 68, 68, 0.2);
}

.spw-filename {
  margin: 0;
  font-size: 14.5px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.spw-meta-chip {
  flex-shrink: 0;
  font-size: 11.5px;
  color: #64748b;
  padding: 2px 7px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.14);
}

.spw-actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.spw-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 11px;
  border-radius: 9px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: rgba(255, 255, 255, 0.72);
  backdrop-filter: blur(8px);
  color: var(--color-text-primary, #1e293b);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.spw-btn:hover {
  border-color: rgba(99, 102, 241, 0.45);
  color: #4f46e5;
}

.spw-btn.is-active {
  background: rgba(99, 102, 241, 0.16);
  border-color: rgba(99, 102, 241, 0.5);
  color: #4f46e5;
  font-weight: 600;
}

.spw-btn.is-primary {
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  border-color: transparent;
  color: #ffffff;
}

.spw-btn.is-icon-only {
  width: 30px;
  padding: 0;
  justify-content: center;
}

.spw-dd-item {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.spw-borderless-shell.is-dark .spw-btn {
  background: rgba(17, 24, 39, 0.76);
  border-color: rgba(148, 163, 184, 0.24);
  color: #e2e8f0;
}

.spw-borderless-shell.is-dark .spw-btn.is-active {
  background: rgba(99, 102, 241, 0.26);
  color: #c7d2fe;
}

.spw-stage {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: transparent;
  overflow: hidden;
}

.spw-state-panel {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 40px 24px;
  text-align: center;
}

.spw-state-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.spw-state-desc {
  margin: 0;
  max-width: 440px;
  font-size: 13px;
  color: #64748b;
  line-height: 1.6;
}

.spw-progress-track {
  width: 240px;
  height: 6px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.22);
  overflow: hidden;
  margin-top: 2px;
}

.spw-progress-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #6366f1, #38bdf8);
  transition: width 0.2s ease;
}

.spw-state-actions {
  display: flex;
  gap: 10px;
  margin-top: 8px;
}

.spw-spin { animation: spwSpin 1s linear infinite; }
.spw-spin.is-accent { color: #6366f1; }
.is-warn { color: #f59e0b; }

@keyframes spwSpin {
  to { transform: rotate(360deg); }
}

.spw-borderless-sub {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: transparent;
  overflow: hidden;
}

.spw-float-pill {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin: 0 auto 10px;
  padding: 5px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.85);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(148, 163, 184, 0.24);
  box-shadow: 0 8px 22px rgba(15, 23, 42, 0.08);
  max-width: 100%;
}

.spw-borderless-shell.is-dark .spw-float-pill {
  background: rgba(17, 24, 39, 0.84);
  border-color: rgba(148, 163, 184, 0.22);
}

.spw-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.spw-pill-btn:hover { background: rgba(99, 102, 241, 0.14); color: #4f46e5; }
.spw-pill-btn.is-active { background: rgba(99, 102, 241, 0.18); color: #4f46e5; font-weight: 600; }
.spw-pill-btn.is-accent { background: rgba(99, 102, 241, 0.16); color: #4f46e5; font-weight: 600; }
.spw-borderless-shell.is-dark .spw-pill-btn.is-active,
.spw-borderless-shell.is-dark .spw-pill-btn.is-accent { color: #c7d2fe; }

.spw-pill-sep {
  width: 1px;
  height: 16px;
  background: rgba(148, 163, 184, 0.28);
}

.spw-tone-dots {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.tone-dot {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 1.5px solid rgba(15, 23, 42, 0.22);
  cursor: pointer;
  padding: 0;
}
.tone-dot.is-white { background: #ffffff; }
.tone-dot.is-warm { background: #f6f4ee; }
.tone-dot.is-sage { background: #dff0e2; }
.tone-dot.is-dark { background: #1e293b; border-color: rgba(255, 255, 255, 0.35); }
.tone-dot.is-active { box-shadow: 0 0 0 2px #6366f1; }

.spw-zoom-text {
  font-size: 12px;
  font-weight: 600;
  min-width: 40px;
  text-align: center;
}

.spw-image-stage {
  flex: 1;
  overflow: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 18px;
}

.spw-image-stage.is-crop { cursor: crosshair; user-select: none; }
.spw-image-frame { position: relative; display: inline-block; }

.spw-image-el {
  max-width: 100%;
  max-height: 74vh;
  border-radius: 10px;
  box-shadow: 0 12px 32px rgba(2, 6, 23, 0.22);
  transition: transform 0.2s ease;
}

.spw-img-crop-box {
  position: absolute;
  border: 2px dashed #6366f1;
  background: rgba(99, 102, 241, 0.18);
  pointer-events: none;
}

.spw-text-viewport {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 6px 14px 36px;
}

.spw-md-paper {
  max-width: 880px;
  margin: 0 auto;
  padding: 36px 46px;
  border-radius: 12px;
  box-shadow: 0 12px 34px rgba(2, 6, 23, 0.16);
}

.spw-md-paper.paper-white { background: #ffffff; color: #0f172a; }
.spw-md-paper.paper-warm { background: #f6f4ee; color: #2b2620; }
.spw-md-paper.paper-sage { background: #e5f1e7; color: #1b2c20; }
.spw-md-paper.paper-dark {
  background: #131c2e;
  color: #e2e8f0;
  border: 1px solid rgba(148, 163, 184, 0.18);
}

.spw-raw-pre {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 13px;
  line-height: 1.7;
}

.spw-md-article {
  line-height: 1.8;
}

/* Vision 推导弹窗 */
.spw-vision-body { display: flex; flex-direction: column; gap: 14px; }
.spw-vision-crop-preview {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 12px;
  border-radius: 12px;
  background: rgba(148, 163, 184, 0.1);
}
.spw-vision-crop-preview img {
  max-width: 100%;
  max-height: 220px;
  border-radius: 8px;
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.14);
}
.spw-vision-loc { display: inline-flex; align-items: center; gap: 5px; font-size: 12px; color: #64748b; }
.spw-vision-prompt-row { display: flex; gap: 8px; }
.spw-vision-loading {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 16px;
  border-radius: 10px;
  background: rgba(99, 102, 241, 0.1);
  font-size: 13px;
}
.spw-vision-error {
  padding: 12px 14px;
  border-radius: 10px;
  background: rgba(239, 68, 68, 0.1);
  color: #dc2626;
  font-size: 13px;
}
.spw-vision-result {
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.25);
  padding: 12px 14px;
}
.spw-vision-meta {
  display: flex;
  justify-content: space-between;
  font-size: 11.5px;
  color: #64748b;
  margin-bottom: 8px;
  padding-bottom: 6px;
  border-bottom: 1px dashed rgba(148, 163, 184, 0.25);
}
.spw-vision-md { max-height: 320px; overflow-y: auto; line-height: 1.7; }
.spw-vision-footer { display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap; }
</style>
