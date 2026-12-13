<template>
  <n-popover trigger="click" style="max-width:min(340px,85vw)">
    <template #trigger>
      <n-button text :aria-label="t('操作帮助')" class="mx-4 p-4">
        <i class="i-fe:help-circle text-16" aria-hidden="true" />
      </n-button>
    </template>
    <slot />
  </n-popover>
</template>

<script setup lang="ts">
import { t } from '@/i18n'
</script>
