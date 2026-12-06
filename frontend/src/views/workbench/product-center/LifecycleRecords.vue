<template>
  <section v-if="showSkus" class="details-section">
    <div class="section-heading">
      <strong>{{ t('销售规格') }}</strong>
      <n-button v-if="skuEditable" size="small" :disabled="disabled" @click="addSku">
        {{ t('添加规格') }}
      </n-button>
    </div>
    <div class="record-table">
      <n-table :size="appStore.tableSize" :bordered="false" :single-line="false">
        <thead>
          <tr>
            <th>{{ t('SKU 编码') }}</th><th>{{ t('规格说明') }}</th><th>{{ t('计量单位') }}</th><th v-if="skuEditable">
              {{ t('操作') }}
            </th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="sku in records.skus ?? []" :key="sku.key">
            <td><n-input v-if="skuEditable" v-model:value="sku.code" size="tiny" :disabled="disabled" :input-props="{ 'aria-label': t('SKU 编码') }" /><span v-else>{{ sku.code }}</span></td>
            <td><n-input v-if="skuEditable" v-model:value="sku.specification" size="tiny" :disabled="disabled" :input-props="{ 'aria-label': t('规格说明') }" /><span v-else>{{ sku.specification || '—' }}</span></td>
            <td><n-input v-if="skuEditable" v-model:value="sku.unit" size="tiny" :disabled="disabled" :input-props="{ 'aria-label': t('计量单位') }" /><span v-else>{{ sku.unit || '—' }}</span></td>
            <td v-if="skuEditable">
              <n-button text type="error" :disabled="disabled || records.prices?.some(price => price.skuKey === sku.key)" @click="removeSku(sku.key)">
                {{ t('移除') }}
              </n-button>
            </td>
          </tr>
        </tbody>
      </n-table>
    </div>
    <n-empty v-if="!records.skus?.length" size="small" class="py-10" :description="t('暂无销售规格')" />
  </section>
  <section v-if="showPrices" class="details-section">
    <div class="section-heading">
      <strong>{{ t('定价信息') }}</strong>
      <n-button v-if="priceEditable" size="small" :disabled="disabled || !records.skus?.length" @click="addPrice">
        {{ t('添加价格') }}
      </n-button>
    </div>
    <div class="record-table">
      <n-table :size="appStore.tableSize" :bordered="false" :single-line="false">
        <thead>
          <tr>
            <th>{{ t('销售规格') }}</th><th>{{ t('价格类型') }}</th><th>{{ t('币种') }}</th><th>{{ t('价格') }}</th><th v-if="priceEditable">
              {{ t('操作') }}
            </th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(price, index) in records.prices ?? []" :key="index">
            <td>
              <n-select v-if="priceEditable" v-model:value="price.skuKey" size="tiny" :disabled="disabled" :options="skuOptions" :aria-label="t('销售规格')" />
              <span v-else>{{ skuOptions.find(sku => sku.value === price.skuKey)?.label || price.skuKey }}</span>
            </td>
            <td><n-input v-if="priceEditable" v-model:value="price.priceType" size="tiny" :disabled="disabled" :input-props="{ 'aria-label': t('价格类型') }" /><span v-else>{{ price.priceType }}</span></td>
            <td><n-input v-if="priceEditable" v-model:value="price.currency" size="tiny" :disabled="disabled" :input-props="{ 'aria-label': t('币种') }" /><span v-else>{{ price.currency }}</span></td>
            <td><n-input v-if="priceEditable" v-model:value="price.amount" size="tiny" :disabled="disabled" :input-props="{ 'aria-label': t('价格'), 'inputmode': 'decimal' }" /><span v-else>{{ price.amount }}</span></td>
            <td v-if="priceEditable">
              <n-button text type="error" :disabled="disabled" @click="records.prices?.splice(index, 1)">
                {{ t('移除') }}
              </n-button>
            </td>
          </tr>
        </tbody>
      </n-table>
    </div>
    <n-empty v-if="!records.prices?.length" size="small" class="py-10" :description="t('暂无价格记录')" />
  </section>
</template>

<script setup lang="ts">
import type { RecordChanges } from './lifecycle-model'
import { computed } from 'vue'
import { t } from '@/i18n'
import { useAppStore } from '@/store'
import { newWorkbenchKey } from '../model'

const props = defineProps<{ skuEditable: boolean, priceEditable: boolean, disabled?: boolean }>()
const appStore = useAppStore()
const records = defineModel<RecordChanges>({ required: true })
const showSkus = computed(() => props.skuEditable || Boolean(records.value.skus?.length))
const showPrices = computed(() => props.priceEditable || Boolean(records.value.prices?.length))
const skuOptions = computed(() => (records.value.skus ?? []).map(sku => ({ label: sku.code || t('未填写编码'), value: sku.key })))

function addSku() {
  (records.value.skus ??= []).push({
    key: newWorkbenchKey(),
    code: '',
    specification: '',
    unit: '',
  })
}
function removeSku(key: string) {
  records.value.skus = (records.value.skus ?? []).filter(sku => sku.key !== key)
}
function addPrice() {
  (records.value.prices ??= []).push({
    skuKey: skuOptions.value[0]?.value ?? '',
    priceType: 'RETAIL',
    currency: 'CNY',
    amount: '',
  })
}
</script>

<style scoped>
.details-section {
  border-top: 1px solid #8884;
  padding-top: 10px;
  margin-top: 12px;
}
.section-heading {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.record-table {
  overflow-x: auto;
}
.record-table table {
  min-width: 420px;
}
</style>
