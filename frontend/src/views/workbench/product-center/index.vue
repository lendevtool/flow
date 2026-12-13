<template>
  <CommonPage>
    <template #action>
      <n-button v-if="permissions.resourcesByCode.has('ProductCenterCreate')" type="primary" @click="creating = true">
        <template #icon>
          <i class="i-fe:plus" aria-hidden="true" />
        </template>
        {{ t('新建商品') }}
      </n-button>
    </template>

    <div class="h-full min-h-0 flex flex-col">
      <n-alert v-if="listFailed" type="error" class="mb-12">
        {{ t('加载商品失败') }}
        <n-button text class="ml-8" @click="table?.retry()">
          {{ t('重试') }}
        </n-button>
      </n-alert>
      <MeCrud
        ref="table"
        list-code="ProductCenter"
        failure-mode="external"
        :scroll-x="1040"
        :page-size="20"
        :columns="columns"
        :get-data="list"
        class="min-h-0 flex-1"
        @update:query-failed="listFailed = $event"
      />
    </div>

    <ProductCreate v-if="creating" @close="creating = false" @created="created" />
    <ProductReadDrawer v-if="previewId" :id="previewId" @close="previewId = null" />
  </CommonPage>
</template>

<script setup lang="ts">
import type { DataTableColumns } from 'naive-ui'
import type { ProductSummary } from './lifecycle-model'
import { NTag } from 'naive-ui'
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import TableActions from '@/components/common/TableActions.vue'
import MeCrud from '@/components/me/crud/index.vue'
import { t } from '@/i18n'
import { usePermissionStore } from '@/store'
import { formatDateTime } from '@/utils'
import { lifecycleApi } from './lifecycle-api'
import { statusLabel } from './lifecycle-model'
import ProductCreate from './ProductCreate.vue'
import ProductReadDrawer from './ProductReadDrawer.vue'

defineOptions({ name: 'ProductCenter' })

const router = useRouter()
const route = useRoute()
const currentPage = ref(1)
const permissions = usePermissionStore()
const table = ref<InstanceType<typeof MeCrud> | null>(null)
const listFailed = ref(false)
const creating = ref(false)
const previewId = ref<string | null>(null)

const columns = computed<DataTableColumns<ProductSummary>>(() => [
  {
    title: t('商品编号'),
    key: 'code',
    minWidth: 105,
    ellipsis: { tooltip: true },
  },
  {
    title: t('商品名称'),
    key: 'name',
    minWidth: 145,
    ellipsis: { tooltip: true },
    render: row => h('button', {
      type: 'button',
      class: 'max-w-full truncate border-0 bg-transparent p-0 text-left text-primary',
      onClick: () => open(row.id),
    }, row.name),
  },
  {
    title: t('商品分类'),
    key: 'category',
    minWidth: 108,
    ellipsis: { tooltip: true },
    render: row => row.category || '—',
  },
  {
    title: t('品牌'),
    key: 'brand',
    minWidth: 95,
    ellipsis: { tooltip: true },
    render: row => row.brand || '—',
  },
  {
    title: t('商品状态'),
    key: 'status',
    width: 94,
    render: row => h(NTag, {
      size: 'small',
      type: row.status === 'LISTED'
        ? 'success'
        : row.status === 'PENDING_LIST'
          ? 'warning'
          : 'default',
    }, () => t(statusLabel(row.status))),
  },
  {
    title: t('流程进度'),
    key: 'progress',
    minWidth: 235,
    ellipsis: { tooltip: true },
    render: row => row.progress || '—',
  },
  {
    title: t('更新时间'),
    key: 'updatedAt',
    minWidth: 155,
    render: row => row.updatedAt
      ? formatDateTime(row.updatedAt)
      : '—',
  },
  {
    title: t('操作'),
    key: 'actions',
    width: 102,
    align: 'right',
    fixed: 'right',
    render: row => h(TableActions, {
      actions: [
        {
          key: 'detail',
          label: t('查看信息'),
          onClick: () => { previewId.value = row.id },
        },
      ],
    }),
  },
])

function requestedPage() {
  const page = route.query.page
  return typeof page === 'string' && /^[1-9]\d*$/.test(page) && Number.isSafeInteger(Number(page))
    ? Number(page)
    : 1
}
onMounted(() => {
  if (route.query.page !== undefined)
    void table.value?.onPageChange(requestedPage())
  else
    void table.value?.handleSearch()
})
watch(() => route.query.page, () => {
  if (route.name === 'ProductCenter' && requestedPage() !== currentPage.value)
    void table.value?.onPageChange(requestedPage())
})

function refresh() {
  return table.value?.refresh()
}
function list(params: { pageNo: number, pageSize: number }) {
  currentPage.value = params.pageNo
  return lifecycleApi.list(params)
}
async function open(id: string) {
  if (currentPage.value !== Number(route.query.page ?? 1)) {
    const failure = await router.replace({
      query: {
        ...route.query,
        page: currentPage.value > 1
          ? currentPage.value
          : undefined,
      },
    })
    if (failure)
      return
  }
  void router.push({
    name: 'ProductCenterDetail',
    params: { id },
    query: currentPage.value > 1
      ? {
          listPage: String(currentPage.value),
        }
      : {},
  })
}
function created(row: ProductSummary) {
  creating.value = false
  void refresh()
  open(row.id)
}
</script>
