/**
 * Univer 纯表格（IWorkbookData）工具集（TASK-021 / REQ-008 / ADR-016）：
 * - 抽取多 Sheet 结构化 Markdown 文本用于 Qdrant RAG 增量同步
 * - 基于已安装 MIT 协议 exceljs 实现无额外依赖的 .xlsx 导入与导出
 */

export function buildDefaultBlankWorkbook(title = '未命名数据表'): Record<string, any> {
  return {
    id: `wb-${Date.now()}`,
    name: title,
    appVersion: '0.5.0',
    locale: 'zhCN',
    styles: {},
    sheetOrder: ['sheet-01'],
    sheets: {
      'sheet-01': {
        id: 'sheet-01',
        name: 'Sheet1',
        rowCount: 40,
        columnCount: 14,
        defaultColumnWidth: 120,
        defaultRowHeight: 28,
        cellData: {},
      },
    },
  }
}

function escapeMdCell(raw: unknown): string {
  if (raw === null || raw === undefined) return ''
  return String(raw)
    .replace(/\r?\n/g, ' ')
    .replace(/\|/g, '\\|')
    .trim()
}

function readCellText(cell: any): string {
  if (!cell || typeof cell !== 'object') return ''
  if (cell.v !== undefined && cell.v !== null && String(cell.v).trim() !== '') {
    return escapeMdCell(cell.v)
  }
  if (cell.p?.body?.dataStream) {
    return escapeMdCell(String(cell.p.body.dataStream).replace(/\r/g, ' '))
  }
  if (cell.f !== undefined && cell.f !== null && String(cell.f).trim() !== '') {
    return escapeMdCell(cell.f)
  }
  return ''
}

/**
 * 将 Univer IWorkbookData 快照转为结构化 GFM Markdown 表格，供后端入库与 Qdrant 增量切片检索。
 */
export function extractWorkbookMarkdown(snapshot: Record<string, any> | null, title: string): string {
  if (!snapshot || !snapshot.sheets || typeof snapshot.sheets !== 'object') {
    return `# ${title || '数据表'}\n`
  }

  const sheetOrder: string[] = Array.isArray(snapshot.sheetOrder) && snapshot.sheetOrder.length > 0
    ? snapshot.sheetOrder
    : Object.keys(snapshot.sheets)

  const parts: string[] = [`# ${title || snapshot.name || '数据表'}`]

  for (const sheetId of sheetOrder) {
    const sheet = snapshot.sheets[sheetId]
    if (!sheet || typeof sheet !== 'object') continue
    const sheetName = String(sheet.name || sheetId)
    const cellData = sheet.cellData || {}
    const rowIndices = Object.keys(cellData)
      .map((k) => Number(k))
      .filter((n) => Number.isFinite(n) && n >= 0)
      .sort((a, b) => a - b)

    if (rowIndices.length === 0) continue

    let maxCol = -1
    const extractedRows: Array<{ r: number; cells: Map<number, string> }> = []
    for (const r of rowIndices) {
      const rowObj = cellData[String(r)]
      if (!rowObj || typeof rowObj !== 'object') continue
      const cells = new Map<number, string>()
      for (const ck of Object.keys(rowObj)) {
        const c = Number(ck)
        if (!Number.isFinite(c) || c < 0) continue
        const txt = readCellText(rowObj[ck])
        if (txt) {
          cells.set(c, txt)
          if (c > maxCol) maxCol = c
        }
      }
      if (cells.size > 0) {
        extractedRows.push({ r, cells })
      }
    }

    if (extractedRows.length === 0 || maxCol < 0) continue
    const cappedCols = Math.min(maxCol + 1, 32)
    parts.push(`\n## ${sheetName}\n`)

    const headerCells: string[] = []
    const firstRow = extractedRows[0]
    for (let c = 0; c < cappedCols; c++) {
      headerCells.push(firstRow.cells.get(c) || `列${c + 1}`)
    }
    parts.push(`| ${headerCells.join(' | ')} |`)
    parts.push(`| ${headerCells.map(() => '---').join(' | ')} |`)

    const maxBodyRows = Math.min(extractedRows.length, 300)
    for (let i = 1; i < maxBodyRows; i++) {
      const row = extractedRows[i]
      const line: string[] = []
      for (let c = 0; c < cappedCols; c++) {
        line.push(row.cells.get(c) || '')
      }
      parts.push(`| ${line.join(' | ')} |`)
    }
  }

  return parts.join('\n').trim()
}

/**
 * 复用 exceljs 将 Univer IWorkbookData 导出为标准 .xlsx 文件并触发浏览器下载。
 */
export async function exportWorkbookToXlsx(
  snapshot: Record<string, any>,
  filenameBase: string,
): Promise<void> {
  const ExcelJS = (await import('exceljs')).default
  const wb = new ExcelJS.Workbook()
  wb.creator = 'SMLOS 智学助手'
  wb.created = new Date()

  const sheetsObj = snapshot?.sheets || {}
  const sheetOrder: string[] = Array.isArray(snapshot?.sheetOrder) && snapshot.sheetOrder.length > 0
    ? snapshot.sheetOrder
    : Object.keys(sheetsObj)

  const usedNames = new Set<string>()
  for (const sheetId of sheetOrder) {
    const sheet = sheetsObj[sheetId]
    if (!sheet) continue
    let rawName = String(sheet.name || 'Sheet1').replace(/[\\/*?:[\]]/g, '_').slice(0, 31) || 'Sheet'
    let candidate = rawName
    let suffix = 1
    while (usedNames.has(candidate)) {
      candidate = `${rawName.slice(0, 27)}_${suffix++}`
    }
    usedNames.add(candidate)

    const ws = wb.addWorksheet(candidate)

    if (sheet.columnData && typeof sheet.columnData === 'object') {
      for (const ck of Object.keys(sheet.columnData)) {
        const colIdx = Number(ck)
        const w = Number(sheet.columnData[ck]?.w)
        if (Number.isFinite(colIdx) && colIdx >= 0 && Number.isFinite(w) && w > 0) {
          ws.getColumn(colIdx + 1).width = Math.max(8, Math.round(w / 7.5))
        }
      }
    }

    const cellData = sheet.cellData || {}
    for (const rk of Object.keys(cellData)) {
      const r = Number(rk)
      if (!Number.isFinite(r) || r < 0) continue
      const rowObj = cellData[rk]
      if (!rowObj || typeof rowObj !== 'object') continue
      for (const ck of Object.keys(rowObj)) {
        const c = Number(ck)
        if (!Number.isFinite(c) || c < 0) continue
        const cell = rowObj[ck]
        if (!cell || typeof cell !== 'object') continue
        const target = ws.getCell(r + 1, c + 1)
        if (typeof cell.f === 'string' && cell.f.startsWith('=')) {
          target.value = {
            formula: cell.f.slice(1),
            result: cell.v !== undefined ? cell.v : undefined,
          }
        } else if (cell.v !== undefined && cell.v !== null) {
          target.value = cell.v
        } else if (cell.p?.body?.dataStream) {
          target.value = String(cell.p.body.dataStream).replace(/\r/g, '\n').trim()
        }
        if (r === 0) {
          target.font = { bold: true }
        }
      }
    }

    if (Array.isArray(sheet.mergeData)) {
      for (const m of sheet.mergeData) {
        if (
          typeof m?.startRow === 'number' &&
          typeof m?.endRow === 'number' &&
          typeof m?.startColumn === 'number' &&
          typeof m?.endColumn === 'number'
        ) {
          try {
            ws.mergeCells(m.startRow + 1, m.startColumn + 1, m.endRow + 1, m.endColumn + 1)
          } catch {
            // ignore overlapping merges
          }
        }
      }
    }
  }

  if (wb.worksheets.length === 0) {
    wb.addWorksheet('Sheet1')
  }

  const buffer = await wb.xlsx.writeBuffer()
  const blob = new Blob([buffer], {
    type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  })
  const safeName = (filenameBase || 'spreadsheet').replace(/[\\/:*?"<>|]/g, '_')
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = safeName.endsWith('.xlsx') ? safeName : `${safeName}.xlsx`
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

/**
 * 复用 exceljs 将用户上传的 .xlsx 文件解析为 Univer IWorkbookData 快照。
 */
export async function importXlsxFileToWorkbook(file: File): Promise<Record<string, any>> {
  const ExcelJS = (await import('exceljs')).default
  const wb = new ExcelJS.Workbook()
  const ab = await file.arrayBuffer()
  await wb.xlsx.load(ab)

  const sheetOrder: string[] = []
  const sheets: Record<string, any> = {}

  wb.worksheets.forEach((ws, idx) => {
    const sid = `sheet-${String(idx + 1).padStart(2, '0')}`
    sheetOrder.push(sid)
    const cellData: Record<string, Record<string, any>> = {}
    const columnData: Record<string, { w: number }> = {}
    let maxRow = 30
    let maxCol = 12

    ws.columns?.forEach((col, cIdx) => {
      if (col && typeof col.width === 'number' && col.width > 0) {
        columnData[String(cIdx)] = { w: Math.min(420, Math.max(68, Math.round(col.width * 8))) }
      }
    })

    ws.eachRow({ includeEmpty: false }, (row, rowNumber) => {
      const r = rowNumber - 1
      if (r >= maxRow) maxRow = r + 10
      const rowMap: Record<string, any> = {}
      row.eachCell({ includeEmpty: false }, (cell, colNumber) => {
        const c = colNumber - 1
        if (c >= maxCol) maxCol = c + 4
        const val = cell.value as any
        if (val === null || val === undefined) return
        if (typeof val === 'object' && 'formula' in val && val.formula) {
          rowMap[String(c)] = {
            f: `=${val.formula}`,
            ...(val.result !== undefined && typeof val.result !== 'object' ? { v: val.result } : {}),
          }
        } else if (typeof val === 'object' && 'richText' in val && Array.isArray(val.richText)) {
          rowMap[String(c)] = { v: val.richText.map((rt: any) => rt.text || '').join('') }
        } else if (typeof val === 'object' && 'text' in val) {
          rowMap[String(c)] = { v: String(val.text) }
        } else if (val instanceof Date) {
          rowMap[String(c)] = { v: val.toISOString().slice(0, 10) }
        } else if (typeof val === 'number') {
          rowMap[String(c)] = { v: val, t: 2 }
        } else {
          rowMap[String(c)] = { v: String(val) }
        }
      })
      if (Object.keys(rowMap).length > 0) {
        cellData[String(r)] = rowMap
      }
    })

    const mergeData: Array<{ startRow: number; endRow: number; startColumn: number; endColumn: number }> = []
    const merges: string[] = (ws as any).model?.merges || []
    for (const rangeStr of merges) {
      const m = /^([A-Z]+)(\d+):([A-Z]+)(\d+)$/i.exec(String(rangeStr))
      if (!m) continue
      const colToIdx = (letters: string) => {
        let acc = 0
        for (const ch of letters.toUpperCase()) {
          acc = acc * 26 + (ch.charCodeAt(0) - 64)
        }
        return acc - 1
      }
      mergeData.push({
        startRow: Number(m[2]) - 1,
        endRow: Number(m[4]) - 1,
        startColumn: colToIdx(m[1]),
        endColumn: colToIdx(m[3]),
      })
    }

    sheets[sid] = {
      id: sid,
      name: ws.name || `Sheet${idx + 1}`,
      rowCount: Math.max(40, maxRow),
      columnCount: Math.max(14, maxCol),
      defaultColumnWidth: 120,
      defaultRowHeight: 28,
      cellData,
      columnData,
      mergeData,
    }
  })

  if (sheetOrder.length === 0) {
    return buildDefaultBlankWorkbook(file.name.replace(/\.xlsx$/i, ''))
  }

  return {
    id: `wb-imp-${Date.now()}`,
    name: file.name.replace(/\.xlsx$/i, ''),
    appVersion: '0.5.0',
    locale: 'zhCN',
    styles: {},
    sheetOrder,
    sheets,
  }
}
