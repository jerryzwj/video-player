import { onBeforeUnmount } from 'vue'

/**
 * 横向滚动条：鼠标按住拖拽滚动、滚轮纵向转横向；拖拽位移超过阈值后抑制 click 误触。
 * 触屏/触控板保留原生滑动。在容器挂载后调用 bind(el) 绑定。
 */
export function useDragScroll() {
  let node: HTMLElement | null = null
  let startX = 0
  let startScroll = 0
  let dragging = false
  let moved = false

  function onPointerDown(e: PointerEvent): void {
    if (e.pointerType !== 'mouse') return
    dragging = true
    moved = false
    startX = e.clientX
    startScroll = node!.scrollLeft
    node!.classList.add('grabbing')
  }

  function onPointerMove(e: PointerEvent): void {
    if (!dragging) return
    const dx = e.clientX - startX
    if (Math.abs(dx) > 4) moved = true
    node!.scrollLeft = startScroll - dx
  }

  function endDrag(): void {
    dragging = false
    node?.classList.remove('grabbing')
  }

  function onClick(e: MouseEvent): void {
    if (moved) {
      e.stopPropagation()
      e.preventDefault()
      moved = false
    }
  }

  function onWheel(e: WheelEvent): void {
    if (e.deltaY === 0) return
    e.preventDefault()
    node!.scrollLeft += e.deltaY
  }

  function bind(el: HTMLElement): void {
    unbind()
    node = el
    el.addEventListener('pointerdown', onPointerDown)
    el.addEventListener('pointermove', onPointerMove)
    el.addEventListener('pointerup', endDrag)
    el.addEventListener('pointercancel', endDrag)
    el.addEventListener('pointerleave', endDrag)
    el.addEventListener('click', onClick, true)
    el.addEventListener('wheel', onWheel, { passive: false })
  }

  function unbind(): void {
    if (!node) return
    node.removeEventListener('pointerdown', onPointerDown)
    node.removeEventListener('pointermove', onPointerMove)
    node.removeEventListener('pointerup', endDrag)
    node.removeEventListener('pointercancel', endDrag)
    node.removeEventListener('pointerleave', endDrag)
    node.removeEventListener('click', onClick, true)
    node.removeEventListener('wheel', onWheel)
    node = null
  }

  onBeforeUnmount(unbind)

  return { bind }
}
