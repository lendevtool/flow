<template>
  <n-button v-if="lines" text class="mx-4 p-4" :aria-label="t('操作帮助')" :title="t('操作帮助')" @click="open = true">
    <i class="i-fe:help-circle text-18" aria-hidden="true" />
  </n-button>
  <n-drawer v-if="lines" v-model:show="open" width="min(420px,94vw)">
    <n-drawer-content :title="t('操作帮助')" closable>
      <h3>{{ permissions.routeTitle(route.name, route.meta.title) }}</h3>
      <ol class="list-decimal pl-18">
        <li v-for="line in lines" :key="line" class="mt-16 leading-relaxed">
          {{ t(line) }}
        </li>
      </ol>
    </n-drawer-content>
  </n-drawer>
</template>

<script setup lang="ts">
import { computed, onDeactivated, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { t } from '@/i18n'
import { usePermissionStore } from '@/store'
import { documentHelp } from '@/views/business/document-generation/help'
import { adminHelp } from '@/views/pms/help'
import { profileHelp } from '@/views/profile/help'
import { workbenchHelp } from '@/views/workbench/help'

const mapping: Record<string, string[]> = {
  ...workbenchHelp,
  ...adminHelp,
  ...documentHelp,
  ...profileHelp,
}
const route = useRoute()
const permissions = usePermissionStore()
const lines = computed(() => Object.hasOwn(mapping, String(route.name))
  ? mapping[String(route.name)]
  : undefined)
const open = ref(false)
function close() {
  open.value = false
}
watch(() => route.fullPath, close)
onDeactivated(close)
</script>
