import { ref } from 'vue'
import { defineStore } from 'pinia'
import { fetchSystemMeta } from '@/services/system'

const SIDEBAR_STORAGE_KEY = 'smlos:ui:sidebar_collapsed'

function readSidebarCollapsed(): boolean {
  try {
    return localStorage.getItem(SIDEBAR_STORAGE_KEY) === '1'
  } catch {
    return false
  }
}

export const useAppStore = defineStore('app', () => {
  const brandName = ref('SMLOS 智学助手')
  const registrationMode = ref('OPEN')
  const version = ref('0.1.0-M0')
  const sidebarCollapsed = ref(readSidebarCollapsed())

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
    try {
      localStorage.setItem(SIDEBAR_STORAGE_KEY, sidebarCollapsed.value ? '1' : '0')
    } catch {
      // ignore storage error
    }
  }

  async function loadSystemMeta() {
    try {
      const meta = await fetchSystemMeta()
      if (meta.brandName) {
        brandName.value = meta.brandName
        document.title = meta.brandName
      }
      if (meta.registrationMode) {
        registrationMode.value = meta.registrationMode
      }
      if (meta.version) {
        version.value = meta.version
      }
    } catch {
      // 后端离线时保留默认品牌配置，不伪造成功
    }
  }

  return {
    brandName,
    registrationMode,
    version,
    sidebarCollapsed,
    toggleSidebar,
    loadSystemMeta,
  }
})
