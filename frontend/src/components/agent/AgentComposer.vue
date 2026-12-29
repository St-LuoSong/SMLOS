<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { XSender } from 'vue-element-plus-x'
import {
  ArrowUp,
  AtSign,
  BookOpen,
  Bot,
  Brain,
  Check,
  ChevronDown,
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
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import type { KnowledgeBaseItem } from '@/services/knowledge'
import type { ProviderItem } from '@/services/providers'
import type { SlashCommandItem } from '@/services/skills'
import { formatFileSize, type SessionAttachment } from '@/utils/sessionAttachmentExtractor'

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
  sessionAttachments?: SessionAttachment[]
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
  attachFiles: [files: File[]]
  removeAttachment: [id: string]
  selectCommand: [cmd: SlashCommandItem]
  clearCommand: []
  submit: [text: string]
  stop: []
}>()

const hostRef = ref<HTMLElement | null>(null)
const senderRef = ref<InstanceType<typeof XSender> | null>(null)
const imageInputRef = ref<HTMLInputElement | null>(null)
const docInputRef = ref<HTMLInputElement | null>(null)

const plusPopOpen = ref(false)
const modelPopOpen = ref(false)
const hasInputText = ref(false)
const caretSyncTick = ref(0)

// 防重入同步锁：XSender.setText 底层是异步光标插入（insertText），非覆盖替换；
// 通过原子 clear -> insert + 锁机制彻底阻断 watch(modelValue) 与 @change 回环重复插入。
let isSyncingEditor = false
let lastSyncedText = ''
let syncUnlockTimer: number | null = null

// 拖拽上传状态（捕获阶段 + 浮层直承 + 全局 dragend/drop/blur 兜底，彻底绕过 XSender 内部 drop.stopPropagation）
const isDraggingOver = ref(false)
let dragResetTimer: number | null = null

function clearDragState() {
  isDraggingOver.value = false
  if (dragResetTimer !== null) {
    window.clearTimeout(dragResetTimer)
    dragResetTimer = null
  }
}

function handleWindowDragEnd() {
  clearDragState()
}

function handleWindowDropFallback(e: DragEvent) {
  // 防止 Electron 窗口因文件落在输入框边缘外 2px 而触发页面跳转
  if (e.dataTransfer?.types?.includes('Files')) {
    e.preventDefault()
  }
  clearDragState()
}

onMounted(() => {
  window.addEventListener('dragend', handleWindowDragEnd)
  window.addEventListener('drop', handleWindowDropFallback)
  window.addEventListener('blur', handleWindowDragEnd)
})

onBeforeUnmount(() => {
  clearDragState()
  if (syncUnlockTimer !== null) {
    window.clearTimeout(syncUnlockTimer)
    syncUnlockTimer = null
  }
  window.removeEventListener('dragend', handleWindowDragEnd)
  window.removeEventListener('drop', handleWindowDropFallback)
  window.removeEventListener('blur', handleWindowDragEnd)
})

// ==================== 光标感知触发器：支持行首 / 段中 / 段尾触发 `/` 与 `@` ====================
interface TriggerToken {
  kind: 'slash' | 'mention'
  start: number
  end: number
  query: string
}

function serializeFragmentWithNewlines(root: Node): string {
  const parts: string[] = []
  const blockTags = new Set(['DIV', 'P', 'LI', 'PRE', 'BLOCKQUOTE'])

  function walk(node: Node) {
    if (node.nodeType === Node.TEXT_NODE) {
      parts.push((node.textContent || '').replace(/\u200B/g, ''))
      return
    }
    if (node.nodeType === Node.ELEMENT_NODE) {
      const el = node as Element
      const tag = el.tagName
      if (tag === 'BR') {
        parts.push('\n')
        return
      }
      const isBlock = blockTags.has(tag)
      if (isBlock && parts.length > 0 && !parts[parts.length - 1]?.endsWith('\n')) {
        parts.push('\n')
      }
      el.childNodes.forEach(walk)
    }
  }

  root.childNodes.forEach(walk)
  return parts.join('')
}

function getCaretOffsetInSender(fullText: string): number {
  const host = hostRef.value
  if (!host) return fullText.length
  const richEl = host.querySelector('.chat-rich-text')
  const sel = window.getSelection()
  if (!richEl || !sel || sel.rangeCount === 0 || !sel.anchorNode || !richEl.contains(sel.anchorNode)) {
    return fullText.length
  }
  try {
    const range = document.createRange()
    range.selectNodeContents(richEl)
    range.setEnd(sel.anchorNode, sel.anchorOffset)
    const beforeWithNl = serializeFragmentWithNewlines(range.cloneContents()).replace(/\r\n/g, '\n')
    const normalizedFull = fullText.replace(/\r\n/g, '\n')
    if (normalizedFull.startsWith(beforeWithNl)) {
      return beforeWithNl.length
    }
    // 兜底：按非换行字符数精准对齐，防止富文本空行导致偏移
    const targetVisible = beforeWithNl.replace(/\n/g, '').length
    let seen = 0
    for (let i = 0; i < normalizedFull.length; i += 1) {
      if (normalizedFull[i] !== '\n') seen += 1
      if (seen >= targetVisible) {
        return beforeWithNl.endsWith('\n') && normalizedFull[i + 1] === '\n' ? i + 2 : i + 1
      }
    }
    return normalizedFull.length
  } catch {
    return fullText.length
  }
}

function syncCaretSoon() {
  caretSyncTick.value += 1
}

const activeTrigger = computed<TriggerToken | null>(() => {
  // 依赖 caretSyncTick 使光标在段中移动时即时重算
  void caretSyncTick.value
  const raw = props.modelValue || ''
  if (!raw) return null
  const caret = getCaretOffsetInSender(raw)
  const before = raw.slice(0, caret)
  if (!before) return null

  // 从光标往前找紧邻的非空白连续段中的最后一个 `/` 或 `@`
  const m = before.match(/([/@])([^\s/@\r\n]*)$/)
  if (!m) return null
  const sym = m[1]
  const query = (m[2] || '').toLowerCase()
  const start = before.length - m[0].length

  if (sym === '/') {
    // 排除 URL 中的 `http://` / `https://` 或路径双斜杠 `//`
    const prevChar = start > 0 ? before[start - 1] : ''
    if (prevChar === ':' || prevChar === '/') return null
    return { kind: 'slash', start, end: caret, query }
  }

  return { kind: 'mention', start, end: caret, query }
})

// ==================== `/` 快捷命令与 SKILL 悬浮面板 ====================
const slashDismissed = ref(false)
const slashActiveIdx = ref(0)

const slashMatch = computed(() =>
  activeTrigger.value?.kind === 'slash' ? activeTrigger.value : null,
)

const filteredSlashCommands = computed<SlashCommandItem[]>(() => {
  if (!slashMatch.value) return []
  const all = props.slashCommands ?? []
  const q = slashMatch.value.query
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
  () =>
    !props.streaming &&
    !slashDismissed.value &&
    slashMatch.value !== null &&
    filteredSlashCommands.value.length > 0,
)

// ==================== `@` 知识库自动联想悬浮面板 ====================
const mentionDismissed = ref(false)
const mentionActiveIdx = ref(0)

const mentionMatch = computed(() =>
  activeTrigger.value?.kind === 'mention' ? activeTrigger.value : null,
)

interface MentionKbOption {
  id: string | null
  name: string
  subtitle: string
}

const filteredMentionKbs = computed<MentionKbOption[]>(() => {
  if (!mentionMatch.value) return []
  const q = mentionMatch.value.query
  const list: MentionKbOption[] = props.knowledgeBases
    .filter((kb) => {
      if (!q) return true
      return (
        kb.name.toLowerCase().includes(q) ||
        (kb.category || '').toLowerCase().includes(q) ||
        (kb.description || '').toLowerCase().includes(q)
      )
    })
    .map((kb) => ({
      id: kb.id,
      name: kb.name,
      subtitle: kb.category || (kb.description ? kb.description.slice(0, 32) : '课程知识库'),
    }))

  if (!q && props.selectedKbId) {
    list.push({
      id: null,
      name: '取消关联知识库（通用模式）',
      subtitle: '不限定单个课程库，按需全局问答',
    })
  }
  return list
})

const showMentionMenu = computed(
  () =>
    !props.streaming &&
    !mentionDismissed.value &&
    mentionMatch.value !== null,
)

watch(
  () => `${slashMatch.value?.start ?? -1}:${slashMatch.value?.query ?? ''}`,
  () => {
    slashDismissed.value = false
    slashActiveIdx.value = 0
  },
)

watch(
  () => `${mentionMatch.value?.start ?? -1}:${mentionMatch.value?.query ?? ''}`,
  () => {
    mentionDismissed.value = false
    mentionActiveIdx.value = 0
  },
)

function restoreCaretOffsetInSender(targetOffset: number): void {
  const host = hostRef.value
  if (!host) return
  const richEl = host.querySelector('.chat-rich-text')
  const sel = window.getSelection()
  if (!richEl || !sel) return

  const blockTags = new Set(['DIV', 'P', 'LI', 'PRE', 'BLOCKQUOTE'])
  let remaining = Math.max(0, targetOffset)
  let placed = false
  let hasPriorTextOrBlock = false

  function walk(node: Node) {
    if (placed) return
    if (node.nodeType === Node.TEXT_NODE) {
      const raw = node.textContent || ''
      let cleanLen = 0
      for (let i = 0; i < raw.length; i += 1) {
        if (raw[i] !== '\u200B') {
          if (remaining === 0) {
            const range = document.createRange()
            range.setStart(node, i)
            range.collapse(true)
            sel!.removeAllRanges()
            sel!.addRange(range)
            placed = true
            return
          }
          remaining -= 1
          cleanLen += 1
        }
      }
      if (cleanLen > 0) hasPriorTextOrBlock = true
      if (remaining === 0) {
        const range = document.createRange()
        range.setStart(node, raw.length)
        range.collapse(true)
        sel!.removeAllRanges()
        sel!.addRange(range)
        placed = true
      }
      return
    }
    if (node.nodeType === Node.ELEMENT_NODE) {
      const el = node as Element
      const tag = el.tagName
      if (tag === 'BR') {
        if (remaining > 0) remaining -= 1
        return
      }
      const isBlock = blockTags.has(tag)
      if (isBlock && hasPriorTextOrBlock) {
        if (remaining > 0) remaining -= 1
      }
      if (isBlock) hasPriorTextOrBlock = true
      el.childNodes.forEach(walk)
    }
  }

  richEl.childNodes.forEach(walk)
}

async function replaceEditorText(nextText: string, targetCaret?: number): Promise<void> {
  const sender = senderRef.value
  if (!sender) return
  isSyncingEditor = true
  lastSyncedText = nextText
  if (syncUnlockTimer !== null) {
    window.clearTimeout(syncUnlockTimer)
    syncUnlockTimer = null
  }
  try {
    // 1. 原子清空节点，确保后续写入不会叠加到旧文本上
    sender.clear()
    await nextTick()
    if (nextText) {
      sender.focus()
      await sender.setText(nextText)
      await nextTick()
      if (typeof targetCaret === 'number') {
        restoreCaretOffsetInSender(targetCaret)
      }
    } else {
      sender.focus()
    }
    hasInputText.value = Boolean(nextText.trim())
    emit('update:modelValue', nextText)
  } finally {
    syncUnlockTimer = window.setTimeout(() => {
      isSyncingEditor = false
      syncUnlockTimer = null
      syncCaretSoon()
    }, 40)
  }
}

watch(
  () => props.modelValue,
  (next) => {
    if (isSyncingEditor || next === lastSyncedText) return
    const current = senderRef.value?.getModelValue()?.text ?? ''
    if (next !== current && senderRef.value) {
      void replaceEditorText(next)
    } else {
      lastSyncedText = next
      hasInputText.value = Boolean(next.trim())
    }
  },
)

const attachmentsList = computed(() => props.sessionAttachments ?? [])

const hasTrayContent = computed(
  () =>
    attachmentsList.value.length > 0 ||
    Boolean(props.selectedKbName) ||
    Boolean(props.activeCommand),
)

const hasReadyImage = computed(() =>
  attachmentsList.value.some((a) => a.kind === 'image' && a.status === 'ready'),
)

const hasAnyReadingAttachment = computed(() =>
  attachmentsList.value.some((a) => a.status === 'reading'),
)

const canSubmit = computed(() => {
  if (props.chatProviders.length === 0 || hasAnyReadingAttachment.value) return false
  return Boolean(
    hasInputText.value ||
      props.modelValue.trim() ||
      props.activeCommand ||
      attachmentsList.value.some((a) => a.status === 'ready'),
  )
})

function toggleMenu(target: 'plus' | 'model') {
  if (target === 'plus') {
    const next = !plusPopOpen.value
    modelPopOpen.value = false
    plusPopOpen.value = next
  } else {
    const next = !modelPopOpen.value
    plusPopOpen.value = false
    modelPopOpen.value = next
  }
}

function closeAllMenus() {
  plusPopOpen.value = false
  modelPopOpen.value = false
}

function handleSenderChange() {
  if (isSyncingEditor) return
  const txt = senderRef.value?.getModelValue()?.text ?? ''
  lastSyncedText = txt
  hasInputText.value = Boolean(txt.trim())
  emit('update:modelValue', txt)
  syncCaretSoon()
}

function spliceOutTriggerToken(token: TriggerToken | null): void {
  const current = (senderRef.value?.getModelValue()?.text ?? props.modelValue ?? '').replace(/\r\n/g, '\n')
  if (!token) {
    void replaceEditorText('')
    return
  }
  const left = current.slice(0, token.start)
  const right = current.slice(token.end)
  const merged = `${left}${right}`.replace(/^\s+$/, '')
  void replaceEditorText(merged, token.start)
}

function pickSlashCommand(item: SlashCommandItem) {
  const token = slashMatch.value
  slashDismissed.value = true
  spliceOutTriggerToken(token)
  emit('selectCommand', item)
}

function pickMentionKb(option: MentionKbOption) {
  const token = mentionMatch.value
  mentionDismissed.value = true
  spliceOutTriggerToken(token)
  emit('selectKb', option.id)
}

function handleComposerKeydownCapture(e: KeyboardEvent) {
  // 优先处理 `/` 快捷命令键盘导航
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

  // 处理 `@` 知识库自动联想键盘导航
  if (showMentionMenu.value) {
    const list = filteredMentionKbs.value
    if (e.key === 'ArrowDown' && list.length > 0) {
      e.preventDefault()
      e.stopPropagation()
      mentionActiveIdx.value = (mentionActiveIdx.value + 1) % list.length
      return
    }
    if (e.key === 'ArrowUp' && list.length > 0) {
      e.preventDefault()
      e.stopPropagation()
      mentionActiveIdx.value = (mentionActiveIdx.value - 1 + list.length) % list.length
      return
    }
    if ((e.key === 'Enter' || e.key === 'Tab') && list.length > 0) {
      const picked = list[mentionActiveIdx.value]
      if (picked) {
        e.preventDefault()
        e.stopPropagation()
        pickMentionKb(picked)
        return
      }
    }
    if (e.key === 'Escape') {
      e.preventDefault()
      e.stopPropagation()
      mentionDismissed.value = true
      return
    }
  }

  // 空输入按 Backspace 依次移除激活的 /SKILL 或 @知识库
  if (e.key === 'Backspace' && !(props.modelValue || '').length) {
    if (props.activeCommand) {
      emit('clearCommand')
    } else if (props.selectedKbId) {
      emit('selectKb', null)
    }
  }
}

function handleSenderSubmit() {
  if (props.streaming || hasAnyReadingAttachment.value) return
  if (showSlashMenu.value) {
    const picked = filteredSlashCommands.value[slashActiveIdx.value]
    if (picked) {
      pickSlashCommand(picked)
      return
    }
  }
  if (showMentionMenu.value && filteredMentionKbs.value.length > 0) {
    const picked = filteredMentionKbs.value[mentionActiveIdx.value]
    if (picked) {
      pickMentionKb(picked)
      return
    }
  }
  const raw = (senderRef.value?.getModelValue()?.text ?? props.modelValue ?? '').trim()
  const fallback =
    props.activeCommand?.defaultGoal ||
    (hasReadyImage.value
      ? '请解析这张图片中的公式、题目或内容，并给出清晰解答与要点'
      : attachmentsList.value.some((a) => a.status === 'ready')
        ? '请结合我附带的会话文档内容进行梳理与解答'
        : '')
  const finalTxt = raw || fallback
  if (!finalTxt) return
  emit('submit', finalTxt)
  void replaceEditorText('')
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

async function triggerAtMention() {
  closeAllMenus()
  mentionDismissed.value = false
  senderRef.value?.focus()
  // XSender.setText 是光标处插入语义：仅插入单个 '@'，绝不把全文再次传入造成重复
  await senderRef.value?.setText('@')
  syncCaretSoon()
}

async function triggerSlashPalette() {
  closeAllMenus()
  slashDismissed.value = false
  senderRef.value?.focus()
  await senderRef.value?.setText('/')
  syncCaretSoon()
}

function handleFileInputChange(e: Event) {
  const input = e.target as HTMLInputElement
  const files = input.files ? Array.from(input.files) : []
  input.value = ''
  if (files.length > 0) {
    emit('attachFiles', files)
  }
}

function hasTransferFiles(e: DragEvent): boolean {
  const dt = e.dataTransfer
  if (!dt) return false
  if (dt.files && dt.files.length > 0) return true
  if (dt.types && Array.from(dt.types).includes('Files')) return true
  return false
}

function handleDragEnter(e: DragEvent) {
  if (props.streaming || !hasTransferFiles(e)) return
  e.preventDefault()
  isDraggingOver.value = true
}

function handleDragOver(e: DragEvent) {
  if (props.streaming || !hasTransferFiles(e)) return
  e.preventDefault()
  if (e.dataTransfer) {
    e.dataTransfer.dropEffect = 'copy'
  }
  isDraggingOver.value = true
  // 若拖拽突然离开窗口未触发 dragleave，超时自动归位，永不卡死
  if (dragResetTimer !== null) window.clearTimeout(dragResetTimer)
  dragResetTimer = window.setTimeout(() => {
    isDraggingOver.value = false
    dragResetTimer = null
  }, 600)
}

function handleOverlayDragLeave(e: DragEvent) {
  if (e.currentTarget === e.target) {
    clearDragState()
  }
}

function handleDrop(e: DragEvent) {
  e.preventDefault()
  e.stopPropagation()
  clearDragState()
  if (props.streaming) return
  const files = e.dataTransfer?.files ? Array.from(e.dataTransfer.files) : []
  if (files.length > 0) {
    emit('attachFiles', files)
  }
}

function handlePasteCapture(e: ClipboardEvent) {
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
    e.stopPropagation()
    emit('attachFiles', pastedFiles)
  }
}
</script>

<template>
  <div
    ref="hostRef"
    class="epx-composer-host"
    :class="{ 'is-drag-over': isDraggingOver }"
    @keydown.capture="handleComposerKeydownCapture"
    @keyup="syncCaretSoon"
    @mouseup="syncCaretSoon"
    @dragenter.capture="handleDragEnter"
    @dragover.capture="handleDragOver"
    @drop.capture="handleDrop"
    @paste.capture="handlePasteCapture"
  >
    <!-- 隐藏文件选择器（纯会话临时附件，绝不触发入库） -->
    <input
      ref="imageInputRef"
      type="file"
      multiple
      accept="image/png,image/jpeg,image/webp,image/gif"
      class="xs-hidden-input"
      @change="handleFileInputChange"
    />
    <input
      ref="docInputRef"
      type="file"
      multiple
      accept=".pdf,.docx,.pptx,.xlsx,.md,.txt,.csv,.json,.py,.java,.ts,.js,.html,.css"
      class="xs-hidden-input"
      @change="handleFileInputChange"
    />

    <!-- 拖拽释放浮层（pointer-events: auto 直接承接 drop，彻底隔离 XSender 内部拦截） -->
    <transition name="xs-fade">
      <div
        v-if="isDraggingOver"
        class="xs-drop-overlay"
        @dragover.prevent="handleDragOver"
        @dragleave="handleOverlayDragLeave"
        @drop.prevent.stop="handleDrop"
      >
        <div class="xs-drop-pill">
          <Upload :size="16" />
          <span>释放文件添加到当前会话（仅本次对话有效，不自动写入知识库）</span>
        </div>
      </div>
    </transition>

    <!-- `@` 知识库自动联想悬浮面板（弹出在输入框正上方） -->
    <transition name="xs-fade">
      <div v-if="showMentionMenu" class="xs-float-menu smlos-thin-scroll" role="listbox">
        <div class="xs-float-head">
          <span>@ 关联课程知识库</span>
          <small>↑↓ 选择 · Enter 确认 · Esc 关闭</small>
        </div>
        <div v-if="filteredMentionKbs.length === 0" class="xs-float-empty">
          未找到匹配的课程知识库
        </div>
        <button
          v-for="(kb, idx) in filteredMentionKbs"
          :key="kb.id ?? '__clear__'"
          type="button"
          class="xs-mention-row"
          :class="{ 'is-active': idx === mentionActiveIdx }"
          @mouseenter="mentionActiveIdx = idx"
          @mousedown.prevent="pickMentionKb(kb)"
        >
          <span class="xs-mention-ico" :class="{ 'is-clear': kb.id === null }">
            <BookOpen :size="13" />
          </span>
          <div class="xs-mention-body">
            <strong>{{ kb.name }}</strong>
            <small>{{ kb.subtitle }}</small>
          </div>
          <Check v-if="kb.id !== null && selectedKbId === kb.id" :size="13" class="xs-mention-check" />
        </button>
      </div>
    </transition>

    <!-- `/` 快捷命令与 SKILL 悬浮面板 -->
    <transition name="xs-fade">
      <div v-if="showSlashMenu" class="xs-float-menu smlos-thin-scroll" role="listbox">
        <div class="xs-float-head">
          <span>/ 快捷命令与 SKILL</span>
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

    <!-- Codex 风格输入框上方附件与上下文托盘（文档卡片 + 图片缩略图 + @知识库 + /SKILL） -->
    <div v-if="hasTrayContent" class="xs-codex-tray">
      <!-- 会话上传的文档与图片卡片 -->
      <div
        v-for="att in attachmentsList"
        :key="att.id"
        class="xs-codex-card"
        :class="[`is-${att.kind}`, `is-${att.status}`]"
      >
        <img
          v-if="att.kind === 'image' && att.dataUrl"
          :src="att.dataUrl"
          :alt="att.name"
          class="xs-codex-thumb"
        />
        <div v-else class="xs-codex-icon-box">
          <Loader2 v-if="att.status === 'reading'" :size="16" class="xs-spin" />
          <DocTypeIcon v-else :ext="att.ext || 'txt'" :size="20" />
        </div>

        <div class="xs-codex-meta">
          <span class="xs-codex-name" :title="att.name">{{ att.name }}</span>
          <small class="xs-codex-sub">
            <template v-if="att.status === 'reading'">正在读取内容…</template>
            <template v-else-if="att.status === 'error'">{{ att.errorMsg || '读取失败' }}</template>
            <template v-else>{{ att.metaLabel || formatFileSize(att.sizeBytes) }}</template>
          </small>
        </div>

        <button
          type="button"
          class="xs-codex-close"
          aria-label="移除附件"
          @click="emit('removeAttachment', att.id)"
        >
          <X :size="11" />
        </button>
      </div>

      <!-- 通过 `@` 关联的课程知识库胶囊 -->
      <div v-if="selectedKbName" class="xs-ctx-pill is-kb">
        <AtSign :size="12" />
        <span class="xs-ctx-text">{{ selectedKbName }}</span>
        <button type="button" class="xs-ctx-del" aria-label="取消关联知识库" @click="emit('selectKb', null)">
          <X :size="11" />
        </button>
      </div>

      <!-- 通过 `/` 激活的快捷命令或 SKILL 胶囊 -->
      <div v-if="activeCommand" class="xs-ctx-pill is-skill">
        <Sparkles :size="12" />
        <strong>/{{ activeCommand.command }}</strong>
        <span class="xs-ctx-text">{{ activeCommand.label }}</span>
        <button type="button" class="xs-ctx-del" aria-label="移除指令" @click="emit('clearCommand')">
          <X :size="11" />
        </button>
      </div>
    </div>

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
      <!-- 极简左下工具栏：最左侧 +，其次模式切换与模型选择（已移除“关联知识库”按钮，统一改为 @ 触发） -->
      <template #prefix>
        <div class="xs-prefix-bar">
          <!-- 最左侧 `+` 联合功能入口 -->
          <el-popover
            :visible="plusPopOpen"
            placement="top-start"
            :width="228"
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
                aria-label="添加截屏、图片、会话文档或快捷命令"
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
                  <span>添加图片 / 截图</span>
                </span>
              </button>
              <button type="button" class="xs-pop-row" @click="triggerDocPicker">
                <span class="xs-pop-ico-txt">
                  <Upload :size="13" />
                  <span>添加会话文档</span>
                </span>
                <small class="xs-pop-hint">仅当前对话</small>
              </button>
              <button type="button" class="xs-pop-row" @click="triggerAtMention">
                <span class="xs-pop-ico-txt">
                  <AtSign :size="13" />
                  <span>关联课程知识库</span>
                </span>
                <kbd class="xs-kbd">@</kbd>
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
    <div v-if="plusPopOpen || modelPopOpen" class="xs-pop-backdrop" @click="closeAllMenus" />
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

/* ==================== Codex 风格输入框上方附件与上下文托盘 ==================== */
.xs-codex-tray {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
  padding: 0 2px;
}

.xs-codex-card {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 9px;
  height: 46px;
  padding: 5px 26px 5px 7px;
  border-radius: 11px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.04);
  max-width: 240px;
  transition: border-color 0.14s ease, box-shadow 0.14s ease;
}

.xs-codex-card:hover {
  border-color: color-mix(in srgb, var(--color-primary) 38%, var(--color-border));
}

.xs-codex-card.is-error {
  border-color: color-mix(in srgb, var(--color-danger) 45%, var(--color-border));
}

.xs-codex-thumb {
  width: 34px;
  height: 34px;
  border-radius: 7px;
  object-fit: cover;
  border: 1px solid var(--color-border);
  flex-shrink: 0;
}

.xs-codex-icon-box {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: var(--color-primary);
}

.xs-codex-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
  line-height: 1.25;
}

.xs-codex-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.xs-codex-sub {
  font-size: 11px;
  color: var(--color-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-top: 2px;
}

.xs-codex-card.is-error .xs-codex-sub {
  color: var(--color-danger);
}

.xs-codex-close {
  position: absolute;
  top: 5px;
  right: 5px;
  width: 18px;
  height: 18px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color 0.12s ease, color 0.12s ease;
}

.xs-codex-close:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.xs-ctx-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 8px 0 10px;
  border-radius: 9px;
  font-size: 12px;
  border: 1px solid color-mix(in srgb, var(--color-primary) 28%, var(--color-border));
  background: var(--color-primary-soft);
  color: var(--color-primary);
  max-width: 240px;
}

.xs-ctx-pill strong {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11.5px;
}

.xs-ctx-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}

.xs-ctx-del {
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.72;
  cursor: pointer;
  display: inline-flex;
  padding: 2px;
  border-radius: 5px;
}

.xs-ctx-del:hover {
  opacity: 1;
  background: color-mix(in srgb, var(--color-primary) 16%, transparent);
}

/* ==================== 拖拽浮层 ==================== */
.xs-drop-overlay {
  position: absolute;
  inset: -4px;
  z-index: 60;
  border-radius: 20px;
  border: 2px dashed var(--color-primary);
  background: color-mix(in srgb, var(--color-primary-soft) 88%, var(--color-surface));
  display: flex;
  align-items: center;
  justify-content: center;
  pointer-events: auto;
}

.xs-drop-pill {
  pointer-events: none;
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

/* ==================== `@` 知识库 & `/` 快捷命令统一悬浮面板 ==================== */
.xs-float-menu {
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

.xs-float-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px 6px;
  font-size: 11px;
  font-weight: 600;
  color: var(--color-text-muted);
}

.xs-float-head small {
  font-weight: 400;
  font-size: 10.5px;
}

.xs-float-empty {
  padding: 14px 10px;
  text-align: center;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.xs-mention-row {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 7px 9px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: var(--color-text);
  text-align: left;
  cursor: pointer;
  transition: background-color 0.12s ease;
}

.xs-mention-row.is-active,
.xs-mention-row:hover {
  background: var(--color-primary-soft);
}

.xs-mention-ico {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  background: color-mix(in srgb, var(--color-primary) 12%, transparent);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.xs-mention-ico.is-clear {
  background: var(--color-surface-soft);
  color: var(--color-text-muted);
}

.xs-mention-body {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}

.xs-mention-body strong {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.xs-mention-body small {
  font-size: 11px;
  color: var(--color-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.xs-mention-check {
  color: var(--color-primary);
  flex-shrink: 0;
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

/* ==================== XSender 主体样式 ==================== */
.smlos-xsender {
  --el-fill-color-blank: var(--color-surface);
  --el-border-color: var(--color-border);
  --el-text-color-primary: var(--color-text);
  --el-text-color-placeholder: var(--color-text-muted);
  border-radius: 24px !important;
  background: var(--color-surface) !important;
  border: 1px solid var(--color-border) !important;
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.05) !important;
  overflow: hidden;
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}

.smlos-xsender:focus-within {
  border-color: color-mix(in srgb, var(--color-primary) 55%, var(--color-border)) !important;
  box-shadow: 0 6px 24px color-mix(in srgb, var(--color-primary) 12%, transparent) !important;
}

.smlos-xsender::after,
.smlos-xsender :deep(.elx-x-sender),
.smlos-xsender :deep(.elx-x-sender::after) {
  border-radius: 24px !important;
}

.smlos-xsender :deep(.elx-x-sender__content) {
  padding: 10px 14px 8px !important;
}

.smlos-xsender :deep(.chat-rich-text),
.smlos-xsender :deep([contenteditable]) {
  color: var(--color-text) !important;
  font-size: 14.5px !important;
  line-height: 1.6 !important;
  min-height: 44px;
}

.smlos-xsender :deep(.chat-rich-text::-webkit-scrollbar-track) {
  background: transparent !important;
  box-shadow: none !important;
}

.smlos-xsender :deep(.chat-placeholder-wrap) {
  font-weight: 400 !important;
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
