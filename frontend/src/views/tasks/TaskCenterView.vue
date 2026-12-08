<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  CheckCircle2,
  Clock,
  ExternalLink,
  Radio,
  RefreshCw,
  RotateCcw,
  XCircle,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  cancelAsyncTask,
  fetchAsyncTasks,
  retryAsyncTask,
  subscribeTaskStream,
  type AsyncTaskItem,
} from '@/services/tasks'

const router = useRouter()

const loading = ref(false)
const tasks = ref<AsyncTaskItem[]>([])
const statusFilter = ref<'ALL' | 'ACTIVE' | 'COMPLETED' | 'FAILED' | 'CANCELLED'>('ALL')
const sseConnected = ref(false)
const busyTaskUuid = ref<string | null>(null)
let unsubscribe: (() => void) | null = null

const filteredTasks = computed(() => {
  if (statusFilter.value === 'ALL') return tasks.value
  if (statusFilter.value === 'ACTIVE') {
    return tasks.value.filter((t) => t.status === 'QUEUED' || t.status === 'RUNNING')
  }
  return tasks.value.filter((t) => t.status === statusFilter.value)
})

const stats = computed(() => ({
  active: tasks.value.filter((t) => t.status === 'QUEUED' || t.status === 'RUNNING').length,
  completed: tasks.value.filter((t) => t.status === 'COMPLETED').length,
  failed: tasks.value.filter((t) => t.status === 'FAILED').length,
}))

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 19)
}

function statusMeta(status: AsyncTaskItem['status']): {
  label: string
  tagType: 'info' | 'warning' | 'success' | 'danger' | 'primary'
} {
  switch (status) {
    case 'QUEUED':
      return { label: '排队中', tagType: 'info' }
    case 'RUNNING':
      return { label: '处理中', tagType: 'warning' }
    case 'COMPLETED':
      return { label: '已完成', tagType: 'success' }
    case 'FAILED':
      return { label: '失败', tagType: 'danger' }
    case 'CANCELLED':
      return { label: '已取消', tagType: 'info' }
    default:
      return { label: status, tagType: 'info' }
  }
}

function formatResultSummary(result: Record<string, unknown> | null): string {
  if (!result) return '—'
  const pages = result.page_count
  const chunks = result.chunk_count
  const mode = result.embedding_mode
  const parts: string[] = []
  if (pages !== undefined) parts.push(`${pages} 页`)
  if (chunks !== undefined) parts.push(`${chunks} 分块`)
  if (mode === 'litellm_hybrid') parts.push('LiteLLM 向量')
  else if (mode === 'local_hybrid') parts.push('本地混合索引')
  return parts.length > 0 ? parts.join(' · ') : '已完成'
}

async function loadTasks() {
  loading.value = true
  try {
    tasks.value = await fetchAsyncTasks({ limit: 80 })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载异步任务列表失败'))
  } finally {
    loading.value = false
  }
}

function applyTaskUpdate(updated: AsyncTaskItem) {
  const idx = tasks.value.findIndex((t) => t.taskUuid === updated.taskUuid)
  if (idx !== -1) {
    tasks.value[idx] = updated
  } else {
    tasks.value.unshift(updated)
  }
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

async function handleCancel(item: AsyncTaskItem) {
  busyTaskUuid.value = item.taskUuid
  try {
    const next = await cancelAsyncTask(item.taskUuid)
    applyTaskUpdate(next)
    ElMessage.success('已请求取消任务')
  } catch (error) {
    ElMessage.error(extractApiError(error, '取消任务失败'))
  } finally {
    busyTaskUuid.value = null
  }
}

onMounted(() => {
  void loadTasks()
  unsubscribe = subscribeTaskStream(
    (task) => applyTaskUpdate(task),
    (connected) => {
      sseConnected.value = connected
    },
  )
})

onBeforeUnmount(() => {
  unsubscribe?.()
})
</script>

<template>
  <div class="tasks-page">
    <!-- 顶部统计与 SSE 状态 -->
    <section class="stats-row">
      <div class="stat-card">
        <div class="stat-head">
          <Clock :size="15" class="ic-warn" />
          <span>排队 / 处理中</span>
        </div>
        <div class="stat-num">{{ stats.active }}</div>
      </div>

      <div class="stat-card">
        <div class="stat-head">
          <CheckCircle2 :size="15" class="ic-ok" />
          <span>已完成入库</span>
        </div>
        <div class="stat-num">{{ stats.completed }}</div>
      </div>

      <div class="stat-card">
        <div class="stat-head">
          <XCircle :size="15" class="ic-err" />
          <span>异常待重试</span>
        </div>
        <div class="stat-num">{{ stats.failed }}</div>
      </div>

      <div class="stat-card sse-card">
        <div class="stat-head">
          <Radio :size="15" :class="sseConnected ? 'ic-ok' : 'ic-muted'" />
          <span>SSE 实时通道</span>
        </div>
        <div class="sse-status" :class="{ 'is-live': sseConnected }">
          <span class="pulse-dot" />
          {{ sseConnected ? '已连接 · 实时推送中' : '重连中…' }}
        </div>
      </div>
    </section>

    <!-- 任务列表卡片 -->
    <section class="panel-card">
      <div class="panel-toolbar">
        <el-radio-group v-model="statusFilter" size="small">
          <el-radio-button value="ALL">全部 ({{ tasks.length }})</el-radio-button>
          <el-radio-button value="ACTIVE">进行中 ({{ stats.active }})</el-radio-button>
          <el-radio-button value="COMPLETED">已完成</el-radio-button>
          <el-radio-button value="FAILED">失败</el-radio-button>
          <el-radio-button value="CANCELLED">已取消</el-radio-button>
        </el-radio-group>

        <el-button size="small" :loading="loading" @click="loadTasks">
          <RefreshCw :size="13" style="margin-right: 4px" />
          刷新
        </el-button>
      </div>

      <el-table :data="filteredTasks" v-loading="loading" style="width: 100%" empty-text="暂无异步处理任务，前往知识库上传课程资料后将自动创建解析任务">
        <el-table-column label="文档与所属知识库" min-width="230">
          <template #default="{ row }">
            <div class="doc-cell">
              <span class="doc-title">{{ row.filename || row.taskUuid }}</span>
              <button
                v-if="row.kbId"
                type="button"
                class="kb-jump-btn"
                @click="router.push(`/knowledge/${row.kbId}`)"
              >
                {{ row.kbName || '查看知识库' }}
                <ExternalLink :size="11" />
              </button>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="阶段与进度" min-width="220">
          <template #default="{ row }">
            <div class="progress-cell">
              <div class="progress-head">
                <el-tag :type="statusMeta(row.status).tagType" size="small">
                  {{ statusMeta(row.status).label }}
                </el-tag>
                <span class="stage-label">{{ row.stageLabel || '处理中' }}</span>
              </div>
              <el-progress
                :percentage="row.progressPercent"
                :status="
                  row.status === 'COMPLETED'
                    ? 'success'
                    : row.status === 'FAILED'
                      ? 'exception'
                      : undefined
                "
                :stroke-width="6"
              />
            </div>
          </template>
        </el-table-column>

        <el-table-column label="索引产出 / 详情" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.errorMessage" class="err-text">{{ row.errorMessage }}</span>
            <span v-else class="summary-text">{{ formatResultSummary(row.result) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
        </el-table-column>

        <el-table-column label="操作" width="120" align="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'QUEUED' || row.status === 'RUNNING'"
              link
              type="danger"
              :loading="busyTaskUuid === row.taskUuid"
              @click="handleCancel(row)"
            >
              取消
            </el-button>
            <el-button
              v-else-if="row.fileId && row.kbId"
              link
              type="primary"
              :loading="busyTaskUuid === row.taskUuid"
              @click="handleRetry(row)"
            >
              <RotateCcw :size="13" style="margin-right: 3px" />
              重试
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<style scoped>
.tasks-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.stats-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.stat-card {
  padding: 16px 18px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.stat-head {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.stat-num {
  margin-top: 8px;
  font-size: 24px;
  font-weight: 700;
  font-family: var(--font-mono);
  color: var(--color-text);
}

.ic-warn {
  color: var(--color-warning);
}

.ic-ok {
  color: var(--color-success);
}

.ic-err {
  color: var(--color-danger);
}

.ic-muted {
  color: var(--color-text-muted);
}

.sse-status {
  margin-top: 12px;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--color-text-muted);
}

.sse-status.is-live {
  color: var(--color-success);
  font-weight: 600;
}

.pulse-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background-color: currentColor;
}

.panel-card {
  padding: 20px 24px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.panel-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
  gap: 12px;
  flex-wrap: wrap;
}

.doc-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.doc-title {
  font-weight: 600;
  color: var(--color-text);
  word-break: break-all;
}

.kb-jump-btn {
  width: fit-content;
  border: none;
  background: transparent;
  padding: 0;
  font-size: 12px;
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.progress-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.progress-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stage-label {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.summary-text {
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.err-text {
  font-size: 12px;
  color: var(--color-danger);
}

@media (max-width: 900px) {
  .stats-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
