<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  Copy,
  FileText,
  Loader2,
  NotebookPen,
  Send,
  Sparkles,
  Square,
  Trash2,
} from 'lucide-vue-next'
import { createChatSession, streamChatMessage } from '@/services/chat'
import { extractApiError } from '@/services/http'
import { renderSafeMarkdown } from '@/utils/markdown'

interface TutorMessage {
  id: string
  role: 'user' | 'assistant'
  content: string
  streaming?: boolean
}

const props = defineProps<{
  kbId: string
  filename: string
  pageNo: number
  isDark: boolean
  canEditNotes: boolean
  incomingPrompt?: { seq: number; text: string; mode?: 'explain' | 'translate'; quote?: string } | null
}>()

const emit = defineEmits<{
  (e: 'insert-to-note', markdown: string): void
}>()

const sessionId = ref<string | null>(null)
const messages = ref<TutorMessage[]>([])
const inputDraft = ref('')
const streaming = ref(false)
const scrollRef = ref<HTMLElement | null>(null)
let abortController: AbortController | null = null

const QUICK_PROMPTS = [
  '提炼当前页核心概念与知识框架',
  '讲解当前页的难点、公式或易错点',
  '基于当前资料出 2 道随堂自测小题（含简明解析）',
]

function scrollToBottom() {
  void nextTick(() => {
    const el = scrollRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

async function ensureSession(): Promise<string> {
  if (sessionId.value) return sessionId.value
  const created = await createChatSession({
    title: `本页助教 · ${props.filename.slice(0, 28)}`,
    contextType: 'KNOWLEDGE_BASE',
    kbId: props.kbId,
    strictKbMode: false,
  })
  sessionId.value = created.id
  return created.id
}

function stopGeneration() {
  if (abortController) {
    abortController.abort()
    abortController = null
  }
  streaming.value = false
}

async function sendPrompt(rawText?: string) {
  const question = (rawText ?? inputDraft.value).trim()
  if (!question || streaming.value) return
  inputDraft.value = ''

  const userMsg: TutorMessage = {
    id: `u-${Date.now()}`,
    role: 'user',
    content: question,
  }
  const aiMsg: TutorMessage = {
    id: `a-${Date.now() + 1}`,
    role: 'assistant',
    content: '',
    streaming: true,
  }
  messages.value.push(userMsg, aiMsg)
  scrollToBottom()

  streaming.value = true
  abortController = new AbortController()
  try {
    const sid = await ensureSession()
    const contextualContent = `【当前阅读原件：《${props.filename}》，第 ${props.pageNo} 页】\n${question}`
    await streamChatMessage(
      sid,
      { content: contextualContent },
      {
        signal: abortController.signal,
        onDelta: (delta) => {
          if (delta.content) {
            aiMsg.content += delta.content
            scrollToBottom()
          }
        },
        onDone: (done) => {
          if (done.content) {
            aiMsg.content = done.content
          }
          aiMsg.streaming = false
          scrollToBottom()
        },
      },
    )
  } catch (err: any) {
    if (err?.name === 'AbortError') {
      aiMsg.content = aiMsg.content || '已停止生成'
    } else {
      aiMsg.content = `请求失败：${extractApiError(err, '请确认已在【AI 模型配置中心】配置可用的对话模型')}`
    }
    aiMsg.streaming = false
  } finally {
    streaming.value = false
    abortController = null
  }
}

async function copyMarkdown(content: string) {
  try {
    await navigator.clipboard.writeText(content)
    ElMessage.success('已复制回答内容')
  } catch {
    ElMessage.warning('剪贴板写入失败')
  }
}

function clearConversation() {
  stopGeneration()
  messages.value = []
  sessionId.value = null
}

watch(
  () => props.incomingPrompt?.seq,
  (seq) => {
    if (!seq || !props.incomingPrompt?.text) return
    void sendPrompt(props.incomingPrompt.text)
  },
)

onBeforeUnmount(() => {
  stopGeneration()
})
</script>

<template>
  <div class="pat-shell" :class="{ 'is-dark': isDark }">
    <div class="pat-context-bar">
      <div class="pat-ctx-left">
        <FileText :size="13" />
        <span class="pat-ctx-name" :title="filename">{{ filename }}</span>
        <span class="pat-ctx-page">第 {{ pageNo }} 页</span>
      </div>
      <button
        v-if="messages.length > 0"
        type="button"
        class="pat-clear-btn"
        title="清空本页对话"
        @click="clearConversation"
      >
        <Trash2 :size="13" />
      </button>
    </div>

    <div ref="scrollRef" class="pat-messages">
      <div v-if="messages.length === 0" class="pat-welcome">
        <div class="pat-welcome-icon">
          <Sparkles :size="20" />
        </div>
        <h4>AI 本页伴学助教</h4>
        <p>结合当前知识库与正在阅读的原件页面，随时为你拆解概念、翻译外文或出题自测。</p>
        <div class="pat-quick-list">
          <button
            v-for="q in QUICK_PROMPTS"
            :key="q"
            type="button"
            class="pat-quick-btn"
            @click="sendPrompt(q)"
          >
            {{ q }}
          </button>
        </div>
      </div>

      <div
        v-for="msg in messages"
        :key="msg.id"
        class="pat-msg"
        :class="'is-' + msg.role"
      >
        <div v-if="msg.role === 'user'" class="pat-user-bubble">{{ msg.content }}</div>
        <div v-else class="pat-ai-card">
          <div
            v-if="msg.content"
            class="pat-md markdown-body"
            v-html="renderSafeMarkdown(msg.content, false, { streaming: Boolean(msg.streaming) })"
          />
          <div v-else class="pat-thinking">
            <Loader2 :size="14" class="pat-spin" />
            <span>正在结合知识库思考...</span>
          </div>
          <div v-if="!msg.streaming && msg.content" class="pat-ai-acts">
            <button type="button" class="pat-act-btn" @click="copyMarkdown(msg.content)">
              <Copy :size="12" />
              <span>复制</span>
            </button>
            <button
              v-if="canEditNotes"
              type="button"
              class="pat-act-btn is-accent"
              @click="emit('insert-to-note', msg.content)"
            >
              <NotebookPen :size="12" />
              <span>插入右侧笔记</span>
            </button>
          </div>
        </div>
      </div>
    </div>

    <div class="pat-composer">
      <textarea
        v-model="inputDraft"
        rows="2"
        class="pat-input"
        placeholder="针对当前页提问，Enter 发送，Shift+Enter 换行..."
        @keydown.enter.exact.prevent="sendPrompt()"
      />
      <button
        v-if="streaming"
        type="button"
        class="pat-send-btn is-stop"
        title="停止生成"
        @click="stopGeneration"
      >
        <Square :size="14" />
      </button>
      <button
        v-else
        type="button"
        class="pat-send-btn"
        :disabled="!inputDraft.trim()"
        title="发送提问"
        @click="sendPrompt()"
      >
        <Send :size="14" />
      </button>
    </div>
  </div>
</template>

<style scoped>
.pat-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  color: var(--color-text-primary, #0f172a);
}

.pat-shell.is-dark {
  color: #e2e8f0;
}

.pat-context-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
  font-size: 12px;
}

.pat-ctx-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  color: #64748b;
}

.pat-ctx-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 210px;
}

.pat-ctx-page {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
  font-weight: 600;
}

.pat-shell.is-dark .pat-ctx-page {
  color: #a5b4fc;
}

.pat-clear-btn {
  border: none;
  background: transparent;
  color: #64748b;
  cursor: pointer;
  padding: 4px;
  border-radius: 6px;
}

.pat-clear-btn:hover {
  color: #ef4444;
  background: rgba(239, 68, 68, 0.12);
}

.pat-messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pat-welcome {
  margin: auto 0;
  text-align: center;
  padding: 18px 10px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.pat-welcome-icon {
  width: 40px;
  height: 40px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #ffffff;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
}

.pat-welcome h4 {
  margin: 0;
  font-size: 14.5px;
}

.pat-welcome p {
  margin: 0;
  font-size: 12.5px;
  color: #64748b;
  line-height: 1.55;
}

.pat-quick-list {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 6px;
}

.pat-quick-btn {
  text-align: left;
  padding: 8px 11px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: rgba(99, 102, 241, 0.06);
  color: inherit;
  font-size: 12.5px;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.pat-quick-btn:hover {
  border-color: rgba(99, 102, 241, 0.5);
  background: rgba(99, 102, 241, 0.14);
}

.pat-msg.is-user {
  display: flex;
  justify-content: flex-end;
}

.pat-user-bubble {
  max-width: 88%;
  padding: 8px 12px;
  border-radius: 12px 12px 4px 12px;
  background: linear-gradient(135deg, #4f46e5, #6366f1);
  color: #ffffff;
  font-size: 13px;
  line-height: 1.55;
  white-space: pre-wrap;
}

.pat-ai-card {
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: rgba(248, 250, 252, 0.8);
}

.pat-shell.is-dark .pat-ai-card {
  background: rgba(30, 41, 59, 0.65);
}

.pat-md {
  font-size: 13px;
  line-height: 1.65;
}

.pat-thinking {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: #64748b;
}

.pat-spin {
  animation: patSpin 1s linear infinite;
}

@keyframes patSpin {
  to { transform: rotate(360deg); }
}

.pat-ai-acts {
  display: flex;
  gap: 8px;
  margin-top: 8px;
  padding-top: 7px;
  border-top: 1px dashed rgba(148, 163, 184, 0.22);
}

.pat-act-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: 7px;
  border: 1px solid rgba(148, 163, 184, 0.26);
  background: transparent;
  color: inherit;
  font-size: 11.5px;
  cursor: pointer;
}

.pat-act-btn.is-accent {
  border-color: rgba(99, 102, 241, 0.4);
  color: #4f46e5;
  background: rgba(99, 102, 241, 0.1);
}

.pat-shell.is-dark .pat-act-btn.is-accent {
  color: #a5b4fc;
}

.pat-composer {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 10px 12px;
  border-top: 1px solid rgba(148, 163, 184, 0.18);
}

.pat-input {
  flex: 1;
  resize: none;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: var(--color-surface, #ffffff);
  color: inherit;
  padding: 7px 10px;
  font-size: 12.5px;
  line-height: 1.5;
  outline: none;
}

.pat-shell.is-dark .pat-input {
  background: rgba(30, 41, 59, 0.85);
}

.pat-send-btn {
  width: 34px;
  height: 34px;
  flex-shrink: 0;
  border-radius: 10px;
  border: none;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.pat-send-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.pat-send-btn.is-stop {
  background: #ef4444;
}
</style>
