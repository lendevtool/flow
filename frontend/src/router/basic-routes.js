export const UNMATCHED_ROUTE = 'UnmatchedRoute'

export const basicRoutes = [
  {
    name: 'Login',
    path: '/login',
    component: () => import('@/views/login/index.vue'),
    meta: {
      title: '登录页',
      layout: 'empty',
    },
  },

  {
    name: 'Home',
    path: '/',
    component: () => import('@/views/home/index.vue'),
    meta: {
      title: '首页',
    },
  },

  {
    name: 'WorkflowTask',
    path: '/workbench/workflow-task/:id',
    component: () => import('@/views/workbench/workflow/index.vue'),
    meta: {
      title: '流程详情',
    },
  },

  {
    name: '404',
    path: '/404',
    component: () => import('@/views/error-page/404.vue'),
    meta: {
      title: '页面飞走了',
      layout: 'empty',
    },
  },

  {
    name: '403',
    path: '/403',
    component: () => import('@/views/error-page/403.vue'),
    meta: {
      title: '没有权限',
      layout: 'empty',
    },
  },

  // 首次导航时菜单路由尚未载入，先保留原地址，交给权限守卫判定。
  {
    name: UNMATCHED_ROUTE,
    path: '/:pathMatch(.*)*',
    component: () => import('@/views/error-page/404.vue'),
  },
]
