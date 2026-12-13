import { canNavigate } from '@/composables/useDirtyGuard'
import { useAuthStore } from '@/store'
import { createPageLoadingGuard } from './page-loading-guard'
import { createPageTitleGuard } from './page-title-guard'
import { createPermissionGuard } from './permission-guard'
import { createTabGuard } from './tab-guard'

export function setupRouterGuards(router) {
  createPageLoadingGuard(router)
  createPermissionGuard(router)
  createPageTitleGuard(router)
  createTabGuard(router)
  router.beforeResolve((to, from) => !useAuthStore().accessToken || canNavigate(from.fullPath, to.fullPath))
}
