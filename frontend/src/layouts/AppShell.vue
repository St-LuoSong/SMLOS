<script setup lang="ts">
import AppSidebar from '@/components/layout/AppSidebar.vue'
import AppTopbar from '@/components/layout/AppTopbar.vue'

// 对高频只读/列表页启用受控 KeepAlive 保活（最多 5 个），消除页面往返切换时的销毁重建与重复加载等待
const cachedViews = [
  'DashboardView',
  'KnowledgeListView',
  'TaskCenterView',
  'ExamCenterView',
  'EnglishLearningView',
  'ArtifactsView',
]
</script>

<template>
  <div class="app-shell">
    <AppSidebar />
    <div class="app-main-column">
      <AppTopbar />
      <main class="app-content">
        <router-view v-slot="{ Component }">
          <KeepAlive :include="cachedViews" :max="5">
            <component :is="Component" />
          </KeepAlive>
        </router-view>
      </main>
    </div>
  </div>
</template>

<style scoped>
.app-shell {
  display: flex;
  width: 100%;
  height: 100vh;
  overflow: hidden;
  background-color: var(--color-app-bg);
}

.app-main-column {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  height: 100vh;
}

.app-content {
  flex: 1;
  overflow-y: auto;
  scrollbar-gutter: stable;
  padding: 24px;
}
</style>
