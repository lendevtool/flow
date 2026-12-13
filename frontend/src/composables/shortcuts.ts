import type { Ref } from 'vue'
import { onActivated, onDeactivated, onScopeDispose, watchEffect } from 'vue'

const saves = new Map<HTMLElement, () => void>()
const protectedInput = 'input[type=password],input[type=file],[autocomplete=one-time-code],[contenteditable]:not([contenteditable=false]),textarea,[data-editor],.monaco-editor,.cm-editor'

export function shortcutLabel(key: string) {
  return (/Mac|iPhone|iPad/.test(navigator.platform)
    ? '⌘ '
    : 'Ctrl + ') + key
}

// 只有显式注册的普通保存表单可处理快捷键。弹窗 DOM 销毁或页面停用后立即注销。
export function useSaveShortcut(anchor: Ref<HTMLElement | null>, enabled: () => boolean, save: () => void) {
  let active = true
  let current: HTMLElement | undefined
  function release() {
    if (current)
      saves.delete(current)
    current = undefined
  }
  function update() {
    release()
    if (active && anchor.value && enabled()) {
      current = anchor.value.closest<HTMLElement>('[role=dialog]') ?? anchor.value
      saves.set(current, save)
    }
  }
  watchEffect(update, { flush: 'post' })
  onDeactivated(() => {
    active = false
    release()
  })
  onActivated(() => {
    active = true
    update()
  })
  onScopeDispose(release)
}

export function installShortcuts(canSearch: () => boolean, search: () => void) {
  function handle(event: KeyboardEvent) {
    if (event.defaultPrevented || event.isComposing || event.keyCode === 229 || event.repeat
      || event.ctrlKey === event.metaKey || event.altKey || event.shiftKey || !(event.target instanceof HTMLElement)) {
      return
    }
    const key = event.key.toLowerCase()
    const target = event.target
    if (!['k', 's'].includes(key) || target.closest(protectedInput))
      return
    const visible = (node: Element) => !!node.getClientRects().length && !node.closest('[inert],[aria-hidden=true]')
    if ([
      ...document.querySelectorAll('[role=listbox],[role=menu],[role=alertdialog],[aria-expanded=true][role=combobox]'),
    ].some(node => visible(node) && !node.closest('[data-menu-search],.side-menu'))) {
      return
    }
    const dialogs = [
      ...document.querySelectorAll<HTMLElement>('[role=dialog], [aria-modal=true]'),
    ].filter(visible)
    if (key === 'k') {
      if (!canSearch() || (!target.closest('[data-menu-search]')
        && (dialogs.length || target.closest('input,select,[role=combobox]')))) {
        return
      }
      event.preventDefault()
      search()
      return
    }
    const dialog = target.closest<HTMLElement>('[role=dialog]')
    if (!dialog || dialogs.some(node => node !== dialog && !node.contains(dialog)) || target.closest('[role=combobox]'))
      return
    const save = saves.get(dialog)
    if (save) {
      event.preventDefault()
      save()
    }
  }
  window.addEventListener('keydown', handle)
  return () => window.removeEventListener('keydown', handle)
}
