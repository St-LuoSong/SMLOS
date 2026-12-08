<script setup lang="ts">
import { BookOpen, FileText, Play, Sparkles } from 'lucide-vue-next'
import { useAppStore } from '@/stores/app'

defineProps<{
  isDark?: boolean
}>()

const appStore = useAppStore()
</script>

<template>
  <aside class="showcase-panel" :class="{ 'is-dark': isDark }" aria-label="平台能力视觉展示">
    <!-- 背景多层星河极光光晕 -->
    <div class="aurora aurora-top" />
    <div class="aurora aurora-bottom" />
    <div class="aurora aurora-center" />

    <!-- 中央科技知识图谱与玻璃卡片舞台 -->
    <div class="visual-stage">
      <!-- 底层矢量知识网络连线与节点 -->
      <svg class="graph-svg" viewBox="0 0 560 440" fill="none" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <linearGradient id="edgeGlow" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stop-color="#5cd6ff" stop-opacity="0.65" />
            <stop offset="50%" stop-color="#7c8cff" stop-opacity="0.45" />
            <stop offset="100%" stop-color="#a875ff" stop-opacity="0.65" />
          </linearGradient>
          <radialGradient id="nodeGlow" cx="50%" cy="50%" r="50%">
            <stop offset="0%" stop-color="#8bf0ff" stop-opacity="1" />
            <stop offset="55%" stop-color="#5ca4ff" stop-opacity="0.65" />
            <stop offset="100%" stop-color="#5ca4ff" stop-opacity="0" />
          </radialGradient>
        </defs>

        <!-- 知识图谱连线 -->
        <g stroke="url(#edgeGlow)" stroke-width="1.35" stroke-opacity="0.72">
          <line x1="92" y1="126" x2="178" y2="96" />
          <line x1="178" y1="96" x2="262" y2="132" />
          <line x1="178" y1="96" x2="215" y2="188" />
          <line x1="92" y1="126" x2="130" y2="214" />
          <line x1="130" y1="214" x2="215" y2="188" />
          <line x1="262" y1="132" x2="364" y2="92" />
          <line x1="262" y1="132" x2="346" y2="196" />
          <line x1="364" y1="92" x2="438" y2="148" />
          <line x1="346" y1="196" x2="442" y2="236" />
          <line x1="215" y1="188" x2="162" y2="314" />
          <line x1="215" y1="188" x2="318" y2="294" />
          <line x1="318" y1="294" x2="404" y2="352" />
          <line x1="318" y1="294" x2="442" y2="236" />
          <line x1="162" y1="314" x2="270" y2="356" />
          <line x1="270" y1="356" x2="404" y2="352" />
          <line x1="346" y1="196" x2="270" y2="356" />
        </g>

        <!-- 发光节点 -->
        <g>
          <circle cx="92" cy="126" r="10" fill="url(#nodeGlow)" />
          <circle cx="92" cy="126" r="3.2" fill="#9ff3ff" />

          <circle cx="178" cy="96" r="13" fill="url(#nodeGlow)" class="pulse-node" />
          <circle cx="178" cy="96" r="4" fill="#c7f8ff" />

          <circle cx="262" cy="132" r="12" fill="url(#nodeGlow)" />
          <circle cx="262" cy="132" r="3.6" fill="#a8c9ff" />

          <circle cx="364" cy="92" r="10" fill="url(#nodeGlow)" />
          <circle cx="364" cy="92" r="3.2" fill="#cbb6ff" />

          <circle cx="130" cy="214" r="11" fill="url(#nodeGlow)" class="pulse-node delay-1" />
          <circle cx="130" cy="214" r="3.5" fill="#9ff3ff" />

          <circle cx="442" cy="236" r="12" fill="url(#nodeGlow)" class="pulse-node delay-2" />
          <circle cx="442" cy="236" r="3.8" fill="#d1b5ff" />

          <circle cx="318" cy="294" r="11" fill="url(#nodeGlow)" />
          <circle cx="318" cy="294" r="3.5" fill="#b4d0ff" />

          <circle cx="270" cy="356" r="9" fill="url(#nodeGlow)" />
          <circle cx="270" cy="356" r="3" fill="#a8e6ff" />

          <circle cx="404" cy="352" r="12" fill="url(#nodeGlow)" class="pulse-node delay-1" />
          <circle cx="404" cy="352" r="3.6" fill="#d5baff" />
        </g>

        <!-- 点缀星光 -->
        <path
          d="M472 104 L475 113 L484 116 L475 119 L472 128 L469 119 L460 116 L469 113 Z"
          fill="#b9f3ff"
          fill-opacity="0.85"
        />
        <circle cx="84" cy="280" r="2.2" fill="#92d8ff" fill-opacity="0.7" />
        <circle cx="486" cy="292" r="2" fill="#c2a3ff" fill-opacity="0.75" />
      </svg>

      <!-- 悬浮知识点胶囊标签 -->
      <div class="float-chip chip-ml">机器学习</div>
      <div class="float-chip chip-ds">数据结构</div>
      <div class="float-chip chip-ai">AI提炼</div>

      <!-- 顶部发光课本图标块 -->
      <div class="neon-icon-tile tile-book">
        <BookOpen :size="22" />
      </div>

      <!-- 左侧视频/课件图标块 -->
      <div class="neon-icon-tile tile-media">
        <Play :size="20" />
      </div>

      <!-- 右下发光笔记图标块 -->
      <div class="neon-icon-tile tile-note">
        <FileText :size="22" />
      </div>

      <!-- 右上学习分析折线图卡片 -->
      <div class="mini-chart-card chart-top-right">
        <div class="chart-dots">
          <span /><span /><span />
        </div>
        <svg viewBox="0 0 130 56" fill="none" class="mini-chart-svg">
          <defs>
            <linearGradient id="line1" x1="0" y1="0" x2="130" y2="0" gradientUnits="userSpaceOnUse">
              <stop offset="0%" stop-color="#6ca2ff" />
              <stop offset="100%" stop-color="#48f0d8" />
            </linearGradient>
          </defs>
          <path
            d="M8 44 C26 36, 36 22, 54 26 C72 30, 82 38, 96 24 C108 12, 114 10, 122 8"
            stroke="url(#line1)"
            stroke-width="2.4"
            stroke-linecap="round"
          />
          <circle cx="54" cy="26" r="3" fill="#82b4ff" />
          <circle cx="96" cy="24" r="3" fill="#5ce8e0" />
          <circle cx="122" cy="8" r="3.6" fill="#67ffdf" />
        </svg>
      </div>

      <!-- 左下掌握度曲线卡片 -->
      <div class="mini-chart-card chart-bottom-left">
        <div class="chart-dots">
          <span /><span /><span />
        </div>
        <svg viewBox="0 0 144 62" fill="none" class="mini-chart-svg">
          <defs>
            <linearGradient id="areaFill" x1="0" y1="0" x2="0" y2="62" gradientUnits="userSpaceOnUse">
              <stop offset="0%" stop-color="#5ba8ff" stop-opacity="0.38" />
              <stop offset="100%" stop-color="#5ba8ff" stop-opacity="0.02" />
            </linearGradient>
            <linearGradient id="line2" x1="0" y1="0" x2="144" y2="0" gradientUnits="userSpaceOnUse">
              <stop offset="0%" stop-color="#76a9ff" />
              <stop offset="100%" stop-color="#b58cff" />
            </linearGradient>
          </defs>
          <path
            d="M6 50 Q24 22 44 36 T84 26 T136 14 L136 56 L6 56 Z"
            fill="url(#areaFill)"
          />
          <path
            d="M6 50 Q24 22 44 36 T84 26 T136 14"
            stroke="url(#line2)"
            stroke-width="2.3"
            stroke-linecap="round"
          />
        </svg>
      </div>

      <!-- 中央 AI 助手毛玻璃核心卡片 -->
      <div class="ai-hero-card">
        <div class="hero-card-badge">
          <Sparkles :size="15" />
        </div>
        <p class="hero-card-text">
          SMLOS AI 助手正在为您梳理《计算机网络》核心考点…
        </p>
        <p class="hero-card-sub">
          已生成 5 条知识卡片、原文页码溯源与思维导图
        </p>
      </div>
    </div>

    <!-- 底部品牌与价值标语区 -->
    <div class="showcase-footer">
      <h2 class="showcase-brand">{{ appStore.brandName }}</h2>
      <p class="showcase-tagline">智能课程知识管理与 AI 辅助学习平台</p>
      <p class="showcase-sub">释放 AI 潜能，重塑知识结构</p>
      <div class="showcase-highlights">
        <span>多格式课程解析</span>
        <span class="star-sep">✦</span>
        <span>溯源问答 · 智能化高效学习</span>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.showcase-panel {
  position: relative;
  width: 50%;
  min-height: 100vh;
  padding: 40px 44px 36px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  align-items: center;
  overflow: hidden;
  background: linear-gradient(155deg, #0d1d52 0%, #193272 48%, #272d73 76%, #342978 100%);
  color: #f4f7ff;
  user-select: none;
  transition: background 280ms ease;
}

.showcase-panel.is-dark {
  background: linear-gradient(155deg, #050a1e 0%, #0b1638 48%, #121742 78%, #1a1545 100%);
  border-right: 1px solid rgba(56, 82, 138, 0.42);
}

.aurora {
  position: absolute;
  border-radius: 50%;
  filter: blur(80px);
  pointer-events: none;
}

.aurora-top {
  width: 420px;
  height: 420px;
  top: -110px;
  right: -80px;
  background: radial-gradient(circle, rgba(66, 134, 255, 0.36), transparent 70%);
}

.aurora-bottom {
  width: 460px;
  height: 460px;
  bottom: -140px;
  left: -90px;
  background: radial-gradient(circle, rgba(128, 92, 245, 0.34), transparent 70%);
}

.aurora-center {
  width: 340px;
  height: 340px;
  top: 26%;
  left: 24%;
  background: radial-gradient(circle, rgba(37, 197, 220, 0.22), transparent 70%);
}

.visual-stage {
  position: relative;
  width: 100%;
  max-width: 560px;
  height: 430px;
  margin-top: auto;
  margin-bottom: auto;
  z-index: 1;
}

.graph-svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
}

.pulse-node {
  animation: pulseFade 3.6s ease-in-out infinite;
  transform-origin: center;
}

.pulse-node.delay-1 {
  animation-delay: 1.1s;
}

.pulse-node.delay-2 {
  animation-delay: 2.2s;
}

@keyframes pulseFade {
  0%,
  100% {
    opacity: 0.65;
  }
  50% {
    opacity: 1;
  }
}

.float-chip {
  position: absolute;
  padding: 5px 14px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.02em;
  color: #e9f2ff;
  background: rgba(255, 255, 255, 0.1);
  border: 1px solid rgba(255, 255, 255, 0.22);
  backdrop-filter: blur(10px);
  box-shadow: 0 8px 20px rgba(7, 14, 38, 0.25);
}

.chip-ml {
  top: 104px;
  left: 42px;
  animation: floatSlow 6s ease-in-out infinite;
}

.chip-ds {
  top: 66px;
  right: 98px;
  animation: floatSlow 6.5s ease-in-out infinite 0.8s;
}

.chip-ai {
  bottom: 42px;
  right: 76px;
  animation: floatSlow 5.8s ease-in-out infinite 1.4s;
}

.neon-icon-tile {
  position: absolute;
  width: 48px;
  height: 48px;
  border-radius: 14px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: #ffffff;
  backdrop-filter: blur(10px);
  border: 1px solid rgba(255, 255, 255, 0.3);
}

.tile-book {
  top: 44px;
  left: 214px;
  transform: rotate(-10deg);
  background: linear-gradient(135deg, rgba(65, 200, 232, 0.85), rgba(92, 128, 255, 0.85));
  box-shadow: 0 10px 26px rgba(65, 200, 232, 0.38);
}

.tile-media {
  top: 214px;
  left: 34px;
  width: 44px;
  height: 44px;
  transform: rotate(-14deg);
  background: linear-gradient(135deg, rgba(84, 152, 255, 0.82), rgba(145, 102, 255, 0.82));
  box-shadow: 0 10px 24px rgba(100, 126, 255, 0.38);
}

.tile-note {
  bottom: 112px;
  right: 48px;
  transform: rotate(12deg);
  background: linear-gradient(135deg, rgba(136, 110, 255, 0.88), rgba(86, 184, 255, 0.82));
  box-shadow: 0 12px 28px rgba(136, 110, 255, 0.42);
}

.mini-chart-card {
  position: absolute;
  padding: 10px 12px 8px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.18);
  backdrop-filter: blur(14px);
  box-shadow: 0 14px 32px rgba(7, 13, 36, 0.3);
}

.chart-top-right {
  top: 116px;
  right: 36px;
  width: 158px;
}

.chart-bottom-left {
  bottom: 42px;
  left: 56px;
  width: 170px;
}

.chart-dots {
  display: flex;
  gap: 4px;
  margin-bottom: 6px;
}

.chart-dots span {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.32);
}

.mini-chart-svg {
  width: 100%;
  height: auto;
  display: block;
}

.ai-hero-card {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-54%, -46%);
  width: 288px;
  padding: 20px 22px;
  border-radius: 16px;
  background: linear-gradient(135deg, rgba(255, 255, 255, 0.16), rgba(255, 255, 255, 0.07));
  border: 1px solid rgba(255, 255, 255, 0.28);
  backdrop-filter: blur(18px);
  box-shadow:
    0 22px 48px rgba(6, 12, 34, 0.42),
    inset 0 1px 0 rgba(255, 255, 255, 0.28);
}

.hero-card-badge {
  width: 30px;
  height: 30px;
  border-radius: 9px;
  background: linear-gradient(135deg, #5e6cff, #9666ff);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 12px;
  box-shadow: 0 6px 16px rgba(108, 102, 255, 0.45);
}

.hero-card-text {
  margin: 0;
  font-size: 14px;
  line-height: 1.55;
  font-weight: 500;
  color: #ffffff;
}

.hero-card-sub {
  margin: 8px 0 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: rgba(226, 236, 255, 0.82);
}

@keyframes floatSlow {
  0%,
  100% {
    transform: translateY(0);
  }
  50% {
    transform: translateY(-6px);
  }
}

.showcase-footer {
  position: relative;
  z-index: 1;
  text-align: center;
  padding-top: 12px;
}

.showcase-brand {
  margin: 0;
  font-size: 32px;
  font-weight: 800;
  letter-spacing: 0.02em;
  color: #ffffff;
}

.showcase-tagline {
  margin: 10px 0 0;
  font-size: 15px;
  font-weight: 500;
  color: rgba(235, 242, 255, 0.92);
}

.showcase-sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: rgba(198, 212, 244, 0.78);
}

.showcase-highlights {
  margin-top: 22px;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: rgba(210, 223, 250, 0.8);
}

.star-sep {
  color: #7cc4ff;
}

@media (max-width: 960px) {
  .showcase-panel {
    display: none;
  }
}
</style>
