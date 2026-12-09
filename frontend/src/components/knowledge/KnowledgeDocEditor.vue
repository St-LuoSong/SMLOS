<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Bold,
  Check,
  Code,
  Columns2,
  Highlighter,
  Italic,
  Languages,
  Lightbulb,
  List,
  Loader2,
  Quote,
  RotateCcw,
  Save,
  Sigma,
  Sparkles,
  Table2,
  Wand2,
  X,
} from 'lucide-vue-next'
import { createChatSession, streamChatMessage } from '@/services/chat'
import { extractApiError } from '@/services/http'
import {
  countReadableWords,
  parseOutlineFromMarkdown,
  type AggregatedDoc,
  type EditableOutlineHeading,
} from '@/utils/knowledgeDocAggregator'
import { renderSafeMarkdown } from '@/utils/markdown'

interface SlashCommandItem {
  id: string
  label: string
  desc: string
  tag: string
  kind: 'template' | 'ai'
}

const props = defineProps<{
  doc: AggregatedDoc
  initialMarkdown: string
  kbId: string
  kbName: string
  isDark: boolean
  hasLocalDraft: boolean
  draftSavedAt: string | null
}>()

const emit = defineEmits<{
  (e: 'outline-sync', headings: EditableOutlineHeading[]): void
  (e: 'cursor-section-change', headingId: string | null): void
  (e: 'auto-save', markdown: string): void
  (e: 'save-and-exit', markdown: string): void
  (e: 'cancel'): void
  (e: 'restore-original'): void
}>()

const router = useRouter()

const content = ref(props.initialMarkdown)
const editorRef = ref<HTMLTextAreaElement | null>(null)
const splitPreview = ref(false)
const showAiCallout = ref(true)
const autoSavedLabel = ref(
  props.draftSavedAt ? `已自动保存 ${props.draftSavedAt}` : '编辑中 · 自动保存已开启',
)

// 划词悬浮菜单状态
const selectionMenuVisible = ref(false)
const selectionText = ref('')
const selectionRange = ref<{ start: number; end: number }>({ start: 0, end: 0 })
const selectionPos = ref<{ top: number; left: number }>({ top: 12, left: 24 })

// `/` 斜杠命令面板状态
const slashOpen = ref(false)
const slashFilter = ref('')
const slashTriggerIndex = ref(-1)
const slashActiveIdx = ref(0)

// 流式 AI 辅助状态（真实调用 Chat Session SSE）
const aiAssistOpen = ref(false)
const aiAssistTitle = ref('')
const aiAssistLoading = ref(false)
const aiAssistOutput = ref('')
const aiAssistError = ref<string | null>(null)
const aiTargetMode = ref<'replace' | 'insert'>('insert')
let aiAbortController: AbortController | null = null
let autoSaveTimer: number | null = null

const SLASH_COMMANDS: SlashCommandItem[] = [
  {
    id: 'ai-compare-table',
    label: 'AI 生成对照表',
    desc: '基于当前章节自动提炼概念对比 Markdown 表格',
    tag: 'AI',
    kind: 'ai',
  },
  {
    id: 'ai-extract-points',
    label: 'AI 自动提取要点',
    desc: '总结当前段落的 3~5 条考试核心要点清单',
    tag: 'AI',
    kind: 'ai',
  },
  {
    id: 'ai-polish-paragraph',
    label: 'AI 智能润色当前段',
    desc: '优化学术表达、理顺逻辑并补充关键术语',
    tag: 'AI',
    kind: 'ai',
  },
  {
    id: 'tpl-table',
    label: '插入 Markdown 对照表',
    desc: '快速插入 3 列结构化对比表格模板',
    tag: '排版',
    kind: 'template',
  },
  {
    id: 'tpl-math',
    label: '插入 LaTeX 公式块',
    desc: '插入多行块级公式容器（支持实时渲染）',
    tag: '公式',
    kind: 'template',
  },
  {
    id: 'tpl-code',
    label: '插入代码块',
    desc: '插入带语言标识的围栏代码块',
    tag: '代码',
    kind: 'template',
  },
  {
    id: 'tpl-callout',
    label: '插入重点批注引用',
    desc: '插入高亮复习提示或易错点说明区块',
    tag: '批注',
    kind: 'template',
  },
]

const filteredSlashCommands = computed(() => {
  const kw = slashFilter.value.trim().toLowerCase()
  if (!kw) return SLASH_COMMANDS
  return SLASH_COMMANDS.filter(
    (cmd) =>
      cmd.label.toLowerCase().includes(kw) ||
      cmd.desc.toLowerCase().includes(kw) ||
      cmd.id.toLowerCase().includes(kw),
  )
})

const wordCount = computed(() => countReadableWords(content.value))
const liveHeadings = computed(() => parseOutlineFromMarkdown(content.value))
const previewHtml = computed(() => renderSafeMarkdown(content.value, false))

watch(
  () => props.initialMarkdown,
  (nextVal) => {
    content.value = nextVal
    emitOutlineAndCursor()
  },
)

watch(content, (nextVal) => {
  emitOutlineAndCursor()
  if (autoSaveTimer) {
    window.clearTimeout(autoSaveTimer)
  }
  autoSavedLabel.value = '正在自动保存...'
  autoSaveTimer = window.setTimeout(() => {
    const now = new Date()
    const hh = String(now.getHours()).padStart(2, '0')
    const mm = String(now.getMinutes()).padStart(2, '0')
    const ss = String(now.getSeconds()).padStart(2, '0')
    autoSavedLabel.value = `已自动保存 ${hh}:${mm}:${ss}`
    emit('auto-save', nextVal)
  }, 650)
})

function emitOutlineAndCursor() {
  const headings = liveHeadings.value
  emit('outline-sync', headings)
  updateCursorHeading(headings)
}

function updateCursorHeading(headings = liveHeadings.value) {
  const el = editorRef.value
  if (!el || headings.length === 0) {
    emit('cursor-section-change', headings[0]?.id ?? null)
    return
  }
  const pos = el.selectionStart || 0
  const currentLine = content.value.slice(0, pos).split('\n').length - 1
  let activeId: string | null = headings[0]?.id ?? null
  for (const h of headings) {
    if (h.lineIndex <= currentLine) {
      activeId = h.id
    } else {
      break
    }
  }
  emit('cursor-section-change', activeId)
}

/** 供父组件点击左侧大纲时精准跳转到编辑器对应行 */
function scrollToLine(lineIndex: number) {
  const el = editorRef.value
  if (!el) return
  const lines = content.value.split('\n')
  let charOffset = 0
  for (let i = 0; i < Math.min(lineIndex, lines.length); i++) {
    charOffset += lines[i].length + 1
  }
  el.focus()
  el.setSelectionRange(charOffset, charOffset)
  // 估算滚动位置（单行约 27px）
  const approxTop = Math.max(0, lineIndex * 27 - 80)
  el.scrollTo({ top: approxTop, behavior: 'smooth' })
  updateCursorHeading()
}

defineExpose({
  scrollToLine,
})

function applyWrap(prefix: string, suffix = '', placeholder = '文本') {
  const el = editorRef.value
  if (!el) return
  const start = el.selectionStart
  const end = el.selectionEnd
  const selected = content.value.slice(start, end) || placeholder
  const next =
    content.value.slice(0, start) + prefix + selected + suffix + content.value.slice(end)
  content.value = next
  selectionMenuVisible.value = false
  void nextTick(() => {
    el.focus()
    const newStart = start + prefix.length
    el.setSelectionRange(newStart, newStart + selected.length)
  })
}

function applyLinePrefix(prefix: string) {
  const el = editorRef.value
  if (!el) return
  const start = el.selectionStart
  const lineStart = content.value.lastIndexOf('\n', start - 1) + 1
  const lineEndIdx = content.value.indexOf('\n', start)
  const lineEnd = lineEndIdx === -1 ? content.value.length : lineEndIdx
  const lineText = content.value.slice(lineStart, lineEnd)
  // 若已有标题前缀，先移除再替换
  const stripped = /^#{1,4}\s+/.test(prefix)
    ? lineText.replace(/^#{1,6}\s+/, '')
    : lineText
  const next =
    content.value.slice(0, lineStart) + prefix + stripped + content.value.slice(lineEnd)
  content.value = next
  void nextTick(() => {
    el.focus()
    const cursorPos = lineStart + prefix.length + stripped.length
    el.setSelectionRange(cursorPos, cursorPos)
    updateCursorHeading()
  })
}

function insertBlockAtCursor(blockText: string) {
  const el = editorRef.value
  const pos = el ? el.selectionEnd : content.value.length
  const prefix = pos > 0 && content.value[pos - 1] !== '\n' ? '\n\n' : '\n'
  const next = content.value.slice(0, pos) + prefix + blockText + '\n' + content.value.slice(pos)
  content.value = next
  void nextTick(() => {
    if (!el) return
    const nextPos = pos + prefix.length + blockText.length + 1
    el.focus()
    el.setSelectionRange(nextPos, nextPos)
    updateCursorHeading()
  })
}

function getCurrentParagraphContext(): string {
  const el = editorRef.value
  const pos = el ? el.selectionStart : 0
  const before = content.value.slice(0, pos)
  const after = content.value.slice(pos)
  const paraStart = before.lastIndexOf('\n\n')
  const paraEndRel = after.indexOf('\n\n')
  const start = paraStart === -1 ? 0 : paraStart + 2
  const end = paraEndRel === -1 ? content.value.length : pos + paraEndRel
  const para = content.value.slice(start, end).trim()
  return para || content.value.slice(0, 800).trim()
}

function handleEditorMouseUp(evt: MouseEvent) {
  const el = editorRef.value
  if (!el) return
  updateCursorHeading()
  const start = el.selectionStart
  const end = el.selectionEnd
  const selected = content.value.slice(start, end).trim()
  if (selected.length >= 2) {
    selectionText.value = selected
    selectionRange.value = { start, end }
    const rect = el.getBoundingClientRect()
    const relX = Math.max(12, Math.min(rect.width - 330, evt.clientX - rect.left - 120))
    const relY = Math.max(8, evt.clientY - rect.top - 52)
    selectionPos.value = { top: relY, left: relX }
    selectionMenuVisible.value = true
  } else {
    selectionMenuVisible.value = false
  }
}

function handleEditorInput() {
  const el = editorRef.value
  if (!el) return
  const pos = el.selectionStart
  const lineStart = content.value.lastIndexOf('\n', pos - 1) + 1
  const currentLineBeforeCursor = content.value.slice(lineStart, pos)

  // 检测空行开头或空格后输入 `/`
  const slashMatch = currentLineBeforeCursor.match(/(?:^|\s)\/([^\s/]*)$/)
  if (slashMatch) {
    slashOpen.value = true
    slashFilter.value = slashMatch[1] || ''
    slashTriggerIndex.value = pos - slashMatch[1].length - 1
    slashActiveIdx.value = 0
  } else {
    slashOpen.value = false
    slashFilter.value = ''
    slashTriggerIndex.value = -1
  }
}

function removeSlashTriggerText() {
  const el = editorRef.value
  if (!el || slashTriggerIndex.value < 0) return
  const pos = el.selectionStart
  content.value = content.value.slice(0, slashTriggerIndex.value) + content.value.slice(pos)
  const targetPos = slashTriggerIndex.value
  slashOpen.value = false
  slashTriggerIndex.value = -1
  slashFilter.value = ''
  void nextTick(() => {
    el.setSelectionRange(targetPos, targetPos)
  })
}

function executeSlashCommand(cmd: SlashCommandItem) {
  removeSlashTriggerText()
  if (cmd.id === 'tpl-table') {
    insertBlockAtCursor(
      '| 核心维度 | 概念 A | 概念 B |\n| --- | --- | --- |\n| 核心机制 | 待补充 | 待补充 |\n| 适用场景 | 待补充 | 待补充 |',
    )
    return
  }
  if (cmd.id === 'tpl-math') {
    insertBlockAtCursor('$$\n\\text{Agent} = \\text{LLM} + \\text{Planning} + \\text{Memory} + \\text{Tool Use}\n$$')
    return
  }
  if (cmd.id === 'tpl-code') {
    insertBlockAtCursor('```python\n# 在此编写示例代码或伪代码\ndef solve():\n    pass\n```')
    return
  }
  if (cmd.id === 'tpl-callout') {
    insertBlockAtCursor('> **复习重点**：在此记录易错点、推导关键条件或助记口诀。')
    return
  }
  if (cmd.id === 'ai-compare-table') {
    void runAiAssistantAction(
      'AI 生成知识对照表',
      `请针对课程文档《${props.doc.filename}》中的以下内容，提炼一份结构清晰的 Markdown 对比表格（仅输出 Markdown 表格及简短说明，不要多余寒暄）：\n\n${getCurrentParagraphContext().slice(0, 1200)}`,
      'insert',
    )
    return
  }
  if (cmd.id === 'ai-extract-points') {
    void runAiAssistantAction(
      'AI 自动提取核心要点',
      `请将以下课程文档片段提炼为 3~5 条适合期末复习的 Markdown 要点清单（使用无序列表，突出关键术语与公式）：\n\n${getCurrentParagraphContext().slice(0, 1400)}`,
      'insert',
    )
    return
  }
  if (cmd.id === 'ai-polish-paragraph') {
    void runAiAssistantAction(
      'AI 智能润色当前段落',
      `请对以下课程学习笔记做学术表达润色与逻辑梳理，保留原意并采用规范 Markdown 排版输出：\n\n${getCurrentParagraphContext().slice(0, 1400)}`,
      'insert',
    )
  }
}

function handleEditorKeydown(evt: KeyboardEvent) {
  if ((evt.ctrlKey || evt.metaKey) && evt.key.toLowerCase() === 's') {
    evt.preventDefault()
    emit('save-and-exit', content.value)
    return
  }
  if (evt.key === 'Escape') {
    if (slashOpen.value) {
      evt.preventDefault()
      slashOpen.value = false
      return
    }
    if (selectionMenuVisible.value) {
      evt.preventDefault()
      selectionMenuVisible.value = false
      return
    }
    evt.preventDefault()
    emit('save-and-exit', content.value)
    return
  }
  if (slashOpen.value && filteredSlashCommands.value.length > 0) {
    if (evt.key === 'ArrowDown') {
      evt.preventDefault()
      slashActiveIdx.value = (slashActiveIdx.value + 1) % filteredSlashCommands.value.length
      return
    }
    if (evt.key === 'ArrowUp') {
      evt.preventDefault()
      slashActiveIdx.value =
        (slashActiveIdx.value - 1 + filteredSlashCommands.value.length) %
        filteredSlashCommands.value.length
      return
    }
    if (evt.key === 'Enter') {
      evt.preventDefault()
      executeSlashCommand(filteredSlashCommands.value[slashActiveIdx.value])
    }
  }
}

async function runAiAssistantAction(
  title: string,
  prompt: string,
  mode: 'replace' | 'insert',
) {
  selectionMenuVisible.value = false
  aiAbortController?.abort()
  aiAbortController = new AbortController()
  aiAssistOpen.value = true
  aiAssistTitle.value = title
  aiAssistLoading.value = true
  aiAssistOutput.value = ''
  aiAssistError.value = null
  aiTargetMode.value = mode

  try {
    const session = await createChatSession({
      title: `${title} · ${props.doc.filename}`.slice(0, 60),
      contextType: 'KNOWLEDGE_BASE',
      kbId: props.kbId,
      strictKbMode: false,
    })

    await streamChatMessage(
      session.id,
      { content: prompt, strictKbMode: false, topK: 4 },
      {
        signal: aiAbortController.signal,
        onDelta: (delta) => {
          if (delta.content) {
            aiAssistOutput.value += delta.content
          }
        },
        onDone: (done) => {
          if (done.content && !aiAssistOutput.value) {
            aiAssistOutput.value = done.content
          }
          aiAssistLoading.value = false
        },
        onError: (msg) => {
          aiAssistError.value = msg
          aiAssistLoading.value = false
        },
      },
    )
    aiAssistLoading.value = false
  } catch (error) {
    if ((error as Error)?.name === 'AbortError') return
    aiAssistError.value = extractApiError(
      error,
      '调用 AI 辅助失败，请确认已在「AI 模型配置」中添加可用的对话模型。',
    )
    aiAssistLoading.value = false
  }
}

function handleSelectionAi(action: 'expand' | 'summarize' | 'translate' | 'polish') {
  const snippet = selectionText.value || getCurrentParagraphContext()
  if (!snippet) {
    ElMessage.warning('请先选中需要处理的文本段落')
    return
  }
  const map: Record<
    typeof action,
    { title: string; prompt: string; mode: 'replace' | 'insert' }
  > = {
    expand: {
      title: 'AI 扩写与原理解析',
      prompt: `请基于课程知识背景对以下选中段落进行清晰扩写，补充原理解释与直觉案例（直接输出扩写后的 Markdown 正文）：\n\n${snippet}`,
      mode: 'replace',
    },
    summarize: {
      title: 'AI 总结核心摘要',
      prompt: `请将以下选中内容提炼为精炼的 2~3 条核心要点（直接输出 Markdown 列表）：\n\n${snippet}`,
      mode: 'insert',
    },
    translate: {
      title: 'AI 专业学术翻译',
      prompt: `请对以下课程内容进行中英互译（若是中文则译为地道学术英文，若是英文则译为流畅准确的中文专业表述），保留公式与术语：\n\n${snippet}`,
      mode: 'insert',
    },
    polish: {
      title: 'AI 智能润色',
      prompt: `请润色优化以下笔记文本，使其结构更紧凑、表述更清晰专业，直接输出润色后的 Markdown：\n\n${snippet}`,
      mode: 'replace',
    },
  }
  const cfg = map[action]
  void runAiAssistantAction(cfg.title, cfg.prompt, cfg.mode)
}

function applyAiOutput(mode: 'replace' | 'insert') {
  const text = aiAssistOutput.value.trim()
  if (!text) return
  if (mode === 'replace' && selectionRange.value.end > selectionRange.value.start) {
    const { start, end } = selectionRange.value
    content.value = content.value.slice(0, start) + text + content.value.slice(end)
    ElMessage.success('已将 AI 生成结果替换至选中区域')
  } else {
    insertBlockAtCursor(text)
    ElMessage.success('已将 AI 生成内容插入正文')
  }
  aiAssistOpen.value = false
}

function handleAiDropdownCommand(command: string) {
  if (command === 'polish') {
    handleSelectionAi('polish')
  } else if (command === 'points') {
    void runAiAssistantAction(
      'AI 自动提取要点',
      `请针对文档《${props.doc.filename}》当前正文提炼 5 条复习核心要点（Markdown 列表）：\n\n${content.value.slice(0, 2200)}`,
      'insert',
    )
  } else if (command === 'table') {
    void runAiAssistantAction(
      'AI 生成知识对照表',
      `请针对文档《${props.doc.filename}》中的核心概念生成一张 Markdown 对比总结表：\n\n${content.value.slice(0, 2200)}`,
      'insert',
    )
  }
}

onMounted(() => {
  emitOutlineAndCursor()
  void nextTick(() => {
    editorRef.value?.focus()
  })
})

onBeforeUnmount(() => {
  aiAbortController?.abort()
  if (autoSaveTimer) {
    window.clearTimeout(autoSaveTimer)
  }
})
</script>

<template>
  <div class="doc-editor-shell" :class="{ 'is-dark': isDark }">
    <!-- 顶部编辑状态头 -->
    <div class="editor-top-header">
      <div class="editor-status-left">
        <span class="editing-live-badge">
          <span class="live-dot" />
          编辑中 · {{ autoSavedLabel }}
        </span>
        <span class="editor-doc-name" :title="doc.filename">{{ doc.filename }}</span>
      </div>

      <div class="editor-top-actions">
        <button
          v-if="hasLocalDraft"
          type="button"
          class="ed-ghost-btn"
          @click="emit('restore-original')"
        >
          <RotateCcw :size="13" />
          <span>还原原文</span>
        </button>
        <button
          type="button"
          class="ed-ai-soft-btn"
          @click="handleSelectionAi('polish')"
        >
          <Sparkles :size="13" />
          <span>AI 智能润色</span>
        </button>
        <button type="button" class="ed-ghost-btn" @click="emit('cancel')">
          <span>取消</span>
        </button>
        <button
          type="button"
          class="ed-primary-btn"
          @click="emit('save-and-exit', content)"
        >
          <Save :size="13" />
          <span>保存更改</span>
        </button>
      </div>
    </div>

    <!-- 吸顶玻璃态格式化工具栏 -->
    <div class="editor-sticky-toolbar">
      <div class="toolbar-group">
        <button type="button" class="tb-btn" title="一级标题" @click="applyLinePrefix('# ')">
          H1
        </button>
        <button type="button" class="tb-btn" title="二级标题" @click="applyLinePrefix('## ')">
          H2
        </button>
        <button type="button" class="tb-btn" title="三级标题" @click="applyLinePrefix('### ')">
          H3
        </button>
        <span class="tb-divider" />
        <button type="button" class="tb-btn" title="加粗" @click="applyWrap('**', '**', '加粗文本')">
          <Bold :size="14" />
        </button>
        <button type="button" class="tb-btn" title="斜体" @click="applyWrap('*', '*', '斜体文本')">
          <Italic :size="14" />
        </button>
        <button
          type="button"
          class="tb-btn"
          title="高亮标记"
          @click="applyWrap('==', '==', '重点内容')"
        >
          <Highlighter :size="14" />
        </button>
        <button
          type="button"
          class="tb-btn"
          title="代码块"
          @click="insertBlockAtCursor('```\n// 代码片段\n```')"
        >
          <Code :size="14" />
        </button>
        <button type="button" class="tb-btn" title="无序列表" @click="applyLinePrefix('- ')">
          <List :size="14" />
        </button>
        <button type="button" class="tb-btn" title="引用块" @click="applyLinePrefix('> ')">
          <Quote :size="14" />
        </button>
        <button
          type="button"
          class="tb-btn"
          title="插入公式"
          @click="insertBlockAtCursor('$$\nf(x) = \\sum_{i=1}^{n} w_i x_i\n$$')"
        >
          <Sigma :size="14" />
        </button>
        <button
          type="button"
          class="tb-btn"
          title="插入表格"
          @click="
            insertBlockAtCursor(
              '| 维度 | 说明 |\n| --- | --- |\n| 核心定义 | 待补充 |\n| 应用场景 | 待补充 |',
            )
          "
        >
          <Table2 :size="14" />
        </button>
      </div>

      <div class="toolbar-right-group">
        <el-dropdown trigger="click" @command="handleAiDropdownCommand">
          <button type="button" class="tb-ai-dropdown-btn">
            <Sparkles :size="13" />
            <span>AI 助手 ▾</span>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="polish">✦ AI 润色 / 扩写当前段</el-dropdown-item>
              <el-dropdown-item command="points">✦ 自动提取复习要点</el-dropdown-item>
              <el-dropdown-item command="table">✦ 生成知识对照表</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>

        <button
          type="button"
          class="tb-mode-btn"
          :class="{ 'is-active': splitPreview }"
          @click="splitPreview = !splitPreview"
        >
          <Columns2 :size="13" />
          <span>预览对照</span>
        </button>

        <button
          type="button"
          class="tb-finish-btn"
          @click="emit('save-and-exit', content)"
        >
          <Check :size="13" />
          <span>完成编辑</span>
        </button>
      </div>
    </div>

    <!-- 内联 AI 批注建议卡片 -->
    <div v-if="showAiCallout" class="editor-ai-callout">
      <div class="callout-left">
        <span class="callout-ic">
          <Lightbulb :size="15" />
        </span>
        <div class="callout-text">
          <strong>AI 批注建议</strong>
          <span>
            正在编辑《{{ doc.filename }}》，在空行输入 <code>/</code> 可快速唤起斜杠命令，或选中任意文本触发划词 AI 扩写与翻译。
          </span>
        </div>
      </div>
      <div class="callout-actions">
        <button
          type="button"
          class="callout-chip-btn"
          @click="handleAiDropdownCommand('table')"
        >
          <Table2 :size="12" />
          <span>生成对照表</span>
        </button>
        <button
          type="button"
          class="callout-chip-btn"
          @click="handleAiDropdownCommand('points')"
        >
          <Wand2 :size="12" />
          <span>提取要点</span>
        </button>
        <button type="button" class="callout-close-btn" @click="showAiCallout = false">
          <X :size="13" />
        </button>
      </div>
    </div>

    <!-- 流式 AI 辅助结果浮层 -->
    <div v-if="aiAssistOpen" class="ai-assist-stream-card">
      <div class="ai-stream-head">
        <div class="ai-stream-title">
          <Loader2 v-if="aiAssistLoading" :size="14" class="spin-ic" />
          <Sparkles v-else :size="14" />
          <span>{{ aiAssistTitle }}</span>
        </div>
        <button
          type="button"
          class="callout-close-btn"
          @click="
            aiAbortController?.abort();
            aiAssistOpen = false
          "
        >
          <X :size="14" />
        </button>
      </div>

      <div v-if="aiAssistError" class="ai-stream-error">
        <span>{{ aiAssistError }}</span>
        <button
          type="button"
          class="callout-chip-btn"
          @click="router.push('/settings/providers')"
        >
          前往配置 AI 模型
        </button>
      </div>
      <div v-else class="ai-stream-body markdown-prose" v-html="renderSafeMarkdown(aiAssistOutput || '正在结合知识库上下文生成...', false)" />

      <div v-if="!aiAssistLoading && aiAssistOutput && !aiAssistError" class="ai-stream-footer">
        <button
          v-if="aiTargetMode === 'replace' && selectionRange.end > selectionRange.start"
          type="button"
          class="ed-primary-btn"
          @click="applyAiOutput('replace')"
        >
          <Check :size="13" />
          <span>替换选中文本</span>
        </button>
        <button type="button" class="ed-ai-soft-btn" @click="applyAiOutput('insert')">
          <span>插入到光标下方</span>
        </button>
        <button type="button" class="ed-ghost-btn" @click="aiAssistOpen = false">
          <span>放弃</span>
        </button>
      </div>
    </div>

    <!-- 主编辑画布（支持单栏专注 / 双栏预览对照） -->
    <div class="editor-canvas-grid" :class="{ 'is-split': splitPreview }">
      <div class="editor-input-stage">
        <!-- 划词悬浮操作菜单 -->
        <div
          v-if="selectionMenuVisible"
          class="selection-floating-menu"
          :style="{ top: `${selectionPos.top}px`, left: `${selectionPos.left}px` }"
          @mousedown.prevent
        >
          <button type="button" class="sf-btn is-ai" @click="handleSelectionAi('expand')">
            <Sparkles :size="12" />
            <span>AI 扩写</span>
          </button>
          <span class="sf-sep" />
          <button type="button" class="sf-btn" @click="handleSelectionAi('summarize')">
            <span>总结摘要</span>
          </button>
          <span class="sf-sep" />
          <button type="button" class="sf-btn" @click="handleSelectionAi('translate')">
            <Languages :size="12" />
            <span>翻译</span>
          </button>
          <span class="sf-sep" />
          <button
            type="button"
            class="sf-btn"
            @click="applyWrap('==', '==', selectionText)"
          >
            <Highlighter :size="12" />
            <span>高亮标记</span>
          </button>
        </div>

        <!-- `/` 斜杠命令面板 -->
        <div v-if="slashOpen" class="slash-command-popover" @mousedown.prevent>
          <div class="slash-head">
            <span>/ 快捷指令与 AI 辅助</span>
            <span class="slash-kbd">↑↓ 选择 · Enter 确认</span>
          </div>
          <div v-if="filteredSlashCommands.length === 0" class="slash-empty">
            未匹配到对应指令，按 Esc 关闭
          </div>
          <button
            v-for="(cmd, idx) in filteredSlashCommands"
            :key="cmd.id"
            type="button"
            class="slash-item"
            :class="{ 'is-active': idx === slashActiveIdx }"
            @mouseenter="slashActiveIdx = idx"
            @click="executeSlashCommand(cmd)"
          >
            <div class="slash-item-main">
              <span class="slash-item-label">{{ cmd.label }}</span>
              <span class="slash-item-desc">{{ cmd.desc }}</span>
            </div>
            <span class="slash-tag" :class="cmd.kind === 'ai' ? 'is-ai' : 'is-tpl'">
              {{ cmd.tag }}
            </span>
          </button>
        </div>

        <textarea
          ref="editorRef"
          v-model="content"
          class="feishu-markdown-textarea"
          spellcheck="false"
          placeholder="开始撰写或编辑课程知识文档... 输入 / 唤起 AI 与排版命令，新增 # / ## / ### 标题将实时同步左侧大纲"
          @input="handleEditorInput"
          @keydown="handleEditorKeydown"
          @mouseup="handleEditorMouseUp"
          @keyup="updateCursorHeading()"
        />
      </div>

      <!-- 右侧实时渲染对照区 -->
      <div v-if="splitPreview" class="editor-preview-pane">
        <div class="preview-pane-label">实时排版预览（支持公式与表格）</div>
        <div class="markdown-prose preview-prose" v-html="previewHtml" />
      </div>
    </div>

    <!-- 底部状态栏 -->
    <div class="editor-bottom-bar">
      <div class="bottom-metrics">
        <span>字数：<strong>{{ wordCount }}</strong></span>
        <span>·</span>
        <span>大纲标题：<strong>{{ liveHeadings.length }}</strong></span>
        <span>·</span>
        <span>本地草稿实时同步（暂存浏览器，刷新不丢失）</span>
      </div>
      <div class="bottom-shortcuts">
        <kbd>Ctrl+S</kbd> 保存
        <span>·</span>
        <kbd>/</kbd> 唤起 AI 命令
        <span>·</span>
        <kbd>Esc</kbd> 退出编辑
      </div>
    </div>
  </div>
</template>

<style scoped>
.doc-editor-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 620px;
}

.editor-top-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 12px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.doc-editor-shell.is-dark .editor-top-header {
  background: rgba(30, 41, 59, 0.72);
  border-color: rgba(148, 163, 184, 0.18);
}

.editor-status-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}

.editing-live-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #059669;
  background: rgba(16, 185, 129, 0.13);
  border: 1px solid rgba(16, 185, 129, 0.28);
  white-space: nowrap;
}

.doc-editor-shell.is-dark .editing-live-badge {
  color: #34d399;
  background: rgba(16, 185, 129, 0.16);
}

.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.25);
}

.editor-doc-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 280px;
}

.editor-top-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ed-ghost-btn,
.ed-ai-soft-btn,
.ed-primary-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 12px;
  border-radius: 9px;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.16s ease;
}

.ed-ghost-btn {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.ed-ghost-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-text);
}

.ed-ai-soft-btn {
  background: rgba(99, 102, 241, 0.12);
  border: 1px solid rgba(99, 102, 241, 0.32);
  color: #4f6ef7;
}

.doc-editor-shell.is-dark .ed-ai-soft-btn {
  color: #a5b4fc;
  background: rgba(99, 102, 241, 0.2);
}

.ed-ai-soft-btn:hover {
  background: rgba(99, 102, 241, 0.2);
}

.ed-primary-btn {
  border: none;
  color: #ffffff;
  background: linear-gradient(135deg, #10b981 0%, #4f6ef7 100%);
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.26);
}

.ed-primary-btn:hover {
  filter: brightness(1.06);
}

/* 吸顶玻璃态工具栏 */
.editor-sticky-toolbar {
  position: sticky;
  top: 0;
  z-index: 15;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 12px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.9);
  backdrop-filter: blur(12px);
  border: 1px solid var(--color-border);
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.05);
}

.doc-editor-shell.is-dark .editor-sticky-toolbar {
  background: rgba(17, 27, 53, 0.9);
  border-color: rgba(148, 163, 184, 0.2);
  box-shadow: 0 8px 20px rgba(2, 6, 23, 0.4);
}

.toolbar-group,
.toolbar-right-group {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}

.tb-btn {
  min-width: 30px;
  height: 30px;
  padding: 0 7px;
  border-radius: 7px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.14s ease;
}

.tb-btn:hover {
  background: var(--color-hover);
  color: var(--color-primary);
}

.tb-divider {
  width: 1px;
  height: 18px;
  background: var(--color-border);
  margin: 0 4px;
}

.tb-ai-dropdown-btn,
.tb-mode-btn,
.tb-finish-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 10px;
  border-radius: 8px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.14s ease;
}

.tb-ai-dropdown-btn {
  background: rgba(124, 77, 255, 0.12);
  border: 1px solid rgba(124, 77, 255, 0.3);
  color: #7c4dff;
}

.doc-editor-shell.is-dark .tb-ai-dropdown-btn {
  color: #c4b5fd;
  background: rgba(124, 77, 255, 0.2);
}

.tb-mode-btn {
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.tb-mode-btn.is-active {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background: var(--color-primary-soft);
}

.tb-finish-btn {
  border: none;
  color: #ffffff;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
}

/* 内联 AI 批注建议卡 */
.editor-ai-callout {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 12px;
  background: linear-gradient(125deg, rgba(79, 110, 247, 0.08), rgba(124, 77, 255, 0.08));
  border: 1px solid rgba(99, 102, 241, 0.26);
}

.callout-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.callout-ic {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: rgba(99, 102, 241, 0.16);
  color: #4f6ef7;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.doc-editor-shell.is-dark .callout-ic {
  color: #a5b4fc;
}

.callout-text {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.callout-text strong {
  color: var(--color-text);
}

.callout-text code {
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  font-size: 11.5px;
}

.callout-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.callout-chip-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 27px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.35);
  background: var(--color-surface);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.callout-chip-btn:hover {
  background: var(--color-primary-soft);
}

.callout-close-btn {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.callout-close-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

/* 流式 AI 辅助预览卡 */
.ai-assist-stream-card {
  padding: 14px 16px;
  border-radius: 13px;
  background: var(--color-surface);
  border: 1px solid rgba(99, 102, 241, 0.42);
  box-shadow: 0 8px 24px rgba(79, 110, 247, 0.14);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.doc-editor-shell.is-dark .ai-assist-stream-card {
  background: #14203b;
}

.ai-stream-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ai-stream-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: #4f6ef7;
}

.doc-editor-shell.is-dark .ai-stream-title {
  color: #a5b4fc;
}

.spin-ic {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

.ai-stream-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12.5px;
  color: var(--color-danger);
}

.ai-stream-body {
  max-height: 220px;
  overflow-y: auto;
  font-size: 13.5px;
  line-height: 1.65;
}

.ai-stream-footer {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 主画布 */
.editor-canvas-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 14px;
  flex: 1;
}

.editor-canvas-grid.is-split {
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
}

.editor-input-stage {
  position: relative;
  display: flex;
  flex-direction: column;
}

.feishu-markdown-textarea {
  width: 100%;
  min-height: 500px;
  flex: 1;
  padding: 20px 22px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: #ffffff;
  color: var(--color-text);
  font-family: var(--font-sans);
  font-size: 15px;
  line-height: 1.8;
  resize: vertical;
  outline: none;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.feishu-markdown-textarea:focus {
  border-color: #4f6ef7;
  box-shadow: 0 0 0 3px rgba(79, 110, 247, 0.14);
}

.doc-editor-shell.is-dark .feishu-markdown-textarea {
  background: #131f3a;
  border-color: rgba(148, 163, 184, 0.22);
  color: #f1f5ff;
}

.doc-editor-shell.is-dark .feishu-markdown-textarea:focus {
  border-color: #6366f1;
  box-shadow: 0 0 0 3px rgba(99, 102, 241, 0.24);
}

/* 划词悬浮菜单 */
.selection-floating-menu {
  position: absolute;
  z-index: 25;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 4px 6px;
  border-radius: 999px;
  background: #0f172a;
  color: #f8fafc;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.34);
  border: 1px solid rgba(148, 163, 184, 0.26);
}

.sf-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: #e2e8f0;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.sf-btn:hover {
  background: rgba(255, 255, 255, 0.12);
  color: #ffffff;
}

.sf-btn.is-ai {
  color: #a5b4fc;
  font-weight: 600;
}

.sf-sep {
  width: 1px;
  height: 14px;
  background: rgba(148, 163, 184, 0.28);
}

/* `/` 斜杠命令面板 */
.slash-command-popover {
  position: absolute;
  top: 16px;
  left: 20px;
  z-index: 28;
  width: 340px;
  max-width: calc(100% - 40px);
  padding: 8px;
  border-radius: 13px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 16px 38px rgba(15, 23, 42, 0.18);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.doc-editor-shell.is-dark .slash-command-popover {
  background: #172443;
  border-color: rgba(148, 163, 184, 0.24);
  box-shadow: 0 18px 42px rgba(2, 6, 23, 0.65);
}

.slash-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px 6px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--color-text-muted);
  border-bottom: 1px solid var(--color-border);
}

.slash-kbd {
  font-family: var(--font-mono);
  font-size: 10.5px;
}

.slash-empty {
  padding: 12px;
  font-size: 12px;
  color: var(--color-text-muted);
  text-align: center;
}

.slash-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 9px;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.slash-item.is-active {
  background: var(--color-primary-soft);
}

.slash-item-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.slash-item-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
}

.slash-item-desc {
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.slash-tag {
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 700;
  white-space: nowrap;
}

.slash-tag.is-ai {
  background: rgba(124, 77, 255, 0.16);
  color: #7c4dff;
}

.doc-editor-shell.is-dark .slash-tag.is-ai {
  color: #c4b5fd;
}

.slash-tag.is-tpl {
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
}

/* 预览对照栏 */
.editor-preview-pane {
  padding: 16px 20px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  max-height: 560px;
  overflow-y: auto;
}

.doc-editor-shell.is-dark .editor-preview-pane {
  background: #0f172a;
  border-color: rgba(148, 163, 184, 0.18);
}

.preview-pane-label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--color-text-muted);
  margin-bottom: 12px;
  padding-bottom: 8px;
  border-bottom: 1px dashed var(--color-border);
}

.preview-prose {
  font-size: 15px;
  line-height: 1.75;
}

/* 底部状态栏 */
.editor-bottom-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 8px 14px;
  border-radius: 10px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12px;
  color: var(--color-text-secondary);
}

.doc-editor-shell.is-dark .editor-bottom-bar {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.16);
}

.bottom-metrics,
.bottom-shortcuts {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.bottom-metrics strong {
  font-family: var(--font-mono);
  color: var(--color-text);
}

.bottom-shortcuts kbd {
  padding: 1px 6px;
  border-radius: 5px;
  font-family: var(--font-mono);
  font-size: 11px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text);
}

@media (max-width: 960px) {
  .editor-canvas-grid.is-split {
    grid-template-columns: 1fr;
  }
}
</style>
