<template>
  <CommonPage :title="t('待办事项')">
    <template #action>
      <NButton v-if="can('WorkbenchTodoCreate')" type="primary" @click="editor = {}">
        <i class="i-material-symbols:add mr-4 text-18" aria-hidden="true" />
        {{ t('新建待办') }}
      </NButton>
    </template>

    <n-space justify="space-between" align="center" class="mb-16">
      <n-space>
        <NButton @click="seriesPanel = true">
          {{ t('周期管理') }}
        </NButton>
        <NButton v-if="can('WorkbenchTodoManage')" @click="manageTodo = true">
          {{ t('管理待办') }}
        </NButton>
      </n-space>
      <n-space>
        <NButton :disabled="personalRequest.loading.value || !!personalRequest.error.value" @click="personalSettings = true">
          {{ t('个人维度配置') }}
        </NButton>
        <NButton v-if="can('WorkbenchTodoPublicDimensionManage') && can('ParamMgt') && can('ParamEdit')" @click="publicSettings = true">
          {{ t('公共维度配置') }}
        </NButton>
        <NButton :disabled="!groupOptions.length || !!rangeError" @click="openStatistics">
          {{ t('统计') }}
        </NButton>
      </n-space>
    </n-space>

    <n-tabs v-model:value="scope" type="line" class="mb-12">
      <n-tab v-for="(label, key) in scopeLabels" :key="key" :name="key">
        {{ t(label) }} <NTag v-if="!pageRequest.error.value && !pageRequest.loading.value" size="small" round class="ml-6">
          {{ pageRequest.data.value.scopeCounts[key] }}
        </NTag>
      </n-tab>
    </n-tabs>

    <n-form class="query-form mb-12" label-placement="left" :show-feedback="false" @submit.prevent="applyFilters">
      <div class="query-grid">
        <n-form-item :label="t('标题')">
          <n-input v-model:value="draft.search" :maxlength="200" clearable :placeholder="t('搜索待办标题')" />
        </n-form-item>
        <n-form-item :label="t('来源')">
          <n-select v-model:value="draft.origin" clearable :options="originOptions" :placeholder="t('全部来源')" />
        </n-form-item>
        <n-form-item :label="t('状态')">
          <n-select v-model:value="draft.status" clearable :options="statusOptions" :placeholder="t('全部状态')" />
        </n-form-item>
        <n-form-item :label="t('时间段')">
          <n-select v-model:value="draft.dateField" :options="dateOptions" />
        </n-form-item>
        <DateRangeFilter v-model="draft.dateRange" class="todo-date-filter" />
        <n-space class="query-actions" align="center" justify="end">
          <n-checkbox v-if="unscheduled && draft.status === 'UNSCHEDULED'" v-model:checked="draft.includeCompleted">
            {{ t('含已完成') }}
          </n-checkbox>
          <NButton @click="resetFilters">
            {{ t('重置') }}
          </NButton>
          <NButton attr-type="submit" :disabled="rangeError">
            {{ t('查询') }}
          </NButton>
        </n-space>
      </div>
    </n-form>
    <n-alert v-if="publicRequest.error.value || personalRequest.error.value" type="error" class="mb-12">
      {{ publicRequest.error.value || personalRequest.error.value }}
      <NButton text @click="reload">
        {{ t('重试') }}
      </NButton>
    </n-alert>
    <WorkbenchDimensions v-model="draft.dimensionFilters" class="mb-16" :public-dimensions="publicDimensions" :personal-dimensions="personalDimensions" />

    <n-space class="mb-12">
      <NTag v-for="chip in chips" :key="chip.key" closable @close="removeFilter(chip.key)">
        {{ chip.label }}
      </NTag>
      <n-text v-if="pending" type="warning">
        {{ t('筛选条件已修改，请查询') }}
      </n-text>
    </n-space>
    <n-space justify="end" class="mb-8">
      <NButton v-if="Object.keys(preset).length" text @click="saveEnums(true)">
        {{ t('清除常用筛选') }}
      </NButton>
      <NButton size="small" :disabled="pending || (!applied.origin && !applied.status)" @click="saveEnums()">
        {{ t('保存来源和状态') }}
      </NButton>
      <ColumnSettings :choices="choices" :settings="settings" />
    </n-space>
    <n-alert v-if="pageRequest.error.value" type="error" class="mb-12">
      {{ pageRequest.error.value }}
      <NButton text @click="loadPage">
        {{ t('重试') }}
      </NButton>
    </n-alert>
    <div ref="tableRoot">
      <n-data-table
        v-if="!pageRequest.error.value"
        ref="grid"
        :row-props="memory.rowProps"
        :columns="columns"
        :data="tableRows"
        :loading="pageRequest.loading.value"
        :row-key="row => row.id"
        :scroll-x="scrollWidth"
        size="small"
        striped
        @scroll="memory.scroll"
      >
        <template #empty>
          <n-empty v-if="!pageRequest.loading.value" :description="t('没有匹配的待办')" />
        </template>
      </n-data-table>
    </div>
    <n-space v-if="!pageRequest.error.value && !pageRequest.loading.value" justify="end" class="mt-12">
      <n-pagination v-model:page="page" v-model:page-size="size" :item-count="pageRequest.data.value.total" :page-sizes="[20, 50, 100]" show-size-picker />
    </n-space>

    <TodoDrawer v-if="selected !== null" :id="selected" :key="selected" ref="drawer" :public-dimensions="publicDimensions" :personal-dimensions="personalDimensions" @close="closeDetail" @edit="todo => editor = { todo }" @changed="loadPage" />
    <TodoForm v-if="editor" :todo="editor.todo" :public-dimensions="publicDimensions" :personal-dimensions="personalDimensions" @close="editor = null" @saved="saved" @conflict="drawer?.refresh()" />
    <PersonalDimensionSettings v-if="personalSettings" :dimensions="personalDimensions" @close="personalSettings = false" @saved="dimensionsSaved" />
    <PublicDimensionSettings v-if="publicSettings" :can-create="can('ParamCreate')" @close="publicSettings = false" @changed="dimensionsSaved" />
    <SeriesManager v-if="seriesPanel" :public-dimensions="publicDimensions" @close="seriesPanel = false" @saved="loadPage" />
    <TodoManage v-if="manageTodo" @close="manageTodo = false" @saved="loadPage" />

    <n-modal v-model:show="showStatistics" preset="card" :title="t('待办统计')" class="max-w-95vw w-650">
      <n-form-item :label="t('按维度分组')">
        <n-select v-model:value="groupBy" :options="groupOptions" />
      </n-form-item>
      <n-alert v-if="stats.error.value" type="error" class="mb-12">
        {{ stats.error.value }}
        <NButton text @click="loadStats">
          {{ t('重试') }}
        </NButton>
      </n-alert>
      <n-data-table v-if="!stats.error.value" :columns="statColumns" :data="stats.data.value" :loading="stats.loading.value" />
    </n-modal>
  </CommonPage>
</template>

<script setup lang="ts">
import type { DataTableColumns, DataTableInst } from 'naive-ui'
import type { VNodeChild } from 'vue'
import type { Scope, Statistics, Todo } from '../api'
import type { DimensionFilter } from '../model'
import type { TodoFilters } from './filters'
import { NButton, NEllipsis, NTag } from 'naive-ui'
import { computed, h, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import DateRangeFilter from '@/components/common/DateRangeFilter.vue'
import { columnToken, useColumns } from '@/components/me/crud/columns'
import ColumnSettings from '@/components/me/crud/ColumnSettings.vue'
import { useListMemory } from '@/composables/listMemory'
import { t } from '@/i18n'
import { identityKey, readPreference, savePreference } from '@/layouts/navigation/preferences'
import { isDateRangeReversed } from '@/utils/businessDate'
import api from '../api'
import { formatBusinessToday, originLabels, priorityLabels, scopeLabels, statusLabels } from '../model'
import PersonalDimensionSettings from '../PersonalDimensionSettings.vue'
import PublicDimensionSettings from '../PublicDimensionSettings.vue'
import SeriesManager from '../SeriesManager.vue'
import TodoDrawer from '../TodoDrawer.vue'
import TodoForm from '../TodoForm.vue'
import TodoManage from '../TodoManage.vue'
import { useDimensionMetadata, useWorkbenchPermission, useWorkbenchRequest } from '../useWorkbench'
import WorkbenchDimensions from '../WorkbenchDimensions.vue'
import { entryFilters, savedEnums, snapshot, toQuery } from './filters'

defineOptions({ name: 'WorkbenchTodo' })

const route = useRoute()
const router = useRouter()
const can = useWorkbenchPermission()
const { publicRequest, personalRequest, reload } = useDimensionMetadata()
const publicDimensions = publicRequest.data
const personalDimensions = personalRequest.data
const grid = ref<DataTableInst>()
const tableRoot = ref<HTMLElement>()
const ownerKey = identityKey()
const filterKey = ownerKey && `${ownerKey}:WorkbenchTodo:filters`
const entry = ref(entryFilters(route.query))
const memory = useListMemory<{ scope: Scope, filters: TodoFilters, page: number, size: number }>('WorkbenchTodo', Object.keys(route.query).length > 0)
const savedQuery = memory.previous
let restorePosition = !!savedQuery
const scope = ref<Scope>(savedQuery?.scope ?? entry.value.scope)
const preset = ref(savedEnums(readPreference(filterKey)))
const unscheduled = computed(() => entry.value.unscheduled)
const draft = ref(snapshot(savedQuery?.filters ?? {
  ...entry.value.filters,
  ...(Object.keys(route.query).length
    ? {}
    : preset.value),
}))
const applied = ref(snapshot(draft.value))
function saveEnums(clear = false) {
  preset.value = clear
    ? {}
    : savedEnums(applied.value)
  savePreference(filterKey, clear ? undefined : preset.value)
  window.$message.success(t(clear ? '已清除常用筛选' : '已保存待办来源和状态'))
}
const pending = computed(() => JSON.stringify(snapshot(draft.value)) !== JSON.stringify(applied.value))
const page = ref(savedQuery?.page ?? 1)

const selected = ref<number | null>(null)
const drawer = ref<InstanceType<typeof TodoDrawer> | null>(null)
const editor = ref<{ todo?: Todo } | null>(null)
const personalSettings = ref(false)
const publicSettings = ref(false)
const seriesPanel = ref(false)
const manageTodo = ref(false)
const showStatistics = ref(false)
const groupBy = ref('')
const stats = useWorkbenchRequest<Statistics[]>([])
const pageRequest = useWorkbenchRequest({
  records: [] as Todo[],
  total: 0,
  scopeCounts: { mine: 0, created: 0, done: 0, all: 0 },
})

const originOptions = computed(() => Object.entries(originLabels).map(([value, label]) => ({
  value,
  label: t(label),
})))
const statusOptions = computed(() => Object.entries({
  ...statusLabels,
  OVERDUE: '逾期',
  TODAY: '今日到期',
  UNSCHEDULED: '未排期',
}).map(([value, label]) => ({
  value,
  label: t(label),
})))
const dateOptions = computed(() => [
  {
    label: t('截止日期'),
    value: 'due',
  },
  {
    label: t('计划日期'),
    value: 'plan',
  },
])
const rangeError = computed(() => isDateRangeReversed(draft.value.dateRange))

const dimensionColumns = computed(() => [
  ...publicDimensions.value.map(field => ({
    label: `${t('公共维度')} · ${field.name}`,
    value: `public:${field.slot}`,
    token: columnToken(`public:${field.slot}`, field.name),
    shown: field.enabled || field.options.length > 0,
    render: (todo: Todo) => field.options.find(option => option.id === todo.dimensions[field.slot])?.name ?? '—',
  })),
  ...personalDimensions.value.map(field => ({
    label: `${t('我的个人维度')} · ${field.name}`,
    value: `personal:${field.slot}`,
    token: columnToken(`personal:${field.slot}`, field.name, field.version),
    shown: field.enabled || field.options.length > 0,
    render: (todo: Todo) => {
      const value = todo.personalDimensions[field.slot]
      return field.options.find(option => option.key === value)?.name ?? value ?? '—'
    },
  })),
].filter(field => field.shown && field.label.trim().length))
const columnOptions = computed(() => dimensionColumns.value.map(({ label, value }) => ({ label, value })))
const groupOptions = columnOptions
const statColumns = computed<DataTableColumns<Statistics>>(() => [
  {
    title: t('维度值'),
    key: 'name',
    render: row => row.name || t('未填写'),
  },
  {
    title: t('总数'),
    key: 'total',
  },
  {
    title: t('未完成'),
    key: 'open',
  },
  {
    title: t('已完成'),
    key: 'done',
  },
  {
    title: t('逾期'),
    key: 'overdue',
  },
])

type TableRow = Todo | { id: string, group: string }
const tableRows = computed<TableRow[]>(() => {
  const today = formatBusinessToday()
  const rows: TableRow[] = []
  let previous = ''
  for (const todo of pageRequest.data.value.records) {
    const group = groupLabel(todo, today)
    if (group !== previous)
      rows.push({ id: `${group}-${todo.id}`, group })
    previous = group
    rows.push(todo)
  }
  return rows
})
const choices = computed(() => [
  {
    key: 'title',
    title: t('待办事项'),
    locked: true,
  },
  {
    key: 'origin',
    title: t('来源'),
  },
  {
    key: 'owner',
    title: t('创建人'),
  },
  {
    key: 'plan',
    title: t('计划日期'),
  },
  {
    key: 'due',
    title: t('截止日期'),
  },
  ...dimensionColumns.value.map(field => ({ key: field.token, title: field.label, optional: true })),
  {
    key: 'priority',
    title: t('优先级'),
  },
  {
    key: 'status',
    title: t('状态'),
    locked: true,
  },
])
const settings = useColumns('WorkbenchTodo', () => choices.value, [20, 50, 100])
const size = ref(savedQuery?.size ?? settings.pageSize.value ?? 20)
const allColumns = computed<DataTableColumns<TableRow>>(() => {
  const column = (title: string, key: string, width: number, render: (row: Todo) => VNodeChild): DataTableColumns<TableRow>[number] => ({
    title: t(title),
    key,
    width,
    ellipsis: { tooltip: true },
    colSpan: row => 'group' in row
      ? key === 'title'
        ? choices.value.length - settings.hidden.value.size
        : 0
      : 1,
    render: row => 'group' in row
      ? key === 'title'
        ? h(NTag, { size: 'small', type: 'primary', strong: true }, () => t(row.group))
        : null
      : render(row),
  })
  return [
    column('待办事项', 'title', 250, row => h(NButton, {
      text: true,
      type: 'primary',
      onClick: () => { selected.value = row.id },
    }, () => h(NEllipsis, {
      style: { maxWidth: '225px' },
    }, () => row.title))),
    column('来源', 'origin', 104, row => t(originLabels[row.origin])),
    column('创建人', 'owner', 116, row => row.ownerName || row.sourceLabel || row.sourceModule || t('系统')),
    column('计划日期', 'plan', 192, row => row.startDate
      ? `${row.startDate} ~ ${row.endDate}`
      : '—'),
    column('截止日期', 'due', 114, row => row.dueDate ?? '—'),
    ...dimensionColumns.value.map(field => column(field.label, field.token, 166, field.render)),
    column('优先级', 'priority', 90, row => h(NTag, {
      size: 'small',
      type: row.priority === 'HIGH'
        ? 'warning'
        : 'default',
    }, () => t(priorityLabels[row.priority]))),
    column('状态', 'status', 95, row => h(NTag, {
      size: 'small',
      type: row.status === 'DONE'
        ? 'success'
        : 'default',
    }, () => t(statusLabels[row.status]))),
  ]
})
const columns = computed(() => allColumns.value.filter(column => !('key' in column) || !settings.hidden.value.has(String(column.key))))
const scrollWidth = computed(() => columns.value.reduce((width, item) => width + Number(item.width), 0))
watch(size, settings.resize)

const filters = computed(() => toQuery(applied.value, scope.value, unscheduled.value))
type FilterKey = keyof TodoFilters | keyof DimensionFilter
const chips = computed(() => {
  const current = applied.value
  const result: { key: FilterKey, label: string }[] = []
  if (current.search)
    result.push({ key: 'search', label: current.search })
  if (current.origin) {
    result.push({
      key: 'origin',
      label: t(originLabels[current.origin]),
    })
  }
  if (current.status)
    result.push({ key: 'status', label: statusOptions.value.find(item => item.value === current.status)!.label })
  if (current.dateRange?.some(Boolean) || current.dateField === 'plan') {
    const [start, end] = current.dateRange ?? []
    result.push({
      key: 'dateRange',
      label: [
        t(current.dateField === 'due'
          ? '截止日期'
          : '计划日期'),
        start || '…',
        '–',
        end || '…',
      ].join(' '),
    })
  }
  if (filters.value.includeCompleted) {
    result.push({
      key: 'includeCompleted',
      label: t('含已完成'),
    })
  }
  for (const [key, values] of Object.entries(current.dimensionFilters)) {
    const slot = Number(key.at(-1))
    const field = key.startsWith('public')
      ? publicDimensions.value.find(item => item.slot === slot)
      : personalDimensions.value.find(item => item.slot === slot)
    const labels = (values ?? []).map(value => field?.options.find(option => ('id' in option
      ? String(option.id)
      : option.key) === value)?.name || value)
    result.push({
      key: key as keyof DimensionFilter,
      label: [
        field?.name || key,
        labels.join('、'),
      ].join(' · '),
    })
  }
  return result
})
function removeFilter(key: FilterKey) {
  for (const state of [draft.value, applied.value]) {
    if (key === 'dateRange') {
      state.dateRange = null
      state.dateField = 'due'
    }
    else if (key === 'search') {
      state.search = ''
    }
    else if (key === 'origin') {
      state.origin = null
    }
    else if (key === 'status') {
      state.status = null
      state.includeCompleted = false
    }
    else if (key === 'includeCompleted') {
      state.includeCompleted = false
    }
    else if (key !== 'dateField' && key !== 'dimensionFilters') {
      delete state.dimensionFilters[key]
    }
  }
  applied.value = snapshot(applied.value)
}
function applyFilters() {
  if (!rangeError.value)
    applied.value = snapshot(draft.value)
}
function resetFilters() {
  scope.value = entry.value.scope
  draft.value = snapshot(entry.value.filters)
  applyFilters()
}

function groupLabel(todo: Todo, today: string) {
  if (todo.status === 'DONE' || todo.status === 'CANCELLED')
    return '已关闭'
  if (!todo.dueDate)
    return '无截止日期'
  if (todo.dueDate < today)
    return '逾期'
  if (todo.dueDate === today)
    return '今日到期'
  return '未来到期'
}

const linkedTodoId = computed(() => {
  const todo = route.query.todo
  if (route.name !== 'WorkbenchTodo' || typeof todo !== 'string' || !/^[1-9]\d*$/.test(todo))
    return null
  const id = Number(todo)
  return Number.isSafeInteger(id)
    ? id
    : null
})

watch(linkedTodoId, (id, previousId) => {
  if (id !== null || selected.value === previousId)
    selected.value = id
}, { immediate: true })

function closeDetail() {
  selected.value = null
  if (linkedTodoId.value !== null) {
    void router.replace({
      query: { ...route.query, todo: undefined },
    })
  }
}

watch(() => draft.value.status, (status) => {
  if (status !== 'UNSCHEDULED')
    draft.value.includeCompleted = false
})
watch(() => route.fullPath, (_, previous) => {
  if (route.name !== 'WorkbenchTodo')
    return
  const before = router.resolve(previous)
  const next = entryFilters(route.query)
  const closing = before.name === 'WorkbenchTodo' && before.query.todo !== undefined && route.query.todo === undefined
  if (closing && JSON.stringify(entry.value) === JSON.stringify(next))
    return
  if (before.name === route.name || Object.keys(route.query).length) {
    entry.value = next
    resetFilters()
  }
})

watch([filters, size], () => {
  page.value = 1
})
watch([filters, page, size], loadPage, { immediate: true })
watch([showStatistics, groupBy, filters], () => {
  if (showStatistics.value)
    loadStats()
})

async function loadPage() {
  pageRequest.reset()
  const result = await pageRequest.run(() => api.list({ ...filters.value, page: page.value, size: size.value }))
  if (!result)
    return
  if (page.value > 1 && !result.records.length) {
    page.value = Math.max(1, Math.ceil(result.total / size.value))
    return
  }
  memory.save({
    filters: snapshot(applied.value),
    scope: scope.value,
    page: page.value,
    size: size.value,
  })
  if (tableRoot.value && grid.value)
    await memory.attach(tableRoot.value, grid.value, restorePosition)
  restorePosition = false
}

function loadStats() {
  stats.reset()
  if (groupBy.value)
    return stats.run(() => api.statistics(filters.value, groupBy.value))
}

function openStatistics() {
  if (!groupOptions.value.some(option => option.value === groupBy.value))
    groupBy.value = groupOptions.value[0]?.value ?? ''
  stats.reset()
  showStatistics.value = true
}

function saved() {
  editor.value = null
  drawer.value?.refresh()
  loadPage()
}

function dimensionsSaved() {
  reload()
  loadPage()
}
</script>

<style scoped>
.query-form {
  container-type: inline-size;
}

.query-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  align-items: start;
  gap: 12px;
}

.query-actions {
  grid-column: -2 / -1;
}

@container (min-width: 492px) {
  .query-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .todo-date-filter {
    grid-column: span 2;
  }
}

@container (min-width: 744px) {
  .query-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@container (min-width: 996px) {
  .query-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
