<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  ChevronLeft,
  ChevronRight,
  Columns2,
  Highlighter,
  Languages,
  LayoutGrid,
  Loader2,
  Maximize2,
  MessageSquareText,
  Minimize2,
  NotebookPen,
  Play,
  Star,
  StickyNote,
  Volume2,
  ZoomIn,
  ZoomOut,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'

interface SlideMeta {
  index: number // 1-based
  title: string
  plainText: string
  notes: string
}

const props = defineProps<{
  blob: Blob | null
  renderSource: 'pptx' | 'pdf'
  filename: string
  targetPage?: number | null
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'page-change', pageNo: number, totalPages: number): void
  (e: 'outline-loaded', outline: Array<{ title: string; pageNo: number; children: [] }>): void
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
  (e: 'create-annotation', payload: { text: string; pageNo: number; locationLabel: string }): void
}>()

const shellRef = ref<HTMLElement | null>(null)
const stageWrapRef = ref<HTMLElement | null>(null)
const pptxHostRef = ref<HTMLElement | null>(null)
const pdfCanvasRef = ref<HTMLCanvasElement | null>(null)

// 非响应式托管第三方预览引擎实例，严格 destroy 防泄漏
let pptxPreviewer: any = null
let pdfDoc: any = null
let activePdfRenderTask: any = null
let resizeObserver: ResizeObserver | null = null
let loadToken = 0

const loading = ref(false)
const errorText = ref('')
const totalSlides = ref(0)
const currentSlide = ref(1)
const zoomFactor = ref(1)
const viewMode = ref<'slide' | 'filmstrip'>('slide')
const showNotes = ref(false)
const showFilmstrip = ref(true)
const isFullscreen = ref(false)
const slidesMeta = ref<SlideMeta[]>([])

const activeSlideMeta = computed<SlideMeta | null>(
  () => slidesMeta.value[currentSlide.value - 1] || null,
)

function destroyEngines() {
  if (activePdfRenderTask) {
    try {
      activePdfRenderTask.cancel?.()
    } catch {
      // ignore
    }
    activePdfRenderTask = null
  }
  if (pdfDoc) {
    try {
      void pdfDoc.destroy?.()
    } catch {
      // ignore
    }
    pdfDoc = null
  }
  if (pptxPreviewer) {
    try {
      pptxPreviewer.destroy?.()
    } catch {
      // ignore
    }
    pptxPreviewer = null
  }
  if (pptxHostRef.value) {
    pptxHostRef.value.innerHTML = ''
  }
}

function extractXmlText(xml: string): string {
  const parser = new DOMParser()
  const doc = parser.parseFromString(xml, 'application/xml')
  const texts: string[] = []
  const nodes = doc.getElementsByTagNameNS('*', 't')
  for (let i = 0; i < nodes.length; i++) {
    const val = (nodes[i].textContent || '').trim()
    if (val) texts.push(val)
  }
  return texts.join(' ').replace(/\s+/g, ' ').trim()
}

async function parsePptxMetadata(buf: ArrayBuffer): Promise<SlideMeta[]> {
  try {
    const JSZipMod: any = await import('jszip')
    const JSZip = JSZipMod.default || JSZipMod
    const zip = await JSZip.loadAsync(buf)
    const slideFiles = Object.keys(zip.files)
      .filter((p) => /^ppt\/slides\/slide\d+\.xml$/i.test(p))
      .sort((a, b) => {
        const na = Number(a.match(/slide(\d+)\.xml/i)?.[1] || 0)
        const nb = Number(b.match(/slide(\d+)\.xml/i)?.[1] || 0)
        return na - nb
      })

    const out: SlideMeta[] = []
    for (let i = 0; i < slideFiles.length; i++) {
      const idx = i + 1
      const xml = await zip.files[slideFiles[i]].async('string')
      const plain = extractXmlText(xml)
      let notes = ''
      const noteEntry = zip.files[`ppt/notesSlides/notesSlide${idx}.xml`]
      if (noteEntry) {
        const nXml = await noteEntry.async('string')
        notes = extractXmlText(nXml).replace(/^\d+$/, '').trim()
      }
      const firstChunk = plain.split(/[。！？；\n]/)[0]?.slice(0, 32) || `第 ${idx} 页幻灯片`
      out.push({
        index: idx,
        title: firstChunk,
        plainText: plain,
        notes,
      })
    }
    return out
  } catch {
    return []
  }
}

function computeStageSize(): { width: number; height: number } {
  const wrap = stageWrapRef.value
  const availW = Math.max(480, (wrap?.clientWidth || 920) - 96)
  const availH = Math.max(300, (wrap?.clientHeight || 540) - 36)
  let width = Math.min(availW, availH * (16 / 9))
  width = Math.max(420, Math.min(1280, Math.floor(width * zoomFactor.value)))
  const height = Math.floor(width * (9 / 16))
  return { width, height }
}

async function loadPptxNative(blob: Blob, token: number) {
  const buf = await blob.arrayBuffer()
  if (token !== loadToken) return

  const metaBuf = buf.slice(0)
  const { init } = await import('pptx-preview')
  if (token !== loadToken) return

  loading.value = false
  await nextTick()
  if (token !== loadToken || !pptxHostRef.value) return

  const { width, height } = computeStageSize()
  const previewer = init(pptxHostRef.value, {
    width,
    height,
    mode: 'slide',
  })
  pptxPreviewer = previewer
  await previewer.load(buf)
  if (token !== loadToken) return

  const count = Math.max(1, Number(previewer.slideCount || 1))
  totalSlides.value = count
  // 先以轻量占位元数据立刻渲染首张幻灯片，再后台异步解包全部 slide XML，避免大 PPTX 阻塞首屏
  slidesMeta.value = Array.from({ length: count }, (_, idx) => ({
    index: idx + 1,
    title: `第 ${idx + 1} 页幻灯片`,
    plainText: '',
    notes: '',
  }))

  const initial = clampSlide(props.targetPage || 1)
  await goToSlide(initial)

  void parsePptxMetadata(metaBuf).then((parsedMeta) => {
    if (token !== loadToken) return
    slidesMeta.value = Array.from({ length: count }, (_, idx) => {
      const found = parsedMeta[idx]
      return (
        found || {
          index: idx + 1,
          title: `第 ${idx + 1} 页幻灯片`,
          plainText: '',
          notes: '',
        }
      )
    })
    emit(
      'outline-loaded',
      slidesMeta.value.map((s) => ({
        title: `${String(s.index).padStart(2, '0')} · ${s.title}`,
        pageNo: s.index,
        children: [],
      })),
    )
  })
}

async function loadPdfAsSlides(blob: Blob, token: number) {
  const [pdfjs, workerMod] = await Promise.all([
    import('pdfjs-dist/legacy/build/pdf.mjs'),
    import('pdfjs-dist/legacy/build/pdf.worker.min.mjs?url'),
  ])
  if (token !== loadToken) return
  pdfjs.GlobalWorkerOptions.workerSrc = workerMod.default
  const bytes = new Uint8Array(await blob.arrayBuffer())
  const doc: any = await pdfjs.getDocument({ data: bytes }).promise
  if (token !== loadToken) {
    await doc.destroy?.()
    return
  }
  pdfDoc = doc
  totalSlides.value = doc.numPages
  slidesMeta.value = Array.from({ length: doc.numPages }, (_, idx) => ({
    index: idx + 1,
    title: `幻灯片 ${idx + 1}`,
    plainText: '',
    notes: '',
  }))
  loading.value = false
  await nextTick()
  if (token !== loadToken) return

  emit(
    'outline-loaded',
    slidesMeta.value.map((s) => ({
      title: `第 ${s.index} 页`,
      pageNo: s.index,
      children: [],
    })),
  )
  await goToSlide(clampSlide(props.targetPage || 1))
}

async function renderPdfSlidePage(pageNo: number) {
  const canvas = pdfCanvasRef.value
  if (!pdfDoc || !canvas) return
  if (activePdfRenderTask) {
    try {
      activePdfRenderTask.cancel()
    } catch {
      // ignore
    }
    activePdfRenderTask = null
  }
  const page = await pdfDoc.getPage(pageNo)
  const baseVp = page.getViewport({ scale: 1 })
  const { width, height } = computeStageSize()
  const scale = Math.min(width / baseVp.width, height / baseVp.height)
  const vp = page.getViewport({ scale })
  const dpr = Math.min(window.devicePixelRatio || 1, 2)

  canvas.width = Math.max(1, Math.floor(vp.width * dpr))
  canvas.height = Math.max(1, Math.floor(vp.height * dpr))
  canvas.style.width = `${Math.floor(vp.width)}px`
  canvas.style.height = `${Math.floor(vp.height)}px`

  const ctx = canvas.getContext('2d')
  if (!ctx) return
  ctx.setTransform(1, 0, 0, 1, 0, 0)
  ctx.fillStyle = '#ffffff'
  ctx.fillRect(0, 0, canvas.width, canvas.height)
  const task = page.render({
    canvasContext: ctx,
    viewport: vp,
    canvas,
    transform: dpr !== 1 ? [dpr, 0, 0, dpr, 0, 0] : undefined,
  })
  activePdfRenderTask = task
  try {
    await task.promise
  } catch (err: any) {
    if (err?.name !== 'RenderingCancelledException') {
      throw err
    }
  } finally {
    if (activePdfRenderTask === task) activePdfRenderTask = null
  }
}

function clampSlide(n: number): number {
  if (totalSlides.value <= 0) return 1
  return Math.max(1, Math.min(totalSlides.value, Math.floor(n)))
}

async function goToSlide(slideNo: number) {
  const safe = clampSlide(slideNo)
  if (viewMode.value !== 'slide') {
    await ensureSlideStageVisibleAndRendered(safe)
    return
  }
  currentSlide.value = safe
  emit('page-change', safe, totalSlides.value)
  await nextTick()

  if (props.renderSource === 'pdf') {
    await renderPdfSlidePage(safe)
  } else if (pptxPreviewer && pptxHostRef.value && pptxHostRef.value.childElementCount > 0) {
    try {
      pptxPreviewer.renderSingleSlide(safe - 1)
    } catch {
      if (props.blob) {
        await reload()
      }
    }
  } else if (props.blob) {
    await reload()
  }
}

function stepSlide(delta: -1 | 1) {
  void goToSlide(currentSlide.value + delta)
}

async function ensureSlideStageVisibleAndRendered(targetSlide?: number) {
  viewMode.value = 'slide'
  const safe = clampSlide(targetSlide ?? currentSlide.value)
  currentSlide.value = safe
  emit('page-change', safe, totalSlides.value)
  await nextTick()

  if (props.renderSource === 'pdf') {
    if (pdfDoc) {
      await renderPdfSlidePage(safe)
    } else if (props.blob) {
      await reload()
    }
    return
  }

  if (pptxPreviewer && pptxHostRef.value && pptxHostRef.value.childElementCount > 0) {
    try {
      pptxPreviewer.renderSingleSlide(safe - 1)
    } catch {
      if (props.blob) {
        await reload()
      }
    }
  } else if (props.blob) {
    await reload()
  }
}

function toggleOverviewMode() {
  if (viewMode.value === 'slide') {
    viewMode.value = 'filmstrip'
  } else {
    void ensureSlideStageVisibleAndRendered(currentSlide.value)
  }
}

function selectSlideFromOverview(slideNo: number) {
  void ensureSlideStageVisibleAndRendered(slideNo)
}

async function adjustZoom(delta: number) {
  const next = Math.max(0.7, Math.min(1.5, Number((zoomFactor.value + delta).toFixed(2))))
  if (next === zoomFactor.value) return
  zoomFactor.value = next
  if (props.renderSource === 'pdf') {
    await renderPdfSlidePage(currentSlide.value)
  } else if (props.blob) {
    // pptx-preview 渲染尺寸由 init 决定，缩放通过 CSS transform 平滑实现即可保持零卡顿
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
  if (props.renderSource === 'pdf') {
    window.setTimeout(() => void renderPdfSlidePage(currentSlide.value), 120)
  }
}

function resolveActionText(): string {
  const selected = window.getSelection()?.toString().replace(/\s+/g, ' ').trim() || ''
  if (selected) return selected
  const pageText = activeSlideMeta.value?.plainText || ''
  if (pageText) return pageText.slice(0, 900)
  return `《${props.filename}》第 ${currentSlide.value} 页幻灯片`
}

function triggerSlideAction(kind: 'explain' | 'translate' | 'highlight' | 'excerpt' | 'annotate' | 'speak') {
  const text = resolveActionText()
  if (kind === 'speak') {
    if (!('speechSynthesis' in window)) {
      ElMessage.warning('当前浏览器不支持原生语音朗读')
      return
    }
    window.speechSynthesis.cancel()
    const utter = new SpeechSynthesisUtterance(text.slice(0, 600))
    utter.lang = /[\u4e00-\u9fa5]/.test(text) ? 'zh-CN' : 'en-US'
    window.speechSynthesis.speak(utter)
    ElMessage.success(`正在朗读第 ${currentSlide.value} 页内容`)
    return
  }
  const locationLabel = `第 ${currentSlide.value} 页幻灯片`
  if (kind === 'explain' || kind === 'translate') {
    emit('ask-ai', { text, pageNo: currentSlide.value, locationLabel, mode: kind })
  } else if (kind === 'highlight') {
    emit('add-highlight', { text, pageNo: currentSlide.value, locationLabel })
  } else if (kind === 'excerpt') {
    emit('excerpt-to-note', { text, pageNo: currentSlide.value, locationLabel })
  } else {
    emit('create-annotation', { text, pageNo: currentSlide.value, locationLabel })
  }
}

function handleKeydown(evt: KeyboardEvent) {
  const tag = (evt.target as HTMLElement | null)?.tagName?.toLowerCase()
  if (tag === 'input' || tag === 'textarea' || (evt.target as HTMLElement | null)?.isContentEditable) {
    return
  }
  if (evt.key === 'ArrowRight' || evt.key === 'PageDown' || (isFullscreen.value && evt.key === ' ')) {
    evt.preventDefault()
    stepSlide(1)
  } else if (evt.key === 'ArrowLeft' || evt.key === 'PageUp') {
    evt.preventDefault()
    stepSlide(-1)
  }
}

async function reload() {
  const token = ++loadToken
  destroyEngines()
  viewMode.value = 'slide'
  loading.value = true
  errorText.value = ''
  totalSlides.value = 0
  slidesMeta.value = []

  if (!props.blob) {
    loading.value = false
    return
  }
  try {
    if (props.renderSource === 'pdf') {
      await loadPdfAsSlides(props.blob, token)
    } else {
      await loadPptxNative(props.blob, token)
    }
  } catch (err: any) {
    if (token === loadToken) {
      loading.value = false
      errorText.value = err?.message || 'PPTX 幻灯片解析渲染失败，请尝试下载原件查看'
    }
  }
}

watch(
  () => [props.blob, props.renderSource] as const,
  () => {
    void reload()
  },
  { immediate: true },
)

watch(
  () => props.targetPage,
  (page) => {
    if (page && page >= 1 && totalSlides.value > 0 && page !== currentSlide.value) {
      void goToSlide(page)
    }
  },
)

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
  document.addEventListener('fullscreenchange', handleFullscreenChange)
  if (stageWrapRef.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      if (props.renderSource === 'pdf' && pdfDoc) {
        void renderPdfSlidePage(currentSlide.value)
      }
    })
    resizeObserver.observe(stageWrapRef.value)
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  document.removeEventListener('fullscreenchange', handleFullscreenChange)
  resizeObserver?.disconnect()
  if ('speechSynthesis' in window) {
    window.speechSynthesis.cancel()
  }
  destroyEngines()
})

defineExpose({
  jumpToPage: goToSlide,
})
</script>

<template>
  <div
    ref="shellRef"
    class="pptx-stage-shell"
    :class="{ 'is-dark': isDark, 'is-fullscreen': isFullscreen }"
  >
    <!-- 顶部幻灯片放映悬浮胶囊栏 -->
    <div class="pptx-float-bar">
      <div class="pptx-bar-group">
        <span class="pptx-mode-badge">
          <DocTypeIcon ext="pptx" :size="15" />
          <span>{{ renderSource === 'pdf' ? 'PPT 高保真放映' : 'PPT 原貌放映' }}</span>
        </span>

        <div class="pptx-pager-pill">
          <button type="button" class="pptx-icon-btn" :disabled="currentSlide <= 1" title="上一页 (←)" @click="stepSlide(-1)">
            <ChevronLeft :size="14" />
          </button>
          <span class="pptx-page-num">{{ currentSlide }} / {{ totalSlides || 1 }}</span>
          <button
            type="button"
            class="pptx-icon-btn"
            :disabled="currentSlide >= totalSlides"
            title="下一页 (→)"
            @click="stepSlide(1)"
          >
            <ChevronRight :size="14" />
          </button>
        </div>

        <button
          type="button"
          class="pptx-pill-btn"
          :class="{ 'is-active': showFilmstrip }"
          title="显示/隐藏底部胶片缩略条"
          @click="showFilmstrip = !showFilmstrip"
        >
          <LayoutGrid :size="13" />
          <span>胶片条</span>
        </button>

        <button
          type="button"
          class="pptx-pill-btn"
          :class="{ 'is-active': viewMode === 'filmstrip' }"
          title="在单页放映与全页总览间切换"
          @click="toggleOverviewMode"
        >
          <Columns2 :size="13" />
          <span>{{ viewMode === 'slide' ? '总览' : '返回放映' }}</span>
        </button>

        <div class="pptx-zoom-pill">
          <button type="button" class="pptx-icon-btn" title="缩小" @click="adjustZoom(-0.1)">
            <ZoomOut :size="13" />
          </button>
          <span class="pptx-zoom-val">{{ Math.round(zoomFactor * 100) }}%</span>
          <button type="button" class="pptx-icon-btn" title="放大" @click="adjustZoom(0.1)">
            <ZoomIn :size="13" />
          </button>
        </div>
      </div>

      <div class="pptx-bar-group">
        <button
          v-if="slidesMeta.some((s) => s.notes)"
          type="button"
          class="pptx-pill-btn"
          :class="{ 'is-active': showNotes }"
          title="查看本页演讲者备注"
          @click="showNotes = !showNotes"
        >
          <StickyNote :size="13" />
          <span>备注</span>
        </button>

        <button type="button" class="pptx-pill-btn" title="针对当前页或划选内容向 AI 提问" @click="triggerSlideAction('explain')">
          <MessageSquareText :size="13" />
          <span>讲解本页</span>
        </button>

        <button type="button" class="pptx-pill-btn" title="翻译划选或本页内容" @click="triggerSlideAction('translate')">
          <Languages :size="13" />
        </button>

        <button type="button" class="pptx-pill-btn" title="朗读本页内容" @click="triggerSlideAction('speak')">
          <Volume2 :size="13" />
        </button>

        <button type="button" class="pptx-pill-btn" title="加入课程重点本" @click="triggerSlideAction('highlight')">
          <Star :size="13" />
        </button>

        <button type="button" class="pptx-pill-btn" title="记为批注" @click="triggerSlideAction('annotate')">
          <Highlighter :size="13" />
        </button>

        <button type="button" class="pptx-pill-btn is-accent" title="摘录当前页要点到右侧笔记" @click="triggerSlideAction('excerpt')">
          <NotebookPen :size="13" />
          <span>摘录</span>
        </button>

        <button type="button" class="pptx-pill-btn is-present" title="全屏幻灯片放映" @click="toggleFullscreen">
          <Minimize2 v-if="isFullscreen" :size="13" />
          <Play v-else :size="13" />
          <span>{{ isFullscreen ? '退出放映' : '全屏放映' }}</span>
        </button>
      </div>
    </div>

    <!-- 中央 16:9 放映舞台 -->
    <div ref="stageWrapRef" class="pptx-stage-wrap">
      <div v-if="loading" class="pptx-state">
        <Loader2 :size="24" class="pptx-spin" />
        <span>正在解析 16:9 演示文稿版式与图形...</span>
      </div>
      <div v-else-if="errorText" class="pptx-state is-error">
        <AlertTriangle :size="24" />
        <span>{{ errorText }}</span>
      </div>

      <template v-else>
        <!-- 全页目录卡片总览视图（与单页舞台通过 v-show 共存，防止卸载 pptx-preview 挂载容器导致切回空白） -->
        <div v-show="viewMode === 'filmstrip'" class="pptx-overview-grid smlos-thin-scroll">
          <button
            v-for="s in slidesMeta"
            :key="s.index"
            type="button"
            class="pptx-ov-card"
            :class="{ 'is-active': s.index === currentSlide }"
            @click="selectSlideFromOverview(s.index)"
          >
            <div class="pptx-ov-head">
              <span class="pptx-ov-no">P{{ String(s.index).padStart(2, '0') }}</span>
              <Maximize2 :size="12" class="pptx-ov-jump" />
            </div>
            <div class="pptx-ov-title">{{ s.title }}</div>
            <p class="pptx-ov-snippet">{{ s.plainText.slice(0, 96) || '图形 / 视觉版式页' }}</p>
          </button>
        </div>

        <!-- 单页 16:9 放映主舞台（始终保活在 DOM 中，切回总览秒现且不丢失渲染实例） -->
        <div v-show="viewMode === 'slide'" class="pptx-slide-stage-body">
          <button
            v-if="totalSlides > 1"
            type="button"
            class="pptx-side-arrow is-prev"
            :disabled="currentSlide <= 1"
            title="上一页 (←)"
            @click="stepSlide(-1)"
          >
            <ChevronLeft :size="20" />
          </button>

          <div class="pptx-canvas-center">
            <div
              class="pptx-frame-card"
              :style="renderSource === 'pptx' ? { transform: `scale(${zoomFactor})`, transformOrigin: 'center center' } : undefined"
            >
              <canvas v-if="renderSource === 'pdf'" ref="pdfCanvasRef" class="pptx-pdf-canvas" />
              <div v-else ref="pptxHostRef" class="pptx-native-host" />
            </div>
          </div>

          <button
            v-if="totalSlides > 1"
            type="button"
            class="pptx-side-arrow is-next"
            :disabled="currentSlide >= totalSlides"
            title="下一页 (→)"
            @click="stepSlide(1)"
          >
            <ChevronRight :size="20" />
          </button>
        </div>
      </template>
    </div>

    <!-- 可选演讲者备注栏 -->
    <div v-if="showNotes && activeSlideMeta" class="pptx-notes-bar">
      <strong>第 {{ currentSlide }} 页演讲备注：</strong>
      <span>{{ activeSlideMeta.notes || '本页暂无演讲者备注' }}</span>
    </div>

    <!-- 底部胶片缩略条 -->
    <div v-if="showFilmstrip && totalSlides > 0 && viewMode === 'slide'" class="pptx-filmstrip smlos-thin-scroll">
      <button
        v-for="s in slidesMeta"
        :key="s.index"
        type="button"
        class="pptx-strip-item"
        :class="{ 'is-active': s.index === currentSlide }"
        :title="`第 ${s.index} 页：${s.title}`"
        @click="goToSlide(s.index)"
      >
        <span class="pptx-strip-no">{{ String(s.index).padStart(2, '0') }}</span>
        <span class="pptx-strip-title">{{ s.title }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.pptx-stage-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 520px;
  background: transparent;
  overflow: hidden;
}

.pptx-stage-shell.is-fullscreen {
  background: #0b1120;
  color: #f8fafc;
  padding: 16px 20px;
}

.pptx-float-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin: 0 auto 10px;
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.86);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(148, 163, 184, 0.24);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.08);
  max-width: 100%;
}

.pptx-stage-shell.is-dark .pptx-float-bar,
.pptx-stage-shell.is-fullscreen .pptx-float-bar {
  background: rgba(17, 24, 39, 0.88);
  border-color: rgba(148, 163, 184, 0.22);
  color: #e2e8f0;
}

.pptx-bar-group {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.pptx-mode-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #ea580c;
  background: rgba(234, 88, 12, 0.12);
}

.pptx-stage-shell.is-dark .pptx-mode-badge,
.pptx-stage-shell.is-fullscreen .pptx-mode-badge {
  color: #fdba74;
  background: rgba(249, 115, 22, 0.22);
}

.pptx-pager-pill,
.pptx-zoom-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 6px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.14);
}

.pptx-page-num,
.pptx-zoom-val {
  font-size: 11.5px;
  font-weight: 600;
  font-family: var(--font-mono);
  min-width: 44px;
  text-align: center;
}

.pptx-icon-btn {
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

.pptx-icon-btn:hover:not(:disabled) {
  background: rgba(99, 102, 241, 0.16);
  color: #6366f1;
}

.pptx-icon-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.pptx-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 27px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.26);
  background: transparent;
  color: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.pptx-pill-btn:hover,
.pptx-pill-btn.is-active {
  background: rgba(99, 102, 241, 0.14);
  border-color: rgba(99, 102, 241, 0.38);
  color: #4f46e5;
}

.pptx-stage-shell.is-dark .pptx-pill-btn:hover,
.pptx-stage-shell.is-dark .pptx-pill-btn.is-active,
.pptx-stage-shell.is-fullscreen .pptx-pill-btn.is-active {
  color: #c7d2fe;
}

.pptx-pill-btn.is-accent {
  background: rgba(79, 70, 229, 0.14);
  border-color: rgba(79, 70, 229, 0.35);
  color: #4f46e5;
  font-weight: 600;
}

.pptx-pill-btn.is-present {
  background: linear-gradient(135deg, #ea580c, #f97316);
  border-color: transparent;
  color: #ffffff;
  font-weight: 600;
}

.pptx-stage-wrap {
  flex: 1;
  min-height: 0;
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: auto;
  padding: 8px 46px;
}

.pptx-slide-stage-body {
  width: 100%;
  min-height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.pptx-canvas-center {
  display: flex;
  align-items: center;
  justify-content: center;
  margin: auto;
}

.pptx-frame-card {
  border-radius: 12px;
  overflow: hidden;
  background: #ffffff;
  box-shadow: 0 16px 42px rgba(2, 6, 23, 0.22);
  border: 1px solid rgba(148, 163, 184, 0.25);
  transition: transform 0.18s ease;
}

.pptx-pdf-canvas {
  display: block;
}

.pptx-native-host {
  position: relative;
}

/* 隐藏库自带的翻页按钮，统一由我们的玻璃态放映栏控制 */
.pptx-native-host :deep(.pptx-preview-wrapper) {
  background: #ffffff !important;
  overflow: hidden !important;
}

.pptx-side-arrow {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  z-index: 16;
  width: 38px;
  height: 38px;
  border-radius: 50%;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(10px);
  color: #1e293b;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  box-shadow: 0 6px 20px rgba(15, 23, 42, 0.16);
}

.pptx-stage-shell.is-dark .pptx-side-arrow,
.pptx-stage-shell.is-fullscreen .pptx-side-arrow {
  background: rgba(17, 24, 39, 0.88);
  color: #e2e8f0;
  border-color: rgba(148, 163, 184, 0.24);
}

.pptx-side-arrow.is-prev { left: 6px; }
.pptx-side-arrow.is-next { right: 6px; }
.pptx-side-arrow:disabled { opacity: 0.25; cursor: not-allowed; }

.pptx-notes-bar {
  margin: 6px 14px 0;
  padding: 8px 14px;
  border-radius: 10px;
  background: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.26);
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--color-text);
}

.pptx-filmstrip {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px 4px;
  overflow-x: auto;
  flex-shrink: 0;
}

.pptx-strip-item {
  flex: 0 0 148px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 8px 10px;
  border-radius: 10px;
  border: 1.5px solid rgba(148, 163, 184, 0.26);
  background: rgba(255, 255, 255, 0.8);
  color: #1e293b;
  text-align: left;
  cursor: pointer;
  transition: all 0.15s ease;
}

.pptx-stage-shell.is-dark .pptx-strip-item,
.pptx-stage-shell.is-fullscreen .pptx-strip-item {
  background: rgba(17, 24, 39, 0.82);
  border-color: rgba(148, 163, 184, 0.2);
  color: #e2e8f0;
}

.pptx-strip-item.is-active {
  border-color: #f97316;
  background: rgba(249, 115, 22, 0.12);
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.18);
}

.pptx-strip-no {
  font-size: 10.5px;
  font-weight: 700;
  font-family: var(--font-mono);
  color: #ea580c;
}

.pptx-strip-title {
  width: 100%;
  font-size: 12px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pptx-overview-grid {
  width: 100%;
  height: 100%;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(210px, 1fr));
  gap: 12px;
  align-content: start;
  padding: 6px 0 20px;
}

.pptx-ov-card {
  padding: 12px 14px;
  border-radius: 12px;
  border: 1.5px solid rgba(148, 163, 184, 0.24);
  background: rgba(255, 255, 255, 0.88);
  color: #0f172a;
  text-align: left;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.pptx-stage-shell.is-dark .pptx-ov-card {
  background: #111827;
  color: #e2e8f0;
  border-color: rgba(148, 163, 184, 0.2);
}

.pptx-ov-card.is-active {
  border-color: #f97316;
}

.pptx-ov-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.pptx-ov-no {
  font-size: 11px;
  font-weight: 700;
  font-family: var(--font-mono);
  color: #ea580c;
}

.pptx-ov-jump {
  opacity: 0.55;
}

.pptx-ov-title {
  font-size: 13px;
  font-weight: 700;
  line-height: 1.35;
}

.pptx-ov-snippet {
  margin: 0;
  font-size: 11.5px;
  opacity: 0.72;
  line-height: 1.5;
}

.pptx-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  font-size: 13.5px;
  color: #64748b;
}

.pptx-state.is-error {
  color: #ef4444;
}

.pptx-spin {
  animation: pptxSpin 1s linear infinite;
}

@keyframes pptxSpin {
  to {
    transform: rotate(360deg);
  }
}
</style>
