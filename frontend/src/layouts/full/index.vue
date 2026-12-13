<template>
  <div class="wh-full flex">
    <aside
      v-if="!compact"
      class="flex-col flex-shrink-0 transition-width-300"
      :class="appStore.collapsed ? 'w-64' : 'w-220'"
      border-r="1px solid light_border dark:dark_border"
    >
      <SideBar />
    </aside>

    <article class="w-0 flex-col flex-1">
      <CompactHeader v-if="compact" />
      <AppHeader v-else class="h-60 flex-shrink-0" />
      <div class="p-12" border-b="1px solid light_border dark:dark_border">
        <AppTab class="flex-shrink-0" />
      </div>
      <slot />
    </article>
  </div>
</template>

<script setup>
import { useMediaQuery } from '@vueuse/core'
import { AppTab } from '@/layouts/components'
import CompactHeader from '@/layouts/components/CompactHeader.vue'
import { useAppStore } from '@/store'
import AppHeader from './header/index.vue'
import SideBar from './sidebar/index.vue'

const compact = useMediaQuery('(max-width: 660px)')
const appStore = useAppStore()
</script>

<style>
.collapsed {
  width: 64px;
}
</style>
