<template>
  <n-tag v-if="label" size="small" :type="type">
    {{ label }}
  </n-tag>
  <span v-else>—</span>
</template>

<script setup lang="ts">
defineProps<{ label?: string | null, type?: 'default' | 'info' | 'warning' | 'success' | 'error' }>()
</script>
