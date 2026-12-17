<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ChevronDown,
  ChevronRight,
  Copy,
  GitBranch,
  Sparkles,
  Target,
} from 'lucide-vue-next'
import type { AggregatedDoc, DocSection } from '@/utils/knowledgeDocAggregator'

interface MindmapGroup {
  id: string
  title: string
  level: 1 | 2 | 3
  sectionId: string
  pageRangeLabel: string
  wordCount: number
  children: DocSection[]
}

const props = defineProps<{
  visible: boolean
  doc: AggregatedDoc | null
  isDark: boolean
  canSaveAsNative?: boolean
  savingAsNative?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'jump-section', sectionId: string): void
  (e: 'ask-ai-mindmap'): void
  (e: 'save-as-native'): void
}>()

const collapsedIds = ref<Record<string, boolean>>({})

const groups = computed<MindmapGroup[]>(() => {
  if (!props.doc) return []
  const result: MindmapGroup[] = []
  let currentGroup: MindmapGroup | null = null

  for (const sec of props.doc.sections) {
    if (sec.level === 1 || !currentGroup) {
      currentGroup = {
        id: sec.id,
        title: sec.title,
        level: sec.level,
        sectionId: sec.id,
        pageRangeLabel: sec.pageRangeLabel,
        wordCount: sec.wordCount,
        children: [],
      }
      result.push(currentGroup)
    } else {
      currentGroup.children.push(sec)
    }
  }
  return result
})

function toggleGroup(id: string) {
  collapsedIds.value = {
    ...collapsedIds.value,
    [id]: !collapsedIds.value[id],
  }
}

function handleJump(sectionId: string) {
  emit('jump-section', sectionId)
  emit('update:visible', false)
}

async function copyMarkdownOutline() {
  if (!props.doc) return
  const lines = [`# ${props.doc.filename}`]
  for (const sec of props.doc.sections) {
    const indent = '  '.repeat(sec.level - 1)
    lines.push(`${indent}- ${sec.title}（${sec.pageRangeLabel}）`)
  }
  try {
    await navigator.clipboard.writeText(lines.join('\n'))
    ElMessage.success('已复制 Markdown 导图大纲到剪贴板')
  } catch {
    ElMessage.warning('剪贴板写入失败，请手动复制')
  }
}
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="860px"
    top="6vh"
    destroy-on-close
    class="mindmap-dialog"
    @update:model-value="emit('update:visible', $event)"
  >
    <template #header>
      <div class="mm-header">
        <div class="mm-title-group">
          <span class="mm-icon-badge">
            <GitBranch :size="16" />
          </span>
          <div>
            <h3>文档结构思维导图</h3>
            <p v-if="doc">
              {{ doc.filename }} · 已自动去重聚合为 {{ doc.deduplicatedSectionCount }} 个核心知识节点
            </p>
          </div>
        </div>
        <div class="mm-header-actions">
          <button type="button" class="mm-ghost-btn" @click="copyMarkdownOutline">
            <Copy :size="13" />
            <span>复制 Markdown 大纲</span>
          </button>
          <button
            v-if="canSaveAsNative && doc"
            type="button"
            class="mm-ghost-btn"
            :disabled="savingAsNative"
            @click="emit('save-as-native')"
          >
            <GitBranch :size="13" />
            <span>{{ savingAsNative ? '保存中...' : '存为可编辑导图文档' }}</span>
          </button>
          <button type="button" class="mm-ai-btn" @click="emit('ask-ai-mindmap')">
            <Sparkles :size="13" />
            <span>交由 AI 深度拓展</span>
          </button>
        </div>
      </div>
    </template>

    <div class="mm-canvas" :class="{ 'is-dark': isDark }">
      <div v-if="!doc || groups.length === 0" class="mm-empty">
        当前文档暂无可生成的章节节点。
      </div>

      <div v-else class="mm-tree-layout">
        <!-- 根节点 -->
        <div class="mm-root-col">
          <div class="mm-root-node">
            <span class="mm-root-pill">{{ doc.fileExt.toUpperCase() }}</span>
            <div class="mm-root-title">{{ doc.filename }}</div>
            <div class="mm-root-meta">
              {{ doc.deduplicatedSectionCount }} 章节 · {{ doc.wordCount }} 字
            </div>
          </div>
        </div>

        <!-- 分支节点 -->
        <div class="mm-branches-col">
          <div v-for="(group, gIdx) in groups" :key="group.id" class="mm-branch-row">
            <div class="mm-branch-main" :class="`tone-${gIdx % 4}`">
              <button
                v-if="group.children.length > 0"
                type="button"
                class="mm-collapse-btn"
                @click="toggleGroup(group.id)"
              >
                <ChevronRight v-if="collapsedIds[group.id]" :size="14" />
                <ChevronDown v-else :size="14" />
              </button>
              <span v-else class="mm-leaf-dot" />
              <button
                type="button"
                class="mm-node-trigger"
                @click="handleJump(group.sectionId)"
              >
                <span class="mm-node-text">{{ group.title }}</span>
                <span class="mm-node-loc">{{ group.pageRangeLabel }}</span>
              </button>
              <Target :size="13" class="mm-jump-ic" />
            </div>

            <div
              v-if="group.children.length > 0 && !collapsedIds[group.id]"
              class="mm-children-list"
            >
              <button
                v-for="child in group.children"
                :key="child.id"
                type="button"
                class="mm-child-pill"
                :class="{ 'is-l3': child.level === 3 }"
                @click="handleJump(child.id)"
              >
                <span class="mm-child-dot" />
                <span class="mm-child-title">{{ child.title }}</span>
                <span class="mm-child-page">{{ child.pageRangeLabel }}</span>
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.mm-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding-right: 22px;
}

.mm-title-group {
  display: flex;
  align-items: center;
  gap: 11px;
}

.mm-icon-badge {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.mm-title-group h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text);
}

.mm-title-group p {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.mm-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.mm-ghost-btn,
.mm-ai-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 12px;
  border-radius: 9px;
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.16s ease;
}

.mm-ghost-btn {
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.mm-ghost-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.mm-ai-btn {
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  border: none;
  color: #ffffff;
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.25);
}

.mm-ai-btn:hover {
  filter: brightness(1.06);
}

.mm-canvas {
  min-height: 340px;
  max-height: 64vh;
  overflow: auto;
  padding: 20px;
  border-radius: 14px;
  background: radial-gradient(circle at 20% 20%, rgba(79, 110, 247, 0.06), transparent 55%),
    var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.mm-canvas.is-dark {
  background: radial-gradient(circle at 18% 18%, rgba(99, 102, 241, 0.14), transparent 55%),
    #0b1120;
  border-color: rgba(148, 163, 184, 0.18);
}

.mm-empty {
  padding: 64px 20px;
  text-align: center;
  color: var(--color-text-muted);
}

.mm-tree-layout {
  display: flex;
  align-items: flex-start;
  gap: 24px;
}

.mm-root-col {
  flex: 0 0 210px;
  position: sticky;
  top: 0;
}

.mm-root-node {
  padding: 16px;
  border-radius: 14px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  box-shadow: 0 10px 26px rgba(79, 110, 247, 0.28);
}

.mm-root-pill {
  display: inline-block;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 700;
  background: rgba(255, 255, 255, 0.2);
  margin-bottom: 8px;
}

.mm-root-title {
  font-size: 14px;
  font-weight: 700;
  line-height: 1.45;
  word-break: break-word;
}

.mm-root-meta {
  margin-top: 8px;
  font-size: 11.5px;
  opacity: 0.86;
  font-family: var(--font-mono);
}

.mm-branches-col {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
  border-left: 2px solid rgba(79, 110, 247, 0.28);
  padding-left: 18px;
}

.mm-branch-row {
  display: flex;
  flex-direction: column;
  gap: 7px;
  position: relative;
}

.mm-branch-row::before {
  content: '';
  position: absolute;
  left: -18px;
  top: 19px;
  width: 18px;
  height: 2px;
  background: rgba(79, 110, 247, 0.28);
}

.mm-branch-main {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border-radius: 11px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-left-width: 3px;
  transition: transform 0.14s ease, border-color 0.14s ease;
}

.mm-canvas.is-dark .mm-branch-main {
  background: #111b35;
  border-color: rgba(148, 163, 184, 0.2);
}

.mm-branch-main.tone-0 {
  border-left-color: #4f6ef7;
}
.mm-branch-main.tone-1 {
  border-left-color: #8b5cf6;
}
.mm-branch-main.tone-2 {
  border-left-color: #10b981;
}
.mm-branch-main.tone-3 {
  border-left-color: #f59e0b;
}

.mm-branch-main:hover {
  transform: translateX(2px);
  border-color: rgba(79, 110, 247, 0.55);
}

.mm-collapse-btn {
  width: 22px;
  height: 22px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.mm-collapse-btn:hover {
  background: var(--color-hover);
}

.mm-leaf-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--color-primary);
  margin: 0 7px;
  flex-shrink: 0;
}

.mm-node-trigger {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  padding: 0;
  text-align: left;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  cursor: pointer;
}

.mm-node-text {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mm-node-loc {
  font-size: 11px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
  white-space: nowrap;
}

.mm-jump-ic {
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.mm-children-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-left: 20px;
  padding-left: 14px;
  border-left: 1px dashed rgba(148, 163, 184, 0.4);
}

.mm-child-pill {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 11px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
  transition: all 0.14s ease;
}

.mm-canvas.is-dark .mm-child-pill {
  background: rgba(20, 32, 59, 0.85);
  border-color: rgba(148, 163, 184, 0.18);
}

.mm-child-pill.is-l3 {
  margin-left: 14px;
  font-size: 12px;
}

.mm-child-pill:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.mm-child-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--color-accent);
  flex-shrink: 0;
}

.mm-child-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mm-child-page {
  font-size: 11px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
  white-space: nowrap;
}

@media (max-width: 760px) {
  .mm-tree-layout {
    flex-direction: column;
  }
  .mm-root-col {
    position: static;
    width: 100%;
  }
}
</style>
