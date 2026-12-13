import { useTabStore } from '@/store'
import { routeTabKey } from '../routeTabKey'

export const EXCLUDE_TAB = ['/404', '/403', '/login']

export function createTabGuard(router) {
  router.afterEach((to, _from, failure) => {
    if (failure)
      return
    if (EXCLUDE_TAB.includes(to.path))
      return
    const tabStore = useTabStore()
    const { name, fullPath: path } = to
    const title = to.meta?.title
    const icon = to.meta?.icon
    const keepAlive = to.meta?.keepAlive
    const key = routeTabKey(router, to)
    tabStore.addTab({
      name,
      path,
      title,
      icon,
      keepAlive,
      key: key === path
        ? undefined
        : key,
    })
  })
}
