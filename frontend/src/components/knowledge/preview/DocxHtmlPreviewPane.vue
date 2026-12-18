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

interface DocxHeadingItem {
  id: string
  level: number
  text: string
}

type PaperTone = 'white' | 'warm' | 'sage' | 'dark'

const props = defineProps<{
  blob: Blob | null
  filename: string
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'outline-loaded', outline: Array<{ title: string; pageNo: number; children: [] }>): void
  (e: 'ask-ai', payload: { text: string; pageNo: number; locationLabel: string; mode?: 'explain' | 'translate' }): void
  (e: 'add-highlight', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'excerpt-to-note', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'create-annotation', payload: { text: string; pageNo: number; locationLabel: string }): void
}>()

const paperRef = ref<HTMLElement | null>(null)
const loading = ref(false)
const errorText = ref('')
const renderedHtml = ref('')
const headings = ref<DocxHeadingItem[]>([])
const showToc = ref(false)
const paperTone = ref<PaperTone>(props.isDark ? 'dark' : 'white')
let convertToken = 0

async function convertDocx(blob: Blob) {
  const token = ++convertToken
  loading.value = true
  errorText.value = ''
  renderedHtml.value = ''
  headings.value = []
  try {
    const mammothMod: any = await import('mammoth')
    if (token !== convertToken) return
    const mammoth = mammothMod.default || mammothMod
    const arrayBuffer = await blob.arrayBuffer()
    if (token !== convertToken) return
    const result = await mammoth.convertToHtml({ arrayBuffer })
    if (token !== convertToken) return
    renderedHtml.value = sanitizeRichHtml(result?.value || '<p>文档正文为空</p>')
    await nextTick()
    if (token !== convertToken) return
    const extracted: DocxHeadingItem[] = []
    const els = paperRef.value?.querySelectorAll('h1, h2, h3') || []
    els.forEach((el, idx) => {
      const text = (el.textContent || '').trim()
      if (!text) return
      const id = `docx-h-${idx + 1}`
      el.setAttribute('id', id)
      const level = Number(el.tagName.slice(1)) || 1
      extracted.push({ id, level, text })
    })
    headings.value = extracted
    emit(
      'outline-loaded',
      extracted.slice(0, 60).map((h, i) => ({
        title: h.text,
        pageNo: i + 1,
        children: [],
      })),
    )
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

function scrollToHeading(id: string) {
  const target = paperRef.value?.querySelector(`#${id}`)
  if (target) {
    target.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

function jumpToHeadingIndex(oneBasedIndex: number) {
  const h = headings.value[oneBasedIndex - 1]
  if (h) scrollToHeading(h.id)
}

defineExpose({
  jumpToPage: jumpToHeadingIndex,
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
    else renderedHtml.value = ''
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
          :class="'is-l' + h.level"
          @click="scrollToHeading(h.id)"
        >
          {{ h.text }}
        </button>
      </aside>
      <div class="docx-scroll-viewport">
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
          v-html="renderedHtml"
        />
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
