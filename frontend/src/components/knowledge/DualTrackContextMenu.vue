<script setup lang="ts">
import {
  Columns2,
  Download,
  Eye,
  GitBranch,
  Pencil,
  RefreshCw,
  Sparkles,
  Trash2,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import type { KbSourceFileItem } from '@/services/knowledge'

export interface ContextMenuNativeNote {
  id: string
  title: string
  summary: string | null
  docFormat: string
  createdBy: string | null
  depth: number
  updatedAt: string
  version: number
}

export type DualTrackContextMenuState =
  | { kind: 'source'; x: number; y: number; file: KbSourceFileItem }
  | { kind: 'note'; x: number; y: number; note: ContextMenuNativeNote }

defineProps<{
  menu: DualTrackContextMenuState | null
  isDark: boolean
  canEdit: boolean
  canManage: boolean
  canRequestFileChange?: boolean
  hasActiveSourceFile: boolean
  canDeleteNote: boolean
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'preview-source', file: KbSourceFileItem): void
  (e: 'ask-ai-source', file: KbSourceFileItem): void
  (e: 'open-mindmap', file: KbSourceFileItem): void
  (e: 'download-source', file: KbSourceFileItem): void
  (e: 'reparse-file', file: KbSourceFileItem): void
  (e: 'open-vision', file: KbSourceFileItem): void
  (e: 'delete-file', file: KbSourceFileItem): void
  (e: 'request-delete-file', file: KbSourceFileItem): void
  (e: 'open-note-full', note: ContextMenuNativeNote): void
  (e: 'open-note-split', note: ContextMenuNativeNote): void
  (e: 'rename-note', note: ContextMenuNativeNote): void
  (e: 'open-export'): void
  (e: 'delete-note', note: ContextMenuNativeNote): void
}>()
</script>

<template>
  <Teleport to="body">
    <div
      v-if="menu"
      class="dtw-ctx-menu"
      :class="{ 'is-dark': isDark }"
      :style="{ left: `${menu.x}px`, top: `${menu.y}px` }"
      @click.stop
      @contextmenu.prevent
    >
      <template v-if="menu.kind === 'source'">
        <div class="dtw-ctx-header">
          <DocTypeIcon :ext="menu.file.fileExt" :size="15" />
          <span>{{ menu.file.originalFilename }}</span>
        </div>
        <button
          type="button"
          class="dtw-ctx-item"
          @click="emit('preview-source', menu.file); emit('close')"
        >
          <Eye :size="14" />
          <span>打开原件预览</span>
        </button>
        <button
          type="button"
          class="dtw-ctx-item"
          @click="emit('ask-ai-source', menu.file)"
        >
          <Sparkles :size="14" />
          <span>基于本文向 AI 提问</span>
        </button>
        <button
          type="button"
          class="dtw-ctx-item"
          @click="emit('open-mindmap', menu.file); emit('close')"
        >
          <GitBranch :size="14" />
          <span>生成文档思维导图</span>
        </button>
        <button
          type="button"
          class="dtw-ctx-item"
          @click="emit('download-source', menu.file)"
        >
          <Download :size="14" />
          <span>下载原始文件</span>
        </button>
        <template v-if="canEdit">
          <div class="dtw-ctx-divider" />
          <button
            type="button"
            class="dtw-ctx-item"
            @click="emit('reparse-file', menu.file); emit('close')"
          >
            <RefreshCw :size="14" />
            <span>重新解析与向量索引</span>
          </button>
          <button
            v-if="(menu.file.fileExt || '').toLowerCase() === 'pdf'"
            type="button"
            class="dtw-ctx-item"
            @click="emit('open-vision', menu.file); emit('close')"
          >
            <Sparkles :size="14" />
            <span>Vision 复杂公式精细还原</span>
          </button>
        </template>
        <template v-if="canManage || canRequestFileChange">
          <div class="dtw-ctx-divider" />
          <button
            v-if="canManage"
            type="button"
            class="dtw-ctx-item is-danger"
            @click="emit('delete-file', menu.file); emit('close')"
          >
            <Trash2 :size="14" />
            <span>删除原始资料</span>
          </button>
          <button
            v-else-if="canRequestFileChange"
            type="button"
            class="dtw-ctx-item is-danger"
            @click="emit('request-delete-file', menu.file); emit('close')"
          >
            <Trash2 :size="14" />
            <span>申请删除原件（待审核）</span>
          </button>
        </template>
      </template>

      <template v-else>
        <div class="dtw-ctx-header">
          <DocTypeIcon :doc-format="menu.note.docFormat || 'RICH_TEXT'" :size="15" />
          <span>{{ menu.note.title }}</span>
        </div>
        <button
          type="button"
          class="dtw-ctx-item"
          @click="emit('open-note-full', menu.note); emit('close')"
        >
          <Eye :size="14" />
          <span>全宽打开编辑</span>
        </button>
        <button
          v-if="hasActiveSourceFile"
          type="button"
          class="dtw-ctx-item"
          @click="emit('open-note-split', menu.note); emit('close')"
        >
          <Columns2 :size="14" />
          <span>右侧分屏对照打开</span>
        </button>
        <button
          v-if="canEdit"
          type="button"
          class="dtw-ctx-item"
          @click="emit('rename-note', menu.note)"
        >
          <Pencil :size="14" />
          <span>重命名文档</span>
        </button>
        <button
          type="button"
          class="dtw-ctx-item"
          @click="emit('open-export'); emit('close')"
        >
          <Download :size="14" />
          <span>导出整合文档</span>
        </button>
        <template v-if="canDeleteNote">
          <div class="dtw-ctx-divider" />
          <button
            type="button"
            class="dtw-ctx-item is-danger"
            @click="emit('delete-note', menu.note); emit('close')"
          >
            <Trash2 :size="14" />
            <span>删除自编文档</span>
          </button>
        </template>
      </template>
    </div>
  </Teleport>
</template>

<style>
/* Teleport 到 body 的目录右键上下文菜单小窗 */
.dtw-ctx-menu {
  position: fixed;
  z-index: 4000;
  min-width: 204px;
  max-width: 260px;
  padding: 6px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(16px);
  border: 1px solid rgba(148, 163, 184, 0.28);
  box-shadow: 0 14px 36px rgba(15, 23, 42, 0.18);
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: #0f172a;
}

.dtw-ctx-menu.is-dark {
  background: rgba(17, 24, 39, 0.96);
  border-color: rgba(148, 163, 184, 0.24);
  box-shadow: 0 16px 40px rgba(2, 6, 23, 0.55);
  color: #f1f5f9;
}

.dtw-ctx-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px 6px;
  margin-bottom: 2px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.2);
  font-size: 11.5px;
  font-weight: 600;
  color: #64748b;
}

.dtw-ctx-menu.is-dark .dtw-ctx-header {
  color: #94a3b8;
}

.dtw-ctx-header span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dtw-ctx-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 9px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 12.5px;
  font-weight: 500;
  text-align: left;
  cursor: pointer;
  transition: background 0.12s ease, color 0.12s ease;
}

.dtw-ctx-item:hover {
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
}

.dtw-ctx-menu.is-dark .dtw-ctx-item:hover {
  background: rgba(99, 102, 241, 0.22);
  color: #c7d2fe;
}

.dtw-ctx-item.is-danger {
  color: #ef4444;
}

.dtw-ctx-item.is-danger:hover {
  background: rgba(239, 68, 68, 0.12);
  color: #dc2626;
}

.dtw-ctx-menu.is-dark .dtw-ctx-item.is-danger:hover {
  background: rgba(239, 68, 68, 0.2);
  color: #fca5a5;
}

.dtw-ctx-divider {
  height: 1px;
  margin: 3px 6px;
  background: rgba(148, 163, 184, 0.22);
}
</style>
