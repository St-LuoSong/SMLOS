<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MessageSquareText,
  NotebookPen,
  Search,
  Star,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'

interface SheetCell {
  text: string
  rowSpan: number
  colSpan: number
  hidden: boolean
}

interface ParsedSheet {
  name: string
  rows: SheetCell[][]
  totalRows: number
  totalCols: number
  truncatedRows: boolean
}

const MAX_DISPLAY_ROWS = 400
const MAX_DISPLAY_COLS = 40

const props = defineProps<{
  blob: Blob | null
  fileExt: string
  filename: string
  isDark: boolean
  hasSplitEditor?: boolean
}>()

const emit = defineEmits<{
  (e: 'ask-ai', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'add-highlight', payload: { text: string; pageNo: number; locationLabel: string }): void
  (e: 'excerpt-to-note', payload: { text: string; pageNo: number; locationLabel: string }): void
}>()

const loading = ref(false)
const errorText = ref<string | null>(null)
const sheets = ref<ParsedSheet[]>([])
const activeSheetIndex = ref(0)
const filterKeyword = ref('')
const freezeHeader = ref(true)
const selectedCellText = ref('')

const activeSheet = computed(() => sheets.value[activeSheetIndex.value] || null)

const filteredRows = computed(() => {
  const sheet = activeSheet.value
  if (!sheet) return []
  const kw = filterKeyword.value.trim().toLowerCase()
  if (!kw) return sheet.rows
  return sheet.rows.filter((row, idx) => {
    if (freezeHeader.value && idx === 0) return true
    return row.some((c) => !c.hidden && c.text.toLowerCase().includes(kw))
  })
})

function parseCsvText(raw: string): ParsedSheet {
  const rows: string[][] = []
  let currentRow: string[] = []
  let currentField = ''
  let inQuotes = false
  const text = raw.replace(/^\uFEFF/, '')

  for (let i = 0; i < text.length; i++) {
    const ch = text[i]
    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          currentField += '"'
          i++
        } else {
          inQuotes = false
        }
      } else {
        currentField += ch
      }
    } else if (ch === '"') {
      inQuotes = true
    } else if (ch === ',') {
      currentRow.push(currentField)
      currentField = ''
    } else if (ch === '\r') {
      if (text[i + 1] === '\n') i++
      currentRow.push(currentField)
      rows.push(currentRow)
      currentRow = []
      currentField = ''
    } else if (ch === '\n') {
      currentRow.push(currentField)
      rows.push(currentRow)
      currentRow = []
      currentField = ''
    } else {
      currentField += ch
    }
  }
  if (currentField.length > 0 || currentRow.length > 0) {
    currentRow.push(currentField)
    rows.push(currentRow)
  }

  const totalRows = rows.length
  const totalCols = Math.min(
    MAX_DISPLAY_COLS,
    rows.reduce((max, r) => Math.max(max, r.length), 0),
  )
  const truncatedRows = totalRows > MAX_DISPLAY_ROWS
  const sliced = rows.slice(0, MAX_DISPLAY_ROWS)
  const cells: SheetCell[][] = sliced.map((r) => {
    const line: SheetCell[] = []
    for (let c = 0; c < totalCols; c++) {
      line.push({
        text: (r[c] ?? '').trim(),
        rowSpan: 1,
        colSpan: 1,
        hidden: false,
      })
    }
    return line
  })

  return {
    name: 'CSV 数据表',
    rows: cells,
    totalRows,
    totalCols,
    truncatedRows,
  }
}

function formatExcelCellValue(val: unknown): string {
  if (val === null || val === undefined) return ''
  if (typeof val === 'string' || typeof val === 'number' || typeof val === 'boolean') {
    return String(val)
  }
  if (val instanceof Date) {
    return val.toISOString().slice(0, 10)
  }
  if (typeof val === 'object') {
    const obj = val as Record<string, unknown>
    if (obj.result !== undefined && obj.result !== null) {
      return formatExcelCellValue(obj.result)
    }
    if (typeof obj.text === 'string') return obj.text
    if (Array.isArray(obj.richText)) {
      return obj.richText.map((r: any) => String(r?.text ?? '')).join('')
    }
    if (typeof obj.formula === 'string') return `=${obj.formula}`
  }
  return String(val)
}

async function parseWorkbook(blob: Blob, ext: string) {
  loading.value = true
  errorText.value = null
  sheets.value = []
  activeSheetIndex.value = 0
  selectedCellText.value = ''

  try {
    const lower = ext.toLowerCase()
    if (lower === 'csv') {
      const text = await blob.text()
      sheets.value = [parseCsvText(text)]
      return
    }

    const ExcelJSMod = await import('exceljs')
    const WorkbookCtor = ExcelJSMod.Workbook || (ExcelJSMod as any).default?.Workbook
    if (!WorkbookCtor) {
      throw new Error('表格渲染模块初始化失败')
    }
    const wb = new WorkbookCtor()
    const buf = await blob.arrayBuffer()
    await wb.xlsx.load(buf)

    const parsed: ParsedSheet[] = []
    wb.worksheets.forEach((ws: any) => {
      const totalRows = Math.max(0, ws.rowCount || 0)
      const totalCols = Math.min(MAX_DISPLAY_COLS, Math.max(0, ws.columnCount || 0))
      const rowLimit = Math.min(totalRows, MAX_DISPLAY_ROWS)
      const grid: SheetCell[][] = []
      for (let r = 1; r <= rowLimit; r++) {
        const row = ws.getRow(r)
        const line: SheetCell[] = []
        for (let c = 1; c <= totalCols; c++) {
          const cell = row.getCell(c)
          line.push({
            text: formatExcelCellValue(cell.value),
            rowSpan: 1,
            colSpan: 1,
            hidden: false,
          })
        }
        grid.push(line)
      }

      // 处理合并单元格
      const merges: string[] = Array.isArray(ws.model?.merges) ? ws.model.merges : []
      for (const rangeStr of merges) {
        const m = /^([A-Z]+)(\d+):([A-Z]+)(\d+)$/i.exec(rangeStr.trim())
        if (!m) continue
        const c1 = colLettersToIndex(m[1]) - 1
        const r1 = Number(m[2]) - 1
        const c2 = colLettersToIndex(m[3]) - 1
        const r2 = Number(m[4]) - 1
        if (r1 < 0 || c1 < 0 || r1 >= rowLimit || c1 >= totalCols) continue
        const clampedR2 = Math.min(r2, rowLimit - 1)
        const clampedC2 = Math.min(c2, totalCols - 1)
        const master = grid[r1]?.[c1]
        if (!master) continue
        master.rowSpan = Math.max(1, clampedR2 - r1 + 1)
        master.colSpan = Math.max(1, clampedC2 - c1 + 1)
        for (let rr = r1; rr <= clampedR2; rr++) {
          for (let cc = c1; cc <= clampedC2; cc++) {
            if (rr === r1 && cc === c1) continue
            if (grid[rr]?.[cc]) {
              grid[rr][cc].hidden = true
            }
          }
        }
      }

      parsed.push({
        name: ws.name || `Sheet ${parsed.length + 1}`,
        rows: grid,
        totalRows,
        totalCols,
        truncatedRows: totalRows > MAX_DISPLAY_ROWS,
      })
    })

    sheets.value = parsed
  } catch (err: any) {
    errorText.value = err?.message || '表格解析失败，请下载原件查看'
  } finally {
    loading.value = false
  }
}

function colLettersToIndex(letters: string): number {
  let num = 0
  const upper = letters.toUpperCase()
  for (let i = 0; i < upper.length; i++) {
    num = num * 26 + (upper.charCodeAt(i) - 64)
  }
  return num
}

function captureSelectionOrCell(fallbackText?: string) {
  const sel = window.getSelection()?.toString().trim()
  if (sel) {
    selectedCellText.value = sel
  } else if (fallbackText) {
    selectedCellText.value = fallbackText
  }
}

function triggerSelectionAction(kind: 'ask' | 'highlight' | 'excerpt') {
  const text = (window.getSelection()?.toString().trim() || selectedCellText.value).trim()
  if (!text) {
    ElMessage.info('请先点击或划选表格中的内容')
    return
  }
  const pageNo = activeSheetIndex.value + 1
  const locationLabel = activeSheet.value?.name || `Sheet ${pageNo}`
  if (kind === 'ask') {
    emit('ask-ai', { text, pageNo, locationLabel })
  } else if (kind === 'highlight') {
    emit('add-highlight', { text, pageNo, locationLabel })
  } else {
    emit('excerpt-to-note', { text, pageNo, locationLabel })
  }
}

watch(
  () => [props.blob, props.fileExt] as const,
  ([blob, ext]) => {
    if (blob) {
      void parseWorkbook(blob, ext)
    } else {
      sheets.value = []
    }
  },
  { immediate: true },
)
</script>

<template>
  <div class="sheet-preview-shell" :class="{ 'is-dark': isDark }">
    <div class="sheet-toolbar">
      <div class="sheet-toolbar-left">
        <span class="sheet-badge">
          <DocTypeIcon :ext="fileExt || 'xlsx'" :size="15" />
          <span>电子表格预览</span>
        </span>
        <div class="sheet-search">
          <Search :size="13" />
          <input
            v-model="filterKeyword"
            type="text"
            placeholder="筛选当前工作表行..."
            class="sheet-search-input"
          />
        </div>
        <label class="sheet-freeze-toggle">
          <input v-model="freezeHeader" type="checkbox" />
          <span>冻结首行</span>
        </label>
      </div>

      <div class="sheet-toolbar-right">
        <button
          type="button"
          class="sheet-act-btn"
          :disabled="!selectedCellText"
          title="将选中表格内容发给 AI"
          @click="triggerSelectionAction('ask')"
        >
          <MessageSquareText :size="13" />
          <span>问 AI</span>
        </button>
        <button
          type="button"
          class="sheet-act-btn"
          :disabled="!selectedCellText"
          title="加入课程重点本"
          @click="triggerSelectionAction('highlight')"
        >
          <Star :size="13" />
          <span>重点本</span>
        </button>
        <button
          type="button"
          class="sheet-act-btn is-accent"
          :disabled="!selectedCellText"
          :title="hasSplitEditor ? '带原件溯源摘录到右侧笔记' : '摘录到课程笔记'"
          @click="triggerSelectionAction('excerpt')"
        >
          <NotebookPen :size="13" />
          <span>摘录到笔记</span>
        </button>
      </div>
    </div>

    <div v-if="loading" class="sheet-state-box">正在解析电子表格工作表...</div>
    <div v-else-if="errorText" class="sheet-state-box is-error">{{ errorText }}</div>
    <div v-else-if="!activeSheet || activeSheet.rows.length === 0" class="sheet-state-box">
      当前工作表暂无可展示单元格数据
    </div>
    <div v-else class="sheet-viewport" @mouseup="captureSelectionOrCell()">
      <div v-if="activeSheet.truncatedRows" class="sheet-truncate-tip">
        当前工作表共 {{ activeSheet.totalRows }} 行，只读预览已展示前 {{ MAX_DISPLAY_ROWS }} 行，完整数据请点击右上角下载原件。
      </div>
      <table class="sheet-table" :class="{ 'is-freeze-head': freezeHeader }">
        <tbody>
          <tr v-for="(row, rIdx) in filteredRows" :key="rIdx" :class="{ 'is-header-row': rIdx === 0 && freezeHeader }">
            <td class="sheet-row-num">{{ rIdx + 1 }}</td>
            <template v-for="(cell, cIdx) in row" :key="cIdx">
              <td
                v-if="!cell.hidden"
                :rowspan="cell.rowSpan > 1 ? cell.rowSpan : undefined"
                :colspan="cell.colSpan > 1 ? cell.colSpan : undefined"
                class="sheet-cell"
                :class="{ 'is-selected': selectedCellText && cell.text === selectedCellText }"
                @click="captureSelectionOrCell(cell.text)"
              >
                {{ cell.text }}
              </td>
            </template>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="sheets.length > 0" class="sheet-tabs-bar">
      <button
        v-for="(sheet, idx) in sheets"
        :key="sheet.name + idx"
        type="button"
        class="sheet-tab-btn"
        :class="{ 'is-active': idx === activeSheetIndex }"
        @click="activeSheetIndex = idx"
      >
        <span>{{ sheet.name }}</span>
        <span class="sheet-tab-meta">{{ sheet.totalRows }}×{{ sheet.totalCols }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.sheet-preview-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 460px;
  background: var(--color-surface, #ffffff);
  color: var(--color-text-primary, #0f172a);
  border-radius: 14px;
  border: 1px solid var(--color-border-subtle, #e2e8f0);
  overflow: hidden;
}

.sheet-preview-shell.is-dark {
  background: #0f172a;
  color: #e2e8f0;
  border-color: rgba(148, 163, 184, 0.2);
}

.sheet-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-bottom: 1px solid var(--color-border-subtle, #e2e8f0);
  background: rgba(248, 250, 252, 0.85);
}

.sheet-preview-shell.is-dark .sheet-toolbar {
  background: rgba(15, 23, 42, 0.92);
  border-bottom-color: rgba(148, 163, 184, 0.16);
}

.sheet-toolbar-left,
.sheet-toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.sheet-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #047857;
  background: rgba(16, 185, 129, 0.12);
}

.sheet-preview-shell.is-dark .sheet-badge {
  color: #6ee7b7;
  background: rgba(16, 185, 129, 0.18);
}

.sheet-search {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border-subtle, #cbd5e1);
  background: var(--color-surface, #ffffff);
  color: var(--color-text-secondary, #64748b);
}

.sheet-preview-shell.is-dark .sheet-search {
  background: rgba(30, 41, 59, 0.85);
  border-color: rgba(148, 163, 184, 0.25);
  color: #94a3b8;
}

.sheet-search-input {
  border: none;
  outline: none;
  background: transparent;
  font-size: 12.5px;
  width: 150px;
  color: inherit;
}

.sheet-freeze-toggle {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  color: var(--color-text-secondary, #475569);
  cursor: pointer;
}

.sheet-preview-shell.is-dark .sheet-freeze-toggle {
  color: #cbd5e1;
}

.sheet-act-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border-subtle, #cbd5e1);
  background: var(--color-surface, #ffffff);
  color: var(--color-text-primary, #1e293b);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.sheet-act-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.sheet-act-btn.is-accent {
  border-color: rgba(79, 70, 229, 0.35);
  color: #4f46e5;
  background: rgba(79, 70, 229, 0.08);
}

.sheet-preview-shell.is-dark .sheet-act-btn {
  background: rgba(30, 41, 59, 0.85);
  border-color: rgba(148, 163, 184, 0.24);
  color: #e2e8f0;
}

.sheet-preview-shell.is-dark .sheet-act-btn.is-accent {
  color: #a5b4fc;
  background: rgba(99, 102, 241, 0.2);
}

.sheet-state-box {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px 20px;
  font-size: 13.5px;
  color: var(--color-text-secondary, #64748b);
}

.sheet-state-box.is-error {
  color: #ef4444;
}

.sheet-viewport {
  flex: 1;
  overflow: auto;
  position: relative;
}

.sheet-truncate-tip {
  padding: 7px 14px;
  font-size: 12px;
  color: #b45309;
  background: rgba(245, 158, 11, 0.12);
  border-bottom: 1px solid rgba(245, 158, 11, 0.2);
}

.sheet-table {
  border-collapse: collapse;
  width: max-content;
  min-width: 100%;
  font-size: 13px;
}

.sheet-row-num {
  position: sticky;
  left: 0;
  z-index: 2;
  min-width: 40px;
  text-align: center;
  font-size: 11.5px;
  color: #64748b;
  background: #f8fafc;
  border-right: 1px solid #e2e8f0;
  border-bottom: 1px solid #e2e8f0;
  padding: 6px 8px;
  user-select: none;
}

.sheet-cell {
  border-right: 1px solid #e2e8f0;
  border-bottom: 1px solid #e2e8f0;
  padding: 7px 12px;
  max-width: 320px;
  white-space: pre-wrap;
  word-break: break-word;
  vertical-align: top;
}

.sheet-cell.is-selected {
  background: rgba(99, 102, 241, 0.12);
}

.sheet-table.is-freeze-head tr.is-header-row td {
  position: sticky;
  top: 0;
  z-index: 3;
  font-weight: 600;
  background: #f1f5f9;
}

.sheet-table.is-freeze-head tr.is-header-row td.sheet-row-num {
  z-index: 4;
}

.sheet-preview-shell.is-dark .sheet-row-num {
  background: #1e293b;
  color: #94a3b8;
  border-color: rgba(148, 163, 184, 0.2);
}

.sheet-preview-shell.is-dark .sheet-cell {
  border-color: rgba(148, 163, 184, 0.18);
}

.sheet-preview-shell.is-dark .sheet-table.is-freeze-head tr.is-header-row td {
  background: #1e293b;
  color: #f8fafc;
}

.sheet-tabs-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  overflow-x: auto;
  padding: 8px 12px;
  border-top: 1px solid var(--color-border-subtle, #e2e8f0);
  background: #f8fafc;
}

.sheet-preview-shell.is-dark .sheet-tabs-bar {
  background: #111827;
  border-top-color: rgba(148, 163, 184, 0.18);
}

.sheet-tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border-radius: 8px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text-secondary, #475569);
  font-size: 12.5px;
  cursor: pointer;
  white-space: nowrap;
}

.sheet-tab-btn.is-active {
  background: var(--color-surface, #ffffff);
  color: #4f46e5;
  border-color: rgba(79, 70, 229, 0.3);
  font-weight: 600;
}

.sheet-preview-shell.is-dark .sheet-tab-btn {
  color: #94a3b8;
}

.sheet-preview-shell.is-dark .sheet-tab-btn.is-active {
  background: rgba(99, 102, 241, 0.22);
  color: #c7d2fe;
}

.sheet-tab-meta {
  font-size: 11px;
  opacity: 0.7;
}
</style>
