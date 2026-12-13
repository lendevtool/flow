<template>
  <n-alert type="warning" class="mb-12">
    {{ t('配置已被他人更新。当前草稿已保留，请核对后重新加载已保存的配置。') }}
    <n-popconfirm :positive-text="t('重新加载')" :negative-text="t('取消')" @positive-click="emit('reload')">
      <template #trigger>
        <n-button text type="primary" :loading="loading">
          {{ t('重新加载') }}
        </n-button>
      </template>
      {{ t('放弃未保存修改并重新加载') }}
    </n-popconfirm>
  </n-alert>
</template>

<script setup lang="ts">
import { t } from '@/i18n'

defineProps<{ loading: boolean }>()
const emit = defineEmits<{ reload: [] }>()
</script>
