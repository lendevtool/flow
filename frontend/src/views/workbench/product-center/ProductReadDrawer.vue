<template>
  <n-drawer :show="true" placement="right" width="min(1060px, 94vw)" :aria-label="t('查看商品信息')" @update:show="!$event && emit('close')">
    <n-drawer-content :title="t('查看信息')" closable>
      <LifecycleWorkspace :id="id" :node-key="nodeKey" :operation-id="operationId" readonly />
    </n-drawer-content>
  </n-drawer>
</template>

<script setup lang="ts">
import { t } from '@/i18n'
import LifecycleWorkspace from './LifecycleWorkspace.vue'

defineProps<{ id: string, nodeKey?: string, operationId?: string }>()
const emit = defineEmits<{ close: [] }>()
</script>
