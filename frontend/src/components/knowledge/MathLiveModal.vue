<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import katex from 'katex'
import { Check, Sigma, Sparkles, X } from 'lucide-vue-next'

const props = defineProps<{
  visible: boolean
  initialLatex: string
  initialMode: 'block' | 'inline'
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'confirm', payload: { latex: string; mode: 'block' | 'inline' }): void
}>()

const latexValue = ref('')
const displayMode = ref<'block' | 'inline'>('block')
const mathFieldRef = ref<any>(null)
const mathliveReady = ref(false)

const PRESETS = [
  { label: '定积分', latex: '\\int_{a}^{b} f(x)\\,dx = F(b) - F(a)' },
  { label: '极限定义', latex: '\\lim_{x \\to 0} \\frac{\\sin x}{x} = 1' },
  { label: '求和梯度', latex: '\\nabla_{\\theta} J(\\theta) = \\frac{1}{m} \\sum_{i=1}^{m} (h_{\\theta}(x^{(i)}) - y^{(i)}) x^{(i)}' },
  { label: '香农定理', latex: 'C = B \\log_2\\left(1 + \\frac{S}{N}\\right)' },
  { label: '正态分布', latex: 'f(x) = \\frac{1}{\\sigma\\sqrt{2\\pi}} e^{-\\frac{(x-\\mu)^2}{2\\sigma^2}}' },
  { label: '矩阵', latex: 'A = \\begin{pmatrix} a_{11} & a_{12} \\\\ a_{21} & a_{22} \\end{pmatrix}' },
  { label: '贝叶斯公式', latex: 'P(A|B) = \\frac{P(B|A)P(A)}{P(B)}' },
  { label: '时间复杂度', latex: 'T(n) = O(n \\log n)' },
]

const renderedPreviewHtml = computed(() => {
  const expr = latexValue.value.trim()
  if (!expr) {
    return '<span class="ml-empty-preview">在上方 MathLive 公式框或下方 LaTeX 源码中输入公式</span>'
  }
  try {
    return katex.renderToString(expr, {
      displayMode: displayMode.value === 'block',
      throwOnError: false,
      strict: 'ignore',
      trust: false,
    })
  } catch {
    return `<code>${expr}</code>`
  }
})

async function ensureMathliveLoaded() {
  if (!mathliveReady.value) {
    try {
      await import('mathlive')
      mathliveReady.value = true
    } catch {
      // fallback to raw LaTeX textarea + KaTeX preview
    }
  }
  await nextTick()
  if (mathFieldRef.value) {
    mathFieldRef.value.value = latexValue.value
    try {
      mathFieldRef.value.focus()
    } catch {
      // ignore focus error
    }
  }
}

watch(
  () => props.visible,
  (open) => {
    if (open) {
      latexValue.value = props.initialLatex || ''
      displayMode.value = props.initialMode || 'block'
      void ensureMathliveLoaded()
    }
  },
  { immediate: true },
)

function handleMathFieldInput(event: Event) {
  const target = event.target as any
  if (target && typeof target.value === 'string') {
    latexValue.value = target.value
  }
}

function handleLatexTextareaInput() {
  if (mathFieldRef.value && mathFieldRef.value.value !== latexValue.value) {
    mathFieldRef.value.value = latexValue.value
  }
}

function applyPreset(latex: string) {
  latexValue.value = latex
  if (mathFieldRef.value) {
    mathFieldRef.value.value = latex
  }
}

function handleConfirm() {
  if (!latexValue.value.trim()) {
    emit('close')
    return
  }
  emit('confirm', {
    latex: latexValue.value.trim(),
    mode: displayMode.value,
  })
}
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="720px"
    align-center
    destroy-on-close
    :show-close="false"
    class="smlos-mathlive-dialog"
    @close="emit('close')"
  >
    <div class="ml-shell" :class="{ 'is-dark': isDark }">
      <header class="ml-header">
        <div class="ml-title-group">
          <div class="ml-icon-badge">
            <Sigma :size="16" />
          </div>
          <div>
            <h4>MathLive 可视化公式编辑器</h4>
            <p>支持所见即所得公式输入、LaTeX 双向同步与 KaTeX 高精度排版预览</p>
          </div>
        </div>
        <div class="ml-mode-switch">
          <button
            type="button"
            class="ml-mode-pill"
            :class="{ 'is-active': displayMode === 'block' }"
            @click="displayMode = 'block'"
          >
            块级公式 ($$)
          </button>
          <button
            type="button"
            class="ml-mode-pill"
            :class="{ 'is-active': displayMode === 'inline' }"
            @click="displayMode = 'inline'"
          >
            行内公式 ($)
          </button>
          <button type="button" class="ml-close-btn" @click="emit('close')">
            <X :size="16" />
          </button>
        </div>
      </header>

      <!-- 快捷课程公式模板 -->
      <div class="ml-presets">
        <span class="ml-presets-lbl"><Sparkles :size="12" /> 常用模板：</span>
        <div class="ml-preset-chips">
          <button
            v-for="item in PRESETS"
            :key="item.label"
            type="button"
            class="ml-preset-chip"
            @click="applyPreset(item.latex)"
          >
            {{ item.label }}
          </button>
        </div>
      </div>

      <!-- MathLive 交互式公式输入框 -->
      <div class="ml-section">
        <label class="ml-label">可视化公式输入（MathLive 交互键盘）</label>
        <div class="ml-field-wrap">
          <math-field
            ref="mathFieldRef"
            class="ml-math-field"
            :value="latexValue"
            @input="handleMathFieldInput"
          />
        </div>
      </div>

      <!-- 原始 LaTeX 双向同步 -->
      <div class="ml-section">
        <label class="ml-label">LaTeX 源码（双向实时同步）</label>
        <textarea
          v-model="latexValue"
          class="ml-latex-input"
          rows="2"
          placeholder="例如：\int_0^{+\infty} e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}"
          @input="handleLatexTextareaInput"
        />
      </div>

      <!-- KaTeX 最终渲染预览 -->
      <div class="ml-section">
        <label class="ml-label">KaTeX 文档渲染效果</label>
        <div class="ml-preview-box" v-html="renderedPreviewHtml" />
      </div>

      <footer class="ml-footer">
        <span class="ml-hint">提示：点击公式输入框右侧键盘图标可打开完整符号面板</span>
        <div class="ml-actions">
          <button type="button" class="ml-btn" @click="emit('close')">取消</button>
          <button type="button" class="ml-btn is-primary" @click="handleConfirm">
            <Check :size="14" />
            <span>插入 / 更新公式</span>
          </button>
        </div>
      </footer>
    </div>
  </el-dialog>
</template>

<style scoped>
.ml-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
  color: #1e293b;
}

.ml-shell.is-dark {
  color: #e2e8f0;
}

.ml-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.2);
}

.ml-title-group {
  display: flex;
  align-items: center;
  gap: 10px;
}

.ml-icon-badge {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  color: #fff;
  flex-shrink: 0;
}

.ml-title-group h4 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
}

.ml-title-group p {
  margin: 2px 0 0;
  font-size: 12px;
  color: #64748b;
}

.ml-shell.is-dark .ml-title-group p {
  color: #94a3b8;
}

.ml-mode-switch {
  display: flex;
  align-items: center;
  gap: 6px;
}

.ml-mode-pill {
  height: 28px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: #475569;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.ml-shell.is-dark .ml-mode-pill {
  color: #cbd5e1;
}

.ml-mode-pill.is-active {
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  border-color: transparent;
  color: #fff;
}

.ml-close-btn {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: #64748b;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.ml-close-btn:hover {
  background: rgba(148, 163, 184, 0.16);
}

.ml-presets {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  flex-wrap: wrap;
}

.ml-presets-lbl {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 600;
  color: #4f6ef7;
  padding-top: 4px;
}

.ml-preset-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  flex: 1;
}

.ml-preset-chip {
  height: 24px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid rgba(79, 110, 247, 0.24);
  background: rgba(79, 110, 247, 0.06);
  color: #4338ca;
  font-size: 11.5px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.ml-shell.is-dark .ml-preset-chip {
  color: #c7d2fe;
  background: rgba(79, 110, 247, 0.16);
}

.ml-preset-chip:hover {
  background: rgba(79, 110, 247, 0.18);
}

.ml-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ml-label {
  font-size: 12px;
  font-weight: 600;
  color: #475569;
}

.ml-shell.is-dark .ml-label {
  color: #94a3b8;
}

.ml-field-wrap {
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid rgba(79, 110, 247, 0.32);
  background: #ffffff;
}

.ml-shell.is-dark .ml-field-wrap {
  background: #0f172a;
  border-color: rgba(129, 140, 248, 0.35);
}

.ml-math-field {
  width: 100%;
  min-height: 44px;
  font-size: 20px;
  border: none;
  outline: none;
  background: transparent;
  color: inherit;
}

.ml-latex-input {
  width: 100%;
  box-sizing: border-box;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: #f8fafc;
  color: inherit;
  padding: 8px 10px;
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 13px;
  resize: vertical;
  outline: none;
}

.ml-shell.is-dark .ml-latex-input {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.2);
}

.ml-latex-input:focus {
  border-color: #4f6ef7;
}

.ml-preview-box {
  min-height: 62px;
  padding: 12px 16px;
  border-radius: 12px;
  background: rgba(79, 110, 247, 0.05);
  border: 1px dashed rgba(79, 110, 247, 0.28);
  display: flex;
  align-items: center;
  justify-content: center;
  overflow-x: auto;
}

.ml-preview-box :deep(.ml-empty-preview) {
  font-size: 12.5px;
  color: #94a3b8;
}

.ml-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 10px;
  border-top: 1px solid rgba(148, 163, 184, 0.2);
}

.ml-hint {
  font-size: 12px;
  color: #64748b;
}

.ml-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ml-btn {
  height: 34px;
  padding: 0 14px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: transparent;
  color: inherit;
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.ml-btn.is-primary {
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  border-color: transparent;
  color: #fff;
}
</style>
