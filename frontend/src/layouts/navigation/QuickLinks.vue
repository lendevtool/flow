<template>
  <n-card v-if="nav.favorites.length || nav.recent.length" size="small">
    <div v-for="group in groups" :key="group.key" class="flex flex-wrap items-center gap-12 py-6">
      <strong>{{ t(group.title) }}</strong>
      <n-button v-for="code in group.codes" :key="code" text type="primary" class="max-w-full" @click="nav.navigate(code)">
        <n-ellipsis>{{ nav.entries.get(code)?.title }}</n-ellipsis>
      </n-button>
      <n-button text class="ml-auto" :aria-label="[t('清空'), t(group.title)].join(' ')" @click="nav.clear(group.key)">
        {{ t('清空') }}
      </n-button>
    </div>
  </n-card>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { useNavigation } from './navigation'

const nav = useNavigation()
const groups = computed(() => ([
  { key: 'favorites', title: '收藏', codes: nav.favorites },
  { key: 'recent', title: '最近访问', codes: nav.recent },
] as const).filter(item => item.codes.length))
</script>
