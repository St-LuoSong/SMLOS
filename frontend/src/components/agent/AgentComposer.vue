<script setup lang="ts">
import { ref, watch } from 'vue'
import { XSender } from 'vue-element-plus-x'
import {
  ArrowUp,
  BookOpen,
  Bot,
  Brain,
  Check,
  ChevronDown,
  Lock,
  Scissors,
  Sparkles,
  Square,
  X,
} from 'lucide-vue-next'
import type { KnowledgeBaseItem } from '@/services/knowledge'
import type { ProviderItem } from '@/services/providers'

const props = defineProps<{
  modelValue: string
  workspaceMode: 'agent' | 'rag'
  streaming: boolean
  selectedKbId: string | null
  selectedKbName: string | null
  knowledgeBases: KnowledgeBaseItem[]
  selectedProviderId: string | null
  activeProvider: ProviderItem | null
  chatProviders: ProviderItem[]
  supportsReasoningEffort: boolean
  effortDisplay: string
  selectedReasoningEffort: 'low' | 'medium' | 'high' | null
  strictKbMode: boolean
  desktopEnv: boolean
  pendingScreenshot: { dataUrl: string; width: number; height: number } | null
  placeholder: string
}>()

const emit = defineEmits<{
  'update:modelValue': [val: string]
  'update:workspaceMode': [val: 'agent' | 'rag']
  selectKb: [kbId: string | null]
  selectProvider: [providerId: string]
  cycleEffort: []
  toggleStrict: []
  capture: []
  clearScreenshot: []
  submit: [text: string]
  stop: []
}>()

const senderRef = ref<InstanceType<typeof XSender> | null>(null)
const kbPopOpen = ref(false)
const modelPopOpen = ref(false)
const hasInputText = ref(false)

watch(
  () => props.modelValue,
  (next) => {
    const current = senderRef.value?.getModelValue()?.text ?? ''
    if (next !== current && senderRef.value) {
      if (!next) senderRef.value.clear()
      else senderRef.value.setText(next)
      hasInputText.value = Boolean(next.trim())
    }
  },
)

function handleSenderChange() {
  const txt = senderRef.value?.getModelValue()?.text ?? ''
  hasInputText.value = Boolean(txt.trim())
  emit('update:modelValue', txt)
}

function handleSenderSubmit() {
  if (props.streaming) return
  const txt = (senderRef.value?.getModelValue()?.text ?? props.modelValue ?? '').trim()
  if (!txt) return
  emit('submit', txt)
  senderRef.value?.clear()
  hasInputText.value = false
  emit('update:modelValue', '')
}

function pickKb(kbId: string | null) {
  kbPopOpen.value = false
  emit('selectKb', kbId)
}

function pickProvider(providerId: string) {
  modelPopOpen.value = false
  emit('selectProvider', providerId)
}
</script>

<template>
  <div class="epx-composer-host">
    <XSender
      ref="senderRef"
      variant="updown"
      submit-type="enter"
      :placeholder="placeholder"
      :loading="streaming"
      :disabled="streaming"
      class="smlos-xsender"
      @change="handleSenderChange"
      @submit="handleSenderSubmit"
      @cancel="emit('stop')"
    >
      <!-- 顶部插槽：截屏附件缩略图 -->
      <template v-if="pendingScreenshot" #header>
        <div class="xs-shot-bar">
          <img :src="pendingScreenshot.dataUrl" alt="待解析截屏" />
          <span>截屏附件 · {{ pendingScreenshot.width }}×{{ pendingScreenshot.height }}</span>
          <button type="button" class="xs-shot-del" title="移除截屏" @click="emit('clearScreenshot')">
            <X :size="12" />
          </button>
        </div>
      </template>

      <!-- 左下无框轻胶囊工具栏（彻底告别灰色 el-select 方框） -->
      <template #prefix>
        <div class="xs-prefix-bar">
          <div class="xs-mode-seg" role="tablist">
            <button
              type="button"
              class="xs-seg-btn"
              :class="{ 'is-active': workspaceMode === 'agent' }"
              :disabled="streaming"
              @click="emit('update:workspaceMode', 'agent')"
            >
              <Sparkles :size="12" />
              <span>自主 Agent</span>
            </button>
            <button
              type="button"
              class="xs-seg-btn"
              :class="{ 'is-active': workspaceMode === 'rag' }"
              :disabled="streaming"
              @click="emit('update:workspaceMode', 'rag')"
            >
              <Bot :size="12" />
              <span>快速问答</span>
            </button>
          </div>

          <!-- 无框知识库 Popover -->
          <el-popover v-model:visible="kbPopOpen" placement="top-start" :width="240" trigger="click">
            <template #reference>
              <button
                type="button"
                class="xs-ghost-pill"
                :class="{ 'is-bound': Boolean(selectedKbName) }"
                :disabled="streaming"
              >
                <BookOpen :size="12" />
                <span class="xs-pill-txt">{{ selectedKbName || '关联知识库' }}</span>
                <ChevronDown :size="11" />
              </button>
            </template>
            <div class="xs-pop-list smlos-thin-scroll">
              <button
                type="button"
                class="xs-pop-row"
                :class="{ 'is-active': !selectedKbId }"
                @click="pickKb(null)"
              >
                <span>全部知识库 / 通用</span>
                <Check v-if="!selectedKbId" :size="13" />
              </button>
              <button
                v-for="kb in knowledgeBases"
                :key="kb.id"
                type="button"
                class="xs-pop-row"
                :class="{ 'is-active': selectedKbId === kb.id }"
                @click="pickKb(kb.id)"
              >
                <span class="xs-pop-name">{{ kb.name }}</span>
                <Check v-if="selectedKbId === kb.id" :size="13" />
              </button>
            </div>
          </el-popover>

          <!-- 无框 AI 模型 Popover -->
          <el-popover v-model:visible="modelPopOpen" placement="top-start" :width="250" trigger="click">
            <template #reference>
              <button
                type="button"
                class="xs-ghost-pill"
                :disabled="streaming || chatProviders.length === 0"
              >
                <span class="xs-pill-txt">{{ activeProvider?.modelName || '选择模型' }}</span>
                <ChevronDown :size="11" />
              </button>
            </template>
            <div class="xs-pop-list smlos-thin-scroll">
              <button
                v-for="p in chatProviders"
                :key="p.id"
                type="button"
                class="xs-pop-row"
                :class="{ 'is-active': selectedProviderId === p.id }"
                @click="pickProvider(p.id)"
              >
                <div class="xs-pop-model">
                  <strong>{{ p.modelName }}</strong>
                  <small>{{ p.name }}</small>
                </div>
                <Check v-if="selectedProviderId === p.id" :size="13" />
              </button>
            </div>
          </el-popover>

          <button
            v-if="supportsReasoningEffort"
            type="button"
            class="xs-ghost-pill"
            :class="{ 'is-bound': Boolean(selectedReasoningEffort) }"
            :disabled="streaming"
            @click="emit('cycleEffort')"
          >
            <Brain :size="12" />
            <span>{{ effortDisplay }}</span>
          </button>

          <button
            v-if="selectedKbId && workspaceMode === 'rag'"
            type="button"
            class="xs-ghost-pill"
            :class="{ 'is-bound': strictKbMode }"
            :disabled="streaming"
            @click="emit('toggleStrict')"
          >
            <Lock :size="12" />
            <span>{{ strictKbMode ? '仅知识库' : '可补充' }}</span>
          </button>

          <button
            v-if="desktopEnv"
            type="button"
            class="xs-ghost-pill"
            :disabled="streaming"
            title="跨应用区域截屏 (Alt+Shift+A)"
            @click="emit('capture')"
          >
            <Scissors :size="12" />
            <span>截屏</span>
          </button>
        </div>
      </template>

      <!-- 右下极简发送 / 停止按钮 -->
      <template #action-list>
        <button
          v-if="streaming"
          type="button"
          class="xs-send-circle is-stop"
          title="停止生成"
          @click="emit('stop')"
        >
          <Square :size="12" />
        </button>
        <button
          v-else
          type="button"
          class="xs-send-circle"
          :disabled="(!hasInputText && !modelValue.trim()) || chatProviders.length === 0"
          title="发送 (Enter)"
          @click="handleSenderSubmit"
        >
          <ArrowUp :size="16" />
        </button>
      </template>
    </XSender>
  </div>
</template>

<style scoped>
.epx-composer-host {
  width: 100%;
}

.smlos-xsender {
  --el-fill-color-blank: var(--color-surface);
  --el-border-color: var(--color-border);
  --el-text-color-primary: var(--color-text);
  --el-text-color-placeholder: var(--color-text-muted);
}

.smlos-xsender :deep(.el-sender) {
  border-radius: 18px !important;
  background: var(--color-surface) !important;
  border: 1px solid var(--color-border) !important;
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.05) !important;
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}

.smlos-xsender :deep(.el-sender:focus-within) {
  border-color: color-mix(in srgb, var(--color-primary) 55%, var(--color-border)) !important;
  box-shadow: 0 6px 24px color-mix(in srgb, var(--color-primary) 12%, transparent) !important;
}

.smlos-xsender :deep(.el-sender-content) {
  padding: 12px 14px 8px !important;
}

.smlos-xsender :deep(.chat-input),
.smlos-xsender :deep([contenteditable]) {
  color: var(--color-text) !important;
  font-size: 14.5px !important;
  line-height: 1.6 !important;
  min-height: 44px;
}

.xs-shot-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 14px 0;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.xs-shot-bar img {
  height: 40px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
}

.xs-shot-del {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
  display: inline-flex;
  padding: 3px;
}

.xs-prefix-bar {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.xs-mode-seg {
  display: inline-flex;
  align-items: center;
  padding: 2px;
  border-radius: 9px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  gap: 2px;
}

.xs-seg-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 9px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.xs-seg-btn.is-active {
  background: var(--color-surface);
  color: var(--color-primary);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.06);
}

.xs-ghost-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 9px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  cursor: pointer;
  max-width: 156px;
  white-space: nowrap;
  transition: background-color 0.14s ease, color 0.14s ease;
}

.xs-ghost-pill:hover:not(:disabled) {
  background: var(--color-hover);
  color: var(--color-text);
}

.xs-ghost-pill.is-bound {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 500;
}

.xs-pill-txt {
  overflow: hidden;
  text-overflow: ellipsis;
}

.xs-send-circle {
  width: 32px;
  height: 32px;
  border: none;
  border-radius: 10px;
  background: var(--color-primary);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color 0.15s ease, transform 0.12s ease;
}

.xs-send-circle:hover:not(:disabled) {
  background: var(--color-primary-hover);
  transform: translateY(-1px);
}

.xs-send-circle.is-stop {
  background: var(--color-danger);
}

.xs-send-circle:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.xs-pop-list {
  max-height: 240px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.xs-pop-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 7px 9px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text);
  font-size: 12.5px;
  cursor: pointer;
  text-align: left;
}

.xs-pop-row:hover {
  background: var(--color-hover);
}

.xs-pop-row.is-active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.xs-pop-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.xs-pop-model {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.xs-pop-model strong {
  font-size: 12.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.xs-pop-model small {
  font-size: 11px;
  color: var(--color-text-muted);
}
</style>
