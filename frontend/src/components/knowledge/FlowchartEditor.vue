<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Handle,
  MarkerType,
  Position,
  VueFlow,
  useVueFlow,
  type Connection,
} from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import { Controls } from '@vue-flow/controls'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import '@vue-flow/controls/dist/style.css'
import {
  AlertTriangle,
  BookmarkPlus,
  CheckCircle2,
  Download,
  History,
  LayoutGrid,
  Loader2,
  Plus,
  RefreshCw,
  RotateCcw,
  Save,
  Trash2,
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
  extractFlowchartMarkdown,
  normalizeFlowchartDoc,
  type FlowchartDocJson,
  type FlowNodeColor,
  type FlowNodeKind,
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

const flowId = computed(() => `smlos-flow-${props.nodeId}`)
const { fitView, getViewport } = useVueFlow(flowId.value)

let heartbeatTimer: number | null = null

const loading = ref(false)
const saving = ref(false)
const errorText = ref('')
const docTitle = ref('')
const docVersion = ref(1)
const indexedChunks = ref<number | null>(null)
const activeEditors = ref<ActiveEditorItem[]>([])
const accessLockedReadOnly = ref(false)
const lastSavedAt = ref('')

const nodes = ref<any[]>([])
const edges = ref<any[]>([])
const selectedNodeId = ref<string | null>(null)
const selectedEdgeId = ref<string | null>(null)

// 版本历史与乐观锁冲突
const versionsVisible = ref(false)
const versionsLoading = ref(false)
const versions = ref<NodeVersionItem[]>([])
const restoringVersionId = ref<string | null>(null)
const conflictVisible = ref(false)
const conflictLatestVersion = ref(0)
const conflictEditorName = ref('')

const KIND_OPTIONS: Array<{ value: FlowNodeKind; label: string }> = [
  { value: 'start', label: '开始 / 入口' },
  { value: 'process', label: '处理步骤' },
  { value: 'decision', label: '条件判断' },
  { value: 'data', label: '数据 / 存储' },
  { value: 'note', label: '说明注释' },
  { value: 'end', label: '结束 / 输出' },
]

const COLOR_OPTIONS: Array<{ value: FlowNodeColor; label: string; hex: string }> = [
  { value: 'indigo', label: '靛蓝', hex: '#6366f1' },
  { value: 'sky', label: '天蓝', hex: '#0ea5e9' },
  { value: 'emerald', label: '翡翠绿', hex: '#10b981' },
  { value: 'amber', label: '琥珀黄', hex: '#f59e0b' },
  { value: 'violet', label: '紫罗兰', hex: '#8b5cf6' },
  { value: 'rose', label: '珊瑚红', hex: '#f43f5e' },
]

const effectiveEditable = computed(() => props.canEdit && !accessLockedReadOnly.value)
const otherEditors = computed(() => activeEditors.value.filter((e) => !e.self))

const selectedNode = computed(() => nodes.value.find((n) => n.id === selectedNodeId.value) || null)
const selectedEdge = computed(() => edges.value.find((e) => e.id === selectedEdgeId.value) || null)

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

function hydrateFromDoc(doc: FlowchartDocJson) {
  nodes.value = doc.nodes.map((n) => ({
    id: n.id,
    type: 'smlos',
    position: { x: n.position.x, y: n.position.y },
    data: { ...n.data },
  }))
  edges.value = doc.edges.map((e) => ({
    id: e.id,
    source: e.source,
    target: e.target,
    label: e.label || '',
    animated: Boolean(e.animated),
    type: 'smoothstep',
    markerEnd: MarkerType.ArrowClosed,
    style: { stroke: '#6366f1', strokeWidth: 2 },
  }))
  selectedNodeId.value = null
  selectedEdgeId.value = null
  window.setTimeout(() => {
    void fitView({ padding: 0.22 })
  }, 120)
}

function serializeToDoc(): FlowchartDocJson {
  const vp = getViewport?.() || { x: 0, y: 0, zoom: 1 }
  return {
    nodes: nodes.value.map((n) => ({
      id: n.id,
      type: 'smlos',
      position: { x: Math.round(n.position.x), y: Math.round(n.position.y) },
      data: {
        label: String(n.data?.label || '未命名节点'),
        description: String(n.data?.description || ''),
        kind: (n.data?.kind || 'process') as FlowNodeKind,
        color: (n.data?.color || 'indigo') as FlowNodeColor,
      },
    })),
    edges: edges.value.map((e) => ({
      id: e.id,
      source: e.source,
      target: e.target,
      label: typeof e.label === 'string' ? e.label : '',
      animated: Boolean(e.animated),
    })),
    viewport: { x: vp.x, y: vp.y, zoom: vp.zoom },
  }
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
    const parsed = normalizeFlowchartDoc(detail.contentJson, detail.title)
    hydrateFromDoc(parsed)
    void startHeartbeat()
  } catch (err) {
    errorText.value = extractApiError(err, '加载流程图文档失败')
  } finally {
    loading.value = false
  }
}

function addNode(kind: FlowNodeKind) {
  if (!effectiveEditable.value) return
  const colorMap: Record<FlowNodeKind, FlowNodeColor> = {
    start: 'indigo',
    process: 'sky',
    decision: 'amber',
    data: 'violet',
    note: 'emerald',
    end: 'rose',
  }
  const labelMap: Record<FlowNodeKind, string> = {
    start: '起始节点',
    process: '处理步骤',
    decision: '条件分支？',
    data: '数据存储',
    note: '关键注释',
    end: '结束输出',
  }
  const idx = nodes.value.length
  const id = `n-${Date.now().toString(36)}-${idx + 1}`
  const last = nodes.value[nodes.value.length - 1]
  const posX = last ? last.position.x + 36 : 220
  const posY = last ? last.position.y + 120 : 60
  nodes.value = [
    ...nodes.value,
    {
      id,
      type: 'smlos',
      position: { x: posX, y: posY },
      data: {
        label: labelMap[kind],
        description: '',
        kind,
        color: colorMap[kind],
      },
    },
  ]
  selectedNodeId.value = id
  selectedEdgeId.value = null
}

function handleConnect(conn: Connection) {
  if (!effectiveEditable.value || !conn.source || !conn.target) return
  const exists = edges.value.some((e) => e.source === conn.source && e.target === conn.target)
  if (exists) return
  const id = `e-${Date.now().toString(36)}`
  edges.value = [
    ...edges.value,
    {
      id,
      source: conn.source,
      target: conn.target,
      label: '',
      animated: false,
      type: 'smoothstep',
      markerEnd: MarkerType.ArrowClosed,
      style: { stroke: '#6366f1', strokeWidth: 2 },
    },
  ]
  selectedEdgeId.value = id
  selectedNodeId.value = null
}

function deleteSelected() {
  if (!effectiveEditable.value) return
  if (selectedNodeId.value) {
    const id = selectedNodeId.value
    nodes.value = nodes.value.filter((n) => n.id !== id)
    edges.value = edges.value.filter((e) => e.source !== id && e.target !== id)
    selectedNodeId.value = null
  } else if (selectedEdgeId.value) {
    const eid = selectedEdgeId.value
    edges.value = edges.value.filter((e) => e.id !== eid)
    selectedEdgeId.value = null
  }
}

function autoArrangeGrid() {
  if (!effectiveEditable.value) return
  nodes.value = nodes.value.map((n, idx) => ({
    ...n,
    position: {
      x: 120 + (idx % 3) * 260,
      y: 60 + Math.floor(idx / 3) * 150,
    },
  }))
  window.setTimeout(() => void fitView({ padding: 0.2 }), 80)
}

function exportJsonFile() {
  const doc = serializeToDoc()
  const blob = new Blob([JSON.stringify(doc, null, 2)], { type: 'application/json;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${docTitle.value || 'flowchart'}.json`
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1500)
}

async function handleSave(forceOverwrite = false) {
  if (!effectiveEditable.value || saving.value) return
  saving.value = true
  try {
    const snapshot = serializeToDoc()
    const markdown = extractFlowchartMarkdown(snapshot, docTitle.value)
    const saved = await saveNodeDocument(props.kbId, props.nodeId, {
      title: docTitle.value,
      contentJson: snapshot as unknown as Record<string, unknown>,
      contentMarkdown: markdown,
      expectedVersion: forceOverwrite ? undefined : docVersion.value,
      changeSummary: forceOverwrite ? '流程图冲突后强制覆盖保存' : '流程图拓扑编辑保存',
      forceOverwrite,
    })
    docVersion.value = saved.version
    indexedChunks.value = saved.indexedChunks
    lastSavedAt.value = saved.updatedAt ? saved.updatedAt.replace('T', ' ').slice(0, 19) : '刚刚'
    conflictVisible.value = false
    ElMessage.success(
      saved.indexedChunks != null
        ? `已保存流程图 v${saved.version}，并同步 ${saved.indexedChunks} 条向量切片至 RAG`
        : `已保存流程图 v${saved.version}`,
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
      ElMessage.error('当前账号权限已变更为只读，无法保存修改')
    } else {
      ElMessage.error(extractApiError(err, '保存流程图失败'))
    }
  } finally {
    saving.value = false
  }
}

async function handleSaveAsTemplate() {
  try {
    const promptRes = await ElMessageBox.prompt(
      '将当前流程图拓扑另存为个人模板，后续可在新建文档中心一键复用。',
      '另存为个人流程图模板',
      {
        confirmButtonText: '保存模板',
        cancelButtonText: '取消',
        inputValue: `${docTitle.value || '流程图'} · 模板`,
      },
    )
    const name = (promptRes.value || '').trim()
    if (!name) return
    const snapshot = serializeToDoc()
    await createUserDocTemplate({
      docFormat: 'FLOWCHART',
      category: '我的模板',
      name,
      description: `由《${docTitle.value}》另存的个人流程图模板`,
      contentJson: snapshot as unknown as Record<string, unknown>,
      contentMarkdown: extractFlowchartMarkdown(snapshot, name),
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
    await ElMessageBox.confirm(`确认将流程图回滚到版本 v${ver.versionNo} 吗？`, '回滚确认', {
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
    hydrateFromDoc(normalizeFlowchartDoc(restored.contentJson, restored.title))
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

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  stopHeartbeat()
  void releaseNodeEditingHeartbeat(props.kbId, props.nodeId).catch(() => {})
})
</script>

<template>
  <div class="fc-editor-shell" :class="{ 'is-dark': isDark, 'is-compact': compact }">
    <header class="fc-toolbar">
      <div class="fc-tb-left">
        <span class="fc-badge">
          <DocTypeIcon doc-format="FLOWCHART" :size="15" />
          <span>自由流程图</span>
        </span>
        <span class="fc-ver">v{{ docVersion }}</span>
        <span v-if="!effectiveEditable" class="fc-ro-tag">只读</span>
        <span v-if="otherEditors.length > 0" class="fc-collab-tag">
          {{ otherEditors.map((e) => e.displayName).join('、') }} 正在编辑
        </span>
      </div>

      <div class="fc-tb-right">
        <template v-if="effectiveEditable">
          <button type="button" class="fc-btn" @click="addNode('start')">
            <Plus :size="12" />
            <span>起始</span>
          </button>
          <button type="button" class="fc-btn" @click="addNode('process')">
            <Plus :size="12" />
            <span>步骤</span>
          </button>
          <button type="button" class="fc-btn" @click="addNode('decision')">
            <Plus :size="12" />
            <span>判断</span>
          </button>
          <button type="button" class="fc-btn" @click="addNode('data')">
            <Plus :size="12" />
            <span>数据</span>
          </button>
          <button type="button" class="fc-btn" title="网格规整布局" @click="autoArrangeGrid">
            <LayoutGrid :size="13" />
          </button>
          <button
            v-if="selectedNode || selectedEdge"
            type="button"
            class="fc-btn is-danger"
            title="删除选中节点/连线"
            @click="deleteSelected"
          >
            <Trash2 :size="13" />
          </button>
          <span class="fc-sep" />
        </template>
        <button type="button" class="fc-btn" title="导出 JSON 拓扑" @click="exportJsonFile">
          <Download :size="13" />
          <span>JSON</span>
        </button>
        <button type="button" class="fc-btn" title="版本历史" @click="openVersionHistory">
          <History :size="13" />
        </button>
        <button v-if="effectiveEditable" type="button" class="fc-btn" title="另存为个人模板" @click="handleSaveAsTemplate">
          <BookmarkPlus :size="13" />
        </button>
        <button
          v-if="effectiveEditable"
          type="button"
          class="fc-btn is-primary"
          :disabled="saving"
          @click="handleSave(false)"
        >
          <Loader2 v-if="saving" :size="13" class="fc-spin" />
          <Save v-else :size="13" />
          <span>{{ saving ? '保存中...' : '保存并同步' }}</span>
        </button>
      </div>
    </header>

    <div class="fc-workspace">
      <div class="fc-canvas-wrap">
        <div v-if="loading" class="fc-overlay">
          <Loader2 :size="24" class="fc-spin" />
          <span>正在加载流程图画布...</span>
        </div>
        <div v-else-if="errorText" class="fc-overlay is-err">
          <AlertTriangle :size="24" />
          <span>{{ errorText }}</span>
          <button type="button" class="fc-btn" @click="loadDocument">
            <RefreshCw :size="13" />
            <span>重新加载</span>
          </button>
        </div>

        <VueFlow
          v-else
          :id="flowId"
          v-model:nodes="nodes"
          v-model:edges="edges"
          :nodes-draggable="effectiveEditable"
          :nodes-connectable="effectiveEditable"
          :elements-selectable="true"
          fit-view-on-init
          class="fc-vue-flow"
          @connect="handleConnect"
          @node-click="(evt) => { selectedNodeId = evt.node.id; selectedEdgeId = null }"
          @edge-click="(evt) => { selectedEdgeId = evt.edge.id; selectedNodeId = null }"
          @pane-click="() => { selectedNodeId = null; selectedEdgeId = null }"
        >
          <Background :pattern-color="isDark ? '#334155' : '#cbd5e1'" :gap="20" />
          <Controls />

          <template #node-smlos="{ data, selected }">
            <div
              class="fc-node-card"
              :class="[`kind-${data.kind || 'process'}`, `tone-${data.color || 'indigo'}`, { 'is-selected': selected }]"
            >
              <Handle type="target" :position="Position.Top" class="fc-handle" />
              <Handle type="target" :position="Position.Left" class="fc-handle" />
              <div class="fc-node-title">{{ data.label }}</div>
              <div v-if="data.description" class="fc-node-desc">{{ data.description }}</div>
              <Handle type="source" :position="Position.Bottom" class="fc-handle" />
              <Handle type="source" :position="Position.Right" class="fc-handle" />
            </div>
          </template>
        </VueFlow>
      </div>

      <!-- 右侧节点/连线属性编辑面板 -->
      <aside v-if="effectiveEditable && (selectedNode || selectedEdge)" class="fc-inspector">
        <template v-if="selectedNode">
          <div class="fc-ins-head">
            <strong>节点属性</strong>
            <button type="button" class="fc-btn is-danger" @click="deleteSelected">
              <Trash2 :size="12" />
              <span>删除</span>
            </button>
          </div>
          <label class="fc-field">
            <span>节点名称</span>
            <el-input v-model="selectedNode.data.label" size="small" maxlength="80" />
          </label>
          <label class="fc-field">
            <span>补充说明</span>
            <el-input v-model="selectedNode.data.description" type="textarea" :rows="3" size="small" maxlength="200" />
          </label>
          <label class="fc-field">
            <span>节点形态</span>
            <el-select v-model="selectedNode.data.kind" size="small" style="width: 100%">
              <el-option v-for="opt in KIND_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </label>
          <div class="fc-field">
            <span>主题配色</span>
            <div class="fc-color-dots">
              <button
                v-for="c in COLOR_OPTIONS"
                :key="c.value"
                type="button"
                class="fc-dot"
                :class="{ 'is-active': selectedNode.data.color === c.value }"
                :style="{ background: c.hex }"
                :title="c.label"
                @click="selectedNode.data.color = c.value"
              />
            </div>
          </div>
        </template>

        <template v-else-if="selectedEdge">
          <div class="fc-ins-head">
            <strong>连线属性</strong>
            <button type="button" class="fc-btn is-danger" @click="deleteSelected">
              <Trash2 :size="12" />
              <span>删除</span>
            </button>
          </div>
          <label class="fc-field">
            <span>连线条件标签</span>
            <el-input v-model="selectedEdge.label" size="small" maxlength="40" placeholder="如：是 / 否 / REST 请求" />
          </label>
          <label class="fc-field is-inline">
            <span>虚线流动动画</span>
            <el-switch v-model="selectedEdge.animated" size="small" />
          </label>
        </template>
      </aside>
    </div>

    <footer class="fc-footer">
      <span>提示：拖拽节点移动位置，从节点圆点拉线建立拓扑关系，点击节点或连线可在右侧编辑属性 · Ctrl+S 保存</span>
      <span class="fc-foot-status">
        <CheckCircle2 :size="12" class="is-ok" />
        <span>{{ nodes.length }} 节点 · {{ edges.length }} 连线</span>
        <span v-if="lastSavedAt">· {{ lastSavedAt }}</span>
      </span>
    </footer>

    <el-dialog v-model="conflictVisible" title="检测到协同编辑版本冲突（409）" width="460px">
      <p class="fc-dialog-hint">
        协作成员 <strong>{{ conflictEditorName }}</strong> 已保存了更新版本（v{{ conflictLatestVersion }}）。
      </p>
      <template #footer>
        <el-button @click="conflictVisible = false">取消</el-button>
        <el-button @click="conflictVisible = false; loadDocument()">加载最新版本</el-button>
        <el-button type="warning" @click="handleSave(true)">强制覆盖保存</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="versionsVisible" title="流程图版本历史" size="380px" destroy-on-close>
      <div v-loading="versionsLoading" class="fc-ver-list">
        <div v-if="versions.length === 0" class="fc-ver-empty">暂无历史版本快照</div>
        <div v-for="ver in versions" :key="ver.id" class="fc-ver-card">
          <div class="fc-ver-head">
            <strong>v{{ ver.versionNo }}</strong>
            <span>{{ ver.createdAt.replace('T', ' ').slice(0, 19) }}</span>
          </div>
          <p class="fc-ver-note">{{ ver.changeSummary || '常规保存' }} · {{ ver.editorDisplayName }}</p>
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
.fc-editor-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 540px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  overflow: hidden;
}

.fc-editor-shell.is-dark {
  background: #0f172a;
  border-color: rgba(148, 163, 184, 0.2);
}

.fc-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 12px;
  border-bottom: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.fc-editor-shell.is-dark .fc-toolbar {
  background: #111827;
  border-bottom-color: rgba(148, 163, 184, 0.16);
}

.fc-tb-left,
.fc-tb-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.fc-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 700;
  color: #0284c7;
  background: rgba(14, 165, 233, 0.14);
}

.fc-editor-shell.is-dark .fc-badge {
  color: #7dd3fc;
  background: rgba(14, 165, 233, 0.22);
}

.fc-ver {
  font-size: 11.5px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
}

.fc-ro-tag {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(245, 158, 11, 0.16);
  color: #d97706;
}

.fc-collab-tag {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(14, 165, 233, 0.16);
  color: #0284c7;
}

.fc-btn {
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

.fc-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.fc-btn.is-danger:hover {
  border-color: #ef4444;
  color: #ef4444;
}

.fc-btn.is-primary {
  background: linear-gradient(135deg, #0284c7, #4f46e5);
  border-color: transparent;
  color: #ffffff;
  font-weight: 600;
}

.fc-btn.is-primary:hover:not(:disabled) {
  color: #ffffff;
  filter: brightness(1.06);
}

.fc-sep {
  width: 1px;
  height: 16px;
  background: var(--color-border);
}

.fc-workspace {
  flex: 1;
  min-height: 440px;
  display: flex;
  overflow: hidden;
}

.fc-canvas-wrap {
  flex: 1;
  min-width: 0;
  position: relative;
  background: #f8fafc;
}

.fc-editor-shell.is-dark .fc-canvas-wrap {
  background: #0b1120;
}

.fc-vue-flow {
  width: 100%;
  height: 100%;
  min-height: 440px;
}

.fc-node-card {
  min-width: 175px;
  max-width: 240px;
  padding: 10px 14px;
  border-radius: 12px;
  background: #ffffff;
  border: 2px solid #6366f1;
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.08);
  text-align: center;
  color: #0f172a;
}

.fc-editor-shell.is-dark .fc-node-card {
  background: #1e293b;
  color: #f8fafc;
  box-shadow: 0 8px 22px rgba(2, 6, 23, 0.45);
}

.fc-node-card.kind-start,
.fc-node-card.kind-end {
  border-radius: 999px;
  padding: 10px 20px;
}

.fc-node-card.kind-decision {
  border-style: dashed;
  border-radius: 16px;
}

.fc-node-card.kind-data {
  border-left-width: 5px;
  border-right-width: 5px;
}

.fc-node-card.tone-indigo { border-color: #6366f1; }
.fc-node-card.tone-sky { border-color: #0ea5e9; }
.fc-node-card.tone-emerald { border-color: #10b981; }
.fc-node-card.tone-amber { border-color: #f59e0b; }
.fc-node-card.tone-violet { border-color: #8b5cf6; }
.fc-node-card.tone-rose { border-color: #f43f5e; }

.fc-node-card.is-selected {
  box-shadow: 0 0 0 3px rgba(99, 102, 241, 0.35), 0 8px 20px rgba(15, 23, 42, 0.14);
}

.fc-node-title {
  font-size: 13px;
  font-weight: 700;
  line-height: 1.35;
}

.fc-node-desc {
  margin-top: 4px;
  font-size: 11px;
  color: #64748b;
  line-height: 1.4;
}

.fc-editor-shell.is-dark .fc-node-desc {
  color: #94a3b8;
}

.fc-handle {
  width: 9px;
  height: 9px;
  background: #6366f1;
  border: 2px solid #ffffff;
}

.fc-inspector {
  width: 248px;
  flex-shrink: 0;
  padding: 12px;
  border-left: 1px solid var(--color-border);
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow-y: auto;
}

.fc-editor-shell.is-dark .fc-inspector {
  background: #111827;
  border-left-color: rgba(148, 163, 184, 0.16);
}

.fc-ins-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
}

.fc-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.fc-field.is-inline {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

.fc-color-dots {
  display: flex;
  gap: 8px;
}

.fc-dot {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  border: 2px solid transparent;
  cursor: pointer;
}

.fc-dot.is-active {
  box-shadow: 0 0 0 2px var(--color-surface), 0 0 0 4px #6366f1;
}

.fc-overlay {
  position: absolute;
  inset: 0;
  z-index: 10;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--color-text-secondary);
  font-size: 13px;
}

.fc-overlay.is-err {
  color: #ef4444;
}

.fc-footer {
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

.fc-editor-shell.is-dark .fc-footer {
  background: #111827;
  border-top-color: rgba(148, 163, 184, 0.16);
}

.fc-foot-status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.is-ok {
  color: #10b981;
}

.fc-spin {
  animation: fcSpin 1s linear infinite;
}

@keyframes fcSpin {
  to {
    transform: rotate(360deg);
  }
}

.fc-dialog-hint {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.fc-ver-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.fc-ver-empty {
  text-align: center;
  color: var(--color-text-muted);
  padding: 36px 12px;
}

.fc-ver-card {
  padding: 12px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.fc-ver-head {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  margin-bottom: 4px;
}

.fc-ver-note {
  margin: 0 0 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
</style>
