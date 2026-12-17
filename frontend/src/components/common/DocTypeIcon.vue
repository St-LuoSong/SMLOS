<script setup lang="ts">
import { computed } from 'vue'
import { FileText, Image as ImageIcon } from 'lucide-vue-next'
import docxIcon from '@/assets/doc-icons/docx.png'
import flowchartIcon from '@/assets/doc-icons/flowchart.png'
import mdIcon from '@/assets/doc-icons/md.png'
import mindmapIcon from '@/assets/doc-icons/mindmap.png'
import noteIcon from '@/assets/doc-icons/note.png'
import pdfIcon from '@/assets/doc-icons/pdf.png'
import pptxIcon from '@/assets/doc-icons/pptx.png'
import txtIcon from '@/assets/doc-icons/txt.png'
import xlsxIcon from '@/assets/doc-icons/xlsx.png'

const props = withDefaults(
  defineProps<{
    ext?: string | null
    docFormat?: string | null
    filename?: string | null
    size?: number
  }>(),
  {
    ext: null,
    docFormat: null,
    filename: null,
    size: 18,
  },
)

const resolvedExt = computed(() => {
  if (props.ext && props.ext.trim()) {
    return props.ext.trim().replace(/^\./, '').toLowerCase()
  }
  if (props.filename && props.filename.includes('.')) {
    return props.filename.split('.').pop()?.trim().toLowerCase() || ''
  }
  return ''
})

const iconSrc = computed<string | null>(() => {
  const fmt = (props.docFormat || '').trim().toUpperCase()
  if (fmt === 'SPREADSHEET') return xlsxIcon
  if (fmt === 'MINDMAP') return mindmapIcon
  if (fmt === 'FLOWCHART') return flowchartIcon
  if (fmt === 'SLIDE_DECK') return pptxIcon
  if (fmt === 'RICH_TEXT') return noteIcon

  const ext = resolvedExt.value
  if (ext === 'pdf') return pdfIcon
  if (['doc', 'docx', 'rtf'].includes(ext)) return docxIcon
  if (['ppt', 'pptx'].includes(ext)) return pptxIcon
  if (['xls', 'xlsx', 'csv'].includes(ext)) return xlsxIcon
  if (['md', 'markdown'].includes(ext)) return mdIcon
  if (ext === 'txt') return txtIcon
  return null
})

const isImageFile = computed(() =>
  ['png', 'jpg', 'jpeg', 'webp', 'gif', 'bmp', 'svg'].includes(resolvedExt.value),
)

const altText = computed(() => {
  if (props.docFormat) return props.docFormat
  if (resolvedExt.value) return resolvedExt.value.toUpperCase()
  return 'DOC'
})
</script>

<template>
  <img
    v-if="iconSrc"
    :src="iconSrc"
    :alt="altText"
    class="smlos-doc-type-icon"
    :style="{ width: `${size}px`, height: `${size}px` }"
    draggable="false"
  />
  <ImageIcon
    v-else-if="isImageFile"
    :size="size"
    class="smlos-doc-fallback-icon is-image"
  />
  <FileText
    v-else
    :size="size"
    class="smlos-doc-fallback-icon"
  />
</template>

<style scoped>
.smlos-doc-type-icon {
  display: inline-block;
  object-fit: contain;
  flex-shrink: 0;
  vertical-align: middle;
  user-select: none;
}

.smlos-doc-fallback-icon {
  flex-shrink: 0;
  color: #64748b;
}

.smlos-doc-fallback-icon.is-image {
  color: #8b5cf6;
}
</style>
