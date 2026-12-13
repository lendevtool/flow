<template>
  <n-button v-if="entry" text class="p-6" :type="saved ? 'primary' : 'default'" :aria-pressed="saved" :aria-label="label" :title="label" @click="nav.toggle(entry.code)">
    <i class="text-18" :class="saved ? 'i-mdi:star' : 'i-mdi:star-outline'" aria-hidden="true" />
  </n-button>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { useNavigation } from './navigation'

const props = defineProps<{ code: string }>()
const nav = useNavigation()
const entry = computed(() => nav.entries.get(props.code))
const saved = computed(() => nav.favorites.includes(props.code))
const label = computed(() => [
  t(saved.value ? '取消收藏' : '收藏'),
  entry.value?.title,
].join(' '))
</script>
