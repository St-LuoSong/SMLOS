<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useThemeStore } from '@/stores/theme'

const props = defineProps<{
  containerEl?: HTMLElement | null
}>()

const themeStore = useThemeStore()
const canvasRef = ref<HTMLCanvasElement | null>(null)

const SPACING = 26
const BASE_RADIUS = 1.15
const MAX_RADIUS = 3.25
const EFFECT_RADIUS = 165

let rafId = 0
let width = 0
let height = 0
let dpr = 1
let mouseX = -9999
let mouseY = -9999
let smoothX = -9999
let smoothY = -9999
let hoverStrength = 0
let targetStrength = 0
let pulsePhase = 0
let resizeObserver: ResizeObserver | null = null

function getPalette() {
  const isDark = themeStore.resolvedTheme === 'dark'
  if (isDark) {
    return {
      baseDot: [110, 136, 188, 0.24] as const,
      activeDot: [99, 152, 255] as const,
      accentDot: [152, 118, 255] as const,
      glowInner: 'rgba(67, 139, 255, 0.16)',
      glowMid: 'rgba(139, 108, 255, 0.08)',
      ringStroke: 'rgba(99, 152, 255, 0.28)',
      outerRingStroke: 'rgba(139, 108, 255, 0.15)',
    }
  }
  return {
    baseDot: [130, 148, 186, 0.28] as const,
    activeDot: [65, 105, 225] as const,
    accentDot: [128, 103, 232] as const,
    glowInner: 'rgba(65, 105, 225, 0.13)',
    glowMid: 'rgba(128, 103, 232, 0.07)',
    ringStroke: 'rgba(79, 114, 232, 0.24)',
    outerRingStroke: 'rgba(128, 103, 232, 0.14)',
  }
}

function resizeCanvas() {
  const canvas = canvasRef.value
  if (!canvas) return
  const parent = canvas.parentElement
  if (!parent) return
  const rect = parent.getBoundingClientRect()
  width = Math.max(1, Math.floor(rect.width))
  height = Math.max(1, Math.floor(rect.height))
  dpr = Math.min(window.devicePixelRatio || 1, 2)
  canvas.width = Math.floor(width * dpr)
  canvas.height = Math.floor(height * dpr)
  drawFrame()
}

function drawFrame() {
  const canvas = canvasRef.value
  if (!canvas) return
  const ctx = canvas.getContext('2d')
  if (!ctx) return

  ctx.save()
  ctx.scale(dpr, dpr)
  ctx.clearRect(0, 0, width, height)

  const palette = getPalette()

  // 1. 鼠标环形光效背景（柔和径向光晕 + 双层动态光环）
  if (hoverStrength > 0.01 && smoothX > -500 && smoothY > -500) {
    const glowRadius = EFFECT_RADIUS * 1.15
    const grad = ctx.createRadialGradient(smoothX, smoothY, 4, smoothX, smoothY, glowRadius)
    grad.addColorStop(0, palette.glowInner)
    grad.addColorStop(0.5, palette.glowMid)
    grad.addColorStop(1, 'rgba(65, 105, 225, 0)')
    ctx.globalAlpha = hoverStrength
    ctx.fillStyle = grad
    ctx.beginPath()
    ctx.arc(smoothX, smoothY, glowRadius, 0, Math.PI * 2)
    ctx.fill()

    // 内环与呼吸扩散外环
    const innerRingR = 54 + Math.sin(pulsePhase) * 4
    ctx.strokeStyle = palette.ringStroke
    ctx.lineWidth = 1.25
    ctx.beginPath()
    ctx.arc(smoothX, smoothY, innerRingR, 0, Math.PI * 2)
    ctx.stroke()

    const outerRingR = 98 + Math.sin(pulsePhase * 0.8 + 1.2) * 8
    ctx.strokeStyle = palette.outerRingStroke
    ctx.lineWidth = 1
    ctx.beginPath()
    ctx.arc(smoothX, smoothY, outerRingR, 0, Math.PI * 2)
    ctx.stroke()
    ctx.globalAlpha = 1
  }

  // 2. 科技感点阵网格（鼠标附近动态放大 + 蓝紫高亮 + 微弱光环）
  const offsetX = (width % SPACING) / 2
  const offsetY = (height % SPACING) / 2
  const [br, bg, bb, ba] = palette.baseDot
  const [ar, ag, ab] = palette.activeDot
  const [pr, pg, pb] = palette.accentDot

  for (let y = offsetY; y <= height; y += SPACING) {
    for (let x = offsetX; x <= width; x += SPACING) {
      let radius = BASE_RADIUS
      let r = br
      let g = bg
      let b = bb
      let alpha = ba

      if (hoverStrength > 0.01 && smoothX > -500) {
        const dx = x - smoothX
        const dy = y - smoothY
        const dist = Math.hypot(dx, dy)
        if (dist < EFFECT_RADIUS) {
          const norm = 1 - dist / EFFECT_RADIUS
          // 二次平滑缓动，使中心放大更有层次感
          const ease = norm * norm * (3 - 2 * norm) * hoverStrength
          radius = BASE_RADIUS + (MAX_RADIUS - BASE_RADIUS) * ease

          // 根据水平方向在主蓝与极光紫之间自然渐变
          const colorBlend = Math.min(1, Math.max(0, (dx / EFFECT_RADIUS + 1) * 0.5))
          const targetR = ar + (pr - ar) * colorBlend
          const targetG = ag + (pg - ag) * colorBlend
          const targetB = ab + (pb - ab) * colorBlend

          r = Math.round(br + (targetR - br) * ease)
          g = Math.round(bg + (targetG - bg) * ease)
          b = Math.round(bb + (targetB - bb) * ease)
          alpha = ba + (0.85 - ba) * ease

          // 最靠近鼠标的点附带极细腻单点环形光晕
          if (ease > 0.42) {
            ctx.beginPath()
            ctx.arc(x, y, radius + 3.2 * ease, 0, Math.PI * 2)
            ctx.strokeStyle = `rgba(${r}, ${g}, ${b}, ${(0.24 * ease).toFixed(3)})`
            ctx.lineWidth = 0.85
            ctx.stroke()
          }
        }
      }

      ctx.beginPath()
      ctx.arc(x, y, radius, 0, Math.PI * 2)
      ctx.fillStyle = `rgba(${r}, ${g}, ${b}, ${alpha.toFixed(3)})`
      ctx.fill()
    }
  }

  ctx.restore()
}

function animate() {
  pulsePhase += 0.045
  if (smoothX < -500 && mouseX > -500) {
    smoothX = mouseX
    smoothY = mouseY
  } else if (mouseX > -500) {
    smoothX += (mouseX - smoothX) * 0.2
    smoothY += (mouseY - smoothY) * 0.2
  }

  hoverStrength += (targetStrength - hoverStrength) * 0.14
  drawFrame()

  const stillMoving =
    targetStrength > 0.01 ||
    hoverStrength > 0.01 ||
    (mouseX > -500 && (Math.abs(mouseX - smoothX) > 0.4 || Math.abs(mouseY - smoothY) > 0.4))

  if (stillMoving) {
    rafId = requestAnimationFrame(animate)
  } else {
    rafId = 0
    hoverStrength = 0
    smoothX = -9999
    smoothY = -9999
    drawFrame()
  }
}

function ensureAnimating() {
  if (!rafId) {
    rafId = requestAnimationFrame(animate)
  }
}

function handleMouseMove(evt: MouseEvent) {
  const canvas = canvasRef.value
  if (!canvas) return
  const rect = canvas.getBoundingClientRect()
  mouseX = evt.clientX - rect.left
  mouseY = evt.clientY - rect.top
  targetStrength = 1
  ensureAnimating()
}

function handleMouseLeave() {
  targetStrength = 0
  ensureAnimating()
}

let boundTarget: HTMLElement | null = null

function bindPointerEvents(target: HTMLElement | null) {
  if (boundTarget) {
    boundTarget.removeEventListener('mousemove', handleMouseMove)
    boundTarget.removeEventListener('mouseleave', handleMouseLeave)
    boundTarget = null
  }
  if (target) {
    target.addEventListener('mousemove', handleMouseMove, { passive: true })
    target.addEventListener('mouseleave', handleMouseLeave, { passive: true })
    boundTarget = target
  }
}

onMounted(() => {
  resizeCanvas()
  const target = props.containerEl || canvasRef.value?.parentElement || null
  bindPointerEvents(target)
  if (canvasRef.value?.parentElement && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => resizeCanvas())
    resizeObserver.observe(canvasRef.value.parentElement)
  }
})

watch(
  () => props.containerEl,
  (el) => {
    bindPointerEvents(el || canvasRef.value?.parentElement || null)
  },
)

watch(
  () => themeStore.resolvedTheme,
  () => {
    drawFrame()
  },
)

onBeforeUnmount(() => {
  if (rafId) {
    cancelAnimationFrame(rafId)
  }
  bindPointerEvents(null)
  resizeObserver?.disconnect()
})
</script>

<template>
  <canvas ref="canvasRef" class="dot-grid-canvas" aria-hidden="true" />
</template>

<style scoped>
.dot-grid-canvas {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
  z-index: 0;
}
</style>
