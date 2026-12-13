import type { RouteLocationNormalized, Router } from 'vue-router'

/** 仅合并已迁移的列表视图参数，业务对象及未声明参数仍隔离。 */
export function routeTabKey(router: Router, route: RouteLocationNormalized): string {
  const keys = route.name === 'WorkbenchTodo'
    ? [
        'todo',
        'status',
        'scope',
        'origin',
        'unscheduled',
        'includeCompleted',
      ]
    : route.name === 'WorkflowMine'
      ? ['scope', 'id', 'mode', 'todo']
      : route.name === 'ProductCenter'
        ? ['page']
        : []
  if (keys.length) {
    const query = Object.fromEntries(Object.entries(route.query).filter(([key]) =>
      !keys.includes(key) && !(route.name === 'WorkbenchTodo' && /^(?:public|personal)[1-5]$/.test(key))))
    return router.resolve({ path: route.path, query, hash: route.hash }).fullPath
  }
  if (route.meta.businessCalendarQuery !== true)
    return route.fullPath

  const query = Object.fromEntries(Object.entries(route.query).filter(([key]) =>
    ![
      'date',
      'view',
      'status',
      'calendarList',
      'calendarDay',
      'calendarPage',
    ].includes(key) && !key.startsWith('filter.'),
  ))
  return router.resolve({ path: route.path, query, hash: route.hash }).fullPath
}
