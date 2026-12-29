<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ArrowUpRight,
  BookOpen,
  Bot,
  FileCheck2,
  FileText,
  GitBranch,
  Languages,
  Layers,
  Pencil,
  Search,
  Table2,
  Trash2,
} from 'lucide-vue-next'
import {
  deleteAgentArtifact,
  fetchAgentArtifacts,
  updateAgentArtifact,
  type AgentArtifactItem,
} from '@/services/agent'

defineOptions({ name: 'ArtifactsView' })

const router = useRouter()
const loading = ref(false)
const artifacts = ref<AgentArtifactItem[]>([])
const activeType = ref('ALL')
const keyword = ref('')

const typeFilters = [
  { key: 'ALL', label: '全部成果' },
  { key: 'RICH_TEXT', label: '复习笔记' },
  { key: 'MINDMAP', label: '思维导图' },
  { key: 'EXAM_PAPER', label: '专项试卷' },
  { key: 'VOCAB_BOOK', label: '单词本' },
  { key: 'SPREADSHEET', label: '数据表格' },
  { key: 'FLOWCHART', label: '流程图' },
]

const filteredArtifacts = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return artifacts.value.filter((a) => {
    if (activeType.value !== 'ALL' && a.artifactType !== activeType.value) return false
    if (!kw) return true
    return (
      a.title.toLowerCase().includes(kw) ||
      (a.summary || '').toLowerCase().includes(kw) ||
      (a.runTitle || '').toLowerCase().includes(kw)
    )
  })
})

async function loadArtifacts() {
  loading.value = true
  try {
    artifacts.value = await fetchAgentArtifacts({ limit: 80 })
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '加载工作成果失败')
  } finally {
    loading.value = false
  }
}

function typeLabel(type: string): string {
  const found = typeFilters.find((t) => t.key === type)
  return found ? found.label : type
}

function typeIcon(type: string) {
  switch (type) {
    case 'MINDMAP':
      return GitBranch
    case 'EXAM_PAPER':
      return FileCheck2
    case 'VOCAB_BOOK':
      return Languages
    case 'SPREADSHEET':
      return Table2
    case 'RICH_TEXT':
      return FileText
    default:
      return BookOpen
  }
}

function formatSize(bytes: number, type: string): string {
  if (type === 'EXAM_PAPER') return `${bytes} 题`
  if (type === 'VOCAB_BOOK') return `${bytes} 词`
  if (bytes < 1024) return `${bytes} B`
  return `${(bytes / 1024).toFixed(1)} KB`
}

function formatTime(iso: string): string {
  if (!iso) return ''
  return iso.replace('T', ' ').slice(0, 16)
}

function openArtifact(item: AgentArtifactItem) {
  if (item.targetRoute) {
    void router.push(item.targetRoute)
    return
  }
  ElMessage.info('该成果暂未绑定直达预览路由')
}

function openSourceRun(item: AgentArtifactItem) {
  if (!item.runId) return
  void router.push({ path: '/assistant', query: { runId: item.runId } })
}

async function handleRename(item: AgentArtifactItem) {
  try {
    const { value } = await ElMessageBox.prompt('请输入新的工作成果标题', '重命名成果', {
      inputValue: item.title,
      confirmButtonText: '保存',
      cancelButtonText: '取消',
    })
    const nextTitle = (value || '').trim()
    if (!nextTitle || nextTitle === item.title) return
    const updated = await updateAgentArtifact(item.id, { title: nextTitle, summary: item.summary })
    const idx = artifacts.value.findIndex((a) => a.id === item.id)
    if (idx >= 0) artifacts.value[idx] = updated
    ElMessage.success('已更新成果名称')
  } catch {
    // cancelled
  }
}

async function handleDelete(item: AgentArtifactItem) {
  try {
    await ElMessageBox.confirm(
      `确定将《${item.title}》从工作成果中心移除吗？（仅移除成果索引，不删除知识库或试卷原件）`,
      '移除成果记录',
      { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消' },
    )
    await deleteAgentArtifact(item.id)
    artifacts.value = artifacts.value.filter((a) => a.id !== item.id)
    ElMessage.success('已移除成果记录')
  } catch {
    // cancelled
  }
}

onMounted(() => {
  void loadArtifacts()
})
</script>

<template>
  <div class="artifacts-page" v-loading="loading">
    <header class="artifacts-header">
      <div>
        <h2 class="artifacts-title">
          <Layers :size="20" style="color: var(--color-primary)" />
          <span>工作成果中心</span>
        </h2>
        <p class="artifacts-subtitle">
          集中管理智学 Agent 自动交付的复习笔记、思维导图、专项试卷与个人单词本，支持一键预览编辑与来源任务溯源。
        </p>
      </div>
      <button type="button" class="btn-primary-calm" @click="router.push('/assistant')">
        <Bot :size="14" />
        <span>发起新 Agent 任务</span>
      </button>
    </header>

    <div class="artifacts-toolbar">
      <div class="artifacts-tabs">
        <button
          v-for="tab in typeFilters"
          :key="tab.key"
          type="button"
          class="art-tab-pill"
          :class="{ 'is-active': activeType === tab.key }"
          @click="activeType = tab.key"
        >
          {{ tab.label }}
        </button>
      </div>

      <div class="artifacts-search">
        <Search :size="14" />
        <input v-model="keyword" type="text" placeholder="搜索成果标题、摘要或来源任务..." />
      </div>
    </div>

    <div v-if="!loading && filteredArtifacts.length === 0" class="artifacts-empty">
      <Layers :size="36" style="opacity: 0.35" />
      <p>暂无匹配的工作成果</p>
      <span>在「智学工作台」切换到「自主 Agent」模式，生成笔记、思维导图或专项试卷后将自动汇总于此。</span>
    </div>

    <div v-else class="artifacts-grid">
      <article v-for="item in filteredArtifacts" :key="item.id" class="artifact-card">
        <div class="ac-top">
          <span class="ac-icon">
            <component :is="typeIcon(item.artifactType)" :size="17" />
          </span>
          <span class="ac-type-tag">{{ typeLabel(item.artifactType) }}</span>
          <div class="ac-tools">
            <button type="button" class="ac-icon-btn" title="重命名" @click="handleRename(item)">
              <Pencil :size="13" />
            </button>
            <button type="button" class="ac-icon-btn is-danger" title="移除记录" @click="handleDelete(item)">
              <Trash2 :size="13" />
            </button>
          </div>
        </div>

        <h3 class="ac-title" :title="item.title">{{ item.title }}</h3>
        <p class="ac-summary">{{ item.summary || '由智学 Agent 交付的结构化学习成果' }}</p>

        <div class="ac-meta">
          <span>{{ formatSize(item.sizeBytes, item.artifactType) }}</span>
          <span>{{ formatTime(item.createdAt) }}</span>
        </div>

        <div class="ac-footer">
          <button
            v-if="item.runId"
            type="button"
            class="ac-source-btn"
            @click="openSourceRun(item)"
          >
            <Bot :size="12" />
            <span>{{ item.runTitle ? `任务：${item.runTitle}` : '查看来源任务' }}</span>
          </button>
          <span v-else />
          <button type="button" class="ac-open-btn" @click="openArtifact(item)">
            <span>打开预览</span>
            <ArrowUpRight :size="13" />
          </button>
        </div>
      </article>
    </div>
  </div>
</template>

<style scoped src="@/styles/pages/artifacts.css"></style>
