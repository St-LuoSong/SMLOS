<script setup lang="ts">
import { computed, useId } from 'vue'

withDefaults(
  defineProps<{
    size?: number
    variant?: 'badge' | 'mark'
  }>(),
  {
    size: 32,
    variant: 'badge',
  },
)

const uid = useId().replace(/[^a-zA-Z0-9_-]/g, '')
const bgGradId = computed(() => `smlos-bg-${uid}`)
const folioTopId = computed(() => `smlos-ft-${uid}`)
const folioBotId = computed(() => `smlos-fb-${uid}`)
const sparkGradId = computed(() => `smlos-sp-${uid}`)
</script>

<template>
  <svg
    class="smlos-logo-svg"
    :width="size"
    :height="size"
    viewBox="0 0 40 40"
    fill="none"
    xmlns="http://www.w3.org/2000/svg"
    role="img"
    aria-label="SMLOS 智学助手 Logo"
  >
    <defs>
      <linearGradient :id="bgGradId" x1="3" y1="2" x2="38" y2="38" gradientUnits="userSpaceOnUse">
        <stop offset="0%" stop-color="#5B5CF6" />
        <stop offset="56%" stop-color="#7C5CFF" />
        <stop offset="100%" stop-color="#3B82F6" />
      </linearGradient>
      <linearGradient :id="folioTopId" x1="10" y1="9" x2="29" y2="23" gradientUnits="userSpaceOnUse">
        <stop offset="0%" :stop-color="variant === 'badge' ? '#FFFFFF' : '#6366F1'" />
        <stop offset="100%" :stop-color="variant === 'badge' ? '#E0E7FF' : '#8B5CF6'" />
      </linearGradient>
      <linearGradient :id="folioBotId" x1="11" y1="19" x2="30" y2="32" gradientUnits="userSpaceOnUse">
        <stop offset="0%" :stop-color="variant === 'badge' ? '#C7D2FE' : '#4F46E5'" stop-opacity="0.92" />
        <stop offset="100%" :stop-color="variant === 'badge' ? '#A5F3FC' : '#38BDF8'" stop-opacity="0.96" />
      </linearGradient>
      <linearGradient :id="sparkGradId" x1="27" y1="6" x2="35" y2="14" gradientUnits="userSpaceOnUse">
        <stop offset="0%" stop-color="#A5F3FC" />
        <stop offset="100%" stop-color="#FFFFFF" />
      </linearGradient>
    </defs>

    <!-- 品牌圆角棱镜底托 -->
    <template v-if="variant === 'badge'">
      <rect x="1.5" y="1.5" width="37" height="37" rx="11" :fill="`url(#${bgGradId})`" />
      <rect
        x="2"
        y="2"
        width="36"
        height="36"
        rx="10.5"
        stroke="rgba(255,255,255,0.22)"
        stroke-width="1"
      />
      <!-- 顶部微弱玻璃高光 -->
      <path
        d="M12.5 2.2H27.5C32.8 2.2 37.8 6.8 37.8 12.2V14C31.5 11.2 21.5 10.6 2.2 14.5V12.2C2.2 6.8 7.2 2.2 12.5 2.2Z"
        fill="rgba(255,255,255,0.10)"
      />
    </template>

    <!-- 上棱镜折页（与下折页共同勾勒负空间「S」书页流线） -->
    <path
      d="M11.8 11.2C11.8 9.98 12.78 9 14 9H25.2C26.15 9 26.68 10.1 26.08 10.84L21.9 16.02C21.48 16.54 20.85 16.84 20.18 16.84H15.2C13.32 16.84 11.8 15.32 11.8 13.44V11.2Z"
      :fill="`url(#${folioTopId})`"
    />
    <!-- 中轴智识折痕连接翼 -->
    <path
      d="M12.4 17.75C12.4 16.95 13.05 16.3 13.85 16.3H24.6C26.75 16.3 28.5 18.05 28.5 20.2C28.5 22.35 26.75 24.1 24.6 24.1H15.6C14.7 24.1 14.2 23.06 14.78 22.38L17.95 18.7H13.85C13.05 18.7 12.4 18.55 12.4 17.75Z"
      :fill="`url(#${folioTopId})`"
      fill-opacity="0.94"
    />
    <!-- 下棱镜折页 -->
    <path
      d="M13.92 29.16L18.1 23.98C18.52 23.46 19.15 23.16 19.82 23.16H24.8C26.68 23.16 28.2 24.68 28.2 26.56V28.8C28.2 30.02 27.22 31 26 31H14.8C13.85 31 13.32 29.9 13.92 29.16Z"
      :fill="`url(#${folioBotId})`"
    />

    <!-- 右上角智算星轨光点（象征自主 AI Agent 节点） -->
    <path
      d="M30.5 7.4L31.45 9.85L33.9 10.8L31.45 11.75L30.5 14.2L29.55 11.75L27.1 10.8L29.55 9.85L30.5 7.4Z"
      :fill="`url(#${sparkGradId})`"
    />
    <circle cx="9.6" cy="28.6" r="1.55" fill="#A5F3FC" fill-opacity="0.88" />
  </svg>
</template>

<style scoped>
.smlos-logo-svg {
  display: inline-block;
  flex-shrink: 0;
  vertical-align: middle;
}
</style>
