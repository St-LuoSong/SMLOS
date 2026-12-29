<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppSidebar from '@/components/layout/AppSidebar.vue'
import AppTopbar from '@/components/layout/AppTopbar.vue'
import DesktopSettingsModal, { type SettingsTabKey } from '@/components/desktop/DesktopSettingsModal.vue'
import { getDesktopBridge, isElectronDesktop } from '@/utils/desktop'

const route = useRoute()
const router = useRouter()
const desktopMode = isElectronDesktop()
const settingsOpen = ref(false)
const settingsInitialTab = ref<SettingsTabKey>('server')
let unsubNav: (() => void) | null = null

function openSettingsModal(tab: SettingsTabKey = 'server') {
  settingsInitialTab.value = tab
  settingsOpen.value = true
}

function handleOpenSettingsEvent(e: Event) {
  const tab = (e as CustomEvent<{ tab?: SettingsTabKey }>).detail?.tab || 'server'
  openSettingsModal(tab)
}

const isFullBleedPage = computed(() => route.name === 'assistant')

// 对高频只读/列表页启用受控 KeepAlive 保活（最多 5 个），消除页面往返切换时的销毁重建与重复加载等待
const cachedViews = [
  'DashboardView',
  'KnowledgeListView',
  'TaskCenterView',
  'ExamCenterView',
  'EnglishLearningView',
  'ArtifactsView',
]

onMounted(() => {
  window.addEventListener('smlos:open-settings', handleOpenSettingsEvent)
  const bridge = getDesktopBridge()
  if (bridge) {
    void bridge.setWindowMode('workspace')
    unsubNav = bridge.onNavigateMain((routePath) => {
      if (routePath) void router.push(routePath)
    })
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('smlos:open-settings', handleOpenSettingsEvent)
  unsubNav?.()
})
</script>

<template>
  <div class="app-shell" :class="{ 'is-desktop-shell': desktopMode }">
    <AppSidebar @open-settings="openSettingsModal" />
    <div class="app-main-column">
      <AppTopbar @open-settings="openSettingsModal" />
      <main class="app-content" :class="{ 'is-full-bleed': isFullBleedPage, 'is-desktop-subpage': !isFullBleedPage }">
        <router-view v-slot="{ Component }">
          <KeepAlive :include="cachedViews" :max="5">
            <component :is="Component" />
          </KeepAlive>
        </router-view>
      </main>
    </div>
    <DesktopSettingsModal v-model="settingsOpen" :initial-tab="settingsInitialTab" />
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

.app-shell.is-desktop-shell {
  border: 1px solid var(--color-border);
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
  min-height: 0;
  overflow-y: auto;
  scrollbar-gutter: stable;
  padding: 20px 24px;
}

.app-content.is-full-bleed {
  padding: 0;
  overflow: hidden;
  scrollbar-gutter: auto;
}
</style>
