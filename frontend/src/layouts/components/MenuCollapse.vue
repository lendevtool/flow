<template>
  <button
    id="menu-collapse" type="button" :aria-label="t(appStore.collapsed ? '展开菜单' : '折叠菜单')"
    :aria-expanded="!appStore.collapsed"
    class="f-c-c cursor-pointer rounded-4 auto-bg-hover bg-transparent p-6 text-22 transition-all-300"
    @click="appStore.switchCollapsed"
  >
    <i aria-hidden="true" :class="appStore.collapsed ? 'i-line-md-menu-unfold-left' : 'i-line-md-menu-fold-left'" />
  </button>
</template>

<script setup>
import { t } from '@/i18n'
import { useAppStore } from '@/store'

const appStore = useAppStore()
</script>
