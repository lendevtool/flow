<template>
  <div ref="root" class="me-crud flex flex-col overflow-auto" :class="{ 'h-full': flexHeight }" @scroll.self="memory?.scrollList($event)">
    <div v-if="compact && $slots.default" class="mb-8 flex shrink-0 items-center justify-between gap-8">
      <n-button :id="filterButtonId" size="small" :aria-expanded="showFilters" :aria-controls="filterId" @click="showFilters = !showFilters">
        <i aria-hidden="true" class="i-fe:filter mr-4" />
        {{ t(showFilters ? '收起筛选' : filtered ? '已筛选' : '展开筛选') }}
      </n-button>
      <ColumnSettings v-if="customizable" :choices="choices" :settings="settings" />
    </div>
    <AppCard v-if="$slots.default" v-show="!compact || showFilters" :id="filterId" :class="{ 'query-expanded': compact }" bordered class="query-panel mb-16 min-h-60 flex flex-col shrink-0 overflow-auto rounded-4">
      <form class="me-crud-query min-h-0 flex justify-between p-16" @submit.prevent="submitFilters">
        <div class="min-w-0 flex-1 overflow-auto">
          <n-space :key="resetVersion" :wrap="!expand || isExpanded" :size="[32, 16]" class="p-10">
            <slot />
          </n-space>
        </div>
        <div class="me-crud-query-actions flex-shrink-0 p-10">
          <n-button ghost attr-type="button" type="primary" @click="handleReset">
            <i class="i-fe:rotate-ccw mr-4" />
            {{ t('重置') }}
          </n-button>
          <n-button attr-type="submit" class="ml-20" type="primary" :disabled="queryDisabled">
            <i class="i-fe:search mr-4" />
            {{ t('搜索') }}
          </n-button>

          <template v-if="expand">
            <n-button v-if="!isExpanded" type="primary" text @click="toggleExpand">
              <i class="i-fe:chevrons-down ml-4" />
              {{ t('展开') }}
            </n-button>
            <n-button v-else text type="primary" @click="toggleExpand">
              <i class="i-fe:chevrons-up ml-4" />
              {{ t('收起') }}
            </n-button>
          </template>
        </div>
      </form>
    </AppCard>

    <div v-if="customizable && !(compact && $slots.default)" class="mb-8 flex shrink-0 justify-end">
      <ColumnSettings :choices="choices" :settings="settings" />
    </div>
    <slot name="toolbar" />
    <n-text v-if="dirty && !queryDisabled" role="status" class="mb-8" type="warning">
      {{ t('筛选条件已修改，查询后生效') }}
    </n-text>
    <n-alert v-if="failed && failureMode === 'inline'" type="error" class="mb-12 shrink-0">
      {{ resource.failure.value?.message }}
      <n-button v-if="resource.failure.value?.retryable" text :disabled="queryDisabled" @click="retry">
        {{ t('重试') }}
      </n-button>
    </n-alert>

    <NDataTable
      ref="grid"
      :row-props="memory?.rowProps"
      :on-scroll="memory?.scroll"
      :size="appStore.tableSize"
      :remote="remote"
      :loading="loading"
      :scroll-x="tableWidth"
      :columns="shownColumns"
      :data="tableData"
      :row-key="(row) => row[rowKey]"
      :checked-row-keys="checkedRowKeys ?? selection"
      :pagination="isPagination ? pagination : false"
      :flex-height="flexHeight"
      :class="{ 'flex-1 min-h-220': flexHeight }"
      @update:checked-row-keys="onChecked"
      @update:page="onPageChange"
      @update:page-size="onSizeChange"
    >
      <template #empty>
        <slot v-if="displayed && !loading && !failed" name="empty" :loading="loading" :filtered="filtered" :reset="handleReset">
          <n-empty :description="filtered ? t('没有匹配的记录') : t('暂无数据')">
            <template v-if="filtered" #extra>
              <n-button text @click="handleReset">
                {{ t('重置') }}
              </n-button>
            </template>
          </n-empty>
        </slot>
        <span v-else aria-hidden="true" />
      </template>
    </NDataTable>
  </div>
</template>

<script setup>
import { useElementSize } from '@vueuse/core'
import { isEqual } from 'lodash-es'
import { NDataTable } from 'naive-ui'
import { shallowRef, useId } from 'vue'
import { utils, writeFile } from 'xlsx'
import { useListMemory } from '@/composables/listMemory'
import { useAsyncResource } from '@/composables/useAsyncResource'
import { t } from '@/i18n'
import { useAppStore } from '@/store'
import { useColumns } from './columns'
import ColumnSettings from './ColumnSettings.vue'
import { querySnapshot, readPage } from './query'

const props = defineProps({
  /**
   * @remote true: 后端分页  false： 前端分页
   */
  remote: {
    type: Boolean,
    default: true,
  },
  /**
   * @isPagination 是否分页
   */
  isPagination: {
    type: Boolean,
    default: true,
  },
  pageSize: {
    type: Number,
    default: 20,
  },
  scrollX: {
    type: Number,
    default: 1200,
  },
  flexHeight: {
    type: Boolean,
    default: true,
  },
  rowKey: {
    type: String,
    default: 'id',
  },
  checkedRowKeys: Array,
  listCode: String,
  explicitQuery: Boolean,
  queryVersion: Number,
  crossPageSelection: Boolean,
  pageSizes: Array,
  scope: {
    type: Object,
    default: () => ({}),
  },
  signalAware: Boolean,
  failureMode: { type: String, default: 'inline' },
  columns: {
    type: Array,
    required: true,
  },
  /** queryBar中的参数 */
  queryItems: {
    type: Object,
    default() {
      return {}
    },
  },
  /**
   * ! 约定接口入参出参
   * 分页模式需约定分页接口入参
   *    @pageSize 分页参数：一页展示多少条，默认20
   *    @pageNo   分页参数：页码，默认1
   * 需约定接口出参
   *    @pageData 分页模式必须,非分页模式如果没有pageData则取上一层data
   *    @total    分页模式必须，非分页模式如果没有total则取上一层data.length
   */
  getData: {
    type: Function,
    required: true,
  },
  /** 是否支持展开 */
  expand: Boolean,
  /** 查询条件未通过校验时，保留当前结果并暂停请求。 */
  queryDisabled: Boolean,
})

const emit = defineEmits([
  'update:queryItems',
  'onChecked',
  'onDataChange',
  'update:queryFailed',
])
const appStore = useAppStore()
const customizable = [
  'UserMgt',
  'FieldMgt',
  'InstitutionView',
  'ProductCenter',
].includes(props.listCode)
const locked = [
  'name',
  'nameZh',
  'nameCn',
  'code',
  'username',
  'status',
  'enable',
  'enabled',
  'actions',
]
const choices = computed(() => customizable
  ? props.columns.filter(item => typeof item.title === 'string' && item.key).map(item => ({
      key: item.key,
      title: item.title,
      locked: locked.includes(item.key) || !!item.fixed,
    }))
  : [])
const settings = useColumns(customizable ? props.listCode : '', () => choices.value, props.pageSizes)
const shownColumns = computed(() => props.columns.filter(item => !settings.hidden.value.has(item.key)))
const tableWidth = computed(() => settings.hidden.value.size
  ? shownColumns.value.reduce((sum, column) => sum + (Number(column.width || column.minWidth) || 120), 0)
  : props.scrollX)
const root = ref()
const { height } = useElementSize(root)
// 低高度容器先给结果行留出空间，收起时保留筛选控件及未查询输入。
const compact = computed(() => props.flexHeight && height.value > 0 && height.value < 360)
const filterId = useId()
const filterButtonId = useId()
const showFilters = ref(false)
watch(compact, (value) => {
  if (value && document.getElementById(filterId)?.contains(document.activeElement))
    showFilters.value = true
})
const grid = ref()
const memory = props.listCode
  ? useListMemory(props.listCode, props.explicitQuery)
  : null
let restoring = !!memory?.previous && isEqual(memory.previous.scope, props.scope)
const resetVersion = ref(0)
const initial = querySnapshot(props.queryItems)
const applied = shallowRef()
const displayed = shallowRef()
const pending = shallowRef()
const size = ref(settings.pageSize.value ?? props.pageSize)
const page = ref(1)
const tableData = ref([])
const total = ref(0)
const isExpanded = ref(false)
const selection = ref([])
const dirty = computed(() => applied.value && !isEqual(applied.value, querySnapshot(props.queryItems)))
const filtered = computed(() => applied.value && !isEqual(applied.value, initial))
const scopeKey = computed(() => JSON.stringify(querySnapshot(props.scope)))
const resource = useAsyncResource({
  keyOf: request => JSON.stringify(request),
  isEmpty: result => !result.rows.length,
  async load(request, signal) {
    const params = querySnapshot({
      ...request.filters,
      ...request.scope,
    })
    if (props.isPagination && props.remote)
      Object.assign(params, { pageNo: request.page, pageSize: request.size })
    const response = props.signalAware
      ? await props.getData(params, signal)
      : await props.getData(params)
    return readPage(response?.data)
  },
})
const loading = computed(() => ['loading', 'refreshing'].includes(resource.status.value))
const failed = computed(() => resource.status.value === 'error')
const pagination = computed(() => ({
  page: page.value,
  pageSize: size.value,
  ...(props.remote
    ? { itemCount: total.value }
    : {}),
  showSizePicker: !!props.pageSizes?.length,
  pageSizes: props.pageSizes,
  disabled: props.queryDisabled || loading.value || failed.value,
  prefix: ({ itemCount }) => t('共 {0} 条数据', itemCount),
}))

function toggleExpand() {
  isExpanded.value = !isExpanded.value
}

function clearChecked() {
  if (props.crossPageSelection)
    return
  if (selection.value.length || props.checkedRowKeys?.length)
    emit('onChecked', [])
  selection.value = []
}

async function execute(request) {
  if (props.queryDisabled)
    return
  pending.value = request
  applied.value = request.filters
  clearChecked()
  emit('update:queryFailed', false)
  tableData.value = []
  total.value = 0
  displayed.value = undefined
  const result = await resource.run(request)
  if (pending.value !== request || (!result && !failed.value))
    return
  if (!result) {
    emit('update:queryFailed', true)
    emit('onDataChange', [])
    return
  }
  const last = Math.max(1, Math.ceil(result.total / request.size))
  if (props.remote && props.isPagination && !result.rows.length && request.page > last)
    return execute({ ...request, page: last })
  page.value = request.page
  if (size.value !== request.size)
    settings.resize(request.size)
  size.value = request.size
  displayed.value = request
  total.value = result.total
  tableData.value = result.rows
  memory?.save(request)
  void memory?.attach(root.value, grid.value, restoring)
  restoring = false
  emit('onDataChange', result.rows)
}

function query(filters, targetPage, pageSize = size.value) {
  return execute({
    filters: querySnapshot(filters),
    scope: querySnapshot(props.scope),
    page: targetPage,
    size: pageSize,
  })
}

function handleSearch(keepCurrentPage = false) {
  if (restoring && !pending.value) {
    const saved = memory.previous
    emit('update:queryItems', querySnapshot(saved.filters))
    return query(saved.filters, saved.page, props.pageSizes?.includes(saved.size)
      ? saved.size
      : props.pageSize)
  }
  return query(props.queryItems, keepCurrentPage ? page.value : 1)
}
function submitFilters() {
  if (props.queryDisabled)
    return
  void handleSearch()
  if (compact.value) {
    showFilters.value = false
    root.value.scrollTop = 0
    document.getElementById(filterButtonId)?.focus()
  }
}
function refresh(keepPage = true) {
  return query(applied.value ?? initial, keepPage ? page.value : 1)
}
function retry() {
  if (failed.value && pending.value && resource.failure.value?.retryable)
    return execute({ ...pending.value })
}
async function handleReset() {
  // 部分输入组件接收到 undefined 后会保留内部值，重建筛选区以清除动态字段。
  resetVersion.value++
  emit('update:queryItems', querySnapshot(initial))
  await nextTick()
  return query(initial, 1)
}
function onPageChange(currentPage) {
  if (props.queryDisabled || loading.value || failed.value || !Number.isSafeInteger(currentPage) || currentPage < 1)
    return
  if (displayed.value && currentPage > Math.max(1, Math.ceil(total.value / size.value)))
    return
  if (props.remote)
    return query(applied.value ?? props.queryItems, currentPage)
  clearChecked()
  page.value = currentPage
}
function onSizeChange(nextSize) {
  if (!props.pageSizes?.includes(nextSize) || props.queryDisabled || loading.value || failed.value)
    return
  if (props.remote)
    return query(applied.value ?? props.queryItems, 1, nextSize)
  clearChecked()
  size.value = nextSize
  page.value = 1
}
watch([
  scopeKey,
  () => props.queryVersion,
], ([, version], [, previousVersion]) => {
  restoring = false
  resource.reset()
  pending.value = displayed.value = undefined
  tableData.value = []
  total.value = 0
  page.value = 1
  emit('update:queryFailed', false)
  if (props.queryDisabled) {
    clearChecked()
    emit('onDataChange', [])
  }
  else if (version !== previousVersion) {
    void handleSearch()
  }
  else {
    void refresh()
  }
})

function onChecked(rowKeys) {
  if (!loading.value && !failed.value && props.columns.some(item => item.type === 'selection')) {
    selection.value = rowKeys
    emit('onChecked', rowKeys)
  }
}
function handleExport(columns = props.columns, data = tableData.value) {
  if (!data?.length)
    return $message.warning(t('没有数据'))
  const columnsData = columns.filter(item => !!item.title && !item.hideInExcel)
  const thKeys = columnsData.map(item => item.key)
  const thData = columnsData.map(item => item.title)
  const trData = data.map(item => thKeys.map(key => item[key]))
  const sheet = utils.aoa_to_sheet([thData, ...trData])
  const workBook = utils.book_new()
  utils.book_append_sheet(workBook, sheet, t('数据报表'))
  writeFile(workBook, t('数据报表.xlsx'))
}

defineExpose({
  refresh,
  retry,
  onSizeChange,
  handleSearch,
  handleReset,
  handleExport,
  onPageChange,
})
</script>

<style scoped>
.me-crud {
  container-type: inline-size;
}
.query-panel {
  max-height: max(180px, 45%);
  background: rgba(127, 127, 127, 0.04);
}
.query-panel.query-expanded {
  max-height: none;
}
@container (max-width: 800px) {
  .me-crud-query {
    flex-direction: column;
    padding: 0;
  }
  .me-crud-query > div:first-child {
    flex-basis: auto;
  }
  .me-crud-query-actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: end;
    row-gap: 8px;
  }
  .me-crud-query :deep(.n-space > div),
  .me-crud-query :deep(.date-range-filter) {
    max-width: 100%;
  }
  .me-crud-query :deep(.date-range-filter-labeled) {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
