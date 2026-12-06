<template>
  <n-modal
    :show="true"
    preset="card"
    :title="t('新建商品')"
    :closable="!saving"
    :close-on-esc="!saving"
    :mask-closable="!saving"
    style="width: min(680px, calc(100vw - 24px))"
    @update:show="!$event && emit('close')"
  >
    <n-form label-placement="left" label-align="left" :label-width="86" :disabled="saving" @submit.prevent="create">
      <n-alert v-if="error" type="error" class="mb-12">
        {{ error }}
      </n-alert>
      <div class="product-create-fields">
        <n-form-item class="full" :label="t('商品名称')" required>
          <n-input v-model:value="name" :input-props="{ 'aria-label': t('商品名称') }" :maxlength="200" placeholder="" />
        </n-form-item>
        <n-form-item :label="t('商品分类')">
          <n-input v-model:value="category" :input-props="{ 'aria-label': t('商品分类') }" :maxlength="100" placeholder="" />
        </n-form-item>
        <n-form-item :label="t('计量单位')">
          <n-input v-model:value="unit" :input-props="{ 'aria-label': t('计量单位') }" :maxlength="32" placeholder="" />
        </n-form-item>
        <n-form-item :label="t('品牌')">
          <n-input v-model:value="brand" :input-props="{ 'aria-label': t('品牌') }" :maxlength="100" placeholder="" />
        </n-form-item>
        <n-form-item :label="t('商品编号')">
          {{ t('创建时生成') }}
        </n-form-item>
        <n-form-item :label="t('初始状态')">
          {{ t('待上架') }}
        </n-form-item>
      </div>
      <n-space justify="end">
        <n-button :disabled="saving" @click="emit('close')">
          {{ t('取消') }}
        </n-button>
        <n-button attr-type="submit" type="primary" :loading="saving" :disabled="!name.trim()">
          {{ t('创建并进入流程') }}
        </n-button>
      </n-space>
    </n-form>
  </n-modal>
</template>

<script setup lang="ts">
import type { ProductSummary } from './lifecycle-model'
import { ref } from 'vue'
import { t } from '@/i18n'
import { newWorkbenchKey, workbenchError } from '../model'
import { lifecycleApi } from './lifecycle-api'

const emit = defineEmits<{ close: [], created: [row: ProductSummary] }>()
const name = ref('')
const category = ref('')
const unit = ref('')
const brand = ref('')
const saving = ref(false)
const error = ref('')
let requestKey = newWorkbenchKey()
let lastSubmission = ''

async function create() {
  if (!name.value.trim() || saving.value)
    return
  const fields = {
    name: name.value.trim(),
    category: category.value.trim() || undefined,
    unit: unit.value.trim() || undefined,
    brand: brand.value.trim() || undefined,
  }
  const signature = JSON.stringify(fields)
  if (lastSubmission && lastSubmission !== signature)
    requestKey = newWorkbenchKey()
  lastSubmission = signature
  saving.value = true
  error.value = ''
  try {
    const { data } = await lifecycleApi.create({ requestKey, ...fields })
    emit('created', data)
  }
  catch (failure) {
    error.value = workbenchError(failure, t('新建商品失败'))
  }
  finally {
    saving.value = false
  }
}
</script>

<style scoped>
.product-create-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  column-gap: 18px;
}
.full {
  grid-column: 1 / -1;
}
@media (max-width: 600px) {
  .product-create-fields {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
