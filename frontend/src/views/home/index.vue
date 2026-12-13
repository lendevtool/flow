<template>
  <AppPage show-footer>
    <div class="dashboard">
      <n-card>
        <div class="flex flex-wrap items-center gap-16">
          <AccountAvatar round :size="52" :src="user.avatar" />
          <div class="min-w-0 flex-1 break-words">
            <h1 class="m-0 text-20">
              {{ t('你好，{0}', user.displayName) }}
            </h1>
            <n-text depth="3">
              {{ t('当前角色：{0}', navigationLabel(user.currentRole.code, user.currentRole.name, user.currentRole.nameEn)) }}
            </n-text>
          </div>
          <n-button v-if="access.notifications" :loading="busy" @click="reload()">
            <i class="i-fe:refresh-cw mr-6" aria-hidden="true" />{{ t('刷新') }}
          </n-button>
        </div>
      </n-card>
      <n-alert v-if="!access.notifications" type="info">
        {{ t('当前角色暂无业务菜单，请联系管理员开通权限。') }}
      </n-alert>
      <div v-if="metrics.length" class="metrics">
        <n-card v-for="item in metrics" :key="item.title" size="small">
          <RouterLink :to="item.to" class="metric">
            {{ t(item.title) }}
            <n-text :type="item.type" class="text-26 font-600">{{ item.value ?? '—' }}</n-text>
          </RouterLink>
          <n-button v-if="item.resource.failure.value?.retryable" text type="error" @click="item.resource.retry()">
            {{ t('重试') }}
          </n-button>
          <n-spin v-else-if="item.resource.status.value === 'loading'" size="small" />
        </n-card>
      </div>
      <n-space v-if="create || shortcuts.length">
        <n-button v-if="create" type="primary" @click="editing = true">
          {{ t('新建待办') }}
        </n-button>
        <n-button v-for="link in shortcuts" :key="link.name" @click="router.push({ name: link.name })">
          {{ t(link.title) }}
        </n-button>
      </n-space>
      <QuickLinks />
      <div class="panels">
        <n-card v-for="panel in panels" :key="panel.title" size="small" :title="t(panel.title)">
          <template #header-extra>
            <RouterLink v-if="panel.to" :to="panel.to">{{ t('查看全部') }}</RouterLink>
            <NotificationBell v-else list-only />
          </template>
          <n-alert v-if="panel.resource.failure.value" type="error">
            {{ panel.resource.failure.value.message }}
            <n-button v-if="panel.resource.failure.value.retryable" text @click="panel.resource.retry()">
              {{ t('重试') }}
            </n-button>
          </n-alert>
          <n-skeleton v-else-if="!panel.rows" text :repeat="3" />
          <n-empty v-else-if="!panel.rows.length" class="py-12" :description="t(panel.empty)" />
          <div v-for="row in panel.rows" v-else :key="row.id" class="flex items-center justify-between gap-12 py-8">
            <RouterLink v-if="row.to" class="truncate" :title="row.title" :to="row.to">{{ row.title }}</RouterLink>
            <span v-else class="truncate" :title="row.title">{{ row.title }}</span>
            <n-text class="shrink-0 text-12" depth="3">
              {{ row.note }}
            </n-text>
          </div>
        </n-card>
      </div>
      <NewTodo v-if="editing && create" @close="editing = false" @saved="editing = false; reload(true)" />
    </div>
  </AppPage>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onActivated, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import AccountAvatar from '@/components/common/AccountAvatar.vue'
import { t } from '@/i18n'
import { navigationLabel } from '@/i18n/navigation'
import NotificationBell from '@/layouts/components/NotificationBell.vue'
import QuickLinks from '@/layouts/navigation/QuickLinks.vue'
import { usePermissionStore, useUserStore } from '@/store'
import { internalNavigationPath } from '@/utils/navigationTarget'
import { formatBusinessToday, statusLabels } from '../workbench/model'
import { useWorkbenchPermission } from '../workbench/useWorkbench'
import { useDashboard } from './dashboard'

defineOptions({ name: 'Home' })
const NewTodo = defineAsyncComponent(() => import('./NewTodo.vue'))
const router = useRouter()
const permissions = usePermissionStore()
const user = useUserStore()
const can = useWorkbenchPermission()
const editing = ref(false)
const has = (name: string) => permissions.resourcesByCode.has(name) && router.hasRoute(name)
const access = computed(() => ({
  todo: has('WorkbenchTodo'),
  calendar: has('WorkbenchTodoCalendar'),
  workflow: has('WorkflowMine'),
  notifications: permissions.startup === 'ready' && permissions.menus.length > 0,
}))
const create = computed(() => access.value.todo && can('WorkbenchTodoCreate'))
const shortcuts = computed(() => [
  { name: 'WorkflowCatalog', title: '发起流程' },
  { name: 'DocumentGenerationView', title: '文档生成' },
  { name: 'ProductCenter', title: '商品中心' },
].filter(link => has(link.name)))
const { resources, refresh, reset } = useDashboard()
const { mine, today, overdue, flows, schedule, messages } = resources
const busy = computed(() => Object.values(resources).some(item => item.status.value === 'loading'))
const todo = { name: 'WorkbenchTodo' }
const workflow = { name: 'WorkflowMine' }
const metrics = computed(() => ([
  {
    show: access.value.todo,
    title: '我的待办',
    value: mine.data.value?.total,
    resource: mine,
    to: todo,
    type: 'primary',
  },
  {
    show: access.value.todo,
    title: '今日到期',
    value: today.data.value?.total,
    resource: today,
    to: {
      ...todo,
      query: { status: 'TODAY' },
    },
    type: 'warning',
  },
  {
    show: access.value.todo,
    title: '已逾期',
    value: overdue.data.value?.total,
    resource: overdue,
    to: {
      ...todo,
      query: { status: 'OVERDUE' },
    },
    type: 'error',
  },
  {
    show: access.value.workflow,
    title: '待处理流程',
    value: flows.data.value?.scopeCounts?.MINE,
    resource: flows,
    to: {
      ...workflow,
      query: { scope: 'MINE' },
    },
    type: 'info',
  },
] as const).filter(item => item.show))
const panels = computed(() => [
  {
    show: access.value.todo,
    title: '我的待办',
    empty: '暂无待办',
    resource: mine,
    to: todo,
    rows: mine.data.value?.records.map(row => ({
      ...row,
      to: {
        ...todo,
        query: { todo: row.id },
      },
      note: row.dueDate || t('无截止日期'),
    })),
  },
  {
    show: access.value.calendar,
    title: '今日安排',
    empty: '今日暂无安排',
    resource: schedule,
    to: {
      name: 'WorkbenchTodoCalendar',
      query: {
        date: formatBusinessToday(),
      },
    },
    rows: schedule.data.value?.map(row => ({
      ...row,
      to: access.value.todo
        ? {
            ...todo,
            query: { todo: row.id },
          }
        : undefined,
      note: t(statusLabels[row.status]),
    })),
  },
  {
    show: access.value.workflow,
    title: '我发起的流程',
    empty: '暂无流程',
    resource: flows,
    to: {
      ...workflow,
      query: { scope: 'STARTED' },
    },
    rows: flows.data.value?.pageData.map(row => ({
      ...row,
      to: {
        name: 'WorkflowTask',
        params: { id: row.id },
      },
      note: t(({ RUNNING: '流程进行中', DONE: '已完成', CANCELLED: '已取消' })[row.status]),
    })),
  },
  {
    show: access.value.notifications,
    title: '最新通知',
    empty: '暂无站内消息',
    resource: messages,
    to: undefined,
    rows: messages.data.value?.map(row => ({
      ...row,
      to: internalNavigationPath(row.targetUrl),
      note: row.readAt
        ? row.createdAt.slice(0, 10)
        : t('未读'),
    })),
  },
].filter(panel => panel.show))

let updated = 0
function reload(todoOnly = false) {
  if (!todoOnly)
    updated = Date.now()
  void refresh(access.value, todoOnly)
}
watch([
  () => user.userId,
  () => user.currentRole.code,
  access,
], () => {
  reset()
  editing.value = false
  if (user.userId != null)
    reload()
}, { immediate: true })
onActivated(() => {
  if (Date.now() - updated >= 60000 && !busy.value)
    reload()
})
</script>

<style scoped>
.dashboard {
  container-type: inline-size;
  display: grid;
  gap: 12px;
  grid-template-columns: minmax(0, 1fr);
}
.metrics,
.panels {
  display: grid;
  gap: 12px;
}
.metrics {
  grid-template-columns: repeat(auto-fit, minmax(min(22%, 210px), 1fr));
}
.panels {
  grid-template-columns: minmax(0, 3fr) minmax(0, 2fr);
}
.panels > :last-child:nth-child(odd) {
  grid-column: 1 / -1;
}
.metric {
  display: flex;
  flex-direction: column;
  color: inherit;
  gap: 4px;
}
.dashboard a:not(.metric) {
  color: rgb(var(--primary-color));
}
.dashboard a:hover {
  text-decoration: underline;
}
@container (max-width: 800px) {
  .metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@container (max-width: 270px) {
  .metrics {
    grid-template-columns: minmax(0, 1fr);
  }
}
@container (max-width: 660px) {
  .panels {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
