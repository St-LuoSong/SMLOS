<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  BookOpen,
  Brain,
  Database,
  Languages,
  RefreshCw,
  Sparkles,
  Volume2,
  Wand2,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import type { KnowledgeBaseItem } from '@/services/knowledge'
import {
  fetchWordAiAssist,
  generateVocabKbSentences,
  generateVocabMicroStory,
  type KbSentenceResult,
  type MicroStoryResult,
  type StoryTargetWord,
  type StudyQueueItem,
  type WordAiAssistResult,
} from '@/services/vocab'
import { speakEnglishText, type VoiceAccent } from '@/utils/webSpeech'

type DrawerTab = 'mnemonic' | 'story' | 'kb'

const props = defineProps<{
  visible: boolean
  activeTab: DrawerTab
  currentWord: StudyQueueItem | null
  sessionWords: StudyQueueItem[]
  knowledgeBases: KnowledgeBaseItem[]
  voiceAccent: VoiceAccent
  speechRate: number
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'update:activeTab', val: DrawerTab): void
}>()

// 1. 词根助记状态
const mnemonicLoading = ref(false)
const mnemonicError = ref('')
const mnemonicResult = ref<WordAiAssistResult | null>(null)

// 2. 串词微故事状态
const storyLoading = ref(false)
const storyError = ref('')
const storyResult = ref<MicroStoryResult | null>(null)
const showStoryZh = ref(true)
const hoveredWordCard = ref<StoryTargetWord | null>(null)

// 3. 关联知识库造句状态
const selectedKbId = ref('')
const kbLoading = ref(false)
const kbError = ref('')
const kbResult = ref<KbSentenceResult | null>(null)

const storySegments = computed<Array<{ text: string; target: StoryTargetWord | null }>>(() => {
  if (!storyResult.value?.storyEn) return []
  const text = storyResult.value.storyEn
  const targets = storyResult.value.targetWords || []
  if (targets.length === 0) return [{ text, target: null }]

  const map = new Map<string, StoryTargetWord>()
  const escaped: string[] = []
  for (const t of targets) {
    const low = t.word.toLowerCase()
    map.set(low, t)
    escaped.push(low.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
  }
  const re = new RegExp(`\\b(${escaped.join('|')})(?:s|es|ed|ing|d)?\\b`, 'gi')
  const out: Array<{ text: string; target: StoryTargetWord | null }> = []
  let lastIndex = 0
  let m: RegExpExecArray | null
  while ((m = re.exec(text)) !== null) {
    if (m.index > lastIndex) {
      out.push({ text: text.slice(lastIndex, m.index), target: null })
    }
    const base = (m[1] || m[0]).toLowerCase()
    out.push({ text: m[0], target: map.get(base) || null })
    lastIndex = re.lastIndex
  }
  if (lastIndex < text.length) {
    out.push({ text: text.slice(lastIndex), target: null })
  }
  return out
})

async function loadMnemonic(forceRefresh = false) {
  if (!props.currentWord) return
  mnemonicLoading.value = true
  mnemonicError.value = ''
  try {
    mnemonicResult.value = await fetchWordAiAssist(props.currentWord.wordId, {
      contentType: 'MNEMONIC',
      forceRefresh,
    })
  } catch (err) {
    mnemonicError.value = extractApiError(err, '生成 AI 词根助记失败，请检查模型配置后重试')
  } finally {
    mnemonicLoading.value = false
  }
}

async function handleGenerateStory() {
  const uniqueIds = Array.from(new Set(props.sessionWords.map((w) => w.wordId))).slice(0, 15)
  storyLoading.value = true
  storyError.value = ''
  hoveredWordCard.value = null
  try {
    storyResult.value = await generateVocabMicroStory({
      wordIds: uniqueIds.length > 0 ? uniqueIds : undefined,
    })
  } catch (err) {
    storyError.value = extractApiError(err, '生成串词微故事失败，请检查 AI 模型配置')
  } finally {
    storyLoading.value = false
  }
}

async function handleGenerateKbSentences() {
  if (!props.currentWord) {
    ElMessage.warning('当前没有正在学习的单词')
    return
  }
  if (!selectedKbId.value) {
    ElMessage.warning('请先选择关联的课程知识库')
    return
  }
  kbLoading.value = true
  kbError.value = ''
  try {
    kbResult.value = await generateVocabKbSentences({
      wordId: props.currentWord.wordId,
      kbId: selectedKbId.value,
    })
  } catch (err) {
    kbError.value = extractApiError(err, '结合知识库造句失败')
  } finally {
    kbLoading.value = false
  }
}

watch(
  () => [props.visible, props.activeTab, props.currentWord?.wordId],
  () => {
    if (!props.visible) return
    if (!selectedKbId.value && props.knowledgeBases.length > 0) {
      selectedKbId.value = props.knowledgeBases[0].id
    }
    if (props.activeTab === 'mnemonic' && props.currentWord) {
      if (mnemonicResult.value?.wordId !== props.currentWord.wordId) {
        void loadMnemonic(false)
      }
    }
    if (props.activeTab === 'story' && !storyResult.value && !storyLoading.value) {
      void handleGenerateStory()
    }
  },
  { immediate: true },
)
</script>

<template>
  <el-drawer
    :model-value="visible"
    size="520px"
    class="vad-drawer"
    :class="{ 'is-dark': isDark }"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <template #header>
      <div class="vad-header">
        <div class="vad-title">
          <Sparkles :size="17" class="vad-ic" />
          <span>AI 随身英语助学</span>
          <span v-if="currentWord" class="vad-word-pill">{{ currentWord.word }}</span>
        </div>
        <div class="vad-tabs">
          <button
            type="button"
            class="vad-tab"
            :class="{ 'is-active': activeTab === 'mnemonic' }"
            @click="emit('update:activeTab', 'mnemonic')"
          >
            <Brain :size="13" /> 词根助记
          </button>
          <button
            type="button"
            class="vad-tab"
            :class="{ 'is-active': activeTab === 'story' }"
            @click="emit('update:activeTab', 'story')"
          >
            <Wand2 :size="13" /> 串词微故事
          </button>
          <button
            type="button"
            class="vad-tab"
            :class="{ 'is-active': activeTab === 'kb' }"
            @click="emit('update:activeTab', 'kb')"
          >
            <BookOpen :size="13" /> 知识库造句
          </button>
        </div>
      </div>
    </template>

    <div class="vad-body">
      <!-- Tab 1：词根词缀与趣味助记（按词全局缓存） -->
      <template v-if="activeTab === 'mnemonic'">
        <div v-if="!currentWord" class="vad-empty">当前没有选中单词，请先进入背词队列。</div>
        <div v-else-if="mnemonicLoading" class="vad-skeleton">
          <el-skeleton :rows="6" animated />
        </div>
        <div v-else-if="mnemonicError" class="vad-err-box">
          <p>{{ mnemonicError }}</p>
          <el-button size="small" type="primary" @click="loadMnemonic(false)">
            <RefreshCw :size="13" style="margin-right: 4px" /> 重新生成
          </el-button>
        </div>
        <div v-else-if="mnemonicResult" class="vad-content">
          <div class="vad-meta-strip">
            <span class="vad-cache-pill" :class="mnemonicResult.cached ? 'is-hit' : 'is-fresh'">
              <Database :size="12" />
              {{ mnemonicResult.cached ? '命中全站词条缓存（0 Token 消耗）' : 'AI 实时生成并已全站缓存' }}
            </span>
            <button type="button" class="vad-mini-refresh" @click="loadMnemonic(true)">
              <RefreshCw :size="12" /> 刷新
            </button>
          </div>

          <div v-if="mnemonicResult.payload.etymology" class="vad-card">
            <h4>词根词缀拆解</h4>
            <p>{{ mnemonicResult.payload.etymology }}</p>
          </div>

          <div v-if="mnemonicResult.payload.memoryTip" class="vad-card is-accent">
            <h4>趣味联想记忆</h4>
            <p>{{ mnemonicResult.payload.memoryTip }}</p>
          </div>

          <div v-if="mnemonicResult.payload.confusableWords?.length" class="vad-card">
            <h4>形近 / 近义词辨析</h4>
            <div v-for="(cw, idx) in mnemonicResult.payload.confusableWords" :key="idx" class="vad-conf-item">
              <strong>{{ cw.word }}</strong>
              <span class="vad-conf-mean">{{ cw.meaning }}</span>
              <p>{{ cw.diff }}</p>
            </div>
          </div>

          <div v-if="mnemonicResult.payload.examples?.length" class="vad-card">
            <h4>精选双语例句</h4>
            <div v-for="(ex, idx) in mnemonicResult.payload.examples" :key="idx" class="vad-ex-item">
              <div class="vad-ex-top">
                <p class="vad-ex-en">{{ ex.en }}</p>
                <button
                  type="button"
                  class="vad-spk"
                  title="朗读例句"
                  @click="speakEnglishText(ex.en, voiceAccent, speechRate)"
                >
                  <Volume2 :size="14" />
                </button>
              </div>
              <p class="vad-ex-zh">{{ ex.zh }}</p>
            </div>
          </div>
        </div>
      </template>

      <!-- Tab 2：串词微故事（悬停查词 + 译文切换） -->
      <template v-else-if="activeTab === 'story'">
        <div class="vad-story-bar">
          <span class="vad-hint-sm">将本轮 {{ Math.min(15, sessionWords.length) }} 个核心词/易错词串联为情景微故事</span>
          <div class="vad-bar-ops">
            <el-button size="small" @click="showStoryZh = !showStoryZh">
              <Languages :size="13" style="margin-right: 4px" /> {{ showStoryZh ? '隐藏译文' : '显示译文' }}
            </el-button>
            <el-button size="small" type="primary" :loading="storyLoading" @click="handleGenerateStory">
              <RefreshCw :size="13" style="margin-right: 4px" /> 换一篇故事
            </el-button>
          </div>
        </div>

        <div v-if="storyLoading" class="vad-skeleton">
          <el-skeleton :rows="7" animated />
        </div>
        <div v-else-if="storyError" class="vad-err-box">
          <p>{{ storyError }}</p>
          <el-button size="small" type="primary" @click="handleGenerateStory">重试生成</el-button>
        </div>
        <div v-else-if="storyResult" class="vad-content">
          <div class="vad-card">
            <div class="vad-story-title-row">
              <div>
                <h4>{{ storyResult.titleEn }}</h4>
                <span class="vad-story-sub">{{ storyResult.titleZh }}</span>
              </div>
              <button
                type="button"
                class="vad-spk"
                title="朗读英文微故事"
                @click="speakEnglishText(storyResult.storyEn, voiceAccent, speechRate)"
              >
                <Volume2 :size="16" />
              </button>
            </div>
            <p class="vad-story-en">
              <template v-for="(seg, idx) in storySegments" :key="idx">
                <span
                  v-if="seg.target"
                  class="vad-hl-word"
                  @mouseenter="hoveredWordCard = seg.target"
                  @click="hoveredWordCard = seg.target; speakEnglishText(seg.target.word, voiceAccent, speechRate)"
                >
                  {{ seg.text }}
                </span>
                <template v-else>{{ seg.text }}</template>
              </template>
            </p>
            <div v-if="hoveredWordCard" class="vad-hover-dict">
              <div class="vad-hd-top">
                <strong>{{ hoveredWordCard.word }}</strong>
                <span v-if="hoveredWordCard.phonetic">/{{ hoveredWordCard.phonetic }}/</span>
                <button
                  type="button"
                  class="vad-spk"
                  @click="speakEnglishText(hoveredWordCard.word, voiceAccent, speechRate)"
                >
                  <Volume2 :size="13" />
                </button>
              </div>
              <p>{{ hoveredWordCard.translation.replace(/\n/g, ' ； ') }}</p>
            </div>
            <p v-else class="vad-tip-xs">悬停或点击高亮目标词，即可本地速查音标与中文释义</p>
          </div>

          <div v-if="showStoryZh && storyResult.storyZh" class="vad-card">
            <h4>中文参考译文</h4>
            <p class="vad-story-zh">{{ storyResult.storyZh }}</p>
          </div>
        </div>
      </template>

      <!-- Tab 3：关联课程知识库 RAG 造句（不入全局缓存） -->
      <template v-else>
        <div class="vad-kb-picker">
          <label>选择关联专业课程知识库（结合课程真实知识点生成语境例句）</label>
          <div class="vad-kb-row">
            <el-select v-model="selectedKbId" placeholder="选择课程知识库" style="flex: 1">
              <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
            </el-select>
            <el-button
              type="primary"
              :loading="kbLoading"
              :disabled="!currentWord || !selectedKbId"
              @click="handleGenerateKbSentences"
            >
              生成专业例句
            </el-button>
          </div>
        </div>

        <div v-if="kbLoading" class="vad-skeleton">
          <el-skeleton :rows="5" animated />
        </div>
        <div v-else-if="kbError" class="vad-err-box">
          <p>{{ kbError }}</p>
          <el-button size="small" type="primary" @click="handleGenerateKbSentences">重试</el-button>
        </div>
        <div v-else-if="kbResult" class="vad-content">
          <div v-for="(s, idx) in kbResult.sentences" :key="idx" class="vad-card">
            <div class="vad-ex-top">
              <p class="vad-ex-en">{{ s.en }}</p>
              <button
                type="button"
                class="vad-spk"
                title="朗读例句"
                @click="speakEnglishText(s.en, voiceAccent, speechRate)"
              >
                <Volume2 :size="14" />
              </button>
            </div>
            <p class="vad-ex-zh">{{ s.zh }}</p>
            <span v-if="s.contextNote" class="vad-kb-note">课程关联：{{ s.contextNote }}</span>
          </div>

          <div v-if="kbResult.sources.length > 0" class="vad-card">
            <h4>检索参考出处（《{{ kbResult.kbName }}》）</h4>
            <div v-for="(src, idx) in kbResult.sources" :key="idx" class="vad-src-line">
              <strong>{{ src.filename }}<span v-if="src.pageNo"> · 第 {{ src.pageNo }} 页</span></strong>
              <p>{{ src.snippet }}</p>
            </div>
          </div>
        </div>
        <div v-else class="vad-empty">
          选择一个课程知识库并点击「生成专业例句」，AI 将检索你的课件内容，为「{{ currentWord?.word }}」生成专业语境例句（私密生成，不进入全站公共缓存）。
        </div>
      </template>
    </div>
  </el-drawer>
</template>

<style scoped>
.vad-header {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.vad-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text, #0f172a);
}
.vad-ic {
  color: #6366f1;
}
.vad-word-pill {
  padding: 2px 10px;
  border-radius: 999px;
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
  font-size: 13px;
}
.is-dark .vad-word-pill {
  color: #a5b4fc;
}
.vad-tabs {
  display: inline-flex;
  gap: 6px;
  padding: 4px;
  border-radius: 12px;
  background: rgba(148, 163, 184, 0.14);
}
.vad-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 12px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text-secondary, #64748b);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.vad-tab.is-active {
  background: var(--color-surface, #ffffff);
  color: #5b5bf6;
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.08);
}
.is-dark .vad-tab.is-active {
  background: #1e293b;
  color: #a5b4fc;
}
.vad-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.vad-content {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.vad-meta-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.vad-cache-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}
.vad-cache-pill.is-hit {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.vad-cache-pill.is-fresh {
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.is-dark .vad-cache-pill.is-hit {
  color: #6ee7b7;
}
.is-dark .vad-cache-pill.is-fresh {
  color: #a5b4fc;
}
.vad-mini-refresh {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  padding: 3px 9px;
  border-radius: 8px;
  font-size: 11.5px;
  cursor: pointer;
}
.vad-card {
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.vad-card.is-accent {
  border-color: rgba(99, 102, 241, 0.34);
  background: rgba(99, 102, 241, 0.06);
}
.vad-card h4 {
  margin: 0;
  font-size: 13px;
  font-weight: 700;
  color: var(--color-text);
}
.vad-card p {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text);
}
.vad-conf-item {
  padding-top: 6px;
  border-top: 1px dashed var(--color-border);
}
.vad-conf-item:first-of-type {
  border-top: none;
  padding-top: 0;
}
.vad-conf-mean {
  margin-left: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
.vad-ex-item {
  padding-top: 8px;
  border-top: 1px dashed var(--color-border);
}
.vad-ex-item:first-of-type {
  border-top: none;
  padding-top: 0;
}
.vad-ex-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.vad-ex-en {
  font-weight: 600;
}
.vad-ex-zh {
  font-size: 12.5px !important;
  color: var(--color-text-secondary) !important;
  margin-top: 3px !important;
}
.vad-spk {
  border: none;
  background: rgba(99, 102, 241, 0.12);
  color: #5b5bf6;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  flex-shrink: 0;
}
.is-dark .vad-spk {
  color: #a5b4fc;
}
.vad-story-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.vad-hint-sm {
  font-size: 12px;
  color: var(--color-text-secondary);
}
.vad-bar-ops {
  display: inline-flex;
  gap: 6px;
}
.vad-story-title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}
.vad-story-sub {
  font-size: 12px;
  color: var(--color-text-secondary);
}
.vad-story-en {
  font-size: 15px !important;
  line-height: 1.85 !important;
}
.vad-hl-word {
  padding: 1px 6px;
  border-radius: 6px;
  background: rgba(99, 102, 241, 0.16);
  color: #4f46e5;
  font-weight: 700;
  cursor: pointer;
  transition: background 0.14s ease;
}
.is-dark .vad-hl-word {
  background: rgba(129, 140, 248, 0.22);
  color: #c7d2fe;
}
.vad-hl-word:hover {
  background: rgba(99, 102, 241, 0.3);
}
.vad-hover-dict {
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(99, 102, 241, 0.08);
  border: 1px solid rgba(99, 102, 241, 0.25);
}
.vad-hd-top {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}
.vad-tip-xs {
  font-size: 11.5px !important;
  color: var(--color-text-secondary) !important;
}
.vad-kb-picker {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.vad-kb-picker label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text-secondary);
}
.vad-kb-row {
  display: flex;
  gap: 8px;
}
.vad-kb-note {
  font-size: 12px;
  color: #0d9488;
  font-weight: 600;
}
.is-dark .vad-kb-note {
  color: #5eead4;
}
.vad-src-line {
  font-size: 12px;
  color: var(--color-text-secondary);
}
.vad-src-line p {
  font-size: 12px !important;
  color: var(--color-text-secondary) !important;
}
.vad-err-box {
  padding: 16px;
  border-radius: 12px;
  background: rgba(244, 63, 94, 0.08);
  border: 1px solid rgba(244, 63, 94, 0.25);
  color: #e11d48;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 10px;
}
.is-dark .vad-err-box {
  color: #fda4af;
}
.vad-empty {
  padding: 28px 16px;
  text-align: center;
  font-size: 13px;
  color: var(--color-text-secondary);
}
</style>
