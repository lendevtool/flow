import api from '@/api'
import { UNMATCHED_ROUTE } from '@/router/basic-routes'
import { useAuthStore, usePermissionStore, useTabStore, useUserStore } from '@/store'
import { restoreAccountAppearance } from '@/store/appearanceSync'
import { getPermissions, getUserInfo } from '@/store/helper'

const WHITE_LIST = ['/login', '/404']
export function createPermissionGuard(router) {
  let pending
  let navigation = 0
  let registered = []
  router.beforeEach(async (to) => {
    const current = ++navigation
    const authStore = useAuthStore()
    const token = authStore.accessToken

    /** 没有token */
    if (!token) {
      if (WHITE_LIST.includes(to.path))
        return true
      return {
        path: '/login',
        query: { ...to.query, redirect: to.path },
        hash: to.hash,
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
    const userStore = useUserStore()
    const permissionStore = usePermissionStore()
    if (!userStore.userInfo || !['ready', 'empty'].includes(permissionStore.startup)) {
      const retry = {
        path: to.path,
        query: to.query,
        hash: to.hash,
        replace: true,
      }
      permissionStore.startup = 'loading'
      permissionStore.roleUnavailable = false
      permissionStore.retryTarget = null
      if (!pending || pending.token !== token) {
        // 重新检查授权时先移除上次动态注册的路由，避免重用旧按钮权限或保留已撤回的页面。
        registered.forEach(remove => remove())
        registered = []
        const promise = Promise.all([
          getUserInfo(true),
          getPermissions(),
        ])
        pending = { token, promise }
      }
      const task = pending
      const removeRoutes = []
      try {
        const [user, permissions] = await task.promise
        if (current !== navigation || authStore.accessToken !== token)
          return false
        permissionStore.setPermissions(permissions.menus)
        const components = import.meta.glob('@/views/**/*.vue')
        for (const route of permissionStore.accessRoutes) {
          if (router.hasRoute(route.name))
            continue
          const component = components[route.component]
          if (!route.name || (!component && !route.redirect))
            throw new TypeError('Invalid menu route')
          removeRoutes.push(router.addRoute({ ...route, component }))
        }
        const tabs = useTabStore()
        tabs.setTabs(tabs.tabs.filter(tab => tab?.name && typeof tab.path === 'string' && router.hasRoute(tab.name)
          && router.resolve(tab.path).name === tab.name))
        restoreAccountAppearance(user.appearance)
        userStore.setUser(user)
        registered = removeRoutes
        permissionStore.startup = permissions.empty ? 'empty' : 'ready'
        return retry
      }
      catch (error) {
        if (current !== navigation || authStore.accessToken !== token)
          return false
        removeRoutes.reverse().forEach(remove => remove())
        permissionStore.resetPermission()
        if ([401, 11007, 11008].includes(error?.code)) {
          authStore.resetLoginState()
          return {
            path: '/login',
            query: { ...to.query, redirect: to.path },
            hash: to.hash,
          }
        }
        permissionStore.roleUnavailable = error?.code === 11005
        permissionStore.retryTarget = retry
        permissionStore.startup = 'failed'
        return false
      }
      finally {
        if (pending === task)
          pending = null
      }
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
