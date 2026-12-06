import api from '@/api'
import { UNMATCHED_ROUTE } from '@/router/basic-routes'
import { useAuthStore, usePermissionStore, useUserStore } from '@/store'
import { restoreAccountAppearance } from '@/store/appearanceSync'
import { getPermissions, getUserInfo } from '@/store/helper'

const WHITE_LIST = ['/login', '/404']
export function createPermissionGuard(router) {
  router.beforeEach(async (to) => {
    const authStore = useAuthStore()
    const token = authStore.accessToken

    /** 没有token */
    if (!token) {
      if (WHITE_LIST.includes(to.path))
        return true
      return {
        path: '/login',
        query: { ...to.query, redirect: to.path },
      }
    }

    if (authStore.passwordChangeRequired) {
      return to.path === '/login'
        ? true
        : { path: '/login' }
    }

    // 有token的情况
    if (to.path === '/login')
      return { path: '/' }
    if (WHITE_LIST.includes(to.path))
      return true

    const userStore = useUserStore()
    const permissionStore = usePermissionStore()
    if (!userStore.userInfo) {
      // 按路径重新匹配，避免沿用首次导航匹配到的兜底路由名称。
      const retry = {
        path: to.path,
        query: to.query,
        hash: to.hash,
        replace: true,
      }
      const [user, permissions] = await Promise.all([
        getUserInfo(),
        getPermissions(),
      ])
      if (authStore.accessToken !== token)
        return false
      if (userStore.userInfo)
        return retry
      restoreAccountAppearance(user.appearance)
      userStore.setUser(user)
      permissionStore.setPermissions(permissions)
      const routeComponents = import.meta.glob('@/views/**/*.vue')
      permissionStore.accessRoutes.forEach((route) => {
        route.component = routeComponents[route.component] || undefined
        !router.hasRoute(route.name) && router.addRoute(route)
      })
      return retry
    }

    if (to.name && to.name !== UNMATCHED_ROUTE && router.hasRoute(to.name))
      return true

    // 判断是无权限还是404
    const { data: hasMenu } = await api.validateMenuPath(to.path)
    return hasMenu
      ? {
          name: '403',
          query: { path: to.fullPath },
          state: { from: 'permission-guard' },
        }
      : {
          name: '404',
          query: { path: to.fullPath },
        }
  })
}
