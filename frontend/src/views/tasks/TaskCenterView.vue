<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertCircle,
  Clock,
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
  try {
    for (const item of failedItems) {
      try {
        const next = await retryAsyncTask(item.taskUuid)
        applyTaskUpdate(next)
        okCount++
      } catch {
        // continue remaining
      }
    }
    if (okCount > 0) {
      ElMessage.success(`已重新投递 ${okCount} 个失败解析任务`)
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

function syncAutoRefreshTimer() {
  if (autoRefreshTimer !== null) {
    window.clearInterval(autoRefreshTimer)
    autoRefreshTimer = null
  }
  if (autoRefresh.value) {
    autoRefreshTimer = window.setInterval(() => {
      void loadTasks(true)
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
        <el-table-column label="文档与所属知识库" min-width="255">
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

        <el-table-column label="解析进度 / 阶段" min-width="265">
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

        <el-table-column label="索引产出 / 详情" min-width="215" show-overflow-tooltip>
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

        <el-table-column label="操作" width="248" align="right">
          <template #default="{ row }">
            <div class="row-action-btns">
              <template v-if="row.status === 'QUEUED' || row.status === 'RUNNING'">
                <button type="button" class="outline-mini-btn" @click="openTaskInspect(row)">
                  查看日志
                </button>
                <button
                  type="button"
                  class="outline-mini-btn is-danger"
                  :disabled="busyTaskUuid === row.taskUuid"
                  @click="handleCancel(row)"
                >
                  取消
                </button>
              </template>

              <template v-else-if="row.status === 'COMPLETED'">
                <button type="button" class="outline-mini-btn" @click="jumpToKb(row)">
                  查看详情
                </button>
                <button type="button" class="outline-mini-btn is-primary" @click="jumpToAssistant(row)">
                  <MessageSquareText :size="12" />
                  智能问答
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
                  立即重试
                </button>
                <button type="button" class="outline-mini-btn is-danger" @click="openTaskInspect(row)">
                  错误日志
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
                  重新解析
                </button>
                <button type="button" class="outline-mini-btn" @click="openTaskInspect(row)">
                  详情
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
                删除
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

<style scoped>
.tasks-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* 顶部 4 张微光渐变统计卡片 */
.metrics-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.metric-card {
  padding: 18px 20px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition: transform var(--transition-fast), box-shadow var(--transition-fast);
}

.metric-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 8px 22px rgba(15, 23, 42, 0.07);
}

.metric-card.tone-amber {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(245, 158, 11, 0.12) 100%);
}

.metric-card.tone-green {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(34, 197, 94, 0.12) 100%);
}

.metric-card.tone-red {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(239, 68, 68, 0.11) 100%);
}

.metric-card.tone-teal {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(16, 185, 129, 0.12) 100%);
  cursor: default;
}

.metric-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.metric-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.metric-corner-icon {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.metric-corner-icon.is-amber {
  color: #d97706;
  background-color: rgba(245, 158, 11, 0.14);
}

.metric-corner-icon.is-green {
  color: #16a34a;
  background-color: rgba(34, 197, 94, 0.14);
}

.metric-corner-icon.is-red {
  color: #dc2626;
  background-color: rgba(239, 68, 68, 0.14);
}

.metric-corner-icon.is-teal {
  color: #059669;
  background-color: rgba(16, 185, 129, 0.14);
}

.metric-value {
  font-size: 30px;
  line-height: 1.1;
  font-weight: 800;
  font-family: var(--font-mono);
  color: var(--color-text);
}

.metric-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 20px;
}

.metric-sub {
  font-size: 12px;
  color: var(--color-text-muted);
}

.metric-sub.is-green-text {
  color: #16a34a;
  font-weight: 600;
}

.tasks-page.is-dark .metric-sub.is-green-text {
  color: #4ade80;
}

.ic-amber {
  color: #d97706;
}

.ic-green {
  color: #16a34a;
}

.ic-red {
  color: #dc2626;
}

.ic-muted {
  color: var(--color-text-muted);
}

.mini-spinner {
  width: 15px;
  height: 15px;
  border-radius: 50%;
  border: 2px solid rgba(245, 158, 11, 0.24);
  border-top-color: #f59e0b;
  animation: spin 0.9s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.retry-link-btn {
  border: none;
  background: transparent;
  color: #dc2626;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 0;
}

.retry-link-btn:hover {
  text-decoration: underline;
}

.sse-live-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text-secondary);
  margin: 6px 0;
}

.sse-live-row.is-live {
  color: #059669;
}

.tasks-page.is-dark .sse-live-row.is-live {
  color: #34d399;
}

.pulse-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background-color: var(--color-text-muted);
}

.sse-live-row.is-live .pulse-dot {
  background-color: #10b981;
  box-shadow: 0 0 0 4px rgba(16, 185, 129, 0.22);
  animation: livePulse 2s ease-in-out infinite;
}

@keyframes livePulse {
  0%, 100% {
    box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.22);
  }
  50% {
    box-shadow: 0 0 0 7px rgba(16, 185, 129, 0.08);
  }
}

/* 主任务表格卡片 */
.tasks-panel {
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  overflow: hidden;
}

.panel-toolbar {
  padding: 14px 18px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.filter-pills {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  gap: 2px;
  flex-wrap: wrap;
}

.filter-pill {
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  padding: 5px 12px;
  border-radius: 999px;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.filter-pill.tone-amber-pill {
  color: #d97706;
}

.filter-pill.tone-green-pill {
  color: #16a34a;
}

.filter-pill.tone-red-pill {
  color: #dc2626;
}

.filter-pill.is-active {
  background-color: var(--color-surface);
  color: var(--color-primary);
  font-weight: 700;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.08);
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.task-search-input {
  width: 210px;
}

.auto-refresh-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
  padding-left: 4px;
}

/* 表格内部精致样式 */
.doc-row-cell {
  display: flex;
  align-items: center;
  gap: 11px;
}

.doc-type-badge {
  width: 34px;
  height: 34px;
  border-radius: 9px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.doc-type-badge.is-pdf {
  background-color: rgba(239, 68, 68, 0.12);
  color: #ef4444;
}

.doc-type-badge.is-word {
  background-color: rgba(37, 99, 235, 0.12);
  color: #2563eb;
}

.doc-type-badge.is-ppt {
  background-color: rgba(234, 88, 12, 0.12);
  color: #ea580c;
}

.doc-type-badge.is-excel {
  background-color: rgba(22, 163, 74, 0.12);
  color: #16a34a;
}

.doc-type-badge.is-img {
  background-color: rgba(124, 58, 237, 0.12);
  color: #7c3aed;
}

.doc-type-badge.is-doc {
  background-color: rgba(79, 110, 247, 0.12);
  color: var(--color-primary);
}

.doc-text-col {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.doc-filename {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-kb-link {
  border: none;
  background: transparent;
  padding: 0;
  text-align: left;
  font-size: 12px;
  color: var(--color-text-muted);
  cursor: pointer;
}

.doc-kb-link:hover {
  color: var(--color-primary);
  text-decoration: underline;
}

.progress-stage-cell {
  display: flex;
  align-items: center;
  gap: 12px;
}

.progress-col {
  flex: 1;
  min-width: 135px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.progress-caption {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.pct-strong {
  font-family: var(--font-mono);
  font-weight: 700;
  color: var(--color-text);
}

.stage-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.custom-progress-track {
  width: 100%;
  height: 6px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  overflow: hidden;
}

.custom-progress-fill {
  height: 100%;
  border-radius: 999px;
  transition: width 320ms ease;
}

.custom-progress-fill.fill-amber {
  background: linear-gradient(90deg, #4f6ef7 0%, #60a5fa 100%);
}

.custom-progress-fill.fill-green {
  background: linear-gradient(90deg, #10b981 0%, #34d399 100%);
}

.custom-progress-fill.fill-red {
  background: linear-gradient(90deg, #ef4444 0%, #f87171 100%);
}

.custom-progress-fill.fill-slate {
  background-color: var(--color-text-muted);
}

.status-capsule {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}

.cap-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: currentColor;
}

.status-capsule.cap-amber {
  background-color: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.status-capsule.cap-green {
  background-color: rgba(16, 185, 129, 0.14);
  color: #059669;
}

.status-capsule.cap-red {
  background-color: rgba(239, 68, 68, 0.14);
  color: #dc2626;
}

.status-capsule.cap-slate {
  background-color: var(--color-surface-soft);
  color: var(--color-text-muted);
}

.tasks-page.is-dark .status-capsule.cap-amber {
  color: #fbbf24;
}

.tasks-page.is-dark .status-capsule.cap-green {
  color: #34d399;
}

.tasks-page.is-dark .status-capsule.cap-red {
  color: #f87171;
}

.ok-summary {
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.err-summary {
  font-size: 12.5px;
  color: #dc2626;
}

.time-mono {
  font-family: var(--font-mono);
  font-size: 12px;
  color: var(--color-text-muted);
}

.row-action-btns {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.outline-mini-btn {
  height: 28px;
  padding: 0 10px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.outline-mini-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background-color: var(--color-primary-soft);
}

.outline-mini-btn.is-primary {
  border-color: rgba(79, 110, 247, 0.35);
  color: var(--color-primary);
  background-color: rgba(79, 110, 247, 0.06);
}

.outline-mini-btn.is-danger:hover:not(:disabled) {
  border-color: #ef4444;
  color: #ef4444;
  background-color: rgba(239, 68, 68, 0.08);
}

.outline-mini-btn.is-delete-hover {
  color: var(--color-text-secondary);
}

.outline-mini-btn.is-delete-hover:hover:not(:disabled) {
  border-color: #ef4444;
  color: #ef4444;
  background-color: rgba(239, 68, 68, 0.1);
}

.outline-mini-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

/* 底部分页与提示条 */
.panel-footer {
  padding: 12px 18px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.footer-left {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.page-chip {
  padding: 3px 10px;
  border-radius: 7px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12px;
}

.pager-controls {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.pager-btn {
  height: 28px;
  padding: 0 10px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  cursor: pointer;
}

.pager-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.pager-current {
  min-width: 28px;
  height: 28px;
  border-radius: 7px;
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.footer-tip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12px;
  color: var(--color-text-secondary);
}

.tip-bulb {
  color: #f59e0b;
}

/* 详情弹窗 */
.inspect-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  font-size: 13px;
}

.inspect-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.inspect-label {
  width: 76px;
  flex-shrink: 0;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.inspect-code {
  font-family: var(--font-mono);
  font-size: 12px;
  padding: 2px 6px;
  border-radius: 5px;
  background-color: var(--color-surface-soft);
}

.inspect-err-box {
  padding: 10px 12px;
  border-radius: 8px;
  background-color: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.25);
  color: #dc2626;
}

.inspect-err-box p {
  margin: 4px 0 0;
  word-break: break-all;
}

.inspect-json-box pre {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  font-size: 12px;
  max-height: 220px;
  overflow: auto;
}

@media (max-width: 1100px) {
  .metrics-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .metrics-grid {
    grid-template-columns: 1fr;
  }
}
</style>
