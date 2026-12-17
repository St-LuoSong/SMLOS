<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import katex from 'katex'
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  BookmarkPlus,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  Copy,
  Download,
  FileText,
  History,
  Loader2,
  Play,
  Plus,
  RefreshCw,
  RotateCcw,
  Save,
  Trash2,
  X,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import { extractApiError } from '@/services/http'
import {
  createKbExportTask,
  createUserDocTemplate,
  downloadExportedTaskFile,
  fetchNodeDocument,
  fetchNodeVersions,
  releaseNodeEditingHeartbeat,
  restoreNodeVersion,
  saveNodeDocument,
  sendNodeEditingHeartbeat,
  type ActiveEditorItem,
  type ExportTemplateKey,
  type NodeDocumentDetail,
  type NodeVersionItem,
} from '@/services/knowledge'
import { subscribeTaskStream } from '@/services/tasks'
import {
  buildBlankSlideDeckDoc,
  createEmptySlideCard,
  extractSlideDeckMarkdown,
  normalizeSlideDeckDoc,
  slideDeckToExportSlides,
  type SlideCardItem,
  type SlideDeckDocJson,
  type SlideDeckTheme,
  type SlideLayoutKind,
} from '@/utils/nativeDocConverters'

const props = defineProps<{
  kbId: string
  nodeId: string
  isDark: boolean
  canEdit: boolean
  compact?: boolean
}>()

const emit = defineEmits<{
  (e: 'saved', doc: NodeDocumentDetail): void
}>()

let heartbeatTimer: number | null = null
let unsubscribeExportStream: (() => void) | null = null

const loading = ref(false)
const saving = ref(false)
const exportingPptx = ref(false)
const exportProgressText = ref('')
const errorText = ref('')
const docTitle = ref('')
const docVersion = ref(1)
const indexedChunks = ref<number | null>(null)
const activeEditors = ref<ActiveEditorItem[]>([])
const accessLockedReadOnly = ref(false)
const lastSavedAt = ref('')

const deck = ref<SlideDeckDocJson>(buildBlankSlideDeckDoc())
const activeIndex = ref(0)

// 全屏演示模式
const presenting = ref(false)
const showPresenterNotes = ref(false)

// 版本历史与乐观锁冲突
const versionsVisible = ref(false)
const versionsLoading = ref(false)
const versions = ref<NodeVersionItem[]>([])
const restoringVersionId = ref<string | null>(null)
const conflictVisible = ref(false)
const conflictLatestVersion = ref(0)
const conflictEditorName = ref('')

const THEME_OPTIONS: Array<{ value: SlideDeckTheme; label: string; exportTemplate: ExportTemplateKey }> = [
  { value: 'academic_handout', label: '学术靛蓝', exportTemplate: 'academic_handout' },
  { value: 'modern_tech', label: '科技深蓝', exportTemplate: 'presentation_modern' },
  { value: 'fresh_study', label: '清新研学', exportTemplate: 'minimal_notes' },
  { value: 'minimal_dark', label: '极简暗夜', exportTemplate: 'presentation_modern' },
]

const LAYOUT_OPTIONS: Array<{ value: SlideLayoutKind; label: string }> = [
  { value: 'cover', label: '封面页' },
  { value: 'bullets', label: '要点列表' },
  { value: 'two_column', label: '双栏对比' },
  { value: 'formula', label: '公式精讲' },
  { value: 'summary', label: '总结 Q&A' },
]

const effectiveEditable = computed(() => props.canEdit && !accessLockedReadOnly.value)
const otherEditors = computed(() => activeEditors.value.filter((e) => !e.self))
const activeSlide = computed<SlideCardItem | null>(
  () => deck.value.slides[activeIndex.value] || deck.value.slides[0] || null,
)

function renderFormulaHtml(latex: string): string {
  const cleaned = (latex || '').trim()
  if (!cleaned) return ''
  try {
    return katex.renderToString(cleaned, {
      displayMode: true,
      throwOnError: false,
      strict: false,
    })
  } catch {
    return cleaned
  }
}

function layoutBadgeLabel(layout: SlideLayoutKind): string {
  return LAYOUT_OPTIONS.find((l) => l.value === layout)?.label || '要点'
}

function stopHeartbeat() {
  if (heartbeatTimer !== null) {
    window.clearInterval(heartbeatTimer)
    heartbeatTimer = null
  }
}

async function startHeartbeat() {
  stopHeartbeat()
  if (!effectiveEditable.value) return
  const beat = async () => {
    if (!effectiveEditable.value) return
    try {
      activeEditors.value = await sendNodeEditingHeartbeat(props.kbId, props.nodeId)
    } catch (err: any) {
      if (err?.response?.status === 403) {
        accessLockedReadOnly.value = true
        stopHeartbeat()
      }
    }
  }
  await beat()
  heartbeatTimer = window.setInterval(() => {
    void beat()
  }, 25000)
}

async function loadDocument() {
  loading.value = true
  errorText.value = ''
  accessLockedReadOnly.value = false
  try {
    const detail = await fetchNodeDocument(props.kbId, props.nodeId)
    docTitle.value = detail.title
    docVersion.value = detail.version
    lastSavedAt.value = detail.updatedAt ? detail.updatedAt.replace('T', ' ').slice(0, 19) : ''
    deck.value = normalizeSlideDeckDoc(detail.contentJson, detail.title)
    activeIndex.value = 0
    void startHeartbeat()
  } catch (err) {
    errorText.value = extractApiError(err, '加载演示文稿失败')
  } finally {
    loading.value = false
  }
}

function addSlide(layout: SlideLayoutKind = 'bullets') {
  if (!effectiveEditable.value) return
  const card = createEmptySlideCard(layout, deck.value.slides.length + 1)
  const insertAt = Math.min(deck.value.slides.length, activeIndex.value + 1)
  deck.value.slides.splice(insertAt, 0, card)
  activeIndex.value = insertAt
}

function duplicateSlide(index: number) {
  if (!effectiveEditable.value) return
  const src = deck.value.slides[index]
  if (!src) return
  const clone: SlideCardItem = {
    ...JSON.parse(JSON.stringify(src)),
    id: `slide-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    title: `${src.title}（副本）`,
  }
  deck.value.slides.splice(index + 1, 0, clone)
  activeIndex.value = index + 1
}

function moveSlide(index: number, delta: -1 | 1) {
  if (!effectiveEditable.value) return
  const target = index + delta
  if (target < 0 || target >= deck.value.slides.length) return
  const [item] = deck.value.slides.splice(index, 1)
  deck.value.slides.splice(target, 0, item)
  activeIndex.value = target
}

function removeSlide(index: number) {
  if (!effectiveEditable.value) return
  if (deck.value.slides.length <= 1) {
    ElMessage.info('演示文稿至少保留 1 页幻灯片')
    return
  }
  deck.value.slides.splice(index, 1)
  activeIndex.value = Math.max(0, Math.min(activeIndex.value, deck.value.slides.length - 1))
}

function onBulletTextareaInput(field: 'bullets' | 'leftBullets' | 'rightBullets', value: string) {
  if (!activeSlide.value) return
  activeSlide.value[field] = value.split(/\r?\n/)
}

async function handleSave(forceOverwrite = false, silent = false): Promise<boolean> {
  if (!effectiveEditable.value || saving.value) return false
  saving.value = true
  try {
    const snapshot: SlideDeckDocJson = JSON.parse(JSON.stringify(deck.value))
    const markdown = extractSlideDeckMarkdown(snapshot, docTitle.value)
    const saved = await saveNodeDocument(props.kbId, props.nodeId, {
      title: docTitle.value,
      contentJson: snapshot as unknown as Record<string, unknown>,
      contentMarkdown: markdown,
      expectedVersion: forceOverwrite ? undefined : docVersion.value,
      changeSummary: forceOverwrite ? '演示文稿冲突后强制覆盖保存' : '卡片式演示文稿编辑保存',
      forceOverwrite,
    })
    docVersion.value = saved.version
    indexedChunks.value = saved.indexedChunks
    lastSavedAt.value = saved.updatedAt ? saved.updatedAt.replace('T', ' ').slice(0, 19) : '刚刚'
    conflictVisible.value = false
    if (!silent) {
      ElMessage.success(
        saved.indexedChunks != null
          ? `已保存演示文稿 v${saved.version}，并同步 ${saved.indexedChunks} 条向量切片至 RAG`
          : `已保存演示文稿 v${saved.version}`,
      )
    }
    emit('saved', saved)
    return true
  } catch (err: any) {
    if (err?.response?.status === 409) {
      const payload = err.response?.data?.data || {}
      conflictLatestVersion.value = Number(payload.latestVersion || docVersion.value + 1)
      conflictEditorName.value = String(payload.lastModifiedByName || '协作成员')
      conflictVisible.value = true
    } else if (err?.response?.status === 403) {
      accessLockedReadOnly.value = true
      ElMessage.error('当前账号权限已变更为只读，无法保存修改')
    } else {
      ElMessage.error(extractApiError(err, '保存演示文稿失败'))
    }
    return false
  } finally {
    saving.value = false
  }
}

async function handleExportRealPptx() {
  if (exportingPptx.value) return
  exportingPptx.value = true
  exportProgressText.value = '提交 .pptx 排版任务...'
  try {
    if (effectiveEditable.value) {
      await handleSave(false, true)
    }
    const themeMeta = THEME_OPTIONS.find((t) => t.value === deck.value.theme) || THEME_OPTIONS[0]
    const task = await createKbExportTask(props.kbId, {
      title: docTitle.value || '课程演示文稿',
      format: 'PPTX',
      nodeIds: [props.nodeId],
      options: {
        template: themeMeta.exportTemplate,
        paperSize: 'A4',
        orientation: 'LANDSCAPE',
        marginPreset: 'NORMAL',
        fontFamily: 'default',
        fontSizePt: 11,
        includeToc: deck.value.slides.length >= 3,
        includeHeaderFooter: true,
        includePageNumbers: true,
        includeSourceAnchors: false,
      },
      customSlides: slideDeckToExportSlides(deck.value),
    })

    ElMessage.info('已派发后端 python-pptx 渲染任务，完成后将自动下载 .pptx 文件')
    exportProgressText.value = '渲染 .pptx 中...'

    unsubscribeExportStream?.()
    let settled = false
    const timeoutId = window.setTimeout(() => {
      if (!settled) {
        settled = true
        unsubscribeExportStream?.()
        unsubscribeExportStream = null
        exportingPptx.value = false
        exportProgressText.value = ''
        ElMessage.info('导出任务仍在后台生成，请前往「处理任务」列表下载产物')
      }
    }, 35000)

    unsubscribeExportStream = subscribeTaskStream((evt) => {
      if (evt.taskUuid !== task.taskUuid || settled) return
      if (evt.stageLabel) exportProgressText.value = evt.stageLabel
      if (evt.status === 'COMPLETED') {
        settled = true
        window.clearTimeout(timeoutId)
        unsubscribeExportStream?.()
        unsubscribeExportStream = null
        void downloadExportedTaskFile(task.taskUuid, `${docTitle.value || 'slides'}.pptx`)
          .then(() => ElMessage.success('真 .pptx 演示文稿导出并下载成功'))
          .catch((e) => ElMessage.error(extractApiError(e, '下载导出 .pptx 失败')))
          .finally(() => {
            exportingPptx.value = false
            exportProgressText.value = ''
          })
      } else if (evt.status === 'FAILED' || evt.status === 'CANCELLED') {
        settled = true
        window.clearTimeout(timeoutId)
        unsubscribeExportStream?.()
        unsubscribeExportStream = null
        exportingPptx.value = false
        exportProgressText.value = ''
        ElMessage.error(evt.errorMessage || '后端 .pptx 渲染失败，请在任务中心查看日志')
      }
    })
  } catch (err) {
    exportingPptx.value = false
    exportProgressText.value = ''
    ElMessage.error(extractApiError(err, '发起 .pptx 导出任务失败'))
  }
}

function exportMarkdownScript() {
  const md = extractSlideDeckMarkdown(deck.value, docTitle.value || '演示文稿')
  const blob = new Blob([md], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${docTitle.value || 'slides'}.md`
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1500)
}

async function handleSaveAsTemplate() {
  try {
    const promptRes = await ElMessageBox.prompt(
      '将当前卡片式演示文稿保存为个人模板，后续可在新建文档中心一键复用。',
      '另存为个人演示文稿模板',
      {
        confirmButtonText: '保存模板',
        cancelButtonText: '取消',
        inputValue: `${docTitle.value || '演示文稿'} · 模板`,
      },
    )
    const name = (promptRes.value || '').trim()
    if (!name) return
    const snapshot: SlideDeckDocJson = JSON.parse(JSON.stringify(deck.value))
    await createUserDocTemplate({
      docFormat: 'SLIDE_DECK',
      category: '我的模板',
      name,
      description: `由《${docTitle.value}》另存的个人演示文稿模板`,
      contentJson: snapshot as unknown as Record<string, unknown>,
      contentMarkdown: extractSlideDeckMarkdown(snapshot, name),
    })
    ElMessage.success(`已保存个人模板「${name}」`)
  } catch (err) {
    if (err === 'cancel' || err === 'close') return
    ElMessage.error(extractApiError(err, '保存个人模板失败'))
  }
}

async function openVersionHistory() {
  versionsVisible.value = true
  versionsLoading.value = true
  try {
    versions.value = await fetchNodeVersions(props.kbId, props.nodeId)
  } catch (err) {
    ElMessage.error(extractApiError(err, '加载历史版本失败'))
  } finally {
    versionsLoading.value = false
  }
}

async function handleRestoreVersion(ver: NodeVersionItem) {
  try {
    await ElMessageBox.confirm(`确认将演示文稿回滚到版本 v${ver.versionNo} 吗？`, '回滚确认', {
      type: 'warning',
      confirmButtonText: '确认回滚',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  restoringVersionId.value = ver.id
  try {
    const restored = await restoreNodeVersion(props.kbId, props.nodeId, ver.id)
    docVersion.value = restored.version
    versionsVisible.value = false
    deck.value = normalizeSlideDeckDoc(restored.contentJson, restored.title)
    activeIndex.value = 0
    ElMessage.success(`已回滚至 v${ver.versionNo}（生成新版本 v${restored.version}）`)
    emit('saved', restored)
  } catch (err) {
    ElMessage.error(extractApiError(err, '版本回滚失败'))
  } finally {
    restoringVersionId.value = null
  }
}

function stepPresent(delta: -1 | 1) {
  const next = activeIndex.value + delta
  if (next >= 0 && next < deck.value.slides.length) {
    activeIndex.value = next
  }
}

function handleKeydown(evt: KeyboardEvent) {
  if (presenting.value) {
    if (evt.key === 'Escape') {
      presenting.value = false
    } else if (evt.key === 'ArrowRight' || evt.key === ' ' || evt.key === 'PageDown') {
      evt.preventDefault()
      stepPresent(1)
    } else if (evt.key === 'ArrowLeft' || evt.key === 'PageUp') {
      evt.preventDefault()
      stepPresent(-1)
    }
    return
  }
  if ((evt.ctrlKey || evt.metaKey) && evt.key.toLowerCase() === 's') {
    evt.preventDefault()
    void handleSave(false)
  }
}

watch(
  () => [props.kbId, props.nodeId] as const,
  ([, nextNodeId], prev) => {
    const prevNodeId = prev?.[1]
    if (prevNodeId && prevNodeId !== nextNodeId) {
      void releaseNodeEditingHeartbeat(props.kbId, prevNodeId).catch(() => {})
    }
    void loadDocument()
  },
  { immediate: true },
)

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  stopHeartbeat()
  unsubscribeExportStream?.()
  void releaseNodeEditingHeartbeat(props.kbId, props.nodeId).catch(() => {})
})
</script>

<template>
  <div class="sd-editor-shell" :class="{ 'is-dark': isDark, 'is-compact': compact }">
    <header class="sd-toolbar">
      <div class="sd-tb-left">
        <span class="sd-badge">
          <DocTypeIcon doc-format="SLIDE_DECK" :size="15" />
          <span>卡片演示文稿</span>
        </span>
        <span class="sd-ver">v{{ docVersion }}</span>
        <span v-if="!effectiveEditable" class="sd-ro-tag">只读</span>
        <span v-if="otherEditors.length > 0" class="sd-collab-tag">
          {{ otherEditors.map((e) => e.displayName).join('、') }} 正在编辑
        </span>
        <el-select v-model="deck.theme" size="small" class="sd-theme-select" :disabled="!effectiveEditable">
          <el-option v-for="t in THEME_OPTIONS" :key="t.value" :label="t.label" :value="t.value" />
        </el-select>
      </div>

      <div class="sd-tb-right">
        <button type="button" class="sd-btn is-present" @click="presenting = true">
          <Play :size="13" />
          <span>全屏演示</span>
        </button>
        <button
          type="button"
          class="sd-btn"
          :disabled="exportingPptx"
          title="调用后端 python-pptx 生成标准 16:9 .pptx 文件"
          @click="handleExportRealPptx"
        >
          <Loader2 v-if="exportingPptx" :size="13" class="sd-spin" />
          <Download v-else :size="13" />
          <span>{{ exportingPptx ? exportProgressText || '导出中...' : '导出 .pptx' }}</span>
        </button>
        <button type="button" class="sd-btn" title="导出 Markdown 演讲稿" @click="exportMarkdownScript">
          <FileText :size="13" />
          <span>讲稿 MD</span>
        </button>
        <button type="button" class="sd-btn" title="版本历史" @click="openVersionHistory">
          <History :size="13" />
        </button>
        <button v-if="effectiveEditable" type="button" class="sd-btn" title="另存为个人模板" @click="handleSaveAsTemplate">
          <BookmarkPlus :size="13" />
        </button>
        <button
          v-if="effectiveEditable"
          type="button"
          class="sd-btn is-primary"
          :disabled="saving"
          @click="handleSave(false)"
        >
          <Loader2 v-if="saving" :size="13" class="sd-spin" />
          <Save v-else :size="13" />
          <span>{{ saving ? '保存中...' : '保存并同步' }}</span>
        </button>
      </div>
    </header>

    <div v-if="loading" class="sd-state">
      <Loader2 :size="24" class="sd-spin" />
      <span>正在加载演示文稿...</span>
    </div>
    <div v-else-if="errorText" class="sd-state is-err">
      <AlertTriangle :size="24" />
      <span>{{ errorText }}</span>
      <button type="button" class="sd-btn" @click="loadDocument">
        <RefreshCw :size="13" />
        <span>重新加载</span>
      </button>
    </div>

    <div v-else class="sd-body">
      <!-- 左侧幻灯片卡片轨 -->
      <aside class="sd-rail smlos-thin-scroll">
        <div
          v-for="(slide, idx) in deck.slides"
          :key="slide.id"
          class="sd-thumb-card"
          :class="{ 'is-active': idx === activeIndex }"
          @click="activeIndex = idx"
        >
          <div class="sd-thumb-top">
            <span class="sd-thumb-no">{{ String(idx + 1).padStart(2, '0') }}</span>
            <span class="sd-thumb-layout">{{ layoutBadgeLabel(slide.layout) }}</span>
          </div>
          <div class="sd-thumb-title">{{ slide.title || '未命名幻灯片' }}</div>
          <div v-if="effectiveEditable" class="sd-thumb-ops" @click.stop>
            <button type="button" :disabled="idx === 0" title="上移" @click="moveSlide(idx, -1)">
              <ArrowUp :size="11" />
            </button>
            <button type="button" :disabled="idx === deck.slides.length - 1" title="下移" @click="moveSlide(idx, 1)">
              <ArrowDown :size="11" />
            </button>
            <button type="button" title="复制页" @click="duplicateSlide(idx)">
              <Copy :size="11" />
            </button>
            <button type="button" title="删除页" @click="removeSlide(idx)">
              <Trash2 :size="11" />
            </button>
          </div>
        </div>

        <button v-if="effectiveEditable" type="button" class="sd-add-slide-btn" @click="addSlide('bullets')">
          <Plus :size="14" />
          <span>新增卡片页</span>
        </button>
      </aside>

      <!-- 中央 16:9 实时预览舞台 + 结构化编辑区 -->
      <div v-if="activeSlide" class="sd-main smlos-thin-scroll">
        <div class="sd-preview-stage">
          <div class="sd-slide-canvas" :class="[`theme-${deck.theme}`, `layout-${activeSlide.layout}`]">
            <div class="sd-canvas-strip" />
            <div class="sd-canvas-inner">
              <div class="sd-canvas-head">
                <h2>{{ activeSlide.title || '未命名幻灯片' }}</h2>
                <p v-if="activeSlide.subtitle">{{ activeSlide.subtitle }}</p>
              </div>

              <div v-if="activeSlide.layout === 'two_column'" class="sd-two-col-grid">
                <div class="sd-col-box">
                  <h4>{{ activeSlide.leftTitle || '左侧对比' }}</h4>
                  <ul>
                    <li v-for="(item, i) in activeSlide.leftBullets.filter(Boolean)" :key="i">{{ item }}</li>
                  </ul>
                </div>
                <div class="sd-col-box is-accent">
                  <h4>{{ activeSlide.rightTitle || '右侧对比' }}</h4>
                  <ul>
                    <li v-for="(item, i) in activeSlide.rightBullets.filter(Boolean)" :key="i">{{ item }}</li>
                  </ul>
                </div>
              </div>

              <ul v-else-if="activeSlide.bullets.filter(Boolean).length > 0" class="sd-bullets-list">
                <li v-for="(b, i) in activeSlide.bullets.filter(Boolean)" :key="i">{{ b }}</li>
              </ul>

              <div
                v-if="activeSlide.formula.trim()"
                class="sd-formula-box"
                v-html="renderFormulaHtml(activeSlide.formula)"
              />
            </div>
            <div class="sd-canvas-foot">
              <span>SMLOS 智学助手 · {{ docTitle }}</span>
              <span>{{ activeIndex + 1 }} / {{ deck.slides.length }}</span>
            </div>
          </div>
        </div>

        <!-- 结构化属性编辑器 -->
        <section v-if="effectiveEditable" class="sd-form-panel">
          <div class="sd-form-row">
            <label class="sd-field is-grow">
              <span>本页标题</span>
              <el-input v-model="activeSlide.title" size="small" maxlength="100" />
            </label>
            <label class="sd-field is-layout">
              <span>卡片版式</span>
              <el-select v-model="activeSlide.layout" size="small" style="width: 100%">
                <el-option v-for="opt in LAYOUT_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
              </el-select>
            </label>
          </div>

          <label class="sd-field">
            <span>副标题 / 核心结论</span>
            <el-input v-model="activeSlide.subtitle" size="small" maxlength="160" />
          </label>

          <div v-if="activeSlide.layout === 'two_column'" class="sd-two-col-inputs">
            <div class="sd-col-input-card">
              <label class="sd-field">
                <span>左栏标题</span>
                <el-input v-model="activeSlide.leftTitle" size="small" />
              </label>
              <label class="sd-field">
                <span>左栏要点（每行一条）</span>
                <el-input
                  :model-value="activeSlide.leftBullets.join('\n')"
                  type="textarea"
                  :rows="4"
                  size="small"
                  @update:model-value="onBulletTextareaInput('leftBullets', $event)"
                />
              </label>
            </div>
            <div class="sd-col-input-card">
              <label class="sd-field">
                <span>右栏标题</span>
                <el-input v-model="activeSlide.rightTitle" size="small" />
              </label>
              <label class="sd-field">
                <span>右栏要点（每行一条）</span>
                <el-input
                  :model-value="activeSlide.rightBullets.join('\n')"
                  type="textarea"
                  :rows="4"
                  size="small"
                  @update:model-value="onBulletTextareaInput('rightBullets', $event)"
                />
              </label>
            </div>
          </div>

          <label v-else class="sd-field">
            <span>要点列表（每行一条）</span>
            <el-input
              :model-value="activeSlide.bullets.join('\n')"
              type="textarea"
              :rows="4"
              size="small"
              placeholder="每行输入一条演示要点..."
              @update:model-value="onBulletTextareaInput('bullets', $event)"
            />
          </label>

          <div class="sd-form-row">
            <label class="sd-field is-grow">
              <span>数学公式（可选 LaTeX，导出 .pptx 时自动保留在卡片与备注中）</span>
              <el-input v-model="activeSlide.formula" size="small" placeholder="例如：\frac{1}{n}\sum_{i=1}^n x_i" />
            </label>
            <label class="sd-field is-grow">
              <span>演讲者备注（Speaker Notes）</span>
              <el-input v-model="activeSlide.speakerNotes" size="small" placeholder="仅演讲者可见，同步写入 PPTX 备注栏..." />
            </label>
          </div>
        </section>
      </div>
    </div>

    <footer class="sd-footer">
      <span>共 {{ deck.slides.length }} 页 16:9 卡片 · 支持全屏键盘翻页（← / → / Space）与一键导出真 .pptx</span>
      <span class="sd-foot-status">
        <CheckCircle2 :size="12" class="is-ok" />
        <span>{{ lastSavedAt ? `最近保存 ${lastSavedAt}` : '就绪' }}</span>
        <span v-if="indexedChunks != null">· {{ indexedChunks }} 向量切片</span>
      </span>
    </footer>

    <!-- 全屏演示模式浮层 -->
    <Teleport to="body">
      <div v-if="presenting && activeSlide" class="sd-present-overlay">
        <div class="sd-present-stage">
          <div class="sd-slide-canvas is-present-canvas" :class="[`theme-${deck.theme}`, `layout-${activeSlide.layout}`]">
            <div class="sd-canvas-strip" />
            <div class="sd-canvas-inner">
              <div class="sd-canvas-head">
                <h2>{{ activeSlide.title }}</h2>
                <p v-if="activeSlide.subtitle">{{ activeSlide.subtitle }}</p>
              </div>
              <div v-if="activeSlide.layout === 'two_column'" class="sd-two-col-grid">
                <div class="sd-col-box">
                  <h4>{{ activeSlide.leftTitle || '左侧对比' }}</h4>
                  <ul>
                    <li v-for="(item, i) in activeSlide.leftBullets.filter(Boolean)" :key="i">{{ item }}</li>
                  </ul>
                </div>
                <div class="sd-col-box is-accent">
                  <h4>{{ activeSlide.rightTitle || '右侧对比' }}</h4>
                  <ul>
                    <li v-for="(item, i) in activeSlide.rightBullets.filter(Boolean)" :key="i">{{ item }}</li>
                  </ul>
                </div>
              </div>
              <ul v-else-if="activeSlide.bullets.filter(Boolean).length > 0" class="sd-bullets-list">
                <li v-for="(b, i) in activeSlide.bullets.filter(Boolean)" :key="i">{{ b }}</li>
              </ul>
              <div
                v-if="activeSlide.formula.trim()"
                class="sd-formula-box"
                v-html="renderFormulaHtml(activeSlide.formula)"
              />
            </div>
            <div class="sd-canvas-foot">
              <span>{{ docTitle }}</span>
              <span>{{ activeIndex + 1 }} / {{ deck.slides.length }}</span>
            </div>
          </div>

          <div v-if="showPresenterNotes && activeSlide.speakerNotes" class="sd-present-notes">
            <strong>演讲备注：</strong>{{ activeSlide.speakerNotes }}
          </div>
        </div>

        <div class="sd-present-controls">
          <button type="button" :disabled="activeIndex <= 0" @click="stepPresent(-1)">
            <ChevronLeft :size="16" />
            <span>上一页</span>
          </button>
          <span class="sd-present-counter">{{ activeIndex + 1 }} / {{ deck.slides.length }}</span>
          <button type="button" :disabled="activeIndex >= deck.slides.length - 1" @click="stepPresent(1)">
            <span>下一页</span>
            <ChevronRight :size="16" />
          </button>
          <button type="button" @click="showPresenterNotes = !showPresenterNotes">
            <span>{{ showPresenterNotes ? '隐藏备注' : '显示备注' }}</span>
          </button>
          <button type="button" class="is-exit" @click="presenting = false">
            <X :size="15" />
            <span>退出 (Esc)</span>
          </button>
        </div>
      </div>
    </Teleport>

    <el-dialog v-model="conflictVisible" title="检测到协同编辑版本冲突（409）" width="460px">
      <p class="sd-dialog-hint">
        协作成员 <strong>{{ conflictEditorName }}</strong> 已保存了更新版本（v{{ conflictLatestVersion }}）。
      </p>
      <template #footer>
        <el-button @click="conflictVisible = false">取消</el-button>
        <el-button @click="conflictVisible = false; loadDocument()">加载最新版本</el-button>
        <el-button type="warning" @click="handleSave(true)">强制覆盖保存</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="versionsVisible" title="演示文稿版本历史" size="380px" destroy-on-close>
      <div v-loading="versionsLoading" class="sd-ver-list">
        <div v-if="versions.length === 0" class="sd-ver-empty">暂无历史版本快照</div>
        <div v-for="ver in versions" :key="ver.id" class="sd-ver-card">
          <div class="sd-ver-head">
            <strong>v{{ ver.versionNo }}</strong>
            <span>{{ ver.createdAt.replace('T', ' ').slice(0, 19) }}</span>
          </div>
          <p class="sd-ver-note">{{ ver.changeSummary || '常规保存' }} · {{ ver.editorDisplayName }}</p>
          <el-button
            v-if="effectiveEditable"
            size="small"
            plain
            :loading="restoringVersionId === ver.id"
            @click="handleRestoreVersion(ver)"
          >
            <RotateCcw :size="12" style="margin-right: 4px" />
            回滚到此版本
          </el-button>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.sd-editor-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 540px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  overflow: hidden;
}

.sd-editor-shell.is-dark {
  background: #0f172a;
  border-color: rgba(148, 163, 184, 0.2);
}

.sd-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 12px;
  border-bottom: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.sd-editor-shell.is-dark .sd-toolbar {
  background: #111827;
  border-bottom-color: rgba(148, 163, 184, 0.16);
}

.sd-tb-left,
.sd-tb-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.sd-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 700;
  color: #ea580c;
  background: rgba(234, 88, 12, 0.14);
}

.sd-editor-shell.is-dark .sd-badge {
  color: #fdba74;
  background: rgba(249, 115, 22, 0.22);
}

.sd-ver {
  font-size: 11.5px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
}

.sd-ro-tag {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(245, 158, 11, 0.16);
  color: #d97706;
}

.sd-collab-tag {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(14, 165, 233, 0.16);
  color: #0284c7;
}

.sd-theme-select {
  width: 108px;
}

.sd-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 9px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.sd-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.sd-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.sd-btn.is-present {
  background: rgba(234, 88, 12, 0.12);
  border-color: rgba(234, 88, 12, 0.35);
  color: #ea580c;
  font-weight: 600;
}

.sd-editor-shell.is-dark .sd-btn.is-present {
  color: #fdba74;
}

.sd-btn.is-primary {
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  border-color: transparent;
  color: #ffffff;
  font-weight: 600;
}

.sd-btn.is-primary:hover:not(:disabled) {
  color: #ffffff;
  filter: brightness(1.06);
}

.sd-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--color-text-secondary);
}

.sd-state.is-err {
  color: #ef4444;
}

.sd-body {
  flex: 1;
  min-height: 0;
  display: flex;
  overflow: hidden;
}

.sd-rail {
  width: 196px;
  flex-shrink: 0;
  padding: 10px;
  border-right: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sd-editor-shell.is-dark .sd-rail {
  background: #111827;
  border-right-color: rgba(148, 163, 184, 0.16);
}

.sd-thumb-card {
  padding: 9px 10px;
  border-radius: 10px;
  border: 1.5px solid var(--color-border);
  background: var(--color-surface);
  cursor: pointer;
  transition: all 0.14s ease;
}

.sd-thumb-card.is-active {
  border-color: #6366f1;
  box-shadow: 0 4px 12px rgba(99, 102, 241, 0.18);
}

.sd-thumb-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.sd-thumb-no {
  font-size: 11px;
  font-weight: 700;
  font-family: var(--font-mono);
  color: #6366f1;
}

.sd-thumb-layout {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(99, 102, 241, 0.12);
  color: var(--color-text-secondary);
}

.sd-thumb-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sd-thumb-ops {
  margin-top: 6px;
  display: flex;
  justify-content: flex-end;
  gap: 4px;
}

.sd-thumb-ops button {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  padding: 2px 4px;
  border-radius: 5px;
  cursor: pointer;
}

.sd-thumb-ops button:hover:not(:disabled) {
  background: rgba(99, 102, 241, 0.14);
  color: #6366f1;
}

.sd-thumb-ops button:disabled {
  opacity: 0.3;
  cursor: not-allowed;
}

.sd-add-slide-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 8px;
  border-radius: 10px;
  border: 1.5px dashed rgba(99, 102, 241, 0.45);
  background: rgba(99, 102, 241, 0.06);
  color: #4f46e5;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.sd-editor-shell.is-dark .sd-add-slide-btn {
  color: #a5b4fc;
}

.sd-main {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  padding: 14px 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sd-preview-stage {
  display: flex;
  justify-content: center;
}

.sd-slide-canvas {
  width: 100%;
  max-width: 780px;
  aspect-ratio: 16 / 9;
  border-radius: 14px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.16);
  border: 1px solid rgba(148, 163, 184, 0.25);
  position: relative;
}

.sd-slide-canvas.theme-academic_handout {
  background: #ffffff;
  color: #0f172a;
}
.sd-slide-canvas.theme-academic_handout .sd-canvas-strip {
  background: linear-gradient(90deg, #1d4ed8, #4f46e5);
}
.sd-slide-canvas.theme-academic_handout.layout-cover {
  background: linear-gradient(135deg, #1e3a8a 0%, #3730a3 100%);
  color: #ffffff;
}

.sd-slide-canvas.theme-modern_tech {
  background: #f8fafc;
  color: #0f172a;
}
.sd-slide-canvas.theme-modern_tech .sd-canvas-strip {
  background: linear-gradient(90deg, #0284c7, #7c3aed);
}
.sd-slide-canvas.theme-modern_tech.layout-cover {
  background: linear-gradient(135deg, #0f172a 0%, #1e1b4b 100%);
  color: #ffffff;
}

.sd-slide-canvas.theme-fresh_study {
  background: #fcfdf9;
  color: #1e293b;
}
.sd-slide-canvas.theme-fresh_study .sd-canvas-strip {
  background: linear-gradient(90deg, #059669, #0ea5e9);
}
.sd-slide-canvas.theme-fresh_study.layout-cover {
  background: linear-gradient(135deg, #065f46 0%, #0f766e 100%);
  color: #ffffff;
}

.sd-slide-canvas.theme-minimal_dark {
  background: #111827;
  color: #f8fafc;
}
.sd-slide-canvas.theme-minimal_dark .sd-canvas-strip {
  background: linear-gradient(90deg, #6366f1, #ec4899);
}

.sd-canvas-strip {
  height: 7px;
  flex-shrink: 0;
}

.sd-canvas-inner {
  flex: 1;
  padding: 24px 30px 14px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 14px;
  overflow: hidden;
}

.sd-canvas-head h2 {
  margin: 0;
  font-size: 22px;
  font-weight: 800;
  line-height: 1.3;
}

.sd-slide-canvas.layout-cover .sd-canvas-head h2 {
  font-size: 28px;
}

.sd-canvas-head p {
  margin: 6px 0 0;
  font-size: 13px;
  opacity: 0.78;
}

.sd-bullets-list {
  margin: 0;
  padding-left: 20px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 14px;
  line-height: 1.55;
}

.sd-two-col-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}

.sd-col-box {
  padding: 12px 14px;
  border-radius: 10px;
  background: rgba(148, 163, 184, 0.12);
  border: 1px solid rgba(148, 163, 184, 0.24);
}

.sd-col-box.is-accent {
  background: rgba(99, 102, 241, 0.12);
  border-color: rgba(99, 102, 241, 0.35);
}

.sd-col-box h4 {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 700;
}

.sd-col-box ul {
  margin: 0;
  padding-left: 16px;
  font-size: 12.5px;
  line-height: 1.5;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.sd-formula-box {
  padding: 10px 14px;
  border-radius: 10px;
  background: rgba(99, 102, 241, 0.1);
  border: 1px solid rgba(99, 102, 241, 0.28);
  text-align: center;
  overflow-x: auto;
}

.sd-canvas-foot {
  padding: 8px 24px;
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  opacity: 0.6;
}

.sd-form-panel {
  max-width: 780px;
  width: 100%;
  margin: 0 auto;
  padding: 14px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sd-editor-shell.is-dark .sd-form-panel {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.18);
}

.sd-form-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}

.sd-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.sd-field.is-grow {
  flex: 1;
  min-width: 220px;
}

.sd-field.is-layout {
  width: 150px;
}

.sd-two-col-inputs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.sd-col-input-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sd-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 6px 12px;
  border-top: 1px solid var(--color-border);
  font-size: 11.5px;
  color: var(--color-text-muted);
  background: var(--color-surface-soft);
}

.sd-editor-shell.is-dark .sd-footer {
  background: #111827;
  border-top-color: rgba(148, 163, 184, 0.16);
}

.sd-foot-status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.is-ok {
  color: #10b981;
}

.sd-spin {
  animation: sdSpin 1s linear infinite;
}

@keyframes sdSpin {
  to {
    transform: rotate(360deg);
  }
}

/* 全屏演示浮层 */
.sd-present-overlay {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: #020617;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 24px 28px 80px;
}

.sd-present-stage {
  width: 100%;
  max-width: 1160px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  align-items: center;
}

.sd-slide-canvas.is-present-canvas {
  max-width: 1120px;
}

.sd-present-notes {
  width: 100%;
  max-width: 1120px;
  padding: 10px 16px;
  border-radius: 10px;
  background: rgba(30, 41, 59, 0.9);
  color: #e2e8f0;
  font-size: 13.5px;
  line-height: 1.5;
}

.sd-present-controls {
  position: fixed;
  bottom: 20px;
  left: 50%;
  transform: translateX(-50%);
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 8px 14px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.92);
  border: 1px solid rgba(148, 163, 184, 0.28);
  color: #f8fafc;
}

.sd-present-controls button {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 12px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.25);
  background: rgba(255, 255, 255, 0.08);
  color: #f8fafc;
  font-size: 12.5px;
  cursor: pointer;
}

.sd-present-controls button:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.sd-present-controls button.is-exit {
  background: rgba(239, 68, 68, 0.25);
  border-color: rgba(239, 68, 68, 0.45);
}

.sd-present-counter {
  font-size: 12.5px;
  font-family: var(--font-mono);
  min-width: 52px;
  text-align: center;
}

.sd-dialog-hint {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.sd-ver-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sd-ver-empty {
  text-align: center;
  color: var(--color-text-muted);
  padding: 36px 12px;
}

.sd-ver-card {
  padding: 12px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.sd-ver-head {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  margin-bottom: 4px;
}

.sd-ver-note {
  margin: 0 0 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
</style>
