<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { RefreshCw, Server, CheckCircle2, AlertTriangle, XCircle } from 'lucide-vue-next'
import { fetchCoreHealth, type CoreHealthPayload } from '@/services/system'
import { useAppStore } from '@/stores/app'

const appStore = useAppStore()
const loading = ref(false)
const healthData = ref<CoreHealthPayload | null>(null)
const errorText = ref<string | null>(null)

async function refreshHealth() {
  loading.value = true
  errorText.value = null
  try {
    healthData.value = await fetchCoreHealth()
  } catch (err) {
    healthData.value = null
    errorText.value = err instanceof Error ? err.message : '无法连接 Java Core 后端（/api/health）'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void refreshHealth()
})

const milestones = [
  { id: 'M0', name: '环境审查、开源调研与工程基线', status: '当前阶段', desc: 'Docker 基础设施 + Flyway V1 + 三端骨架与双主题' },
  { id: 'M1', name: '核心知识库与 RAG 问答闭环', status: '下一步', desc: 'JWT 鉴权、LiteLLM Provider、分级解析与带页码引用的 SSE 问答' },
  { id: 'M2', name: '智能出题、在线答题与 AI 批改', status: '规划中', desc: '题库沉淀、防泄露专注答题台、容错判分与错题本' },
  { id: 'M3', name: '知识深化、在线编辑与多格式导出', status: '规划中', desc: 'Tiptap + MathLive、Pandoc/Typst 导出与工作组 RBAC' },
]
</script>

<template>
  <div class="dashboard">
    <section class="welcome-banner smlos-card">
      <div>
        <div class="eyebrow">M0 ENGINEERING BASELINE</div>
        <h2 class="welcome-title">{{ appStore.brandName }} · 工程基线工作台</h2>
        <p class="welcome-desc">
          前端双主题 Design Tokens、Java 主业务后端、Python 智能处理服务与 Docker 基础设施已完成脚手架初始化。下方实时展示后端探针状态。
        </p>
      </div>
      <el-button type="primary" :loading="loading" @click="refreshHealth">
        <RefreshCw :size="15" style="margin-right: 6px" />
        刷新探针
      </el-button>
    </section>

    <section class="section-block">
      <div class="section-header">
        <h3>基础设施与服务连通性（实时探针 `/api/health`）</h3>
      </div>

      <el-alert
        v-if="errorText"
        type="warning"
        show-icon
        :closable="false"
        :title="`Java Core 后端暂不可达：${errorText}`"
        description="请确认 backend/core-java 已在 http://localhost:8080 启动。"
        style="margin-bottom: 16px"
      />

      <div class="status-grid">
        <div class="status-card smlos-card">
          <div class="status-top">
            <Server :size="18" class="icon-primary" />
            <span class="service-name">Java Core Backend</span>
          </div>
          <div class="status-value">
            <CheckCircle2 v-if="healthData?.status === 'UP'" :size="16" class="text-success" />
            <AlertTriangle v-else-if="healthData?.status === 'DEGRADED'" :size="16" class="text-warning" />
            <XCircle v-else :size="16" class="text-danger" />
            <span>{{ healthData?.status || 'OFFLINE' }}</span>
          </div>
        </div>

        <div
          v-for="(dep, key) in healthData?.dependencies || {
            mysql: { status: 'UNKNOWN' },
            valkey: { status: 'UNKNOWN' },
            minio: { status: 'UNKNOWN' },
            aiPython: { status: 'UNKNOWN' },
            litellm: { status: 'UNKNOWN' },
          }"
          :key="key"
          class="status-card smlos-card"
        >
          <div class="status-top">
            <Server :size="18" class="icon-accent" />
            <span class="service-name">{{ key }}</span>
          </div>
          <div class="status-value">
            <CheckCircle2 v-if="dep.status === 'UP'" :size="16" class="text-success" />
            <XCircle v-else :size="16" class="text-danger" />
            <span>{{ dep.status }}</span>
          </div>
          <div v-if="dep.detail" class="status-detail">{{ dep.detail }}</div>
        </div>
      </div>
    </section>

    <section class="section-block">
      <div class="section-header">
        <h3>里程碑实施路线（M0 → M3）</h3>
      </div>
      <div class="roadmap-grid">
        <div v-for="m in milestones" :key="m.id" class="roadmap-card smlos-card">
          <div class="roadmap-head">
            <span class="milestone-id">{{ m.id }}</span>
            <span class="milestone-status">{{ m.status }}</span>
          </div>
          <div class="milestone-title">{{ m.name }}</div>
          <p class="milestone-desc">{{ m.desc }}</p>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.dashboard {
  max-width: 1280px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.welcome-banner {
  padding: 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
}

.eyebrow {
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: var(--color-accent);
  margin-bottom: 6px;
}

.welcome-title {
  margin: 0 0 8px;
  font-size: 22px;
  font-weight: 700;
  color: var(--color-text);
}

.welcome-desc {
  margin: 0;
  color: var(--color-text-secondary);
  max-width: 720px;
}

.section-header h3 {
  margin: 0 0 12px;
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.status-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
  gap: 14px;
}

.status-card {
  padding: 16px;
}

.status-top {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.service-name {
  font-weight: 600;
  color: var(--color-text);
}

.status-value {
  display: flex;
  align-items: center;
  gap: 6px;
  font-family: var(--font-mono);
  font-size: 14px;
  font-weight: 600;
}

.status-detail {
  margin-top: 6px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.icon-primary {
  color: var(--color-primary);
}

.icon-accent {
  color: var(--color-accent);
}

.text-success {
  color: var(--color-success);
}

.text-warning {
  color: var(--color-warning);
}

.text-danger {
  color: var(--color-danger);
}

.roadmap-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 14px;
}

.roadmap-card {
  padding: 18px;
}

.roadmap-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.milestone-id {
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 6px;
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
}

.milestone-status {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.milestone-title {
  font-size: 15px;
  font-weight: 600;
  margin-bottom: 6px;
  color: var(--color-text);
}

.milestone-desc {
  margin: 0;
  font-size: 13px;
  color: var(--color-text-secondary);
}
</style>
