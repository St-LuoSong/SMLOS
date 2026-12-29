<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ArrowUpRight,
  BookOpen,
  FileText,
  Languages,
  Scissors,
  Send,
  Square,
  X,
} from 'lucide-vue-next'
import AgentApprovalCard from '@/components/agent/AgentApprovalCard.vue'
import SmlosLogo from '@/components/common/SmlosLogo.vue'
import {
  streamCreateAgentRun,
  streamResumeAgentRun,
  type AgentApprovalTicket,
  type ApprovalPermissionScope,
} from '@/services/agent'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import { getDesktopBridge } from '@/utils/desktop'
import { renderSafeMarkdown } from '@/utils/markdown'

const shellRef = ref<HTMLElement | null>(null)
const inputRef = ref<HTMLInputElement | null>(null)

const query = ref('')
const selectedKbId = ref<string>('')
const knowledgeBases = ref<KnowledgeBaseItem[]>([])
const capturedImage = ref<{ dataUrl: string; width: number; height: number } | null>(null)

const streaming = ref(false)
const statusLine = ref('')
const answerText = ref('')
const activeRunId = ref<string | null>(null)
const pendingApproval = ref<AgentApprovalTicket | null>(null)
const approvalBusy = ref(false)

let abortController: AbortController | null = null
let unsubCapture: (() => void) | null = null

const hasExpandedResult = computed(
  () => streaming.value || Boolean(answerText.value) || Boolean(pendingApproval.value) || Boolean(statusLine.value),
)

const renderedAnswerHtml = computed(() => renderSafeMarkdown(answerText.value, streaming.value))

function syncWindowHeight() {
  void nextTick(() => {
    const bridge = getDesktopBridge()
    if (!bridge || !shellRef.value) return
    const h = Math.ceil(shellRef.value.scrollHeight + 20)
    void bridge.resizeSpotlight(h)
  })
}

watch([hasExpandedResult, answerText, pendingApproval, capturedImage], () => {
  syncWindowHeight()
})

async function loadKbs() {
  try {
    knowledgeBases.value = await fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' })
  } catch {
    // ignore if unauthenticated
  }
}

async function handleRegionCapture() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  const res = await bridge.startRegionCapture()
  if (res) {
    capturedImage.value = res
    if (!query.value.trim()) {
      query.value = '请结合知识库解析这张截屏中的公式、概念或报错，给出清晰推导与要点'
    }
    void bridge.openSpotlight()
    void nextTick(() => inputRef.value?.focus())
  }
}

async function handleSend(customPrompt?: string) {
  const text = (customPrompt ?? query.value).trim()
  if (!text || streaming.value) return
  if (!customPrompt) query.value = ''

  streaming.value = true
  statusLine.value = capturedImage.value ? '正在 Vision 识图并联动知识库推理…' : '正在调用智学 Agent 检索推理…'
  answerText.value = ''
  pendingApproval.value = null
  abortController = new AbortController()

  const shotBase64 = capturedImage.value?.dataUrl || null

  try {
    await streamCreateAgentRun(
      {
        kbId: selectedKbId.value || null,
        mode: shotBase64 ? 'SPOTLIGHT_CAPTURE' : 'AGENT',
        goalText: text,
        maxSteps: 6,
        screenshotBase64: shotBase64,
      },
      {
        signal: abortController.signal,
        onRunMeta: (meta) => {
          activeRunId.value = meta.run_id
        },
        onStepUpdate: (step) => {
          statusLine.value = `步骤 ${step.stepNo} · ${step.title || step.toolName || '执行中'}`
        },
        onApprovalRequired: (payload) => {
          pendingApproval.value = payload.ticket
          statusLine.value = '等待你的写入确认'
        },
        onDelta: (delta) => {
          answerText.value += delta
        },
        onDone: () => {
          statusLine.value = '已完成解析'
        },
        onError: (msg) => {
          statusLine.value = msg
          if (!answerText.value) answerText.value = `> ⚠️ ${msg}`
        },
      },
    )
  } catch (err) {
    if (!(err instanceof DOMException && err.name === 'AbortError')) {
      const msg = err instanceof Error ? err.message : '请求失败，请确认已登录且后端运行正常'
      statusLine.value = msg
      if (!answerText.value) answerText.value = `> ⚠️ ${msg}`
    }
  } finally {
    streaming.value = false
    abortController = null
    syncWindowHeight()
  }
}

async function handleApprove(ev: {
  permissionScope: ApprovalPermissionScope
  editedArgs?: Record<string, unknown> | null
}) {
  if (!activeRunId.value || !pendingApproval.value) return
  approvalBusy.value = true
  const ticketId = pendingApproval.value.id
  pendingApproval.value = null
  streaming.value = true
  abortController = new AbortController()
  try {
    await streamResumeAgentRun(
      activeRunId.value,
      {
        action: ev.editedArgs ? 'EDIT_AND_APPROVE' : 'APPROVE',
        ticketId,
        permissionScope: ev.permissionScope,
        editedArgs: ev.editedArgs || null,
      },
      {
        signal: abortController.signal,
        onStepUpdate: (step) => {
          statusLine.value = `已执行：${step.title || step.toolName}`
        },
        onDelta: (delta) => {
          answerText.value += delta
        },
        onDone: () => {
          statusLine.value = '已完成写入并归档至工作成果中心'
        },
        onError: (msg) => {
          ElMessage.error(msg)
        },
      },
    )
  } finally {
    approvalBusy.value = false
    streaming.value = false
    abortController = null
    syncWindowHeight()
  }
}

async function handleReject(ev: { permissionScope: ApprovalPermissionScope }) {
  if (!activeRunId.value || !pendingApproval.value) return
  approvalBusy.value = true
  const ticketId = pendingApproval.value.id
  pendingApproval.value = null
  try {
    await streamResumeAgentRun(
      activeRunId.value,
      { action: 'REJECT', ticketId, permissionScope: ev.permissionScope },
      {
        onDelta: (delta) => {
          answerText.value += delta
        },
        onDone: () => {
          statusLine.value = '已跳过写入操作'
        },
      },
    )
  } finally {
    approvalBusy.value = false
    syncWindowHeight()
  }
}

function stopNow() {
  abortController?.abort()
  abortController = null
  streaming.value = false
}

function hideNow() {
  void getDesktopBridge()?.hideSpotlight()
}

function openInMainWindow() {
  const path = activeRunId.value ? `/assistant?runId=${activeRunId.value}` : '/assistant'
  void getDesktopBridge()?.focusMainWindow(path)
  hideNow()
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    e.preventDefault()
    hideNow()
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
  void loadKbs()
  const bridge = getDesktopBridge()
  if (bridge) {
    unsubCapture = bridge.onCapturedImage((payload) => {
      capturedImage.value = payload
      if (!query.value.trim()) {
        query.value = '请结合知识库解析这张截屏中的公式、概念或报错'
      }
      void nextTick(() => {
        inputRef.value?.focus()
        syncWindowHeight()
      })
    })
  }
  void nextTick(() => {
    inputRef.value?.focus()
    syncWindowHeight()
  })
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  abortController?.abort()
  unsubCapture?.()
})
</script>

<template>
  <div class="spotlight-backdrop">
    <div ref="shellRef" class="spotlight-shell">
      <!-- 顶部单行 Raycast 风输入条 -->
      <div class="spot-input-row">
        <SmlosLogo :size="26" variant="badge" />

        <div v-if="capturedImage" class="spot-thumb-chip">
          <img :src="capturedImage.dataUrl" alt="截屏" />
          <span>{{ capturedImage.width }}×{{ capturedImage.height }}</span>
          <button type="button" @click="capturedImage = null"><X :size="11" /></button>
        </div>

        <input
          ref="inputRef"
          v-model="query"
          type="text"
          class="spot-input"
          :disabled="streaming"
          placeholder="问课程知识、截屏解析公式或报错… Enter 发送"
          @keydown.enter.prevent="handleSend()"
        />

        <div class="spot-right-tools">
          <button type="button" class="spot-tool-btn" title="区域截屏 (Alt+Shift+A)" @click="handleRegionCapture">
            <Scissors :size="14" />
          </button>
          <button v-if="streaming" type="button" class="spot-send-btn is-stop" @click="stopNow">
            <Square :size="12" />
          </button>
          <button
            v-else
            type="button"
            class="spot-send-btn"
            :disabled="!query.trim()"
            @click="handleSend()"
          >
            <Send :size="13" />
          </button>
        </div>
      </div>

      <!-- 极轻上下文条：知识库选择 + Esc 提示 -->
      <div class="spot-meta-bar">
        <div class="spot-kb-wrap">
          <BookOpen :size="12" />
          <select v-model="selectedKbId" class="spot-kb-select" :disabled="streaming">
            <option value="">自动检索全部知识库</option>
            <option v-for="kb in knowledgeBases" :key="kb.id" :value="kb.id">{{ kb.name }}</option>
          </select>
        </div>
        <span class="spot-hint">Alt+Shift+A 区域截屏 · Esc 收起</span>
      </div>

      <!-- 按需展开精简回答与一键沉淀操作栏 -->
      <div v-if="hasExpandedResult" class="spot-result-area">
        <div v-if="statusLine" class="spot-status-pill">
          <Sparkles :size="12" />
          <span>{{ statusLine }}</span>
        </div>

        <div
          v-if="answerText"
          class="spot-markdown smlos-thin-scroll"
          v-html="renderedAnswerHtml"
        />

        <AgentApprovalCard
          v-if="pendingApproval"
          :ticket="pendingApproval"
          :busy="approvalBusy"
          @approve="handleApprove"
          @reject="handleReject"
        />

        <div class="spot-actions">
          <button
            type="button"
            class="spot-act-btn"
            :disabled="streaming || !answerText"
            @click="handleSend(`请把刚才解析的核心结论整理成一篇结构化复习笔记保存到知识库：\n${answerText.slice(0, 1200)}`)"
          >
            <FileText :size="12" />
            <span>存入课程笔记</span>
          </button>
          <button
            type="button"
            class="spot-act-btn"
            :disabled="streaming || !answerText"
            @click="handleSend(`请从下面内容中提取核心英文术语或生词并加入我的个人单词本：\n${answerText.slice(0, 1000)}`)"
          >
            <Languages :size="12" />
            <span>提取生词入词本</span>
          </button>
          <button type="button" class="spot-act-btn is-primary" @click="openInMainWindow">
            <span>在主窗口展开</span>
            <ArrowUpRight :size="12" />
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.spotlight-backdrop {
  width: 100%;
  height: 100vh;
  padding: 8px;
  background: transparent;
  overflow: hidden;
}

.spotlight-shell {
  width: 100%;
  border-radius: 16px;
  background: color-mix(in srgb, var(--color-surface) 94%, transparent);
  backdrop-filter: blur(18px);
  border: 1px solid var(--color-border);
  box-shadow: 0 18px 46px rgba(15, 23, 42, 0.24);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.spot-input-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 14px 10px;
  -webkit-app-region: drag;
}

.spot-input-row input,
.spot-input-row button,
.spot-thumb-chip {
  -webkit-app-region: no-drag;
}

.spot-star {
  width: 28px;
  height: 28px;
  border-radius: 9px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.spot-thumb-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 6px 2px 3px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  font-size: 11px;
  color: var(--color-text-secondary);
  flex-shrink: 0;
}

.spot-thumb-chip img {
  width: 24px;
  height: 20px;
  border-radius: 5px;
  object-fit: cover;
}

.spot-thumb-chip button {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
  padding: 0;
  display: inline-flex;
}

.spot-input {
  flex: 1;
  min-width: 0;
  border: none;
  outline: none;
  background: transparent;
  color: var(--color-text);
  font-size: 14.5px;
}

.spot-right-tools {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.spot-tool-btn {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.spot-tool-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.spot-send-btn {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  border: none;
  background: var(--color-primary);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.spot-send-btn.is-stop {
  background: var(--color-danger);
}

.spot-send-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.spot-meta-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 14px 8px;
  border-top: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.spot-kb-wrap {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--color-text-secondary);
}

.spot-kb-select {
  border: none;
  outline: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 11.5px;
  cursor: pointer;
}

.spot-result-area {
  padding: 10px 14px 12px;
  border-top: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.spot-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  align-self: flex-start;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-size: 11.5px;
  font-weight: 500;
}

.spot-markdown {
  max-height: 270px;
  overflow-y: auto;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text);
}

.spot-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding-top: 6px;
  border-top: 1px solid var(--color-border);
}

.spot-act-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.spot-act-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.spot-act-btn.is-primary {
  margin-left: auto;
  border-color: transparent;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.spot-act-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
</style>
