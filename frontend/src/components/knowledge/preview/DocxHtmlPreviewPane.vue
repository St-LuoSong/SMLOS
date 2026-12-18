<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  Highlighter,
  Languages,
  ListTree,
  Loader2,
  MessageSquareText,
  NotebookPen,
  Star,
  Volume2,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import { sanitizeRichHtml } from '@/utils/markdown'
import {
  extractDocxOutlineFromBuffer,
  type FlatOutlineEntry,
  type SourceOutlineNode,
} from '@/utils/sourceOutlineExtractor'

interface DocxHeadingItem {
  id: string
  level: number
  text: string
}

type PaperTone = 'white' | 'warm' | 'sage' | 'dark'

const props = defineProps<{
  blob: Blob | null
  filename: string
  fileHash?: string
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'outline-loaded', outline: SourceOutlineNode[]): void
  (e: 'active-outline-change', anchorId: string): void
  (e: 'ask-ai', payload: { text: string; pageNo: number; locationLabel: string; mode?: 'explain' | 'translate' }): void
  (e: 'add-highlight', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'excerpt-to-note', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'create-annotation', payload: { text: string; pageNo: number; locationLabel: string }): void
}>()

const scrollViewportRef = ref<HTMLElement | null>(null)
const paperRef = ref<HTMLElement | null>(null)
const loading = ref(false)
const errorText = ref('')
const renderedChunks = ref<string[]>([])
const headings = ref<DocxHeadingItem[]>([])
const activeHeadingId = ref('')
const showToc = ref(false)
const paperTone = ref<PaperTone>(props.isDark ? 'dark' : 'white')
let convertToken = 0
let createdImageBlobUrls: string[] = []
let scrollSpyObserver: IntersectionObserver | null = null
let pendingFlashTimer: number | null = null

function revokeDocxImageUrls() {
  for (const url of createdImageBlobUrls) {
    try {
      URL.revokeObjectURL(url)
    } catch {
      // ignore
    }
  }
  createdImageBlobUrls = []
}

function disconnectScrollSpy() {
  if (scrollSpyObserver) {
    scrollSpyObserver.disconnect()
    scrollSpyObserver = null
  }
}

function splitHtmlIntoBatches(safeHtml: string, batchSize = 36): string[] {
  if (!safeHtml || typeof DOMParser === 'undefined') return safeHtml ? [safeHtml] : []
  const doc = new DOMParser().parseFromString(safeHtml, 'text/html')
  const children = Array.from(doc.body.children)
  if (children.length <= batchSize) return [safeHtml]
  const batches: string[] = []
  for (let i = 0; i < children.length; i += batchSize) {
    batches.push(children.slice(i, i + batchSize).map((el) => el.outerHTML).join('\n'))
  }
  return batches
}

function normalizeMatchText(s: string): string {
  return s.replace(/\s+/g, '').toLowerCase()
}

function bindAnchorsAndScrollSpy(flatOutline: FlatOutlineEntry[]) {
  disconnectScrollSpy()
  const root = paperRef.value
  if (!root) return

  const headingEls = Array.from(root.querySelectorAll('h1, h2, h3, h4, h5, h6')) as HTMLElement[]
  const allBlocks = Array.from(root.querySelectorAll('h1, h2, h3, h4, h5, h6, p')) as HTMLElement[]
  const boundEls: HTMLElement[] = []

  if (flatOutline.length > 0) {
    let cursor = 0
    for (const entry of flatOutline) {
      const targetNorm = normalizeMatchText(entry.title)
      let matched: HTMLElement | null = null
      // 1. 优先在 h1..h6 中按文本顺序匹配
      for (let i = cursor; i < allBlocks.length; i++) {
        const cand = allBlocks[i]
        const candNorm = normalizeMatchText(cand.textContent || '')
        if (!candNorm) continue
        if (candNorm === targetNorm || (targetNorm.length >= 4 && candNorm.startsWith(targetNorm))) {
          matched = cand
          cursor = i + 1
          break
        }
      }
      if (matched) {
        matched.setAttribute('id', entry.anchorId)
        matched.setAttribute('data-outline-anchor', entry.anchorId)
        boundEls.push(matched)
      }
    }
  } else if (headingEls.length > 0) {
    headingEls.forEach((el, idx) => {
      const id = `docx-h-${idx + 1}`
      el.setAttribute('id', id)
      el.setAttribute('data-outline-anchor', id)
      boundEls.push(el)
    })
  }

  if (boundEls.length === 0 || typeof IntersectionObserver === 'undefined') return
  scrollSpyObserver = new IntersectionObserver(
    (entries) => {
      const visible = entries
        .filter((e) => e.isIntersecting)
        .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top)
      if (visible.length > 0) {
        const anchorId = (visible[0].target as HTMLElement).getAttribute('data-outline-anchor') || ''
        if (anchorId && anchorId !== activeHeadingId.value) {
          activeHeadingId.value = anchorId
          emit('active-outline-change', anchorId)
        }
      }
    },
    {
      root: scrollViewportRef.value || null,
      rootMargin: '-12% 0px -72% 0px',
      threshold: 0.01,
    },
  )
  for (const el of boundEls) {
    scrollSpyObserver.observe(el)
  }
}

async function convertDocx(blob: Blob) {
  const token = ++convertToken
  loading.value = true
  errorText.value = ''
  renderedChunks.value = []
  headings.value = []
  activeHeadingId.value = ''
  disconnectScrollSpy()
  revokeDocxImageUrls()

  try {
    const [mammothMod, arrayBuffer] = await Promise.all([
      import('mammoth') as Promise<any>,
      blob.arrayBuffer(),
    ])
    if (token !== convertToken) return
    const mammoth = mammothMod.default || mammothMod

    // 并行提取原生 Word XML 多级目录（支持 Heading 1~6 / outlineLvl + 轻量兜底 + SHA-256 缓存）
    const outlinePromise = extractDocxOutlineFromBuffer(arrayBuffer.slice(0), props.fileHash)

    // 关键提速：使用 ObjectURL + loading="lazy" 替代巨型 Base64 字符串内联，主线程解析提速 5~10 倍
    const localUrls: string[] = []
    const convertImage = mammoth.images?.imgElement
      ? mammoth.images.imgElement((image: any) =>
          image.readAsArrayBuffer().then((imgBuf: ArrayBuffer) => {
            const imgBlob = new Blob([imgBuf], { type: image.contentType || 'image/png' })
            const objUrl = URL.createObjectURL(imgBlob)
            localUrls.push(objUrl)
            return { src: objUrl, loading: 'lazy', decoding: 'async' }
          }),
        )
      : undefined

    const result = await mammoth.convertToHtml(
      { arrayBuffer },
      convertImage ? { convertImage } : undefined,
    )
    if (token !== convertToken) {
      localUrls.forEach((u) => URL.revokeObjectURL(u))
      return
    }
    createdImageBlobUrls = localUrls

    const safeHtml = sanitizeRichHtml(result?.value || '<p>文档正文为空</p>')
    const batches = splitHtmlIntoBatches(safeHtml, 36)
    const outlineResult = await outlinePromise
    if (token !== convertToken) return

    // 先挂第 1 批立即出首屏，后续批次按帧渐进追加避免大 DOCX 一次性挂载假死
    renderedChunks.value = batches.length > 0 ? [batches[0]] : []
    loading.value = false

    const flatList = outlineResult.flat
    headings.value = flatList.map((f) => ({ id: f.anchorId, level: f.level, text: f.title }))
    if (outlineResult.tree.length > 0) {
      emit('outline-loaded', outlineResult.tree)
    }

    const appendBatch = (idx: number) => {
      if (token !== convertToken) return
      if (idx >= batches.length) {
        void nextTick(() => {
          if (token !== convertToken) return
          if (outlineResult.flat.length === 0) {
            const fallbackEls = Array.from(paperRef.value?.querySelectorAll('h1, h2, h3, h4, h5, h6') || [])
            const fallbackFlat: FlatOutlineEntry[] = fallbackEls
              .map((el, i) => ({
                anchorId: `docx-h-${i + 1}`,
                title: (el.textContent || '').trim(),
                level: Number(el.tagName.slice(1)) || 1,
                index: i + 1,
              }))
              .filter((x) => Boolean(x.title))
            headings.value = fallbackFlat.map((f) => ({ id: f.anchorId, level: f.level, text: f.title }))
            if (fallbackFlat.length > 0) {
              emit(
                'outline-loaded',
                fallbackFlat.map((f) => ({
                  title: f.title,
                  pageNo: f.index,
                  level: f.level,
                  anchorId: f.anchorId,
                  locationBadge: `H${f.level}`,
                  children: [],
                })),
              )
            }
            bindAnchorsAndScrollSpy(fallbackFlat)
          } else {
            bindAnchorsAndScrollSpy(outlineResult.flat)
          }
        })
        return
      }
      renderedChunks.value = [...renderedChunks.value, batches[idx]]
      window.requestAnimationFrame(() => appendBatch(idx + 1))
    }

    await nextTick()
    if (token !== convertToken) return
    bindAnchorsAndScrollSpy(outlineResult.flat)
    if (batches.length > 1) {
      window.requestAnimationFrame(() => appendBatch(1))
    }
  } catch (err: any) {
    if (token === convertToken) {
      errorText.value = err?.message || 'DOCX 文档排版渲染失败，请下载原件查看'
    }
  } finally {
    if (token === convertToken) {
      loading.value = false
    }
  }
}

function flashTargetElement(el: HTMLElement) {
  el.classList.remove('is-outline-flash')
  void el.offsetWidth
  el.classList.add('is-outline-flash')
  if (pendingFlashTimer !== null) window.clearTimeout(pendingFlashTimer)
  pendingFlashTimer = window.setTimeout(() => {
    el.classList.remove('is-outline-flash')
    pendingFlashTimer = null
  }, 1400)
}

function scrollToHeading(id: string) {
  const target = paperRef.value?.querySelector(`[id="${CSS.escape(id)}"]`) as HTMLElement | null
  if (target) {
    target.scrollIntoView({ behavior: 'smooth', block: 'start' })
    activeHeadingId.value = id
    emit('active-outline-change', id)
    flashTargetElement(target)
  }
}

function jumpToHeadingIndex(oneBasedIndex: number) {
  const h = headings.value[oneBasedIndex - 1]
  if (h) scrollToHeading(h.id)
}

defineExpose({
  jumpToPage: jumpToHeadingIndex,
  jumpToAnchor: scrollToHeading,
})

function getSelectedText(): string {
  const txt = window.getSelection()?.toString().replace(/\s+/g, ' ').trim() || ''
  if (!txt) {
    ElMessage.info('请先在文档正文中划选一段文字')
  }
  return txt
}

function handleSelectionAction(kind: 'explain' | 'translate' | 'highlight' | 'excerpt' | 'annotate' | 'speak') {
  const text = getSelectedText()
  if (!text) return
  if (kind === 'speak') {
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
  if (kind === 'explain' || kind === 'translate') {
    emit('ask-ai', { text, pageNo: 1, locationLabel: 'DOCX 正文', mode: kind })
  } else if (kind === 'highlight') {
    emit('add-highlight', { text, pageNo: 1, locationLabel: 'DOCX 正文' })
  } else if (kind === 'excerpt') {
    emit('excerpt-to-note', { text, pageNo: 1, locationLabel: 'DOCX 正文' })
  } else {
    emit('create-annotation', { text, pageNo: 1, locationLabel: 'DOCX 正文' })
  }
}

watch(
  () => props.blob,
  (b) => {
    if (b) void convertDocx(b)
    else {
      renderedChunks.value = []
      headings.value = []
      disconnectScrollSpy()
      revokeDocxImageUrls()
    }
  },
  { immediate: true },
)

watch(
  () => props.isDark,
  (dark) => {
    if (dark && paperTone.value === 'white') paperTone.value = 'dark'
    else if (!dark && paperTone.value === 'dark') paperTone.value = 'white'
  },
)

onBeforeUnmount(() => {
  convertToken++
  disconnectScrollSpy()
  revokeDocxImageUrls()
  if (pendingFlashTimer !== null) window.clearTimeout(pendingFlashTimer)
  if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
    window.speechSynthesis.cancel()
  }
})
</script>

<template>
  <div class="docx-pane-shell" :class="{ 'is-dark': isDark }">
    <div class="docx-float-bar">
      <div class="docx-bar-left">
        <span class="docx-mode-badge">
          <DocTypeIcon ext="docx" :size="15" />
          <span>Word 原貌阅读</span>
        </span>
        <button
          v-if="headings.length > 0"
          type="button"
          class="docx-pill-btn"
          :class="{ 'is-accent': showToc }"
          @click="showToc = !showToc"
        >
          <ListTree :size="13" />
          <span>目录 ({{ headings.length }})</span>
        </button>
        <div class="docx-tone-dots" title="阅读底色">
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
            title="暖纸护眼"
            @click="paperTone = 'warm'"
          />
          <button
            type="button"
            class="tone-dot is-sage"
            :class="{ 'is-active': paperTone === 'sage' }"
            title="豆沙绿"
            @click="paperTone = 'sage'"
          />
          <button
            type="button"
            class="tone-dot is-dark"
            :class="{ 'is-active': paperTone === 'dark' }"
            title="深色阅读"
            @click="paperTone = 'dark'"
          />
        </div>
      </div>

      <div class="docx-bar-right">
        <button type="button" class="docx-pill-btn" @click="handleSelectionAction('explain')">
          <MessageSquareText :size="13" />
          <span>AI 解释</span>
        </button>
        <button type="button" class="docx-pill-btn" @click="handleSelectionAction('translate')">
          <Languages :size="13" />
          <span>翻译</span>
        </button>
        <button type="button" class="docx-pill-btn" @click="handleSelectionAction('speak')">
          <Volume2 :size="13" />
          <span>朗读</span>
        </button>
        <button type="button" class="docx-pill-btn" @click="handleSelectionAction('highlight')">
          <Star :size="13" />
          <span>重点本</span>
        </button>
        <button type="button" class="docx-pill-btn" @click="handleSelectionAction('annotate')">
          <Highlighter :size="13" />
          <span>批注</span>
        </button>
        <button type="button" class="docx-pill-btn is-accent" @click="handleSelectionAction('excerpt')">
          <NotebookPen :size="13" />
          <span>摘录笔记</span>
        </button>
      </div>
    </div>

    <div class="docx-body-row">
      <aside v-if="showToc && headings.length > 0" class="docx-toc-rail smlos-thin-scroll">
        <button
          v-for="h in headings"
          :key="h.id"
          type="button"
          class="docx-toc-item"
          :class="['is-l' + Math.min(4, h.level), { 'is-active': activeHeadingId === h.id }]"
          @click="scrollToHeading(h.id)"
        >
          {{ h.text }}
        </button>
      </aside>
      <div ref="scrollViewportRef" class="docx-scroll-viewport">
        <div v-if="loading" class="docx-state">
          <Loader2 :size="22" class="docx-spin" />
          <span>正在解析 Word 文档排版原貌...</span>
        </div>
        <div v-else-if="errorText" class="docx-state is-error">{{ errorText }}</div>
        <article
          v-else
          ref="paperRef"
          class="docx-paper-sheet"
          :class="'paper-' + paperTone"
        >
          <div
            v-for="(chunkHtml, idx) in renderedChunks"
            :key="idx"
            class="docx-chunk-section"
            v-html="chunkHtml"
          />
        </article>
      </div>
    </div>
  </div>
</template>

<style scoped>
.docx-pane-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 500px;
  background: transparent;
}

.docx-toc-item.is-active {
  background: rgba(79, 70, 229, 0.14);
  color: #4f46e5;
  font-weight: 700;
}

.docx-paper-sheet :deep(.is-outline-flash) {
  animation: docxOutlineFlash 1.4s ease;
  border-radius: 6px;
}

@keyframes docxOutlineFlash {
  0% { background-color: rgba(99, 102, 241, 0.26); }
  100% { background-color: transparent; }
}

.docx-float-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin: 0 auto 12px;
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.86);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(148, 163, 184, 0.24);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.08);
  max-width: 100%;
}

.docx-pane-shell.is-dark .docx-float-bar {
  background: rgba(15, 23, 42, 0.84);
  border-color: rgba(148, 163, 184, 0.22);
  box-shadow: 0 10px 28px rgba(2, 6, 23, 0.45);
}

.docx-bar-left,
.docx-bar-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.docx-mode-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #4f46e5;
  background: rgba(79, 70, 229, 0.12);
}

.docx-pane-shell.is-dark .docx-mode-badge {
  color: #a5b4fc;
  background: rgba(99, 102, 241, 0.22);
}

.docx-tone-dots {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 6px;
}

.tone-dot {
  width: 15px;
  height: 15px;
  border-radius: 50%;
  border: 1.5px solid rgba(15, 23, 42, 0.22);
  cursor: pointer;
  padding: 0;
}
.tone-dot.is-white { background: #ffffff; }
.tone-dot.is-warm { background: #f6f4ee; }
.tone-dot.is-sage { background: #e1f0e3; }
.tone-dot.is-dark { background: #1e293b; border-color: rgba(255, 255, 255, 0.35); }
.tone-dot.is-active { box-shadow: 0 0 0 2px #6366f1; }

.docx-pill-btn {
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

.docx-pill-btn:hover {
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
}

.docx-pill-btn.is-accent {
  background: rgba(79, 70, 229, 0.14);
  border-color: rgba(79, 70, 229, 0.35);
  color: #4f46e5;
  font-weight: 600;
}

.docx-pane-shell.is-dark .docx-pill-btn.is-accent {
  color: #c7d2fe;
}

.docx-body-row {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 12px;
  overflow: hidden;
}

.docx-toc-rail {
  width: 210px;
  flex-shrink: 0;
  overflow-y: auto;
  padding: 10px 8px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(148, 163, 184, 0.22);
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.docx-pane-shell.is-dark .docx-toc-rail {
  background: rgba(17, 24, 39, 0.8);
  border-color: rgba(148, 163, 184, 0.18);
}

.docx-toc-item {
  border: none;
  background: transparent;
  color: inherit;
  text-align: left;
  padding: 5px 8px;
  border-radius: 7px;
  font-size: 12px;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.docx-toc-item:hover {
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
}

.docx-toc-item.is-l2 { padding-left: 18px; opacity: 0.88; }
.docx-toc-item.is-l3 { padding-left: 28px; opacity: 0.76; font-size: 11.5px; }

.docx-scroll-viewport {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  padding: 6px 14px 36px;
}

.docx-state {
  min-height: 360px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 13.5px;
  color: #64748b;
}

.docx-state.is-error {
  color: #ef4444;
}

.docx-spin {
  animation: docxSpin 1s linear infinite;
}

@keyframes docxSpin {
  to { transform: rotate(360deg); }
}

.docx-paper-sheet {
  max-width: 860px;
  margin: 0 auto;
  padding: 40px 48px;
  border-radius: 12px;
  box-shadow: 0 12px 34px rgba(15, 23, 42, 0.14);
  line-height: 1.8;
  font-size: 15px;
}

.docx-paper-sheet.paper-white {
  background: #ffffff;
  color: #0f172a;
}

.docx-paper-sheet.paper-warm {
  background: #f6f4ee;
  color: #2c2822;
}

.docx-paper-sheet.paper-sage {
  background: #e6f1e7;
  color: #1c2d21;
}

.docx-paper-sheet.paper-dark {
  background: #131c2e;
  color: #e2e8f0;
  border: 1px solid rgba(148, 163, 184, 0.16);
}

.docx-paper-sheet :deep(img) {
  max-width: 100%;
  height: auto;
  border-radius: 6px;
}

.docx-paper-sheet :deep(table) {
  width: 100%;
  border-collapse: collapse;
  margin: 14px 0;
  font-size: 13.5px;
}

.docx-paper-sheet :deep(th),
.docx-paper-sheet :deep(td) {
  border: 1px solid rgba(148, 163, 184, 0.35);
  padding: 7px 10px;
}

.docx-paper-sheet :deep(h1),
.docx-paper-sheet :deep(h2),
.docx-paper-sheet :deep(h3) {
  margin-top: 1.3em;
  margin-bottom: 0.55em;
  font-weight: 700;
}
</style>
