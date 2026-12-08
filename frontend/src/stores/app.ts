import { ref } from 'vue'
import { defineStore } from 'pinia'
import { fetchSystemMeta } from '@/services/system'

export const useAppStore = defineStore('app', () => {
  const brandName = ref('SMLOS 智学助手')
  const registrationMode = ref('OPEN')
  const version = ref('0.1.0-M0')
  const sidebarCollapsed = ref(false)

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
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
