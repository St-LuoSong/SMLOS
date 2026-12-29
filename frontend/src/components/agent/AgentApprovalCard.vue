<script setup lang="ts">
import { ref, watch } from 'vue'
import { Check, ShieldAlert, SlidersHorizontal, SkipForward } from 'lucide-vue-next'
import type { AgentApprovalTicket, ApprovalPermissionScope } from '@/services/agent'

const props = defineProps<{
  ticket: AgentApprovalTicket
  busy?: boolean
}>()

const emit = defineEmits<{
  approve: [payload: { permissionScope: ApprovalPermissionScope; editedArgs?: Record<string, unknown> | null }]
  reject: [payload: { permissionScope: ApprovalPermissionScope; comment?: string }]
}>()

const permissionScope = ref<ApprovalPermissionScope>('ONCE')
const showEditor = ref(false)
const argsDraft = ref('')
const jsonError = ref('')

watch(
  () => props.ticket.id,
  () => {
    permissionScope.value = 'ONCE'
    showEditor.value = false
    jsonError.value = ''
    argsDraft.value = JSON.stringify(props.ticket.proposedArgs || {}, null, 2)
  },
  { immediate: true },
)

const scopeOptions: Array<{ value: ApprovalPermissionScope; label: string }> = [
  { value: 'ONCE', label: '仅本次允许' },
  { value: 'TASK_SCOPE', label: '本任务同类允许' },
  { value: 'ALWAYS_ASK', label: '始终确认' },
]

function handleApprove() {
  jsonError.value = ''
  if (showEditor.value) {
    try {
      const parsed = JSON.parse(argsDraft.value || '{}')
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        jsonError.value = '参数必须是合法 JSON 对象'
        return
      }
      emit('approve', { permissionScope: permissionScope.value, editedArgs: parsed })
      return
    } catch (err) {
      jsonError.value = `JSON 格式有误：${err instanceof Error ? err.message : '无法解析'}`
      return
    }
  }
  emit('approve', { permissionScope: permissionScope.value, editedArgs: null })
}

function handleReject() {
  emit('reject', { permissionScope: permissionScope.value })
}
</script>

<template>
  <section class="approval-card" aria-label="人工审批确认卡片">
    <div class="approval-head">
      <span class="approval-badge">
        <ShieldAlert :size="15" />
        <span>需要你的确认 · 写入操作</span>
      </span>
      <span class="approval-tool-tag">{{ ticket.toolName }}</span>
    </div>

    <p class="approval-summary">{{ ticket.operationSummary }}</p>

    <div class="approval-meta-lines">
      <span v-if="ticket.targetResource">涉及资源：{{ ticket.targetResource }}</span>
      <span v-if="ticket.impactSummary">影响范围：{{ ticket.impactSummary }}</span>
    </div>

    <div class="approval-scope-row" role="radiogroup" aria-label="审批授权范围">
      <button
        v-for="opt in scopeOptions"
        :key="opt.value"
        type="button"
        class="scope-chip"
        :class="{ 'is-selected': permissionScope === opt.value }"
        :disabled="busy"
        @click="permissionScope = opt.value"
      >
        <span>{{ permissionScope === opt.value ? '●' : '○' }}</span>
        <span>{{ opt.label }}</span>
      </button>
    </div>

    <div v-if="showEditor" class="approval-editor">
      <span class="approval-editor-label">微调本次调用参数（JSON 对象）</span>
      <textarea
        v-model="argsDraft"
        class="approval-json-textarea"
        spellcheck="false"
        :disabled="busy"
      />
      <span v-if="jsonError" class="approval-json-err">{{ jsonError }}</span>
    </div>

    <div class="approval-actions">
      <button type="button" class="btn-primary-calm" :disabled="busy" @click="handleApprove">
        <Check :size="14" />
        <span>{{ showEditor ? '保存修改并批准' : '批准执行' }}</span>
      </button>
      <button
        type="button"
        class="btn-outline-calm"
        :disabled="busy"
        @click="showEditor = !showEditor"
      >
        <SlidersHorizontal :size="13" />
        <span>{{ showEditor ? '收起微调' : '微调参数' }}</span>
      </button>
      <button type="button" class="btn-ghost-calm" :disabled="busy" @click="handleReject">
        <SkipForward :size="13" />
        <span>跳过</span>
      </button>
    </div>
  </section>
</template>

<style scoped src="@/styles/components/agent-workspace.css"></style>
