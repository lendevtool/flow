// @vitest-environment jsdom

import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { columnToken, useColumns } from '../src/components/me/crud/columns'
import { installShortcuts } from '../src/composables/shortcuts'
import { menuIndex, searchMenu } from '../src/layouts/navigation/menu'
import { useNavigation } from '../src/layouts/navigation/navigation'
import { clearRecent, identityKey, readCodes, savePreference } from '../src/layouts/navigation/preferences'
import { routeTabKey } from '../src/router/routeTabKey'
import { usePermissionStore, useUserStore } from '../src/store'
import { primaryPalette } from '../src/store/primaryPalette'
import { savedEnums } from '../src/views/workbench/todos/filters'

function login(id = 1, code = 'A') {
  useUserStore().setUser({
    id,
    currentRole: { code },
  })
}

function menu(code: string, name = code) {
  return {
    code,
    name,
    path: `/${code}`,
    type: 'MENU',
    enable: true,
    show: true,
  }
}

beforeEach(() => {
  setActivePinia(createPinia())
  vi.stubGlobal('$message', {
    warning: vi.fn(),
  })
  login()
  usePermissionStore().startup = 'ready'
})
afterEach(() => {
  localStorage.clear()
  sessionStorage.clear()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('带路径的纯目录只组织子菜单，跳转目录和有组件的父页面仍可访问', () => {
  const permissions = usePermissionStore()
  const child = {
    ...menu('Child'),
    component: '/src/views/home/index.vue',
  }
  permissions.setPermissions([
    {
      ...menu('Base', '基础功能'),
      path: '/base',
      children: [child],
    },
    {
      ...menu('Jump'),
      redirect: '/Child',
      children: [
        menu('Other'),
      ],
    },
    {
      ...menu('Page'),
      component: child.component,
      children: [
        menu('Hidden'),
      ],
    },
  ])

  expect(permissions.hasRoute('/base')).toBe(false)
  expect(permissions.hasRoute('/Child')).toBe(true)
  expect(permissions.hasRoute('/Jump')).toBe(true)
  expect(permissions.hasRoute('/Page')).toBe(true)
  expect(permissions.menus[0]).toMatchObject({
    key: 'Base',
    path: undefined,
    children: [
      { key: 'Child', path: '/Child' },
    ],
  })
})

it('只索引可访问的静态目标，按名称优先级和父级中英文检索', () => {
  const items = [
    menu('group', '系统'),
    {
      ...menu('UserMgt', '用户管理'),
      nameEn: 'Manage users',
    },
    menu('user', '用户'),
    {
      ...menu('hidden'),
      show: false,
    },
    menu('child'),
    {
      ...menu('button'),
      type: 'BUTTON',
    },
    menu('unregistered'),
    {
      ...menu('detail'),
      path: '/details/:id',
    },
    {
      ...menu('invalid'),
      path: '//other.example',
    },
  ]
  const nodes = items.map(({ code, path }) => ({ key: code, path }))
  const result = menuIndex([
    {
      key: 'group',
      children: nodes.slice(1, 3),
    },
    {
      ...nodes[3],
      children: [nodes[4]],
    },
    ...nodes.slice(5),
  ], new Map(items.map(item => [item.code, item])), code => code !== 'unregistered')
  const find = (term: string) => searchMenu(result, term, ['hidden', 'user', 'user']).map(entry => entry.code)
  expect(find('')).toEqual(['user', 'UserMgt'])
  expect(find('用户')).toEqual(['user', 'UserMgt'])
  expect(find(' 系统  ＵＳｅｒＳ ')).toEqual(['UserMgt'])
  expect(find('系统 另一个词')).toEqual([])
})

it('收藏限制与当前角色绑定，导航被取消不写入最近访问，撤权后不能重新打开', async () => {
  const items = Array.from({ length: 22 }, (_, i) => menu(`menu${i}`))
  const permissions = usePermissionStore()
  permissions.setPermissions(items)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: items.map(item => ({ name: item.code, path: item.path, component: {} })),
  })
  router.beforeEach(to => to.name !== 'menu21')
  const nav = useNavigation()
  const stop = nav.bind(router)
  try {
    items.forEach(item => nav.toggle(item.code))
    expect(nav.favorites).toHaveLength(20)
    expect(nav.favorites[0]).toBe('menu19')
    for (const item of items)
      await nav.navigate(item.code)
    expect(nav.recent).toHaveLength(10)
    expect(nav.recent[0]).toBe('menu20')
    login(1, 'B')
    expect(nav.favorites).toEqual([])
    expect(nav.recent).toEqual([])
    await nav.navigate('menu4')
    login(2)
    expect(nav.favorites).toEqual([])
    login()
    expect(nav.favorites[0]).toBe('menu19')
    permissions.setPermissions(items.slice(0, 5))
    await nav.navigate('menu19')
    await nextTick()
    expect(router.currentRoute.value.name).toBe('menu4')
    expect(nav.favorites).toHaveLength(5)
    clearRecent()
    expect(Object.keys(sessionStorage).filter(key => key.endsWith(':recent'))).toEqual([])
    expect(Object.keys(localStorage).filter(key => key.endsWith(':favorites'))).toHaveLength(1)
    permissions.startup = 'failed'
    expect(nav.entries.size).toBe(0)
    expect(identityKey()).toBe('')
  }
  finally {
    stop()
  }
})

function setupFavorites() {
  const items = [
    menu('one'),
    menu('two'),
  ]
  usePermissionStore().setPermissions(items)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: items.map(item => ({ name: item.code, path: item.path, component: {} })),
  })
  const nav = useNavigation()
  return {
    nav,
    stop: nav.bind(router),
    key: `${identityKey()}:favorites`,
  }
}

it('跨标签收藏按当前意图合并，不依赖 storage 事件先到达', async () => {
  const { nav, stop, key } = setupFavorites()
  try {
    savePreference(key, ['one'])
    await nav.toggle('two')
    expect(nav.favorites).toEqual(['two', 'one'])
    // 另一个标签已取消同一项，不应重新加回。
    savePreference(key, ['two'])
    await nav.toggle('one')
    expect(readCodes(key)).toEqual(['two'])
    localStorage.clear()
    window.dispatchEvent(new StorageEvent('storage', { key: null, storageArea: localStorage }))
    expect(nav.favorites).toEqual([])
  }
  finally {
    stop()
  }
})

it('浏览器禁止使用 Web Locks 时，收藏与取消仍可使用', async () => {
  const { nav, stop, key } = setupFavorites()
  vi.stubGlobal('navigator', {
    get locks() {
      throw new DOMException('denied', 'SecurityError')
    },
  })
  try {
    await nav.toggle('one')
    expect(readCodes(key)).toEqual(['one'])
    await nav.toggle('one')
    expect(readCodes(key)).toEqual([])
  }
  finally {
    stop()
  }
})

it('等待收藏写入时重新读取最新值，角色切换后放弃排队的旧操作', async () => {
  const { nav, stop, key } = setupFavorites()
  const request = vi.fn(async (_name: string, apply: () => void) => {
    await Promise.resolve()
    apply()
  })
  vi.stubGlobal('navigator', {
    locks: { request },
  })
  try {
    const first = nav.toggle('two')
    savePreference(key, ['one'])
    await first
    expect(request).toHaveBeenCalledWith(key, expect.any(Function))
    expect(readCodes(key)).toEqual(['two', 'one'])
    const clearing = nav.clear('favorites')
    login(1, 'other')
    await clearing
    expect(nav.favorites).toEqual([])
    expect(readCodes(key)).toEqual(['two', 'one'])
  }
  finally {
    stop()
  }
})

it('偏好损坏或禁止写入时可继续使用，常用筛选只接受已声明的枚举', () => {
  localStorage.setItem('invalid', '{')
  expect(readCodes('invalid')).toEqual([])
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new Error('quota')
  })
  savePreference('no-storage', ['A', 'B', 'A'])
  expect(readCodes('no-storage')).toEqual(['A', 'B'])
  savePreference('no-storage')
  expect(readCodes('no-storage')).toEqual([])
  expect(savedEnums({
    search: 'abc',
    origin: 'FLOW',
    status: 'TODAY',
    person: 3,
  })).toEqual({ origin: 'FLOW', status: 'TODAY' })
  expect(savedEnums({ origin: '__proto__', status: 'unknown' })).toEqual({})
})

it('锁定列不可隐藏，预览不落盘，动态列重配及无效分页采用默认值', () => {
  const token = columnToken('public1', '区域')
  const columns = (key = token) => useColumns('todo', () => [
    { key: 'title', title: '标题', locked: true },
    { key: 'priority', title: '优先级' },
    { key, title: '维度', optional: true },
  ], [20, 50])
  const settings = columns()
  settings.previewKeys(['title', token, 'priority'])
  expect([...settings.hidden.value]).toEqual(['priority'])
  expect(localStorage.length).toBe(0)
  settings.previewKeys()
  expect([...settings.hidden.value]).toEqual([token])
  settings.apply(['title', token, 'priority', 'old'])
  settings.resize(50)
  settings.resize(90)
  expect(columns().pageSize.value).toBe(50)
  expect(columns().saved.value).toEqual(['priority', token])
  const changed = columnToken('public1', '市场')
  expect(columns(changed).hidden.value.has(changed)).toBe(true)
  login(1, 'other')
  expect(columns().saved.value).toEqual([])
})

it('流程标签仅忽略声明的定位参数，保留业务对象和锚点', () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { name: 'WorkflowMine', path: '/flow', component: {} },
    ],
  })
  const route = router.resolve('/flow?scope=STARTED&todo=4&id=3&mode=task&host=7#top')
  expect(routeTabKey(router, route)).toBe('/flow?host=7#top')
})

it('仅接管可用的快捷键，忽略组合输入、长按、输入框和未注册的保存', () => {
  const search = vi.fn()
  const stop = installShortcuts(() => true, search)
  function press(options: Partial<KeyboardEvent>, target = document.body) {
    return target.dispatchEvent(new KeyboardEvent('keydown', {
      bubbles: true,
      cancelable: true,
      key: 'k',
      ctrlKey: true,
      ...options,
    }))
  }
  const input = document.body.appendChild(document.createElement('input'))
  try {
    expect(press({ isComposing: true })).toBe(true)
    expect(press({ repeat: true })).toBe(true)
    expect(press({ altKey: true })).toBe(true)
    expect(press({}, input)).toBe(true)
    expect(press({ key: 's' })).toBe(true)
    expect(press({ ctrlKey: false, metaKey: true })).toBe(false)
    expect(search).toHaveBeenCalledTimes(1)
  }
  finally {
    input.remove()
    stop()
  }
  expect(press({})).toBe(true)
})

it('保留浅色默认主色，深色选取较亮的同色系色阶', () => {
  expect(primaryPalette('#316C72', false).primary.toUpperCase()).toBe('#316C72')
  expect(primaryPalette('#316C72', true).primary.toUpperCase()).toBe('#79A8AA')
})
