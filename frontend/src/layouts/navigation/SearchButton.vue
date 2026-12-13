<template>
  <n-button v-if="nav.entries.size" id="menu-search" text :title="`${t('搜索菜单')} (${shortcutLabel('K')})`" aria-keyshortcuts="Control+k Meta+k" :aria-label="t('搜索菜单')" @click="nav.open = true">
    <i class="i-fe:search text-20" aria-hidden="true" />
  </n-button>
</template>

<script setup lang="ts">
import { shortcutLabel } from '@/composables/shortcuts'
import { t } from '@/i18n'
import { useNavigation } from './navigation'

const nav = useNavigation()
</script>
