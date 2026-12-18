/**
 * 极轻量、零事件拦截的滚动条边缘热区与滚动状态感知器。
 * - 不拦截任何原生 wheel / scroll / touch 事件（全部 passive: true）；
 * - 鼠标停留在内容空白区时不标记任何容器，保证界面 100% 通透无滚动条痕迹；
 * - 仅当鼠标进入可滚动容器右侧/底部的 16px 滚动条触发热区，或容器正在滚动时，
 *   为该容器临时设置 data-smlos-sb-hot="1" 以显现极简类椭圆悬浮滑块（零尺寸变更、零抖动）。
 */

const HOT_ATTR = 'data-smlos-sb-hot'
const HOTZONE_PX = 16
const SCROLL_HIDE_DELAY_MS = 750

let installed = false

function isScrollableElement(el: HTMLElement): { y: boolean; x: boolean } {
  if (el.classList.contains('no-scrollbar')) {
    return { y: false, x: false }
  }
  const canScrollY = el.scrollHeight > el.clientHeight + 1
  const canScrollX = el.scrollWidth > el.clientWidth + 1
  if (!canScrollY && !canScrollX) {
    return { y: false, x: false }
  }
  const style = window.getComputedStyle(el)
  const y = canScrollY && (style.overflowY === 'auto' || style.overflowY === 'scroll')
  const x = canScrollX && (style.overflowX === 'auto' || style.overflowX === 'scroll')
  return { y, x }
}

function findHotScrollbarContainer(target: EventTarget | null, clientX: number, clientY: number): HTMLElement | null {
  let node: HTMLElement | null = target instanceof HTMLElement ? target : null
  while (node) {
    const scrollable = isScrollableElement(node)
    if (scrollable.y || scrollable.x) {
      const rect = node.getBoundingClientRect()
      const nearRight = scrollable.y && clientX >= rect.right - HOTZONE_PX && clientX <= rect.right + 2 && clientY >= rect.top && clientY <= rect.bottom
      const nearBottom = scrollable.x && clientY >= rect.bottom - HOTZONE_PX && clientY <= rect.bottom + 2 && clientX >= rect.left && clientX <= rect.right
      if (nearRight || nearBottom) {
        return node
      }
    }
    if (node === document.documentElement) break
    node = node.parentElement
  }
  // 兜底检查根文档滚动
  const docEl = document.documentElement
  if (docEl.scrollHeight > docEl.clientHeight + 1 && clientX >= window.innerWidth - HOTZONE_PX) {
    return docEl
  }
  if (docEl.scrollWidth > docEl.clientWidth + 1 && clientY >= window.innerHeight - HOTZONE_PX) {
    return docEl
  }
  return null
}

export function installScrollbarHotzone(): void {
  if (installed || typeof window === 'undefined' || typeof document === 'undefined') return
  installed = true

  let hoveredEl: HTMLElement | null = null
  const scrollTimers = new WeakMap<HTMLElement, number>()
  const scrollingSet = new WeakSet<HTMLElement>()
  let rafId: number | null = null
  let lastX = -1
  let lastY = -1
  let lastTarget: EventTarget | null = null

  const clearIfIdle = (el: HTMLElement) => {
    if (hoveredEl !== el && !scrollingSet.has(el)) {
      el.removeAttribute(HOT_ATTR)
    }
  }

  const updateHover = () => {
    rafId = null
    const next = findHotScrollbarContainer(lastTarget, lastX, lastY)
    if (next === hoveredEl) return
    const prev = hoveredEl
    hoveredEl = next
    if (prev) clearIfIdle(prev)
    if (next) next.setAttribute(HOT_ATTR, '1')
  }

  window.addEventListener(
    'pointermove',
    (evt) => {
      lastX = evt.clientX
      lastY = evt.clientY
      lastTarget = evt.target
      if (rafId === null) {
        rafId = window.requestAnimationFrame(updateHover)
      }
    },
    { passive: true },
  )

  document.addEventListener(
    'pointerleave',
    () => {
      if (hoveredEl) {
        const prev = hoveredEl
        hoveredEl = null
        clearIfIdle(prev)
      }
    },
    { passive: true },
  )

  document.addEventListener(
    'scroll',
    (evt) => {
      const target = evt.target === document ? document.documentElement : evt.target
      if (!(target instanceof HTMLElement)) return
      if (target.classList.contains('no-scrollbar')) return
      scrollingSet.add(target)
      target.setAttribute(HOT_ATTR, '1')
      const existing = scrollTimers.get(target)
      if (existing !== undefined) {
        window.clearTimeout(existing)
      }
      const timer = window.setTimeout(() => {
        scrollingSet.delete(target)
        scrollTimers.delete(target)
        clearIfIdle(target)
      }, SCROLL_HIDE_DELAY_MS)
      scrollTimers.set(target, timer)
    },
    { capture: true, passive: true },
  )
}
