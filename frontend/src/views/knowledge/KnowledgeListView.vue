<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Archive,
  ArchiveRestore,
  BookOpen,
  Clock,
  FileText,
  FolderOpen,
  LayoutGrid,
  Lightbulb,
  List,
  MessageSquareText,
  Pencil,
  Plus,
  Search,
  Sparkles,
  Trash2,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  createKnowledgeBase,
  deleteKnowledgeBase,
  fetchKnowledgeBases,
  toggleKnowledgeBaseArchive,
  updateKnowledgeBase,
  uploadKbSourceFiles,
  type KnowledgeBaseItem,
} from '@/services/knowledge'
import { useThemeStore } from '@/stores/theme'

interface StarterTemplate {
  key: string
  title: string
  category: string
  badge: string
  badgeTone: 'blue' | 'indigo' | 'purple'
  tags: string[]
  metaLeft: string
  metaRight: string
  description: string
  filename: string
  sampleMarkdown: string
}

const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const loading = ref(false)
const items = ref<KnowledgeBaseItem[]>([])
const viewMode = ref<'card' | 'list'>('card')
const keyword = ref('')
const categoryFilter = ref('')
const archivedMode = ref<'active' | 'archived' | 'all'>('active')
const sortBy = ref<'lastModifiedAt' | 'createdAt' | 'name'>('lastModifiedAt')
const searchInputRef = ref<{ focus: () => void } | null>(null)

// 空状态拖拽建库
const isHeroDragging = ref(false)
const pendingDropFiles = ref<File[]>([])
const importingKey = ref<string | null>(null)

// 新建 / 编辑弹窗
const dialogVisible = ref(false)
const dialogMode = ref<'create' | 'edit'>('create')
const editingId = ref<string | null>(null)
const saving = ref(false)
const formRef = ref<FormInstance>()
const tagInput = ref('')

const form = reactive({
  name: '',
  category: '',
  description: '',
  tags: [] as string[],
})

const rules: FormRules = {
  name: [
    { required: true, message: '请输入知识库名称', trigger: 'blur' },
    { max: 128, message: '名称不能超过 128 字', trigger: 'blur' },
  ],
}

const categoryPresets = ['计算机科学', '数学与统计', 'AI 与数据科学', '外语备考', '专业核心课', '其他课程']

const starterTemplates: StarterTemplate[] = [
  {
    key: 'cn-core',
    title: '《计算机网络核心考点库》',
    category: '计算机科学',
    badge: '考研/期末',
    badgeTone: 'blue',
    tags: ['计算机网络', '408', '期末复习'],
    metaLeft: '核心章节大纲',
    metaRight: '精编讲义 · 自动解析',
    description: '覆盖 OSI/TCP-IP 五层架构、TCP 三次握手与拥塞控制、IP 子网划分与路由协议等高频考点。',
    filename: '计算机网络核心考点精讲.md',
    sampleMarkdown: `# 计算机网络核心考点精讲

## 第一章 体系结构与性能指标
计算机网络五层体系结构自下而上依次为：物理层、数据链路层、网络层、传输层与应用层。
核心性能指标包括带宽（bps）、时延（发送时延、传播时延、处理时延、排队时延）以及时延带宽积。

## 第二章 传输层与 TCP 可靠传输
TCP 是面向连接的可靠字节流协议，通过序列号、确认应答、超时重传与滑动窗口保证可靠传输。
TCP 建立连接采用**三次握手**（SYN -> SYN-ACK -> ACK），核心作用是同步双方初始序列号（ISN）并防止已失效的连接请求报文段造成资源浪费。
TCP 释放连接采用**四次挥手**，主动关闭方在 TIME-WAIT 状态等待 2MSL 以确保最后一个 ACK 可靠到达。

## 第三章 TCP 拥塞控制算法
拥塞控制维护拥塞窗口 cwnd，包含四大经典算法：
1. **慢开始（Slow Start）**：cwnd 从 1 MSS 指数增长直至达到慢开始门限 ssthresh。
2. **拥塞避免（Congestion Avoidance）**：达到 ssthresh 后每轮 RTT 线性加 1。
3. **快重传（Fast Retransmit）**：连续收到 3 个冗余 ACK 立即重传丢失报文段。
4. **快恢复（Fast Recovery）**：将 ssthresh 减半，cwnd 直接置为新 ssthresh 并进入拥塞避免阶段。
`,
  },
  {
    key: 'math-calculus',
    title: '《高等数学·微积分公式库》',
    category: '数学与统计',
    badge: '理工科',
    badgeTone: 'indigo',
    tags: ['高等数学', '微积分', '公式手册'],
    metaLeft: '核心定理切片',
    metaRight: '公式讲义 · 自动解析',
    description: '系统整理极限等价无穷小、导数与微分法则、中值定理及定积分牛顿-莱布尼茨公式核心考点。',
    filename: '高等数学微积分核心公式手册.md',
    sampleMarkdown: `# 高等数学·微积分核心公式手册

## 第一章 极限与等价无穷小
当 x -> 0 时，常用等价无穷小替换：sin(x) ~ x，tan(x) ~ x，ln(1+x) ~ x，e^x - 1 ~ x，1 - cos(x) ~ x^2 / 2。
重要极限：lim(x->0) sin(x)/x = 1，lim(x->∞) (1 + 1/x)^x = e。

## 第二章 导数、微分与中值定理
- **罗尔定理**：闭区间连续、开区间可导且端点函数值相等，则区间内至少存在一点导数为 0。
- **拉格朗日中值定理**：f(b) - f(a) = f'(ξ)(b - a)，建立函数增量与导数之间的桥梁。
- **泰勒展开**：利用高阶导数在局部用多项式精确逼近光滑函数。

## 第三章 不定积分与定积分
**牛顿-莱布尼茨公式**：若 F'(x) = f(x)，则定积分 ∫[a,b] f(x)dx = F(b) - F(a)。
常用积分技巧包括第一类换元法（凑微分）、第二类换元法（三角代换）及分部积分公式 ∫u dv = uv - ∫v du。
`,
  },
  {
    key: 'ml-intro',
    title: '《机器学习入门与实战》',
    category: 'AI 与数据科学',
    badge: 'AI/前沿',
    badgeTone: 'purple',
    tags: ['机器学习', '深度学习', 'AI'],
    metaLeft: '知识层级体系',
    metaRight: '算法讲义 · 自动解析',
    description: '涵盖监督/无监督学习、偏差-方差权衡、正则化与交叉验证、反向传播与神经网络基础。',
    filename: '机器学习核心概念与算法笔记.md',
    sampleMarkdown: `# 机器学习核心概念与算法笔记

## 第一章 泛化能力与偏差-方差权衡
机器学习的核心目标是提升模型在未知测试集上的泛化能力。
- **欠拟合（高偏差）**：模型表达能力不足，训练误差与测试误差均偏高。
- **过拟合（高方差）**：模型过度记忆训练噪声，训练误差极低但泛化性能骤降。

## 第二章 正则化与模型评估
L2 正则化（岭回归）通过惩罚权重平方和抑制参数过大；L1 正则化（Lasso）倾向产生稀疏权重，具有特征选择效果。
分类任务常用精确率（Precision）、召回率（Recall）、F1-Score 及 ROC-AUC 综合衡量模型性能。

## 第三章 神经网络与反向传播
多层感知机通过非线性激活函数（ReLU、GELU）拟合复杂映射，训练时基于链式法则执行反向传播（Backpropagation）计算梯度，并结合 SGD 或 Adam 优化器更新网络参数。
`,
  },
]

const existingCategories = computed(() => {
  const set = new Set<string>()
  for (const kb of items.value) {
    if (kb.category) set.add(kb.category)
  }
  return Array.from(set)
})

function formatSize(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB']
  let val = bytes
  let idx = 0
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024
    idx++
  }
  return `${val.toFixed(idx === 0 ? 0 : 1)} ${units[idx]}`
}

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 16)
}

function formatCompactTime(raw: string | null): string {
  if (!raw) return '—'
  const normalized = raw.replace('T', ' ')
  return normalized.length >= 16 ? normalized.slice(5, 16) : normalized
}

async function loadList() {
  loading.value = true
  try {
    items.value = await fetchKnowledgeBases({
      keyword: keyword.value.trim() || undefined,
      category: categoryFilter.value || undefined,
      archived: archivedMode.value,
      sortBy: sortBy.value,
    })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载课程知识库失败'))
  } finally {
    loading.value = false
  }
}

function openCreateDialog(initialFiles: File[] = []) {
  dialogMode.value = 'create'
  editingId.value = null
  pendingDropFiles.value = initialFiles
  const firstFile = initialFiles[0]
  form.name = firstFile ? firstFile.name.replace(/\.[^.]+$/, '').slice(0, 60) : ''
  form.category = ''
  form.description = ''
  form.tags = []
  tagInput.value = ''
  dialogVisible.value = true
}

function openEditDialog(item: KnowledgeBaseItem) {
  dialogMode.value = 'edit'
  editingId.value = item.id
  pendingDropFiles.value = []
  form.name = item.name
  form.category = item.category || ''
  form.description = item.description || ''
  form.tags = [...(item.tags || [])]
  tagInput.value = ''
  dialogVisible.value = true
}

function handleHeroDrop(evt: DragEvent) {
  isHeroDragging.value = false
  const dropped = evt.dataTransfer?.files ? Array.from(evt.dataTransfer.files) : []
  openCreateDialog(dropped)
}

function addTag() {
  const clean = tagInput.value.trim()
  if (!clean) return
  if (form.tags.length >= 12) {
    ElMessage.warning('最多添加 12 个标签')
    return
  }
  if (!form.tags.includes(clean)) {
    form.tags.push(clean)
  }
  tagInput.value = ''
}

function removeTag(tag: string) {
  form.tags = form.tags.filter((t) => t !== tag)
}

async function handleSubmit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      category: form.category.trim() || undefined,
      description: form.description.trim() || undefined,
      tags: form.tags,
    }
    if (dialogMode.value === 'create') {
      const created = await createKnowledgeBase(payload)
      const filesToUpload = [...pendingDropFiles.value]
      pendingDropFiles.value = []
      dialogVisible.value = false
      if (filesToUpload.length > 0) {
        await uploadKbSourceFiles(created.id, filesToUpload, { autoStage2: true })
        ElMessage.success(`已创建知识库并上传 ${filesToUpload.length} 份原件，正在自动解析入库`)
        await router.push(`/knowledge/${created.id}`)
        return
      }
      ElMessage.success('课程知识库已创建')
    } else if (editingId.value) {
      await updateKnowledgeBase(editingId.value, payload)
      ElMessage.success('知识库信息已更新')
      dialogVisible.value = false
    }
    await loadList()
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存知识库失败'))
  } finally {
    saving.value = false
  }
}

async function handleImportTemplate(tpl: StarterTemplate) {
  if (importingKey.value) return
  importingKey.value = tpl.key
  try {
    const created = await createKnowledgeBase({
      name: tpl.title.replace(/^《|》$/g, ''),
      category: tpl.category,
      description: tpl.description,
      tags: tpl.tags,
    })
    const sampleFile = new File([tpl.sampleMarkdown], tpl.filename, {
      type: 'text/markdown;charset=utf-8',
    })
    await uploadKbSourceFiles(created.id, [sampleFile], { autoStage2: true })
    ElMessage.success(`已导入示例知识库「${created.name}」，正在自动解析构建知识目录`)
    await router.push(`/knowledge/${created.id}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '导入示例知识库失败'))
  } finally {
    importingKey.value = null
  }
}

async function handleToggleArchive(item: KnowledgeBaseItem) {
  try {
    await toggleKnowledgeBaseArchive(item.id)
    ElMessage.success(item.archived ? '已取消归档' : '知识库已归档')
    await loadList()
  } catch (error) {
    ElMessage.error(extractApiError(error, '切换归档状态失败'))
  }
}

async function handleDelete(item: KnowledgeBaseItem) {
  try {
    await ElMessageBox.confirm(
      `确认删除课程知识库「${item.name}」吗？将同时清理该库下的全部原件（共 ${item.fileCount} 份）与知识节点。`,
      '删除知识库',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }

  try {
    await deleteKnowledgeBase(item.id)
    ElMessage.success('知识库已删除')
    await loadList()
  } catch (error) {
    ElMessage.error(extractApiError(error, '删除知识库失败'))
  }
}

function openDetail(item: KnowledgeBaseItem) {
  void router.push(`/knowledge/${item.id}`)
}

function jumpToAssistant(item: KnowledgeBaseItem) {
  void router.push({ name: 'assistant', query: { kbId: item.id } })
}

function handleGlobalKeydown(evt: KeyboardEvent) {
  const target = evt.target as HTMLElement | null
  const inEditable =
    target?.tagName === 'INPUT' ||
    target?.tagName === 'TEXTAREA' ||
    target?.isContentEditable
  if (!inEditable && !evt.ctrlKey && !evt.metaKey && !evt.altKey && evt.key === '/') {
    evt.preventDefault()
    searchInputRef.value?.focus()
  }
}

watch([categoryFilter, archivedMode, sortBy], () => {
  void loadList()
})

onMounted(() => {
  void loadList()
  window.addEventListener('keydown', handleGlobalKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
})
</script>

<template>
  <div class="kb-page" :class="{ 'is-dark': isDark }">
    <!-- 顶部一体化胶囊筛选条 -->
    <section class="toolbar-shell">
      <div class="toolbar-left">
        <div class="search-wrap">
          <el-input
            ref="searchInputRef"
            v-model="keyword"
            placeholder="搜索知识库名称、简介或标签..."
            clearable
            class="search-input"
            @keyup.enter="loadList"
            @clear="loadList"
          >
            <template #prefix>
              <Search :size="15" />
            </template>
            <template #suffix>
              <kbd class="kbd-hint">Ctrl+K</kbd>
            </template>
          </el-input>
        </div>

        <el-select
          v-model="categoryFilter"
          placeholder="全部学科分类"
          clearable
          class="category-select"
        >
          <el-option
            v-for="cat in existingCategories"
            :key="cat"
            :label="cat"
            :value="cat"
          />
        </el-select>

        <!-- 胶囊分段器 -->
        <div class="capsule-tabs" role="tablist">
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': archivedMode === 'active' }"
            @click="archivedMode = 'active'"
          >
            活跃
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': archivedMode === 'archived' }"
            @click="archivedMode = 'archived'"
          >
            已归档
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': archivedMode === 'all' }"
            @click="archivedMode = 'all'"
          >
            全部
          </button>
        </div>
      </div>

      <div class="toolbar-right">
        <el-select v-model="sortBy" class="sort-select">
          <el-option label="按最近修改" value="lastModifiedAt" />
          <el-option label="按创建时间" value="createdAt" />
          <el-option label="按名称排序" value="name" />
        </el-select>

        <div class="view-toggle">
          <button
            type="button"
            class="view-btn"
            :class="{ 'is-active': viewMode === 'card' }"
            title="卡片视图"
            @click="viewMode = 'card'"
          >
            <LayoutGrid :size="15" />
          </button>
          <button
            type="button"
            class="view-btn"
            :class="{ 'is-active': viewMode === 'list' }"
            title="列表视图"
            @click="viewMode = 'list'"
          >
            <List :size="15" />
          </button>
        </div>

        <button type="button" class="primary-gradient-btn" @click="openCreateDialog()">
          <Plus :size="15" />
          <span>新建知识库</span>
        </button>
      </div>
    </section>

    <!-- 空状态：高质感 3D 玻璃态书籍与拖拽建库区 -->
    <section v-if="!loading && items.length === 0" class="hero-empty-shell">
      <div
        class="hero-dropzone"
        :class="{ 'is-dragging': isHeroDragging }"
        @dragover.prevent="isHeroDragging = true"
        @dragleave.prevent="isHeroDragging = false"
        @drop.prevent="handleHeroDrop"
        @click="openCreateDialog()"
      >
        <div class="hero-illustration" aria-hidden="true">
          <!-- 悬浮文件类型微芯片（仅展示系统真实支持格式） -->
          <span class="float-chip chip-pdf">PDF</span>
          <span class="float-chip chip-word">W</span>
          <span class="float-chip chip-ppt">PPT</span>
          <span class="float-chip chip-md">M↓</span>
          <span class="float-chip chip-xlsx">XLS</span>
          <span class="float-chip chip-img">IMG</span>

          <!-- 3D 玻璃态矢量书籍 + AI 星芒 -->
          <div class="glass-book-stage">
            <div class="book-glow" />
            <svg viewBox="0 0 140 120" class="book-svg">
              <defs>
                <linearGradient id="kbBookCover" x1="0%" y1="0%" x2="100%" y2="100%">
                  <stop offset="0%" stop-color="#6084ff" />
                  <stop offset="55%" stop-color="#6d5dfc" />
                  <stop offset="100%" stop-color="#9b5cff" />
                </linearGradient>
                <linearGradient id="kbBookPages" x1="0%" y1="0%" x2="100%" y2="0%">
                  <stop offset="0%" stop-color="#e8eeff" />
                  <stop offset="100%" stop-color="#ffffff" />
                </linearGradient>
              </defs>
              <!-- 底层阴影 -->
              <ellipse cx="70" cy="105" rx="44" ry="8" fill="rgba(79,110,247,0.18)" />
              <!-- 书页侧厚度 -->
              <path d="M36 74 L68 92 L112 67 L112 78 L68 103 L36 85 Z" fill="url(#kbBookPages)" stroke="#c7d2fe" stroke-width="1.2" />
              <!-- 书脊与封面 -->
              <path d="M32 68 L74 44 L112 65 L68 90 Z" fill="url(#kbBookCover)" />
              <path d="M32 68 L32 82 L68 103 L68 90 Z" fill="#4755d6" />
              <!-- 封面内部玻璃光泽线条 -->
              <path d="M54 66 L74 55 L92 65 L72 76 Z" fill="rgba(255,255,255,0.22)" stroke="rgba(255,255,255,0.55)" stroke-width="1.2" />
              <!-- 悬浮四芒星 -->
              <path d="M104 20 L107 28 L115 31 L107 34 L104 42 L101 34 L93 31 L101 28 Z" fill="#7c4dff" opacity="0.88" />
              <circle cx="44" cy="36" r="3" fill="#60a5fa" opacity="0.85" />
            </svg>
          </div>
        </div>

        <h3 class="hero-title">将课程资料拖拽至此，或点击创建</h3>
        <p class="hero-subtitle">
          支持拖拽上传 PDF、Word、PPT、Excel、Markdown 及图片等 15 类课程原件，自动完成 SHA-256 去重与阶段 1 混合向量入库
        </p>

        <button type="button" class="primary-gradient-btn is-lg" @click.stop="openCreateDialog()">
          <Plus :size="16" />
          <span>创建第一个课程知识库</span>
        </button>
      </div>
    </section>

    <!-- 已有知识库：卡片视图 -->
    <section v-else-if="viewMode === 'card'" v-loading="loading" class="kb-card-grid">
      <article
        v-for="kb in items"
        :key="kb.id"
        class="kb-card"
        :class="{ 'is-archived': kb.archived }"
        @click="openDetail(kb)"
      >
        <div class="kb-card-top">
          <div class="kb-badges-row">
            <span v-if="kb.category" class="cat-pill">{{ kb.category }}</span>
            <span v-else class="cat-pill is-muted">未分类课程</span>
            <span v-if="kb.archived" class="arch-pill">已归档</span>
          </div>

          <div class="kb-quick-actions" @click.stop>
            <button type="button" class="mini-icon-btn" title="基于此库向 AI 提问" @click="jumpToAssistant(kb)">
              <MessageSquareText :size="14" />
            </button>
            <button v-if="kb.canManage" type="button" class="mini-icon-btn" title="编辑信息" @click="openEditDialog(kb)">
              <Pencil :size="14" />
            </button>
            <button
              v-if="kb.canManage"
              type="button"
              class="mini-icon-btn"
              :title="kb.archived ? '取消归档' : '归档'"
              @click="handleToggleArchive(kb)"
            >
              <ArchiveRestore v-if="kb.archived" :size="14" />
              <Archive v-else :size="14" />
            </button>
            <button v-if="kb.canDelete" type="button" class="mini-icon-btn is-danger" title="删除知识库" @click="handleDelete(kb)">
              <Trash2 :size="14" />
            </button>
          </div>
        </div>

        <h3 class="kb-name">{{ kb.name }}</h3>
        <p class="kb-desc">
          {{ kb.description || '点击进入管理原始资料、浏览自动提取的课程目录并发起带页码引用的 RAG 问答。' }}
        </p>

        <div v-if="kb.tags.length > 0" class="kb-tags-row">
          <span v-for="tag in kb.tags.slice(0, 4)" :key="tag" class="tag-pill">#{{ tag }}</span>
          <span v-if="kb.tags.length > 4" class="tag-pill">+{{ kb.tags.length - 4 }}</span>
        </div>

        <div class="kb-card-footer">
          <div class="kb-metrics">
            <span :title="`${kb.fileCount} 份文档`"><FileText :size="12" /> {{ kb.fileCount }} 文档</span>
            <span :title="`${kb.nodeCount} 个知识节点`"><BookOpen :size="12" /> {{ kb.nodeCount }} 节点</span>
            <span class="kb-size-meta">{{ formatSize(kb.totalSizeBytes) }}</span>
          </div>
          <div class="kb-audit" :title="`最近修改：${formatTime(kb.lastModifiedAt)}`">
            <Clock :size="12" />
            <span>{{ formatCompactTime(kb.lastModifiedAt) }}</span>
          </div>
        </div>
      </article>
    </section>

    <!-- 已有知识库：列表视图 -->
    <section v-else v-loading="loading" class="kb-table-shell">
      <el-table :data="items" style="width: 100%" @row-click="openDetail" row-class-name="clickable-row">
        <el-table-column label="知识库名称" min-width="240">
          <template #default="{ row }">
            <div class="table-name-cell">
              <span class="table-kb-icon"><FolderOpen :size="15" /></span>
              <div>
                <div class="table-kb-title">{{ row.name }}</div>
                <div class="table-kb-sub">{{ row.description || '—' }}</div>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="学科分类" width="130">
          <template #default="{ row }">
            <span v-if="row.category" class="cat-pill">{{ row.category }}</span>
            <span v-else class="muted-dash">—</span>
          </template>
        </el-table-column>

        <el-table-column label="资料 / 节点" width="160">
          <template #default="{ row }">
            <span class="table-metric">{{ row.fileCount }} 份 · {{ row.nodeCount }} 节点</span>
          </template>
        </el-table-column>

        <el-table-column label="存储占用" width="105">
          <template #default="{ row }">
            <span class="mono-text">{{ formatSize(row.totalSizeBytes) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="最近修改" width="185">
          <template #default="{ row }">
            <div class="table-audit">
              <span>{{ row.lastModifiedByName }}</span>
              <span class="table-time">{{ formatTime(row.lastModifiedAt) }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="210" align="right">
          <template #default="{ row }">
            <div @click.stop>
              <el-button link type="primary" @click="jumpToAssistant(row)">问答</el-button>
              <el-button v-if="row.canManage" link type="primary" @click="openEditDialog(row)">编辑</el-button>
              <el-button v-if="row.canManage" link @click="handleToggleArchive(row)">
                {{ row.archived ? '恢复' : '归档' }}
              </el-button>
              <el-button v-if="row.canDelete" link type="danger" @click="handleDelete(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- 底部：推荐示例 / 快速开始（真实一键导入建库并触发阶段 1 解析） -->
    <section class="starter-section">
      <div class="starter-header">
        <Lightbulb :size="16" class="starter-bulb" />
        <h3>推荐示例 / 快速开始</h3>
        <span class="starter-hint">点击「一键导入体验」将真实创建课程知识库、写入精编讲义并自动触发向量解析</span>
      </div>

      <div class="starter-grid">
        <article v-for="tpl in starterTemplates" :key="tpl.key" class="starter-card">
          <div class="starter-left">
            <span class="starter-badge" :class="`tone-${tpl.badgeTone}`">{{ tpl.badge }}</span>
            <h4 class="starter-title">{{ tpl.title }}</h4>
            <div class="starter-meta">
              <span><Sparkles :size="12" /> {{ tpl.metaLeft }}</span>
              <span><FileText :size="12" /> {{ tpl.metaRight }}</span>
            </div>
            <el-button
              size="small"
              class="starter-import-btn"
              :loading="importingKey === tpl.key"
              :disabled="importingKey !== null && importingKey !== tpl.key"
              @click="handleImportTemplate(tpl)"
            >
              一键导入体验
            </el-button>
          </div>

          <!-- 对应设计稿的迷你矢量预览缩略图 -->
          <div class="starter-preview" aria-hidden="true">
            <svg v-if="tpl.key === 'cn-core'" viewBox="0 0 120 88" class="preview-svg">
              <line x1="60" y1="44" x2="26" y2="22" stroke="#93c5fd" stroke-width="1.5" />
              <line x1="60" y1="44" x2="96" y2="22" stroke="#a5b4fc" stroke-width="1.5" />
              <line x1="60" y1="44" x2="26" y2="66" stroke="#93c5fd" stroke-width="1.5" />
              <line x1="60" y1="44" x2="96" y2="66" stroke="#c4b5fd" stroke-width="1.5" />
              <rect x="38" y="34" width="44" height="20" rx="10" fill="#4f6ef7" />
              <text x="60" y="47" text-anchor="middle" fill="#fff" font-size="7.5" font-weight="600">TCP / IP</text>
              <rect x="8" y="13" width="34" height="16" rx="5" fill="#eff6ff" stroke="#bfdbfe" />
              <text x="25" y="24" text-anchor="middle" fill="#3b82f6" font-size="6.5">三次握手</text>
              <rect x="78" y="13" width="34" height="16" rx="5" fill="#eef2ff" stroke="#c7d2fe" />
              <text x="95" y="24" text-anchor="middle" fill="#4f46e5" font-size="6.5">拥塞控制</text>
              <rect x="8" y="58" width="34" height="16" rx="5" fill="#eff6ff" stroke="#bfdbfe" />
              <text x="25" y="69" text-anchor="middle" fill="#3b82f6" font-size="6.5">路由协议</text>
              <rect x="78" y="58" width="34" height="16" rx="5" fill="#f5f3ff" stroke="#ddd6fe" />
              <text x="95" y="69" text-anchor="middle" fill="#7c3aed" font-size="6.5">子网划分</text>
            </svg>

            <div v-else-if="tpl.key === 'math-calculus'" class="formula-preview">
              <div class="fp-title">微积分公式切片</div>
              <div class="fp-math">∫<sub>a</sub><sup>b</sup> f(x)dx = F(b) - F(a)</div>
              <div class="fp-line">lim<sub>x→0</sub> sin(x)/x = 1</div>
              <div class="fp-line">f(b)-f(a) = f'(ξ)(b-a)</div>
            </div>

            <div v-else class="hierarchy-preview">
              <div class="hp-header">机器学习入门与实战</div>
              <div class="hp-item"><span class="hp-dot d1" />泛化与偏差-方差权衡</div>
              <div class="hp-item"><span class="hp-dot d2" />L1 / L2 正则化策略</div>
              <div class="hp-item"><span class="hp-dot d3" />神经网络与反向传播</div>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- 新建 / 编辑弹窗 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogMode === 'create' ? '新建课程知识库' : '编辑课程知识库'"
      width="500px"
    >
      <div v-if="pendingDropFiles.length > 0" class="drop-files-banner">
        <Sparkles :size="15" />
        <span>已附加 {{ pendingDropFiles.length }} 份待上传原件，创建完成后将自动上传并解析入库</span>
      </div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
        <el-form-item label="知识库名称" prop="name">
          <el-input v-model="form.name" placeholder="如：计算机网络（408 考研核心）" />
        </el-form-item>

        <el-form-item label="课程分类（可下拉选择或自定义）">
          <el-select
            v-model="form.category"
            filterable
            allow-create
            clearable
            default-first-option
            placeholder="选择或输入课程分类"
            style="width: 100%"
          >
            <el-option v-for="c in categoryPresets" :key="c" :label="c" :value="c" />
          </el-select>
        </el-form-item>

        <el-form-item label="课程标签">
          <div class="tag-editor">
            <div class="tag-input-row">
              <el-input
                v-model="tagInput"
                placeholder="输入标签后回车添加，如：408、期末复习"
                @keyup.enter.prevent="addTag"
              />
              <el-button @click="addTag">添加</el-button>
            </div>
            <div v-if="form.tags.length" class="tag-list-row">
              <el-tag
                v-for="tag in form.tags"
                :key="tag"
                closable
                size="small"
                @close="removeTag(tag)"
              >
                {{ tag }}
              </el-tag>
            </div>
          </div>
        </el-form-item>

        <el-form-item label="简介说明">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            placeholder="简要说明课程教材版本、范围或学习目标"
          />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSubmit">
          {{
            dialogMode === 'create'
              ? pendingDropFiles.length > 0
                ? '创建并上传解析'
                : '创建知识库'
              : '保存更改'
          }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.kb-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

/* 顶部一体化胶囊筛选条 */
.toolbar-shell {
  padding: 12px 16px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search-wrap {
  width: 280px;
}

.kbd-hint {
  font-family: var(--font-mono);
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 5px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}

.category-select {
  width: 146px;
}

.sort-select {
  width: 132px;
}

.capsule-tabs {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  gap: 2px;
}

.capsule-tab {
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  padding: 5px 14px;
  border-radius: 999px;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.capsule-tab:hover {
  color: var(--color-text);
}

.capsule-tab.is-active {
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  color: #ffffff;
  font-weight: 600;
  box-shadow: 0 2px 8px rgba(79, 110, 247, 0.28);
}

.view-toggle {
  display: inline-flex;
  padding: 3px;
  border: 1px solid var(--color-border);
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  gap: 2px;
}

.view-btn {
  width: 30px;
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.view-btn.is-active {
  background-color: var(--color-surface);
  color: var(--color-primary);
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.08);
}

.primary-gradient-btn {
  height: 36px;
  padding: 0 16px;
  border: none;
  border-radius: 10px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  box-shadow: 0 4px 14px rgba(79, 110, 247, 0.3);
  transition: transform var(--transition-fast), box-shadow var(--transition-fast), filter var(--transition-fast);
}

.primary-gradient-btn:hover {
  transform: translateY(-1px);
  box-shadow: 0 6px 18px rgba(79, 110, 247, 0.38);
  filter: brightness(1.04);
}

.primary-gradient-btn.is-lg {
  height: 42px;
  padding: 0 22px;
  border-radius: 12px;
  font-size: 14px;
}

/* 空状态：3D 玻璃态书籍拖放区 */
.hero-empty-shell {
  padding: 20px;
  border-radius: 20px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.04);
}

.hero-dropzone {
  padding: 46px 24px 42px;
  border-radius: 16px;
  border: 1.5px dashed rgba(99, 102, 241, 0.28);
  background: radial-gradient(circle at 50% 34%, rgba(99, 102, 241, 0.06) 0%, transparent 62%);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.hero-dropzone:hover,
.hero-dropzone.is-dragging {
  border-color: var(--color-primary);
  background: radial-gradient(circle at 50% 34%, rgba(79, 110, 247, 0.12) 0%, rgba(124, 77, 255, 0.04) 70%);
}

.hero-illustration {
  position: relative;
  width: 260px;
  height: 142px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 14px;
}

.glass-book-stage {
  position: relative;
  width: 142px;
  height: 122px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.book-glow {
  position: absolute;
  width: 112px;
  height: 112px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(99, 102, 241, 0.25) 0%, transparent 72%);
  filter: blur(8px);
}

.book-svg {
  position: relative;
  width: 138px;
  height: 118px;
  filter: drop-shadow(0 10px 18px rgba(79, 110, 247, 0.22));
  animation: floatBook 4.6s ease-in-out infinite;
}

@keyframes floatBook {
  0%, 100% {
    transform: translateY(0px);
  }
  50% {
    transform: translateY(-6px);
  }
}

.float-chip {
  position: absolute;
  padding: 4px 8px;
  border-radius: 8px;
  font-size: 10.5px;
  font-weight: 700;
  font-family: var(--font-mono);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 6px 16px rgba(15, 23, 42, 0.08);
  animation: floatChip 5.2s ease-in-out infinite;
}

.chip-pdf {
  top: 8px;
  left: 42px;
  color: #ef4444;
  border-color: rgba(239, 68, 68, 0.24);
  transform: rotate(-8deg);
}

.chip-word {
  top: 52px;
  left: 10px;
  color: #2563eb;
  border-color: rgba(37, 99, 235, 0.24);
  transform: rotate(-12deg);
  animation-delay: 0.6s;
}

.chip-ppt {
  bottom: 12px;
  left: 34px;
  color: #ea580c;
  border-color: rgba(234, 88, 12, 0.24);
  transform: rotate(7deg);
  animation-delay: 1.2s;
}

.chip-md {
  top: 6px;
  right: 40px;
  color: #0d9488;
  border-color: rgba(13, 148, 136, 0.24);
  transform: rotate(8deg);
  animation-delay: 0.4s;
}

.chip-xlsx {
  top: 50px;
  right: 8px;
  color: #16a34a;
  border-color: rgba(22, 163, 74, 0.24);
  transform: rotate(10deg);
  animation-delay: 1.0s;
}

.chip-img {
  bottom: 12px;
  right: 34px;
  color: #7c3aed;
  border-color: rgba(124, 58, 237, 0.24);
  transform: rotate(-7deg);
  animation-delay: 1.6s;
}

@keyframes floatChip {
  0%, 100% {
    margin-top: 0;
  }
  50% {
    margin-top: -5px;
  }
}

.hero-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--color-text);
}

.hero-subtitle {
  margin: 8px 0 22px;
  max-width: 560px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

/* 知识库卡片网格 */
.kb-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(310px, 1fr));
  gap: 16px;
}

.kb-card {
  padding: 18px 20px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition: transform var(--transition-fast), border-color var(--transition-fast), box-shadow var(--transition-fast);
}

.kb-card:hover {
  transform: translateY(-2px);
  border-color: rgba(79, 110, 247, 0.45);
  box-shadow: 0 10px 24px rgba(79, 110, 247, 0.1);
}

.kb-card.is-archived {
  opacity: 0.78;
}

.kb-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kb-badges-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.cat-pill {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  background-color: rgba(79, 110, 247, 0.1);
  color: var(--color-primary);
}

.cat-pill.is-muted {
  background-color: var(--color-surface-soft);
  color: var(--color-text-muted);
}

.arch-pill {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  color: var(--color-text-muted);
  border: 1px solid var(--color-border);
}

.kb-quick-actions {
  display: flex;
  align-items: center;
  gap: 3px;
}

.mini-icon-btn {
  width: 28px;
  height: 28px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.mini-icon-btn:hover {
  background-color: var(--color-surface-soft);
  color: var(--color-primary);
}

.mini-icon-btn.is-danger:hover {
  color: var(--color-danger);
}

.kb-name {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text);
  line-height: 1.4;
}

.kb-desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.55;
  color: var(--color-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 40px;
}

.kb-tags-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.tag-pill {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 6px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.kb-card-footer {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  color: var(--color-text-muted);
  white-space: nowrap;
}

.kb-metrics {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  overflow: hidden;
}

.kb-metrics span,
.kb-audit {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
  flex-shrink: 0;
}

.kb-metrics span svg,
.kb-audit svg {
  flex-shrink: 0;
}

.kb-size-meta {
  font-family: var(--font-mono);
}

.kb-audit {
  font-family: var(--font-mono);
  font-size: 11.5px;
}

/* 列表视图 */
.kb-table-shell {
  padding: 8px 14px 12px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);
}

.table-name-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.table-kb-icon {
  width: 32px;
  height: 32px;
  border-radius: 9px;
  background-color: rgba(79, 110, 247, 0.1);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.table-kb-title {
  font-weight: 600;
  color: var(--color-text);
}

.table-kb-sub {
  font-size: 12px;
  color: var(--color-text-muted);
  max-width: 300px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.table-metric,
.mono-text {
  font-family: var(--font-mono);
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.table-audit {
  display: flex;
  flex-direction: column;
  font-size: 12.5px;
}

.table-time {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.muted-dash {
  color: var(--color-text-muted);
}

/* 推荐示例 / 快速开始区块 */
.starter-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 4px;
}

.starter-header {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.starter-bulb {
  color: #f59e0b;
}

.starter-header h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text);
}

.starter-hint {
  font-size: 12px;
  color: var(--color-text-muted);
}

.starter-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

.starter-card {
  padding: 16px 18px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: stretch;
  justify-content: space-between;
  gap: 14px;
  transition: transform var(--transition-fast), border-color var(--transition-fast), box-shadow var(--transition-fast);
}

.starter-card:hover {
  transform: translateY(-2px);
  border-color: rgba(99, 102, 241, 0.38);
  box-shadow: 0 10px 24px rgba(79, 110, 247, 0.08);
}

.starter-left {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.starter-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
}

.starter-badge.tone-blue {
  background-color: rgba(59, 130, 246, 0.12);
  color: #2563eb;
}

.starter-badge.tone-indigo {
  background-color: rgba(79, 70, 229, 0.12);
  color: #4f46e5;
}

.starter-badge.tone-purple {
  background-color: rgba(124, 58, 237, 0.12);
  color: #7c3aed;
}

.kb-page.is-dark .starter-badge.tone-blue {
  color: #93c5fd;
}

.kb-page.is-dark .starter-badge.tone-indigo {
  color: #a5b4fc;
}

.kb-page.is-dark .starter-badge.tone-purple {
  color: #c4b5fd;
}

.starter-title {
  margin: 0;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--color-text);
  line-height: 1.35;
}

.starter-meta {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.starter-meta span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.starter-import-btn {
  margin-top: auto;
  border-radius: 8px;
}

.starter-preview {
  width: 124px;
  flex-shrink: 0;
  border-radius: 12px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  padding: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.preview-svg {
  width: 100%;
  height: 86px;
}

.formula-preview,
.hierarchy-preview {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 10px;
}

.fp-title,
.hp-header {
  font-weight: 700;
  font-size: 10.5px;
  color: var(--color-text);
  border-bottom: 1px dashed var(--color-border);
  padding-bottom: 4px;
}

.fp-math {
  font-family: var(--font-mono);
  font-size: 9.5px;
  color: var(--color-primary);
  font-weight: 600;
}

.fp-line {
  font-family: var(--font-mono);
  font-size: 9px;
  color: var(--color-text-secondary);
}

.hp-item {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 9.5px;
  color: var(--color-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.hp-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
}

.hp-dot.d1 {
  background-color: #6366f1;
}

.hp-dot.d2 {
  background-color: #8b5cf6;
}

.hp-dot.d3 {
  background-color: #3b82f6;
}

/* 弹窗样式 */
.drop-files-banner {
  margin-bottom: 14px;
  padding: 10px 12px;
  border-radius: 10px;
  background-color: rgba(79, 110, 247, 0.1);
  border: 1px solid rgba(79, 110, 247, 0.25);
  color: var(--color-primary);
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  font-weight: 500;
}

.tag-editor {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tag-input-row {
  display: flex;
  gap: 8px;
}

.tag-list-row {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

:deep(.clickable-row) {
  cursor: pointer;
}

@media (max-width: 1180px) {
  .starter-grid {
    grid-template-columns: 1fr;
  }
}
</style>
