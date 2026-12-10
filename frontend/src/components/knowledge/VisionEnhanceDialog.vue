<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { AlertCircle, Calculator, Coins, Loader2, Sparkles } from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  fetchVisionEnhanceEstimate,
  triggerFileVisionEnhance,
  type VisionEnhanceEstimateResponse,
} from '@/services/knowledge'
import type { AsyncTaskItem } from '@/services/tasks'

const props = defineProps<{
  visible: boolean
  kbId: string
  fileId: string | null
  filename: string
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'started', task: AsyncTaskItem): void
}>()

const router = useRouter()

const loadingEstimate = ref(false)
const submitting = ref(false)
const estimate = ref<VisionEnhanceEstimateResponse | null>(null)
const estimateError = ref<string | null>(null)

const rangeMode = ref<'all_complex' | 'custom'>('all_complex')
const onlyComplexInRange = ref(true)
const pageStart = ref<number>(1)
const pageEnd = ref<number>(10)
const selectedProviderId = ref<string>('')
const customInstruction = ref('')

let reestimateTimer: number | null = null

const formattedInputTokens = computed(() =>
  (estimate.value?.estimatedInputTokens ?? 0).toLocaleString('zh-CN'),
)
const formattedOutputTokens = computed(() =>
  (estimate.value?.estimatedOutputTokens ?? 0).toLocaleString('zh-CN'),
)
const formattedTotalTokens = computed(() =>
  (estimate.value?.estimatedTotalTokens ?? 0).toLocaleString('zh-CN'),
)

const canSubmit = computed(() => {
  if (loadingEstimate.value || submitting.value) return false
  if (!estimate.value || !estimate.value.hasVisionProvider) return false
  return estimate.value.targetPageCount > 0
})

async function loadEstimate(initRange = false) {
  if (!props.kbId || !props.fileId) return
  loadingEstimate.value = true
  estimateError.value = null
  try {
    const params: {
      pageStart?: number
      pageEnd?: number
      onlyComplex?: boolean
      providerId?: string
    } = {
      onlyComplex: rangeMode.value === 'all_complex' ? true : onlyComplexInRange.value,
    }
    if (rangeMode.value === 'custom') {
      params.pageStart = Math.max(1, pageStart.value || 1)
      params.pageEnd = Math.max(params.pageStart, pageEnd.value || params.pageStart)
    }
    if (selectedProviderId.value) {
      params.providerId = selectedProviderId.value
    }
    const res = await fetchVisionEnhanceEstimate(props.kbId, props.fileId, params)
    estimate.value = res
    if (initRange) {
      pageStart.value = 1
      pageEnd.value = Math.min(10, Math.max(1, res.totalPages))
      if (res.selectedProviderId) {
        selectedProviderId.value = res.selectedProviderId
      }
    }
  } catch (error) {
    estimateError.value = extractApiError(error, '估算 Vision 解析成本失败')
  } finally {
    loadingEstimate.value = false
  }
}

function scheduleReestimate() {
  if (!props.visible) return
  if (reestimateTimer !== null) window.clearTimeout(reestimateTimer)
  reestimateTimer = window.setTimeout(() => {
    void loadEstimate(false)
  }, 240)
}

watch(
  () => [props.visible, props.fileId],
  ([open]) => {
    if (open && props.fileId) {
      rangeMode.value = 'all_complex'
      onlyComplexInRange.value = true
      selectedProviderId.value = ''
      customInstruction.value = ''
      void loadEstimate(true)
    } else if (reestimateTimer !== null) {
      window.clearTimeout(reestimateTimer)
      reestimateTimer = null
    }
  },
)

watch([rangeMode, onlyComplexInRange, pageStart, pageEnd, selectedProviderId], () => {
  if (props.visible && estimate.value) {
    scheduleReestimate()
  }
})

async function handleConfirmStart() {
  if (!props.fileId || !canSubmit.value) return
  submitting.value = true
  try {
    const task = await triggerFileVisionEnhance(props.kbId, props.fileId, {
      onlyComplex: rangeMode.value === 'all_complex' ? true : onlyComplexInRange.value,
      pageStart: rangeMode.value === 'custom' ? pageStart.value : undefined,
      pageEnd: rangeMode.value === 'custom' ? pageEnd.value : undefined,
      providerId: selectedProviderId.value ? String(selectedProviderId.value) : undefined,
      customInstruction: customInstruction.value.trim() || undefined,
    })
    ElMessage.success(
      `已启动 Vision 精细解析（${estimate.value?.targetPageCount ?? 0} 页），可在上方进度条实时追踪`,
    )
    emit('started', task)
    emit('update:visible', false)
  } catch (error) {
    ElMessage.error(extractApiError(error, '启动 Vision 精细解析失败'))
  } finally {
    submitting.value = false
  }
}

function goConfigureVisionProvider() {
  emit('update:visible', false)
  void router.push('/settings/providers')
}

onBeforeUnmount(() => {
  if (reestimateTimer !== null) {
    window.clearTimeout(reestimateTimer)
    reestimateTimer = null
  }
})
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="620px"
    align-center
    destroy-on-close
    title="Vision 公式与复杂页精细解析（费用预估确认）"
    @update:model-value="emit('update:visible', $event)"
  >
    <div class="ve-shell" :class="{ 'is-dark': isDark }" v-loading="loadingEstimate">
      <div class="ve-doc-summary">
        <div class="ve-doc-name">{{ filename }}</div>
        <div v-if="estimate" class="ve-doc-chips">
          <span class="ve-chip">共 {{ estimate.totalPages }} 页</span>
          <span v-if="estimate.formulaPageCount > 0" class="ve-chip is-formula">
            数学公式密集页 {{ estimate.formulaPageCount }} 页
          </span>
          <span v-if="estimate.scannedPageCount > 0" class="ve-chip is-scan">
            扫描/纯图页 {{ estimate.scannedPageCount }} 页
          </span>
          <span v-if="estimate.visionEnhanced" class="ve-chip is-done">已执行过 Vision 增强</span>
        </div>
      </div>

      <div v-if="estimateError" class="ve-warn-box">
        <AlertCircle :size="16" />
        <span>{{ estimateError }}</span>
      </div>

      <template v-else-if="estimate">
        <!-- 未配置 Vision 模型友好引导 -->
        <div v-if="!estimate.hasVisionProvider" class="ve-warn-box">
          <AlertCircle :size="16" />
          <div class="ve-warn-body">
            <span>尚未配置可用的 VISION 多模态模型，无法发起公式识图增强。</span>
            <el-button link type="primary" size="small" @click="goConfigureVisionProvider">
              前往 AI 模型配置 →
            </el-button>
          </div>
        </div>

        <!-- 模型选择与页码范围 -->
        <div class="ve-form-section">
          <div class="ve-field">
            <label>选用 Vision 多模态模型</label>
            <el-select
              v-model="selectedProviderId"
              placeholder="请先配置 VISION 类型模型"
              :disabled="!estimate.hasVisionProvider"
              style="width: 100%"
            >
              <el-option
                v-for="p in estimate.availableProviders"
                :key="p.id"
                :label="`${p.name}（${p.modelName}）`"
                :value="p.id"
              />
            </el-select>
          </div>

          <div class="ve-field">
            <label>解析范围（建议大书先用前 10 页试跑看效果）</label>
            <div class="ve-mode-row">
              <button
                type="button"
                class="ve-mode-btn"
                :class="{ 'is-active': rangeMode === 'all_complex' }"
                @click="rangeMode = 'all_complex'"
              >
                仅处理全部复杂页（{{ estimate.complexPageCount }} 页，推荐）
              </button>
              <button
                type="button"
                class="ve-mode-btn"
                :class="{ 'is-active': rangeMode === 'custom' }"
                @click="rangeMode = 'custom'"
              >
                自定义页码范围试跑
              </button>
            </div>

            <div v-if="rangeMode === 'custom'" class="ve-range-inputs">
              <span>第</span>
              <el-input-number
                v-model="pageStart"
                :min="1"
                :max="estimate.totalPages"
                size="small"
                controls-position="right"
              />
              <span>至</span>
              <el-input-number
                v-model="pageEnd"
                :min="pageStart"
                :max="estimate.totalPages"
                size="small"
                controls-position="right"
              />
              <span>页</span>
              <el-checkbox v-model="onlyComplexInRange" style="margin-left: 8px">
                仅处理该范围内复杂页
              </el-checkbox>
            </div>
          </div>
        </div>

        <!-- 预估 Token 与金额提醒卡片 -->
        <div class="ve-cost-card">
          <div class="ve-cost-head">
            <span class="ve-cost-title">
              <Calculator :size="15" />
              <span>本次处理粗略消耗预估</span>
            </span>
            <span class="ve-cost-pages">
              拟解析 <strong>{{ estimate.targetPageCount }}</strong> 页 · 预计耗时 ~{{
                estimate.estimatedSeconds
              }}
              秒
            </span>
          </div>

          <div class="ve-metrics-grid">
            <div class="ve-metric">
              <span class="vm-lbl">预估输入 Token</span>
              <strong class="vm-val">{{ formattedInputTokens }}</strong>
            </div>
            <div class="ve-metric">
              <span class="vm-lbl">预估输出 Token</span>
              <strong class="vm-val">{{ formattedOutputTokens }}</strong>
            </div>
            <div class="ve-metric">
              <span class="vm-lbl">预估总 Token</span>
              <strong class="vm-val">{{ formattedTotalTokens }}</strong>
            </div>
            <div class="ve-metric is-price">
              <span class="vm-lbl">
                <Coins :size="12" />
                预估参考金额
              </span>
              <strong v-if="estimate.priceMatched && estimate.estimatedCostCny !== null" class="vm-val is-cny">
                ≈ ¥{{ estimate.estimatedCostCny.toFixed(3) }}
              </strong>
              <strong v-else class="vm-val is-unknown">未收录单价</strong>
              <small v-if="estimate.priceMatched && estimate.estimatedCostUsd !== null">
                约 ${{ estimate.estimatedCostUsd.toFixed(4) }}
              </small>
            </div>
          </div>

          <div class="ve-pricing-note">{{ estimate.pricingNote }}</div>
        </div>
      </template>
    </div>

    <template #footer>
      <div class="ve-footer">
        <span class="ve-foot-hint">仅覆盖选中页码的未人工编辑正文并刷新向量检索，已手动修订内容受保护。</span>
        <div class="ve-foot-btns">
          <el-button @click="emit('update:visible', false)">暂不增强</el-button>
          <el-button
            type="primary"
            :disabled="!canSubmit"
            :loading="submitting"
            @click="handleConfirmStart"
          >
            <Loader2 v-if="submitting" :size="14" class="ve-spin" style="margin-right: 4px" />
            <Sparkles v-else :size="14" style="margin-right: 4px" />
            <span>确认启动 Vision 精细解析</span>
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.ve-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ve-doc-summary {
  padding: 12px 14px;
  border-radius: 12px;
  background: #f8fafc;
  border: 1px solid rgba(148, 163, 184, 0.24);
}

.ve-shell.is-dark .ve-doc-summary {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.18);
}

.ve-doc-name {
  font-size: 14px;
  font-weight: 700;
  margin-bottom: 6px;
  word-break: break-all;
}

.ve-doc-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.ve-chip {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  background: rgba(148, 163, 184, 0.14);
  color: #475569;
}

.ve-shell.is-dark .ve-chip {
  color: #cbd5e1;
}

.ve-chip.is-formula {
  background: rgba(79, 110, 247, 0.13);
  color: #4f6ef7;
}

.ve-chip.is-scan {
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.ve-chip.is-done {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}

.ve-warn-box {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.34);
  color: #b45309;
  font-size: 12.5px;
}

.ve-shell.is-dark .ve-warn-box {
  color: #fbbf24;
}

.ve-warn-body {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex: 1;
  gap: 8px;
  flex-wrap: wrap;
}

.ve-form-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ve-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ve-field label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.ve-mode-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.ve-mode-btn {
  flex: 1;
  min-width: 180px;
  height: 34px;
  padding: 0 12px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.15s ease;
}

.ve-mode-btn.is-active {
  border-color: #4f6ef7;
  background: rgba(79, 110, 247, 0.1);
  color: #4f6ef7;
}

.ve-range-inputs {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12.5px;
  margin-top: 2px;
}

.ve-cost-card {
  padding: 14px;
  border-radius: 14px;
  border: 1px solid rgba(99, 102, 241, 0.28);
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.06) 0%, rgba(124, 77, 255, 0.05) 100%);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ve-shell.is-dark .ve-cost-card {
  background: linear-gradient(135deg, rgba(59, 130, 246, 0.12) 0%, rgba(124, 58, 237, 0.12) 100%);
  border-color: rgba(129, 140, 248, 0.34);
}

.ve-cost-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.ve-cost-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: #4f6ef7;
}

.ve-shell.is-dark .ve-cost-title {
  color: #a5b4fc;
}

.ve-cost-pages {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.ve-metrics-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}

.ve-metric {
  padding: 9px 10px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid rgba(148, 163, 184, 0.2);
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.ve-shell.is-dark .ve-metric {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.18);
}

.vm-lbl {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11px;
  color: #64748b;
}

.vm-val {
  font-size: 15px;
  font-weight: 700;
  font-family: var(--font-mono, monospace);
}

.vm-val.is-cny {
  color: #4f6ef7;
}

.vm-val.is-unknown {
  font-size: 12.5px;
  color: #d97706;
}

.ve-metric small {
  font-size: 10.5px;
  color: #64748b;
}

.ve-pricing-note {
  font-size: 11.5px;
  color: #64748b;
  line-height: 1.5;
}

.ve-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.ve-foot-hint {
  font-size: 11.5px;
  color: #64748b;
}

.ve-foot-btns {
  display: flex;
  gap: 8px;
}

.ve-spin {
  animation: veSpin 0.9s linear infinite;
}

@keyframes veSpin {
  to {
    transform: rotate(360deg);
  }
}
</style>
