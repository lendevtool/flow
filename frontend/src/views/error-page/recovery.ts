import type { Router } from 'vue-router'
import { internalNavigationPath } from '@/utils/navigationTarget'

export function recoveryTarget(router: Router, value: unknown, allowMissing = false) {
  const path = internalNavigationPath(value)
  if (!path)
    return
  const route = router.resolve(path)
  if (!route.name || ['403', '404', 'Login', 'Home'].includes(String(route.name)))
    return
  if (!allowMissing && route.name === 'UnmatchedRoute')
    return
  return path
}
