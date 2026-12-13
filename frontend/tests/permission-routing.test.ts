import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { basicRoutes } from '@/router/basic-routes'
import { createPermissionGuard } from '@/router/guards/permission-guard'
import { useAuthStore } from '@/store'

const stores = vi.hoisted(() => ({
  auth: {
    accessToken: 'test-token',
    passwordChangeRequired: false,
    resetLoginState: vi.fn(),
  },
  user: {
    userInfo: null as object | null,
    setUser: vi.fn(),
  },
  permission: {
    accessRoutes: [] as { name: string, path: string, component: string }[],
    setPermissions: vi.fn(),
    resetPermission: vi.fn(),
    startup: 'idle',
    roleUnavailable: false,
    retryTarget: null,
  },
  tabs: {
    tabs: [] as { name: string, path: string }[],
    setTabs: vi.fn(),
  },
  validateMenuPath: vi.fn(),
  load: vi.fn(),
  profile: vi.fn(),
}))

vi.mock('@/store', () => ({
  useAuthStore: vi.fn(() => stores.auth),
  useUserStore: () => stores.user,
  usePermissionStore: () => stores.permission,
  useTabStore: () => stores.tabs,
}))
vi.mock('@/store/appearanceSync', () => ({
  restoreAccountAppearance: vi.fn(),
}))
vi.mock('@/store/helper', () => ({
  getPermissions: stores.load,
  getUserInfo: stores.profile,
}))
vi.mock('@/api', () => ({
  default: { validateMenuPath: stores.validateMenuPath },
}))
vi.mock('@/views/workbench/product-center/detail.vue', () => ({
  default: {
    render: () => null,
  },
}))
vi.mock('@/views/home/index.vue', () => ({
  default: {
    render: () => null,
  },
}))
vi.mock('@/views/login/index.vue', () => ({
  default: {
    render: () => null,
  },
}))
vi.mock('@/views/error-page/403.vue', () => ({
  default: {
    render: () => null,
  },
}))
vi.mock('@/views/error-page/404.vue', () => ({
  default: {
    render: () => null,
  },
}))

function testRouter() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: basicRoutes,
  })
  createPermissionGuard(router)
  return router
}

describe('菜单权限路由首次加载', () => {
  beforeEach(() => {
    vi.mocked(useAuthStore).mockClear()
    stores.auth.accessToken = 'test-token'
    stores.auth.resetLoginState.mockReset().mockImplementation(() => {
      stores.auth.accessToken = ''
    })
    stores.profile.mockReset().mockResolvedValue({ id: 1 })
    stores.user.userInfo = null
    stores.user.setUser.mockReset().mockImplementation((user: object) => {
      stores.user.userInfo = user
    })
    stores.permission.accessRoutes = []
    stores.tabs.tabs = []
    stores.tabs.setTabs.mockClear()
    stores.validateMenuPath.mockReset()
    stores.permission.startup = 'idle'
    stores.load.mockReset().mockResolvedValue({ menus: [], empty: false })
  })

  it('直接进入商品详情时无路由告警，注册后按原地址重新匹配', async () => {
    stores.permission.accessRoutes = [
      { name: 'ProductCenterDetail', path: '/workbench/products/:id', component: '/src/views/workbench/product-center/detail.vue' },
    ]
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    try {
      const router = testRouter()
      await router.push('/workbench/products/4?nodeKey=pack#steps')
      expect(router.currentRoute.value).toMatchObject({
        name: 'ProductCenterDetail',
        params: { id: '4' },
        query: { nodeKey: 'pack' },
        hash: '#steps',
      })
      expect(stores.validateMenuPath).not.toHaveBeenCalled()
      expect(warn).not.toHaveBeenCalled()
    }
    finally {
      warn.mockRestore()
    }
  })

  it('未登录直接进入商品详情时保留目标并跳转登录', async () => {
    stores.auth.accessToken = ''
    const router = testRouter()
    await router.push('/workbench/products/4?nodeKey=pack')
    expect(router.currentRoute.value).toMatchObject({
      name: 'Login',
      query: { redirect: '/workbench/products/4', nodeKey: 'pack' },
    })
    expect(stores.user.setUser).not.toHaveBeenCalled()
  })

  it('权限失败不注册用户或误判 403，重试保留地址与锚点', async () => {
    stores.load.mockRejectedValueOnce(new Error('timeout'))
    const router = testRouter()
    await router.push('/workbench/products/4?nodeKey=pack#steps')
    expect(stores.permission.startup).toBe('failed')
    expect(stores.user.setUser).not.toHaveBeenCalled()
    expect(stores.validateMenuPath).not.toHaveBeenCalled()
    stores.permission.accessRoutes = [
      { name: 'ProductCenterDetail', path: '/workbench/products/:id', component: '/src/views/workbench/product-center/detail.vue' },
    ]
    await router.replace(stores.permission.retryTarget!)
    expect(router.currentRoute.value.fullPath).toBe('/workbench/products/4?nodeKey=pack#steps')
    expect(stores.permission.startup).toBe('ready')
    expect(stores.load).toHaveBeenCalledTimes(2)
  })

  it('页面配置了不存在的组件时回滚本次动态路由并保留重试地址', async () => {
    stores.permission.accessRoutes = [
      { name: 'ProductCenterDetail', path: '/workbench/products/:id', component: '/src/views/workbench/product-center/detail.vue' },
      { name: 'Missing', path: '/missing', component: '/src/views/missing.vue' },
    ]
    const router = testRouter()
    await router.push('/workbench/products/4')
    expect(stores.permission.startup).toBe('failed')
    expect(stores.permission.retryTarget).toMatchObject({ path: '/workbench/products/4' })
    expect(router.hasRoute('ProductCenterDetail')).toBe(false)
    expect(stores.user.setUser).not.toHaveBeenCalled()
  })

  it('重新检查授权后重建动态路由、删除失效标签并返回原深链', async () => {
    const router = testRouter()
    const component = '/src/views/workbench/product-center/detail.vue'
    stores.permission.accessRoutes = [
      { name: 'Old', path: '/old', component },
    ]
    stores.validateMenuPath.mockResolvedValue({ data: true })
    const deep = '/workbench/products/4?nodeKey=price#price'
    await router.push(deep)
    expect(router.currentRoute.value.name).toBe('403')
    expect(router.hasRoute('Old')).toBe(true)
    const home = { name: 'Home', path: '/' }
    stores.tabs.tabs = [
      home,
      { name: 'Old', path: '/old' },
    ]
    stores.permission.accessRoutes = [
      { name: 'ProductCenterDetail', path: '/workbench/products/:id', component },
    ]
    stores.permission.startup = 'idle'
    await router.replace(deep)
    expect(stores.load).toHaveBeenCalledTimes(2)
    expect(router.currentRoute.value.fullPath).toBe(deep)
    expect(router.currentRoute.value.name).toBe('ProductCenterDetail')
    expect(router.hasRoute('Old')).toBe(false)
    expect(stores.tabs.setTabs).toHaveBeenLastCalledWith([home])
    expect(stores.validateMenuPath).toHaveBeenCalledOnce()
  })

  it('用户读取失败时即使有菜单也不能进入，成功返回空菜单可进入首页', async () => {
    stores.profile.mockRejectedValueOnce(new Error('offline'))
    const router = testRouter()
    await router.push('/')
    expect(stores.permission.startup).toBe('failed')
    expect(stores.user.setUser).not.toHaveBeenCalled()
    stores.load.mockResolvedValueOnce({ menus: [], empty: true })
    await router.replace(stores.permission.retryTarget!)
    expect(stores.permission.startup).toBe('empty')
    expect(router.currentRoute.value.name).toBe('Home')
  })

  it('角色停用显示针对性说明，恢复授权重试成功后清除提示', async () => {
    const router = testRouter()
    stores.load.mockRejectedValueOnce({ code: 11005 })
    await router.push('/?filter=mine')
    expect(stores.permission.roleUnavailable).toBe(true)
    expect(stores.permission.startup).toBe('failed')
    expect(stores.auth.resetLoginState).not.toHaveBeenCalled()
    await router.replace(stores.permission.retryTarget!)
    expect(stores.permission.roleUnavailable).toBe(false)
    expect(router.currentRoute.value.fullPath).toBe('/?filter=mine')
  })

  it('认证失效结束旧会话并返回登录页', async () => {
    stores.load.mockRejectedValueOnce({ code: 401 })
    const router = testRouter()
    await router.push('/workbench/products/4?nodeKey=price#price')
    expect(stores.auth.resetLoginState).toHaveBeenCalledOnce()
    expect(router.currentRoute.value.name).toBe('Login')
    expect(stores.user.setUser).not.toHaveBeenCalled()
    expect(stores.validateMenuPath).not.toHaveBeenCalled()
  })

  it('并发导航共享初始化，旧角色的迟到响应无法覆盖新角色', async () => {
    let release!: (value: object) => void
    stores.load.mockImplementationOnce(() => new Promise((resolve) => {
      release = resolve
    }))
    const router = testRouter()
    const first = router.push('/?one')
    await vi.waitFor(() => expect(stores.load).toHaveBeenCalledOnce())
    const second = router.push('/?two')
    await vi.waitFor(() => expect(useAuthStore).toHaveBeenCalledTimes(2))
    expect(stores.load).toHaveBeenCalledOnce()
    stores.auth.accessToken = 'second-token'
    stores.profile.mockResolvedValue({ id: 2 })
    await router.push('/?three')
    release({ menus: [], empty: true })
    await Promise.all([first, second])
    expect(stores.load).toHaveBeenCalledTimes(2)
    expect(stores.permission.startup).toBe('ready')
    expect(stores.user.setUser).toHaveBeenCalledExactlyOnceWith({ id: 2 })
    expect(router.currentRoute.value.fullPath).toBe('/?three')
  })

  it.each([
    [true, '403'],
    [false, '404'],
  ])('根据菜单校验结果 %s 保留 %s 跳转', async (exists, name) => {
    stores.validateMenuPath.mockResolvedValue({ data: exists })
    const router = testRouter()
    await router.push('/workbench/other?x=1')
    expect(router.currentRoute.value).toMatchObject({
      name,
      query: { path: '/workbench/other?x=1' },
    })
    expect(stores.validateMenuPath).toHaveBeenCalledWith('/workbench/other')
  })
})
