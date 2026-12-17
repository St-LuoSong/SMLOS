<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  BookmarkPlus,
  CheckCircle2,
  Download,
  FileText,
  History,
  Loader2,
  Maximize2,
  Plus,
  Redo2,
  RefreshCw,
  RotateCcw,
  Save,
  Sparkles,
  Trash2,
  Undo2,
  ZoomIn,
  ZoomOut,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import { extractApiError } from '@/services/http'
import {
  createUserDocTemplate,
  fetchNodeDocument,
  fetchNodeVersions,
  releaseNodeEditingHeartbeat,
  restoreNodeVersion,
  saveNodeDocument,
  sendNodeEditingHeartbeat,
  type ActiveEditorItem,
  type NodeDocumentDetail,
  type NodeVersionItem,
} from '@/services/knowledge'
import {
  buildBlankMindmapDoc,
  extractMindmapMarkdown,
  markdownToMindmapRoot,
  normalizeMindmapDoc,
  type MindmapDocJson,
  type MindmapLayoutType,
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

const canvasRef = ref<HTMLDivElement | null>(null)

// 严守 ADR-016：图形引擎实例采用普通非响应式变量托管，卸载前必须 destroy() 防泄漏
let mindMapInstance: any = null
let heartbeatTimer: number | null = null
let resizeObserver: ResizeObserver | null = null
let mountToken = 0

const loading = ref(false)
const saving = ref(false)
const errorText = ref('')
const docTitle = ref('')
const docVersion = ref(1)
const vectorSyncStatus = ref('READY')
const indexedChunks = ref<number | null>(null)
const activeEditors = ref<ActiveEditorItem[]>([])
const accessLockedReadOnly = ref(false)
const lastSavedAt = ref('')
const layout = ref<MindmapLayoutType>('logicalStructure')
const hasActiveNode = ref(false)
const canUndo = ref(false)
const canRedo = ref(false)
const latestDocSnapshot = ref<MindmapDocJson>(buildBlankMindmapDoc())

// Markdown 导入为脑图弹窗
const importMdVisible = ref(false)
const importMdText = ref('')

// 版本历史抽屉
const versionsVisible = ref(false)
const versionsLoading = ref(false)
const versions = ref<NodeVersionItem[]>([])
const restoringVersionId = ref<string | null>(null)

// 乐观锁冲突弹窗
const conflictVisible = ref(false)
const conflictLatestVersion = ref(0)
const conflictEditorName = ref('')

const LAYOUT_OPTIONS: Array<{ value: MindmapLayoutType; label: string }> = [
  { value: 'logicalStructure', label: '逻辑结构图' },
  { value: 'mindMap', label: '中心思维导图' },
  { value: 'organizationStructure', label: '组织架构图' },
  { value: 'catalogOrganization', label: '目录组织图' },
  { value: 'fishbone', label: '因果鱼骨图' },
]

const effectiveEditable = computed(() => props.canEdit && !accessLockedReadOnly.value)
const otherEditors = computed(() => activeEditors.value.filter((e) => !e.self))

function buildThemeConfig(dark: boolean) {
  if (dark) {
    return {
      backgroundColor: '#0f172a',
      lineColor: '#6366f1',
      lineWidth: 2,
      root: {
        fillColor: '#4f46e5',
        color: '#ffffff',
        borderColor: '#818cf8',
        borderWidth: 2,
        fontSize: 16,
        borderRadius: 10,
      },
      second: {
        fillColor: '#1e293b',
        color: '#e2e8f0',
        borderColor: '#475569',
        borderWidth: 1.5,
        fontSize: 14,
        borderRadius: 8,
      },
      node: {
        color: '#cbd5e1',
        fontSize: 13,
      },
    }
  }
  return {
    backgroundColor: '#f8fafc',
    lineColor: '#6366f1',
    lineWidth: 2,
    root: {
      fillColor: '#4f46e5',
      color: '#ffffff',
      borderColor: '#4338ca',
      borderWidth: 2,
      fontSize: 16,
      borderRadius: 10,
    },
    second: {
      fillColor: '#ffffff',
      color: '#0f172a',
      borderColor: '#cbd5e1',
      borderWidth: 1.5,
      fontSize: 14,
      borderRadius: 8,
    },
    node: {
      color: '#334155',
      fontSize: 13,
    },
  }
}

function destroyMindMap() {
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
  if (mindMapInstance) {
    try {
      mindMapInstance.destroy?.()
    } catch {
      // ignore teardown error
    }
    mindMapInstance = null
  }
  if (canvasRef.value) {
    canvasRef.value.innerHTML = ''
  }
  hasActiveNode.value = false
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
        mindMapInstance?.setMode?.('readonly')
      }
    }
  }
  await beat()
  heartbeatTimer = window.setInterval(() => {
    void beat()
  }, 25000)
}

function captureCurrentMindmapDoc(): MindmapDocJson {
  let rootData = latestDocSnapshot.value.root
  try {
    const raw = mindMapInstance?.getData?.(false)
    if (raw && typeof raw === 'object') {
      rootData = normalizeMindmapDoc({ root: raw }, docTitle.value).root
    }
  } catch {
    // fallback to latest snapshot
  }
  return {
    layout: layout.value,
    theme: props.isDark ? 'dark' : 'default',
    root: rootData,
  }
}

async function mountMindMap(doc: MindmapDocJson) {
  const token = ++mountToken
  destroyMindMap()
  await nextTick()
  const el = canvasRef.value
  if (!el || token !== mountToken) return

  const mod = await import('simple-mind-map')
  if (token !== mountToken || !canvasRef.value) return
  const MindMapCtor = mod.default || mod

  layout.value = doc.layout
  latestDocSnapshot.value = doc

  const instance = new MindMapCtor({
    el: canvasRef.value,
    data: JSON.parse(JSON.stringify(doc.root)),
    layout: doc.layout,
    readonly: !effectiveEditable.value,
    themeConfig: buildThemeConfig(props.isDark),
    mousewheelAction: 'zoom',
    enableFreeDrag: false,
    initRootNodePosition: ['center', 'center'],
  })

  instance.on('node_active', (_node: any, activeList: any[]) => {
    hasActiveNode.value = Array.isArray(activeList) && activeList.length > 0
  })
  instance.on('back_forward', (index: number, len: number) => {
    canUndo.value = index > 0
    canRedo.value = index < len - 1
  })
  instance.on('data_change', (data: any) => {
    if (data && typeof data === 'object') {
      latestDocSnapshot.value = {
        layout: layout.value,
        theme: props.isDark ? 'dark' : 'default',
        root: normalizeMindmapDoc({ root: data }, docTitle.value).root,
      }
    }
  })

  mindMapInstance = instance
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      try {
        mindMapInstance?.resize?.()
      } catch {
        // ignore resize errors
      }
    })
    resizeObserver.observe(canvasRef.value)
  }
  window.setTimeout(() => {
    if (token === mountToken) {
      try {
        mindMapInstance?.view?.fit?.()
      } catch {
        // ignore initial fit error
      }
    }
  }, 160)
}

async function loadDocument() {
  loading.value = true
  errorText.value = ''
  accessLockedReadOnly.value = false
  try {
    const detail = await fetchNodeDocument(props.kbId, props.nodeId)
    docTitle.value = detail.title
    docVersion.value = detail.version
    vectorSyncStatus.value = detail.vectorSyncStatus || 'READY'
    lastSavedAt.value = detail.updatedAt ? detail.updatedAt.replace('T', ' ').slice(0, 19) : ''
    const parsed = normalizeMindmapDoc(detail.contentJson, detail.title)
    loading.value = false
    await mountMindMap(parsed)
    void startHeartbeat()
  } catch (err) {
    loading.value = false
    errorText.value = extractApiError(err, '加载思维导图文档失败')
  }
}

function handleLayoutChange(nextLayout: MindmapLayoutType) {
  layout.value = nextLayout
  try {
    mindMapInstance?.setLayout?.(nextLayout)
    window.setTimeout(() => mindMapInstance?.view?.fit?.(), 100)
  } catch {
    // ignore
  }
}

function execCommand(cmd: string) {
  if (!mindMapInstance) return
  if (!effectiveEditable.value && ['INSERT_CHILD_NODE', 'INSERT_NODE', 'REMOVE_NODE', 'BACK', 'FORWARD'].includes(cmd)) {
    return
  }
  try {
    if ((cmd === 'INSERT_CHILD_NODE' || cmd === 'INSERT_NODE') && !hasActiveNode.value) {
      ElMessage.info('请先点击画布中任意节点，再添加子节点或同级节点')
      return
    }
    mindMapInstance.execCommand(cmd)
  } catch {
    // ignore command errors
  }
}

function zoomBy(delta: number) {
  try {
    const view = mindMapInstance?.view
    if (!view) return
    if (delta > 0) view.enlarge?.()
    else view.narrow?.()
  } catch {
    // ignore
  }
}

function fitCanvas() {
  try {
    mindMapInstance?.view?.fit?.()
  } catch {
    // ignore
  }
}

function handleImportMarkdownOutline() {
  const text = importMdText.value.trim()
  if (!text) {
    ElMessage.warning('请粘贴 Markdown 标题或缩进列表大纲')
    return
  }
  const newRoot = markdownToMindmapRoot(text, docTitle.value || '思维导图')
  const nextDoc: MindmapDocJson = {
    layout: layout.value,
    theme: props.isDark ? 'dark' : 'default',
    root: newRoot,
  }
  importMdVisible.value = false
  importMdText.value = ''
  if (mindMapInstance) {
    mindMapInstance.setData(JSON.parse(JSON.stringify(newRoot)))
    latestDocSnapshot.value = nextDoc
    window.setTimeout(() => mindMapInstance?.view?.fit?.(), 120)
    ElMessage.success('已按大纲结构重建思维导图，点击「保存」即可同步入库')
  } else {
    void mountMindMap(nextDoc)
  }
}

function exportSvgFile() {
  const svgEl = canvasRef.value?.querySelector('svg')
  if (!svgEl) {
    ElMessage.warning('当前画布尚未就绪')
    return
  }
  const clone = svgEl.cloneNode(true) as SVGSVGElement
  clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg')
  const serialized = new XMLSerializer().serializeToString(clone)
  const blob = new Blob([serialized], { type: 'image/svg+xml;charset=utf-8' })
  triggerDownload(blob, `${docTitle.value || 'mindmap'}.svg`)
}

function exportMarkdownOutline() {
  const doc = captureCurrentMindmapDoc()
  const md = extractMindmapMarkdown(doc, docTitle.value || '思维导图')
  const blob = new Blob([md], { type: 'text/markdown;charset=utf-8' })
  triggerDownload(blob, `${docTitle.value || 'mindmap'}.md`)
}

function triggerDownload(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1500)
}

async function handleSave(forceOverwrite = false) {
  if (!effectiveEditable.value || saving.value) return
  saving.value = true
  try {
    const snapshot = captureCurrentMindmapDoc()
    const markdown = extractMindmapMarkdown(snapshot, docTitle.value)
    const saved = await saveNodeDocument(props.kbId, props.nodeId, {
      title: docTitle.value,
      contentJson: snapshot as unknown as Record<string, unknown>,
      contentMarkdown: markdown,
      expectedVersion: forceOverwrite ? undefined : docVersion.value,
      changeSummary: forceOverwrite ? '思维导图冲突后强制覆盖保存' : '思维导图编辑保存',
      forceOverwrite,
    })
    docVersion.value = saved.version
    vectorSyncStatus.value = saved.vectorSyncStatus || 'SYNCED'
    indexedChunks.value = saved.indexedChunks
    lastSavedAt.value = saved.updatedAt ? saved.updatedAt.replace('T', ' ').slice(0, 19) : '刚刚'
    conflictVisible.value = false
    ElMessage.success(
      saved.indexedChunks != null
        ? `已保存思维导图 v${saved.version}，并同步 ${saved.indexedChunks} 条向量切片至 RAG`
        : `已保存思维导图 v${saved.version}`,
    )
    emit('saved', saved)
  } catch (err: any) {
    if (err?.response?.status === 409) {
      const payload = err.response?.data?.data || {}
      conflictLatestVersion.value = Number(payload.latestVersion || docVersion.value + 1)
      conflictEditorName.value = String(payload.lastModifiedByName || '协作成员')
      conflictVisible.value = true
    } else if (err?.response?.status === 403) {
      accessLockedReadOnly.value = true
      mindMapInstance?.setMode?.('readonly')
      ElMessage.error('当前账号权限已变更为只读，无法保存修改')
    } else {
      ElMessage.error(extractApiError(err, '保存思维导图失败'))
    }
  } finally {
    saving.value = false
  }
}

async function handleSaveAsTemplate() {
  try {
    const promptRes = await ElMessageBox.prompt(
      '将当前思维导图结构保存为个人复用模板，后续可在新建文档中心一键套用。',
      '另存为个人导图模板',
      {
        confirmButtonText: '保存模板',
        cancelButtonText: '取消',
        inputPlaceholder: '请输入模板名称...',
        inputValue: `${docTitle.value || '思维导图'} · 模板`,
      },
    )
    const name = (promptRes.value || '').trim()
    if (!name) return
    const snapshot = captureCurrentMindmapDoc()
    await createUserDocTemplate({
      docFormat: 'MINDMAP',
      category: '我的模板',
      name,
      description: `由《${docTitle.value}》另存的个人思维导图模板`,
      contentJson: snapshot as unknown as Record<string, unknown>,
      contentMarkdown: extractMindmapMarkdown(snapshot, name),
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
    await ElMessageBox.confirm(`确认将思维导图回滚到版本 v${ver.versionNo} 吗？`, '回滚确认', {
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
    const parsed = normalizeMindmapDoc(restored.contentJson, restored.title)
    await mountMindMap(parsed)
    ElMessage.success(`已回滚至 v${ver.versionNo}（生成新版本 v${restored.version}）`)
    emit('saved', restored)
  } catch (err) {
    ElMessage.error(extractApiError(err, '版本回滚失败'))
  } finally {
    restoringVersionId.value = null
  }
}

function handleKeydown(evt: KeyboardEvent) {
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

watch(
  () => props.isDark,
  (dark) => {
    try {
      mindMapInstance?.setThemeConfig?.(buildThemeConfig(dark))
    } catch {
      // ignore
    }
  },
)

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  stopHeartbeat()
  void releaseNodeEditingHeartbeat(props.kbId, props.nodeId).catch(() => {})
  destroyMindMap()
})
</script>

<template>
  <div class="mm-editor-shell" :class="{ 'is-dark': isDark, 'is-compact': compact }">
    <header class="mm-toolbar">
      <div class="mm-tb-left">
        <span class="mm-badge">
          <DocTypeIcon doc-format="MINDMAP" :size="15" />
          <span>思维导图</span>
        </span>
        <span class="mm-ver">v{{ docVersion }}</span>
        <span v-if="!effectiveEditable" class="mm-ro-tag">只读</span>
        <span v-if="otherEditors.length > 0" class="mm-collab-tag">
          {{ otherEditors.map((e) => e.displayName).join('、') }} 正在编辑
        </span>
        <el-select
          :model-value="layout"
          size="small"
          class="mm-layout-select"
          @change="handleLayoutChange"
        >
          <el-option
            v-for="opt in LAYOUT_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
      </div>

      <div class="mm-tb-right">
        <template v-if="effectiveEditable">
          <button type="button" class="mm-btn" title="添加子节点 (Tab)" @click="execCommand('INSERT_CHILD_NODE')">
            <Plus :size="13" />
            <span>子节点</span>
          </button>
          <button type="button" class="mm-btn" title="添加同级节点 (Enter)" @click="execCommand('INSERT_NODE')">
            <Plus :size="13" />
            <span>同级</span>
          </button>
          <button type="button" class="mm-btn is-danger" title="删除选中节点 (Delete)" @click="execCommand('REMOVE_NODE')">
            <Trash2 :size="13" />
          </button>
          <span class="mm-sep" />
          <button type="button" class="mm-btn" :disabled="!canUndo" title="撤销" @click="execCommand('BACK')">
            <Undo2 :size="13" />
          </button>
          <button type="button" class="mm-btn" :disabled="!canRedo" title="重做" @click="execCommand('FORWARD')">
            <Redo2 :size="13" />
          </button>
          <button type="button" class="mm-btn" title="从 Markdown 列表/AI 输出导入生成导图" @click="importMdVisible = true">
            <Sparkles :size="13" />
            <span>大纲导入</span>
          </button>
        </template>
        <span class="mm-sep" />
        <button type="button" class="mm-btn" title="缩小" @click="zoomBy(-1)">
          <ZoomOut :size="13" />
        </button>
        <button type="button" class="mm-btn" title="适应画布" @click="fitCanvas">
          <Maximize2 :size="13" />
        </button>
        <button type="button" class="mm-btn" title="放大" @click="zoomBy(1)">
          <ZoomIn :size="13" />
        </button>
        <button type="button" class="mm-btn" title="导出 SVG 矢量图" @click="exportSvgFile">
          <Download :size="13" />
          <span>SVG</span>
        </button>
        <button type="button" class="mm-btn" title="导出 Markdown 大纲" @click="exportMarkdownOutline">
          <FileText :size="13" />
          <span>MD</span>
        </button>
        <button type="button" class="mm-btn" title="版本历史" @click="openVersionHistory">
          <History :size="13" />
        </button>
        <button v-if="effectiveEditable" type="button" class="mm-btn" title="另存为个人模板" @click="handleSaveAsTemplate">
          <BookmarkPlus :size="13" />
        </button>
        <button
          v-if="effectiveEditable"
          type="button"
          class="mm-btn is-primary"
          :disabled="saving"
          @click="handleSave(false)"
        >
          <Loader2 v-if="saving" :size="13" class="mm-spin" />
          <Save v-else :size="13" />
          <span>{{ saving ? '保存中...' : '保存并同步' }}</span>
        </button>
      </div>
    </header>

    <div class="mm-stage">
      <div v-if="loading" class="mm-overlay">
        <Loader2 :size="24" class="mm-spin" />
        <span>正在按需加载思维导图引擎...</span>
      </div>
      <div v-else-if="errorText" class="mm-overlay is-err">
        <AlertTriangle :size="24" />
        <span>{{ errorText }}</span>
        <button type="button" class="mm-btn" @click="loadDocument">
          <RefreshCw :size="13" />
          <span>重新加载</span>
        </button>
      </div>
      <div ref="canvasRef" class="mm-canvas" />
    </div>

    <footer class="mm-footer">
      <span>快捷键：双击节点编辑文字 · Tab 新增子节点 · Enter 新增同级 · Delete 删除 · Ctrl+S 保存同步 RAG</span>
      <span class="mm-foot-status">
        <CheckCircle2 :size="12" class="is-ok" />
        <span>{{ lastSavedAt ? `最近保存 ${lastSavedAt}` : '就绪' }}</span>
        <span v-if="indexedChunks != null">· {{ indexedChunks }} 向量切片</span>
      </span>
    </footer>

    <!-- Markdown / AI 大纲导入弹窗 -->
    <el-dialog v-model="importMdVisible" title="从 Markdown / AI 大纲一键生成思维导图" width="560px">
      <p class="mm-dialog-hint">
        粘贴带 `#` 标题或缩进 `-` 列表的 Markdown 内容（可直接复制 AI 助手生成的复习提纲），系统将自动转为可拖拽编辑的脑图树。
      </p>
      <el-input
        v-model="importMdText"
        type="textarea"
        :rows="10"
        placeholder="# 计算机网络&#10;- 运输层&#10;  - TCP 三次握手&#10;  - 拥塞控制（慢开始 / 拥塞避免）&#10;- 网络层&#10;  - IP 子网划分"
      />
      <template #footer>
        <el-button @click="importMdVisible = false">取消</el-button>
        <el-button type="primary" @click="handleImportMarkdownOutline">生成并替换导图</el-button>
      </template>
    </el-dialog>

    <!-- 乐观锁冲突弹窗 -->
    <el-dialog v-model="conflictVisible" title="检测到协同编辑版本冲突（409）" width="460px">
      <p class="mm-dialog-hint">
        协作成员 <strong>{{ conflictEditorName }}</strong> 已保存了更新版本（v{{ conflictLatestVersion }}）。请选择重新拉取最新版本，或用当前画布强制覆盖保存。
      </p>
      <template #footer>
        <el-button @click="conflictVisible = false">取消</el-button>
        <el-button @click="conflictVisible = false; loadDocument()">加载最新版本</el-button>
        <el-button type="warning" @click="handleSave(true)">强制覆盖保存</el-button>
      </template>
    </el-dialog>

    <!-- 版本历史抽屉 -->
    <el-drawer v-model="versionsVisible" title="思维导图版本历史" size="380px" destroy-on-close>
      <div v-loading="versionsLoading" class="mm-ver-list">
        <div v-if="versions.length === 0" class="mm-ver-empty">暂无历史版本快照</div>
        <div v-for="ver in versions" :key="ver.id" class="mm-ver-card">
          <div class="mm-ver-head">
            <strong>v{{ ver.versionNo }}</strong>
            <span>{{ ver.createdAt.replace('T', ' ').slice(0, 19) }}</span>
          </div>
          <p class="mm-ver-note">{{ ver.changeSummary || '常规保存' }} · {{ ver.editorDisplayName }}</p>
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
.mm-editor-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 540px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  overflow: hidden;
}

.mm-editor-shell.is-dark {
  background: #0f172a;
  border-color: rgba(148, 163, 184, 0.2);
}

.mm-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 12px;
  border-bottom: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.mm-editor-shell.is-dark .mm-toolbar {
  background: #111827;
  border-bottom-color: rgba(148, 163, 184, 0.16);
}

.mm-tb-left,
.mm-tb-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mm-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 700;
  color: #7c3aed;
  background: rgba(124, 58, 237, 0.12);
}

.mm-editor-shell.is-dark .mm-badge {
  color: #c4b5fd;
  background: rgba(139, 92, 246, 0.22);
}

.mm-ver {
  font-size: 11.5px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
}

.mm-ro-tag {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(245, 158, 11, 0.16);
  color: #d97706;
}

.mm-collab-tag {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(14, 165, 233, 0.16);
  color: #0284c7;
}

.mm-layout-select {
  width: 126px;
}

.mm-btn {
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
  transition: all 0.15s ease;
}

.mm-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.mm-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.mm-btn.is-danger:hover:not(:disabled) {
  border-color: #ef4444;
  color: #ef4444;
}

.mm-btn.is-primary {
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  border-color: transparent;
  color: #ffffff;
  font-weight: 600;
}

.mm-btn.is-primary:hover:not(:disabled) {
  color: #ffffff;
  filter: brightness(1.06);
}

.mm-sep {
  width: 1px;
  height: 16px;
  background: var(--color-border);
}

.mm-stage {
  flex: 1;
  min-height: 440px;
  position: relative;
  overflow: hidden;
}

.mm-canvas {
  width: 100%;
  height: 100%;
  min-height: 440px;
}

.mm-overlay {
  position: absolute;
  inset: 0;
  z-index: 10;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  background: rgba(248, 250, 252, 0.88);
  color: var(--color-text-secondary);
  font-size: 13px;
}

.mm-editor-shell.is-dark .mm-overlay {
  background: rgba(15, 23, 42, 0.9);
}

.mm-overlay.is-err {
  color: #ef4444;
}

.mm-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 6px 12px;
  border-top: 1px solid var(--color-border);
  font-size: 11.5px;
  color: var(--color-text-muted);
  background: var(--color-surface-soft);
}

.mm-editor-shell.is-dark .mm-footer {
  background: #111827;
  border-top-color: rgba(148, 163, 184, 0.16);
}

.mm-foot-status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.is-ok {
  color: #10b981;
}

.mm-spin {
  animation: mmSpin 1s linear infinite;
}

@keyframes mmSpin {
  to {
    transform: rotate(360deg);
  }
}

.mm-dialog-hint {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--color-text-secondary);
  line-height: 1.6;
}

.mm-ver-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.mm-ver-empty {
  text-align: center;
  color: var(--color-text-muted);
  padding: 36px 12px;
}

.mm-ver-card {
  padding: 12px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.mm-ver-head {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  margin-bottom: 4px;
}

.mm-ver-note {
  margin: 0 0 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
</style>
