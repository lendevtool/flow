<template>
  <AppCard class="h-52 flex shrink-0 items-center gap-12 px-12">
    <n-button id="menu-collapse" text :aria-label="t('展开菜单')" :aria-expanded="open" @click="open = true">
      <i class="i-fe:menu text-22" aria-hidden="true" />
    </n-button>
    <strong class="min-w-0 flex-1 truncate">{{ permissions.routeTitle(route.name, route.meta.title) }}</strong>
    <SearchButton />
    <ToggleTheme />
    <LayoutSetting />
    <LanguageSelect />
    <NotificationBell />
    <UserAvatar />
    <n-drawer v-model:show="open" placement="left" width="min(300px, 88vw)">
      <n-drawer-content :title="t('菜单')" closable>
        <RouterLink to="/" class="block px-18 py-8" @click="open = false">{{ t('首页') }}</RouterLink>
        <SideMenu expanded @navigate="open = false" />
      </n-drawer-content>
    </n-drawer>
  </AppCard>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRoute } from 'vue-router'
import LayoutSetting from '@/components/common/LayoutSetting.vue'
import ToggleTheme from '@/components/common/ToggleTheme.vue'
import { t } from '@/i18n'
import LanguageSelect from '@/i18n/LanguageSelect.vue'
import SearchButton from '@/layouts/navigation/SearchButton.vue'
import { usePermissionStore } from '@/store'
import NotificationBell from './NotificationBell.vue'
import SideMenu from './SideMenu.vue'
import UserAvatar from './UserAvatar.vue'

const permissions = usePermissionStore()
const route = useRoute()
const open = ref(false)
</script>

<style scoped>
:deep(#user-dropdown > div.ml-12) {
  display: none;
}
</style>
