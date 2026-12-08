<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  ArrowLeft,
  BookOpen,
  Clock,
  Download,
  FileSpreadsheet,
  FileText,
  FolderTree,
  Image as ImageIcon,
  MessageSquareText,
  Presentation,
  RefreshCw,
  Search,
  Sparkles,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  deleteKbSourceFile,
  downloadKbSourceFile,
  fetchKbOutline,
  fetchKbSourceFiles,
  fetchKnowledgeBaseDetail,
  uploadKbSourceFiles,
  type KbNodeItem,
  type KbSourceFileItem,
  type KnowledgeBaseItem,
} from '@/services/knowledge'
import {
  subscribeTaskStream,
  triggerFileStage1Parse,
  type AsyncTaskItem,
} from '@/services/tasks'
import { renderSafeMarkdown } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()

const kbId = computed(() => String(route.params.kbId || ''))
const loading = ref(false)
const kb = ref<KnowledgeBaseItem | null>(null)
const files = ref<KbSourceFileItem[]>([])

// 基础知识目录浏览（TASK-009）
const activeTab = ref<'outline' | 'files'>('outline')
const outlineLoading = ref(false)
const outlineKeyword = ref('')
const outlineTree = ref<KbNodeItem[]>([])
const outlineTotal = ref(0)
const selectedNode = ref<KbNodeItem | null>(null)
const renderedNodeHtml = computed(() => {
  const md = selectedNode.value?.contentMarkdown || selectedNode.value?.summary || ''
  return renderSafeMarkdown(md, false)
})

// 拖拽批量上传
const fileInputRef = ref<HTMLInputElement | null>(null)
const isDragging = ref(false)
const uploading = ref(false)
const uploadPercent = ref(0)
const autoStage2 = ref(true)
const downloadingId = ref<string | null>(null)
const reparsingId = ref<string | null>(null)
const activeTasks = ref<Record<string, AsyncTaskItem>>({})
let unsubscribeTasks: (() => void) | null = null

const activeTaskList = computed(() =>
  Object.values(activeTasks.value).filter(
    (t) => t.status === 'QUEUED' || t.status === 'RUNNING',
  ),
)

// 删除二次确认弹窗（REQ-003 2.5 一致性策略）
const deleteDialogVisible = ref(false)
const pendingDeleteFile = ref<KbSourceFileItem | null>(null)
const deleteUneditedNodes = ref(false)
const deletingFile = ref(false)

const acceptAttr =
  '.pdf,.doc,.docx,.txt,.md,.rtf,.xls,.xlsx,.csv,.ppt,.pptx,.png,.jpg,.jpeg,.webp'

function formatSize(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB']
  let val = bytes
  let idx = 0
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024
    idx++
  }
  return `${val.toFixed(idx === 0 ? 0 : 1)} ${units[idx]}`
}

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 19)
}

function stage1Label(status: string): { text: string; type: 'info' | 'warning' | 'success' | 'danger' | 'primary' } {
  switch (status) {
    case 'UPLOADED':
      return { text: '已留存原件（待解析）', type: 'primary' }
    case 'QUEUED':
      return { text: '排队中', type: 'info' }
    case 'PARSING':
      return { text: '解析中', type: 'warning' }
    case 'INDEXING':
      return { text: '向量索引中', type: 'warning' }
    case 'COMPLETED':
      return { text: '可检索问答', type: 'success' }
    case 'FAILED':
      return { text: '解析失败', type: 'danger' }
    default:
      return { text: status, type: 'info' }
  }
}

function stage2Label(status: string): string {
  switch (status) {
    case 'PENDING':
      return '待深化提取'
    case 'AWAITING_CONFIRM':
      return '待确认章节'
    case 'EXTRACTING':
      return '知识提取中'
    case 'COMPLETED':
      return '已完成深化'
    case 'SKIPPED':
      return '已跳过阶段 2'
    case 'FAILED':
      return '深化失败'
    default:
      return status
  }
}

function getExtIcon(ext: string) {
  const lower = ext.toLowerCase()
  if (['png', 'jpg', 'jpeg', 'webp'].includes(lower)) return ImageIcon
  if (['xls', 'xlsx', 'csv'].includes(lower)) return FileSpreadsheet
  if (['ppt', 'pptx'].includes(lower)) return Presentation
  return FileText
}

async function loadData() {
  if (!kbId.value) return
  loading.value = true
  try {
    const [detail, fileList, outline] = await Promise.all([
      fetchKnowledgeBaseDetail(kbId.value),
      fetchKbSourceFiles(kbId.value),
      fetchKbOutline(kbId.value, outlineKeyword.value.trim() || undefined),
    ])
    kb.value = detail
    files.value = fileList
    outlineTree.value = outline.tree
    outlineTotal.value = outline.totalNodes
    syncSelectedNode(outline.tree)
    // 如果还没有解析出任何目录节点但有待上传区域，首次默认切到原件页方便上传
    if (outline.totalNodes === 0 && fileList.length === 0) {
      activeTab.value = 'files'
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载知识库详情失败'))
  } finally {
    loading.value = false
  }
}

async function loadOutlineOnly() {
  if (!kbId.value) return
  outlineLoading.value = true
  try {
    const outline = await fetchKbOutline(kbId.value, outlineKeyword.value.trim() || undefined)
    outlineTree.value = outline.tree
    outlineTotal.value = outline.totalNodes
    syncSelectedNode(outline.tree)
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载知识目录失败'))
  } finally {
    outlineLoading.value = false
  }
}

function findNodeInTree(nodes: KbNodeItem[], targetId: string): KbNodeItem | null {
  for (const n of nodes) {
    if (n.id === targetId) return n
    if (n.children && n.children.length > 0) {
      const found = findNodeInTree(n.children, targetId)
      if (found) return found
    }
  }
  return null
}

function syncSelectedNode(tree: KbNodeItem[]) {
  if (tree.length === 0) {
    selectedNode.value = null
    return
  }
  if (selectedNode.value) {
    const stillExists = findNodeInTree(tree, selectedNode.value.id)
    if (stillExists) {
      selectedNode.value = stillExists
      return
    }
  }
  selectedNode.value = tree[0] || null
}

function handleNodeClick(data: KbNodeItem) {
  selectedNode.value = data
}

function askAiAboutKb(nodeId?: string) {
  const query: Record<string, string> = { kbId: kbId.value }
  if (nodeId) {
    query.kbNodeId = nodeId
  }
  router.push({ name: 'assistant', query })
}

async function handleDownloadByFileId(fileId: string, filename: string) {
  if (!fileId) return
  downloadingId.value = fileId
  try {
    await downloadKbSourceFile(kbId.value, fileId, filename || 'source-file')
  } catch (error) {
    ElMessage.error(extractApiError(error, '下载原件失败'))
  } finally {
    downloadingId.value = null
  }
}

function triggerFilePicker() {
  fileInputRef.value?.click()
}

function handleFileInputChange(evt: Event) {
  const input = evt.target as HTMLInputElement
  const selected = input.files ? Array.from(input.files) : []
  input.value = ''
  if (selected.length > 0) {
    void executeBatchUpload(selected)
  }
}

function handleDrop(evt: DragEvent) {
  isDragging.value = false
  const dropped = evt.dataTransfer?.files ? Array.from(evt.dataTransfer.files) : []
  if (dropped.length > 0) {
    void executeBatchUpload(dropped)
  }
}

async function executeBatchUpload(selectedFiles: File[]) {
  if (!kbId.value || uploading.value) return
  uploading.value = true
  uploadPercent.value = 0
  try {
    const result = await uploadKbSourceFiles(kbId.value, selectedFiles, {
      autoStage2: autoStage2.value,
      onProgress: (pct) => {
        uploadPercent.value = pct
      },
    })
    if (result.uploaded.length > 0 && result.skipped.length === 0) {
      ElMessage.success(`成功上传并留存 ${result.uploaded.length} 份原件至 MinIO`)
    } else if (result.uploaded.length > 0 && result.skipped.length > 0) {
      ElMessage.warning(
        `成功上传 ${result.uploaded.length} 份，跳过 ${result.skipped.length} 份：${result.skipped[0]?.reason}`,
      )
    }
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '上传原件失败'))
  } finally {
    uploading.value = false
    uploadPercent.value = 0
  }
}

async function handleDownload(file: KbSourceFileItem) {
  downloadingId.value = file.id
  try {
    await downloadKbSourceFile(kbId.value, file.id, file.originalFilename)
  } catch (error) {
    ElMessage.error(extractApiError(error, '下载原件失败'))
  } finally {
    downloadingId.value = null
  }
}

function openDeleteDialog(file: KbSourceFileItem) {
  pendingDeleteFile.value = file
  deleteUneditedNodes.value = false
  deleteDialogVisible.value = true
}

async function confirmDeleteFile() {
  if (!pendingDeleteFile.value) return
  deletingFile.value = true
  try {
    const res = await deleteKbSourceFile(
      kbId.value,
      pendingDeleteFile.value.id,
      deleteUneditedNodes.value,
    )
    deleteDialogVisible.value = false
    const detailMsg =
      res.deletedUneditedNodes > 0 || res.preservedMarkedNodes > 0
        ? `（已清理 ${res.deletedUneditedNodes} 个未编辑节点，保护保留 ${res.preservedMarkedNodes} 个节点）`
        : ''
    ElMessage.success(`已删除原件「${pendingDeleteFile.value.originalFilename}」${detailMsg}`)
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '删除原件失败'))
  } finally {
    deletingFile.value = false
  }
}

async function handleTriggerReparse(file: KbSourceFileItem) {
  reparsingId.value = file.id
  try {
    const task = await triggerFileStage1Parse(kbId.value, file.id)
    activeTasks.value[task.taskUuid] = task
    ElMessage.success(`已重新投递「${file.originalFilename}」解析入库任务`)
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '触发解析任务失败'))
  } finally {
    reparsingId.value = null
  }
}

onMounted(() => {
  void loadData()
  unsubscribeTasks = subscribeTaskStream((task) => {
    if (task.kbId !== kbId.value) return
    activeTasks.value[task.taskUuid] = task
    if (task.status === 'COMPLETED' || task.status === 'FAILED' || task.status === 'CANCELLED') {
      void loadData()
    }
  })
})

onBeforeUnmount(() => {
  unsubscribeTasks?.()
})
</script>

<template>
  <div class="kb-detail-page" v-loading="loading">
    <!-- 顶部知识库信息条 -->
    <section class="header-card">
      <div class="header-left">
        <el-button text @click="router.push('/knowledge')">
          <ArrowLeft :size="16" style="margin-right: 4px" />
          返回知识库列表
        </el-button>

        <div v-if="kb" class="kb-headline">
          <div class="kb-title-row">
            <h2>{{ kb.name }}</h2>
            <el-tag v-if="kb.category" size="small" effect="plain">{{ kb.category }}</el-tag>
            <el-tag v-if="kb.archived" size="small" type="info">已归档</el-tag>
          </div>
          <p class="kb-desc">{{ kb.description || '按课程整理的个人知识空间，所有原始资料均永久留存于 MinIO。' }}</p>
          <div class="kb-meta-row">
            <span v-for="tag in kb.tags" :key="tag" class="tag-chip">#{{ tag }}</span>
            <span class="audit-meta">
              <Clock :size="13" />
              最近修改：{{ kb.lastModifiedByName }} · {{ formatTime(kb.lastModifiedAt) }}
            </span>
          </div>
        </div>
      </div>

      <div v-if="kb" class="header-right-col">
        <div class="header-actions-row">
          <el-button type="primary" @click="askAiAboutKb()">
            <MessageSquareText :size="15" style="margin-right: 6px" />
            基于本知识库向 AI 提问
          </el-button>
        </div>
        <div class="header-stats">
          <div class="stat-pill">
            <span class="stat-val">{{ kb.fileCount }}</span>
            <span class="stat-lbl">留存原件</span>
          </div>
          <div class="stat-pill">
            <span class="stat-val">{{ formatSize(kb.totalSizeBytes) }}</span>
            <span class="stat-lbl">总占用</span>
          </div>
          <div class="stat-pill">
            <span class="stat-val">{{ kb.nodeCount }}</span>
            <span class="stat-lbl">知识节点</span>
          </div>
        </div>
      </div>
    </section>

    <!-- 实时解析进度条（SSE 推送） -->
    <section v-if="activeTaskList.length > 0" class="live-tasks-banner">
      <div v-for="task in activeTaskList" :key="task.taskUuid" class="live-task-row">
        <div class="live-task-meta">
          <Sparkles :size="15" class="live-ic" />
          <span class="live-name">{{ task.filename || task.taskUuid }}</span>
          <span class="live-stage">{{ task.stageLabel || '正在解析入库...' }}</span>
        </div>
        <div class="live-progress">
          <el-progress :percentage="task.progressPercent" :stroke-width="6" />
        </div>
      </div>
    </section>

    <!-- 主内容切换：知识目录浏览 / 原始资料与上传 -->
    <section class="kb-tabs-panel">
      <el-tabs v-model="activeTab" class="kb-main-tabs">
        <el-tab-pane name="outline">
          <template #label>
            <span class="tab-label-inline">
              <FolderTree :size="15" />
              知识目录浏览（{{ outlineTotal }}）
            </span>
          </template>

          <div class="outline-workspace" v-loading="outlineLoading">
            <!-- 左栏：多级目录树与搜索 -->
            <aside class="outline-sidebar">
              <div class="outline-search-row">
                <el-input
                  v-model="outlineKeyword"
                  placeholder="搜索章节标题或知识点..."
                  clearable
                  size="small"
                  @keyup.enter="loadOutlineOnly"
                  @clear="loadOutlineOnly"
                >
                  <template #prefix>
                    <Search :size="14" />
                  </template>
                </el-input>
                <el-button size="small" @click="loadOutlineOnly">筛选</el-button>
              </div>

              <div v-if="outlineTree.length === 0" class="outline-empty">
                <BookOpen :size="28" class="empty-ic" />
                <p>暂无解析生成的知识目录节点</p>
                <span>请先在「原始资料留存库」上传课件或文档，等待阶段 1 自动解析完成。</span>
                <el-button size="small" type="primary" plain @click="activeTab = 'files'">
                  前往上传资料
                </el-button>
              </div>

              <el-tree
                v-else
                :data="outlineTree"
                node-key="id"
                :props="{ label: 'title', children: 'children' }"
                default-expand-all
                highlight-current
                :current-node-key="selectedNode?.id"
                :expand-on-click-node="false"
                class="kb-outline-tree"
                @node-click="handleNodeClick"
              >
                <template #default="{ data }">
                  <div class="tree-node-row">
                    <span class="node-type-dot" :class="data.nodeType === 'CHAPTER' ? 'is-chapter' : 'is-concept'" />
                    <span class="tree-node-title" :title="data.title">{{ data.title }}</span>
                    <el-tag v-if="data.sourceFileRemoved" size="small" type="warning" effect="plain">
                      原件已移除
                    </el-tag>
                  </div>
                </template>
              </el-tree>
            </aside>

            <!-- 右栏：节点详情与来源锚点回溯 -->
            <div class="outline-detail">
              <template v-if="selectedNode">
                <div class="node-detail-header">
                  <div>
                    <div class="node-badges-row">
                      <el-tag size="small" :type="selectedNode.nodeType === 'CHAPTER' ? 'primary' : 'success'" effect="light">
                        {{ selectedNode.nodeType === 'CHAPTER' ? '文档 / 章节' : '知识要点' }}
                      </el-tag>
                      <el-tag v-if="selectedNode.userEdited" size="small" type="info" effect="plain">
                        人工已编辑保护
                      </el-tag>
                      <el-tag v-if="selectedNode.sourceFileRemoved" size="small" type="warning">
                        关联原件已移除
                      </el-tag>
                    </div>
                    <h3>{{ selectedNode.title }}</h3>
                  </div>

                  <el-button type="primary" size="small" @click="askAiAboutKb(selectedNode.id)">
                    <MessageSquareText :size="14" style="margin-right: 5px" />
                    针对本节向 AI 提问
                  </el-button>
                </div>

                <!-- 原文来源锚点回溯 -->
                <div v-if="selectedNode.sourceAnchors.length > 0" class="node-anchors-box">
                  <span class="anchors-label">原文来源锚点：</span>
                  <div class="anchors-list">
                    <button
                      v-for="(anchor, idx) in selectedNode.sourceAnchors"
                      :key="`${anchor.fileId}-${idx}`"
                      type="button"
                      class="anchor-chip"
                      :disabled="selectedNode.sourceFileRemoved || !anchor.fileId"
                      @click="handleDownloadByFileId(anchor.fileId, anchor.filename)"
                    >
                      <FileText :size="13" />
                      <span>{{ anchor.filename || '未知原件' }}</span>
                      <span v-if="anchor.locationLabel || anchor.pageNo" class="anchor-loc">
                        · {{ anchor.locationLabel || `第 ${anchor.pageNo} 页` }}
                      </span>
                    </button>
                  </div>
                </div>

                <div class="node-content-body">
                  <div
                    v-if="renderedNodeHtml"
                    class="markdown-prose"
                    v-html="renderedNodeHtml"
                  />
                  <div v-else class="node-no-content">
                    该目录节点暂无正文摘要，可直接点击右上角「针对本节向 AI 提问」结合全文索引展开学习。
                  </div>
                </div>
              </template>

              <div v-else class="outline-detail-empty">
                请从左侧目录树选择一个章节或知识点查看详情与来源页码锚点。
              </div>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane name="files">
          <template #label>
            <span class="tab-label-inline">
              <UploadCloud :size="15" />
              原始资料留存库（{{ files.length }}）
            </span>
          </template>

          <div class="files-tab-stack">
            <!-- 多格式拖拽批量上传区 -->
            <section
              class="upload-dropzone"
              :class="{ 'is-dragging': isDragging, 'is-uploading': uploading }"
              @dragover.prevent="isDragging = true"
              @dragleave.prevent="isDragging = false"
              @drop.prevent="handleDrop"
              @click="triggerFilePicker"
            >
              <input
                ref="fileInputRef"
                type="file"
                multiple
                :accept="acceptAttr"
                class="hidden-input"
                @change="handleFileInputChange"
              />
              <div class="upload-icon-wrap">
                <UploadCloud :size="28" />
              </div>
              <div class="upload-title">拖拽课程资料到此处，或点击批量选择文件</div>
              <div class="upload-hint">
                支持 PDF、Word (DOC/DOCX/RTF)、PPT/PPTX、Excel/CSV、Markdown/TXT、图片 (PNG/JPG/WEBP)，单文件最大 50MB；自动计算 SHA-256 指纹去重并永久留存原件
              </div>

              <div class="upload-options" @click.stop>
                <el-checkbox v-model="autoStage2">
                  解析完成后自动规划阶段 2 知识目录深化（超大文档将提示手动确认）
                </el-checkbox>
              </div>

              <div v-if="uploading" class="upload-progress-wrap" @click.stop>
                <el-progress :percentage="uploadPercent" :stroke-width="8" />
              </div>
            </section>

            <!-- 原件资料列表 -->
            <section class="files-panel">
              <div class="panel-header">
                <div>
                  <h3>原始资料留存库（{{ files.length }}）</h3>
                  <p class="panel-sub">全部文件经由后端鉴权代理下载，严禁未授权直链访问</p>
                </div>
                <el-button size="small" :loading="loading" @click="loadData">
                  <RefreshCw :size="13" style="margin-right: 4px" />
                  刷新
                </el-button>
              </div>

              <el-table :data="files" style="width: 100%" empty-text="当前知识库暂无原件资料，请从上方拖拽或选择文件上传">
        <el-table-column label="文件名" min-width="250">
          <template #default="{ row }">
            <div class="file-name-cell">
              <span class="ext-icon">
                <component :is="getExtIcon(row.fileExt)" :size="16" />
              </span>
              <div class="file-name-meta">
                <span class="file-title">{{ row.originalFilename }}</span>
                <span class="file-sha">SHA256: {{ row.contentSha256.slice(0, 12) }}…</span>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="格式 / 大小" width="135">
          <template #default="{ row }">
            <div class="size-cell">
              <el-tag size="small" effect="plain">{{ row.fileExt.toUpperCase() }}</el-tag>
              <span>{{ formatSize(row.fileSizeBytes) }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="阶段 1（索引状态）" width="190">
          <template #default="{ row }">
            <div class="stage1-cell">
              <el-tag :type="stage1Label(row.stage1Status).type" size="small">
                {{ stage1Label(row.stage1Status).text }}
              </el-tag>
              <span v-if="row.pageCount" class="page-chip">{{ row.pageCount }} 页</span>
            </div>
            <div v-if="row.parseError" class="parse-err-hint">{{ row.parseError }}</div>
          </template>
        </el-table-column>

        <el-table-column label="阶段 2（知识深化）" width="130">
          <template #default="{ row }">
            <span class="stage2-text">{{ stage2Label(row.stage2Status) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="上传时间" width="175">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>

        <el-table-column label="操作" width="225" align="right">
          <template #default="{ row }">
            <el-button
              link
              type="success"
              :loading="reparsingId === row.id"
              @click="handleTriggerReparse(row)"
            >
              <Sparkles :size="13" style="margin-right: 3px" />
              解析
            </el-button>
            <el-button
              link
              type="primary"
              :loading="downloadingId === row.id"
              @click="handleDownload(row)"
            >
              <Download :size="14" style="margin-right: 3px" />
              下载原件
            </el-button>
            <el-button link type="danger" @click="openDeleteDialog(row)">
              <Trash2 :size="14" />
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
          </div>
        </el-tab-pane>
      </el-tabs>
    </section>

    <!-- 删除原文件二次确认弹窗（REQ-003 2.5） -->
    <el-dialog v-model="deleteDialogVisible" title="确认删除原始资料" width="480px">
      <div class="delete-dialog-body">
        <div class="delete-warn-box">
          <AlertTriangle :size="18" />
          <div>
            将从 MinIO 中永久移除原件 <strong>{{ pendingDeleteFile?.originalFilename }}</strong>
            及其对应的原文检索索引。默认<strong>保留</strong>所有已被人工编辑或关联多份资料的知识节点，并标记为“原文件已移除”。
          </div>
        </div>

        <el-checkbox v-model="deleteUneditedNodes" class="delete-opt-check">
          一并删除仅由此文件生成且未经人工编辑的知识节点
        </el-checkbox>
      </div>

      <template #footer>
        <el-button @click="deleteDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="deletingFile" @click="confirmDeleteFile">
          确认删除原件
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.kb-detail-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.header-card {
  padding: 20px 24px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  flex-wrap: wrap;
}

.header-left {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.kb-headline h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
}

.kb-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.kb-desc {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.kb-meta-row {
  margin-top: 10px;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tag-chip {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.audit-meta {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.header-stats {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}

.stat-pill {
  min-width: 96px;
  padding: 10px 14px;
  border-radius: var(--radius-sm);
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}

.stat-val {
  font-size: 18px;
  font-weight: 700;
  font-family: var(--font-mono);
  color: var(--color-text);
}

.stat-lbl {
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.upload-dropzone {
  padding: 28px 24px;
  border-radius: var(--radius-md);
  border: 2px dashed var(--color-border);
  background-color: var(--color-surface);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 8px;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.upload-dropzone:hover,
.upload-dropzone.is-dragging {
  border-color: var(--color-primary);
  background-color: var(--color-primary-soft);
}

.hidden-input {
  display: none;
}

.upload-icon-wrap {
  width: 52px;
  height: 52px;
  border-radius: 14px;
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.upload-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.upload-hint {
  max-width: 640px;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--color-text-secondary);
}

.upload-options {
  margin-top: 4px;
}

.upload-progress-wrap {
  width: 100%;
  max-width: 420px;
  margin-top: 8px;
}

.files-panel {
  padding: 20px 24px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
  gap: 12px;
}

.panel-header h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.panel-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--color-text-muted);
}

.file-name-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.ext-icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.file-name-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.file-title {
  font-weight: 500;
  color: var(--color-text);
  word-break: break-all;
}

.file-sha {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--color-text-muted);
}

.size-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.stage2-text {
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.delete-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.delete-warn-box {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-warning);
  background-color: rgba(233, 162, 59, 0.08);
  color: var(--color-text);
  font-size: 13px;
  line-height: 1.55;
}

.delete-warn-box svg {
  color: var(--color-warning);
  flex-shrink: 0;
  margin-top: 2px;
}

.delete-opt-check {
  white-space: normal;
}

.live-tasks-banner {
  padding: 14px 18px;
  border-radius: var(--radius-md);
  background-color: var(--color-primary-soft);
  border: 1px solid var(--color-primary);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.live-task-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.live-task-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.live-ic {
  color: var(--color-primary);
}

.live-name {
  font-weight: 600;
  color: var(--color-text);
}

.live-stage {
  color: var(--color-text-secondary);
}

.live-progress {
  width: 240px;
}

.stage1-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}

.page-chip {
  font-size: 11.5px;
  color: var(--color-text-muted);
  font-family: var(--font-mono);
}

.parse-err-hint {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--color-danger);
  word-break: break-all;
}

.header-right-col {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 12px;
}

.header-actions-row {
  display: flex;
  gap: 10px;
}

.kb-tabs-panel {
  padding: 16px 20px 20px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.tab-label-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 500;
}

.files-tab-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding-top: 6px;
}

.outline-workspace {
  display: grid;
  grid-template-columns: 310px minmax(0, 1fr);
  gap: 18px;
  min-height: 440px;
  padding-top: 6px;
}

.outline-sidebar {
  border-right: 1px solid var(--color-border);
  padding-right: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.outline-search-row {
  display: flex;
  gap: 8px;
}

.kb-outline-tree {
  background: transparent;
  overflow-y: auto;
  max-height: 540px;
}

.tree-node-row {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
  width: 100%;
  padding-right: 6px;
}

.node-type-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.node-type-dot.is-chapter {
  background-color: var(--color-primary);
}

.node-type-dot.is-concept {
  background-color: var(--color-success);
}

.tree-node-title {
  font-size: 13px;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
}

.outline-empty {
  padding: 36px 16px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: var(--color-text-secondary);
}

.outline-empty .empty-ic {
  color: var(--color-text-muted);
}

.outline-empty p {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--color-text);
}

.outline-empty span {
  font-size: 12px;
  line-height: 1.5;
}

.outline-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.node-detail-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--color-border);
  flex-wrap: wrap;
}

.node-badges-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
  flex-wrap: wrap;
}

.node-detail-header h3 {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--color-text);
}

.node-anchors-box {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.anchors-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.anchors-list {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.anchor-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-primary);
  font-size: 12px;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.anchor-chip:hover:not(:disabled) {
  border-color: var(--color-primary);
  background-color: var(--color-primary-soft);
}

.anchor-chip:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.anchor-loc {
  color: var(--color-text-secondary);
}

.node-content-body {
  padding: 6px 2px;
}

.markdown-prose {
  font-size: 14px;
  line-height: 1.75;
  color: var(--color-text);
}

.markdown-prose :deep(h1),
.markdown-prose :deep(h2),
.markdown-prose :deep(h3),
.markdown-prose :deep(h4) {
  margin: 14px 0 8px;
  color: var(--color-text);
}

.markdown-prose :deep(p) {
  margin: 0 0 10px;
}

.markdown-prose :deep(pre.md-code-block) {
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  overflow-x: auto;
  font-family: var(--font-mono);
  font-size: 12.5px;
}

.node-no-content,
.outline-detail-empty {
  padding: 40px 20px;
  text-align: center;
  color: var(--color-text-muted);
  font-size: 13.5px;
}

@media (max-width: 960px) {
  .outline-workspace {
    grid-template-columns: 1fr;
  }
  .outline-sidebar {
    border-right: none;
    border-bottom: 1px solid var(--color-border);
    padding-right: 0;
    padding-bottom: 14px;
  }
}
</style>
