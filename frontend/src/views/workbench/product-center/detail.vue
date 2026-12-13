<template>
  <CommonPage>
    <template #title-prefix>
      <n-button text class="mr-16" @click="returnToList">
        <template #icon>
          <i class="i-material-symbols:arrow-left-alt" aria-hidden="true" />
        </template>
        {{ t('返回商品中心') }}
      </n-button>
    </template>
    <LifecycleWorkspace
      v-if="productId"
      :id="productId"
      :key="productId"
      :node-key="nodeKey"
      :operation-id="operationId"
      @preview="preview"
    />
    <n-empty v-else :description="t('找不到该商品')" class="py-28" />
    <ProductReadDrawer v-if="productId && drawer" :id="productId" :node-key="drawer.nodeKey" :operation-id="drawer.operationId" @close="drawer = null" />
  </CommonPage>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { t } from '@/i18n'
import LifecycleWorkspace from './LifecycleWorkspace.vue'
import ProductReadDrawer from './ProductReadDrawer.vue'

defineOptions({ name: 'ProductCenterDetail' })

const route = useRoute()
const router = useRouter()
const drawer = ref<{ nodeKey?: string, operationId?: string } | null>(null)
const productId = computed(() => identifier(route.params.id))
const operationId = computed(() => identifier(route.query.operationId))
const nodeKey = computed(() => typeof route.query.nodeKey === 'string'
  ? route.query.nodeKey
  : undefined)

function identifier(value: unknown) {
  return typeof value === 'string' && /^[1-9]\d*$/.test(value)
    ? value
    : undefined
}
function returnToList() {
  const value = route.query.listPage
  const page = typeof value === 'string' && /^[1-9]\d*$/.test(value)
    ? Number(value)
    : 1
  const query = Number.isSafeInteger(page) && page > 1
    ? {
        page: String(page),
      }
    : {}
  return router.push({ name: 'ProductCenter', query })
}
function preview(nodeKey?: string, operationId?: string) {
  drawer.value = { nodeKey, operationId }
}
</script>
