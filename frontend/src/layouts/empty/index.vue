<template>
  <div class="wh-full flex flex-col">
    <div class="flex shrink-0 items-center justify-end gap-12" :class="business ? 'h-48 px-16' : 'fixed right-16 top-16 z-10'">
      <RouterLink v-if="canOpenProfile" to="/profile" class="text-14 text-primary">
        {{ t('个人资料') }}
      </RouterLink>
      <template v-if="business">
        <SearchButton />
        <NotificationBell />
        <LayoutSetting />
      </template>
      <LanguageSelect />
    </div>
    <div class="min-h-0 flex-1">
      <slot />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import LayoutSetting from '@/components/common/LayoutSetting.vue'
import { t } from '@/i18n'
import LanguageSelect from '@/i18n/LanguageSelect.vue'
import NotificationBell from '@/layouts/components/NotificationBell.vue'
import SearchButton from '@/layouts/navigation/SearchButton.vue'
import { usePermissionStore } from '@/store'

const route = useRoute()
const permissionStore = usePermissionStore()
const business = computed(() => ![
  'Login',
  '403',
  '404',
  'UnmatchedRoute',
].includes(String(route.name)))
const canOpenProfile = computed(() => route.path !== '/profile' && permissionStore.hasRoute('/profile'))
</script>
