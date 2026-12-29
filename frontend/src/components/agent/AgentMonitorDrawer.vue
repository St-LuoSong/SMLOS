<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock,
  Pause,
  Play,
  Plus,
  RotateCcw,
  Square,
  Trash2,
  X,
  XCircle,
} from 'lucide-vue-next'
import type { AgentMemoryItem, AgentRunDetail } from '@/services/agent'

const props = defineProps<{
  run: AgentRunDetail | null
  memories: AgentMemoryItem[]
  streaming: boolean
}>()

const emit = defineEmits<{
  close: []
  pause: []
  continuePaused: []
  cancel: []
  retryFailed: []
  rerun: []
  addMemory: [payload: { category: string; subjectTag: string; content: string }]
  toggleMemory: [memory: AgentMemoryItem]
  deleteMemory: [memoryId: string]
}>()

const activeTab = ref<'trace' | 'memory' | 'details'>('trace')
const expandedSteps = ref<Record<string, boolean>>({})
const newMemCategory = ref('WEAK_POINT')
const newMemSubject = ref('')
const newMemContent = ref('')

const categoryLabels: Record<string, string> = {
  WEAK_POINT: '薄弱知识点',
  LEARNING_GOAL: '学习目标',
  STYLE_PREF: '讲解偏好',
  COURSE_CONTEXT: '课程背景',
}

const totalTokens = computed(() => {
  if (!props.run) return 0
  return (props.run.totalPromptTokens || 0) + (props.run.totalCompletionTokens || 0)
})

const canPause = computed(
  () =>
    !!props.run &&
    (props.run.status === 'PLANNING' || props.run.status === 'EXECUTING_TOOL') &&
    !props.run.pauseRequested,
)
const canContinue = computed(() => !!props.run && props.run.status === 'PAUSED')
const canCancel = computed(
  () => !!props.run && props.run.status !== 'COMPLETED' && props.run.status !== 'CANCELLED',
)
const canRetryFailed = computed(() => !!props.run && props.run.canResumeFromFailed)

function toggleStep(id: string) {
  expandedSteps.value[id] = !expandedSteps.value[id]
}

function stepTypeLabel(type: string): string {
  switch (type) {
    case 'TOOL_CALL':
      return '工具调用'
    case 'APPROVAL':
      return '人工审批'
    case 'COMPACT':
      return '上下文压缩'
    case 'FINAL':
      return '总结交付'
    default:
      return type
  }
}

function formatJsonPreview(val: unknown): string {
  if (val == null) return ''
  try {
    return typeof val === 'string' ? val : JSON.stringify(val, null, 2)
  } catch {
    return String(val)
  }
}

function submitNewMemory() {
  const text = newMemContent.value.trim()
  if (!text) return
  emit('addMemory', {
    category: newMemCategory.value,
    subjectTag: newMemSubject.value.trim(),
    content: text,
  })
  newMemSubject.value = ''
  newMemContent.value = ''
}
</script>

<template>
  <aside class="monitor-drawer" aria-label="Agent 运行监控面板">
    <header class="monitor-head">
      <div class="monitor-tabs">
        <button
          type="button"
          class="monitor-tab"
          :class="{ 'is-active': activeTab === 'trace' }"
          @click="activeTab = 'trace'"
        >
          运行轨迹
        </button>
        <button
          type="button"
          class="monitor-tab"
          :class="{ 'is-active': activeTab === 'memory' }"
          @click="activeTab = 'memory'"
        >
          记忆 ({{ memories.length }})
        </button>
        <button
          type="button"
          class="monitor-tab"
          :class="{ 'is-active': activeTab === 'details' }"
          @click="activeTab = 'details'"
        >
          任务控制
        </button>
      </div>
      <button type="button" class="monitor-close" title="收起监控面板" @click="emit('close')">
        <X :size="15" />
      </button>
    </header>

    <!-- Tab 1: 真实执行事件 Trace 时间线 -->
    <div v-if="activeTab === 'trace'" class="monitor-body smlos-thin-scroll">
      <div v-if="!run || run.steps.length === 0" class="strip-empty">
        发送自主 Agent 任务后，这里将实时展示真实步骤、工具入参、耗时与压缩统计（绝不虚构思考过程）。
      </div>
      <div v-else class="trace-timeline">
        <div v-for="step in run.steps" :key="step.id" class="trace-node">
          <button type="button" class="trace-node-btn" @click="toggleStep(step.id)">
            <span class="trace-node-left">
              <CheckCircle2
                v-if="step.status === 'SUCCEEDED'"
                :size="14"
                style="color: var(--color-success); flex-shrink: 0"
              />
              <XCircle
                v-else-if="step.status === 'FAILED' || step.status === 'REJECTED'"
                :size="14"
                style="color: var(--color-danger); flex-shrink: 0"
              />
              <Clock
                v-else
                :size="14"
                style="color: var(--color-warning); flex-shrink: 0"
              />
              <span class="trace-title">{{ step.title || step.toolName || `步骤 ${step.stepNo}` }}</span>
            </span>
            <span class="trace-latency">
              {{ step.latencyMs > 0 ? `${step.latencyMs}ms` : stepTypeLabel(step.stepType) }}
            </span>
            <ChevronDown v-if="expandedSteps[step.id]" :size="13" style="flex-shrink: 0" />
            <ChevronRight v-else :size="13" style="flex-shrink: 0" />
          </button>

          <div v-if="expandedSteps[step.id]" class="trace-detail">
            <div>
              <strong>类型：</strong>{{ stepTypeLabel(step.stepType) }}
              <span v-if="step.toolName"> · <code>{{ step.toolName }}</code></span>
              <span v-if="step.toolTier"> · {{ step.toolTier }}</span>
            </div>
            <div v-if="step.thoughtSummary"><strong>规划说明：</strong>{{ step.thoughtSummary }}</div>
            <div v-if="step.outputSummary"><strong>执行结果：</strong>{{ step.outputSummary }}</div>
            <div v-if="step.errorMessage" style="color: var(--color-danger)">
              <strong>错误：</strong>{{ step.errorMessage }}
            </div>
            <pre v-if="step.input">{{ formatJsonPreview(step.input) }}</pre>
          </div>
        </div>
      </div>
    </div>

    <!-- Tab 2: 学习者长期记忆管理 -->
    <div v-else-if="activeTab === 'memory'" class="monitor-body smlos-thin-scroll">
      <div class="memory-add-box">
        <div style="display: flex; gap: 6px">
          <select
            v-model="newMemCategory"
            style="height: 28px; border-radius: 7px; border: 1px solid var(--color-border); background: var(--color-surface); color: var(--color-text); font-size: 12px; padding: 0 6px"
          >
            <option value="WEAK_POINT">薄弱知识点</option>
            <option value="LEARNING_GOAL">学习目标</option>
            <option value="STYLE_PREF">讲解偏好</option>
            <option value="COURSE_CONTEXT">课程背景</option>
          </select>
          <input
            v-model="newMemSubject"
            type="text"
            placeholder="科目（可选）"
            style="flex: 1; min-width: 0; height: 28px; border-radius: 7px; border: 1px solid var(--color-border); background: var(--color-surface); color: var(--color-text); font-size: 12px; padding: 0 8px"
          />
        </div>
        <div style="display: flex; gap: 6px">
          <input
            v-model="newMemContent"
            type="text"
            placeholder="新增一条长期学习记忆（如：先讲直觉类比再推公式）"
            style="flex: 1; min-width: 0; height: 30px; border-radius: 7px; border: 1px solid var(--color-border); background: var(--color-surface); color: var(--color-text); font-size: 12px; padding: 0 8px"
            @keydown.enter.prevent="submitNewMemory"
          />
          <button type="button" class="btn-primary-calm" style="height: 30px; padding: 0 10px" @click="submitNewMemory">
            <Plus :size="13" />
          </button>
        </div>
      </div>

      <div v-if="memories.length === 0" class="strip-empty">
        暂无长期记忆。可在上方手动添加，或在 Agent 任务完成后自动沉淀高置信薄弱点与偏好。
      </div>
      <div v-for="m in memories" :key="m.id" class="memory-item-card">
        <div class="memory-item-head">
          <span class="memory-cat-pill">
            {{ categoryLabels[m.category] || m.category }}
            <template v-if="m.subjectTag"> · {{ m.subjectTag }}</template>
          </span>
          <div style="display: flex; align-items: center; gap: 4px">
            <button
              type="button"
              class="btn-ghost-calm"
              style="height: 24px; padding: 0 6px; font-size: 11px"
              @click="emit('toggleMemory', m)"
            >
              {{ m.enabled ? '已启用' : '已停用' }}
            </button>
            <button
              type="button"
              class="monitor-close"
              title="一键遗忘（彻底删除）"
              @click="emit('deleteMemory', m.id)"
            >
              <Trash2 :size="13" />
            </button>
          </div>
        </div>
        <p class="memory-content" :style="{ opacity: m.enabled ? 1 : 0.5 }">{{ m.content }}</p>
      </div>
    </div>

    <!-- Tab 3: 任务详情与真实生命周期控制 -->
    <div v-else class="monitor-body smlos-thin-scroll">
      <div v-if="!run" class="strip-empty">当前未选中运行中的 Agent 任务。</div>
      <template v-else>
        <div class="memory-item-card">
          <div class="memory-item-head">
            <span class="memory-cat-pill">{{ run.status }}</span>
            <span class="trace-kind">{{ run.protocolMode || 'AUTO' }}</span>
          </div>
          <p class="memory-content"><strong>任务目标：</strong>{{ run.goalText }}</p>
          <div v-if="run.errorMessage" style="font-size: 12px; color: var(--color-danger)">
            异常信息：{{ run.errorMessage }}
          </div>
          <div v-if="run.trustedTools.length > 0" style="font-size: 12px; color: var(--color-text-secondary)">
            本任务已自动放行：{{ run.trustedTools.join('、') }}
          </div>
        </div>

        <div v-if="run.plan.length > 0" class="memory-item-card">
          <strong style="font-size: 12px; color: var(--color-text-secondary)">执行计划</strong>
          <div
            v-for="p in run.plan"
            :key="p.index"
            style="font-size: 12.5px; color: var(--color-text); display: flex; gap: 6px"
          >
            <span style="color: var(--color-primary); font-weight: 600">{{ p.index }}.</span>
            <span>{{ p.title }}</span>
          </div>
        </div>
      </template>
    </div>

    <!-- 底部紧凑统计与任务控制条 -->
    <footer v-if="run">
      <div class="monitor-stats-grid">
        <div class="m-stat">
          <span>当前模型</span>
          <strong>{{ run.modelName || '默认模型' }}</strong>
        </div>
        <div class="m-stat">
          <span>Token / 压缩</span>
          <strong>
            {{ totalTokens }}
            <template v-if="run.tokensSavedByCompaction > 0">
              (省 {{ run.tokensSavedByCompaction }})
            </template>
          </strong>
        </div>
        <div class="m-stat">
          <span>总耗时</span>
          <strong>{{ (run.totalLatencyMs / 1000).toFixed(1) }}s</strong>
        </div>
        <div class="m-stat">
          <span>执行步数</span>
          <strong>{{ run.stepCount }} / {{ run.maxSteps }} 步</strong>
        </div>
      </div>

      <div class="monitor-controls">
        <button v-if="canPause" type="button" class="btn-outline-calm" @click="emit('pause')">
          <Pause :size="13" />
          <span>步骤边界暂停</span>
        </button>
        <button v-if="canContinue" type="button" class="btn-primary-calm" @click="emit('continuePaused')">
          <Play :size="13" />
          <span>继续执行</span>
        </button>
        <button v-if="canRetryFailed" type="button" class="btn-primary-calm" @click="emit('retryFailed')">
          <RotateCcw :size="13" />
          <span>从失败节点恢复</span>
        </button>
        <button v-if="canCancel" type="button" class="btn-outline-calm" @click="emit('cancel')">
          <Square :size="12" />
          <span>终止任务</span>
        </button>
        <button
          type="button"
          class="btn-outline-calm"
          :disabled="streaming"
          @click="emit('rerun')"
        >
          <RotateCcw :size="13" />
          <span>重新执行</span>
        </button>
      </div>
    </footer>
  </aside>
</template>

<style scoped src="@/styles/components/agent-workspace.css"></style>
