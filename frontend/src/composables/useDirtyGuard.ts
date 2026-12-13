import { inject, onActivated, onDeactivated, onScopeDispose, watch } from 'vue'
import { routeLocationKey, routerKey } from 'vue-router'
import { t } from '@/i18n'
import { routeTabKey } from '@/router/routeTabKey'
import { focusCancel } from './useConfirmAction'

export function confirmDiscard(content: string, title = t('存在未提交的修改')) {
  return new Promise<boolean>((resolve) => {
    window.$dialog.warning({
      ...focusCancel(),
      title,
      content,
      negativeText: t('继续编辑'),
      positiveText: t('放弃修改'),
      onPositiveClick: () => resolve(true),
      onAfterLeave: () => resolve(false),
    })
  })
}

interface Editor {
  tab?: string
  title?: string
  active: boolean
  busy: () => boolean
}
const editors = new Set<Editor>()
let closing: { from: string, to: string, approved: Set<Editor> } | undefined
let asking = false

function preventUnload(event: BeforeUnloadEvent) {
  event.preventDefault()
  event.returnValue = true
}

/** 路由、重载和主动退出共用保护，页面真正停用后再销毁编辑内容。 */
export function useDirtyGuard(dirty: () => boolean, busy: () => boolean) {
  const router = inject(routerKey, null)
  const route = inject(routeLocationKey, null)
  const editor: Editor = {
    tab: router && route
      ? routeTabKey(router, route)
      : route?.fullPath,
    title: typeof route?.meta.title === 'string'
      ? route.meta.title
      : route?.name?.toString(),
    active: true,
    busy,
  }
  onActivated(() => {
    editor.active = true
  })
  onDeactivated(() => {
    editor.active = false
  })
  function unregister() {
    editors.delete(editor)
    if (!editors.size)
      window.removeEventListener('beforeunload', preventUnload)
  }
  watch(() => busy() || dirty(), (changed) => {
    if (changed) {
      editors.add(editor)
      window.addEventListener('beforeunload', preventUnload)
    }
    else {
      unregister()
    }
  }, { immediate: true, flush: 'sync' })
  onScopeDispose(unregister)
}

function idle(items: Editor[]) {
  if (!items.some(item => item.busy()))
    return true
  window.$message.warning(t('操作尚未完成，请稍后再试'))
  return false
}

async function approve(items: Editor[]) {
  if (!items.length)
    return true
  if (asking || !idle(items))
    return false
  asking = true
  try {
    const titles = [
      ...new Set(items.map(item => item.title).filter(Boolean)),
    ]
    const message = t('离开将丢失未提交的表单内容、意见和附件修改。')
    return await confirmDiscard([message, ...titles].join(' ')) && idle(items)
  }
  finally {
    asking = false
  }
}

export function canLeaveEditor() {
  return approve([...editors].filter(item => item.active))
}

export function canNavigate(from: string, to: string) {
  const current = [...editors].filter(item => item.active)
  if (closing?.from === from && closing.to === to)
    return current.every(item => closing?.approved.has(item)) && idle([...closing.approved])
  return approve(current)
}

// 只在这次导航期间复用同一批编辑器的确认。其他导航、后加入的编辑器均不继承。
export async function closeWithEditors(keys: string[], remove: () => void, navigation?: {
  from: string
  to: string
  push: () => Promise<unknown>
}) {
  if (closing || asking)
    return
  const affected = () => [...editors].filter(item => (navigation && item.active) || (item.tab && keys.includes(item.tab)))
  const items = affected()
  if (items.length && !(await approve(items)))
    return
  const approved = new Set(items)
  if (!affected().every(item => approved.has(item)))
    return
  if (navigation) {
    closing = { ...navigation, approved }
    try {
      if (await navigation.push())
        return
    }
    finally {
      closing = undefined
    }
  }
  remove()
}

export function clearEditors() {
  closing = undefined
  editors.clear()
  if (typeof window !== 'undefined')
    window.removeEventListener('beforeunload', preventUnload)
}
