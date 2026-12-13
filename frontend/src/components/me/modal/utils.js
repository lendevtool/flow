// 使用当前标题栏的指针捕获，嵌套弹窗之间不共享 document 事件。
export function initDrag(bar, box) {
  if (!bar || !box)
    return
  let x = 0
  let y = 0
  bar.style.cursor = 'move'
  bar.style.touchAction = 'none'
  bar.onpointerdown = (event) => {
    if (event.button !== 0)
      return
    const rect = box.getBoundingClientRect()
    x = event.clientX - rect.left
    y = event.clientY - rect.top
    bar.setPointerCapture(event.pointerId)
  }
  bar.onpointermove = (event) => {
    if (!bar.hasPointerCapture(event.pointerId))
      return
    const { left, top } = box.getBoundingClientRect()
    const targetX = Math.max(0, Math.min(innerWidth - box.offsetWidth, event.clientX - x))
    const targetY = Math.max(0, Math.min(innerHeight - box.offsetHeight, event.clientY - y))
    box.style.left = `${(Number.parseFloat(box.style.left) || 0) + targetX - left}px`
    box.style.top = `${(Number.parseFloat(box.style.top) || 0) + targetY - top}px`
  }
}
