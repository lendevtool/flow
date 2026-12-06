import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { basicRoutes } from '@/router/basic-routes'
import { createPermissionGuard } from '@/router/guards/permission-guard'

const stores = vi.hoisted(() => ({
  auth: { accessToken: 'test-token', passwordChangeRequired: false },
  user: {
    userInfo: null as object | null,
    setUser: vi.fn(),
  },
  permission: {
    accessRoutes: [] as { name: string, path: string, component: string }[],
    setPermissions: vi.fn(),
  },
  validateMenuPath: vi.fn(),
}))

vi.mock('@/store', () => ({
  useAuthStore: () => stores.auth,
  useUserStore: () => stores.user,
  usePermissionStore: () => stores.permission,
}))
vi.mock('@/store/appearanceSync', () => ({
  restoreAccountAppearance: vi.fn(),
}))
vi.mock('@/store/helper', () => ({
  getPermissions: async () => [],
  getUserInfo: async () => ({}),
}))
vi.mock('@/api', () => ({
  default: { validateMenuPath: stores.validateMenuPath },
}))
vi.mock('@/views/workbench/product-center/detail.vue', () => ({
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
    stores.auth.accessToken = 'test-token'
    stores.user.userInfo = null
    stores.user.setUser.mockReset().mockImplementation((user: object) => {
      stores.user.userInfo = user
    })
    stores.permission.accessRoutes = []
    stores.validateMenuPath.mockReset()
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
