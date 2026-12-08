<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { Construction } from 'lucide-vue-next'

const route = useRoute()
const title = computed(() => (route.meta.title as string) || '功能模块')
const milestone = computed(() => (route.meta.milestone as string) || 'M1')
const taskId = computed(() => (route.meta.taskId as string) || 'TBD')
</script>

<template>
  <div class="placeholder-wrap smlos-card">
    <div class="placeholder-icon">
      <Construction :size="28" />
    </div>
    <h2 class="placeholder-title">{{ title }}</h2>
    <p class="placeholder-desc">
      该业务模块已纳入实施路线（里程碑 <strong>{{ milestone }}</strong> · 任务 <code>{{ taskId }}</code>），当前处于 M0 工程骨架阶段，尚未接入业务接口。
    </p>
  </div>
</template>

<style scoped>
.placeholder-wrap {
  max-width: 640px;
  margin: 48px auto;
  padding: 40px 28px;
  text-align: center;
}

.placeholder-icon {
  width: 56px;
  height: 56px;
  margin: 0 auto 16px;
  border-radius: 14px;
  background-color: var(--color-accent-soft);
  color: var(--color-accent);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.placeholder-title {
  margin: 0 0 10px;
  font-size: 20px;
  color: var(--color-text);
}

.placeholder-desc {
  margin: 0;
  color: var(--color-text-secondary);
}
</style>
