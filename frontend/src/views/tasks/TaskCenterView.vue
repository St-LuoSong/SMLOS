<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertCircle,
  Clock,
  Download,
  FileSpreadsheet,
  FileText,
  Image as ImageIcon,
  Lightbulb,
  MessageSquareText,
  Presentation,
  Radio,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  Trash2,
  TrendingUp,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import { downloadExportedTaskFile } from '@/services/knowledge'
import {
  cancelAsyncTask,
  deleteAsyncTask,
  fetchAsyncTasks,
  retryAsyncTask,
  subscribeTaskStream,
  type AsyncTaskItem,
} from '@/services/tasks'
import { useThemeStore } from '@/stores/theme'

const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const loading = ref(false)
const tasks = ref<AsyncTaskItem[]>([])
const statusFilter = ref<'ALL' | 'ACTIVE' | 'COMPLETED' | 'FAILED' | 'CANCELLED'>('ALL')
const searchKeyword = ref('')
const autoRefresh = ref(true)
const sseConnected = ref(false)
const lastSyncTime = ref<string>('尚未同步')
const busyTaskUuid = ref<string | null>(null)
const batchRetrying = ref(false)

// 分页（每页 10 条）
const pageSize = 10
const currentPage = ref(1)

// 任务详情 / 错误日志弹窗
const detailDialogVisible = ref(false)
const inspectingTask = ref<AsyncTaskItem | null>(null)

let unsubscribe: (() => void) | null = null
let autoRefreshTimer: number | null = null

const stats = computed(() => {
  const todayPrefix = new Date().toISOString().slice(0, 10)
  const queued = tasks.value.filter((t) => t.status === 'QUEUED').length
  const running = tasks.value.filter((t) => t.status === 'RUNNING').length
  const completed = tasks.value.filter((t) => t.status === 'COMPLETED').length
  const completedToday = tasks.value.filter(
    (t) => t.status === 'COMPLETED' && (t.updatedAt || t.createdAt || '').startsWith(todayPrefix),
  ).length
  const failed = tasks.value.filter((t) => t.status === 'FAILED').length
  const cancelled = tasks.value.filter((t) => t.status === 'CANCELLED').length
  return {
    all: tasks.value.length,
    queued,
    running,
    active: queued + running,
    completed,
    completedToday,
    failed,
    cancelled,
  }
})

const filteredTasks = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  return tasks.value.filter((t) => {
    if (statusFilter.value === 'ACTIVE' && t.status !== 'QUEUED' && t.status !== 'RUNNING') {
      return false
    }
    if (
      statusFilter.value !== 'ALL' &&
      statusFilter.value !== 'ACTIVE' &&
      t.status !== statusFilter.value
    ) {
      return false
    }
    if (kw) {
      const hay = `${t.filename || ''} ${t.kbName || ''} ${t.stageLabel || ''} ${t.taskUuid}`.toLowerCase()
      if (!hay.includes(kw)) return false
    }
    return true
  })
})

const totalPages = computed(() => Math.max(1, Math.ceil(filteredTasks.value.length / pageSize)))

const paginatedTasks = computed(() => {
  const start = (currentPage.value - 1) * pageSize
  return filteredTasks.value.slice(start, start + pageSize)
})

watch([statusFilter, searchKeyword], () => {
  currentPage.value = 1
})

watch(totalPages, (tp) => {
  if (currentPage.value > tp) currentPage.value = tp
})

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 16)
}

function getFileVisual(filename: string | null): {
  tone: 'pdf' | 'word' | 'ppt' | 'excel' | 'img' | 'doc'
  icon: unknown
} {
  const lower = (filename || '').toLowerCase()
  if (lower.endsWith('.pdf')) return { tone: 'pdf', icon: FileText }
  if (lower.endsWith('.doc') || lower.endsWith('.docx') || lower.endsWith('.rtf')) {
    return { tone: 'word', icon: FileText }
  }
  if (lower.endsWith('.ppt') || lower.endsWith('.pptx')) {
    return { tone: 'ppt', icon: Presentation }
  }
  if (lower.endsWith('.xls') || lower.endsWith('.xlsx') || lower.endsWith('.csv')) {
    return { tone: 'excel', icon: FileSpreadsheet }
  }
  if (
    lower.endsWith('.png') ||
    lower.endsWith('.jpg') ||
    lower.endsWith('.jpeg') ||
    lower.endsWith('.webp')
  ) {
    return { tone: 'img', icon: ImageIcon }
  }
  return { tone: 'doc', icon: FileText }
}

function statusPillMeta(status: AsyncTaskItem['status']): {
  label: string
  tone: 'amber' | 'green' | 'red' | 'slate'
} {
  switch (status) {
    case 'QUEUED':
      return { label: '排队中', tone: 'amber' }
    case 'RUNNING':
      return { label: '处理中', tone: 'amber' }
    case 'COMPLETED':
      return { label: '已完成', tone: 'green' }
    case 'FAILED':
      return { label: '异常失败', tone: 'red' }
    case 'CANCELLED':
      return { label: '已取消', tone: 'slate' }
    default:
      return { label: status, tone: 'slate' }
  }
}

function formatResultSummary(item: AsyncTaskItem): string {
  if (item.errorMessage) return item.errorMessage
  const result = item.result
  if (!result) {
    if (item.status === 'QUEUED') return '任务已入队，等待 Python 解析 Worker 拉取'
    if (item.status === 'RUNNING') return item.stageLabel || '正在执行文档解析与向量入库'
    if (item.status === 'CANCELLED') return '任务已手动取消'
    return '—'
  }
  const pages = result.page_count
  const chunks = result.chunk_count ?? result.indexed_chunks
  const nodes = result.outline_count
  const mode = result.embedding_mode
  const parts: string[] = []
  if (chunks !== undefined) parts.push(`${chunks} 知识切片`)
  if (pages !== undefined) parts.push(`${pages} 页`)
  if (nodes !== undefined) parts.push(`${nodes} 目录节点`)
  if (mode === 'litellm_hybrid') parts.push('LiteLLM 向量已建索引')
  else if (mode === 'local_hybrid') parts.push('混合检索已建索引')
  return parts.length > 0 ? parts.join(' · ') : '已完成向量入库'
}

function markSyncNow() {
  const d = new Date()
  const hh = String(d.getHours()).padStart(2, '0')
  const mm = String(d.getMinutes()).padStart(2, '0')
  const ss = String(d.getSeconds()).padStart(2, '0')
  lastSyncTime.value = `${hh}:${mm}:${ss}`
}

async function loadTasks(silent = false) {
  if (!silent) loading.value = true
  try {
    tasks.value = await fetchAsyncTasks({ limit: 100 })
    markSyncNow()
  } catch (error) {
    if (!silent) {
      ElMessage.error(extractApiError(error, '加载异步任务列表失败'))
    }
  } finally {
    if (!silent) loading.value = false
  }
}

function applyTaskUpdate(updated: AsyncTaskItem) {
  const idx = tasks.value.findIndex((t) => t.taskUuid === updated.taskUuid)
  if (idx !== -1) {
    tasks.value[idx] = updated
  } else {
    tasks.value.unshift(updated)
  }
  markSyncNow()
}

async function handleRetry(item: AsyncTaskItem) {
  busyTaskUuid.value = item.taskUuid
  try {
    const next = await retryAsyncTask(item.taskUuid)
    applyTaskUpdate(next)
    ElMessage.success(`已重新投递「${item.filename || item.taskUuid}」解析任务`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '重试任务失败'))
  } finally {
    busyTaskUuid.value = null
  }
}

async function handleRetryAllFailed() {
  const failedItems = tasks.value.filter((t) => t.status === 'FAILED' && t.fileId && t.kbId)
  if (failedItems.length === 0) {
    ElMessage.info('当前没有可重试的失败任务')
    return
  }
  batchRetrying.value = true
  let okCount = 0
  let failCount = 0
  try {
    for (const item of failedItems) {
      try {
        const next = await retryAsyncTask(item.taskUuid)
        applyTaskUpdate(next)
        okCount++
      } catch {
        failCount++
      }
    }
    if (okCount > 0 && failCount === 0) {
      ElMessage.success(`已重新投递 ${okCount} 个失败解析任务`)
    } else if (okCount > 0 && failCount > 0) {
      ElMessage.warning(`已重新投递 ${okCount} 个任务，另有 ${failCount} 个任务重试失败`)
    } else if (failCount > 0) {
      ElMessage.error(`全部 ${failCount} 个失败任务重试均未成功，请检查后端或文档状态`)
    }
  } finally {
    batchRetrying.value = false
  }
}

async function handleCancel(item: AsyncTaskItem) {
  busyTaskUuid.value = item.taskUuid
  try {
    const next = await cancelAsyncTask(item.taskUuid)
    applyTaskUpdate(next)
    ElMessage.success('已取消解析任务')
  } catch (error) {
    ElMessage.error(extractApiError(error, '取消任务失败'))
  } finally {
    busyTaskUuid.value = null
  }
}

async function handleDeleteTask(item: AsyncTaskItem) {
  try {
    await ElMessageBox.confirm(
      `确定要删除「${item.filename || item.taskUuid}」的解析任务记录吗？${
        item.status === 'QUEUED' || item.status === 'RUNNING'
          ? '该任务仍在执行中，删除前将自动终止队列处理。'
          : '删除后该条记录将从任务列表中移除且不可恢复。'
      }`,
      '确认删除任务记录',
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

  busyTaskUuid.value = item.taskUuid
  try {
    await deleteAsyncTask(item.taskUuid)
    tasks.value = tasks.value.filter((t) => t.taskUuid !== item.taskUuid)
    markSyncNow()
    ElMessage.success('已删除该条解析任务记录')
  } catch (error) {
    ElMessage.error(extractApiError(error, '删除任务记录失败'))
  } finally {
    busyTaskUuid.value = null
  }
}

function openTaskInspect(item: AsyncTaskItem) {
  inspectingTask.value = item
  detailDialogVisible.value = true
}

function jumpToKb(item: AsyncTaskItem) {
  if (item.kbId) {
    void router.push(`/knowledge/${item.kbId}`)
  }
}

function jumpToAssistant(item: AsyncTaskItem) {
  if (item.kbId) {
    void router.push({ name: 'assistant', query: { kbId: item.kbId } })
  } else {
    void router.push('/assistant')
  }
}

async function handleDownloadExport(row: AsyncTaskItem) {
  busyTaskUuid.value = row.taskUuid
  try {
    const outName = String(row.result?.outputFilename || row.filename || 'smlos-export')
    await downloadExportedTaskFile(row.taskUuid, outName)
  } catch (error) {
    ElMessage.error(extractApiError(error, '下载导出文件失败'))
  } finally {
    busyTaskUuid.value = null
  }
}

function syncAutoRefreshTimer() {
  if (autoRefreshTimer !== null) {
    window.clearInterval(autoRefreshTimer)
    autoRefreshTimer = null
  }
  if (autoRefresh.value) {
    autoRefreshTimer = window.setInterval(() => {
      // SSE 实时通道正常时免除冗余轮询，仅在断链降级时自动兜底拉取
      if (!sseConnected.value) {
        void loadTasks(true)
      }
    }, 15000)
  }
}

watch(autoRefresh, syncAutoRefreshTimer)

onMounted(() => {
  void loadTasks()
  syncAutoRefreshTimer()
  unsubscribe = subscribeTaskStream(
    (task) => applyTaskUpdate(task),
    (connected) => {
      sseConnected.value = connected
    },
  )
})

onBeforeUnmount(() => {
  unsubscribe?.()
  if (autoRefreshTimer !== null) {
    window.clearInterval(autoRefreshTimer)
  }
})
</script>

<template>
  <div class="tasks-page" :class="{ 'is-dark': isDark }">
    <!-- 顶部 4 张微光渐变圆角统计卡片 -->
    <section class="metrics-grid">
      <!-- 1. 排队 / 处理中 -->
      <article class="metric-card tone-amber" @click="statusFilter = 'ACTIVE'">
        <div class="metric-head">
          <span class="metric-title">
            <Clock :size="14" class="ic-amber" />
            排队 / 处理中
          </span>
          <span class="metric-corner-icon is-amber">
            <Clock :size="16" />
          </span>
        </div>
        <div class="metric-value">{{ stats.active }}</div>
        <div class="metric-foot">
          <span class="metric-sub">
            {{ stats.queued > 0 ? `${stats.queued} 个文件正在排队等待` : stats.running > 0 ? `${stats.running} 个文件正在解析处理` : '当前队列空闲' }}
          </span>
          <span v-if="stats.active > 0" class="mini-spinner" />
        </div>
      </article>

      <!-- 2. 已完成入库 -->
      <article class="metric-card tone-green" @click="statusFilter = 'COMPLETED'">
        <div class="metric-head">
          <span class="metric-title">
            <ShieldCheck :size="14" class="ic-green" />
            已完成入库
          </span>
          <span class="metric-corner-icon is-green">
            <ShieldCheck :size="16" />
          </span>
        </div>
        <div class="metric-value">{{ stats.completed }}</div>
        <div class="metric-foot">
          <span class="metric-sub is-green-text">+{{ stats.completedToday }} 今日新增</span>
          <TrendingUp :size="15" class="ic-green" />
        </div>
      </article>

      <!-- 3. 异常待重试 -->
      <article class="metric-card tone-red" @click="statusFilter = 'FAILED'">
        <div class="metric-head">
          <span class="metric-title">
            <AlertCircle :size="14" class="ic-red" />
            异常待重试
          </span>
          <span class="metric-corner-icon is-red">
            <AlertCircle :size="16" />
          </span>
        </div>
        <div class="metric-value">{{ stats.failed }}</div>
        <div class="metric-foot">
          <span class="metric-sub">
            {{ stats.failed > 0 ? `${stats.failed} 个任务解析失败` : '暂无异常失败任务' }}
          </span>
          <button
            v-if="stats.failed > 0"
            type="button"
            class="retry-link-btn"
            :disabled="batchRetrying"
            @click.stop="handleRetryAllFailed"
          >
            {{ batchRetrying ? '重试中...' : '点击重试' }}
          </button>
        </div>
      </article>

      <!-- 4. SSE 实时通道 -->
      <article class="metric-card tone-teal">
        <div class="metric-head">
          <span class="metric-title">
            <Radio :size="14" :class="sseConnected ? 'ic-green' : 'ic-muted'" />
            SSE 实时通道
          </span>
          <span class="metric-corner-icon is-teal">
            <Radio :size="16" />
          </span>
        </div>
        <div class="sse-live-row" :class="{ 'is-live': sseConnected }">
          <span class="pulse-dot" />
          <span>{{ sseConnected ? '已连接 · 实时推送中' : '正在重连实时通道…' }}</span>
        </div>
        <div class="metric-foot">
          <span class="metric-sub">最近同步：{{ lastSyncTime }} · {{ sseConnected ? '推送流畅' : '等待恢复' }}</span>
        </div>
      </article>
    </section>

    <!-- 主任务卡片容器 -->
    <section class="tasks-panel">
      <!-- 中部胶囊筛选与工具条 -->
      <div class="panel-toolbar">
        <div class="filter-pills">
          <button
            type="button"
            class="filter-pill"
            :class="{ 'is-active': statusFilter === 'ALL' }"
            @click="statusFilter = 'ALL'"
          >
            全部 ({{ stats.all }})
          </button>
          <button
            type="button"
            class="filter-pill tone-amber-pill"
            :class="{ 'is-active': statusFilter === 'ACTIVE' }"
            @click="statusFilter = 'ACTIVE'"
          >
            进行中 ({{ stats.active }})
          </button>
          <button
            type="button"
            class="filter-pill tone-green-pill"
            :class="{ 'is-active': statusFilter === 'COMPLETED' }"
            @click="statusFilter = 'COMPLETED'"
          >
            已完成 ({{ stats.completed }})
          </button>
          <button
            type="button"
            class="filter-pill tone-red-pill"
            :class="{ 'is-active': statusFilter === 'FAILED' }"
            @click="statusFilter = 'FAILED'"
          >
            失败 ({{ stats.failed }})
          </button>
          <button
            type="button"
            class="filter-pill"
            :class="{ 'is-active': statusFilter === 'CANCELLED' }"
            @click="statusFilter = 'CANCELLED'"
          >
            已取消 ({{ stats.cancelled }})
          </button>
        </div>

        <div class="toolbar-actions">
          <el-input
            v-model="searchKeyword"
            placeholder="搜索任务名称/知识库..."
            size="small"
            clearable
            class="task-search-input"
          >
            <template #prefix>
              <Search :size="13" />
            </template>
          </el-input>

          <el-button size="small" :loading="loading" @click="loadTasks()">
            <RefreshCw :size="13" style="margin-right: 4px" />
            刷新
          </el-button>

          <el-button
            v-if="stats.failed > 0"
            size="small"
            type="warning"
            plain
            :loading="batchRetrying"
            @click="handleRetryAllFailed"
          >
            <RotateCcw :size="13" style="margin-right: 4px" />
            重试全部失败
          </el-button>

          <div class="auto-refresh-toggle">
            <span>自动刷新</span>
            <el-switch v-model="autoRefresh" size="small" />
          </div>
        </div>
      </div>

      <!-- 主任务表格 -->
      <el-table
        :data="paginatedTasks"
        v-loading="loading"
        style="width: 100%"
        class="modern-task-table"
        empty-text="暂无匹配的异步解析任务，前往知识库上传课程资料后将自动进入解析队列"
      >
        <el-table-column label="文档与所属知识库" min-width="235">
          <template #default="{ row }">
            <div class="doc-row-cell">
              <span class="doc-type-badge" :class="`is-${getFileVisual(row.filename).tone}`">
                <component :is="getFileVisual(row.filename).icon" :size="16" />
              </span>
              <div class="doc-text-col">
                <div class="doc-filename" :title="row.filename || row.taskUuid">
                  {{ row.filename || row.taskUuid }}
                </div>
                <button
                  v-if="row.kbId"
                  type="button"
                  class="doc-kb-link"
                  @click="jumpToKb(row)"
                >
                  所属知识库：{{ row.kbName || row.kbId }}
                </button>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="解析进度 / 阶段" min-width="235">
          <template #default="{ row }">
            <div class="progress-stage-cell">
              <div class="progress-col">
                <div class="progress-caption">
                  <span class="pct-strong">{{ row.progressPercent }}%</span>
                  <span class="stage-sep">·</span>
                  <span class="stage-name">{{ row.stageLabel || statusPillMeta(row.status).label }}</span>
                </div>
                <div class="custom-progress-track">
                  <div
                    class="custom-progress-fill"
                    :class="`fill-${statusPillMeta(row.status).tone}`"
                    :style="{ width: `${Math.min(100, Math.max(4, row.progressPercent))}%` }"
                  />
                </div>
              </div>
              <span class="status-capsule" :class="`cap-${statusPillMeta(row.status).tone}`">
                <span class="cap-dot" />
                {{ statusPillMeta(row.status).label }}
              </span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="索引产出 / 详情" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.errorMessage" class="err-summary">{{ row.errorMessage }}</span>
            <span v-else class="ok-summary">{{ formatResultSummary(row) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="更新时间" width="150">
          <template #default="{ row }">
            <span class="time-mono">{{ formatTime(row.updatedAt) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="278" min-width="268" align="right" fixed="right">
          <template #default="{ row }">
            <div class="row-action-btns">
              <template v-if="row.status === 'QUEUED' || row.status === 'RUNNING'">
                <button type="button" class="outline-mini-btn" @click="openTaskInspect(row)">
                  <span>查看日志</span>
                </button>
                <button
                  type="button"
                  class="outline-mini-btn is-danger"
                  :disabled="busyTaskUuid === row.taskUuid"
                  @click="handleCancel(row)"
                >
                  <span>取消</span>
                </button>
              </template>

              <template v-else-if="row.status === 'COMPLETED' && row.taskType === 'DOC_EXPORT'">
                <button
                  type="button"
                  class="outline-mini-btn is-export-dl"
                  :disabled="busyTaskUuid === row.taskUuid"
                  @click="handleDownloadExport(row)"
                >
                  <Download :size="12" />
                  <span>下载文件</span>
                </button>
                <button type="button" class="outline-mini-btn" @click="jumpToKb(row)">
                  <span>所属知识库</span>
                </button>
              </template>

              <template v-else-if="row.status === 'COMPLETED'">
                <button type="button" class="outline-mini-btn" @click="jumpToKb(row)">
                  <span>查看详情</span>
                </button>
                <button type="button" class="outline-mini-btn is-primary" @click="jumpToAssistant(row)">
                  <MessageSquareText :size="12" />
                  <span>智能问答</span>
                </button>
              </template>

              <template v-else-if="row.status === 'FAILED'">
                <button
                  v-if="row.fileId && row.kbId"
                  type="button"
                  class="outline-mini-btn is-primary"
                  :disabled="busyTaskUuid === row.taskUuid"
                  @click="handleRetry(row)"
                >
                  <span>立即重试</span>
                </button>
                <button type="button" class="outline-mini-btn is-danger" @click="openTaskInspect(row)">
                  <span>错误日志</span>
                </button>
              </template>

              <template v-else>
                <button
                  v-if="row.fileId && row.kbId"
                  type="button"
                  class="outline-mini-btn"
                  :disabled="busyTaskUuid === row.taskUuid"
                  @click="handleRetry(row)"
                >
                  <span>重新解析</span>
                </button>
                <button type="button" class="outline-mini-btn" @click="openTaskInspect(row)">
                  <span>详情</span>
                </button>
              </template>

              <button
                type="button"
                class="outline-mini-btn is-delete-hover"
                title="删除任务记录"
                :disabled="busyTaskUuid === row.taskUuid"
                @click="handleDeleteTask(row)"
              >
                <Trash2 :size="12" />
                <span>删除</span>
              </button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <!-- 底部分页与提示条 -->
      <footer class="panel-footer">
        <div class="footer-left">
          <span class="total-label">共 {{ filteredTasks.length }} 条任务</span>
          <span class="page-chip">第 {{ currentPage }} / {{ totalPages }} 页 · 每页 {{ pageSize }} 条</span>
        </div>

        <div class="pager-controls">
          <button
            type="button"
            class="pager-btn"
            :disabled="currentPage <= 1"
            @click="currentPage--"
          >
            上一页
          </button>
          <span class="pager-current">{{ currentPage }}</span>
          <button
            type="button"
            class="pager-btn"
            :disabled="currentPage >= totalPages"
            @click="currentPage++"
          >
            下一页
          </button>
        </div>

        <div class="footer-tip">
          <Lightbulb :size="13" class="tip-bulb" />
          <span>提示：异步任务支持多文件并发解析，大文件将在后台稳定执行</span>
        </div>
      </footer>
    </section>

    <!-- 任务日志 / 错误详情弹窗 -->
    <el-dialog v-model="detailDialogVisible" title="解析任务运行详情" width="560px">
      <div v-if="inspectingTask" class="inspect-body">
        <div class="inspect-row">
          <span class="inspect-label">文档名称</span>
          <span class="inspect-val">{{ inspectingTask.filename || '—' }}</span>
        </div>
        <div class="inspect-row">
          <span class="inspect-label">任务 UUID</span>
          <code class="inspect-code">{{ inspectingTask.taskUuid }}</code>
        </div>
        <div class="inspect-row">
          <span class="inspect-label">当前状态</span>
          <span>{{ statusPillMeta(inspectingTask.status).label }}（{{ inspectingTask.progressPercent }}% · {{ inspectingTask.stageLabel || '—' }}）</span>
        </div>
        <div v-if="inspectingTask.errorMessage" class="inspect-err-box">
          <strong>错误信息：</strong>
          <p>{{ inspectingTask.errorMessage }}</p>
        </div>
        <div v-if="inspectingTask.result" class="inspect-json-box">
          <div class="inspect-label" style="margin-bottom: 6px">解析产出元数据</div>
          <pre>{{ JSON.stringify(inspectingTask.result, null, 2) }}</pre>
        </div>
      </div>

      <template #footer>
        <el-button @click="detailDialogVisible = false">关闭</el-button>
        <el-button
          v-if="inspectingTask && inspectingTask.status === 'FAILED' && inspectingTask.fileId && inspectingTask.kbId"
          type="primary"
          @click="handleRetry(inspectingTask); detailDialogVisible = false"
        >
          立即重试
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="@/styles/pages/task-queue.css"></style>
