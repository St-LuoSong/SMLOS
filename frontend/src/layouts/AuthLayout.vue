<script setup lang="ts">
import { computed, ref } from 'vue'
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
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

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
  <div class="auth-split-layout" :class="{ 'is-dark': isDark }">
    <!-- 左侧品牌与知识图谱视觉展示区 -->
    <AuthShowcasePanel :is-dark="isDark" />

    <!-- 右侧动态点阵交互区 + 蓝白流光浮动 + 悬浮认证卡片 + 底部信息栏 -->
    <main ref="rightPanelRef" class="auth-right-panel">
      <!-- 底层蓝白流光浮动层 -->
      <div class="ambient-stream stream-blue" aria-hidden="true" />
      <div class="ambient-stream stream-white" aria-hidden="true" />
      <div class="ambient-stream stream-cyan" aria-hidden="true" />

      <!-- 科技感交互点阵画布 -->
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
                :class="{ 'is-active-theme': themeStore.mode === opt.value }"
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
  --auth-right-bg: #f6f9ff;
  --auth-pill-bg: rgba(255, 255, 255, 0.88);
  --auth-pill-border: #dce4f2;
  --auth-pill-shadow: 0 2px 10px rgba(32, 42, 59, 0.06);
  --auth-card-bg: rgba(255, 255, 255, 0.94);
  --auth-card-border: rgba(220, 229, 246, 0.95);
  --auth-card-shadow: 0 20px 52px rgba(35, 58, 118, 0.1), 0 2px 10px rgba(35, 58, 118, 0.04);
  --auth-stream-blue: radial-gradient(circle, rgba(66, 130, 255, 0.22) 0%, rgba(124, 174, 255, 0.08) 48%, transparent 72%);
  --auth-stream-white: radial-gradient(circle, rgba(255, 255, 255, 0.95) 0%, rgba(212, 232, 255, 0.42) 45%, transparent 72%);
  --auth-stream-cyan: radial-gradient(circle, rgba(92, 184, 255, 0.18) 0%, rgba(138, 116, 245, 0.08) 52%, transparent 74%);

  display: flex;
  width: 100%;
  min-height: 100vh;
  background-color: var(--color-app-bg);
}

.auth-split-layout.is-dark {
  --auth-right-bg: #070d1f;
  --auth-pill-bg: rgba(17, 29, 58, 0.86);
  --auth-pill-border: rgba(58, 82, 136, 0.72);
  --auth-pill-shadow: 0 4px 18px rgba(3, 7, 18, 0.45);
  --auth-card-bg: rgba(15, 25, 50, 0.88);
  --auth-card-border: rgba(58, 86, 146, 0.56);
  --auth-card-shadow: 0 24px 64px rgba(2, 6, 18, 0.65), 0 0 0 1px rgba(102, 162, 255, 0.08) inset;
  --auth-stream-blue: radial-gradient(circle, rgba(62, 136, 255, 0.26) 0%, rgba(42, 92, 210, 0.1) 50%, transparent 72%);
  --auth-stream-white: radial-gradient(circle, rgba(196, 232, 255, 0.16) 0%, rgba(112, 176, 255, 0.08) 46%, transparent 72%);
  --auth-stream-cyan: radial-gradient(circle, rgba(56, 196, 238, 0.18) 0%, rgba(132, 102, 255, 0.1) 52%, transparent 74%);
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
  background-color: var(--auth-right-bg);
  transition: background-color 260ms ease;
}

/* 蓝白流光浮动光团 */
.ambient-stream {
  position: absolute;
  border-radius: 50%;
  filter: blur(56px);
  pointer-events: none;
  z-index: 0;
  will-change: transform;
}

.stream-blue {
  width: 440px;
  height: 440px;
  top: -110px;
  right: -80px;
  background: var(--auth-stream-blue);
  animation: streamDriftA 16s ease-in-out infinite alternate;
}

.stream-white {
  width: 480px;
  height: 480px;
  top: 28%;
  left: -130px;
  background: var(--auth-stream-white);
  animation: streamDriftB 20s ease-in-out infinite alternate;
}

.stream-cyan {
  width: 420px;
  height: 420px;
  bottom: -130px;
  right: 6%;
  background: var(--auth-stream-cyan);
  animation: streamDriftC 18s ease-in-out infinite alternate;
}

@keyframes streamDriftA {
  0% {
    transform: translate3d(0, 0, 0) scale(1);
  }
  50% {
    transform: translate3d(-110px, 90px, 0) scale(1.12);
  }
  100% {
    transform: translate3d(-40px, 190px, 0) scale(0.95);
  }
}

@keyframes streamDriftB {
  0% {
    transform: translate3d(0, 0, 0) scale(1);
  }
  50% {
    transform: translate3d(140px, -60px, 0) scale(1.15);
  }
  100% {
    transform: translate3d(90px, 100px, 0) scale(0.96);
  }
}

@keyframes streamDriftC {
  0% {
    transform: translate3d(0, 0, 0) scale(1);
  }
  50% {
    transform: translate3d(-95px, -85px, 0) scale(1.1);
  }
  100% {
    transform: translate3d(45px, -135px, 0) scale(0.98);
  }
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
  border: 1px solid var(--auth-pill-border);
  background-color: var(--auth-pill-bg);
  backdrop-filter: blur(12px);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  cursor: pointer;
  box-shadow: var(--auth-pill-shadow);
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast),
    background-color var(--transition-fast), color var(--transition-fast);
}

.utility-pill:hover {
  border-color: var(--color-primary);
  background-color: var(--color-surface);
  box-shadow: 0 4px 16px rgba(65, 105, 225, 0.2);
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
  background-color: var(--auth-card-bg);
  backdrop-filter: blur(16px);
  border: 1px solid var(--auth-card-border);
  box-shadow: var(--auth-card-shadow);
  transition: background-color 260ms ease, border-color 260ms ease, box-shadow 260ms ease;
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
  box-shadow: 0 12px 26px rgba(91, 96, 240, 0.36);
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
