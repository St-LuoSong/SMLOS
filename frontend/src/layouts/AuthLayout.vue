<script setup lang="ts">
import { ref } from 'vue'
import { Monitor, Moon, Sparkles, Sun } from 'lucide-vue-next'
import AuthShowcasePanel from '@/components/auth/AuthShowcasePanel.vue'
import InteractiveDotGrid from '@/components/auth/InteractiveDotGrid.vue'
import { useAppStore } from '@/stores/app'
import { useThemeStore, type ThemeMode } from '@/stores/theme'

withDefaults(
  defineProps<{
    title?: string
    subtitle?: string
    cardWidth?: string
  }>(),
  {
    title: '',
    subtitle: '智能课程知识管理与 AI 辅助学习平台',
    cardWidth: '428px',
  },
)

const appStore = useAppStore()
const themeStore = useThemeStore()
const rightPanelRef = ref<HTMLElement | null>(null)

const themeOptions: { value: ThemeMode; label: string }[] = [
  { value: 'system', label: '跟随系统' },
  { value: 'light', label: '日间浅色' },
  { value: 'dark', label: '夜间深色' },
]

function handleThemeSelect(command: string | number | object) {
  if (command === 'system' || command === 'light' || command === 'dark') {
    themeStore.setMode(command)
  }
}

type InfoModalKey = 'help' | 'privacy' | 'terms'
const infoDialogVisible = ref(false)
const activeInfoKey = ref<InfoModalKey>('help')

const infoContent: Record<InfoModalKey, { title: string; paragraphs: string[] }> = {
  help: {
    title: '帮助中心',
    paragraphs: [
      '1. 账号准入：默认支持开放注册；当管理员开启邀请码模式后，注册时需填写管理员发放的有效邀请码。',
      '2. AI 模型配置：登录后可在「AI 模型配置中心」使用平台共享模型，或配置个人私有 API Key（支持 OpenAI、DeepSeek、Anthropic、Gemini 与本地 Ollama）。',
      '3. 设备安全：可在「个人中心 → 安全与设备」随时查看在线设备会话、单端强制下线或修改密码。',
    ],
  },
  privacy: {
    title: '隐私政策',
    paragraphs: [
      '1. 个人资料与学习数据按用户严格隔离存储；未授权情况下其他用户无法访问您的课程资料、知识节点、私有模型或问答记录。',
      '2. 您的个人 API Key 均在后端采用 AES-256-GCM 对称加密落库，前端仅作脱敏展示，绝不明文回显或向第三方泄露。',
      '3. 登录会话令牌支持主动退出与 Valkey 黑名单即时失效，您可随时撤销任意设备会话或依法注销账号。',
    ],
  },
  terms: {
    title: '使用条款',
    paragraphs: [
      '1. 本平台面向课程资料整理、知识图谱沉淀、复习刷题与 AI 辅助学习场景，请合规上传并妥善使用课程学习资料。',
      '2. 使用平台共享 AI 模型时须遵守管理员设定的日/月 Token 软限额；超出软限额后可无缝切换个人私有 API Key 继续使用。',
      '3. 若您的账号名下存在已共享给工作组的知识库，注销前请先完成所有权转让或解散共享，以保障协作成员数据连续性。',
    ],
  },
}

function openInfoModal(key: InfoModalKey) {
  activeInfoKey.value = key
  infoDialogVisible.value = true
}
</script>

<template>
  <div class="auth-split-layout">
    <!-- 左侧品牌与知识图谱视觉展示区 -->
    <AuthShowcasePanel />

    <!-- 右侧动态点阵交互区 + 悬浮认证卡片 + 底部信息栏 -->
    <main ref="rightPanelRef" class="auth-right-panel">
      <InteractiveDotGrid :container-el="rightPanelRef" />

      <!-- 右上角主题切换胶囊 -->
      <div class="top-utility-bar">
        <el-dropdown trigger="click" @command="handleThemeSelect">
          <button type="button" class="utility-pill" title="切换外观主题">
            <Sun v-if="themeStore.mode === 'light'" :size="15" />
            <Moon v-else-if="themeStore.mode === 'dark'" :size="15" />
            <Monitor v-else :size="15" />
            <span>
              {{
                themeStore.mode === 'system'
                  ? `跟随系统(${themeStore.resolvedTheme === 'dark' ? '深色' : '浅色'})`
                  : themeStore.mode === 'dark'
                    ? '夜间深色'
                    : '日间浅色'
              }}
            </span>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item
                v-for="opt in themeOptions"
                :key="opt.value"
                :command="opt.value"
              >
                {{ opt.label }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>

      <!-- 中央悬浮表单卡片 -->
      <div class="card-stage">
        <section class="auth-card" :style="{ maxWidth: cardWidth }">
          <header class="card-brand-header">
            <div class="brand-logo-tile">
              <Sparkles :size="26" />
            </div>
            <h1 class="card-brand-title">{{ title || appStore.brandName }}</h1>
            <p class="card-brand-subtitle">{{ subtitle }}</p>
          </header>

          <slot />
        </section>
      </div>

      <!-- 底部辅助信息栏 -->
      <footer class="auth-bottom-links">
        <button type="button" class="footer-link-btn" @click="openInfoModal('help')">
          帮助中心
        </button>
        <span class="footer-dot">·</span>
        <button type="button" class="footer-link-btn" @click="openInfoModal('privacy')">
          隐私政策
        </button>
        <span class="footer-dot">·</span>
        <button type="button" class="footer-link-btn" @click="openInfoModal('terms')">
          使用条款
        </button>
      </footer>
    </main>

    <!-- 底部辅助信息弹窗 -->
    <el-dialog
      v-model="infoDialogVisible"
      :title="infoContent[activeInfoKey].title"
      width="460px"
    >
      <div class="info-modal-body">
        <p v-for="(line, idx) in infoContent[activeInfoKey].paragraphs" :key="idx">
          {{ line }}
        </p>
      </div>
      <template #footer>
        <el-button type="primary" @click="infoDialogVisible = false">我知道了</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.auth-split-layout {
  display: flex;
  width: 100%;
  min-height: 100vh;
  background-color: var(--color-app-bg);
}

.auth-right-panel {
  position: relative;
  flex: 1;
  min-height: 100vh;
  padding: 24px 28px 28px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  align-items: center;
  overflow: hidden;
  background-color: #f8faff;
}

:global([data-theme='dark']) .auth-right-panel {
  background-color: #080e20;
}

.top-utility-bar {
  position: relative;
  z-index: 2;
  width: 100%;
  display: flex;
  justify-content: flex-end;
}

.utility-pill {
  height: 36px;
  padding: 0 14px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(10px);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  cursor: pointer;
  box-shadow: 0 2px 10px rgba(32, 42, 59, 0.06);
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast),
    background-color var(--transition-fast);
}

:global([data-theme='dark']) .utility-pill {
  background-color: rgba(17, 27, 53, 0.84);
  box-shadow: 0 4px 16px rgba(3, 7, 18, 0.35);
}

.utility-pill:hover {
  border-color: var(--color-primary);
  background-color: var(--color-surface);
  box-shadow: 0 4px 14px rgba(65, 105, 225, 0.14);
}

.card-stage {
  position: relative;
  z-index: 2;
  width: 100%;
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px 0;
}

.auth-card {
  width: 100%;
  padding: 36px 34px 30px;
  border-radius: 20px;
  background-color: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(14px);
  border: 1px solid rgba(226, 232, 245, 0.92);
  box-shadow:
    0 20px 50px rgba(32, 48, 92, 0.09),
    0 2px 8px rgba(32, 48, 92, 0.04);
}

:global([data-theme='dark']) .auth-card {
  background-color: rgba(17, 27, 53, 0.9);
  border: 1px solid rgba(48, 68, 114, 0.72);
  box-shadow:
    0 24px 60px rgba(3, 7, 18, 0.55),
    0 2px 10px rgba(3, 7, 18, 0.32);
}

.card-brand-header {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  margin-bottom: 26px;
}

.brand-logo-tile {
  width: 56px;
  height: 56px;
  border-radius: 16px;
  background: linear-gradient(135deg, #4b6bff 0%, #7d59f0 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 14px;
  box-shadow: 0 12px 26px rgba(91, 96, 240, 0.34);
}

.card-brand-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 0.01em;
  color: var(--color-text);
}

.card-brand-subtitle {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.auth-bottom-links {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding-top: 8px;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.footer-link-btn {
  border: none;
  background: transparent;
  padding: 2px 4px;
  font-size: 12.5px;
  color: var(--color-text-muted);
  cursor: pointer;
  transition: color var(--transition-fast);
}

.footer-link-btn:hover {
  color: var(--color-primary);
}

.footer-dot {
  opacity: 0.65;
}

.info-modal-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text-secondary);
}

.info-modal-body p {
  margin: 0;
}

@media (max-width: 960px) {
  .auth-right-panel {
    width: 100%;
    padding: 20px 16px 24px;
  }

  .auth-card {
    padding: 28px 22px 24px;
  }
}
</style>
