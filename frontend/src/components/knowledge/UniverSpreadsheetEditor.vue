<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  BookmarkPlus,
  CheckCircle2,
  Download,
  History,
  Loader2,
  RefreshCw,
  RotateCcw,
  Save,
  Upload,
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
  buildDefaultBlankWorkbook,
  exportWorkbookToXlsx,
  extractWorkbookMarkdown,
  importXlsxFileToWorkbook,
} from '@/utils/univerSpreadsheet'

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

const containerRef = ref<HTMLDivElement | null>(null)
const xlsxInputRef = ref<HTMLInputElement | null>(null)

// 严守 ADR-016 / Vue 3 + Univer 规范：核心实例使用普通非响应式变量，严禁 ref()/reactive() 深度代理
let univerInstance: any = null
let univerAPI: any = null
let heartbeatTimer: number | null = null
let mountToken = 0

const loading = ref(false)
const saving = ref(false)
const exportingXlsx = ref(false)
const importingXlsx = ref(false)
const errorText = ref('')
const docTitle = ref('')
const docVersion = ref(1)
const vectorSyncStatus = ref('READY')
const indexedChunks = ref<number | null>(null)
const activeEditors = ref<ActiveEditorItem[]>([])
const accessLockedReadOnly = ref(false)
const lastSavedAt = ref('')

// 版本历史抽屉
const versionsVisible = ref(false)
const versionsLoading = ref(false)
const versions = ref<NodeVersionItem[]>([])
const restoringVersionId = ref<string | null>(null)

// 乐观锁冲突弹窗
const conflictVisible = ref(false)
const conflictLatestVersion = ref(0)
const conflictEditorName = ref('')

const effectiveEditable = computed(() => props.canEdit && !accessLockedReadOnly.value)
const otherEditors = computed(() => activeEditors.value.filter((e) => !e.self))

function disposeUniver() {
  if (univerInstance) {
    try {
      univerInstance.dispose()
    } catch {
      // ignore dispose errors on teardown
    }
    univerInstance = null
    univerAPI = null
  }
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
        applyReadOnlyState(false)
      }
    }
  }
  await beat()
  heartbeatTimer = window.setInterval(() => {
    void beat()
  }, 25000)
}

function applyReadOnlyState(editable: boolean) {
  try {
    const wb = univerAPI?.getActiveWorkbook?.()
    if (wb && typeof wb.setEditable === 'function') {
      wb.setEditable(editable)
    }
  } catch {
    // fallback if preset version doesn't expose setEditable directly
  }
}

async function mountUniverWithSnapshot(snapshot: Record<string, any>) {
  const token = ++mountToken
  disposeUniver()
  await nextTick()
  const el = containerRef.value
  if (!el || token !== mountToken) return

  const [presetsMod, sheetsPresetMod, zhCNMod] = await Promise.all([
    import('@univerjs/presets'),
    import('@univerjs/preset-sheets-core'),
    import('@univerjs/preset-sheets-core/locales/zh-CN'),
    import('@univerjs/preset-sheets-core/lib/index.css'),
  ])
  if (token !== mountToken || !containerRef.value) return

  const { createUniver, LocaleType, mergeLocales, defaultTheme } = presetsMod as any
  const { UniverSheetsCorePreset } = sheetsPresetMod as any
  const zhCN = (zhCNMod as any).default || zhCNMod

  const { univer, univerAPI: api } = createUniver({
    locale: LocaleType.ZH_CN,
    locales: {
      [LocaleType.ZH_CN]: mergeLocales(zhCN),
    },
    theme: defaultTheme,
    darkMode: props.isDark,
    presets: [
      UniverSheetsCorePreset({
        container: containerRef.value,
      }),
    ],
  })

  univerInstance = univer
  univerAPI = api
  const safeSnap =
    snapshot && typeof snapshot === 'object' && snapshot.sheets
      ? snapshot
      : buildDefaultBlankWorkbook(docTitle.value || '数据表')
  univerAPI.createWorkbook(safeSnap)
  applyReadOnlyState(effectiveEditable.value)
}

async function loadDocument() {
  if (!props.kbId || !props.nodeId) return
  loading.value = true
  errorText.value = ''
  accessLockedReadOnly.value = false
  try {
    const doc = await fetchNodeDocument(props.kbId, props.nodeId)
    docTitle.value = doc.title || '未命名数据表'
    docVersion.value = doc.version || 1
    vectorSyncStatus.value = doc.vectorSyncStatus || 'READY'
    indexedChunks.value = doc.indexedChunks
    activeEditors.value = doc.activeEditors || []
    lastSavedAt.value = doc.updatedAt ? doc.updatedAt.replace('T', ' ').slice(0, 16) : ''

    const snap =
      doc.contentJson && typeof doc.contentJson === 'object'
        ? (doc.contentJson as Record<string, any>)
        : buildDefaultBlankWorkbook(docTitle.value)
    await mountUniverWithSnapshot(snap)
    if (effectiveEditable.value) {
      void startHeartbeat()
    }
  } catch (err) {
    errorText.value = extractApiError(err, '加载纯表格文档失败')
  } finally {
    loading.value = false
  }
}

function captureWorkbookSnapshot(): Record<string, any> | null {
  try {
    const wb = univerAPI?.getActiveWorkbook?.()
    if (!wb || typeof wb.save !== 'function') return null
    return wb.save() as Record<string, any>
  } catch {
    return null
  }
}

async function handleSave(forceOverwrite = false) {
  if (!effectiveEditable.value || saving.value) return
  const snapshot = captureWorkbookSnapshot()
  if (!snapshot) {
    ElMessage.warning('电子表格尚未初始化完成，请稍后再保存')
    return
  }
  saving.value = true
  try {
    const extractedMd = extractWorkbookMarkdown(snapshot, docTitle.value)
    const saved = await saveNodeDocument(props.kbId, props.nodeId, {
      title: docTitle.value.trim() || '未命名数据表',
      contentJson: snapshot,
      contentMarkdown: extractedMd,
      expectedVersion: docVersion.value,
      forceOverwrite,
      changeSummary: forceOverwrite ? '表格冲突强制覆盖保存' : '纯表格编辑保存',
    })
    docVersion.value = saved.version
    vectorSyncStatus.value = saved.vectorSyncStatus || 'SYNCED'
    indexedChunks.value = saved.indexedChunks
    lastSavedAt.value = saved.updatedAt ? saved.updatedAt.replace('T', ' ').slice(0, 16) : ''
    conflictVisible.value = false
    const syncHint =
      saved.indexedChunks && saved.indexedChunks > 0
        ? `（已同步 ${saved.indexedChunks} 个检索分块至 Qdrant）`
        : ''
    ElMessage.success(`已保存 v${saved.version}${syncHint}`)
    emit('saved', saved)
  } catch (err: any) {
    if (err?.response?.status === 409) {
      const snap = err?.response?.data?.data
      conflictLatestVersion.value = snap?.latestVersion || docVersion.value + 1
      conflictEditorName.value = snap?.lastModifiedByName || '协作者'
      conflictVisible.value = true
    } else if (err?.response?.status === 403) {
      accessLockedReadOnly.value = true
      stopHeartbeat()
      applyReadOnlyState(false)
      ElMessage.error(extractApiError(err, '当前无编辑权限，已切换为只读'))
    } else {
      ElMessage.error(extractApiError(err, '保存纯表格文档失败'))
    }
  } finally {
    saving.value = false
  }
}

async function handleExportXlsx() {
  const snapshot = captureWorkbookSnapshot()
  if (!snapshot) return
  exportingXlsx.value = true
  try {
    await exportWorkbookToXlsx(snapshot, docTitle.value || 'course-sheet')
    ElMessage.success('已导出标准 .xlsx 文件')
  } catch (err) {
    ElMessage.error(extractApiError(err, '导出 .xlsx 失败'))
  } finally {
    exportingXlsx.value = false
  }
}

async function onImportXlsxPick(evt: Event) {
  const input = evt.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !effectiveEditable.value) return
  importingXlsx.value = true
  try {
    const imported = await importXlsxFileToWorkbook(file)
    await mountUniverWithSnapshot(imported)
    ElMessage.success(`已导入「${file.name}」到画布，请点击「保存并同步」落库`)
  } catch (err) {
    ElMessage.error(extractApiError(err, '导入 .xlsx 文件失败，请确认文件格式有效'))
  } finally {
    importingXlsx.value = false
  }
}

async function handleSaveAsTemplate() {
  const snapshot = captureWorkbookSnapshot()
  if (!snapshot) return
  try {
    const res = await ElMessageBox.prompt(
      '将当前电子表格结构另存为您的个人模板，后续可在任意知识库一键复用：',
      '另存为个人表格模板',
      {
        confirmButtonText: '保存模板',
        cancelButtonText: '取消',
        inputValue: `${docTitle.value}（模板）`,
        inputValidator: (v) => (v && v.trim().length > 0 ? true : '模板名称不能为空'),
      },
    )
    const md = extractWorkbookMarkdown(snapshot, res.value.trim())
    await createUserDocTemplate({
      name: res.value.trim(),
      docFormat: 'SPREADSHEET',
      category: '我的模板',
      description: `由《${docTitle.value}》另存的个人电子表格模板`,
      contentJson: snapshot,
      contentMarkdown: md,
    })
    ElMessage.success('已保存至个人模板库')
  } catch (err) {
    if (err === 'cancel' || err === 'close') return
    ElMessage.error(extractApiError(err, '另存为模板失败'))
  }
}

async function openVersionsDrawer() {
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
    await ElMessageBox.confirm(`确认回滚到版本 v${ver.versionNo} 吗？`, '版本回滚', {
      type: 'warning',
      confirmButtonText: '确认回滚',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  restoringVersionId.value = ver.id
  try {
    const restored = await restoreNodeVersion(props.kbId, props.nodeId, ver.id, {
      expectedVersion: docVersion.value,
      changeSummary: `回滚至表格版本 v${ver.versionNo}`,
    })
    versionsVisible.value = false
    ElMessage.success(`已回滚至 v${ver.versionNo}（当前新版本 v${restored.version}）`)
    await loadDocument()
    emit('saved', restored)
  } catch (err) {
    ElMessage.error(extractApiError(err, '回滚版本失败'))
  } finally {
    restoringVersionId.value = null
  }
}

function handleKeydown(evt: KeyboardEvent) {
  if ((evt.ctrlKey || evt.metaKey) && evt.key.toLowerCase() === 's') {
    evt.preventDefault()
    if (effectiveEditable.value) {
      void handleSave(false)
    }
  }
}

watch(
  () => props.isDark,
  (dark) => {
    try {
      univerAPI?.toggleDarkMode?.(dark)
    } catch {
      // ignore if not yet mounted
    }
  },
)

watch(
  () => [props.kbId, props.nodeId] as const,
  async ([, nextId], [, prevId]) => {
    if (prevId && prevId !== nextId && effectiveEditable.value) {
      void releaseNodeEditingHeartbeat(props.kbId, prevId).catch(() => {})
    }
    stopHeartbeat()
    await loadDocument()
  },
)

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
  void loadDocument()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  stopHeartbeat()
  if (effectiveEditable.value && props.kbId && props.nodeId) {
    void releaseNodeEditingHeartbeat(props.kbId, props.nodeId).catch(() => {})
  }
  disposeUniver()
})
</script>

<template>
  <div class="use-shell" :class="{ 'is-dark': isDark, 'is-compact': compact }">
    <header class="use-toolbar">
      <div class="use-tb-left">
        <span class="use-fmt-pill">
          <DocTypeIcon doc-format="SPREADSHEET" :size="15" />
          <span>纯表格</span>
        </span>
        <input
          v-model="docTitle"
          type="text"
          class="use-title-input"
          :disabled="!effectiveEditable"
          maxlength="200"
          placeholder="表格文档标题"
        />
        <span class="use-ver-chip">v{{ docVersion }}</span>
        <span v-if="!effectiveEditable" class="use-ro-chip">只读模式</span>
        <span v-else-if="otherEditors.length > 0" class="use-collab-chip">
          {{ otherEditors.map((e) => e.displayName).join('、') }} 正在查看/编辑
        </span>
        <span v-if="vectorSyncStatus === 'SYNCED'" class="use-sync-chip">
          <CheckCircle2 :size="12" />
          <span>已同步 RAG{{ indexedChunks ? ` (${indexedChunks})` : '' }}</span>
        </span>
        <span v-if="lastSavedAt" class="use-time-chip">保存于 {{ lastSavedAt }}</span>
      </div>

      <div class="use-tb-right">
        <input
          ref="xlsxInputRef"
          type="file"
          accept=".xlsx"
          style="display: none"
          @change="onImportXlsxPick"
        />
        <button
          v-if="effectiveEditable"
          type="button"
          class="use-btn"
          :disabled="importingXlsx"
          title="导入本地 .xlsx 表格"
          @click="xlsxInputRef?.click()"
        >
          <Upload :size="13" />
          <span>导入 .xlsx</span>
        </button>
        <button
          type="button"
          class="use-btn"
          :disabled="exportingXlsx"
          title="导出为标准 Excel (.xlsx)"
          @click="handleExportXlsx"
        >
          <Download :size="13" />
          <span>导出 .xlsx</span>
        </button>
        <button
          type="button"
          class="use-btn"
          title="查看历史版本快照"
          @click="openVersionsDrawer"
        >
          <History :size="13" />
          <span>版本</span>
        </button>
        <button
          v-if="effectiveEditable"
          type="button"
          class="use-btn"
          title="将当前表格结构另存为个人模板"
          @click="handleSaveAsTemplate"
        >
          <BookmarkPlus :size="13" />
          <span>存为模板</span>
        </button>
        <button
          v-if="effectiveEditable"
          type="button"
          class="use-btn is-primary"
          :disabled="saving"
          title="保存并增量同步至 Qdrant 向量库 (Ctrl+S)"
          @click="handleSave(false)"
        >
          <Loader2 v-if="saving" :size="13" class="use-spin" />
          <Save v-else :size="13" />
          <span>{{ saving ? '保存中...' : '保存并同步' }}</span>
        </button>
      </div>
    </header>

    <div class="use-canvas-wrap">
      <div v-if="loading" class="use-overlay">
        <Loader2 :size="24" class="use-spin" />
        <span>正在加载 Univer 电子表格引擎...</span>
      </div>
      <div v-else-if="errorText" class="use-overlay is-error">
        <AlertTriangle :size="24" />
        <p>{{ errorText }}</p>
        <el-button size="small" @click="loadDocument">
          <RefreshCw :size="13" style="margin-right: 4px" />
          重新加载
        </el-button>
      </div>
      <div ref="containerRef" class="use-univer-host" />
    </div>

    <!-- 版本历史抽屉 -->
    <el-drawer v-model="versionsVisible" title="电子表格历史版本快照" size="420px">
      <div v-loading="versionsLoading" class="use-ver-list">
        <div v-if="!versionsLoading && versions.length === 0" class="use-ver-empty">
          暂无历史版本记录，保存后自动生成快照。
        </div>
        <div v-for="ver in versions" :key="ver.id" class="use-ver-item">
          <div class="use-ver-top">
            <strong>v{{ ver.versionNo }} · {{ ver.title }}</strong>
            <span>{{ ver.createdAt?.replace('T', ' ').slice(0, 16) }}</span>
          </div>
          <div class="use-ver-sub">
            {{ ver.editorDisplayName }} · {{ ver.changeSummary || '在线保存' }}
          </div>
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

    <!-- 乐观锁冲突弹窗 -->
    <el-dialog v-model="conflictVisible" title="检测到并发保存冲突（乐观锁保护）" width="460px">
      <p class="use-conflict-text">
        协作者 <strong>{{ conflictEditorName }}</strong> 已将表格更新至最新版本号
        <strong>v{{ conflictLatestVersion }}</strong>（您当前基于 v{{ docVersion }} 编辑）。
        请选择拉取最新版本或以当前画布覆盖保存：
      </p>
      <template #footer>
        <el-button @click="conflictVisible = false">取消</el-button>
        <el-button type="primary" plain @click="conflictVisible = false; loadDocument()">
          放弃本地修改并加载 v{{ conflictLatestVersion }}
        </el-button>
        <el-button type="danger" :loading="saving" @click="handleSave(true)">
          强制覆盖保存
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.use-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 520px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  overflow: hidden;
}

.use-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  flex-wrap: wrap;
}

.use-tb-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
  flex-wrap: wrap;
}

.use-fmt-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: 999px;
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
  font-size: 11.5px;
  font-weight: 700;
  white-space: nowrap;
}

.use-shell.is-dark .use-fmt-pill {
  color: #34d399;
}

.use-title-input {
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text);
  font-size: 14px;
  font-weight: 700;
  padding: 3px 7px;
  min-width: 140px;
  max-width: 280px;
}

.use-title-input:hover:not(:disabled),
.use-title-input:focus:not(:disabled) {
  border-color: var(--color-border);
  background: var(--color-surface);
  outline: none;
}

.use-ver-chip,
.use-time-chip {
  font-size: 11.5px;
  color: var(--color-text-muted);
  white-space: nowrap;
}

.use-ro-chip {
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.18);
  color: var(--color-text-secondary);
}

.use-collab-chip {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.use-sync-chip {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
}

.use-tb-right {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.use-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: all 0.15s ease;
}

.use-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-text);
}

.use-btn.is-primary {
  background: linear-gradient(135deg, #059669, #10b981);
  border-color: transparent;
  color: #ffffff;
}

.use-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.use-canvas-wrap {
  position: relative;
  flex: 1;
  min-height: 460px;
  width: 100%;
  overflow: hidden;
}

.use-univer-host {
  width: 100%;
  height: 100%;
  min-height: 460px;
}

.use-overlay {
  position: absolute;
  inset: 0;
  z-index: 20;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  background: var(--color-surface);
  color: var(--color-text-secondary);
}

.use-overlay.is-error {
  color: var(--color-danger);
}

.use-spin {
  animation: use-rot 1s linear infinite;
}

@keyframes use-rot {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.use-ver-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.use-ver-empty {
  color: var(--color-text-muted);
  font-size: 13px;
  padding: 20px 0;
  text-align: center;
}

.use-ver-item {
  padding: 12px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.use-ver-top {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  font-size: 13px;
}

.use-ver-sub {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.use-conflict-text {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text-secondary);
}
</style>
