// @vitest-environment jsdom

import { createPinia, setActivePinia } from 'pinia'
import { expect, it } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createTabGuard } from '../src/router/guards/tab-guard'
import { routeTabKey } from '../src/router/routeTabKey'
import { useTabStore } from '../src/store'

it('关闭待办定位或翻商品列表页保持原页面，仍区分不同商品', async () => {
  setActivePinia(createPinia())
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { name: 'WorkbenchTodo', path: '/todo', component: {} },
      { name: 'ProductCenter', path: '/products', component: {} },
      { name: 'ProductCenterDetail', path: '/products/:id', component: {} },
    ],
  })
  createTabGuard(router)
  await router.push('/todo?status=TODAY&todo=18')
  const first = routeTabKey(router, router.currentRoute.value)
  await router.replace('/todo?status=TODAY')
  expect(routeTabKey(router, router.currentRoute.value)).toBe(first)
  await router.push('/products')
  await router.replace('/products?page=3')
  await router.push('/products/1')
  await router.push('/products/2')
  expect(useTabStore().tabs.map(item => item.path)).toEqual([
    '/todo?status=TODAY',
    '/products?page=3',
    '/products/1',
    '/products/2',
  ])
})

it('keeps filter changes in one opted-in tab while preserving the host query in its identity', async () => {
  setActivePinia(createPinia())
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/calendar',
        component: {},
        meta: { businessCalendarQuery: true },
      },
      { path: '/workbench', component: {} },
    ],
  })
  createTabGuard(router)

  await router.push('/calendar?contextId=1')
  const key = routeTabKey(router, router.currentRoute.value)
  await router.push('/calendar?contextId=1&date=2026-11-22&view=week&status=done&filter.supplier=4&calendarList=day&calendarDay=2026-11-22&calendarPage=2')
  expect(routeTabKey(router, router.currentRoute.value)).toBe(key)
  expect(useTabStore().tabs.map(tab => tab.path)).toEqual([router.currentRoute.value.fullPath])

  await router.push('/calendar?contextId=2')
  expect(routeTabKey(router, router.currentRoute.value)).not.toBe(key)
  expect(useTabStore().tabs).toHaveLength(2)

  await router.push('/workbench?page=1')
  await router.push('/workbench?page=2')
  expect(useTabStore().tabs).toHaveLength(4)
})
