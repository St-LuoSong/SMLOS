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
const MAX_RADIUS = 3.35
const EFFECT_RADIUS = 170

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
let timeTick = 0
let resizeObserver: ResizeObserver | null = null

function getPalette() {
  const isDark = themeStore.resolvedTheme === 'dark'
  if (isDark) {
    return {
      baseDot: [112, 142, 198, 0.24] as const,
      waveBlue: [84, 166, 255] as const,
      waveWhite: [224, 242, 255] as const,
      activeDot: [84, 166, 255] as const,
      accentDot: [152, 122, 255] as const,
      glowInner: 'rgba(84, 166, 255, 0.2)',
      glowMid: 'rgba(139, 108, 255, 0.09)',
      ringStroke: 'rgba(126, 188, 255, 0.34)',
      outerRingStroke: 'rgba(164, 214, 255, 0.16)',
      bandBlue: 'rgba(67, 139, 255, 0.13)',
      bandWhite: 'rgba(216, 240, 255, 0.08)',
    }
  }
  return {
    baseDot: [132, 152, 192, 0.28] as const,
    waveBlue: [65, 118, 236] as const,
    waveWhite: [255, 255, 255] as const,
    activeDot: [65, 105, 225] as const,
    accentDot: [128, 103, 232] as const,
    glowInner: 'rgba(65, 105, 225, 0.15)',
    glowMid: 'rgba(128, 103, 232, 0.08)',
    ringStroke: 'rgba(72, 114, 232, 0.28)',
    outerRingStroke: 'rgba(128, 103, 232, 0.15)',
    bandBlue: 'rgba(72, 134, 255, 0.11)',
    bandWhite: 'rgba(255, 255, 255, 0.58)',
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
  const isDark = themeStore.resolvedTheme === 'dark'

  // 1. 柔和蓝白流光带（在点阵底面缓缓斜向漂浮）
  const flowX1 = width * (0.5 + 0.36 * Math.sin(timeTick * 0.42))
  const flowY1 = height * (0.42 + 0.32 * Math.cos(timeTick * 0.35))
  const flowR1 = Math.max(width, height) * 0.48
  const g1 = ctx.createRadialGradient(flowX1, flowY1, 10, flowX1, flowY1, flowR1)
  g1.addColorStop(0, palette.bandBlue)
  g1.addColorStop(0.55, palette.bandWhite)
  g1.addColorStop(1, 'rgba(65, 105, 225, 0)')
  ctx.fillStyle = g1
  ctx.fillRect(0, 0, width, height)

  const flowX2 = width * (0.5 - 0.34 * Math.cos(timeTick * 0.31 + 1.1))
  const flowY2 = height * (0.58 + 0.28 * Math.sin(timeTick * 0.38 + 0.7))
  const flowR2 = Math.max(width, height) * 0.42
  const g2 = ctx.createRadialGradient(flowX2, flowY2, 8, flowX2, flowY2, flowR2)
  g2.addColorStop(0, palette.bandWhite)
  g2.addColorStop(0.5, palette.bandBlue)
  g2.addColorStop(1, 'rgba(255, 255, 255, 0)')
  ctx.fillStyle = g2
  ctx.fillRect(0, 0, width, height)

  // 2. 鼠标环形光效背景（柔和径向光晕 + 双层动态光环）
  if (hoverStrength > 0.01 && smoothX > -500 && smoothY > -500) {
    const glowRadius = EFFECT_RADIUS * 1.18
    const grad = ctx.createRadialGradient(smoothX, smoothY, 4, smoothX, smoothY, glowRadius)
    grad.addColorStop(0, palette.glowInner)
    grad.addColorStop(0.5, palette.glowMid)
    grad.addColorStop(1, 'rgba(65, 105, 225, 0)')
    ctx.globalAlpha = hoverStrength
    ctx.fillStyle = grad
    ctx.beginPath()
    ctx.arc(smoothX, smoothY, glowRadius, 0, Math.PI * 2)
    ctx.fill()

    const innerRingR = 54 + Math.sin(timeTick * 2.4) * 4.5
    ctx.strokeStyle = palette.ringStroke
    ctx.lineWidth = 1.3
    ctx.beginPath()
    ctx.arc(smoothX, smoothY, innerRingR, 0, Math.PI * 2)
    ctx.stroke()

    const outerRingR = 100 + Math.sin(timeTick * 1.9 + 1.2) * 8
    ctx.strokeStyle = palette.outerRingStroke
    ctx.lineWidth = 1
    ctx.beginPath()
    ctx.arc(smoothX, smoothY, outerRingR, 0, Math.PI * 2)
    ctx.stroke()
    ctx.globalAlpha = 1
  }

  // 3. 科技感点阵网格（持续蓝白流光波 + 鼠标滑过动态放大与单点光环）
  const offsetX = (width % SPACING) / 2
  const offsetY = (height % SPACING) / 2
  const [br, bg, bb, ba] = palette.baseDot
  const [wbR, wbG, wbB] = palette.waveBlue
  const [wwR, wwG, wwB] = palette.waveWhite
  const [ar, ag, ab] = palette.activeDot
  const [pr, pg, pb] = palette.accentDot

  for (let y = offsetY; y <= height; y += SPACING) {
    for (let x = offsetX; x <= width; x += SPACING) {
      // 斜向流动的蓝白流光波
      const diag = (x * 0.012 + y * 0.01) - timeTick * 1.45
      const waveRaw = (Math.sin(diag) + 1) * 0.5
      const shimmer = Math.pow(waveRaw, 4.5) // 形成清晰柔和的光带波峰

      const whiteMix = (Math.sin(x * 0.008 - y * 0.011 + timeTick * 0.9) + 1) * 0.5
      const shimmerR = wbR + (wwR - wbR) * (isDark ? whiteMix * 0.65 : whiteMix * 0.28)
      const shimmerG = wbG + (wwG - wbG) * (isDark ? whiteMix * 0.65 : whiteMix * 0.28)
      const shimmerB = wbB + (wwB - wbB) * (isDark ? whiteMix * 0.65 : whiteMix * 0.28)

      let radius = BASE_RADIUS + shimmer * 0.65
      let r = Math.round(br + (shimmerR - br) * shimmer * 0.85)
      let g = Math.round(bg + (shimmerG - bg) * shimmer * 0.85)
      let b = Math.round(bb + (shimmerB - bb) * shimmer * 0.85)
      let alpha = ba + shimmer * (isDark ? 0.36 : 0.26)

      // 叠加鼠标滑过动态增大 + 蓝紫光环
      if (hoverStrength > 0.01 && smoothX > -500) {
        const dx = x - smoothX
        const dy = y - smoothY
        const dist = Math.hypot(dx, dy)
        if (dist < EFFECT_RADIUS) {
          const norm = 1 - dist / EFFECT_RADIUS
          const ease = norm * norm * (3 - 2 * norm) * hoverStrength
          radius = Math.max(radius, BASE_RADIUS + (MAX_RADIUS - BASE_RADIUS) * ease)

          const colorBlend = Math.min(1, Math.max(0, (dx / EFFECT_RADIUS + 1) * 0.5))
          const targetR = ar + (pr - ar) * colorBlend
          const targetG = ag + (pg - ag) * colorBlend
          const targetB = ab + (pb - ab) * colorBlend

          r = Math.round(r + (targetR - r) * ease)
          g = Math.round(g + (targetG - g) * ease)
          b = Math.round(b + (targetB - b) * ease)
          alpha = Math.min(0.95, alpha + (0.88 - alpha) * ease)

          if (ease > 0.38) {
            ctx.beginPath()
            ctx.arc(x, y, radius + 3.4 * ease, 0, Math.PI * 2)
            ctx.strokeStyle = `rgba(${r}, ${g}, ${b}, ${(0.28 * ease).toFixed(3)})`
            ctx.lineWidth = 0.9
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
  timeTick += 0.018
  if (smoothX < -500 && mouseX > -500) {
    smoothX = mouseX
    smoothY = mouseY
  } else if (mouseX > -500) {
    smoothX += (mouseX - smoothX) * 0.2
    smoothY += (mouseY - smoothY) * 0.2
  }

  hoverStrength += (targetStrength - hoverStrength) * 0.14
  if (targetStrength === 0 && hoverStrength < 0.008) {
    hoverStrength = 0
    smoothX = -9999
    smoothY = -9999
  }

  drawFrame()
  rafId = requestAnimationFrame(animate)
}

function handleMouseMove(evt: MouseEvent) {
  const canvas = canvasRef.value
  if (!canvas) return
  const rect = canvas.getBoundingClientRect()
  mouseX = evt.clientX - rect.left
  mouseY = evt.clientY - rect.top
  targetStrength = 1
}

function handleMouseLeave() {
  targetStrength = 0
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
  rafId = requestAnimationFrame(animate)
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
