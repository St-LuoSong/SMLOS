<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { BookOpen, Clock, FileCheck2, Layers, Sparkles } from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  QUESTION_TYPE_LABELS,
  type GenerationMode,
  type PaperPreviewDetail,
} from '@/services/exams'
import {
  DIFFICULTY_PREF_OPTIONS,
  generateExamFromTemplate,
  type DifficultyPreference,
  type ExamTemplateItem,
} from '@/services/examTemplates'
import { fetchKbOutline, type KbNodeItem, type KnowledgeBaseItem } from '@/services/knowledge'
import type { ProviderItem } from '@/services/providers'

const props = defineProps<{
  visible: boolean
  template: ExamTemplateItem | null
  knowledgeBases: KnowledgeBaseItem[]
  chatProviders: ProviderItem[]
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'generated', detail: PaperPreviewDetail): void
}>()

const generating = ref(false)
const loadingNodes = ref(false)
const kbNodesList = ref<Array<{ id: string; label: string; depth: number; kbName: string }>>([])
const selectedNodeIds = ref<string[]>([])

const form = reactive({
  kbIds: [] as string[],
  title: '',
  difficultyPreference: 'TEMPLATE_DEFAULT' as DifficultyPreference,
  generationMode: 'HYBRID' as GenerationMode,
  bankReuseRatio: 30,
  providerId: '' as string,
  reasoningEffort: '' as string,
  includeSampleStyle: true,
  customInstruction: '',
  durationMinutes: 90,
})

const selectedProviderObj = computed(
  () => props.chatProviders.find((p) => p.id === form.providerId) || null,
)

async function loadNodesForKbs(kbIds: string[]) {
  if (!kbIds.length) {
    kbNodesList.value = []
    selectedNodeIds.value = []
    return
  }
  loadingNodes.value = true
  try {
    const results = await Promise.all(
      kbIds.map(async (id) => {
        const kbName = props.knowledgeBases.find((k) => k.id === id)?.name || ''
        try {
          const res = await fetchKbOutline(id)
          return { kbName, tree: res.tree }
        } catch {
          return { kbName, tree: [] as KbNodeItem[] }
        }
      }),
    )
    const flat: Array<{ id: string; label: string; depth: number; kbName: string }> = []
    const walk = (nodes: KbNodeItem[], depth: number, kbName: string) => {
      for (const n of nodes) {
        flat.push({ id: n.id, label: n.title, depth, kbName })
        if (n.children?.length) walk(n.children, depth + 1, kbName)
      }
    }
    for (const r of results) {
      walk(r.tree, 0, r.kbName)
    }
    kbNodesList.value = flat
    const valid = new Set(flat.map((n) => n.id))
    selectedNodeIds.value = selectedNodeIds.value.filter((id) => valid.has(id))
  } finally {
    loadingNodes.value = false
  }
}

function toggleNode(id: string) {
  if (selectedNodeIds.value.includes(id)) {
    selectedNodeIds.value = selectedNodeIds.value.filter((x) => x !== id)
  } else {
    selectedNodeIds.value.push(id)
  }
}

watch(
  () => [props.visible, props.template?.id],
  () => {
    if (props.visible && props.template) {
      form.durationMinutes = props.template.durationMinutes || 90
      form.title = ''
      form.difficultyPreference = 'TEMPLATE_DEFAULT'
      form.generationMode = 'HYBRID'
      form.bankReuseRatio = 30
      form.includeSampleStyle = true
      form.customInstruction = ''
      selectedNodeIds.value = []
      if (form.kbIds.length === 0 && props.knowledgeBases.length > 0) {
        form.kbIds = [props.knowledgeBases[0].id]
      }
      if (!form.providerId && props.chatProviders.length > 0) {
        const def = props.chatProviders.find((p) => p.isDefault) || props.chatProviders[0]
        form.providerId = def.id
      }
      void loadNodesForKbs(form.kbIds)
    }
  },
  { immediate: true },
)

watch(
  () => [...form.kbIds],
  (ids) => {
    if (props.visible) {
      void loadNodesForKbs(ids)
    }
  },
)

async function handleSubmit() {
  if (!props.template) return
  if (form.kbIds.length === 0) {
    ElMessage.warning('请至少选择一个目标课程知识库')
    return
  }
  if (form.generationMode !== 'BANK_ONLY' && props.chatProviders.length === 0) {
    ElMessage.warning('尚未配置可用 AI 模型，请先前往「AI 模型配置中心」添加或切换为仅题库抽题')
    return
  }
  generating.value = true
  try {
    const detail = await generateExamFromTemplate(props.template.id, {
      kbIds: [...form.kbIds],
      title: form.title.trim() || undefined,
      kbNodeIds: selectedNodeIds.value.length > 0 ? selectedNodeIds.value : undefined,
      difficultyPreference: form.difficultyPreference,
      generationMode: form.generationMode,
      bankReuseRatio: form.generationMode === 'HYBRID' ? form.bankReuseRatio : undefined,
      providerId: form.providerId || undefined,
      reasoningEffort: selectedProviderObj.value?.supportsReasoningEffort
        ? form.reasoningEffort || undefined
        : undefined,
      includeSampleStyle: form.includeSampleStyle,
      customInstruction: form.customInstruction.trim() || undefined,
      durationMinutes: form.durationMinutes,
    })
    ElMessage.success(`已严格按模板生成 ${detail.questions.length} 道试题，进入考前审核预览`)
    emit('update:visible', false)
    emit('generated', detail)
  } catch (err) {
    ElMessage.error(extractApiError(err, '按模板联合组卷失败'))
  } finally {
    generating.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="760px"
    top="6vh"
    class="utg-dialog"
    :class="{ 'is-dark': isDark }"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <template #header>
      <div class="utg-head">
        <div class="utg-head-title">
          <Sparkles :size="18" class="utg-ic" />
          <span>使用模板联合智能组卷</span>
        </div>
        <p class="utg-head-sub">严格锁定模板大题顺序、题型配比与单题分值，从多知识库联合命题</p>
      </div>
    </template>

    <div v-if="template" class="utg-body">
      <!-- 模板锁定结构概览 -->
      <section class="utg-tpl-banner">
        <div class="utg-tpl-top">
          <div class="utg-tpl-name">
            <FileCheck2 :size="16" />
            <strong>{{ template.name }}</strong>
          </div>
          <div class="utg-tpl-badges">
            <span class="utg-pill is-indigo">{{ template.examType }}</span>
            <span class="utg-pill">{{ template.totalQuestionCount }} 题 · {{ template.totalScore }} 分</span>
            <span class="utg-pill"><Clock :size="12" /> {{ template.durationMinutes }}m</span>
          </div>
        </div>
        <div class="utg-sec-chips">
          <span v-for="sec in template.sections" :key="sec.sectionNo" class="utg-sec-chip">
            {{ sec.title }} · {{ QUESTION_TYPE_LABELS[sec.questionType] || sec.questionType }} {{ sec.questionCount }}×{{ sec.scorePerQuestion }}分
          </span>
        </div>
      </section>

      <!-- 1. 选择目标课程知识库 -->
      <section class="utg-card">
        <h4 class="utg-sec-title"><BookOpen :size="15" /> 1. 勾选目标课程知识库（支持多库联合出卷）</h4>
        <div class="utg-grid-2">
          <div class="utg-field">
            <label>目标知识库（1~8 个）*</label>
            <el-select
              v-model="form.kbIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              :multiple-limit="8"
              placeholder="选择一个或多个课程知识库"
              style="width: 100%"
            >
              <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
            </el-select>
          </div>
          <div class="utg-field">
            <label>试卷名称（留空自动按模板命名）</label>
            <el-input v-model="form.title" maxlength="200" placeholder="如：数据结构期末全真模拟（一）" />
          </div>
        </div>

        <div v-if="kbNodesList.length > 0" class="utg-node-box" v-loading="loadingNodes">
          <div class="utg-node-head">
            <span>限定重点章节节点（不勾选默认覆盖所选知识库全量内容）</span>
            <span class="utg-node-cnt">已选 {{ selectedNodeIds.length }} 个</span>
          </div>
          <div class="utg-node-chips">
            <button
              v-for="node in kbNodesList.slice(0, 36)"
              :key="node.id"
              type="button"
              class="utg-node-chip"
              :class="{ 'is-selected': selectedNodeIds.includes(node.id) }"
              @click="toggleNode(node.id)"
            >
              <span v-if="form.kbIds.length > 1" class="utg-node-kb">[{{ node.kbName }}]</span>
              {{ node.label }}
            </button>
          </div>
        </div>
      </section>

      <!-- 2. 难度偏好与出题策略 -->
      <section class="utg-card">
        <h4 class="utg-sec-title"><Layers :size="15" /> 2. 难度偏好与 AI 模型配置</h4>

        <div class="utg-pref-grid">
          <button
            v-for="opt in DIFFICULTY_PREF_OPTIONS"
            :key="opt.value"
            type="button"
            class="utg-pref-card"
            :class="{ 'is-active': form.difficultyPreference === opt.value }"
            @click="form.difficultyPreference = opt.value"
          >
            <strong>{{ opt.label }}</strong>
            <span>{{ opt.desc }}</span>
          </button>
        </div>

        <div class="utg-grid-3">
          <div class="utg-field">
            <label>组卷来源</label>
            <el-select v-model="form.generationMode" style="width: 100%">
              <el-option label="混合组卷（题库 + AI 补齐）" value="HYBRID" />
              <el-option label="全量 AI 现出新题" value="AI_ONLY" />
              <el-option label="仅从沉淀题库抽题" value="BANK_ONLY" />
            </el-select>
          </div>
          <div class="utg-field">
            <label>命题 AI 模型</label>
            <el-select v-model="form.providerId" placeholder="自动使用默认模型" clearable style="width: 100%">
              <el-option
                v-for="p in chatProviders"
                :key="p.id"
                :label="`${p.name} (${p.modelName})`"
                :value="p.id"
              />
            </el-select>
          </div>
          <div class="utg-field">
            <label>答题时长（分钟）</label>
            <el-input-number v-model="form.durationMinutes" :min="5" :max="360" :step="10" style="width: 100%" />
          </div>
        </div>

        <div class="utg-switch-row">
          <el-switch v-model="form.includeSampleStyle" />
          <span>将模板各分区命题说明与风格样题作为 AI 出题风格约束（不抄袭原题）</span>
        </div>

        <div class="utg-field">
          <label>补充出题要求（可选）</label>
          <el-input
            v-model="form.customInstruction"
            type="textarea"
            :rows="2"
            maxlength="300"
            placeholder="例如：侧重近两年高频考点，编程题采用 Python 伪代码风格"
          />
        </div>
      </section>
    </div>

    <template #footer>
      <div class="utg-footer">
        <span class="utg-foot-tip">生成后将先进入考前审核预览台，可自由微调或一键导出学生/教师版 Word / PDF</span>
        <div class="utg-foot-actions">
          <el-button @click="emit('update:visible', false)">取消</el-button>
          <button
            type="button"
            class="utg-submit-btn"
            :disabled="generating"
            @click="handleSubmit"
          >
            <Sparkles :size="15" />
            <span>{{ generating ? '正在严格按模板分批命题...' : '立即按模板生成试卷' }}</span>
          </button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.utg-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.utg-head-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: 700;
  color: var(--smlos-text-primary, #0f172a);
}
.utg-ic {
  color: #6366f1;
}
.utg-head-sub {
  margin: 0;
  font-size: 12.5px;
  color: var(--smlos-text-secondary, #64748b);
}
.utg-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-height: 66vh;
  overflow-y: auto;
  padding-right: 4px;
}
.utg-tpl-banner {
  padding: 14px 16px;
  border-radius: 14px;
  background: linear-gradient(135deg, rgba(99, 102, 241, 0.08), rgba(139, 92, 246, 0.05));
  border: 1px solid rgba(99, 102, 241, 0.22);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.utg-tpl-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.utg-tpl-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 14.5px;
  color: var(--smlos-text-primary, #0f172a);
}
.utg-tpl-badges {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.utg-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
  background: rgba(148, 163, 184, 0.14);
  color: var(--smlos-text-secondary, #475569);
}
.utg-pill.is-indigo {
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.utg-sec-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.utg-sec-chip {
  padding: 3px 9px;
  border-radius: 8px;
  font-size: 11.5px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(148, 163, 184, 0.24);
  color: #334155;
}
.utg-card {
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: var(--smlos-card-bg, #ffffff);
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.utg-sec-title {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13.5px;
  font-weight: 700;
  color: var(--smlos-text-primary, #0f172a);
}
.utg-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.utg-grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.utg-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.utg-field label {
  font-size: 12px;
  font-weight: 600;
  color: var(--smlos-text-secondary, #475569);
}
.utg-node-box {
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(148, 163, 184, 0.08);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.utg-node-head {
  display: flex;
  justify-content: space-between;
  font-size: 11.5px;
  color: var(--smlos-text-secondary, #64748b);
}
.utg-node-cnt {
  font-weight: 600;
  color: #6366f1;
}
.utg-node-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 92px;
  overflow-y: auto;
}
.utg-node-chip {
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: transparent;
  border-radius: 999px;
  padding: 3px 10px;
  font-size: 11.5px;
  color: var(--smlos-text-secondary, #475569);
  cursor: pointer;
  transition: all 0.16s ease;
}
.utg-node-chip.is-selected {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
  font-weight: 600;
}
.utg-node-kb {
  opacity: 0.7;
  margin-right: 3px;
}
.utg-pref-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}
.utg-pref-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: all 0.16s ease;
}
.utg-pref-card strong {
  font-size: 12.5px;
  color: var(--smlos-text-primary, #0f172a);
}
.utg-pref-card span {
  font-size: 11px;
  line-height: 1.35;
  color: var(--smlos-text-secondary, #64748b);
}
.utg-pref-card.is-active {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.1);
  box-shadow: 0 0 0 2px rgba(99, 102, 241, 0.12);
}
.utg-switch-row {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
  color: var(--smlos-text-secondary, #475569);
}
.utg-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.utg-foot-tip {
  font-size: 12px;
  color: var(--smlos-text-secondary, #64748b);
}
.utg-foot-actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}
.utg-submit-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 18px;
  border: none;
  border-radius: 10px;
  font-size: 13px;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  cursor: pointer;
  box-shadow: 0 6px 16px rgba(79, 70, 229, 0.28);
  transition: transform 0.15s ease, opacity 0.15s ease;
}
.utg-submit-btn:hover:not(:disabled) {
  transform: translateY(-1px);
}
.utg-submit-btn:disabled {
  opacity: 0.65;
  cursor: not-allowed;
}

.is-dark .utg-head-title,
.is-dark .utg-tpl-name,
.is-dark .utg-sec-title,
.is-dark .utg-pref-card strong {
  color: #f1f5f9;
}
.is-dark .utg-card {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.18);
}
.is-dark .utg-sec-chip {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.22);
  color: #cbd5e1;
}
.is-dark .utg-pill.is-indigo,
.is-dark .utg-node-chip.is-selected {
  color: #a5b4fc;
}

@media (max-width: 720px) {
  .utg-grid-2,
  .utg-grid-3,
  .utg-pref-grid {
    grid-template-columns: 1fr;
  }
}
</style>
