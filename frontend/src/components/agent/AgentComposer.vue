<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { XSender } from 'vue-element-plus-x'
import {
  ArrowUp,
  BookOpen,
  Bot,
  Brain,
  Check,
  ChevronDown,
  FileText,
  Image as ImageIcon,
  Loader2,
  Lock,
  Plus,
  Scissors,
  Sparkles,
  Square,
  Terminal,
  Upload,
  X,
} from 'lucide-vue-next'
import type { KnowledgeBaseItem } from '@/services/knowledge'
import type { ProviderItem } from '@/services/providers'
import type { SlashCommandItem } from '@/services/skills'

export interface ComposerAttachmentItem {
  id: string
  name: string
  kind: 'kb-doc' | 'temp-text'
  status: 'uploading' | 'done' | 'error'
  progress?: number
  kbName?: string
  contentSnippet?: string
  errorMsg?: string
}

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
  pendingAttachments?: ComposerAttachmentItem[]
  slashCommands?: SlashCommandItem[]
  activeCommand?: SlashCommandItem | null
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
  uploadFiles: [files: File[]]
  removeAttachment: [id: string]
  selectCommand: [cmd: SlashCommandItem]
  clearCommand: []
  submit: [text: string]
  stop: []
}>()

const senderRef = ref<InstanceType<typeof XSender> | null>(null)
const imageInputRef = ref<HTMLInputElement | null>(null)
const docInputRef = ref<HTMLInputElement | null>(null)

const plusPopOpen = ref(false)
const kbPopOpen = ref(false)
const modelPopOpen = ref(false)
const hasInputText = ref(false)

// 拖拽上传状态（用计数防止子元素 dragleave 闪烁）
const dragDepth = ref(0)
const isDraggingOver = computed(() => dragDepth.value > 0)

// `/` 快捷命令悬浮面板状态
const slashDismissed = ref(false)
const slashActiveIdx = ref(0)

const slashQuery = computed<string | null>(() => {
  const raw = props.modelValue || ''
  if (!raw.startsWith('/')) return null
  if (raw.includes('\n') || raw.includes(' ')) return null
  return raw.slice(1).trim().toLowerCase()
})

const filteredSlashCommands = computed<SlashCommandItem[]>(() => {
  if (slashQuery.value === null) return []
  const all = props.slashCommands ?? []
  const q = slashQuery.value
  if (!q) return all
  return all.filter(
    (c) =>
      c.command.toLowerCase().includes(q) ||
      c.label.toLowerCase().includes(q) ||
      c.description.toLowerCase().includes(q) ||
      c.badge.toLowerCase().includes(q),
  )
})

const showSlashMenu = computed(
  () => !props.streaming && !slashDismissed.value && slashQuery.value !== null && filteredSlashCommands.value.length > 0,
)

watch(slashQuery, () => {
  slashDismissed.value = false
  slashActiveIdx.value = 0
})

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

const hasHeaderContent = computed(
  () =>
    Boolean(props.activeCommand) ||
    Boolean(props.pendingScreenshot) ||
    Boolean(props.pendingAttachments && props.pendingAttachments.length > 0),
)

const canSubmit = computed(() => {
  if (props.chatProviders.length === 0) return false
  return Boolean(
    hasInputText.value ||
      props.modelValue.trim() ||
      props.activeCommand ||
      props.pendingScreenshot ||
      (props.pendingAttachments && props.pendingAttachments.some((a) => a.status === 'done')),
  )
})

function toggleMenu(target: 'plus' | 'kb' | 'model') {
  if (target === 'plus') {
    const next = !plusPopOpen.value
    kbPopOpen.value = false
    modelPopOpen.value = false
    plusPopOpen.value = next
  } else if (target === 'kb') {
    const next = !kbPopOpen.value
    plusPopOpen.value = false
    modelPopOpen.value = false
    kbPopOpen.value = next
  } else {
    const next = !modelPopOpen.value
    plusPopOpen.value = false
    kbPopOpen.value = false
    modelPopOpen.value = next
  }
}

function closeAllMenus() {
  plusPopOpen.value = false
  kbPopOpen.value = false
  modelPopOpen.value = false
}

function handleSenderChange() {
  const txt = senderRef.value?.getModelValue()?.text ?? ''
  hasInputText.value = Boolean(txt.trim())
  emit('update:modelValue', txt)
}

function pickSlashCommand(item: SlashCommandItem) {
  slashDismissed.value = true
  senderRef.value?.clear()
  hasInputText.value = false
  emit('update:modelValue', '')
  emit('selectCommand', item)
  senderRef.value?.focus()
}

function handleComposerKeydownCapture(e: KeyboardEvent) {
  if (showSlashMenu.value) {
    const list = filteredSlashCommands.value
    if (e.key === 'ArrowDown') {
      e.preventDefault()
      e.stopPropagation()
      slashActiveIdx.value = (slashActiveIdx.value + 1) % list.length
      return
    }
    if (e.key === 'ArrowUp') {
      e.preventDefault()
      e.stopPropagation()
      slashActiveIdx.value = (slashActiveIdx.value - 1 + list.length) % list.length
      return
    }
    if (e.key === 'Enter' || e.key === 'Tab') {
      const picked = list[slashActiveIdx.value]
      if (picked) {
        e.preventDefault()
        e.stopPropagation()
        pickSlashCommand(picked)
        return
      }
    }
    if (e.key === 'Escape') {
      e.preventDefault()
      e.stopPropagation()
      slashDismissed.value = true
      return
    }
  }
  // 空输入按 Backspace 快捷移除当前激活的 /command 胶囊
  if (e.key === 'Backspace' && props.activeCommand && !(props.modelValue || '').length) {
    emit('clearCommand')
  }
}

function handleSenderSubmit() {
  if (props.streaming) return
  if (showSlashMenu.value) {
    const picked = filteredSlashCommands.value[slashActiveIdx.value]
    if (picked) {
      pickSlashCommand(picked)
      return
    }
  }
  const raw = (senderRef.value?.getModelValue()?.text ?? props.modelValue ?? '').trim()
  const fallback = props.activeCommand?.defaultGoal || (props.pendingScreenshot ? '请解析这张图片内容并结合知识库讲解要点' : '')
  const finalTxt = raw || fallback
  if (!finalTxt) return
  emit('submit', finalTxt)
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

function triggerCapture() {
  closeAllMenus()
  emit('capture')
}

function triggerImagePicker() {
  closeAllMenus()
  imageInputRef.value?.click()
}

function triggerDocPicker() {
  closeAllMenus()
  docInputRef.value?.click()
}

function triggerSlashPalette() {
  closeAllMenus()
  slashDismissed.value = false
  senderRef.value?.setText('/')
  hasInputText.value = true
  emit('update:modelValue', '/')
  senderRef.value?.focus()
}

function handleFileInputChange(e: Event) {
  const input = e.target as HTMLInputElement
  const files = input.files ? Array.from(input.files) : []
  input.value = ''
  if (files.length > 0) {
    emit('uploadFiles', files)
  }
}

function handleDragEnter(e: DragEvent) {
  if (!e.dataTransfer?.types?.includes('Files')) return
  dragDepth.value += 1
}

function handleDragOver(e: DragEvent) {
  if (e.dataTransfer) {
    e.dataTransfer.dropEffect = 'copy'
  }
}

function handleDragLeave() {
  dragDepth.value = Math.max(0, dragDepth.value - 1)
}

function handleDrop(e: DragEvent) {
  dragDepth.value = 0
  if (props.streaming) return
  const files = e.dataTransfer?.files ? Array.from(e.dataTransfer.files) : []
  if (files.length > 0) {
    emit('uploadFiles', files)
  }
}

function handlePaste(e: ClipboardEvent) {
  if (props.streaming) return
  const items = e.clipboardData?.items
  if (!items) return
  const pastedFiles: File[] = []
  for (let i = 0; i < items.length; i += 1) {
    const it = items[i]
    if (it && it.kind === 'file') {
      const f = it.getAsFile()
      if (f) pastedFiles.push(f)
    }
  }
  if (pastedFiles.length > 0) {
    e.preventDefault()
    emit('uploadFiles', pastedFiles)
  }
}
</script>

<template>
  <div
    class="epx-composer-host"
    :class="{ 'is-drag-over': isDraggingOver }"
    @keydown.capture="handleComposerKeydownCapture"
    @dragenter.prevent="handleDragEnter"
    @dragover.prevent="handleDragOver"
    @dragleave.prevent="handleDragLeave"
    @drop.prevent="handleDrop"
    @paste="handlePaste"
  >
    <!-- 隐藏文件选择器 -->
    <input
      ref="imageInputRef"
      type="file"
      accept="image/png,image/jpeg,image/webp,image/gif"
      class="xs-hidden-input"
      @change="handleFileInputChange"
    />
    <input
      ref="docInputRef"
      type="file"
      multiple
      accept=".pdf,.docx,.pptx,.xlsx,.md,.txt,.csv"
      class="xs-hidden-input"
      @change="handleFileInputChange"
    />

    <!-- 拖拽释放浮层 -->
    <transition name="xs-fade">
      <div v-if="isDraggingOver" class="xs-drop-overlay">
        <div class="xs-drop-pill">
          <Upload :size="16" />
          <span>释放文件：图片直接识图提问，文档自动入库解析</span>
        </div>
      </div>
    </transition>

    <!-- `/` 快捷命令与 SKILL 悬浮面板（无白边紧凑设计） -->
    <transition name="xs-fade">
      <div v-if="showSlashMenu" class="xs-slash-menu smlos-thin-scroll" role="listbox">
        <div class="xs-slash-head">
          <span>快捷命令与 SKILL</span>
          <small>↑↓ 选择 · Enter 确认</small>
        </div>
        <button
          v-for="(cmd, idx) in filteredSlashCommands"
          :key="cmd.id"
          type="button"
          class="xs-slash-row"
          :class="{ 'is-active': idx === slashActiveIdx }"
          @mouseenter="slashActiveIdx = idx"
          @mousedown.prevent="pickSlashCommand(cmd)"
        >
          <div class="xs-slash-left">
            <span class="xs-slash-cmd">/{{ cmd.command }}</span>
            <span class="xs-slash-label">{{ cmd.label }}</span>
          </div>
          <span class="xs-slash-badge" :class="{ 'is-local': cmd.skill?.source === 'local' }">
            {{ cmd.badge }}
          </span>
          <p class="xs-slash-desc">{{ cmd.description }}</p>
        </button>
      </div>
    </transition>

    <XSender
      ref="senderRef"
      variant="updown"
      submit-type="enter"
      :placeholder="
        activeCommand
          ? `已激活 /${activeCommand.command}（${activeCommand.label}），输入具体主题或直接回车执行…`
          : placeholder
      "
      :loading="streaming"
      :disabled="streaming"
      class="smlos-xsender"
      @change="handleSenderChange"
      @submit="handleSenderSubmit"
      @cancel="emit('stop')"
    >
      <!-- 顶部插槽：激活的 /SKILL 胶囊 + 截屏缩略图 + 上传文档附件条 -->
      <template v-if="hasHeaderContent" #header>
        <div class="xs-header-bar">
          <!-- 激活的 / 快捷命令或 SKILL 标签 -->
          <div v-if="activeCommand" class="xs-skill-chip">
            <Sparkles :size="12" />
            <strong>/{{ activeCommand.command }}</strong>
            <span>{{ activeCommand.label }}</span>
            <button type="button" class="xs-chip-del" title="移除指令" @click="emit('clearCommand')">
              <X :size="11" />
            </button>
          </div>

          <!-- 视觉图片 / 截屏缩略图 -->
          <div v-if="pendingScreenshot" class="xs-shot-chip">
            <img :src="pendingScreenshot.dataUrl" alt="视觉附件" />
            <span>视觉附件 · {{ pendingScreenshot.width }}×{{ pendingScreenshot.height }}</span>
            <button type="button" class="xs-chip-del" title="移除图片" @click="emit('clearScreenshot')">
              <X :size="11" />
            </button>
          </div>

          <!-- 文档上传 / 临时上下文附件 -->
          <div
            v-for="att in pendingAttachments || []"
            :key="att.id"
            class="xs-file-chip"
            :class="`is-${att.status}`"
          >
            <Loader2 v-if="att.status === 'uploading'" :size="12" class="xs-spin" />
            <FileText v-else :size="12" />
            <span class="xs-file-name">{{ att.name }}</span>
            <small v-if="att.status === 'uploading'">{{ att.progress ?? 0 }}%</small>
            <small v-else-if="att.status === 'done' && att.kind === 'kb-doc'">
              已入库{{ att.kbName ? `·${att.kbName}` : '' }}
            </small>
            <small v-else-if="att.status === 'done' && att.kind === 'temp-text'">临时上下文</small>
            <small v-else-if="att.status === 'error'">{{ att.errorMsg || '失败' }}</small>
            <button type="button" class="xs-chip-del" title="移除" @click="emit('removeAttachment', att.id)">
              <X :size="11" />
            </button>
          </div>
        </div>
      </template>

      <!-- 左下工具栏：最左侧为 + 联合功能入口，其次模式切换、知识库、模型 -->
      <template #prefix>
        <div class="xs-prefix-bar">
          <!-- 最左侧 `+` 联合功能入口（截屏 + 上传图片 + 上传文档 + `/` 命令） -->
          <el-popover
            :visible="plusPopOpen"
            placement="top-start"
            :width="220"
            :show-arrow="false"
            :offset="6"
            popper-class="smlos-clean-popover"
            trigger="manual"
            @update:visible="(v: boolean) => (plusPopOpen = v)"
          >
            <template #reference>
              <button
                type="button"
                class="xs-plus-btn"
                :class="{ 'is-open': plusPopOpen }"
                :disabled="streaming"
                aria-label="添加截屏、图片、文档或快捷命令"
                @click.stop="toggleMenu('plus')"
              >
                <Plus :size="15" />
              </button>
            </template>
            <div class="xs-pop-list" @click.stop>
              <button v-if="desktopEnv" type="button" class="xs-pop-row" @click="triggerCapture">
                <span class="xs-pop-ico-txt">
                  <Scissors :size="13" />
                  <span>区域截屏问 AI</span>
                </span>
                <kbd class="xs-kbd">Alt+Shift+A</kbd>
              </button>
              <button type="button" class="xs-pop-row" @click="triggerImagePicker">
                <span class="xs-pop-ico-txt">
                  <ImageIcon :size="13" />
                  <span>上传图片 / 题目截图</span>
                </span>
              </button>
              <button type="button" class="xs-pop-row" @click="triggerDocPicker">
                <span class="xs-pop-ico-txt">
                  <Upload :size="13" />
                  <span>上传课程文档</span>
                </span>
                <small class="xs-pop-hint">可拖拽</small>
              </button>
              <button type="button" class="xs-pop-row" @click="triggerSlashPalette">
                <span class="xs-pop-ico-txt">
                  <Terminal :size="13" />
                  <span>快捷命令 / SKILL</span>
                </span>
                <kbd class="xs-kbd">/</kbd>
              </button>
            </div>
          </el-popover>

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

          <!-- 无白带知识库 Popover -->
          <el-popover
            :visible="kbPopOpen"
            placement="top-start"
            :width="230"
            :show-arrow="false"
            :offset="6"
            popper-class="smlos-clean-popover"
            trigger="manual"
            @update:visible="(v: boolean) => (kbPopOpen = v)"
          >
            <template #reference>
              <button
                type="button"
                class="xs-ghost-pill"
                :class="{ 'is-bound': Boolean(selectedKbName) }"
                :disabled="streaming"
                @click.stop="toggleMenu('kb')"
              >
                <BookOpen :size="12" />
                <span class="xs-pill-txt">{{ selectedKbName || '关联知识库' }}</span>
                <ChevronDown :size="11" />
              </button>
            </template>
            <div class="xs-pop-list smlos-thin-scroll" @click.stop>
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

          <!-- 无白带 AI 模型 Popover -->
          <el-popover
            :visible="modelPopOpen"
            placement="top-start"
            :width="236"
            :show-arrow="false"
            :offset="6"
            popper-class="smlos-clean-popover"
            trigger="manual"
            @update:visible="(v: boolean) => (modelPopOpen = v)"
          >
            <template #reference>
              <button
                type="button"
                class="xs-ghost-pill"
                :disabled="streaming || chatProviders.length === 0"
                @click.stop="toggleMenu('model')"
              >
                <span class="xs-pill-txt">{{ activeProvider?.modelName || '选择模型' }}</span>
                <ChevronDown :size="11" />
              </button>
            </template>
            <div class="xs-pop-list smlos-thin-scroll" @click.stop>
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
        </div>
      </template>

      <!-- 右下极简发送 / 停止按钮 -->
      <template #action-list>
        <button
          v-if="streaming"
          type="button"
          class="xs-send-circle is-stop"
          aria-label="停止生成"
          @click="emit('stop')"
        >
          <Square :size="12" />
        </button>
        <button
          v-else
          type="button"
          class="xs-send-circle"
          :disabled="!canSubmit"
          aria-label="发送"
          @click="handleSenderSubmit"
        >
          <ArrowUp :size="16" />
        </button>
      </template>
    </XSender>

    <!-- 点击外部时关闭手动控制的弹层 -->
    <div v-if="plusPopOpen || kbPopOpen || modelPopOpen" class="xs-pop-backdrop" @click="closeAllMenus" />
  </div>
</template>

<style scoped>
.epx-composer-host {
  position: relative;
  width: 100%;
}

.xs-hidden-input {
  display: none;
}

.xs-pop-backdrop {
  position: fixed;
  inset: 0;
  z-index: 1990;
  background: transparent;
}

.xs-drop-overlay {
  position: absolute;
  inset: -4px;
  z-index: 30;
  border-radius: 20px;
  border: 2px dashed var(--color-primary);
  background: color-mix(in srgb, var(--color-primary-soft) 86%, var(--color-surface));
  display: flex;
  align-items: center;
  justify-content: center;
  pointer-events: none;
}

.xs-drop-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 9px 16px;
  border-radius: 999px;
  background: var(--color-surface);
  color: var(--color-primary);
  font-size: 13px;
  font-weight: 600;
  box-shadow: 0 8px 24px color-mix(in srgb, var(--color-primary) 18%, transparent);
}

/* `/` 快捷命令与 SKILL 悬浮面板 */
.xs-slash-menu {
  position: absolute;
  left: 0;
  right: 0;
  bottom: calc(100% + 8px);
  z-index: 50;
  max-height: 290px;
  overflow-y: auto;
  padding: 6px;
  border-radius: 14px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 14px 36px rgba(15, 23, 42, 0.14);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.xs-slash-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px 6px;
  font-size: 11px;
  font-weight: 600;
  color: var(--color-text-muted);
}

.xs-slash-head small {
  font-weight: 400;
  font-size: 10.5px;
}

.xs-slash-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  row-gap: 2px;
  column-gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: var(--color-text);
  text-align: left;
  cursor: pointer;
  transition: background-color 0.12s ease;
}

.xs-slash-row.is-active,
.xs-slash-row:hover {
  background: var(--color-primary-soft);
}

.xs-slash-left {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.xs-slash-cmd {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12.5px;
  font-weight: 700;
  color: var(--color-primary);
  white-space: nowrap;
}

.xs-slash-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.xs-slash-badge {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  border: 1px solid var(--color-border);
  white-space: nowrap;
  align-self: center;
}

.xs-slash-badge.is-local {
  background: color-mix(in srgb, var(--color-success) 14%, transparent);
  color: var(--color-success);
  border-color: color-mix(in srgb, var(--color-success) 30%, transparent);
}

.xs-slash-desc {
  grid-column: 1 / -1;
  margin: 0;
  font-size: 11.5px;
  color: var(--color-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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

.xs-header-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 9px 14px 0;
}

.xs-skill-chip,
.xs-shot-chip,
.xs-file-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 9px;
  border-radius: 9px;
  font-size: 12px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text);
  max-width: 260px;
}

.xs-skill-chip {
  background: var(--color-primary-soft);
  border-color: color-mix(in srgb, var(--color-primary) 30%, var(--color-border));
  color: var(--color-primary);
}

.xs-skill-chip strong {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11.5px;
}

.xs-shot-chip img {
  height: 22px;
  width: 28px;
  object-fit: cover;
  border-radius: 5px;
  border: 1px solid var(--color-border);
}

.xs-file-chip.is-error {
  border-color: color-mix(in srgb, var(--color-danger) 40%, var(--color-border));
  color: var(--color-danger);
}

.xs-file-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 130px;
}

.xs-file-chip small {
  font-size: 11px;
  color: var(--color-text-muted);
  white-space: nowrap;
}

.xs-chip-del {
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.7;
  cursor: pointer;
  display: inline-flex;
  padding: 2px;
  border-radius: 4px;
}

.xs-chip-del:hover {
  opacity: 1;
  background: rgba(15, 23, 42, 0.08);
}

.xs-spin {
  animation: xs-rot 1s linear infinite;
}

@keyframes xs-rot {
  to {
    transform: rotate(360deg);
  }
}

.xs-prefix-bar {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.xs-plus-btn {
  width: 28px;
  height: 28px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  flex-shrink: 0;
  transition: background-color 0.14s ease, color 0.14s ease, border-color 0.14s ease, transform 0.15s ease;
}

.xs-plus-btn:hover:not(:disabled),
.xs-plus-btn.is-open {
  background: var(--color-primary-soft);
  border-color: color-mix(in srgb, var(--color-primary) 40%, var(--color-border));
  color: var(--color-primary);
}

.xs-plus-btn.is-open {
  transform: rotate(45deg);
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
  transition: background-color 0.12s ease;
}

.xs-pop-row:hover {
  background: var(--color-hover);
}

.xs-pop-row.is-active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.xs-pop-ico-txt {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.xs-kbd {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 5px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-muted);
}

.xs-pop-hint {
  font-size: 10.5px;
  color: var(--color-text-muted);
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

.xs-fade-enter-active,
.xs-fade-leave-active {
  transition: opacity 0.14s ease, transform 0.14s ease;
}

.xs-fade-enter-from,
.xs-fade-leave-to {
  opacity: 0;
  transform: translateY(4px);
}
</style>
