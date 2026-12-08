<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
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
  List,
  Pencil,
  Plus,
  Search,
  Trash2,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  createKnowledgeBase,
  deleteKnowledgeBase,
  fetchKnowledgeBases,
  toggleKnowledgeBaseArchive,
  updateKnowledgeBase,
  type KnowledgeBaseItem,
} from '@/services/knowledge'

const router = useRouter()

const loading = ref(false)
const items = ref<KnowledgeBaseItem[]>([])
const viewMode = ref<'card' | 'list'>('card')
const keyword = ref('')
const categoryFilter = ref('')
const archivedMode = ref<'active' | 'archived' | 'all'>('active')
const sortBy = ref<'lastModifiedAt' | 'createdAt' | 'name'>('lastModifiedAt')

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

const categoryPresets = ['计算机科学', '数学与统计', '外语备考', '专业核心课', '考研政治/综合', '其他课程']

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

function openCreateDialog() {
  dialogMode.value = 'create'
  editingId.value = null
  form.name = ''
  form.category = ''
  form.description = ''
  form.tags = []
  tagInput.value = ''
  dialogVisible.value = true
}

function openEditDialog(item: KnowledgeBaseItem) {
  dialogMode.value = 'edit'
  editingId.value = item.id
  form.name = item.name
  form.category = item.category || ''
  form.description = item.description || ''
  form.tags = [...(item.tags || [])]
  tagInput.value = ''
  dialogVisible.value = true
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
      await createKnowledgeBase(payload)
      ElMessage.success('课程知识库已创建')
    } else if (editingId.value) {
      await updateKnowledgeBase(editingId.value, payload)
      ElMessage.success('知识库信息已更新')
    }
    dialogVisible.value = false
    await loadList()
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存知识库失败'))
  } finally {
    saving.value = false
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

watch([categoryFilter, archivedMode, sortBy], () => {
  void loadList()
})

onMounted(() => {
  void loadList()
})
</script>

<template>
  <div class="kb-page">
    <!-- 顶部工具栏 -->
    <section class="toolbar-card">
      <div class="toolbar-left">
        <el-input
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
        </el-input>

        <el-select
          v-model="categoryFilter"
          placeholder="全部分类"
          clearable
          style="width: 145px"
        >
          <el-option
            v-for="cat in existingCategories"
            :key="cat"
            :label="cat"
            :value="cat"
          />
        </el-select>

        <el-radio-group v-model="archivedMode" size="default">
          <el-radio-button value="active">活跃</el-radio-button>
          <el-radio-button value="archived">已归档</el-radio-button>
          <el-radio-button value="all">全部</el-radio-button>
        </el-radio-group>
      </div>

      <div class="toolbar-right">
        <el-select v-model="sortBy" style="width: 138px">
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
            <LayoutGrid :size="16" />
          </button>
          <button
            type="button"
            class="view-btn"
            :class="{ 'is-active': viewMode === 'list' }"
            title="列表视图"
            @click="viewMode = 'list'"
          >
            <List :size="16" />
          </button>
        </div>

        <el-button type="primary" @click="openCreateDialog">
          <Plus :size="15" style="margin-right: 4px" />
          新建知识库
        </el-button>
      </div>
    </section>

    <!-- 空状态 -->
    <section v-if="!loading && items.length === 0" class="empty-card">
      <div class="empty-icon">
        <BookOpen :size="30" />
      </div>
      <h3>还没有匹配的课程知识库</h3>
      <p>按课程或考试科目创建知识库，支持拖拽上传 PDF、Word、PPT、Excel、Markdown 及图片原件永久留存。</p>
      <el-button type="primary" @click="openCreateDialog">
        <Plus :size="15" style="margin-right: 4px" />
        创建第一个课程知识库
      </el-button>
    </section>

    <!-- 卡片视图 -->
    <section v-else-if="viewMode === 'card'" v-loading="loading" class="kb-card-grid">
      <article
        v-for="kb in items"
        :key="kb.id"
        class="kb-card"
        :class="{ 'is-archived': kb.archived }"
        @click="openDetail(kb)"
      >
        <div class="kb-card-accent" />
        <div class="kb-card-body">
          <div class="kb-card-head">
            <div class="kb-title-wrap">
              <h3 class="kb-name">{{ kb.name }}</h3>
              <div class="kb-badges">
                <el-tag v-if="kb.category" size="small" effect="plain">{{ kb.category }}</el-tag>
                <el-tag v-if="kb.archived" size="small" type="info">已归档</el-tag>
              </div>
            </div>
            <div class="kb-actions" @click.stop>
              <button type="button" class="icon-btn" title="编辑" @click="openEditDialog(kb)">
                <Pencil :size="14" />
              </button>
              <button
                type="button"
                class="icon-btn"
                :title="kb.archived ? '取消归档' : '归档'"
                @click="handleToggleArchive(kb)"
              >
                <ArchiveRestore v-if="kb.archived" :size="14" />
                <Archive v-else :size="14" />
              </button>
              <button
                type="button"
                class="icon-btn is-danger"
                title="删除"
                @click="handleDelete(kb)"
              >
                <Trash2 :size="14" />
              </button>
            </div>
          </div>

          <p class="kb-desc">{{ kb.description || '暂无简介，点击进入上传课程原件与整理资料。' }}</p>

          <div v-if="kb.tags?.length" class="kb-tags">
            <span v-for="tag in kb.tags" :key="tag" class="tag-chip">#{{ tag }}</span>
          </div>

          <div class="kb-card-footer">
            <span class="meta-chip">
              <FileText :size="13" />
              {{ kb.fileCount }} 份原件 · {{ formatSize(kb.totalSizeBytes) }}
            </span>
            <span class="meta-chip">
              <Clock :size="13" />
              {{ kb.lastModifiedByName }} · {{ formatTime(kb.lastModifiedAt) }}
            </span>
          </div>
        </div>
      </article>
    </section>

    <!-- 列表视图 -->
    <section v-else class="table-card">
      <el-table :data="items" v-loading="loading" style="width: 100%" @row-click="openDetail">
        <el-table-column label="知识库名称" min-width="230">
          <template #default="{ row }">
            <div class="table-name-cell">
              <FolderOpen :size="16" class="folder-icon" />
              <div>
                <div class="table-kb-title">
                  <span>{{ row.name }}</span>
                  <el-tag v-if="row.archived" size="small" type="info">已归档</el-tag>
                </div>
                <div class="table-kb-sub">{{ row.description || '暂无简介' }}</div>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="分类 / 标签" min-width="180">
          <template #default="{ row }">
            <div class="table-tags-wrap">
              <el-tag v-if="row.category" size="small" effect="plain">{{ row.category }}</el-tag>
              <span v-for="tag in row.tags.slice(0, 3)" :key="tag" class="tag-chip">#{{ tag }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="原件规模" width="150">
          <template #default="{ row }">
            {{ row.fileCount }} 份 / {{ formatSize(row.totalSizeBytes) }}
          </template>
        </el-table-column>

        <el-table-column label="最近修改" width="210">
          <template #default="{ row }">
            <div class="audit-cell">
              <span>{{ row.lastModifiedByName }}</span>
              <span class="audit-time">{{ formatTime(row.lastModifiedAt) }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="175" align="right">
          <template #default="{ row }">
            <div @click.stop>
              <el-button link type="primary" @click="openDetail(row)">管理原件</el-button>
              <el-button link @click="openEditDialog(row)">编辑</el-button>
              <el-button link @click="handleToggleArchive(row)">
                {{ row.archived ? '恢复' : '归档' }}
              </el-button>
              <el-button link type="danger" @click="handleDelete(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- 新建 / 编辑弹窗 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogMode === 'create' ? '新建课程知识库' : '编辑课程知识库'"
      width="500px"
    >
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
          {{ dialogMode === 'create' ? '创建' : '保存更改' }}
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

.toolbar-card {
  padding: 16px 20px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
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

.search-input {
  width: 260px;
}

.view-toggle {
  display: inline-flex;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  overflow: hidden;
}

.view-btn {
  width: 34px;
  height: 32px;
  border: none;
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.view-btn.is-active {
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
}

.empty-card {
  padding: 64px 24px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px dashed var(--color-border);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 10px;
}

.empty-icon {
  width: 60px;
  height: 60px;
  border-radius: 16px;
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
}

.empty-card h3 {
  margin: 0;
  color: var(--color-text);
}

.empty-card p {
  margin: 0 0 8px;
  max-width: 480px;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.kb-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 16px;
}

.kb-card {
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
  overflow: hidden;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  transition: transform var(--transition-fast), border-color var(--transition-fast),
    box-shadow var(--transition-fast);
}

.kb-card:hover {
  transform: translateY(-2px);
  border-color: var(--color-primary);
  box-shadow: var(--shadow-popover);
}

.kb-card.is-archived {
  opacity: 0.8;
}

.kb-card-accent {
  height: 4px;
  background: linear-gradient(90deg, var(--color-primary), var(--color-accent));
}

.kb-card-body {
  padding: 18px 20px 16px;
  display: flex;
  flex-direction: column;
  flex: 1;
  gap: 12px;
}

.kb-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.kb-title-wrap {
  min-width: 0;
}

.kb-name {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text);
  word-break: break-word;
}

.kb-badges {
  margin-top: 6px;
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.kb-actions {
  display: inline-flex;
  gap: 4px;
  flex-shrink: 0;
}

.icon-btn {
  width: 28px;
  height: 28px;
  border-radius: 6px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.icon-btn:hover {
  background-color: var(--color-hover);
  color: var(--color-primary);
}

.icon-btn.is-danger:hover {
  color: var(--color-danger);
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

.kb-tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.tag-chip {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.kb-card-footer {
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.meta-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.table-card {
  padding: 16px 20px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.table-name-cell {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  cursor: pointer;
}

.folder-icon {
  color: var(--color-primary);
  margin-top: 3px;
  flex-shrink: 0;
}

.table-kb-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  color: var(--color-text);
}

.table-kb-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.table-tags-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.audit-cell {
  display: flex;
  flex-direction: column;
  font-size: 12.5px;
}

.audit-time {
  color: var(--color-text-muted);
  font-size: 11.5px;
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
</style>
