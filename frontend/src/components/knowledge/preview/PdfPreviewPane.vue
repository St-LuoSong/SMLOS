<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  BookOpen,
  ChevronLeft,
  ChevronRight,
  Columns2,
  Copy,
  Crop,
  Highlighter,
  Languages,
  LayoutGrid,
  Loader2,
  Maximize,
  NotebookPen,
  Search,
  Sparkles,
  Star,
  Volume2,
  X,
  ZoomIn,
  ZoomOut,
} from 'lucide-vue-next'
import type {
  NormalizedRect,
  SourceAnnotationColor,
  SourceAnnotationItem,
} from '@/services/knowledge'

export type PaperTone = 'white' | 'warm' | 'sage' | 'invert'
export type PdfLayoutMode = 'fit-width' | 'single' | 'spread'

export interface PdfOutlineNode {
  title: string
  pageNo: number
  children: PdfOutlineNode[]
}

interface SelectionMenuState {
  pageNo: number
  text: string
  rects: NormalizedRect[]
  left: number
  top: number
}

interface CropBoxState {
  pageNo: number
  startX: number
  startY: number
  endX: number
  endY: number
}

interface PendingCropAction {
  pageNo: number
  dataUrl: string
  rect: NormalizedRect
  left: number
  top: number
}

const HIGHLIGHT_COLORS: Array<{ key: SourceAnnotationColor; label: string; dot: string }> = [
  { key: 'amber', label: '琥珀黄', dot: '#f59e0b' },
  { key: 'sky', label: '天空蓝', dot: '#0ea5e9' },
  { key: 'emerald', label: '翡翠绿', dot: '#10b981' },
  { key: 'rose', label: '珊瑚粉', dot: '#f43f5e' },
  { key: 'violet', label: '紫罗兰', dot: '#8b5cf6' },
]

const props = defineProps<{
  blob: Blob | null
  filename: string
  targetPage?: number | null
  highlightPulseSeq?: number
  annotations: SourceAnnotationItem[]
  activeAnnotationId?: string | null
  isDark: boolean
  companionOpen?: boolean
}>()

const emit = defineEmits<{
  (e: 'page-change', pageNo: number, totalPages: number): void
  (e: 'outline-loaded', outline: PdfOutlineNode[]): void
  (e: 'layout-change', mode: PdfLayoutMode): void
  (
    e: 'ask-ai',
    payload: {
      text: string
      pageNo: number
      locationLabel: string
      mode?: 'explain' | 'translate'
    },
  ): void
  (e: 'add-highlight', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'excerpt-to-note', payload: { text: string; pageNo: number; locationLabel: string }): void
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
  (e: 'vision-crop', payload: { pageNo: number; locationLabel: string; dataUrl: string }): void
  (
    e: 'insert-crop-to-note',
    payload: { pageNo: number; locationLabel: string; dataUrl: string },
  ): void
}>()

const pdfDocRef = shallowRef<any>(null)
const pdfModuleRef = shallowRef<any>(null)
const loading = ref(false)
const loadError = ref<string | null>(null)
const totalPages = ref(0)
const currentPage = ref(1)
const pageInput = ref('1')
const scale = ref(1.15)
const layoutMode = ref<PdfLayoutMode>('fit-width')
const paperTone = ref<PaperTone>('warm')
const showThumbnails = ref(true)
const cropMode = ref(false)
const pulsePageNo = ref<number | null>(null)
const basePageDims = ref<{ width: number; height: number }>({ width: 595, height: 842 })
const pageDimensionsMap = ref<Record<number, { width: number; height: number }>>({})

let pulseTimer: number | null = null
let resizeTimer: number | null = null

// 全文搜索
const searchQuery = ref('')
const searching = ref(false)
const searchHits = ref<number[]>([])
const activeHitIndex = ref(0)
const pageTextCache = new Map<number, string>()

// DOM refs & 渲染任务追踪
const scrollAreaRef = ref<HTMLElement | null>(null)
const thumbRailRef = ref<HTMLElement | null>(null)
const pageWrapRefs = new Map<number, HTMLElement>()
const canvasRefs = new Map<number, HTMLCanvasElement>()
const textLayerRefs = new Map<number, HTMLElement>()
const thumbItemRefs = new Map<number, HTMLElement>()
const thumbCanvasRefs = new Map<number, HTMLCanvasElement>()
const renderedScaleByPage = new Map<number, number>()
const activeRenderTasks = new Map<number, any>()
let intersectionObserver: IntersectionObserver | null = null
let thumbObserver: IntersectionObserver | null = null
let resizeObserver: ResizeObserver | null = null
const thumbRenderQueue: number[] = []
const thumbQueuedSet = new Set<number>()
const visibleThumbPages = new Set<number>()
let activeThumbRenderTask: any = null
let thumbQueueRunning = false
let activeRenderGeneration = 0

// 划词菜单 & 框选截图
const selectionMenu = ref<SelectionMenuState | null>(null)
const cropDrawing = ref<CropBoxState | null>(null)
const pendingCrop = ref<PendingCropAction | null>(null)

const annotationsByPage = computed(() => {
  const map = new Map<number, SourceAnnotationItem[]>()
  for (const ann of props.annotations) {
    const p = ann.pageNo || 1
    if (!map.has(p)) map.set(p, [])
    map.get(p)!.push(ann)
  }
  return map
})

/**
 * 双页并排视图将 1..N 打包成 [1,2], [3,4]...；单页与适合页宽为每行 1 页
 */
const pageRows = computed<number[][]>(() => {
  const total = totalPages.value
  if (total <= 0) return []
  if (layoutMode.value === 'spread') {
    const rows: number[][] = []
    for (let p = 1; p <= total; p += 2) {
      if (p + 1 <= total) rows.push([p, p + 1])
      else rows.push([p])
    }
    return rows
  }
  return Array.from({ length: total }, (_, idx) => [idx + 1])
})

const pageRangeDisplay = computed(() => {
  if (totalPages.value <= 0) return '0'
  if (layoutMode.value === 'spread') {
    const oddStart = currentPage.value % 2 === 1 ? currentPage.value : Math.max(1, currentPage.value - 1)
    const end = Math.min(totalPages.value, oddStart + 1)
    return oddStart === end ? `${oddStart}` : `${oddStart}-${end}`
  }
  return `${currentPage.value}`
})

const layoutModeLabel = computed(() => {
  if (layoutMode.value === 'spread') return '双页视图'
  if (layoutMode.value === 'fit-width') return '适合页宽'
  return '单页居中'
})

function placeholderStyleForPage(pageNo: number) {
  const dim = pageDimensionsMap.value[pageNo] || basePageDims.value
  return {
    width: `${Math.round(dim.width * scale.value)}px`,
    minHeight: `${Math.round(dim.height * scale.value)}px`,
  }
}

function setPageWrapRef(pageNo: number, el: unknown) {
  if (el instanceof HTMLElement) {
    pageWrapRefs.set(pageNo, el)
    if (intersectionObserver) {
      intersectionObserver.observe(el)
    }
  } else {
    const old = pageWrapRefs.get(pageNo)
    if (old && intersectionObserver) {
      intersectionObserver.unobserve(old)
    }
    pageWrapRefs.delete(pageNo)
  }
}

function setCanvasRef(pageNo: number, el: unknown) {
  if (el instanceof HTMLCanvasElement) {
    canvasRefs.set(pageNo, el)
  } else {
    canvasRefs.delete(pageNo)
  }
}

function setTextLayerRef(pageNo: number, el: unknown) {
  if (el instanceof HTMLElement) {
    textLayerRefs.set(pageNo, el)
  } else {
    textLayerRefs.delete(pageNo)
  }
}

function setThumbItemRef(pageNo: number, el: unknown) {
  if (el instanceof HTMLElement) {
    thumbItemRefs.set(pageNo, el)
  } else {
    thumbItemRefs.delete(pageNo)
  }
}

function setThumbCanvasRef(pageNo: number, el: unknown) {
  if (el instanceof HTMLCanvasElement) {
    thumbCanvasRefs.set(pageNo, el)
  } else {
    thumbCanvasRefs.delete(pageNo)
  }
}

async function ensurePdfjsLoaded() {
  if (pdfModuleRef.value) return pdfModuleRef.value
  const [pdfjs, workerMod] = await Promise.all([
    import('pdfjs-dist'),
    import('pdfjs-dist/build/pdf.worker.min.mjs?url'),
    import('pdfjs-dist/web/pdf_viewer.css'),
  ])
  pdfjs.GlobalWorkerOptions.workerSrc = workerMod.default
  pdfModuleRef.value = pdfjs
  return pdfjs
}

function cancelThumbRenderTask() {
  if (activeThumbRenderTask) {
    try {
      activeThumbRenderTask.cancel?.()
    } catch {
      // ignore cancel errors
    }
    activeThumbRenderTask = null
  }
}

function cancelAllRenderTasks() {
  for (const [, task] of activeRenderTasks) {
    try {
      task?.cancel?.()
    } catch {
      // ignore cancel errors
    }
  }
  activeRenderTasks.clear()
  cancelThumbRenderTask()
}

async function destroyCurrentDocument() {
  activeRenderGeneration++
  cancelAllRenderTasks()
  renderedScaleByPage.clear()
  pageTextCache.clear()
  pageDimensionsMap.value = {}
  searchHits.value = []
  selectionMenu.value = null
  pendingCrop.value = null
  cropDrawing.value = null
  if (intersectionObserver) {
    intersectionObserver.disconnect()
    intersectionObserver = null
  }
  if (thumbObserver) {
    thumbObserver.disconnect()
    thumbObserver = null
  }
  thumbRenderQueue.length = 0
  thumbQueuedSet.clear()
  visibleThumbPages.clear()
  thumbQueueRunning = false
  if (pdfDocRef.value) {
    try {
      await pdfDocRef.value.destroy()
    } catch {
      // ignore destroy errors
    }
    pdfDocRef.value = null
  }
}

async function extractPdfOutline(doc: any): Promise<PdfOutlineNode[]> {
  try {
    const rawOutline = await doc.getOutline()
    if (!Array.isArray(rawOutline) || rawOutline.length === 0) return []

    const resolvePage = async (dest: any): Promise<number> => {
      try {
        let resolvedDest = dest
        if (typeof dest === 'string') {
          resolvedDest = await doc.getDestination(dest)
        }
        if (Array.isArray(resolvedDest) && resolvedDest[0]) {
          const idx = await doc.getPageIndex(resolvedDest[0])
          return Math.max(1, Number(idx) + 1)
        }
      } catch {
        // fallback to page 1
      }
      return 1
    }

    const walk = async (items: any[], depth = 0): Promise<PdfOutlineNode[]> => {
      if (depth > 3) return []
      const out: PdfOutlineNode[] = []
      for (const item of items.slice(0, 60)) {
        const title = String(item?.title || '').trim()
        if (!title) continue
        const pageNo = await resolvePage(item.dest)
        const children = Array.isArray(item.items) && item.items.length > 0
          ? await walk(item.items, depth + 1)
          : []
        out.push({ title, pageNo, children })
      }
      return out
    }
    return await walk(rawOutline)
  } catch {
    return []
  }
}

function computeAdaptiveScale(mode: PdfLayoutMode): number {
  const scroller = scrollAreaRef.value
  const availWidth = Math.max(360, (scroller?.clientWidth || 920) - 64)
  const baseW = Math.max(200, basePageDims.value.width || 595)
  if (mode === 'spread') {
    const targetEach = (availWidth - 28) / 2
    return Math.max(0.55, Math.min(1.65, Number((targetEach / baseW).toFixed(2))))
  }
  if (mode === 'fit-width') {
    const capWidth = props.companionOpen ? availWidth : Math.min(availWidth, 980)
    return Math.max(0.65, Math.min(2.0, Number((capWidth / baseW).toFixed(2))))
  }
  return Math.max(0.75, Math.min(1.6, Number((Math.min(availWidth, 820) / baseW).toFixed(2))))
}

async function loadPdfBlob(blob: Blob) {
  loading.value = true
  loadError.value = null
  totalPages.value = 0
  await destroyCurrentDocument()
  const gen = activeRenderGeneration

  try {
    const pdfjs = await ensurePdfjsLoaded()
    const bytes = new Uint8Array(await blob.arrayBuffer())
    if (gen !== activeRenderGeneration) return

    const loadingTask = pdfjs.getDocument({ data: bytes })
    const doc = await loadingTask.promise
    if (gen !== activeRenderGeneration) {
      await doc.destroy()
      return
    }

    // 先读取第 1 页的真实原始宽高比，彻底消除默认 300×150 横向白框
    const firstPage = await doc.getPage(1)
    if (gen !== activeRenderGeneration) return
    const baseVp = firstPage.getViewport({ scale: 1 })
    basePageDims.value = { width: baseVp.width, height: baseVp.height }
    pageDimensionsMap.value = { 1: { width: baseVp.width, height: baseVp.height } }

    pdfDocRef.value = doc
    totalPages.value = doc.numPages
    const initialPage = clampPage(props.targetPage || 1)
    currentPage.value = initialPage
    pageInput.value = String(initialPage)
    emit('page-change', initialPage, doc.numPages)

    // 先结束 loading 并等待 DOM 真正挂载 canvas 与 pageWrapRefs，彻底根治白屏时序 Bug！
    loading.value = false
    await nextTick()
    if (gen !== activeRenderGeneration) return

    scale.value = computeAdaptiveScale(layoutMode.value)
    await nextTick()
    setupPageObserver()

    await renderSurroundingPages(initialPage)
    if (props.targetPage && props.targetPage >= 1) {
      await jumpToPage(props.targetPage, true)
    }

    if (showThumbnails.value) {
      void renderThumbnails()
    }

    // 异步解析 PDF 内置书签大纲并抛给左侧目录树
    void extractPdfOutline(doc).then((outline) => {
      if (gen === activeRenderGeneration) {
        emit('outline-loaded', outline)
      }
    })
  } catch (err: any) {
    if (gen === activeRenderGeneration) {
      loadError.value = err?.message || 'PDF 文档渲染失败，请尝试下载原件查看'
      loading.value = false
    }
  }
}

function clampPage(page: number): number {
  if (totalPages.value <= 0) return 1
  return Math.max(1, Math.min(totalPages.value, Math.floor(page)))
}

function setupPageObserver() {
  if (intersectionObserver) {
    intersectionObserver.disconnect()
  }
  const root = scrollAreaRef.value
  if (!root) return

  intersectionObserver = new IntersectionObserver(
    (entries) => {
      let bestPage = currentPage.value
      let bestRatio = 0
      for (const entry of entries) {
        const pageNo = Number((entry.target as HTMLElement).dataset.pageNo || 0)
        if (!pageNo) continue
        if (entry.isIntersecting) {
          void renderPage(pageNo)
          if (entry.intersectionRatio > bestRatio) {
            bestRatio = entry.intersectionRatio
            bestPage = pageNo
          }
        }
      }
      if (bestRatio > 0 && bestPage !== currentPage.value) {
        currentPage.value = bestPage
        pageInput.value = String(bestPage)
        emit('page-change', bestPage, totalPages.value)
      }
    },
    {
      root,
      rootMargin: '420px 0px',
      threshold: [0.01, 0.25, 0.6],
    },
  )

  for (const [, el] of pageWrapRefs) {
    intersectionObserver.observe(el)
  }
}

async function renderPage(pageNo: number, force = false) {
  const doc = pdfDocRef.value
  const pdfjs = pdfModuleRef.value
  if (!doc || !pdfjs || pageNo < 1 || pageNo > totalPages.value) return

  const targetScale = scale.value
  if (!force && renderedScaleByPage.get(pageNo) === targetScale) return

  const gen = activeRenderGeneration
  const canvas = canvasRefs.get(pageNo)
  const textLayerEl = textLayerRefs.get(pageNo)
  const wrapEl = pageWrapRefs.get(pageNo)
  if (!canvas || !wrapEl) return

  const prevTask = activeRenderTasks.get(pageNo)
  if (prevTask) {
    try {
      prevTask.cancel()
    } catch {
      // ignore
    }
    activeRenderTasks.delete(pageNo)
  }

  try {
    const page = await doc.getPage(pageNo)
    if (gen !== activeRenderGeneration) return

    const baseVp = page.getViewport({ scale: 1 })
    if (!pageDimensionsMap.value[pageNo]) {
      pageDimensionsMap.value = {
        ...pageDimensionsMap.value,
        [pageNo]: { width: baseVp.width, height: baseVp.height },
      }
    }

    const viewport = page.getViewport({ scale: targetScale })
    const dpr = Math.min(window.devicePixelRatio || 1, 2)
    canvas.width = Math.max(1, Math.floor(viewport.width * dpr))
    canvas.height = Math.max(1, Math.floor(viewport.height * dpr))
    canvas.style.width = `${viewport.width}px`
    canvas.style.height = `${viewport.height}px`
    wrapEl.style.width = `${viewport.width}px`
    wrapEl.style.minHeight = `${viewport.height}px`

    const ctx = canvas.getContext('2d')
    if (ctx) {
      ctx.setTransform(1, 0, 0, 1, 0, 0)
      ctx.fillStyle = '#ffffff'
      ctx.fillRect(0, 0, canvas.width, canvas.height)
      const renderTask = page.render({
        canvasContext: ctx,
        viewport,
        canvas,
        transform: dpr !== 1 ? [dpr, 0, 0, dpr, 0, 0] : undefined,
      })
      activeRenderTasks.set(pageNo, renderTask)
      await renderTask.promise
      activeRenderTasks.delete(pageNo)
    }
    if (gen !== activeRenderGeneration) return

    renderedScaleByPage.set(pageNo, targetScale)

    if (textLayerEl) {
      textLayerEl.innerHTML = ''
      textLayerEl.style.width = `${viewport.width}px`
      textLayerEl.style.height = `${viewport.height}px`
      textLayerEl.style.setProperty('--scale-factor', String(viewport.scale))
      textLayerEl.style.setProperty('--total-scale-factor', String(viewport.scale))
      const textContent = await page.getTextContent()
      if (gen !== activeRenderGeneration) return
      const plain = (textContent.items || [])
        .map((item: any) => String(item?.str || ''))
        .join(' ')
      pageTextCache.set(pageNo, plain)
      const textLayer = new pdfjs.TextLayer({
        textContentSource: textContent,
        container: textLayerEl,
        viewport,
      })
      await textLayer.render()
    }
  } catch (err: any) {
    if (err?.name !== 'RenderingCancelledException') {
      console.warn(`Render PDF page ${pageNo} failed:`, err)
    }
  }
}

async function renderSurroundingPages(centerPage: number, force = false) {
  const radius = layoutMode.value === 'spread' ? 3 : 2
  const start = Math.max(1, centerPage - 1)
  const end = Math.min(totalPages.value, centerPage + radius)
  for (let p = start; p <= end; p++) {
    await renderPage(p, force)
  }
}

function scrollThumbIntoRailView(pageNo: number) {
  const rail = thumbRailRef.value
  const el = thumbItemRefs.get(pageNo)
  if (!rail || !el) return
  const elTop = el.offsetTop
  const elBottom = elTop + el.offsetHeight
  const viewTop = rail.scrollTop
  const viewBottom = viewTop + rail.clientHeight
  if (elTop < viewTop + 8) {
    rail.scrollTo({ top: Math.max(0, elTop - 8), behavior: 'auto' })
  } else if (elBottom > viewBottom - 8) {
    rail.scrollTo({ top: Math.max(0, elBottom - rail.clientHeight + 8), behavior: 'auto' })
  }
}

function enqueueThumbRender(pageNo: number, prioritize = false) {
  const canvas = thumbCanvasRefs.get(pageNo)
  if (!canvas || canvas.dataset.rendered === '1') return
  if (thumbQueuedSet.has(pageNo)) {
    if (prioritize) {
      const idx = thumbRenderQueue.indexOf(pageNo)
      if (idx > 0) {
        thumbRenderQueue.splice(idx, 1)
        thumbRenderQueue.unshift(pageNo)
      }
    }
    return
  }
  thumbQueuedSet.add(pageNo)
  if (prioritize) {
    thumbRenderQueue.unshift(pageNo)
  } else {
    thumbRenderQueue.push(pageNo)
  }
  if (!thumbQueueRunning) {
    void drainThumbQueue()
  }
}

async function drainThumbQueue() {
  if (thumbQueueRunning) return
  thumbQueueRunning = true
  const gen = activeRenderGeneration
  try {
    while (thumbRenderQueue.length > 0) {
      if (gen !== activeRenderGeneration || !showThumbnails.value) break
      const doc = pdfDocRef.value
      if (!doc) break
      const pageNo = thumbRenderQueue.shift()!
      thumbQueuedSet.delete(pageNo)
      // 若快速滚动已滑离当前视口且非当前页附近，跳过以优先响应当前停留区域
      const isNearCurrent = Math.abs(pageNo - currentPage.value) <= 6
      if (!visibleThumbPages.has(pageNo) && !isNearCurrent) continue
      const canvas = thumbCanvasRefs.get(pageNo)
      if (!canvas || canvas.dataset.rendered === '1') continue
      try {
        const page = await doc.getPage(pageNo)
        if (gen !== activeRenderGeneration || !showThumbnails.value) break
        const vp = page.getViewport({ scale: 0.2 })
        canvas.width = Math.max(1, Math.floor(vp.width))
        canvas.height = Math.max(1, Math.floor(vp.height))
        const ctx = canvas.getContext('2d')
        if (ctx) {
          ctx.fillStyle = '#ffffff'
          ctx.fillRect(0, 0, canvas.width, canvas.height)
          const task = page.render({ canvasContext: ctx, viewport: vp, canvas })
          activeThumbRenderTask = task
          await task.promise
          if (activeThumbRenderTask === task) {
            activeThumbRenderTask = null
          }
          if (gen === activeRenderGeneration) {
            canvas.dataset.rendered = '1'
          }
        }
      } catch {
        activeThumbRenderTask = null
        // ignore single thumbnail render/cancel error
      }
    }
  } finally {
    activeThumbRenderTask = null
    thumbQueueRunning = false
  }
}

async function renderThumbnails() {
  const doc = pdfDocRef.value
  if (!doc || !showThumbnails.value) return
  await nextTick()
  if (thumbObserver) {
    thumbObserver.disconnect()
    thumbObserver = null
  }
  visibleThumbPages.clear()
  const rail = thumbRailRef.value
  if (!rail) return

  thumbObserver = new IntersectionObserver(
    (entries) => {
      for (const entry of entries) {
        const p = Number((entry.target as HTMLElement).dataset.thumbPage || 0)
        if (p < 1) continue
        if (entry.isIntersecting) {
          visibleThumbPages.add(p)
          enqueueThumbRender(p)
        } else {
          visibleThumbPages.delete(p)
        }
      }
    },
    {
      root: rail,
      rootMargin: '360px 0px',
      threshold: 0.01,
    },
  )

  for (let p = 1; p <= totalPages.value; p++) {
    const el = thumbItemRefs.get(p)
    if (el) {
      thumbObserver.observe(el)
    }
  }

  // 立即优先渲染当前页附近的缩略图，并把当前页滚入缩略图视口
  const start = Math.max(1, currentPage.value - 3)
  const end = Math.min(totalPages.value, currentPage.value + 6)
  for (let p = start; p <= end; p++) {
    visibleThumbPages.add(p)
    enqueueThumbRender(p, p === currentPage.value)
  }
  scrollThumbIntoRailView(currentPage.value)
}

async function setLayoutMode(mode: PdfLayoutMode) {
  layoutMode.value = mode
  emit('layout-change', mode)
  selectionMenu.value = null
  pendingCrop.value = null
  await nextTick()
  scale.value = computeAdaptiveScale(mode)
  renderedScaleByPage.clear()
  await nextTick()
  setupPageObserver()
  await renderSurroundingPages(currentPage.value, true)
}

async function jumpToPage(pageNo: number, pulse = false) {
  const safe = clampPage(pageNo)
  currentPage.value = safe
  pageInput.value = String(safe)
  emit('page-change', safe, totalPages.value)
  await nextTick()
  const el = pageWrapRefs.get(safe)
  if (el) {
    el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
  await renderSurroundingPages(safe)
  if (pulse) {
    pulsePageNo.value = safe
    if (pulseTimer) window.clearTimeout(pulseTimer)
    pulseTimer = window.setTimeout(() => {
      pulsePageNo.value = null
    }, 2800)
  }
}

function stepPage(direction: -1 | 1) {
  const delta = layoutMode.value === 'spread' ? direction * 2 : direction
  void jumpToPage(clampPage(currentPage.value + delta))
}

function submitPageInput() {
  const n = Number(pageInput.value)
  if (Number.isFinite(n) && n >= 1) {
    void jumpToPage(n, true)
  } else {
    pageInput.value = String(currentPage.value)
  }
}

async function adjustZoom(delta: number) {
  const next = Math.max(0.55, Math.min(2.2, Number((scale.value + delta).toFixed(2))))
  if (next === scale.value) return
  scale.value = next
  selectionMenu.value = null
  pendingCrop.value = null
  renderedScaleByPage.clear()
  await nextTick()
  await renderSurroundingPages(currentPage.value, true)
}

async function applyFitWidth() {
  layoutMode.value = 'fit-width'
  emit('layout-change', 'fit-width')
  scale.value = computeAdaptiveScale('fit-width')
  renderedScaleByPage.clear()
  await nextTick()
  await renderSurroundingPages(currentPage.value, true)
}

async function runFullTextSearch() {
  const kw = searchQuery.value.trim().toLowerCase()
  searchHits.value = []
  activeHitIndex.value = 0
  if (!kw || !pdfDocRef.value) return

  searching.value = true
  try {
    const doc = pdfDocRef.value
    const hits: number[] = []
    for (let p = 1; p <= totalPages.value; p++) {
      const cached = pageTextCache.get(p)
      let text: string
      if (cached !== undefined) {
        text = cached
      } else {
        const page = await doc.getPage(p)
        const content = await page.getTextContent()
        text = (content.items || []).map((i: any) => String(i?.str || '')).join(' ')
        pageTextCache.set(p, text)
      }
      if (text.toLowerCase().includes(kw)) {
        hits.push(p)
      }
    }
    searchHits.value = hits
    if (hits.length > 0) {
      await jumpToPage(hits[0], true)
    } else {
      ElMessage.info(`未在当前原件中检索到「${searchQuery.value.trim()}」`)
    }
  } finally {
    searching.value = false
  }
}

function stepSearchHit(step: number) {
  if (searchHits.value.length === 0) return
  activeHitIndex.value =
    (activeHitIndex.value + step + searchHits.value.length) % searchHits.value.length
  void jumpToPage(searchHits.value[activeHitIndex.value], true)
}

/* ============================================================================
 * 划词悬浮菜单（高亮 / 批注 / AI 解释 / 翻译 / 朗读 / 摘录 / 重点本）
 * ============================================================================ */

function handlePageMouseUp(pageNo: number) {
  if (cropMode.value) return
  window.setTimeout(() => {
    const sel = window.getSelection()
    if (!sel || sel.isCollapsed) {
      selectionMenu.value = null
      return
    }
    const text = sel.toString().replace(/\s+/g, ' ').trim()
    if (!text) {
      selectionMenu.value = null
      return
    }
    const wrap = pageWrapRefs.get(pageNo)
    const scroller = scrollAreaRef.value
    if (!wrap || !scroller) return

    const range = sel.getRangeAt(0)
    if (!wrap.contains(range.commonAncestorContainer)) {
      return
    }
    const wrapRect = wrap.getBoundingClientRect()
    const scrollerRect = scroller.getBoundingClientRect()
    const clientRects = Array.from(range.getClientRects()).filter((r) => r.width > 1 && r.height > 1)
    if (clientRects.length === 0) return

    const rects: NormalizedRect[] = clientRects.slice(0, 32).map((r) => ({
      x: Number(Math.max(0, (r.left - wrapRect.left) / wrapRect.width).toFixed(4)),
      y: Number(Math.max(0, (r.top - wrapRect.top) / wrapRect.height).toFixed(4)),
      w: Number(Math.min(1, r.width / wrapRect.width).toFixed(4)),
      h: Number(Math.min(1, r.height / wrapRect.height).toFixed(4)),
    }))
    const anchorRect = clientRects[0]
    const left = Math.max(
      14,
      Math.min(
        scrollerRect.width - 430,
        anchorRect.left - scrollerRect.left + scroller.scrollLeft,
      ),
    )
    const top = Math.max(12, anchorRect.top - scrollerRect.top + scroller.scrollTop - 52)

    selectionMenu.value = { pageNo, text, rects, left, top }
  }, 10)
}

function clearSelectionMenu() {
  selectionMenu.value = null
  window.getSelection()?.removeAllRanges()
}

function triggerMenuAskAi(mode: 'explain' | 'translate' = 'explain') {
  if (!selectionMenu.value) return
  emit('ask-ai', {
    text: selectionMenu.value.text,
    pageNo: selectionMenu.value.pageNo,
    locationLabel: `第 ${selectionMenu.value.pageNo} 页`,
    mode,
  })
  clearSelectionMenu()
}

function triggerMenuSpeak() {
  if (!selectionMenu.value) return
  if (!('speechSynthesis' in window)) {
    ElMessage.warning('当前浏览器不支持原生语音朗读')
    return
  }
  const text = selectionMenu.value.text.slice(0, 600)
  window.speechSynthesis.cancel()
  const utter = new SpeechSynthesisUtterance(text)
  utter.lang = /[\u4e00-\u9fa5]/.test(text) ? 'zh-CN' : 'en-US'
  window.speechSynthesis.speak(utter)
  ElMessage.success('正在朗读选中文本')
  clearSelectionMenu()
}

function triggerMenuHighlightBook() {
  if (!selectionMenu.value) return
  emit('add-highlight', {
    text: selectionMenu.value.text,
    pageNo: selectionMenu.value.pageNo,
    locationLabel: `第 ${selectionMenu.value.pageNo} 页`,
  })
  clearSelectionMenu()
}

function triggerMenuExcerpt() {
  if (!selectionMenu.value) return
  emit('excerpt-to-note', {
    text: selectionMenu.value.text,
    pageNo: selectionMenu.value.pageNo,
    locationLabel: `第 ${selectionMenu.value.pageNo} 页`,
  })
  clearSelectionMenu()
}

function triggerQuickAnnotation(color: SourceAnnotationColor) {
  if (!selectionMenu.value) return
  emit('create-annotation', {
    pageNo: selectionMenu.value.pageNo,
    locationLabel: `第 ${selectionMenu.value.pageNo} 页`,
    annotationType: 'HIGHLIGHT',
    color,
    quoteText: selectionMenu.value.text,
    rects: selectionMenu.value.rects,
  })
  clearSelectionMenu()
}

/* ============================================================================
 * 区域框选截图（高清裁剪 Canvas）
 * ============================================================================ */

function toggleCropMode() {
  cropMode.value = !cropMode.value
  selectionMenu.value = null
  pendingCrop.value = null
  cropDrawing.value = null
  if (cropMode.value) {
    ElMessage.info('已进入框选截图模式：请在原件页面上拖拽框选公式或图表')
  }
}

function handleCropMouseDown(pageNo: number, evt: MouseEvent) {
  if (!cropMode.value || evt.button !== 0) return
  const wrap = pageWrapRefs.get(pageNo)
  if (!wrap) return
  const rect = wrap.getBoundingClientRect()
  const x = Math.max(0, Math.min(rect.width, evt.clientX - rect.left))
  const y = Math.max(0, Math.min(rect.height, evt.clientY - rect.top))
  pendingCrop.value = null
  cropDrawing.value = { pageNo, startX: x, startY: y, endX: x, endY: y }
}

function handleCropMouseMove(pageNo: number, evt: MouseEvent) {
  if (!cropDrawing.value || cropDrawing.value.pageNo !== pageNo) return
  const wrap = pageWrapRefs.get(pageNo)
  if (!wrap) return
  const rect = wrap.getBoundingClientRect()
  cropDrawing.value.endX = Math.max(0, Math.min(rect.width, evt.clientX - rect.left))
  cropDrawing.value.endY = Math.max(0, Math.min(rect.height, evt.clientY - rect.top))
}

function handleCropMouseUp(pageNo: number) {
  const box = cropDrawing.value
  if (!box || box.pageNo !== pageNo) return
  cropDrawing.value = null

  const wrap = pageWrapRefs.get(pageNo)
  const canvas = canvasRefs.get(pageNo)
  const scroller = scrollAreaRef.value
  if (!wrap || !canvas || !scroller) return

  const x1 = Math.min(box.startX, box.endX)
  const y1 = Math.min(box.startY, box.endY)
  const w = Math.abs(box.endX - box.startX)
  const h = Math.abs(box.endY - box.startY)
  if (w < 16 || h < 16) return

  const scaleX = canvas.width / wrap.clientWidth
  const scaleY = canvas.height / wrap.clientHeight
  const sx = Math.floor(x1 * scaleX)
  const sy = Math.floor(y1 * scaleY)
  const sw = Math.max(1, Math.floor(w * scaleX))
  const sh = Math.max(1, Math.floor(h * scaleY))

  const outCanvas = document.createElement('canvas')
  outCanvas.width = sw
  outCanvas.height = sh
  const outCtx = outCanvas.getContext('2d')
  if (!outCtx) return
  outCtx.fillStyle = '#ffffff'
  outCtx.fillRect(0, 0, sw, sh)
  outCtx.drawImage(canvas, sx, sy, sw, sh, 0, 0, sw, sh)
  const dataUrl = outCanvas.toDataURL('image/png')

  const wrapRect = wrap.getBoundingClientRect()
  const scrollerRect = scroller.getBoundingClientRect()
  const normRect: NormalizedRect = {
    x: Number((x1 / wrap.clientWidth).toFixed(4)),
    y: Number((y1 / wrap.clientHeight).toFixed(4)),
    w: Number((w / wrap.clientWidth).toFixed(4)),
    h: Number((h / wrap.clientHeight).toFixed(4)),
  }
  const menuLeft = Math.max(
    14,
    Math.min(scrollerRect.width - 360, wrapRect.left - scrollerRect.left + scroller.scrollLeft + x1),
  )
  const menuTop = Math.max(
    12,
    wrapRect.top - scrollerRect.top + scroller.scrollTop + y1 + h + 8,
  )

  pendingCrop.value = {
    pageNo,
    dataUrl,
    rect: normRect,
    left: menuLeft,
    top: menuTop,
  }
}

async function copyPendingCrop() {
  if (!pendingCrop.value) return
  try {
    const resp = await fetch(pendingCrop.value.dataUrl)
    const blob = await resp.blob()
    if (navigator.clipboard && 'ClipboardItem' in window) {
      await navigator.clipboard.write([new ClipboardItem({ 'image/png': blob })])
      ElMessage.success('框选截图已复制到剪贴板')
    } else {
      throw new Error('ClipboardItem unavailable')
    }
  } catch {
    ElMessage.warning('当前浏览器环境不支持直接复制图片，可使用“插入笔记”或“AI 解析”')
  } finally {
    pendingCrop.value = null
  }
}

function sendCropToVision() {
  if (!pendingCrop.value) return
  emit('vision-crop', {
    pageNo: pendingCrop.value.pageNo,
    locationLabel: `第 ${pendingCrop.value.pageNo} 页`,
    dataUrl: pendingCrop.value.dataUrl,
  })
  pendingCrop.value = null
  cropMode.value = false
}

function insertCropToNote() {
  if (!pendingCrop.value) return
  emit('insert-crop-to-note', {
    pageNo: pendingCrop.value.pageNo,
    locationLabel: `第 ${pendingCrop.value.pageNo} 页`,
    dataUrl: pendingCrop.value.dataUrl,
  })
  pendingCrop.value = null
  cropMode.value = false
}

function saveCropAsAreaAnnotation() {
  if (!pendingCrop.value) return
  emit('create-annotation', {
    pageNo: pendingCrop.value.pageNo,
    locationLabel: `第 ${pendingCrop.value.pageNo} 页`,
    annotationType: 'AREA',
    color: 'violet',
    quoteText: `[第 ${pendingCrop.value.pageNo} 页框选区域]`,
    rects: [pendingCrop.value.rect],
  })
  pendingCrop.value = null
  cropMode.value = false
}

function cropBoxStyle(box: CropBoxState) {
  const left = Math.min(box.startX, box.endX)
  const top = Math.min(box.startY, box.endY)
  const width = Math.abs(box.endX - box.startX)
  const height = Math.abs(box.endY - box.startY)
  return {
    left: `${left}px`,
    top: `${top}px`,
    width: `${width}px`,
    height: `${height}px`,
  }
}

// 当容器宽度随右侧 40% 伴学面板展开/收起而变化时，自动平滑重算缩放
function setupResizeWatcher() {
  const el = scrollAreaRef.value
  if (!el || typeof ResizeObserver === 'undefined') return
  resizeObserver = new ResizeObserver(() => {
    if (!pdfDocRef.value || totalPages.value <= 0) return
    if (resizeTimer) window.clearTimeout(resizeTimer)
    resizeTimer = window.setTimeout(() => {
      if (layoutMode.value === 'fit-width' || layoutMode.value === 'spread') {
        const nextScale = computeAdaptiveScale(layoutMode.value)
        if (Math.abs(nextScale - scale.value) >= 0.04) {
          scale.value = nextScale
          renderedScaleByPage.clear()
          void nextTick(() => renderSurroundingPages(currentPage.value, true))
        }
      }
    }, 220)
  })
  resizeObserver.observe(el)
}

watch(
  () => props.blob,
  (blob) => {
    if (blob) {
      void loadPdfBlob(blob)
    } else {
      void destroyCurrentDocument()
      totalPages.value = 0
    }
  },
  { immediate: true },
)

watch(
  () => [props.targetPage, props.highlightPulseSeq] as const,
  ([page]) => {
    if (page && page >= 1 && totalPages.value > 0) {
      void jumpToPage(page, true)
    }
  },
)

watch(
  () => props.companionOpen,
  (open) => {
    // 展开右侧伴学面板（60% 宽）时，若当前是双页并排则自动切回适合页宽防止过窄
    if (open && layoutMode.value === 'spread') {
      void setLayoutMode('fit-width')
    }
  },
)

watch(showThumbnails, (open) => {
  if (open) {
    void renderThumbnails()
  } else {
    cancelThumbRenderTask()
    if (thumbObserver) {
      thumbObserver.disconnect()
      thumbObserver = null
    }
    thumbRenderQueue.length = 0
    thumbQueuedSet.clear()
    visibleThumbPages.clear()
  }
})

watch(currentPage, (pageNo) => {
  if (!showThumbnails.value) return
  scrollThumbIntoRailView(pageNo)
  visibleThumbPages.add(pageNo)
  enqueueThumbRender(pageNo, true)
})

onMounted(() => {
  setupResizeWatcher()
})

onBeforeUnmount(() => {
  if (pulseTimer) window.clearTimeout(pulseTimer)
  if (resizeTimer) window.clearTimeout(resizeTimer)
  resizeObserver?.disconnect()
  if ('speechSynthesis' in window) {
    window.speechSynthesis.cancel()
  }
  void destroyCurrentDocument()
})

defineExpose({
  jumpToPage,
  setLayoutMode,
})
</script>

<template>
  <!-- 完全透明无框阅读视口，直接融入页面主画布 -->
  <div class="pdf-borderless-shell" :class="['tone-' + paperTone, { 'is-dark': isDark }]">
    <!-- 顶部居中悬浮玻璃胶囊工具栏 -->
    <div class="pdf-floating-pill-bar">
      <div class="pdf-tb-group">
        <button
          type="button"
          class="pdf-pill-btn"
          :class="{ 'is-active': showThumbnails }"
          title="切换左侧页缩略图轨"
          @click="showThumbnails = !showThumbnails"
        >
          <LayoutGrid :size="14" />
          <span>缩略图</span>
        </button>

        <div class="pdf-pager-pill">
          <button
            type="button"
            class="pdf-icon-btn"
            :disabled="currentPage <= 1"
            title="上一页"
            @click="stepPage(-1)"
          >
            <ChevronLeft :size="14" />
          </button>
          <input
            v-model="pageInput"
            type="text"
            class="pdf-page-input"
            :title="`当前第 ${pageRangeDisplay} 页`"
            @keydown.enter="submitPageInput"
            @blur="submitPageInput"
          />
          <span class="pdf-page-total">/ {{ totalPages || 1 }}</span>
          <button
            type="button"
            class="pdf-icon-btn"
            :disabled="currentPage >= totalPages"
            title="下一页"
            @click="stepPage(1)"
          >
            <ChevronRight :size="14" />
          </button>
        </div>

        <!-- 视图布局切换：适合页宽 / 单页居中 / 双页并排 -->
        <div class="pdf-layout-switch">
          <button
            type="button"
            class="pdf-seg-btn"
            :class="{ 'is-active': layoutMode === 'fit-width' }"
            title="适合页宽"
            @click="applyFitWidth"
          >
            <Maximize :size="13" />
            <span>适合页宽</span>
          </button>
          <button
            type="button"
            class="pdf-seg-btn"
            :class="{ 'is-active': layoutMode === 'single' }"
            title="单页居中"
            @click="setLayoutMode('single')"
          >
            <BookOpen :size="13" />
            <span>单页</span>
          </button>
          <button
            type="button"
            class="pdf-seg-btn"
            :class="{ 'is-active': layoutMode === 'spread' }"
            title="双页并排视图（书本摊开阅读）"
            @click="setLayoutMode('spread')"
          >
            <Columns2 :size="13" />
            <span>双页视图</span>
          </button>
        </div>

        <div class="pdf-zoom-pill">
          <button type="button" class="pdf-icon-btn" title="缩小" @click="adjustZoom(-0.15)">
            <ZoomOut :size="14" />
          </button>
          <span class="pdf-zoom-val">{{ Math.round(scale * 100) }}%</span>
          <button type="button" class="pdf-icon-btn" title="放大" @click="adjustZoom(0.15)">
            <ZoomIn :size="14" />
          </button>
        </div>
      </div>

      <div class="pdf-tb-group">
        <div class="pdf-search-pill">
          <Search :size="13" />
          <input
            v-model="searchQuery"
            type="text"
            placeholder="页内搜索..."
            class="pdf-search-input"
            @keydown.enter="runFullTextSearch"
          />
          <template v-if="searchHits.length > 0">
            <span class="pdf-search-count">{{ activeHitIndex + 1 }}/{{ searchHits.length }}</span>
            <button type="button" class="pdf-mini-nav" title="上一命中" @click="stepSearchHit(-1)">
              <ChevronLeft :size="12" />
            </button>
            <button type="button" class="pdf-mini-nav" title="下一命中" @click="stepSearchHit(1)">
              <ChevronRight :size="12" />
            </button>
          </template>
        </div>

        <div class="pdf-tone-group" title="护眼纸张底色">
          <button
            type="button"
            class="tone-dot is-white"
            :class="{ 'is-active': paperTone === 'white' }"
            title="洁白纸张"
            @click="paperTone = 'white'"
          />
          <button
            type="button"
            class="tone-dot is-warm"
            :class="{ 'is-active': paperTone === 'warm' }"
            title="暖纸护眼 (#F6F4EE)"
            @click="paperTone = 'warm'"
          />
          <button
            type="button"
            class="tone-dot is-sage"
            :class="{ 'is-active': paperTone === 'sage' }"
            title="豆沙绿护眼"
            @click="paperTone = 'sage'"
          />
          <button
            type="button"
            class="tone-dot is-invert"
            :class="{ 'is-active': paperTone === 'invert' }"
            title="深色反色阅读"
            @click="paperTone = 'invert'"
          />
          <span class="tone-mode-label">护眼模式</span>
        </div>

        <button
          type="button"
          class="pdf-crop-pill"
          :class="{ 'is-active': cropMode }"
          title="框选原件公式或图表：AI 解析 / 插入笔记 / 复制"
          @click="toggleCropMode"
        >
          <Crop :size="14" />
          <span>{{ cropMode ? '退出框选' : '框选截图' }}</span>
        </button>
      </div>
    </div>

    <!-- 主阅读舞台（透明无框 + 左悬浮缩略图轨 + 左右翻页圆钮 + 底部悬浮页码条） -->
    <div class="pdf-stage-body">
      <aside v-if="showThumbnails && totalPages > 0" ref="thumbRailRef" class="pdf-thumbs-float-rail">
        <button
          v-for="p in totalPages"
          :key="p"
          :ref="(el) => setThumbItemRef(p, el)"
          :data-thumb-page="p"
          type="button"
          class="pdf-thumb-item"
          :class="{ 'is-active': p === currentPage, 'is-hit': searchHits.includes(p) }"
          @click="jumpToPage(p)"
        >
          <canvas
            :ref="(el) => setThumbCanvasRef(p, el)"
            class="pdf-thumb-canvas"
            :style="{
              aspectRatio: `${basePageDims.width || 595} / ${basePageDims.height || 842}`,
            }"
          />
          <span class="pdf-thumb-no">{{ p }}</span>
        </button>
      </aside>

      <div class="pdf-viewport-wrap">
        <!-- 左右悬浮圆形翻页按钮 -->
        <button
          v-if="totalPages > 1 && !loading"
          type="button"
          class="pdf-side-arrow is-prev"
          :disabled="currentPage <= 1"
          title="上一页"
          @click="stepPage(-1)"
        >
          <ChevronLeft :size="18" />
        </button>

        <button
          v-if="totalPages > 1 && !loading"
          type="button"
          class="pdf-side-arrow is-next"
          :disabled="currentPage >= totalPages"
          title="下一页"
          @click="stepPage(1)"
        >
          <ChevronRight :size="18" />
        </button>

        <div
          ref="scrollAreaRef"
          class="pdf-scroll-area"
          :class="{ 'is-crop-cursor': cropMode }"
          @mousedown="selectionMenu = null"
        >
          <div v-if="loading" class="pdf-state-panel">
            <Loader2 :size="24" class="pdf-spin" />
            <span>正在高保真解析并渲染原件页面...</span>
          </div>
          <div v-else-if="loadError" class="pdf-state-panel is-error">{{ loadError }}</div>

          <div v-else class="pdf-pages-column">
            <div
              v-for="(row, rowIdx) in pageRows"
              :key="`${layoutMode}-${rowIdx}`"
              class="pdf-page-row"
              :class="{ 'is-spread-row': layoutMode === 'spread' && row.length === 2 }"
            >
              <div
                v-for="p in row"
                :key="p"
                :ref="(el) => setPageWrapRef(p, el)"
                :data-page-no="p"
                class="pdf-page-card"
                :class="{
                  'is-pulsed': pulsePageNo === p,
                  'is-search-hit': searchHits.includes(p),
                  'is-spread-left': layoutMode === 'spread' && row.length === 2 && p === row[0],
                  'is-spread-right': layoutMode === 'spread' && row.length === 2 && p === row[1],
                }"
                :style="placeholderStyleForPage(p)"
                @mouseup="handlePageMouseUp(p)"
                @mousedown="handleCropMouseDown(p, $event)"
                @mousemove="handleCropMouseMove(p, $event)"
                @mouseup.capture="handleCropMouseUp(p)"
              >
                <div v-if="pulsePageNo === p" class="pdf-page-pulse-badge">
                  已定位至来源第 {{ p }} 页
                </div>

                <canvas :ref="(el) => setCanvasRef(p, el)" class="pdf-page-canvas" />

                <!-- 持久化批注高亮叠加层 -->
                <div class="pdf-ann-overlay">
                  <template v-for="ann in annotationsByPage.get(p) || []" :key="ann.id">
                    <button
                      v-for="(rect, rIdx) in ann.anchor?.rects || []"
                      :key="ann.id + '-' + rIdx"
                      type="button"
                      class="pdf-ann-rect"
                      :class="[
                        'ann-color-' + ann.color,
                        {
                          'is-area': ann.annotationType === 'AREA',
                          'is-selected': activeAnnotationId === ann.id,
                        },
                      ]"
                      :style="{
                        left: `${rect.x * 100}%`,
                        top: `${rect.y * 100}%`,
                        width: `${rect.w * 100}%`,
                        height: `${rect.h * 100}%`,
                      }"
                      :title="`${ann.authorName}：${ann.noteContent || ann.quoteText || '批注'}`"
                      @click.stop="emit('select-annotation', ann.id)"
                    />
                  </template>
                </div>

                <!-- PDF.js 透明文字选区层 -->
                <div
                  :ref="(el) => setTextLayerRef(p, el)"
                  class="textLayer pdf-text-layer"
                  :class="{ 'is-disabled': cropMode }"
                />

                <!-- 拖拽框选矩形 -->
                <div
                  v-if="cropDrawing && cropDrawing.pageNo === p"
                  class="pdf-crop-rect"
                  :style="cropBoxStyle(cropDrawing)"
                />

                <span class="pdf-page-footer-tag">第 {{ p }} / {{ totalPages }} 页</span>
              </div>
            </div>
          </div>

          <!-- 划词悬浮玻璃菜单 -->
          <div
            v-if="selectionMenu"
            class="pdf-float-menu"
            :style="{ left: `${selectionMenu.left}px`, top: `${selectionMenu.top}px` }"
            @mousedown.stop
          >
            <button type="button" class="pfm-btn is-vision" @click="triggerMenuAskAi('explain')">
              <Sparkles :size="13" />
              <span>AI 解释</span>
            </button>
            <button type="button" class="pfm-btn is-accent" @click="triggerMenuExcerpt">
              <NotebookPen :size="13" />
              <span>摘录笔记</span>
            </button>
            <button type="button" class="pfm-btn" @click="triggerMenuHighlightBook">
              <Star :size="13" />
              <span>重点本</span>
            </button>
            <button type="button" class="pfm-btn" title="浏览器原生朗读" @click="triggerMenuSpeak">
              <Volume2 :size="13" />
              <span>朗读</span>
            </button>
            <button
              type="button"
              class="pfm-btn"
              title="发送给 AI 本页助教翻译"
              @click="triggerMenuAskAi('translate')"
            >
              <Languages :size="13" />
              <span>翻译</span>
            </button>
            <span class="pfm-sep" />
            <div class="pfm-colors" title="直接高亮并记为批注">
              <Highlighter :size="13" class="pfm-hl-icon" />
              <button
                v-for="c in HIGHLIGHT_COLORS"
                :key="c.key"
                type="button"
                class="pfm-color-dot"
                :style="{ background: c.dot }"
                :title="`高亮批注（${c.label}）`"
                @click="triggerQuickAnnotation(c.key)"
              />
            </div>
          </div>

          <!-- 框选截图悬浮玻璃菜单 -->
          <div
            v-if="pendingCrop"
            class="pdf-float-menu is-crop-menu"
            :style="{ left: `${pendingCrop.left}px`, top: `${pendingCrop.top}px` }"
            @mousedown.stop
          >
            <button type="button" class="pfm-btn is-accent" @click="insertCropToNote">
              <NotebookPen :size="13" />
              <span>插入笔记</span>
            </button>
            <button type="button" class="pfm-btn is-vision" @click="sendCropToVision">
              <Sparkles :size="13" />
              <span>AI 解析</span>
            </button>
            <button type="button" class="pfm-btn" @click="saveCropAsAreaAnnotation">
              <Highlighter :size="13" />
              <span>记为批注</span>
            </button>
            <button type="button" class="pfm-btn" @click="copyPendingCrop">
              <Copy :size="13" />
              <span>复制</span>
            </button>
            <button type="button" class="pfm-close" title="取消" @click="pendingCrop = null">
              <X :size="13" />
            </button>
          </div>
        </div>

        <!-- 底部居中悬浮玻璃分页控制条 -->
        <div v-if="totalPages > 0 && !loading" class="pdf-bottom-float-bar">
          <span class="pdf-bottom-range">{{ pageRangeDisplay }} / {{ totalPages }} 页</span>
          <span class="pdf-bottom-mode">{{ layoutModeLabel }}</span>
          <input
            type="range"
            class="pdf-bottom-slider"
            :min="1"
            :max="totalPages"
            :value="currentPage"
            @input="jumpToPage(Number(($event.target as HTMLInputElement).value))"
          />
          <button
            type="button"
            class="pdf-bottom-btn"
            :disabled="currentPage <= 1"
            @click="stepPage(-1)"
          >
            上一页
          </button>
          <button
            type="button"
            class="pdf-bottom-btn"
            :disabled="currentPage >= totalPages"
            @click="stepPage(1)"
          >
            下一页
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 透明无框视口：严禁添加不透明底色与外框，直接融进页面主画布 */
.pdf-borderless-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 540px;
  background: transparent;
  border: none;
  box-shadow: none;
  overflow: hidden;
}

.pdf-floating-pill-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin: 0 auto 10px;
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.84);
  backdrop-filter: blur(16px);
  border: 1px solid rgba(148, 163, 184, 0.24);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.08);
  max-width: 100%;
}

.pdf-borderless-shell.is-dark .pdf-floating-pill-bar {
  background: rgba(17, 24, 39, 0.84);
  border-color: rgba(148, 163, 184, 0.22);
  box-shadow: 0 10px 28px rgba(2, 6, 23, 0.45);
  color: #e2e8f0;
}

.pdf-tb-group {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.pdf-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid transparent;
  background: rgba(148, 163, 184, 0.14);
  color: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.pdf-pill-btn.is-active {
  background: rgba(99, 102, 241, 0.18);
  border-color: rgba(99, 102, 241, 0.42);
  color: #4f46e5;
}

.pdf-borderless-shell.is-dark .pdf-pill-btn.is-active {
  color: #c7d2fe;
}

.pdf-pager-pill,
.pdf-zoom-pill,
.pdf-layout-switch {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px 4px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.14);
}

.pdf-seg-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 11.5px;
  cursor: pointer;
  white-space: nowrap;
  opacity: 0.78;
}

.pdf-seg-btn.is-active {
  background: rgba(99, 102, 241, 0.22);
  color: #4f46e5;
  font-weight: 600;
  opacity: 1;
}

.pdf-borderless-shell.is-dark .pdf-seg-btn.is-active {
  color: #c7d2fe;
}

.pdf-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.pdf-icon-btn:hover:not(:disabled) {
  background: rgba(99, 102, 241, 0.16);
  color: #6366f1;
}

.pdf-icon-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.pdf-page-input {
  width: 34px;
  height: 22px;
  text-align: center;
  font-size: 12px;
  font-weight: 600;
  border: 1px solid rgba(148, 163, 184, 0.32);
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.85);
  color: #0f172a;
}

.pdf-borderless-shell.is-dark .pdf-page-input {
  background: rgba(30, 41, 59, 0.9);
  color: #f8fafc;
}

.pdf-page-total {
  font-size: 11.5px;
  opacity: 0.72;
  padding-right: 4px;
}

.pdf-zoom-val {
  font-size: 11.5px;
  font-weight: 600;
  min-width: 38px;
  text-align: center;
}

.pdf-search-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: rgba(255, 255, 255, 0.65);
  color: #64748b;
}

.pdf-borderless-shell.is-dark .pdf-search-pill {
  background: rgba(30, 41, 59, 0.75);
  color: #94a3b8;
}

.pdf-search-input {
  border: none;
  outline: none;
  background: transparent;
  width: 96px;
  font-size: 12px;
  color: inherit;
}

.pdf-search-count {
  font-size: 11px;
  color: #6366f1;
  font-weight: 600;
}

.pdf-mini-nav {
  border: none;
  background: transparent;
  padding: 2px;
  display: inline-flex;
  color: inherit;
  cursor: pointer;
}

.pdf-tone-group {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 9px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.14);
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
.tone-dot.is-invert { background: #1e293b; border-color: rgba(255, 255, 255, 0.38); }
.tone-dot.is-active { box-shadow: 0 0 0 2px #6366f1; }

.tone-mode-label {
  font-size: 11px;
  opacity: 0.8;
  margin-left: 2px;
  white-space: nowrap;
}

.pdf-crop-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.38);
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.pdf-borderless-shell.is-dark .pdf-crop-pill:not(.is-active) {
  color: #c7d2fe;
  background: rgba(99, 102, 241, 0.22);
}

.pdf-crop-pill.is-active {
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  border-color: transparent;
}

.pdf-stage-body {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 10px;
  position: relative;
  overflow: hidden;
}

/* 左侧细长悬浮缩略图轨 */
.pdf-thumbs-float-rail {
  width: 96px;
  flex-shrink: 0;
  overflow-y: auto;
  padding: 8px 6px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.72);
  backdrop-filter: blur(12px);
  border: 1px solid rgba(148, 163, 184, 0.2);
}

.pdf-borderless-shell.is-dark .pdf-thumbs-float-rail {
  background: rgba(17, 24, 39, 0.72);
  border-color: rgba(148, 163, 184, 0.18);
}

.pdf-thumb-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
  padding: 4px;
  border-radius: 8px;
  border: 2px solid transparent;
  background: transparent;
  cursor: pointer;
}

.pdf-thumb-item.is-active {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.14);
}

.pdf-thumb-item.is-hit {
  box-shadow: 0 0 0 1px #f59e0b;
}

.pdf-thumb-canvas {
  display: block;
  width: 100%;
  height: auto;
  border-radius: 4px;
  background: #ffffff;
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.16);
}

.pdf-thumb-no {
  font-size: 11px;
  color: #64748b;
}

.pdf-viewport-wrap {
  flex: 1;
  min-width: 0;
  min-height: 0;
  position: relative;
  display: flex;
  flex-direction: column;
}

.pdf-side-arrow {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  z-index: 18;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: rgba(255, 255, 255, 0.85);
  backdrop-filter: blur(10px);
  color: #1e293b;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.14);
  transition: transform 0.15s ease, opacity 0.15s ease;
}

.pdf-borderless-shell.is-dark .pdf-side-arrow {
  background: rgba(17, 24, 39, 0.84);
  color: #e2e8f0;
  border-color: rgba(148, 163, 184, 0.24);
}

.pdf-side-arrow.is-prev { left: 8px; }
.pdf-side-arrow.is-next { right: 12px; }
.pdf-side-arrow:disabled { opacity: 0.25; cursor: not-allowed; }
.pdf-side-arrow:hover:not(:disabled) { transform: translateY(-50%) scale(1.06); }

.pdf-scroll-area {
  flex: 1;
  min-height: 0;
  position: relative;
  overflow: auto;
  padding: 6px 24px 68px;
}

.pdf-scroll-area.is-crop-cursor {
  cursor: crosshair;
  user-select: none;
}

.pdf-state-panel {
  min-height: 380px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 13.5px;
  color: #64748b;
}

.pdf-state-panel.is-error {
  color: #ef4444;
}

.pdf-spin {
  animation: pdfSpin 1s linear infinite;
}

@keyframes pdfSpin {
  to { transform: rotate(360deg); }
}

.pdf-pages-column {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 20px;
}

.pdf-page-row {
  display: flex;
  justify-content: center;
  align-items: flex-start;
  gap: 0;
}

.pdf-page-row.is-spread-row {
  gap: 2px;
}

.pdf-page-card {
  position: relative;
  background: #ffffff;
  border-radius: 10px;
  box-shadow: 0 12px 34px rgba(2, 6, 23, 0.22);
  overflow: hidden;
  flex-shrink: 0;
  transition: box-shadow 0.25s ease;
}

.pdf-page-card.is-spread-left {
  border-radius: 10px 2px 2px 10px;
  box-shadow: -6px 12px 30px rgba(2, 6, 23, 0.22), inset -10px 0 16px rgba(15, 23, 42, 0.06);
}

.pdf-page-card.is-spread-right {
  border-radius: 2px 10px 10px 2px;
  box-shadow: 6px 12px 30px rgba(2, 6, 23, 0.22), inset 10px 0 16px rgba(15, 23, 42, 0.06);
}

.pdf-page-card.is-pulsed {
  box-shadow: 0 0 0 3px #6366f1, 0 0 32px rgba(99, 102, 241, 0.5);
}

.pdf-page-card.is-search-hit {
  outline: 2px solid rgba(245, 158, 11, 0.72);
}

.pdf-page-pulse-badge {
  position: absolute;
  top: 10px;
  right: 12px;
  z-index: 12;
  padding: 4px 10px;
  border-radius: 999px;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  box-shadow: 0 4px 14px rgba(79, 70, 229, 0.38);
}

.pdf-page-canvas {
  display: block;
}

/* 护眼纸张底色滤镜 */
.tone-warm .pdf-page-canvas {
  filter: sepia(0.2) brightness(0.98) contrast(0.98);
}
.tone-sage .pdf-page-canvas {
  filter: sepia(0.14) hue-rotate(68deg) saturate(0.84) brightness(0.96);
}
.tone-invert .pdf-page-canvas {
  filter: invert(0.9) hue-rotate(180deg) contrast(0.92);
}

.pdf-text-layer {
  position: absolute;
  inset: 0;
  z-index: 4;
  opacity: 1;
}

.pdf-text-layer.is-disabled {
  pointer-events: none;
  user-select: none;
}

.pdf-ann-overlay {
  position: absolute;
  inset: 0;
  z-index: 5;
  pointer-events: none;
}

.pdf-ann-rect {
  position: absolute;
  border: none;
  border-radius: 3px;
  cursor: pointer;
  pointer-events: auto;
  padding: 0;
}

.pdf-ann-rect.ann-color-amber { background: rgba(245, 158, 11, 0.32); }
.pdf-ann-rect.ann-color-sky { background: rgba(14, 165, 233, 0.28); }
.pdf-ann-rect.ann-color-emerald { background: rgba(16, 185, 129, 0.28); }
.pdf-ann-rect.ann-color-rose { background: rgba(244, 63, 94, 0.28); }
.pdf-ann-rect.ann-color-violet { background: rgba(139, 92, 246, 0.28); }
.pdf-ann-rect.is-area {
  background: rgba(99, 102, 241, 0.12);
  border: 2px dashed rgba(99, 102, 241, 0.82);
}
.pdf-ann-rect.is-selected {
  box-shadow: 0 0 0 2px #6366f1;
}

.pdf-crop-rect {
  position: absolute;
  z-index: 10;
  border: 2px dashed #6366f1;
  background: rgba(99, 102, 241, 0.16);
  pointer-events: none;
}

.pdf-page-footer-tag {
  position: absolute;
  bottom: 8px;
  right: 12px;
  z-index: 6;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(15, 23, 42, 0.56);
  color: #f8fafc;
  pointer-events: none;
}

/* 划词 & 框选悬浮玻璃菜单 */
.pdf-float-menu {
  position: absolute;
  z-index: 30;
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 6px 8px;
  border-radius: 12px;
  background: rgba(15, 23, 42, 0.94);
  backdrop-filter: blur(14px);
  color: #f8fafc;
  box-shadow: 0 12px 30px rgba(2, 6, 23, 0.42);
  border: 1px solid rgba(148, 163, 184, 0.24);
}

.pfm-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 8px;
  border-radius: 8px;
  border: none;
  background: rgba(255, 255, 255, 0.08);
  color: #f8fafc;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.pfm-btn:hover { background: rgba(255, 255, 255, 0.18); }
.pfm-btn.is-accent { background: rgba(99, 102, 241, 0.46); }
.pfm-btn.is-vision { background: linear-gradient(135deg, #4f46e5, #9333ea); }

.pfm-sep {
  width: 1px;
  height: 18px;
  background: rgba(148, 163, 184, 0.3);
  margin: 0 2px;
}

.pfm-colors {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 3px;
}

.pfm-hl-icon { opacity: 0.78; }

.pfm-color-dot {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 1.5px solid rgba(255, 255, 255, 0.65);
  cursor: pointer;
  padding: 0;
}

.pfm-color-dot:hover { transform: scale(1.18); }

.pfm-close {
  border: none;
  background: transparent;
  color: #cbd5e1;
  display: inline-flex;
  padding: 4px;
  cursor: pointer;
}

/* 底部居中悬浮分页条 */
.pdf-bottom-float-bar {
  position: absolute;
  bottom: 12px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 20;
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 6px 14px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(148, 163, 184, 0.25);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.14);
  font-size: 12px;
}

.pdf-borderless-shell.is-dark .pdf-bottom-float-bar {
  background: rgba(17, 24, 39, 0.88);
  border-color: rgba(148, 163, 184, 0.24);
  color: #e2e8f0;
}

.pdf-bottom-range {
  font-weight: 600;
  white-space: nowrap;
}

.pdf-bottom-mode {
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(99, 102, 241, 0.14);
  color: #6366f1;
  font-size: 11px;
  white-space: nowrap;
}

.pdf-borderless-shell.is-dark .pdf-bottom-mode {
  color: #a5b4fc;
}

.pdf-bottom-slider {
  width: 110px;
  accent-color: #6366f1;
  cursor: pointer;
}

.pdf-bottom-btn {
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  border-radius: 999px;
  padding: 3px 10px;
  font-size: 11.5px;
  cursor: pointer;
  white-space: nowrap;
}

.pdf-bottom-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}
</style>
