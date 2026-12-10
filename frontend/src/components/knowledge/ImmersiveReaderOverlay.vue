<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  BookOpen,
  ListTree,
  Minus,
  Moon,
  Plus,
  Sun,
  X,
} from 'lucide-vue-next'
import { hydrateAuthorizedImagesInElement } from '@/services/knowledge'
import type { AggregatedDoc, LocalDocDraft } from '@/utils/knowledgeDocAggregator'
import { renderSafeMarkdown, sanitizeRichHtml } from '@/utils/markdown'

type ReaderTheme = 'white' | 'warm' | 'green' | 'night'

const props = defineProps<{
  visible: boolean
  doc: AggregatedDoc | null
  draft: LocalDocDraft | null
  viewingDraftMode: boolean
  initialSectionId?: string | null
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'section-change', sectionId: string): void
}>()

const readerTheme = ref<ReaderTheme>('white')
const fontSize = ref(17)
const outlineOpen = ref(false)
const activeSecId = ref<string | null>(props.initialSectionId || null)
const scrollContainerRef = ref<HTMLElement | null>(null)
const sentinelRef = ref<HTMLElement | null>(null)

// 针对 1000+ 切片超长文档的分块渐进加载窗口（保持 60fps 流畅滚动）
const visibleSectionLimit = ref(30)
let sentinelObserver: IntersectionObserver | null = null
let spyObserver: IntersectionObserver | null = null

const visibleSections = computed(() => {
  if (!props.doc) return []
  return props.doc.sections.slice(0, visibleSectionLimit.value)
})

const hasMoreSections = computed(() =>
  Boolean(props.doc && visibleSectionLimit.value < props.doc.sections.length),
)

const renderedDraftHtml = computed(() => {
  if (!props.draft) return ''
  if (props.draft.html) return sanitizeRichHtml(props.draft.html)
  return renderSafeMarkdown(props.draft.markdown, false)
})

function adjustFontSize(delta: number) {
  fontSize.value = Math.min(24, Math.max(14, fontSize.value + delta))
}

function jumpToSection(sectionId: string) {
  if (!props.doc) return
  const idx = props.doc.sections.findIndex((s) => s.id === sectionId)
  if (idx >= 0 && idx + 8 > visibleSectionLimit.value) {
    visibleSectionLimit.value = Math.min(props.doc.sections.length, idx + 16)
  }
  activeSecId.value = sectionId
  emit('section-change', sectionId)
  void nextTick(() => {
    const el = scrollContainerRef.value?.querySelector<HTMLElement>(
      `[data-immersive-sec="${sectionId}"]`,
    )
    if (el) {
      el.scrollIntoView({ behavior: 'smooth', block: 'start' })
    }
    outlineOpen.value = false
  })
}

function setupObservers() {
  sentinelObserver?.disconnect()
  spyObserver?.disconnect()
  if (!props.visible || !scrollContainerRef.value) return
  void hydrateAuthorizedImagesInElement(scrollContainerRef.value)

  if (sentinelRef.value) {
    sentinelObserver = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting) && props.doc) {
          visibleSectionLimit.value = Math.min(
            props.doc.sections.length,
            visibleSectionLimit.value + 24,
          )
        }
      },
      { root: scrollContainerRef.value, rootMargin: '400px 0px' },
    )
    sentinelObserver.observe(sentinelRef.value)
  }

  const anchors = scrollContainerRef.value.querySelectorAll<HTMLElement>('[data-immersive-sec]')
  if (anchors.length > 0) {
    spyObserver = new IntersectionObserver(
      (entries) => {
        const visible = entries
          .filter((e) => e.isIntersecting)
          .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top)
        if (visible.length > 0) {
          const sid = visible[0].target.getAttribute('data-immersive-sec')
          if (sid) {
            activeSecId.value = sid
            emit('section-change', sid)
          }
        }
      },
      { root: scrollContainerRef.value, rootMargin: '-8% 0px -70% 0px', threshold: 0 },
    )
    anchors.forEach((a) => spyObserver?.observe(a))
  }
}

function handleGlobalKeydown(evt: KeyboardEvent) {
  if (!props.visible) return
  if (evt.key === 'Escape') {
    evt.preventDefault()
    if (outlineOpen.value) {
      outlineOpen.value = false
    } else {
      emit('close')
    }
  }
}

watch(
  () => props.visible,
  (open) => {
    if (open) {
      visibleSectionLimit.value = 30
      activeSecId.value = props.initialSectionId || props.doc?.sections[0]?.id || null
      void nextTick(() => {
        setupObservers()
        if (props.initialSectionId) {
          jumpToSection(props.initialSectionId)
        }
      })
    } else {
      outlineOpen.value = false
      sentinelObserver?.disconnect()
      spyObserver?.disconnect()
    }
  },
)

watch(visibleSectionLimit, () => {
  void nextTick(() => setupObservers())
})

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
  sentinelObserver?.disconnect()
  spyObserver?.disconnect()
})
</script>

<template>
  <Teleport to="body">
    <div v-if="visible && doc" class="immersive-overlay" :class="`theme-${readerTheme}`">
      <!-- 左侧一键滑出的浮动目录抽屉 -->
      <transition name="slide-drawer">
        <aside v-if="outlineOpen" class="immersive-outline-drawer">
          <div class="drawer-head">
            <div class="drawer-title">
              <BookOpen :size="15" />
              <span>文档目录（{{ doc.deduplicatedSectionCount }}）</span>
            </div>
            <button type="button" class="drawer-close-btn" @click="outlineOpen = false">
              <X :size="15" />
            </button>
          </div>
          <div class="drawer-list">
            <button
              v-for="sec in doc.sections"
              :key="sec.id"
              type="button"
              class="drawer-sec-item"
              :class="[`lvl-${sec.level}`, { 'is-active': activeSecId === sec.id }]"
              @click="jumpToSection(sec.id)"
            >
              <span class="drawer-sec-title">{{ sec.title }}</span>
              <small>{{ sec.pageRangeLabel }}</small>
            </button>
          </div>
        </aside>
      </transition>

      <!-- 主阅读滚动区 -->
      <div
        ref="scrollContainerRef"
        class="immersive-scroll-area"
        @click="outlineOpen = false"
      >
        <article
          class="immersive-article"
          :style="{ fontSize: `${fontSize}px` }"
        >
          <header class="immersive-doc-header">
            <div class="immersive-doc-kicker">
              沉浸式专注阅读 · {{ doc.fileExt.toUpperCase() }} · 共 {{ doc.wordCount }} 字
            </div>
            <h1>{{ doc.filename }}</h1>
          </header>

          <!-- 修订版富文本阅读 -->
          <div
            v-if="draft && viewingDraftMode"
            class="immersive-prose"
            v-html="renderedDraftHtml"
          />

          <!-- 全量切片连续阅读流（分块渐进加载） -->
          <template v-else>
            <section
              v-for="sec in visibleSections"
              :key="sec.id"
              :data-immersive-sec="sec.id"
              class="immersive-sec-block"
            >
              <div class="immersive-sec-heading" :class="`lvl-${sec.level}`">
                <component :is="`h${sec.level}`">{{ sec.title }}</component>
                <span class="immersive-page-tag">{{ sec.pageRangeLabel }}</span>
              </div>

              <div
                v-for="chunk in sec.chunks"
                :key="chunk.chunkId"
                :data-chunk-id="chunk.chunkId"
                :data-page="chunk.pageNo ?? ''"
                class="immersive-prose"
                v-html="renderSafeMarkdown(chunk.cleanedMarkdown, false)"
              />
            </section>

            <div v-if="hasMoreSections" ref="sentinelRef" class="immersive-load-more">
              <button
                type="button"
                class="load-more-btn"
                @click="visibleSectionLimit = Math.min(doc.sections.length, visibleSectionLimit + 30)"
              >
                继续加载后续章节（已加载 {{ visibleSections.length }} / {{ doc.sections.length }} 节）
              </button>
            </div>
          </template>
        </article>
      </div>

      <!-- 底部中央悬浮胶囊控制栏（支持空闲自动弱化） -->
      <div class="immersive-capsule-bar">
        <!-- 主题切换组 -->
        <div class="cap-group">
          <button
            type="button"
            class="cap-theme-btn"
            :class="{ 'is-active': readerTheme === 'white' }"
            title="洁白模式 (#FFFFFF)"
            @click="readerTheme = 'white'"
          >
            <Sun :size="13" />
            <span>洁白</span>
          </button>
          <button
            type="button"
            class="cap-theme-btn"
            :class="{ 'is-active': readerTheme === 'warm' }"
            title="护眼暖纸色 (#F6F1E7)"
            @click="readerTheme = 'warm'"
          >
            <span class="swatch swatch-warm" />
            <span>暖纸</span>
          </button>
          <button
            type="button"
            class="cap-theme-btn"
            :class="{ 'is-active': readerTheme === 'green' }"
            title="护眼豆沙绿 (#E3EDCD)"
            @click="readerTheme = 'green'"
          >
            <span class="swatch swatch-green" />
            <span>豆沙绿</span>
          </button>
          <button
            type="button"
            class="cap-theme-btn"
            :class="{ 'is-active': readerTheme === 'night' }"
            title="深色夜间阅读"
            @click="readerTheme = 'night'"
          >
            <Moon :size="13" />
          </button>
        </div>

        <span class="cap-divider" />

        <!-- 字号调节 -->
        <div class="cap-group">
          <button type="button" class="cap-icon-btn" title="减小字号" @click="adjustFontSize(-1)">
            <Minus :size="13" />
            <span>A-</span>
          </button>
          <span class="cap-font-val">{{ fontSize }}px</span>
          <button type="button" class="cap-icon-btn" title="增大字号" @click="adjustFontSize(1)">
            <Plus :size="13" />
            <span>A+</span>
          </button>
        </div>

        <span class="cap-divider" />

        <!-- 浮动目录与退出 -->
        <button
          type="button"
          class="cap-action-btn"
          :class="{ 'is-active': outlineOpen }"
          @click.stop="outlineOpen = !outlineOpen"
        >
          <ListTree :size="14" />
          <span>目录</span>
        </button>

        <button type="button" class="cap-exit-btn" @click="emit('close')">
          <X :size="14" />
          <span>退出沉浸 (Esc)</span>
        </button>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.immersive-overlay {
  position: fixed;
  inset: 0;
  z-index: 2000;
  display: flex;
  flex-direction: column;
  transition: background-color 0.25s ease, color 0.25s ease;
}

.immersive-overlay.theme-white {
  --ir-bg: #ffffff;
  --ir-text: #1e293b;
  --ir-muted: #64748b;
  --ir-border: rgba(15, 23, 42, 0.08);
  --ir-soft: #f8fafc;
}

.immersive-overlay.theme-warm {
  --ir-bg: #f6f1e7;
  --ir-text: #2c261e;
  --ir-muted: #786a56;
  --ir-border: rgba(92, 72, 46, 0.14);
  --ir-soft: #ede5d5;
}

.immersive-overlay.theme-green {
  --ir-bg: #e3edcd;
  --ir-text: #1f2e22;
  --ir-muted: #4b6350;
  --ir-border: rgba(31, 46, 34, 0.14);
  --ir-soft: #d5e4b8;
}

.immersive-overlay.theme-night {
  --ir-bg: #0f172a;
  --ir-text: #e2e8f0;
  --ir-muted: #94a3b8;
  --ir-border: rgba(148, 163, 184, 0.16);
  --ir-soft: #1e293b;
}

.immersive-overlay {
  background-color: var(--ir-bg);
  color: var(--ir-text);
}

.immersive-scroll-area {
  flex: 1;
  overflow-y: auto;
  padding: 52px 24px 120px;
}

.immersive-article {
  max-width: 790px;
  margin: 0 auto;
  line-height: 1.8;
}

.immersive-doc-header {
  margin-bottom: 34px;
  padding-bottom: 20px;
  border-bottom: 1px solid var(--ir-border);
}

.immersive-doc-kicker {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ir-muted);
  margin-bottom: 8px;
}

.immersive-doc-header h1 {
  margin: 0;
  font-size: 28px;
  line-height: 1.35;
  font-weight: 800;
  color: var(--ir-text);
}

.immersive-sec-block {
  margin-bottom: 24px;
  content-visibility: auto;
  contain-intrinsic-size: 260px;
}

.immersive-sec-heading {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin: 26px 0 12px;
}

.immersive-sec-heading h1,
.immersive-sec-heading h2,
.immersive-sec-heading h3 {
  margin: 0;
  color: var(--ir-text);
  font-weight: 700;
}

.immersive-sec-heading.lvl-1 h1 {
  font-size: 1.45em;
}
.immersive-sec-heading.lvl-2 h2 {
  font-size: 1.22em;
}
.immersive-sec-heading.lvl-3 h3 {
  font-size: 1.08em;
}

.immersive-page-tag {
  font-size: 12px;
  font-family: var(--font-mono);
  color: var(--ir-muted);
  white-space: nowrap;
}

.immersive-prose {
  color: var(--ir-text);
  word-break: break-word;
}

.immersive-prose :deep(p) {
  margin: 0 0 14px;
}

.immersive-prose :deep(blockquote) {
  margin: 14px 0;
  padding: 10px 16px;
  border-left: 3px solid #4f6ef7;
  background: var(--ir-soft);
  border-radius: 0 10px 10px 0;
}

.immersive-prose :deep(pre) {
  padding: 14px 16px;
  border-radius: 10px;
  background: var(--ir-soft);
  border: 1px solid var(--ir-border);
  overflow-x: auto;
  font-size: 0.85em;
}

.immersive-prose :deep(table) {
  width: 100%;
  border-collapse: collapse;
  margin: 16px 0;
}

.immersive-prose :deep(th),
.immersive-prose :deep(td) {
  border: 1px solid var(--ir-border);
  padding: 8px 12px;
}

.immersive-prose :deep(img) {
  max-width: 100%;
  border-radius: 10px;
}

.immersive-load-more {
  padding: 20px 0;
  text-align: center;
}

.load-more-btn {
  padding: 8px 18px;
  border-radius: 999px;
  border: 1px solid var(--ir-border);
  background: var(--ir-soft);
  color: var(--ir-text);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

/* 左侧浮动目录抽屉 */
.immersive-outline-drawer {
  position: fixed;
  top: 20px;
  bottom: 88px;
  left: 20px;
  width: 300px;
  max-width: calc(100vw - 40px);
  z-index: 2020;
  border-radius: 16px;
  background: rgba(15, 23, 42, 0.92);
  backdrop-filter: blur(16px);
  border: 1px solid rgba(148, 163, 184, 0.24);
  box-shadow: 0 20px 44px rgba(2, 6, 23, 0.4);
  color: #f8fafc;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
}

.drawer-title {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13.5px;
  font-weight: 700;
}

.drawer-close-btn {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  border: none;
  background: transparent;
  color: #94a3b8;
  cursor: pointer;
}

.drawer-close-btn:hover {
  background: rgba(255, 255, 255, 0.1);
  color: #ffffff;
}

.drawer-list {
  flex: 1;
  overflow-y: auto;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.drawer-sec-item {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px;
  border-radius: 9px;
  border: none;
  background: transparent;
  color: #cbd5e1;
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
}

.drawer-sec-item.lvl-2 {
  padding-left: 20px;
}
.drawer-sec-item.lvl-3 {
  padding-left: 30px;
  font-size: 12px;
}

.drawer-sec-item:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #ffffff;
}

.drawer-sec-item.is-active {
  background: rgba(99, 102, 241, 0.3);
  color: #ffffff;
  font-weight: 600;
}

.drawer-sec-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.drawer-sec-item small {
  font-size: 11px;
  color: #94a3b8;
  white-space: nowrap;
}

/* 底部中央悬浮胶囊控制栏（支持自动半透明弱化） */
.immersive-capsule-bar {
  position: fixed;
  bottom: 24px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 2010;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 7px 12px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.88);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(148, 163, 184, 0.25);
  box-shadow: 0 14px 36px rgba(2, 6, 23, 0.28);
  color: #f8fafc;
  opacity: 0.45;
  transition: opacity 0.22s ease, transform 0.22s ease;
  max-width: calc(100vw - 28px);
  flex-wrap: wrap;
  justify-content: center;
}

.immersive-capsule-bar:hover,
.immersive-capsule-bar:focus-within {
  opacity: 1;
  transform: translateX(-50%) translateY(-2px);
}

.cap-group {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.cap-theme-btn,
.cap-icon-btn,
.cap-action-btn,
.cap-exit-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid transparent;
  background: transparent;
  color: #cbd5e1;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.14s ease;
}

.cap-theme-btn:hover,
.cap-icon-btn:hover,
.cap-action-btn:hover {
  background: rgba(255, 255, 255, 0.12);
  color: #ffffff;
}

.cap-theme-btn.is-active,
.cap-action-btn.is-active {
  background: rgba(99, 102, 241, 0.34);
  border-color: rgba(129, 140, 248, 0.55);
  color: #ffffff;
}

.swatch {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.5);
}

.swatch-warm {
  background: #f6f1e7;
}
.swatch-green {
  background: #e3edcd;
}

.cap-font-val {
  font-family: var(--font-mono);
  font-size: 11.5px;
  color: #e2e8f0;
  min-width: 34px;
  text-align: center;
}

.cap-divider {
  width: 1px;
  height: 18px;
  background: rgba(148, 163, 184, 0.28);
}

.cap-exit-btn {
  background: rgba(239, 68, 68, 0.18);
  color: #fca5a5;
}

.cap-exit-btn:hover {
  background: #ef4444;
  color: #ffffff;
}

.slide-drawer-enter-active,
.slide-drawer-leave-active {
  transition: transform 0.22s ease, opacity 0.22s ease;
}

.slide-drawer-enter-from,
.slide-drawer-leave-to {
  transform: translateX(-24px);
  opacity: 0;
}
</style>
