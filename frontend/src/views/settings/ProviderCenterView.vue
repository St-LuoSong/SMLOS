<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Activity,
  CheckCircle2,
  Cpu,
  KeyRound,
  Play,
  Plus,
  RefreshCw,
  Shield,
  Star,
  Trash2,
  XCircle,
} from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth'
import { extractApiError } from '@/services/http'
import {
  createProvider,
  deleteProvider,
  fetchCallLogs,
  fetchProviders,
  fetchQuotaSummary,
  setDefaultProvider,
  testProviderConnection,
  toggleProvider,
  updateProvider,
  type AiCallLogItem,
  type ModelCapability,
  type ProviderItem,
  type ProviderScope,
  type ProviderType,
  type QuotaSummary,
} from '@/services/providers'

const authStore = useAuthStore()

const activeTab = ref<'user' | 'system' | 'logs'>('user')
const capabilityFilter = ref<ModelCapability | ''>('')
const loadingProviders = ref(false)
const loadingLogs = ref(false)
const testingId = ref<string | null>(null)

const providers = ref<ProviderItem[]>([])
const quotaSummary = ref<QuotaSummary | null>(null)
const callLogs = ref<AiCallLogItem[]>([])
const logScopeFilter = ref<ProviderScope | ''>('')
const logAllUsers = ref(false)

// 新增 / 编辑弹窗
const dialogVisible = ref(false)
const dialogMode = ref<'create' | 'edit'>('create')
const editingId = ref<string | null>(null)
const savingForm = ref(false)
const formRef = ref<FormInstance>()

const form = reactive({
  scope: 'USER' as ProviderScope,
  name: '',
  providerType: 'openai_compatible' as ProviderType,
  baseUrl: 'https://api.openai.com/v1',
  apiKey: '',
  modelName: '',
  modelCapability: 'CHAT' as ModelCapability,
  supportsReasoningEffort: false,
  isDefault: false,
  dailyTokenSoftLimit: null as number | null,
  monthlyTokenSoftLimit: null as number | null,
  enabled: true,
})

const providerTypeOptions: { value: ProviderType; label: string; defaultUrl: string; sampleModel: string }[] = [
  { value: 'openai', label: 'OpenAI', defaultUrl: 'https://api.openai.com/v1', sampleModel: 'gpt-4o-mini' },
  { value: 'deepseek', label: 'DeepSeek', defaultUrl: 'https://api.deepseek.com/v1', sampleModel: 'deepseek-chat' },
  { value: 'anthropic', label: 'Anthropic Claude', defaultUrl: 'https://api.anthropic.com', sampleModel: 'claude-3-7-sonnet-20250219' },
  { value: 'gemini', label: 'Google Gemini', defaultUrl: 'https://generativelanguage.googleapis.com', sampleModel: 'gemini-2.5-flash' },
  { value: 'ollama', label: 'Ollama 本地模型', defaultUrl: 'http://host.docker.internal:11434', sampleModel: 'qwen2.5:7b' },
  { value: 'openai_compatible', label: 'OpenAI 兼容网关（SiliconFlow / vLLM / OneAPI）', defaultUrl: 'https://api.siliconflow.cn/v1', sampleModel: 'Qwen/Qwen2.5-72B-Instruct' },
  { value: 'cohere', label: 'Cohere (Reranker)', defaultUrl: 'https://api.cohere.ai', sampleModel: 'rerank-v3.5' },
  { value: 'jina_ai', label: 'Jina AI (Embedding / Reranker)', defaultUrl: 'https://api.jina.ai/v1', sampleModel: 'jina-reranker-v2-base-multilingual' },
]

const capabilityOptions: { value: ModelCapability; label: string }[] = [
  { value: 'CHAT', label: '对话 Chat' },
  { value: 'REASONING', label: '深度思考 Reasoning' },
  { value: 'EMBEDDING', label: '向量化 Embedding' },
  { value: 'RERANKER', label: '精排 Reranker' },
  { value: 'VISION', label: '视觉识别 Vision / OCR' },
]

const userProviders = computed(() =>
  providers.value.filter(
    (p) => p.scope === 'USER' && (!capabilityFilter.value || p.modelCapability === capabilityFilter.value),
  ),
)

const systemProviders = computed(() =>
  providers.value.filter(
    (p) => p.scope === 'SYSTEM' && (!capabilityFilter.value || p.modelCapability === capabilityFilter.value),
  ),
)

const formRules = computed<FormRules>(() => ({
  name: [{ required: true, message: '请填写展示名称', trigger: 'blur' }],
  baseUrl: [{ required: true, message: '请填写 API Base URL', trigger: 'blur' }],
  modelName: [{ required: true, message: '请填写模型标识', trigger: 'blur' }],
  apiKey:
    dialogMode.value === 'create' && form.providerType !== 'ollama'
      ? [{ required: true, message: '非本地 Ollama 模型必须填写 API Key', trigger: 'blur' }]
      : [],
}))

function formatTokens(val: number | null | undefined): string {
  if (val == null) return '不限'
  return val.toLocaleString()
}

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 19)
}

function capabilityLabel(cap: ModelCapability): string {
  return capabilityOptions.find((c) => c.value === cap)?.label || cap
}

function providerTypeLabel(type: ProviderType): string {
  return providerTypeOptions.find((t) => t.value === type)?.label || type
}

function handleProviderTypeChange(nextType: ProviderType) {
  const preset = providerTypeOptions.find((t) => t.value === nextType)
  if (!preset) return

  const trimmedUrl = form.baseUrl.trim()
  const isKnownPresetUrl =
    !trimmedUrl || providerTypeOptions.some((opt) => opt.defaultUrl === trimmedUrl)

  if (dialogMode.value === 'create' || isKnownPresetUrl) {
    form.baseUrl = preset.defaultUrl
  }
  if (dialogMode.value === 'create' && !form.modelName.trim()) {
    form.modelName = preset.sampleModel
  }
}

async function loadAllData() {
  loadingProviders.value = true
  try {
    const [list, summary] = await Promise.all([fetchProviders(), fetchQuotaSummary()])
    providers.value = list
    quotaSummary.value = summary
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载 AI 模型配置失败'))
  } finally {
    loadingProviders.value = false
  }
}

async function loadCallLogs() {
  loadingLogs.value = true
  try {
    callLogs.value = await fetchCallLogs({
      scope: logScopeFilter.value || undefined,
      allUsers: authStore.isAdmin && logAllUsers.value,
      limit: 50,
    })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载调用监控日志失败'))
  } finally {
    loadingLogs.value = false
  }
}

function openCreateDialog(scope: ProviderScope) {
  dialogMode.value = 'create'
  editingId.value = null
  form.scope = scope
  form.name = ''
  form.providerType = 'openai_compatible'
  form.baseUrl = 'https://api.openai.com/v1'
  form.apiKey = ''
  form.modelName = ''
  form.modelCapability = 'CHAT'
  form.supportsReasoningEffort = false
  form.isDefault = false
  form.dailyTokenSoftLimit = scope === 'SYSTEM' ? 100000 : null
  form.monthlyTokenSoftLimit = scope === 'SYSTEM' ? 2000000 : null
  form.enabled = true
  dialogVisible.value = true
}

function openEditDialog(item: ProviderItem) {
  dialogMode.value = 'edit'
  editingId.value = item.id
  form.scope = item.scope
  form.name = item.name
  form.providerType = item.providerType
  form.baseUrl = item.baseUrl
  form.apiKey = ''
  form.modelName = item.modelName
  form.modelCapability = item.modelCapability
  form.supportsReasoningEffort = item.supportsReasoningEffort
  form.isDefault = item.isDefault
  form.dailyTokenSoftLimit = item.dailyTokenSoftLimit
  form.monthlyTokenSoftLimit = item.monthlyTokenSoftLimit
  form.enabled = item.enabled
  dialogVisible.value = true
}

async function handleSubmitForm() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  savingForm.value = true
  try {
    if (dialogMode.value === 'create') {
      await createProvider({
        scope: form.scope,
        name: form.name.trim(),
        providerType: form.providerType,
        baseUrl: form.baseUrl.trim(),
        apiKey: form.apiKey.trim() || undefined,
        modelName: form.modelName.trim(),
        modelCapability: form.modelCapability,
        supportsReasoningEffort: form.supportsReasoningEffort,
        isDefault: form.isDefault,
        dailyTokenSoftLimit: form.scope === 'SYSTEM' ? form.dailyTokenSoftLimit : null,
        monthlyTokenSoftLimit: form.scope === 'SYSTEM' ? form.monthlyTokenSoftLimit : null,
        enabled: form.enabled,
      })
      ElMessage.success('AI 模型配置已加密保存')
    } else if (editingId.value) {
      await updateProvider(editingId.value, {
        name: form.name.trim(),
        providerType: form.providerType,
        baseUrl: form.baseUrl.trim(),
        apiKey: form.apiKey.trim() || undefined,
        modelName: form.modelName.trim(),
        modelCapability: form.modelCapability,
        supportsReasoningEffort: form.supportsReasoningEffort,
        isDefault: form.isDefault,
        dailyTokenSoftLimit: form.scope === 'SYSTEM' ? form.dailyTokenSoftLimit : null,
        monthlyTokenSoftLimit: form.scope === 'SYSTEM' ? form.monthlyTokenSoftLimit : null,
        enabled: form.enabled,
      })
      ElMessage.success('AI 模型配置已更新')
    }
    dialogVisible.value = false
    await loadAllData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存模型配置失败'))
  } finally {
    savingForm.value = false
  }
}

async function handleTestConnection(item: ProviderItem) {
  testingId.value = item.id
  try {
    const res = await testProviderConnection(item.id)
    if (res.success) {
      ElMessage.success(
        `连通成功（${res.latencyMs}ms，Token: ${res.totalTokens}）· ${res.responsePreview || 'OK'}`,
      )
    } else {
      ElMessage.error(`连通失败（${res.latencyMs}ms）：${res.errorMessage || '请检查配置'}`)
    }
    await loadAllData()
    if (activeTab.value === 'logs') {
      await loadCallLogs()
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '连接测试失败'))
  } finally {
    testingId.value = null
  }
}

async function handleToggle(item: ProviderItem) {
  try {
    await toggleProvider(item.id)
    ElMessage.success(item.enabled ? '已禁用该模型' : '已启用该模型')
    await loadAllData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '切换状态失败'))
  }
}

async function handleSetDefault(item: ProviderItem) {
  try {
    await setDefaultProvider(item.id)
    ElMessage.success(`已设为 ${capabilityLabel(item.modelCapability)} 默认模型`)
    await loadAllData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '设置默认模型失败'))
  }
}

async function handleDelete(item: ProviderItem) {
  try {
    await ElMessageBox.confirm(`确认删除模型配置「${item.name}」吗？`, '删除模型配置', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }

  try {
    await deleteProvider(item.id)
    ElMessage.success('已删除模型配置')
    await loadAllData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '删除模型配置失败'))
  }
}

watch(activeTab, (tab) => {
  if (tab === 'logs') {
    void loadCallLogs()
  }
})

watch([logScopeFilter, logAllUsers], () => {
  if (activeTab.value === 'logs') {
    void loadCallLogs()
  }
})

onMounted(() => {
  void loadAllData()
})
</script>

<template>
  <div class="provider-page">
    <!-- 顶部概览卡片 -->
    <section class="summary-grid">
      <div class="summary-card">
        <div class="summary-head">
          <KeyRound :size="16" class="icon-primary" />
          <span>个人私有模型（BYOK）</span>
        </div>
        <div class="summary-value">{{ quotaSummary?.personalProviderCount ?? 0 }}</div>
        <div class="summary-sub">
          今日消耗 {{ formatTokens(quotaSummary?.userDailyUsedTokens ?? 0) }} · 本月
          {{ formatTokens(quotaSummary?.userMonthlyUsedTokens ?? 0) }} Tokens
        </div>
      </div>

      <div class="summary-card">
        <div class="summary-head">
          <Shield :size="16" class="icon-accent" />
          <span>平台共享模型（SYSTEM）</span>
        </div>
        <div class="summary-value">{{ quotaSummary?.systemProviders.length ?? 0 }}</div>
        <div class="summary-sub">
          今日消耗 {{ formatTokens(quotaSummary?.systemDailyUsedTokens ?? 0) }} · 本月
          {{ formatTokens(quotaSummary?.systemMonthlyUsedTokens ?? 0) }} Tokens
        </div>
      </div>

      <div class="summary-card">
        <div class="summary-head">
          <Cpu :size="16" class="icon-cyan" />
          <span>网关架构状态</span>
        </div>
        <div class="summary-value gateway-label">LiteLLM Proxy</div>
        <div class="summary-sub">AES-256-GCM 密文落库 · 动态无状态路由（ADR-011）</div>
      </div>
    </section>

    <!-- 软限额超限提醒 -->
    <el-alert
      v-if="quotaSummary?.anySystemLimitExceeded"
      type="warning"
      show-icon
      :closable="false"
      class="quota-banner"
    >
      <template #title>
        <div class="quota-banner-content">
          <span>
            您有平台共享模型已触发每日或每月 Token 软限额。可随时在下方添加并切换为个人私有 API Key 继续使用。
          </span>
          <el-button type="primary" size="small" @click="openCreateDialog('USER')">
            添加个人私有 Key
          </el-button>
        </div>
      </template>
    </el-alert>

    <!-- 主工作面板 -->
    <section class="main-panel">
      <div class="panel-toolbar">
        <el-radio-group v-model="capabilityFilter" size="small">
          <el-radio-button value="">全部能力</el-radio-button>
          <el-radio-button
            v-for="cap in capabilityOptions"
            :key="cap.value"
            :value="cap.value"
          >
            {{ cap.value }}
          </el-radio-button>
        </el-radio-group>

        <div class="toolbar-actions">
          <el-button size="small" :loading="loadingProviders" @click="loadAllData">
            <RefreshCw :size="13" style="margin-right: 4px" />
            刷新
          </el-button>
          <el-button type="primary" size="small" @click="openCreateDialog('USER')">
            <Plus :size="14" style="margin-right: 4px" />
            新增个人模型
          </el-button>
          <el-button
            v-if="authStore.isAdmin"
            type="success"
            plain
            size="small"
            @click="openCreateDialog('SYSTEM')"
          >
            <Shield :size="14" style="margin-right: 4px" />
            新增平台共享模型
          </el-button>
        </div>
      </div>

      <el-tabs v-model="activeTab">
        <!-- Tab 1: 个人私有模型 -->
        <el-tab-pane :label="`个人私有模型 (${userProviders.length})`" name="user">
          <el-table :data="userProviders" v-loading="loadingProviders" style="width: 100%">
            <el-table-column label="名称与模型" min-width="210">
              <template #default="{ row }">
                <div class="model-cell">
                  <div class="model-title">
                    <span>{{ row.name }}</span>
                    <el-tag v-if="row.isDefault" type="success" size="small">默认</el-tag>
                    <el-tag v-if="!row.enabled" type="info" size="small">已禁用</el-tag>
                  </div>
                  <div class="model-sub">
                    <code>{{ row.modelName }}</code>
                    <span class="dot">·</span>
                    <span>{{ providerTypeLabel(row.providerType) }}</span>
                  </div>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="能力类型" width="125">
              <template #default="{ row }">
                <el-tag size="small" effect="plain">{{ row.modelCapability }}</el-tag>
              </template>
            </el-table-column>

            <el-table-column label="API Key（脱敏）" width="150">
              <template #default="{ row }">
                <code class="mono-pill">{{ row.apiKeyMasked }}</code>
              </template>
            </el-table-column>

            <el-table-column label="连通状态" width="130">
              <template #default="{ row }">
                <span v-if="row.lastTestStatus === 'SUCCESS'" class="status-tag is-ok">
                  <CheckCircle2 :size="14" />
                  已连通
                </span>
                <span v-else-if="row.lastTestStatus === 'FAILED'" class="status-tag is-fail">
                  <XCircle :size="14" />
                  连接失败
                </span>
                <span v-else class="status-tag is-idle">未测试</span>
              </template>
            </el-table-column>

            <el-table-column label="操作" width="250" align="right">
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  :loading="testingId === row.id"
                  @click="handleTestConnection(row)"
                >
                  <Play :size="13" style="margin-right: 3px" />
                  测试
                </el-button>
                <el-button
                  v-if="!row.isDefault"
                  link
                  type="success"
                  @click="handleSetDefault(row)"
                >
                  <Star :size="13" style="margin-right: 2px" />
                  设默认
                </el-button>
                <el-button link @click="openEditDialog(row)">编辑</el-button>
                <el-button link @click="handleToggle(row)">
                  {{ row.enabled ? '禁用' : '启用' }}
                </el-button>
                <el-button link type="danger" @click="handleDelete(row)">
                  <Trash2 :size="13" />
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- Tab 2: 平台共享模型 -->
        <el-tab-pane :label="`平台共享模型 (${systemProviders.length})`" name="system">
          <el-table :data="systemProviders" v-loading="loadingProviders" style="width: 100%">
            <el-table-column label="名称与模型" min-width="210">
              <template #default="{ row }">
                <div class="model-cell">
                  <div class="model-title">
                    <span>{{ row.name }}</span>
                    <el-tag v-if="row.isDefault" type="success" size="small">默认</el-tag>
                    <el-tag v-if="!row.enabled" type="info" size="small">已禁用</el-tag>
                  </div>
                  <div class="model-sub">
                    <code>{{ row.modelName }}</code>
                    <span class="dot">·</span>
                    <span>{{ providerTypeLabel(row.providerType) }}</span>
                  </div>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="能力类型" width="120">
              <template #default="{ row }">
                <el-tag size="small" effect="plain">{{ row.modelCapability }}</el-tag>
              </template>
            </el-table-column>

            <el-table-column label="每用户日 / 月软限额" min-width="180">
              <template #default="{ row }">
                <div class="quota-text">
                  <span>日：{{ formatTokens(row.dailyTokenSoftLimit) }}</span>
                  <span>月：{{ formatTokens(row.monthlyTokenSoftLimit) }}</span>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="连通状态" width="120">
              <template #default="{ row }">
                <span v-if="row.lastTestStatus === 'SUCCESS'" class="status-tag is-ok">
                  <CheckCircle2 :size="14" />
                  已连通
                </span>
                <span v-else-if="row.lastTestStatus === 'FAILED'" class="status-tag is-fail">
                  <XCircle :size="14" />
                  连接失败
                </span>
                <span v-else class="status-tag is-idle">未测试</span>
              </template>
            </el-table-column>

            <el-table-column label="操作" width="250" align="right">
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  :loading="testingId === row.id"
                  @click="handleTestConnection(row)"
                >
                  <Play :size="13" style="margin-right: 3px" />
                  测试
                </el-button>
                <template v-if="row.editable">
                  <el-button
                    v-if="!row.isDefault"
                    link
                    type="success"
                    @click="handleSetDefault(row)"
                  >
                    设默认
                  </el-button>
                  <el-button link @click="openEditDialog(row)">编辑</el-button>
                  <el-button link @click="handleToggle(row)">
                    {{ row.enabled ? '禁用' : '启用' }}
                  </el-button>
                  <el-button link type="danger" @click="handleDelete(row)">
                    <Trash2 :size="13" />
                  </el-button>
                </template>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- Tab 3: 调用监控日志 -->
        <el-tab-pane label="调用监控日志" name="logs">
          <div class="logs-toolbar">
            <el-radio-group v-model="logScopeFilter" size="small">
              <el-radio-button value="">全部作用域</el-radio-button>
              <el-radio-button value="USER">个人私有</el-radio-button>
              <el-radio-button value="SYSTEM">平台共享</el-radio-button>
            </el-radio-group>

            <div class="logs-right">
              <el-switch
                v-if="authStore.isAdmin"
                v-model="logAllUsers"
                active-text="查看全站日志"
                inactive-text="仅看本人"
              />
              <el-button size="small" :loading="loadingLogs" @click="loadCallLogs">
                <Activity :size="13" style="margin-right: 4px" />
                刷新日志
              </el-button>
            </div>
          </div>

          <el-table :data="callLogs" v-loading="loadingLogs" style="width: 100%">
            <el-table-column label="时间" width="170">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="scene" label="场景" width="145" />
            <el-table-column label="作用域" width="95">
              <template #default="{ row }">
                <el-tag :type="row.scope === 'SYSTEM' ? 'warning' : 'primary'" size="small">
                  {{ row.scope }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="modelName" label="模型" min-width="150" />
            <el-table-column label="Tokens (P/C/T)" width="140">
              <template #default="{ row }">
                <code>{{ row.promptTokens }}/{{ row.completionTokens }}/{{ row.totalTokens }}</code>
              </template>
            </el-table-column>
            <el-table-column label="耗时" width="90">
              <template #default="{ row }">{{ row.latencyMs }}ms</template>
            </el-table-column>
            <el-table-column label="状态" width="120">
              <template #default="{ row }">
                <el-tag
                  :type="
                    row.status === 'SUCCESS'
                      ? 'success'
                      : row.status === 'QUOTA_EXCEEDED'
                        ? 'warning'
                        : 'danger'
                  "
                  size="small"
                >
                  {{ row.status }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="错误详情" min-width="180" show-overflow-tooltip>
              <template #default="{ row }">{{ row.errorMessage || '—' }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </section>

    <!-- 新增 / 编辑 Provider 弹窗 -->
    <el-dialog
      v-model="dialogVisible"
      :title="
        dialogMode === 'create'
          ? form.scope === 'SYSTEM'
            ? '新增平台共享 AI 模型'
            : '新增个人私有 AI 模型'
          : '编辑 AI 模型配置'
      "
      width="560px"
    >
      <el-form ref="formRef" :model="form" :rules="formRules" label-position="top">
        <div class="grid-2">
          <el-form-item label="展示名称" prop="name">
            <el-input v-model="form.name" placeholder="如：DeepSeek V3 日常问答" />
          </el-form-item>

          <el-form-item label="模型能力分类" prop="modelCapability">
            <el-select v-model="form.modelCapability" style="width: 100%">
              <el-option
                v-for="cap in capabilityOptions"
                :key="cap.value"
                :label="cap.label"
                :value="cap.value"
              />
            </el-select>
          </el-form-item>
        </div>

        <div class="grid-2">
          <el-form-item label="厂商协议类型" prop="providerType">
            <el-select
              v-model="form.providerType"
              style="width: 100%"
              @change="handleProviderTypeChange"
            >
              <el-option
                v-for="opt in providerTypeOptions"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="模型标识（Model ID）" prop="modelName">
            <el-input v-model="form.modelName" placeholder="如 gpt-4o-mini / deepseek-chat" />
          </el-form-item>
        </div>

        <el-form-item label="上游 API Base URL" prop="baseUrl">
          <el-input v-model="form.baseUrl" placeholder="https://api.openai.com/v1" />
        </el-form-item>

        <el-form-item
          :label="
            dialogMode === 'edit'
              ? 'API Key（留空则保持已加密存储的密钥不变）'
              : form.providerType === 'ollama'
                ? 'API Key（本地 Ollama 可留空）'
                : 'API Key（后端 AES-256-GCM 加密存储，绝不明文回显）'
          "
          prop="apiKey"
        >
          <el-input
            v-model="form.apiKey"
            type="password"
            show-password
            :placeholder="dialogMode === 'edit' ? '输入新密钥以替换' : 'sk-...'"
          />
        </el-form-item>

        <div v-if="form.scope === 'SYSTEM'" class="grid-2">
          <el-form-item label="每用户每日 Token 软限额（留空不限）">
            <el-input-number
              v-model="form.dailyTokenSoftLimit"
              :min="1"
              :step="10000"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="每用户每月 Token 软限额（留空不限）">
            <el-input-number
              v-model="form.monthlyTokenSoftLimit"
              :min="1"
              :step="100000"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
        </div>

        <div class="switch-row">
          <el-checkbox v-model="form.supportsReasoningEffort">
            支持思考强度参数（reasoning_effort）
          </el-checkbox>
          <el-checkbox v-model="form.isDefault">设为该能力默认模型</el-checkbox>
          <el-checkbox v-model="form.enabled">立即启用</el-checkbox>
        </div>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingForm" @click="handleSubmitForm">
          {{ dialogMode === 'create' ? '加密保存' : '保存更改' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.provider-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

.summary-card {
  padding: 18px 20px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.summary-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.icon-primary {
  color: var(--color-primary);
}

.icon-accent {
  color: var(--color-accent);
}

.icon-cyan {
  color: var(--color-cyan);
}

.summary-value {
  margin-top: 10px;
  font-size: 24px;
  font-weight: 700;
  color: var(--color-text);
  font-family: var(--font-mono);
}

.gateway-label {
  font-size: 20px;
  font-family: var(--font-sans);
}

.summary-sub {
  margin-top: 6px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.quota-banner-content {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.main-panel {
  padding: 20px 24px 24px;
  border-radius: var(--radius-md);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}

.panel-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.model-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.model-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  color: var(--color-text);
}

.model-sub {
  font-size: 12px;
  color: var(--color-text-secondary);
  display: flex;
  align-items: center;
  gap: 6px;
}

.dot {
  color: var(--color-text-muted);
}

.mono-pill {
  font-family: var(--font-mono);
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 6px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text);
}

.quota-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
}

.status-tag {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 500;
}

.status-tag.is-ok {
  color: var(--color-success);
}

.status-tag.is-fail {
  color: var(--color-danger);
}

.status-tag.is-idle {
  color: var(--color-text-muted);
}

.logs-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
  gap: 12px;
  flex-wrap: wrap;
}

.logs-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.switch-row {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
  margin-top: 4px;
}

@media (max-width: 900px) {
  .summary-grid,
  .grid-2 {
    grid-template-columns: 1fr;
  }
}
</style>
