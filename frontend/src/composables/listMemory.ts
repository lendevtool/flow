import type { DataTableInst } from 'naive-ui'
import { nextTick, onActivated, onScopeDispose } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { identityKey } from '@/layouts/navigation/preferences'
import { routeTabKey } from '@/router/routeTabKey'
import { usePermissionStore, useTabStore } from '@/store'

interface Position {
  left: number
  top: number
  outer: number
  list?: number
  row?: string
  action?: number
}

interface Item {
  owner: string
  code: string
  tab: string
  state: unknown
  position: Position
}
const snapshots = new Map<string, Item>()

export function pruneLists(owner: string, tabs: Set<string>, resources: ReadonlyMap<string, unknown>) {
  for (const [key, item] of snapshots) {
    if (item.owner !== owner || !tabs.has(item.tab) || !resources.has(item.code))
      snapshots.delete(key)
  }
}

const rowActions = 'button:not(:disabled),a[href],[tabindex="0"]'

function listIdentity(code: string) {
  const owner = identityKey()
  const tab = routeTabKey(useRouter(), useRoute())
  return {
    owner,
    tab,
    key: JSON.stringify([owner, code, tab]),
  }
}

export function previousList<T>(code: string) {
  return snapshots.get(listIdentity(code).key)?.state as T | undefined
}

// 仅在已声明的列表内创建，调用方只传已应用的查询投影。
export function useListMemory<T>(code: string, ignorePrevious = false) {
  const route = useRoute()
  const tabs = useTabStore()
  const permissions = usePermissionStore()
  const { owner, tab, key } = listIdentity(code)
  const previous = ignorePrevious
    ? undefined
    : snapshots.get(key)
  const position = previous
    ? { ...previous.position }
    : { left: 0, top: 0, outer: 0 } as Position
  let disposed = false
  let outer: HTMLElement | null = null
  let scrollTable: DataTableInst | undefined
  let root: HTMLElement | undefined
  function save(state: T) {
    if (!owner || identityKey() !== owner || !permissions.resourcesByCode.has(code)
      || !tabs.tabs.some((item: { key?: string, path: string }) => (item.key ?? item.path) === tab)) {
      return
    }
    snapshots.set(key, { owner, code, tab, state, position })
  }
  function trackOuter() {
    position.outer = outer?.scrollTop ?? 0
  }
  function scrollList(event: Event) {
    if (event.target instanceof HTMLElement)
      position.list = event.target.scrollTop
  }
  function scroll(event: Event) {
    if (event.target instanceof HTMLElement) {
      position.top = event.target.scrollTop
      position.left = event.target.scrollLeft
    }
  }
  function rowProps(row: { id: string | number }) {
    function remember(event: Event) {
      if (!(event.currentTarget instanceof HTMLElement) || !(event.target instanceof Element))
        return
      position.row = String(row.id)
      const action = event.target.closest(rowActions)
      position.action = Array.from(event.currentTarget.querySelectorAll(rowActions)).findIndex(node => node === action)
    }
    return {
      'data-list-row': String(row.id),
      'onFocusin': remember,
      'onClick': remember,
    }
  }
  function restoreFocus() {
    if (disposed || !root?.isConnected || route.name !== code || document.querySelector('[role="dialog"]'))
      return
    if (outer)
      outer.scrollTop = position.outer
    root.scrollTop = position.list ?? 0
    scrollTable?.scrollTo({ top: position.top, left: position.left })
    if (!position.row || document.activeElement !== document.body)
      return
    const row = Array.from(root.querySelectorAll<HTMLElement>('[data-list-row]')).find(node => node.dataset.listRow === position.row)
    const target = row?.querySelectorAll<HTMLElement>(rowActions)[position.action ?? 0] ?? root.closest('main')?.querySelector<HTMLElement>('h2')
    target?.focus({ preventScroll: true })
  }
  async function attach(element: HTMLElement, table: DataTableInst, restore: boolean) {
    await nextTick()
    if (disposed || !element)
      return
    root = element
    scrollTable = table
    if (!outer) {
      outer = element.closest<HTMLElement>('[data-page-body]')
      outer?.addEventListener('scroll', trackOuter)
    }
    if (restore) {
      restoreFocus()
    }
    else {
      position.row = undefined
      position.left = position.top = 0
    }
  }
  onActivated(() => {
    if (root)
      void nextTick(restoreFocus)
  })
  onScopeDispose(() => {
    disposed = true
    outer?.removeEventListener('scroll', trackOuter)
  })
  return {
    previous: previous?.state as T | undefined,
    save,
    scrollList,
    scroll,
    rowProps,
    attach,
  }
}
