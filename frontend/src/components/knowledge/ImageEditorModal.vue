<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import {
  Check,
  Crop,
  RotateCcw,
  RotateCw,
  SlidersHorizontal,
  Sparkles,
  Sun,
} from 'lucide-vue-next'

export interface ImageEditResult {
  src: string
  widthPercent: number
  caption: string
}

const props = defineProps<{
  visible: boolean
  imageSrc: string
  initialWidthPercent?: number
  initialCaption?: string
  isDark?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'apply', result: ImageEditResult): void
}>()

const canvasRef = ref<HTMLCanvasElement | null>(null)
const loadedImg = ref<HTMLImageElement | null>(null)

const rotation = ref(0) // 0 | 90 | 180 | 270
const aspectRatio = ref<'free' | '16:9' | '4:3' | '1:1'>('free')
const cropMarginX = ref(0) // 0..35 (%)
const cropMarginY = ref(0) // 0..35 (%)
const widthPercent = ref(props.initialWidthPercent || 85)
const brightness = ref(100) // 50..160
const contrast = ref(100) // 50..160
const caption = ref(props.initialCaption || '')

const outputDimLabel = computed(() => {
  const img = loadedImg.value
  if (!img) return '—'
  const swapped = rotation.value % 180 !== 0
  const baseW = swapped ? img.naturalHeight : img.naturalWidth
  const baseH = swapped ? img.naturalWidth : img.naturalHeight
  const rect = computeCropRect(baseW, baseH)
  return `${Math.round(rect.w)} × ${Math.round(rect.h)} px`
})

function computeCropRect(baseW: number, baseH: number) {
  let x = (baseW * cropMarginX.value) / 100
  let y = (baseH * cropMarginY.value) / 100
  let w = Math.max(40, baseW - x * 2)
  let h = Math.max(40, baseH - y * 2)

  if (aspectRatio.value !== 'free') {
    const targetRatio =
      aspectRatio.value === '16:9'
        ? 16 / 9
        : aspectRatio.value === '4:3'
          ? 4 / 3
          : 1
    if (w / h > targetRatio) {
      const nextW = h * targetRatio
      x += (w - nextW) / 2
      w = nextW
    } else {
      const nextH = w / targetRatio
      y += (h - nextH) / 2
      h = nextH
    }
  }
  return { x, y, w, h }
}

function renderCanvas(targetCanvas?: HTMLCanvasElement | null, maxDim = 760): HTMLCanvasElement | null {
  const img = loadedImg.value
  if (!img) return null
  const swapped = rotation.value % 180 !== 0
  const rotW = swapped ? img.naturalHeight : img.naturalWidth
  const rotH = swapped ? img.naturalWidth : img.naturalHeight

  // 1. 先在离屏画布旋转并应用亮度/对比度
  const temp = document.createElement('canvas')
  temp.width = rotW
  temp.height = rotH
  const tctx = temp.getContext('2d')
  if (!tctx) return null
  tctx.filter = `brightness(${brightness.value}%) contrast(${contrast.value}%)`
  tctx.translate(rotW / 2, rotH / 2)
  tctx.rotate((rotation.value * Math.PI) / 180)
  tctx.drawImage(img, -img.naturalWidth / 2, -img.naturalHeight / 2)

  // 2. 按裁剪框裁出目标图
  const rect = computeCropRect(rotW, rotH)
  const scale = maxDim > 0 && Math.max(rect.w, rect.h) > maxDim ? maxDim / Math.max(rect.w, rect.h) : 1
  const outW = Math.max(1, Math.round(rect.w * scale))
  const outH = Math.max(1, Math.round(rect.h * scale))

  const outCanvas = targetCanvas || document.createElement('canvas')
  outCanvas.width = outW
  outCanvas.height = outH
  const octx = outCanvas.getContext('2d')
  if (!octx) return null
  octx.clearRect(0, 0, outW, outH)
  octx.drawImage(temp, rect.x, rect.y, rect.w, rect.h, 0, 0, outW, outH)
  return outCanvas
}

function redrawPreview() {
  renderCanvas(canvasRef.value, 640)
}

function loadSourceImage(src: string) {
  if (!src) return
  const img = new Image()
  img.crossOrigin = 'anonymous'
  img.onload = () => {
    loadedImg.value = img
    void nextTick(() => redrawPreview())
  }
  img.src = src
}

function resetParams() {
  rotation.value = 0
  aspectRatio.value = 'free'
  cropMarginX.value = 0
  cropMarginY.value = 0
  widthPercent.value = props.initialWidthPercent || 85
  brightness.value = 100
  contrast.value = 100
  caption.value = props.initialCaption || ''
}

function rotateBy(delta: number) {
  rotation.value = (rotation.value + delta + 360) % 360
}

function handleApply() {
  const outCanvas = renderCanvas(null, 1280)
  const finalSrc = outCanvas ? outCanvas.toDataURL('image/jpeg', 0.9) : props.imageSrc
  emit('apply', {
    src: finalSrc,
    widthPercent: widthPercent.value,
    caption: caption.value.trim(),
  })
  emit('update:visible', false)
}

watch(
  () => props.visible,
  (open) => {
    if (open) {
      resetParams()
      loadSourceImage(props.imageSrc)
    }
  },
)

watch([rotation, aspectRatio, cropMarginX, cropMarginY, brightness, contrast], () => {
  redrawPreview()
})
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="820px"
    top="6vh"
    destroy-on-close
    title="图片编辑器"
    @update:model-value="emit('update:visible', $event)"
  >
    <div class="img-editor-grid" :class="{ 'is-dark': isDark }">
      <!-- 左侧实时画布预览 -->
      <div class="img-preview-stage">
        <div class="canvas-frame">
          <canvas ref="canvasRef" class="preview-canvas" />
        </div>
        <div class="preview-meta-bar">
          <span>输出尺寸：{{ outputDimLabel }}</span>
          <span>·</span>
          <span>正文展示宽度：{{ widthPercent }}%</span>
        </div>
      </div>

      <!-- 右侧参数工具面板 -->
      <div class="img-controls-panel">
        <div class="ctrl-section">
          <div class="ctrl-label">
            <Crop :size="13" />
            <span>裁剪比例</span>
          </div>
          <div class="ratio-pills">
            <button
              v-for="r in (['free', '16:9', '4:3', '1:1'] as const)"
              :key="r"
              type="button"
              class="ratio-pill"
              :class="{ 'is-active': aspectRatio === r }"
              @click="aspectRatio = r"
            >
              {{ r === 'free' ? '自由' : r }}
            </button>
          </div>
          <div class="slider-row">
            <span>左右裁切</span>
            <el-slider v-model="cropMarginX" :min="0" :max="35" size="small" />
          </div>
          <div class="slider-row">
            <span>上下裁切</span>
            <el-slider v-model="cropMarginY" :min="0" :max="35" size="small" />
          </div>
        </div>

        <div class="ctrl-section">
          <div class="ctrl-label">
            <RotateCw :size="13" />
            <span>旋转与尺寸缩放</span>
          </div>
          <div class="rotate-btns">
            <button type="button" class="tool-act-btn" @click="rotateBy(-90)">
              <RotateCcw :size="13" />
              <span>向左 90°</span>
            </button>
            <button type="button" class="tool-act-btn" @click="rotateBy(90)">
              <RotateCw :size="13" />
              <span>向右 90°</span>
            </button>
          </div>
          <div class="slider-row">
            <span>展示宽度 ({{ widthPercent }}%)</span>
            <el-slider v-model="widthPercent" :min="20" :max="100" size="small" />
          </div>
        </div>

        <div class="ctrl-section">
          <div class="ctrl-label">
            <Sun :size="13" />
            <span>亮度与对比度微调</span>
          </div>
          <div class="slider-row">
            <span>亮度 ({{ brightness }}%)</span>
            <el-slider v-model="brightness" :min="50" :max="160" size="small" />
          </div>
          <div class="slider-row">
            <span>对比度 ({{ contrast }}%)</span>
            <el-slider v-model="contrast" :min="50" :max="160" size="small" />
          </div>
        </div>

        <div class="ctrl-section">
          <div class="ctrl-label">
            <SlidersHorizontal :size="13" />
            <span>图片说明文字（Caption）</span>
          </div>
          <el-input
            v-model="caption"
            size="small"
            placeholder="例如：图 1-1 现代 AI Agent 核心架构示意图"
            clearable
          />
        </div>
      </div>
    </div>

    <template #footer>
      <div class="img-editor-footer">
        <button type="button" class="tool-act-btn" @click="resetParams">
          <Sparkles :size="13" />
          <span>恢复默认</span>
        </button>
        <div class="footer-right-btns">
          <el-button @click="emit('update:visible', false)">取消</el-button>
          <el-button type="primary" @click="handleApply">
            <Check :size="14" style="margin-right: 4px" />
            应用到文档
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.img-editor-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) 280px;
  gap: 18px;
  align-items: start;
}

.img-preview-stage {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.canvas-frame {
  min-height: 340px;
  max-height: 440px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: repeating-conic-gradient(rgba(148, 163, 184, 0.1) 0% 25%, transparent 0% 50%)
    50% / 16px 16px;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 14px;
  overflow: hidden;
}

.preview-canvas {
  max-width: 100%;
  max-height: 400px;
  border-radius: 8px;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.16);
}

.preview-meta-bar {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 12px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
}

.img-controls-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ctrl-section {
  padding: 12px;
  border-radius: 12px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ctrl-label {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 700;
  color: var(--color-text);
}

.ratio-pills {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 6px;
}

.ratio-pill {
  height: 28px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.ratio-pill.is-active {
  background: #4f6ef7;
  border-color: #4f6ef7;
  color: #ffffff;
}

.rotate-btns {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.tool-act-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 30px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.tool-act-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.slider-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.img-editor-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.footer-right-btns {
  display: flex;
  gap: 8px;
}

@media (max-width: 760px) {
  .img-editor-grid {
    grid-template-columns: 1fr;
  }
}
</style>
