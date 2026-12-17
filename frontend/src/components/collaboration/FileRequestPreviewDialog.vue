<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue'
import { Check, Download, FileText, Loader2, X } from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import DocxHtmlPreviewPane from '@/components/knowledge/preview/DocxHtmlPreviewPane.vue'
import PdfPreviewPane from '@/components/knowledge/preview/PdfPreviewPane.vue'
import SpreadsheetPreviewPane from '@/components/knowledge/preview/SpreadsheetPreviewPane.vue'

const PptxPreviewPane = defineAsyncComponent(
  () => import('@/components/knowledge/preview/PptxPreviewPane.vue'),
)
import { extractApiError } from '@/services/http'
import { fetchFileRequestPreviewBlob, type FileChangeRequestItem } from '@/services/workgroup'
import { renderSafeMarkdown } from '@/utils/markdown'

const props = defineProps<{
  visible: boolean
  request: FileChangeRequestItem | null
  isDark: boolean
  submitting?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'approve', req: FileChangeRequestItem, comment: string): void
  (e: 'reject', req: FileChangeRequestItem, comment: string): void
}>()

const loading = ref(false)
const errorText = ref('')
const previewBlob = ref<Blob | null>(null)
const imageObjectUrl = ref('')
const textContent = ref('')
const reviewComment = ref('')

const ext = computed(() => (props.request?.fileExt || '').toLowerCase())
const previewKind = computed<'pdf' | 'docx' | 'pptx' | 'sheet' | 'image' | 'markdown' | 'text' | 'download'>(() => {
  if (ext.value === 'pdf') return 'pdf'
  if (ext.value === 'docx') return 'docx'
  if (ext.value === 'pptx') return 'pptx'
  if (ext.value === 'xlsx' || ext.value === 'csv') return 'sheet'
  if (['png', 'jpg', 'jpeg', 'webp'].includes(ext.value)) return 'image'
  if (ext.value === 'md') return 'markdown'
  if (ext.value === 'txt' || ext.value === 'rtf') return 'text'
  return 'download'
})

const renderedMarkdown = computed(() => (textContent.value ? renderSafeMarkdown(textContent.value) : ''))

function revokeImageUrl() {
  if (imageObjectUrl.value) {
    URL.revokeObjectURL(imageObjectUrl.value)
    imageObjectUrl.value = ''
  }
}

async function loadPreview() {
  revokeImageUrl()
  previewBlob.value = null
  textContent.value = ''
  errorText.value = ''
  reviewComment.value = ''
  if (!props.visible || !props.request) return

  loading.value = true
  try {
    const { blob } = await fetchFileRequestPreviewBlob(props.request.groupId, props.request.id)
    previewBlob.value = blob
    if (previewKind.value === 'image') {
      imageObjectUrl.value = URL.createObjectURL(blob)
    } else if (previewKind.value === 'markdown' || previewKind.value === 'text') {
      textContent.value = await blob.text()
    }
  } catch (err) {
    errorText.value = extractApiError(err, '加载待审原件预览失败')
  } finally {
    loading.value = false
  }
}

function downloadPreviewBlob() {
  if (!previewBlob.value || !props.request) return
  const url = URL.createObjectURL(previewBlob.value)
  const a = document.createElement('a')
  a.href = url
  a.download = props.request.originalFilename
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

watch(
  () => [props.visible, props.request?.id],
  () => {
    if (props.visible) {
      void loadPreview()
    } else {
      revokeImageUrl()
      previewBlob.value = null
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  revokeImageUrl()
})
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="86%"
    top="4vh"
    class="smlos-export-dialog frp-dialog"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <template #header>
      <div v-if="request" class="frp-header">
        <div class="frp-title-row">
          <el-tag :type="request.requestType === 'ADD' ? 'primary' : 'danger'" size="small">
            {{ request.requestType === 'ADD' ? '待审上传原件' : '待审删除原件' }}
          </el-tag>
          <DocTypeIcon :ext="ext" :size="18" />
          <span class="frp-filename">{{ request.originalFilename }}</span>
          <span class="frp-meta">目标库：{{ request.kbName }} · 提交人：{{ request.requesterName }}</span>
        </div>
        <div v-if="request.reason" class="frp-reason">申请说明：{{ request.reason }}</div>
      </div>
    </template>

    <div class="frp-stage" :class="{ 'is-dark': isDark }">
      <div v-if="loading" class="frp-center">
        <Loader2 :size="24" class="frp-spin" />
        <span>正在安全拉取待审原件预览...</span>
      </div>
      <div v-else-if="errorText" class="frp-center is-error">
        <FileText :size="28" />
        <p>{{ errorText }}</p>
      </div>
      <template v-else-if="previewBlob && request">
        <PdfPreviewPane
          v-if="previewKind === 'pdf'"
          :blob="previewBlob"
          :filename="request.originalFilename"
          :annotations="[]"
          :is-dark="isDark"
        />
        <DocxHtmlPreviewPane
          v-else-if="previewKind === 'docx'"
          :blob="previewBlob"
          :filename="request.originalFilename"
          :is-dark="isDark"
        />
        <PptxPreviewPane
          v-else-if="previewKind === 'pptx'"
          :blob="previewBlob"
          render-source="pptx"
          :filename="request.originalFilename"
          :is-dark="isDark"
        />
        <SpreadsheetPreviewPane
          v-else-if="previewKind === 'sheet'"
          :blob="previewBlob"
          :file-ext="ext"
          :filename="request.originalFilename"
          :is-dark="isDark"
        />
        <div v-else-if="previewKind === 'image'" class="frp-image-wrap">
          <img :src="imageObjectUrl" :alt="request.originalFilename" class="frp-image" />
        </div>
        <div v-else-if="previewKind === 'markdown'" class="frp-doc-wrap markdown-prose" v-html="renderedMarkdown" />
        <pre v-else-if="previewKind === 'text'" class="frp-text-pre">{{ textContent }}</pre>
        <div v-else class="frp-center">
          <FileText :size="30" />
          <p>该格式（.{{ ext.toUpperCase() }}）在暂存审核阶段暂不支持直出预览，请下载至本地核验后审批。</p>
          <el-button type="primary" plain @click="downloadPreviewBlob">
            <Download :size="14" style="margin-right: 4px" />
            下载待审文件核验
          </el-button>
        </div>
      </template>
    </div>

    <template #footer>
      <div class="frp-footer">
        <el-input
          v-if="request?.canApprove"
          v-model="reviewComment"
          size="small"
          maxlength="300"
          placeholder="可选：填写审批意见或驳回原因..."
          class="frp-comment-input"
        />
        <div class="frp-footer-btns">
          <el-button v-if="previewBlob" size="small" @click="downloadPreviewBlob">
            <Download :size="13" style="margin-right: 4px" />
            下载核验
          </el-button>
          <el-button size="small" @click="emit('update:visible', false)">关闭</el-button>
          <template v-if="request?.canApprove">
            <el-button
              size="small"
              type="danger"
              plain
              :loading="submitting"
              @click="emit('reject', request, reviewComment)"
            >
              <X :size="13" style="margin-right: 3px" />
              驳回
            </el-button>
            <el-button
              size="small"
              type="success"
              :loading="submitting"
              @click="emit('approve', request, reviewComment)"
            >
              <Check :size="13" style="margin-right: 3px" />
              {{ request.requestType === 'ADD' ? '通过并正式入库' : '通过并执行删除' }}
            </el-button>
          </template>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.frp-header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.frp-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.frp-filename {
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text);
}

.frp-meta {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.frp-reason {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.frp-stage {
  height: 66vh;
  min-height: 420px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background: var(--color-app-bg);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.frp-center {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--color-text-secondary);
  padding: 24px;
  text-align: center;
}

.frp-center.is-error {
  color: var(--color-danger);
}

.frp-spin {
  animation: frp-rotate 1s linear infinite;
}

@keyframes frp-rotate {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.frp-image-wrap {
  flex: 1;
  overflow: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
}

.frp-image {
  max-width: 100%;
  max-height: 100%;
  border-radius: 8px;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.14);
}

.frp-doc-wrap {
  flex: 1;
  overflow-y: auto;
  padding: 24px 32px;
  background: var(--color-surface);
}

.frp-text-pre {
  flex: 1;
  overflow: auto;
  margin: 0;
  padding: 20px 24px;
  font-family: var(--font-mono);
  font-size: 13px;
  line-height: 1.65;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--color-text);
  background: var(--color-surface);
}

.frp-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.frp-comment-input {
  flex: 1;
  min-width: 220px;
}

.frp-footer-btns {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
</style>
