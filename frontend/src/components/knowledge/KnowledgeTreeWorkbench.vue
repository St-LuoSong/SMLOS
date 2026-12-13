<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type Node from 'element-plus/es/components/tree/src/model/node'
import type { NodeDropType } from 'element-plus/es/components/tree/src/tree.type'
import {
  BookOpen,
  Combine,
  Download,
  FilePenLine,
  FileText,
  FolderKanban,
  GripVertical,
  Layers,
  Loader2,
  MessageSquareText,
  Pencil,
  Plus,
  RefreshCw,
  Scissors,
  Search,
  ShieldCheck,
  Sparkles,
  Trash2,
  Wand2,
} from 'lucide-vue-next'
import TiptapNodeEditor from '@/components/knowledge/TiptapNodeEditor.vue'
import { extractApiError } from '@/services/http'
import {
  createKbNode,
  deleteKbNode,
  hydrateAuthorizedImagesInElement,
  mergeKbNodes,
  reorganizeKbNode,
  reorderKbNode,
  splitKbNode,
  triggerFileStage2Deepen,
  updateKbNode,
  type KbNodeItem,
  type KbSourceFileItem,
  type SplitSectionInput,
} from '@/services/knowledge'
import { renderSafeMarkdown } from '@/utils/markdown'

const props = withDefaults(
  defineProps<{
    kbId: string
    outlineTree: KbNodeItem[]
    files: KbSourceFileItem[]
    isDark: boolean
    canEdit?: boolean
  }>(),
  {
    canEdit: true,
  },
)

const emit = defineEmits<{
  (e: 'refresh'): void
  (e: 'ask-ai-node', nodeId: string): void
  (e: 'download-file', fileId: string, filename: string): void
  (e: 'preview-source', fileId: string, pageNo: number): void
  (e: 'switch-to-reader'): void
  (e: 'open-export'): void
}>()

const treeRef = ref<any>(null)
const docProseRef = ref<HTMLElement | null>(null)
const keyword = ref('')
const selectedNodeId = ref<string | null>(null)
const isDocEditing = ref(false)
const busy = ref(false)

// 多选合并模式
const mergeMode = ref(false)
const checkedMergeIds = ref<string[]>([])
const mergeDialogVisible = ref(false)
const mergeTitle = ref('')
const mergeNodeType = ref<'CHAPTER' | 'CONCEPT' | 'NOTE_DOC'>('CHAPTER')
const merging = ref(false)

// 新建 / 编辑节点弹窗
const upsertDialogVisible = ref(false)
const upsertMode = ref<'create' | 'edit'>('create')
const upsertParentId = ref<string | null>(null)
const upsertNodeId = ref<string | null>(null)
const upsertVersion = ref<number | undefined>(undefined)
const upsertForm = ref({
  title: '',
  nodeType: 'CONCEPT' as 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC',
  summary: '',
  contentMarkdown: '',
})
const savingNode = ref(false)

// 拆分节点弹窗
const splitDialogVisible = ref(false)
const splitTargetNode = ref<KbNodeItem | null>(null)
const splitMode = ref<'CHILDREN' | 'SIBLINGS'>('CHILDREN')
const splitAuto = ref(true)
const splitManualSections = ref<SplitSectionInput[]>([
  { title: '', contentMarkdown: '' },
  { title: '', contentMarkdown: '' },
])
const splitting = ref(false)

// 单节点 AI 重整弹窗
const reorgDialogVisible = ref(false)
const reorgInstruction = ref('')
const reorgSuggestChildren = ref(false)
const reorganizing = ref(false)

// 阶段 2 知识深化配置弹窗（支持超大文档页码范围确认）
const stage2DialogVisible = ref(false)
const stage2TargetFile = ref<KbSourceFileItem | null>(null)
const stage2PageStart = ref<number | undefined>(undefined)
const stage2PageEnd = ref<number | undefined>(undefined)
const stage2Instruction = ref('')
const triggeringStage2 = ref(false)

const awaitingStage2Files = computed(() =>
  props.files.filter(
    (f) =>
      f.stage1Status === 'COMPLETED' &&
      (f.stage2Status === 'AWAITING_CONFIRM' ||
        f.stage2Status === 'PENDING' ||
        f.stage2Status === 'FAILED'),
  ),
)

const extractingStage2Files = computed(() =>
  props.files.filter((f) => f.stage2Status === 'EXTRACTING'),
)

function findNode(nodes: KbNodeItem[], id: string | null): KbNodeItem | null {
  if (!id) return null
  for (const n of nodes) {
    if (n.id === id) return n
    if (n.children?.length) {
      const hit = findNode(n.children, id)
      if (hit) return hit
    }
  }
  return null
}

const selectedNode = computed<KbNodeItem | null>(() => {
  const hit = findNode(props.outlineTree, selectedNodeId.value)
  if (hit) return hit
  return props.outlineTree[0] || null
})

watch(
  () => props.outlineTree,
  (tree) => {
    if (tree.length === 0) {
      selectedNodeId.value = null
    } else if (!findNode(tree, selectedNodeId.value)) {
      selectedNodeId.value = tree[0].id
    }
  },
  { immediate: true },
)

watch(keyword, (val) => {
  treeRef.value?.filter(val)
})

function filterTreeNode(value: string, data: KbNodeItem): boolean {
  if (!value.trim()) return true
  const kw = value.trim().toLowerCase()
  return (
    data.title.toLowerCase().includes(kw) ||
    (data.summary || '').toLowerCase().includes(kw)
  )
}

function handleNodeClick(data: KbNodeItem) {
  if (selectedNodeId.value !== data.id) {
    isDocEditing.value = false
  }
  selectedNodeId.value = data.id
}

function handleCreatedCopy(newNodeId: string) {
  selectedNodeId.value = newNodeId
  isDocEditing.value = true
  emit('refresh')
}

watch(
  () => [selectedNode.value?.id, selectedNode.value?.contentMarkdown, isDocEditing.value],
  async () => {
    if (!isDocEditing.value) {
      await nextTick()
      await hydrateAuthorizedImagesInElement(docProseRef.value)
    }
  },
  { immediate: true },
)

function nodeTypeLabel(type: string): string {
  switch (type) {
    case 'CHAPTER':
      return '章节'
    case 'NOTE_DOC':
      return '笔记文档'
    default:
      return '知识点'
  }
}

/* ============================================================================
 * 拖拽跨级重排（对接 /nodes/reorder，含环路校验）
 * ============================================================================ */

async function handleNodeDrop(
  draggingNode: Node,
  dropNode: Node,
  dropType: NodeDropType,
) {
  const draggedData = draggingNode.data as KbNodeItem
  const targetData = dropNode.data as KbNodeItem
  let targetParentId: string = '0'
  let targetIndex = 0

  if (dropType === 'inner') {
    targetParentId = String(targetData.id)
    targetIndex = (targetData.children?.length || 1) - 1
  } else {
    targetParentId = targetData.parentId ? String(targetData.parentId) : '0'
    const parentData = dropNode.parent?.data
    const siblings: KbNodeItem[] = Array.isArray(parentData)
      ? parentData
      : (parentData?.children || [])
    const idx = siblings.findIndex((s) => s.id === draggedData.id)
    targetIndex = idx >= 0 ? idx : 0
  }

  busy.value = true
  try {
    await reorderKbNode(props.kbId, {
      nodeId: String(draggedData.id),
      targetParentId,
      targetIndex,
    })
    ElMessage.success(`已调整「${draggedData.title}」的目录位置`)
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '调整目录顺序失败'))
    emit('refresh')
  } finally {
    busy.value = false
  }
}

/* ============================================================================
 * 新建 / 编辑 / 删除节点
 * ============================================================================ */

function openCreateDialog(parentId: string | null = null) {
  upsertMode.value = 'create'
  upsertParentId.value = parentId
  upsertNodeId.value = null
  upsertVersion.value = undefined
  upsertForm.value = {
    title: '',
    nodeType: parentId ? 'CONCEPT' : 'CHAPTER',
    summary: '',
    contentMarkdown: '',
  }
  upsertDialogVisible.value = true
}

function openEditDialog(node: KbNodeItem) {
  upsertMode.value = 'edit'
  upsertParentId.value = node.parentId
  upsertNodeId.value = node.id
  upsertVersion.value = node.version
  upsertForm.value = {
    title: node.title,
    nodeType: (node.nodeType as 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC') || 'CONCEPT',
    summary: node.summary || '',
    contentMarkdown: node.contentMarkdown || '',
  }
  upsertDialogVisible.value = true
}

async function submitUpsertNode() {
  if (!upsertForm.value.title.trim()) {
    ElMessage.warning('请填写节点标题')
    return
  }
  savingNode.value = true
  try {
    if (upsertMode.value === 'create') {
      const created = await createKbNode(props.kbId, {
        parentId: upsertParentId.value ? String(upsertParentId.value) : '0',
        nodeType: upsertForm.value.nodeType,
        title: upsertForm.value.title.trim(),
        summary: upsertForm.value.summary.trim() || undefined,
        contentMarkdown: upsertForm.value.contentMarkdown || undefined,
      })
      selectedNodeId.value = created.id
      ElMessage.success(`已新建知识节点「${created.title}」`)
    } else if (upsertNodeId.value) {
      await updateKbNode(props.kbId, upsertNodeId.value, {
        title: upsertForm.value.title.trim(),
        nodeType: upsertForm.value.nodeType,
        summary: upsertForm.value.summary,
        contentMarkdown: upsertForm.value.contentMarkdown,
        expectedVersion: upsertVersion.value,
      })
      ElMessage.success('知识节点更新成功（已标记人工编辑保护）')
    }
    upsertDialogVisible.value = false
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存节点失败'))
  } finally {
    savingNode.value = false
  }
}

async function handleDeleteNode(node: KbNodeItem) {
  const hasChildren = Boolean(node.children && node.children.length > 0)
  try {
    await ElMessageBox.confirm(
      hasChildren
        ? `确定删除节点「${node.title}」及其下属 ${node.children.length} 个子节点吗？`
        : `确定删除知识节点「${node.title}」吗？`,
      '确认删除知识节点',
      {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'warning',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }

  busy.value = true
  try {
    const res = await deleteKbNode(props.kbId, node.id, true)
    ElMessage.success(`已移除 ${res.deletedCount} 个知识节点`)
    if (selectedNodeId.value === node.id) {
      selectedNodeId.value = null
    }
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '删除节点失败'))
  } finally {
    busy.value = false
  }
}

/* ============================================================================
 * 合并节点 & 拆分节点
 * ============================================================================ */

function toggleMergeMode() {
  mergeMode.value = !mergeMode.value
  checkedMergeIds.value = []
}

function handleTreeCheckChange() {
  const keys = (treeRef.value?.getCheckedKeys(false) as string[]) || []
  checkedMergeIds.value = keys
}

function openMergeDialog() {
  if (checkedMergeIds.value.length < 2) {
    ElMessage.warning('请至少勾选 2 个知识节点进行合并')
    return
  }
  const firstNode = findNode(props.outlineTree, checkedMergeIds.value[0])
  mergeTitle.value = firstNode ? `${firstNode.title}（整合）` : '合并知识点'
  mergeNodeType.value = 'CHAPTER'
  mergeDialogVisible.value = true
}

async function confirmMergeNodes() {
  if (checkedMergeIds.value.length < 2) return
  merging.value = true
  try {
    const merged = await mergeKbNodes(props.kbId, {
      nodeIds: checkedMergeIds.value.map((id) => String(id)),
      targetTitle: mergeTitle.value.trim() || undefined,
      targetNodeType: mergeNodeType.value,
    })
    mergeDialogVisible.value = false
    mergeMode.value = false
    checkedMergeIds.value = []
    selectedNodeId.value = merged.id
    ElMessage.success(`已合并为节点「${merged.title}」并保留全部原文锚点`)
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '合并节点失败'))
  } finally {
    merging.value = false
  }
}

function openSplitDialog(node: KbNodeItem) {
  splitTargetNode.value = node
  splitMode.value = 'CHILDREN'
  splitAuto.value = true
  splitManualSections.value = [
    { title: `${node.title} · 部分 1`, contentMarkdown: '' },
    { title: `${node.title} · 部分 2`, contentMarkdown: '' },
  ]
  splitDialogVisible.value = true
}

async function confirmSplitNode() {
  if (!splitTargetNode.value) return
  splitting.value = true
  try {
    const sections = splitAuto.value
      ? undefined
      : splitManualSections.value.filter((s) => s.title.trim())
    if (!splitAuto.value && (!sections || sections.length < 2)) {
      ElMessage.warning('手动拆分至少需要填写 2 个非空标题')
      return
    }
    const created = await splitKbNode(props.kbId, splitTargetNode.value.id, {
      mode: splitMode.value,
      sections,
    })
    splitDialogVisible.value = false
    ElMessage.success(`已成功拆分为 ${created.length} 个独立知识节点`)
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '拆分节点失败'))
  } finally {
    splitting.value = false
  }
}

/* ============================================================================
 * 单节点 AI 重整 & 阶段 2 知识深化触发
 * ============================================================================ */

function openReorgDialog() {
  reorgInstruction.value = ''
  reorgSuggestChildren.value = false
  reorgDialogVisible.value = true
}

async function confirmReorganizeNode() {
  if (!selectedNode.value) return
  reorganizing.value = true
  try {
    const res = await reorganizeKbNode(props.kbId, selectedNode.value.id, {
      instruction: reorgInstruction.value.trim() || undefined,
      suggestChildren: reorgSuggestChildren.value,
      applyImmediately: true,
    })
    reorgDialogVisible.value = false
    const modeLabel = res.mode === 'llm' ? 'AI 模型深度重整' : '本地结构化重整'
    const childNote =
      res.createdChildren.length > 0 ? `并拆出 ${res.createdChildren.length} 个子知识点` : ''
    ElMessage.success(`已完成${modeLabel}${childNote}`)
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '单节点重整失败'))
  } finally {
    reorganizing.value = false
  }
}

function openStage2Dialog(file: KbSourceFileItem) {
  stage2TargetFile.value = file
  stage2PageStart.value = 1
  stage2PageEnd.value = file.pageCount ? Math.min(file.pageCount, 80) : undefined
  stage2Instruction.value = ''
  stage2DialogVisible.value = true
}

async function confirmTriggerStage2() {
  if (!stage2TargetFile.value) return
  triggeringStage2.value = true
  try {
    await triggerFileStage2Deepen(props.kbId, stage2TargetFile.value.id, {
      pageStart: stage2PageStart.value ?? null,
      pageEnd: stage2PageEnd.value ?? null,
      customInstruction: stage2Instruction.value.trim() || undefined,
    })
    stage2DialogVisible.value = false
    ElMessage.success(`已启动「${stage2TargetFile.value.originalFilename}」阶段 2 知识深化任务`)
    emit('refresh')
  } catch (error) {
    ElMessage.error(extractApiError(error, '启动阶段 2 知识深化失败'))
  } finally {
    triggeringStage2.value = false
  }
}
</script>

<template>
  <div class="tree-workbench" :class="{ 'is-dark': isDark }" v-loading="busy">
    <!-- 顶部阶段 2 知识深化待确认 / 进行中提示横幅 -->
    <section
      v-if="awaitingStage2Files.length > 0 || extractingStage2Files.length > 0"
      class="stage2-banner"
    >
      <div v-if="extractingStage2Files.length > 0" class="s2-row is-running">
        <div class="s2-info">
          <Loader2 :size="15" class="spin-ic" />
          <span>
            正在执行阶段 2 知识深化抽取：
            <strong>{{ extractingStage2Files.map((f) => f.originalFilename).join('、') }}</strong>
          </span>
        </div>
        <span class="s2-hint">完成后将自动生成多级章节与知识点（人工编辑节点受保护）</span>
      </div>

      <div v-for="file in awaitingStage2Files" :key="file.id" class="s2-row">
        <div class="s2-info">
          <Sparkles :size="15" class="s2-sparkle" />
          <span>
            <strong>{{ file.originalFilename }}</strong>
            <template v-if="file.pageCount">（{{ file.pageCount }} 页）</template>
            {{
              file.stage2Status === 'AWAITING_CONFIRM'
                ? '为大体积文档，已可检索问答；请选择章节页码范围后确认启动阶段 2 知识深化'
                : file.stage2Status === 'FAILED'
                  ? '上次阶段 2 知识深化异常，可重新触发深化抽取'
                  : '已完成阶段 1 解析，可一键启动阶段 2 AI 知识体系深化'
            }}
          </span>
        </div>
        <button v-if="canEdit" type="button" class="s2-action-btn" @click="openStage2Dialog(file)">
          <Wand2 :size="13" />
          <span>{{
            file.stage2Status === 'AWAITING_CONFIRM' ? '选择页码范围并深化' : '启动阶段 2 深化'
          }}</span>
        </button>
      </div>
    </section>

    <div class="tw-split-grid">
      <!-- 左栏：多级可拖拽知识目录树 -->
      <aside class="tw-sidebar">
        <div class="tw-sidebar-head">
          <div class="tw-search-box">
            <Search :size="13" class="tw-search-ic" />
            <input
              v-model="keyword"
              type="text"
              class="tw-search-input"
              placeholder="筛选目录节点..."
            />
          </div>

          <div class="tw-tool-row">
            <button v-if="canEdit" type="button" class="tw-mini-btn is-primary" @click="openCreateDialog(null)">
              <Plus :size="12" />
              <span>新建</span>
            </button>
            <button
              v-if="canEdit"
              type="button"
              class="tw-mini-btn"
              :class="{ 'is-active': mergeMode }"
              @click="toggleMergeMode"
            >
              <Combine :size="12" />
              <span>{{ mergeMode ? '退出合并' : '合并节点' }}</span>
            </button>
            <button
              type="button"
              class="tw-mini-btn"
              title="多节点整合导出 DOCX/PDF/PPTX/MD"
              @click="emit('open-export')"
            >
              <Download :size="12" />
              <span>整合导出</span>
            </button>
            <button type="button" class="tw-icon-btn" title="刷新目录树" @click="emit('refresh')">
              <RefreshCw :size="13" />
            </button>
          </div>

          <div v-if="mergeMode" class="tw-merge-bar">
            <span>已勾选 {{ checkedMergeIds.length }} 个节点</span>
            <button
              type="button"
              class="tw-merge-go-btn"
              :disabled="checkedMergeIds.length < 2"
              @click="openMergeDialog"
            >
              确认合并
            </button>
          </div>
          <div v-else class="tw-drag-tip">
            <GripVertical :size="12" />
            <span>{{ canEdit ? '支持直接拖拽节点调整多级归属与排序' : '当前为只读权限，可浏览目录与发起 AI 问答' }}</span>
          </div>
        </div>

        <div class="tw-tree-scroll">
          <div v-if="outlineTree.length === 0" class="tw-empty">
            <FolderKanban :size="28" class="empty-ic" />
            <p>暂无结构化知识节点</p>
            <span>可先触发上方文档的阶段 2 深化，或点击「新建」手动搭建课程目录。</span>
          </div>

          <el-tree
            v-else
            ref="treeRef"
            :data="outlineTree"
            node-key="id"
            :props="{ label: 'title', children: 'children' }"
            default-expand-all
            highlight-current
            :current-node-key="selectedNode?.id"
            :expand-on-click-node="false"
            :draggable="Boolean(canEdit) && !mergeMode"
            :show-checkbox="Boolean(canEdit) && mergeMode"
            :check-strictly="true"
            :filter-node-method="filterTreeNode"
            class="tw-el-tree"
            @node-click="handleNodeClick"
            @node-drop="handleNodeDrop"
            @check-change="handleTreeCheckChange"
          >
            <template #default="{ data }">
              <div class="tw-node-row">
                <span
                  class="tw-node-dot"
                  :class="
                    data.nodeType === 'CHAPTER'
                      ? 'is-chapter'
                      : data.nodeType === 'NOTE_DOC'
                        ? 'is-note'
                        : 'is-concept'
                  "
                />
                <span class="tw-node-title" :title="data.title">{{ data.title }}</span>
                <ShieldCheck
                  v-if="data.userEdited"
                  :size="12"
                  class="tw-protected-ic"
                  title="人工已编辑保护"
                />
                <span v-if="canEdit && !mergeMode" class="tw-node-hover-acts" @click.stop>
                  <button
                    type="button"
                    class="tw-hover-ic"
                    title="新建子节点"
                    @click="openCreateDialog(data.id)"
                  >
                    <Plus :size="12" />
                  </button>
                  <button
                    type="button"
                    class="tw-hover-ic"
                    title="编辑节点"
                    @click="openEditDialog(data)"
                  >
                    <Pencil :size="11" />
                  </button>
                  <button
                    type="button"
                    class="tw-hover-ic is-danger"
                    title="删除节点"
                    @click="handleDeleteNode(data)"
                  >
                    <Trash2 :size="11" />
                  </button>
                </span>
              </div>
            </template>
          </el-tree>
        </div>
      </aside>

      <!-- 右栏：节点深度详情、Tiptap+MathLive 在线文档编辑、单节点 AI 重整与原文锚点回溯 -->
      <main class="tw-detail-pane" :class="{ 'is-editing': isDocEditing }">
        <TiptapNodeEditor
          v-if="selectedNode && isDocEditing"
          :kb-id="kbId"
          :node-id="selectedNode.id"
          :is-dark="isDark"
          :can-edit="canEdit"
          @close="isDocEditing = false"
          @saved="emit('refresh')"
          @created-copy="handleCreatedCopy"
        />

        <template v-else-if="selectedNode">
          <div class="tw-detail-header">
            <div class="tw-detail-title-col">
              <div class="tw-badges">
                <span class="tw-type-pill" :class="`type-${selectedNode.nodeType.toLowerCase()}`">
                  {{ nodeTypeLabel(selectedNode.nodeType) }}
                </span>
                <span class="tw-ver-pill">v{{ selectedNode.version }}</span>
                <span v-if="selectedNode.userEdited" class="tw-protect-pill">
                  <ShieldCheck :size="11" />
                  人工编辑保护
                </span>
                <span v-if="selectedNode.sourceFileRemoved" class="tw-warn-pill">
                  关联原件已移除
                </span>
              </div>
              <h3>{{ selectedNode.title }}</h3>
            </div>

            <div class="tw-detail-actions">
              <button
                v-if="
                  canEdit &&
                  (selectedNode.assetOrigin === 'NATIVE' ||
                    (selectedNode.assetOrigin == null && selectedNode.userEdited))
                "
                type="button"
                class="tw-act-btn is-doc-edit"
                @click="isDocEditing = true"
              >
                <FilePenLine :size="13" />
                <span>在线文档编辑</span>
              </button>
              <button
                v-else-if="selectedNode.sourceAnchors?.[0]?.fileId"
                type="button"
                class="tw-act-btn is-doc-edit"
                title="上传原件解析节点为只读；点击进入原件高保真预览窗"
                @click="
                  emit(
                    'preview-source',
                    selectedNode.sourceAnchors[0].fileId,
                    selectedNode.sourceAnchors[0].pageNo || 1,
                  )
                "
              >
                <FileText :size="13" />
                <span>预览原件（只读）</span>
              </button>
              <button v-if="canEdit" type="button" class="tw-act-btn is-ai" @click="openReorgDialog">
                <Sparkles :size="13" />
                <span>AI 重整本节</span>
              </button>
              <button v-if="canEdit" type="button" class="tw-act-btn" @click="openEditDialog(selectedNode)">
                <Pencil :size="13" />
                <span>属性</span>
              </button>
              <button v-if="canEdit" type="button" class="tw-act-btn" @click="openSplitDialog(selectedNode)">
                <Scissors :size="13" />
                <span>拆分</span>
              </button>
              <button
                type="button"
                class="tw-act-btn"
                @click="emit('ask-ai-node', selectedNode.id)"
              >
                <MessageSquareText :size="13" />
                <span>问 AI</span>
              </button>
              <button
                v-if="canEdit"
                type="button"
                class="tw-act-btn is-danger"
                @click="handleDeleteNode(selectedNode)"
              >
                <Trash2 :size="13" />
              </button>
            </div>
          </div>

          <!-- 原文来源锚点回溯 -->
          <div v-if="selectedNode.sourceAnchors.length > 0" class="tw-anchors-strip">
            <span class="tw-anchor-lbl">原文溯源：</span>
            <div class="tw-anchor-chips">
              <button
                v-for="(anc, idx) in selectedNode.sourceAnchors"
                :key="`${anc.fileId}-${idx}`"
                type="button"
                class="tw-anchor-chip"
                :disabled="selectedNode.sourceFileRemoved || !anc.fileId"
                title="点击在原件预览窗定位到对应页码"
                @click="emit('preview-source', anc.fileId, anc.pageNo || 1)"
              >
                <FileText :size="12" />
                <span>{{ anc.filename || '原始文档' }}</span>
                <small v-if="anc.locationLabel || anc.pageNo">
                  · {{ anc.locationLabel || `第 ${anc.pageNo} 页` }}
                </small>
              </button>
              <button type="button" class="tw-stream-link" @click="emit('switch-to-reader')">
                <Layers :size="12" />
                <span>切至原文连续流</span>
              </button>
            </div>
          </div>

          <!-- 节点摘要卡片 -->
          <div v-if="selectedNode.summary" class="tw-summary-card">
            <div class="tw-summary-lbl">核心摘要</div>
            <p>{{ selectedNode.summary }}</p>
          </div>

          <!-- 节点正文渲染（支持双击进入 Tiptap+MathLive 编辑态） -->
          <div class="tw-content-scroll" @dblclick="canEdit && (isDocEditing = true)">
            <div
              v-if="selectedNode.contentMarkdown"
              ref="docProseRef"
              class="tw-markdown-prose"
              :title="canEdit ? '双击正文快速进入 Tiptap + MathLive 在线编辑' : '只读预览'"
              v-html="renderSafeMarkdown(selectedNode.contentMarkdown, false)"
            />
            <div v-else class="tw-no-body">
              该节点暂无详细正文，可点击右上角「在线文档编辑」使用 Tiptap + MathLive 编写笔记，或点击「AI 重整本节」自动提炼。
            </div>

            <!-- 下属子节点卡片列表 -->
            <div v-if="selectedNode.children && selectedNode.children.length > 0" class="tw-children-sec">
              <div class="tw-children-head">
                <span>下属知识节点（{{ selectedNode.children.length }}）</span>
                <button
                  v-if="canEdit"
                  type="button"
                  class="tw-stream-link"
                  @click="openCreateDialog(selectedNode.id)"
                >
                  + 添加子节点
                </button>
              </div>
              <div class="tw-children-grid">
                <button
                  v-for="ch in selectedNode.children"
                  :key="ch.id"
                  type="button"
                  class="tw-child-card"
                  @click="selectedNodeId = ch.id"
                >
                  <div class="tw-child-title">{{ ch.title }}</div>
                  <p class="tw-child-sum">{{ ch.summary || '点击查看节点详情' }}</p>
                </button>
              </div>
            </div>
          </div>
        </template>

        <div v-else class="tw-detail-empty">
          <BookOpen :size="34" class="empty-ic" />
          <h4>从左侧选择知识节点开始整理</h4>
          <p>支持多级目录拖拽重排、多节点合并、单节点拆分与 AI 深化重整，人工编辑成果自动受保护。</p>
        </div>
      </main>
    </div>

    <!-- 弹窗 1：新建 / 编辑知识节点 -->
    <el-dialog
      v-model="upsertDialogVisible"
      :title="upsertMode === 'create' ? '新建知识节点' : '编辑知识节点'"
      width="620px"
    >
      <el-form label-position="top">
        <div class="form-row-2">
          <el-form-item label="节点标题 *" style="flex: 1">
            <el-input v-model="upsertForm.title" placeholder="例如：第 4 章 TCP 拥塞控制" />
          </el-form-item>
          <el-form-item label="节点类型" style="width: 150px">
            <el-select v-model="upsertForm.nodeType" style="width: 100%">
              <el-option label="章节 (CHAPTER)" value="CHAPTER" />
              <el-option label="知识点 (CONCEPT)" value="CONCEPT" />
              <el-option label="笔记文档 (NOTE_DOC)" value="NOTE_DOC" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="核心摘要">
          <el-input
            v-model="upsertForm.summary"
            type="textarea"
            :rows="2"
            placeholder="简明概括本节核心定义、考点或关键词..."
          />
        </el-form-item>
        <el-form-item label="正文内容（Markdown / LaTeX）">
          <el-input
            v-model="upsertForm.contentMarkdown"
            type="textarea"
            :rows="8"
            placeholder="支持 Markdown 标题、列表、代码块、表格与 $公式$..."
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="upsertDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingNode" @click="submitUpsertNode">保存节点</el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 2：合并多个知识节点 -->
    <el-dialog v-model="mergeDialogVisible" title="合并多个知识节点" width="480px">
      <p class="dialog-tip">
        将合并已勾选的 <strong>{{ checkedMergeIds.length }}</strong> 个节点：正文与摘要将按顺序整合，所有原文页码锚点自动去重合并，下属子节点平滑迁移至目标节点下。
      </p>
      <el-form label-position="top">
        <el-form-item label="合并后节点标题">
          <el-input v-model="mergeTitle" placeholder="输入合并后的新标题" />
        </el-form-item>
        <el-form-item label="合并后类型">
          <el-select v-model="mergeNodeType" style="width: 100%">
            <el-option label="章节 (CHAPTER)" value="CHAPTER" />
            <el-option label="知识点 (CONCEPT)" value="CONCEPT" />
            <el-option label="笔记文档 (NOTE_DOC)" value="NOTE_DOC" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="mergeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="merging" @click="confirmMergeNodes">确认合并</el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 3：拆分知识节点 -->
    <el-dialog v-model="splitDialogVisible" title="拆分知识节点" width="580px">
      <el-form label-position="top">
        <el-form-item label="拆分后放置位置">
          <el-radio-group v-model="splitMode">
            <el-radio value="CHILDREN">作为当前节点的子节点（推荐）</el-radio>
            <el-radio value="SIBLINGS">作为同级并列节点</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="拆分方式">
          <el-switch
            v-model="splitAuto"
            active-text="自动按 Markdown 标题或段落拆分"
            inactive-text="自定义手动填写拆分子项"
          />
        </el-form-item>
        <div v-if="!splitAuto" class="manual-split-list">
          <div v-for="(sec, idx) in splitManualSections" :key="idx" class="manual-split-item">
            <el-input v-model="sec.title" size="small" :placeholder="`子项 ${idx + 1} 标题`" />
            <el-input
              v-model="sec.contentMarkdown"
              type="textarea"
              :rows="2"
              size="small"
              placeholder="子项正文摘要（可选）"
            />
          </div>
          <el-button
            size="small"
            plain
            @click="splitManualSections.push({ title: '', contentMarkdown: '' })"
          >
            + 增加拆分项
          </el-button>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="splitDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="splitting" @click="confirmSplitNode">开始拆分</el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 4：AI 单节点重整 -->
    <el-dialog v-model="reorgDialogVisible" title="AI 单节点重新整理" width="500px">
      <p class="dialog-tip">
        将结合知识库原文上下文，对「<strong>{{ selectedNode?.title }}</strong>」重新梳理摘要、关键术语与结构化笔记（未配置外部对话模型时自动使用本地结构化重整）。
      </p>
      <el-form label-position="top">
        <el-form-item label="补充整理指令（可选）">
          <el-input
            v-model="reorgInstruction"
            type="textarea"
            :rows="3"
            placeholder="例如：侧重期末计算题推导公式、补充易错点对比..."
          />
        </el-form-item>
        <el-checkbox v-model="reorgSuggestChildren">
          同时智能拆解并生成 2~4 个细分知识子节点
        </el-checkbox>
      </el-form>
      <template #footer>
        <el-button @click="reorgDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="reorganizing" @click="confirmReorganizeNode">
          开始重整
        </el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 5：阶段 2 知识深化范围确认 -->
    <el-dialog v-model="stage2DialogVisible" title="配置阶段 2 知识深化范围" width="520px">
      <p class="dialog-tip">
        目标文档：<strong>{{ stage2TargetFile?.originalFilename }}</strong>
        <template v-if="stage2TargetFile?.pageCount">（共 {{ stage2TargetFile.pageCount }} 页）</template>
        。系统将自动过滤 PDF 目录页，提炼多级章节与知识点并保护已人工编辑的节点。
      </p>
      <el-form label-position="top">
        <div class="form-row-2">
          <el-form-item label="起始页码（留空从头开始）" style="flex: 1">
            <el-input-number
              v-model="stage2PageStart"
              :min="1"
              :max="stage2TargetFile?.pageCount || 5000"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="结束页码（留空至文末）" style="flex: 1">
            <el-input-number
              v-model="stage2PageEnd"
              :min="1"
              :max="stage2TargetFile?.pageCount || 5000"
              style="width: 100%"
            />
          </el-form-item>
        </div>
        <el-form-item label="深化抽取重点（可选）">
          <el-input
            v-model="stage2Instruction"
            type="textarea"
            :rows="2"
            placeholder="例如：重点提炼算法伪代码、定理条件与高频考研考点"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="stage2DialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="triggeringStage2" @click="confirmTriggerStage2">
          确认启动阶段 2 深化
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.tree-workbench {
  display: flex;
  flex-direction: column;
  min-height: 660px;
}

.stage2-banner {
  padding: 12px 18px;
  border-bottom: 1px solid var(--color-border);
  background: linear-gradient(125deg, rgba(79, 110, 247, 0.06), rgba(245, 158, 11, 0.08));
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tree-workbench.is-dark .stage2-banner {
  background: linear-gradient(125deg, rgba(99, 102, 241, 0.14), rgba(245, 158, 11, 0.1));
  border-bottom-color: rgba(148, 163, 184, 0.16);
}

.s2-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.s2-info {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--color-text);
}

.s2-sparkle {
  color: #f59e0b;
  flex-shrink: 0;
}

.s2-hint {
  font-size: 12px;
  color: var(--color-text-muted);
}

.s2-action-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 12px;
  border-radius: 999px;
  border: none;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.tw-split-grid {
  display: grid;
  grid-template-columns: 320px minmax(0, 1fr);
  flex: 1;
}

.tw-sidebar {
  border-right: 1px solid var(--color-border);
  background: #fafbff;
  display: flex;
  flex-direction: column;
}

.tree-workbench.is-dark .tw-sidebar {
  background: #0b1120;
  border-right-color: rgba(148, 163, 184, 0.14);
}

.tw-sidebar-head {
  padding: 12px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tree-workbench.is-dark .tw-sidebar-head {
  border-bottom-color: rgba(148, 163, 184, 0.12);
}

.tw-search-box {
  position: relative;
  display: flex;
  align-items: center;
}

.tw-search-ic {
  position: absolute;
  left: 10px;
  color: var(--color-text-muted);
}

.tw-search-input {
  width: 100%;
  height: 32px;
  padding: 0 10px 0 30px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12.5px;
  outline: none;
}

.tree-workbench.is-dark .tw-search-input {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.2);
}

.tw-tool-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.tw-mini-btn {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 28px;
  padding: 0 8px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.tw-mini-btn.is-primary {
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  border-color: transparent;
  color: #ffffff;
}

.tw-mini-btn.is-active {
  border-color: #4f6ef7;
  background: rgba(79, 110, 247, 0.14);
  color: #4f6ef7;
}

.tw-icon-btn {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.tw-merge-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 9px;
  border-radius: 8px;
  background: rgba(79, 110, 247, 0.1);
  border: 1px solid rgba(79, 110, 247, 0.28);
  font-size: 12px;
  font-weight: 600;
  color: var(--color-primary);
}

.tw-merge-go-btn {
  height: 24px;
  padding: 0 10px;
  border-radius: 6px;
  border: none;
  background: #4f6ef7;
  color: #ffffff;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.tw-merge-go-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.tw-drag-tip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--color-text-muted);
}

.tw-tree-scroll {
  flex: 1;
  overflow-y: auto;
  max-height: 600px;
  padding: 8px 6px;
}

.tw-el-tree {
  background: transparent;
}

.tw-node-row {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  min-width: 0;
  padding-right: 4px;
}

.tw-node-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.tw-node-dot.is-chapter {
  background: #4f6ef7;
}
.tw-node-dot.is-concept {
  background: #10b981;
}
.tw-node-dot.is-note {
  background: #8b5cf6;
}

.tw-node-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  color: var(--color-text);
}

.tw-protected-ic {
  color: #10b981;
  flex-shrink: 0;
}

.tw-node-hover-acts {
  display: none;
  align-items: center;
  gap: 2px;
}

.tw-node-row:hover .tw-node-hover-acts {
  display: inline-flex;
}

.tw-hover-ic {
  width: 20px;
  height: 20px;
  border-radius: 5px;
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.tw-hover-ic:hover {
  background: var(--color-hover);
  color: var(--color-primary);
}

.tw-hover-ic.is-danger:hover {
  color: #ef4444;
}

/* 右栏详情 */
.tw-detail-pane {
  padding: 18px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.tw-detail-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--color-border);
}

.tw-badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}

.tw-type-pill,
.tw-ver-pill,
.tw-protect-pill,
.tw-warn-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
}

.tw-type-pill.type-chapter {
  background: rgba(79, 110, 247, 0.14);
  color: #4f6ef7;
}
.tw-type-pill.type-concept {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.tw-type-pill.type-note_doc {
  background: rgba(139, 92, 246, 0.14);
  color: #7c3aed;
}

.tw-ver-pill {
  font-family: var(--font-mono);
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}

.tw-protect-pill {
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
}

.tw-warn-pill {
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.tw-detail-title-col h3 {
  margin: 0;
  font-size: 19px;
  font-weight: 700;
  color: var(--color-text);
}

.tw-detail-actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.tw-act-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 31px;
  padding: 0 11px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.tw-act-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.tw-act-btn.is-doc-edit {
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  border-color: transparent;
  color: #ffffff;
}

.tw-act-btn.is-doc-edit:hover {
  opacity: 0.92;
  color: #ffffff;
}

.tw-detail-pane.is-editing {
  padding: 0;
  background: transparent;
  border: none;
  box-shadow: none;
}

.tw-markdown-prose :deep(.md-img-figure) {
  margin: 14px 0;
  text-align: center;
}

.tw-markdown-prose :deep(.md-img-asset) {
  max-width: 100%;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.25);
}

.tw-markdown-prose :deep(figcaption) {
  margin-top: 6px;
  font-size: 12px;
  color: #64748b;
}

.tw-act-btn.is-ai {
  border: none;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
}

.tw-act-btn.is-danger:hover {
  border-color: #ef4444;
  color: #ef4444;
}

.tw-anchors-strip {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 9px 12px;
  border-radius: 10px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.tw-anchor-lbl {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.tw-anchor-chips {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.tw-anchor-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 10px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-primary);
  font-size: 12px;
  cursor: pointer;
}

.tw-anchor-chip:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.tw-stream-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  color: #4f6ef7;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.tw-summary-card {
  padding: 12px 15px;
  border-radius: 12px;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.06), rgba(124, 77, 255, 0.06));
  border: 1px solid rgba(99, 102, 241, 0.24);
}

.tw-summary-lbl {
  font-size: 11.5px;
  font-weight: 700;
  color: #4f6ef7;
  margin-bottom: 4px;
}

.tw-summary-card p {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text);
}

.tw-content-scroll {
  flex: 1;
  overflow-y: auto;
  max-height: 480px;
}

.tw-markdown-prose {
  font-size: 15px;
  line-height: 1.78;
  color: var(--color-text);
}

.tw-markdown-prose :deep(p) {
  margin: 0 0 10px;
}

.tw-markdown-prose :deep(blockquote) {
  margin: 10px 0;
  padding: 8px 14px;
  border-left: 3px solid #4f6ef7;
  background: var(--color-surface-soft);
  border-radius: 0 8px 8px 0;
}

.tw-no-body {
  padding: 28px 16px;
  text-align: center;
  font-size: 13px;
  color: var(--color-text-muted);
}

.tw-children-sec {
  margin-top: 22px;
  padding-top: 14px;
  border-top: 1px dashed var(--color-border);
}

.tw-children-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 700;
  color: var(--color-text);
}

.tw-children-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 10px;
}

.tw-child-card {
  padding: 11px 13px;
  border-radius: 11px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, transform 0.15s ease;
}

.tw-child-card:hover {
  border-color: #4f6ef7;
  transform: translateY(-1px);
}

.tw-child-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--color-text);
  margin-bottom: 4px;
}

.tw-child-sum {
  margin: 0;
  font-size: 12px;
  color: var(--color-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.tw-empty,
.tw-detail-empty {
  padding: 52px 20px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: var(--color-text-secondary);
}

.tw-empty .empty-ic,
.tw-detail-empty .empty-ic {
  color: var(--color-text-muted);
}

.tw-empty p,
.tw-detail-empty h4 {
  margin: 0;
  color: var(--color-text);
}

.form-row-2 {
  display: flex;
  gap: 12px;
}

.dialog-tip {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

.manual-split-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.manual-split-item {
  padding: 10px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.spin-ic {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 960px) {
  .tw-split-grid {
    grid-template-columns: 1fr;
  }
  .tw-sidebar {
    border-right: none;
    border-bottom: 1px solid var(--color-border);
  }
}
</style>
