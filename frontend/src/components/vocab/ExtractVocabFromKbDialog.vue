<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { BookOpen, CheckSquare, Loader2, Sparkles, Volume2 } from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import type { KnowledgeBaseItem } from '@/services/knowledge'
import {
  EXAM_TAG_LABELS,
  WORD_STATUS_LABELS,
  extractVocabFromKb,
  type ExtractedWordCandidate,
  type VocabBookItem,
} from '@/services/vocab'
import { speakEnglishText, type VoiceAccent } from '@/utils/webSpeech'

const props = defineProps<{
  visible: boolean
  knowledgeBases: KnowledgeBaseItem[]
  voiceAccent: VoiceAccent
  speechRate: number
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'created', book: VocabBookItem): void
}>()

const scanning = ref(false)
const saving = ref(false)
const candidates = ref<ExtractedWordCandidate[]>([])
const selectedIds = ref<string[]>([])
const scannedKbName = ref('')
const scannedPassages = ref(0)

const form = reactive({
  kbId: '',
  bookName: '',
  excludeBasicZk: true,
  excludeMastered: true,
  filterTags: [] as string[],
  maxWords: 80,
})

const TAG_OPTIONS = ['cet4', 'cet6', 'ky', 'ielts', 'toefl', 'gre']

const allSelected = computed(
  () => candidates.value.length > 0 && selectedIds.value.length === candidates.value.length,
)

function toggleSelectAll() {
  if (allSelected.value) {
    selectedIds.value = []
  } else {
    selectedIds.value = candidates.value.map((c) => c.wordId)
  }
}

function toggleOne(wordId: string) {
  if (selectedIds.value.includes(wordId)) {
    selectedIds.value = selectedIds.value.filter((x) => x !== wordId)
  } else {
    selectedIds.value.push(wordId)
  }
}

async function handlePreviewScan() {
  if (!form.kbId) {
    ElMessage.warning('请先选择目标课程知识库')
    return
  }
  scanning.value = true
  try {
    const res = await extractVocabFromKb({
      kbId: form.kbId,
      excludeBasicZk: form.excludeBasicZk,
      excludeMastered: form.excludeMastered,
      filterTags: form.filterTags.length > 0 ? form.filterTags : undefined,
      maxWords: form.maxWords,
      previewOnly: true,
    })
    candidates.value = res.candidates
    selectedIds.value = res.candidates.map((c) => c.wordId)
    scannedKbName.value = res.kbName
    scannedPassages.value = res.scannedPassages
    if (!form.bookName.trim()) {
      form.bookName = `《${res.kbName}》核心生词本`
    }
    if (res.candidates.length === 0) {
      ElMessage.info('未筛选出符合条件的生词，可尝试放宽标签或取消过滤选项')
    } else {
      ElMessage.success(`已从「${res.kbName}」提取并词形归并 ${res.candidates.length} 个核心生词`)
    }
  } catch (err) {
    ElMessage.error(extractApiError(err, '从知识库提取生词失败'))
  } finally {
    scanning.value = false
  }
}

async function handleCreateBook() {
  if (!form.kbId || selectedIds.value.length === 0) {
    ElMessage.warning('请至少保留 1 个提取生词')
    return
  }
  saving.value = true
  try {
    const res = await extractVocabFromKb({
      kbId: form.kbId,
      bookName: form.bookName.trim() || undefined,
      excludeBasicZk: form.excludeBasicZk,
      excludeMastered: form.excludeMastered,
      filterTags: form.filterTags.length > 0 ? form.filterTags : undefined,
      maxWords: form.maxWords,
      previewOnly: false,
      selectedWordIds: selectedIds.value,
    })
    if (res.createdBook) {
      ElMessage.success(`已生成专属课程词库「${res.createdBook.name}」（共 ${res.createdBook.wordCount} 词）`)
      emit('created', res.createdBook)
      emit('update:visible', false)
    }
  } catch (err) {
    ElMessage.error(extractApiError(err, '创建课程生词本失败'))
  } finally {
    saving.value = false
  }
}

watch(
  () => props.visible,
  (val) => {
    if (val) {
      candidates.value = []
      selectedIds.value = []
      scannedKbName.value = ''
      form.bookName = ''
      if (!form.kbId && props.knowledgeBases.length > 0) {
        form.kbId = props.knowledgeBases[0].id
      }
    }
  },
)
</script>

<template>
  <el-dialog
    :model-value="visible"
    width="860px"
    top="5vh"
    class="evk-dialog"
    :class="{ 'is-dark': isDark }"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <template #header>
      <div class="evk-head">
        <div class="evk-title">
          <BookOpen :size="18" class="evk-ic" />
          <span>从课程知识库一键提取生词</span>
        </div>
        <p class="evk-sub">自动扫描英文课件 / PDF 原件与自建文档，基于 ECDICT 词形还原去重、匹配音标释义并保留出处页码</p>
      </div>
    </template>

    <div class="evk-body">
      <section class="evk-filter-box">
        <div class="evk-grid-2">
          <div class="evk-field">
            <label>来源课程知识库 *</label>
            <el-select v-model="form.kbId" placeholder="选择有读权限的课程知识库" style="width: 100%">
              <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
            </el-select>
          </div>
          <div class="evk-field">
            <label>限定考试等级标签（留空不限）</label>
            <el-select v-model="form.filterTags" multiple collapse-tags placeholder="默认匹配全部核心词" style="width: 100%">
              <el-option v-for="t in TAG_OPTIONS" :key="t" :label="EXAM_TAG_LABELS[t] || t" :value="t" />
            </el-select>
          </div>
        </div>

        <div class="evk-filter-row">
          <label class="evk-sw"><el-switch v-model="form.excludeBasicZk" /> 过滤初中基础高频词</label>
          <label class="evk-sw"><el-switch v-model="form.excludeMastered" /> 排除我已掌握的词</label>
          <div class="evk-max-box">
            <span>提取上限</span>
            <el-input-number v-model="form.maxWords" :min="10" :max="300" :step="10" size="small" style="width: 104px" />
          </div>
          <button type="button" class="evk-scan-btn" :disabled="scanning" @click="handlePreviewScan">
            <Loader2 v-if="scanning" :size="14" class="evk-spin" />
            <Sparkles v-else :size="14" />
            <span>{{ scanning ? '正在词形还原与提词...' : '扫描提取生词' }}</span>
          </button>
        </div>
      </section>

      <section v-if="candidates.length > 0" class="evk-result-box">
        <div class="evk-res-bar">
          <div class="evk-res-left">
            <button type="button" class="evk-check-all" @click="toggleSelectAll">
              <CheckSquare :size="14" />
              <span>{{ allSelected ? '取消全选' : '全选' }}（已选 {{ selectedIds.length }} / {{ candidates.length }}）</span>
            </button>
            <span class="evk-meta">扫描片段 {{ scannedPassages }} 处 · 来自「{{ scannedKbName }}」</span>
          </div>
          <el-input
            v-model="form.bookName"
            size="small"
            maxlength="128"
            placeholder="自定义生词本名称"
            style="width: 240px"
          />
        </div>

        <div class="evk-list">
          <div
            v-for="item in candidates"
            :key="item.wordId"
            class="evk-row"
            :class="{ 'is-selected': selectedIds.includes(item.wordId) }"
            @click="toggleOne(item.wordId)"
          >
            <input type="checkbox" :checked="selectedIds.includes(item.wordId)" @click.stop="toggleOne(item.wordId)" />
            <div class="evk-word-col">
              <div class="evk-word-top">
                <strong>{{ item.word }}</strong>
                <span v-if="item.phonetic" class="evk-phonetic">/{{ item.phonetic }}/</span>
                <button
                  type="button"
                  class="evk-speak"
                  title="发音"
                  @click.stop="speakEnglishText(item.word, voiceAccent, speechRate)"
                >
                  <Volume2 :size="13" />
                </button>
                <span class="evk-freq">出现 {{ item.frequency }} 次</span>
                <span class="evk-status">{{ WORD_STATUS_LABELS[item.userStatus] || item.userStatus }}</span>
              </div>
              <div class="evk-trans">{{ item.translation.replace(/\n/g, ' ； ') }}</div>
              <div v-if="item.sourceFilename" class="evk-source">
                出处：{{ item.sourceFilename }}<span v-if="item.sourcePageNo"> · 第 {{ item.sourcePageNo }} 页</span>
                <span v-if="item.sourceSnippet"> — “{{ item.sourceSnippet }}”</span>
              </div>
            </div>
          </div>
        </div>
      </section>
    </div>

    <template #footer>
      <div class="evk-footer">
        <span class="evk-foot-hint">生成的课程生词本与内置四六级/考研词库进度全局互通</span>
        <div class="evk-foot-btns">
          <el-button @click="emit('update:visible', false)">关闭</el-button>
          <button
            type="button"
            class="evk-submit-btn"
            :disabled="saving || selectedIds.length === 0"
            @click="handleCreateBook"
          >
            <Sparkles :size="14" />
            <span>{{ saving ? '正在生成...' : `生成专属单词本 (${selectedIds.length} 词)` }}</span>
          </button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.evk-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.evk-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: 700;
  color: var(--smlos-text-primary, #0f172a);
}
.evk-ic {
  color: #6366f1;
}
.evk-sub {
  margin: 0;
  font-size: 12.5px;
  color: var(--smlos-text-secondary, #64748b);
}
.evk-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-height: 66vh;
  overflow: hidden;
}
.evk-filter-box {
  flex-shrink: 0;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: rgba(148, 163, 184, 0.05);
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.evk-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.evk-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.evk-field label {
  font-size: 12px;
  font-weight: 600;
  color: var(--smlos-text-secondary, #475569);
}
.evk-filter-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.evk-sw {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  color: var(--smlos-text-secondary, #475569);
}
.evk-max-box {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--smlos-text-secondary, #64748b);
}
.evk-scan-btn,
.evk-submit-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  border: none;
  border-radius: 10px;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.evk-scan-btn:disabled,
.evk-submit-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}
.evk-spin {
  animation: evk-rot 1s linear infinite;
}
@keyframes evk-rot {
  to {
    transform: rotate(360deg);
  }
}
.evk-result-box {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.evk-res-bar {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.evk-res-left {
  display: flex;
  align-items: center;
  gap: 10px;
}
.evk-check-all {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border-radius: 8px;
  border: 1px solid rgba(99, 102, 241, 0.32);
  background: rgba(99, 102, 241, 0.08);
  color: #4f46e5;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.evk-meta {
  font-size: 12px;
  color: var(--smlos-text-secondary, #64748b);
}
.evk-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding-right: 4px;
}
.evk-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  cursor: pointer;
  transition: all 0.14s ease;
}
.evk-row.is-selected {
  border-color: rgba(99, 102, 241, 0.42);
  background: rgba(99, 102, 241, 0.06);
}
.evk-word-col {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.evk-word-top {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.evk-word-top strong {
  font-size: 14.5px;
  color: var(--smlos-text-primary, #0f172a);
}
.evk-phonetic {
  font-size: 12px;
  color: #6366f1;
}
.evk-speak {
  border: none;
  background: transparent;
  color: #6366f1;
  cursor: pointer;
  padding: 2px;
  display: inline-flex;
}
.evk-freq,
.evk-status {
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(148, 163, 184, 0.14);
  color: var(--smlos-text-secondary, #64748b);
}
.evk-trans {
  font-size: 12.5px;
  color: var(--smlos-text-primary, #334155);
}
.evk-source {
  font-size: 11.5px;
  color: var(--smlos-text-secondary, #64748b);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.evk-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.evk-foot-hint {
  font-size: 12px;
  color: var(--smlos-text-secondary, #64748b);
}
.evk-foot-btns {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.is-dark .evk-title,
.is-dark .evk-word-top strong {
  color: #f1f5f9;
}
.is-dark .evk-trans {
  color: #cbd5e1;
}
.is-dark .evk-check-all,
.is-dark .evk-phonetic {
  color: #a5b4fc;
}
</style>
