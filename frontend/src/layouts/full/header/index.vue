<template>
  <AppCard class="flex items-center px-12" border-b="1px solid light_border dark:dark_border">
    <MenuCollapse />

    <BreadCrumb class="min-w-0 overflow-hidden" />

    <div class="ml-auto flex flex-shrink-0 items-center px-12 text-18">
      <SearchButton class="mr-16" />
      <BeginnerGuide />

      <ToggleTheme />

      <Fullscreen />

      <template v-if="demoMode">
        <a class="i-fe:github mr-16 hidden lg:inline-block" href="https://github.com/zclzone/vue-naive-admin/tree/2.x" aria-label="GitHub" target="_blank" rel="noopener noreferrer" />
        <a class="i-fe:git-branch mr-16 hidden lg:inline-block" href="https://gitee.com/isme-admin/vue-naive-admin/tree/2.x" aria-label="Gitee" target="_blank" rel="noopener noreferrer" />
      </template>

      <ThemeSetting id="theme-setting" class="mr-16" />

      <LayoutSetting class="mr-16" />
      <LanguageSelect class="mr-12" />
      <NotificationBell class="mr-12" />
      <UserAvatar />
    </div>
  </AppCard>
</template>

<script setup>
import { ToggleTheme } from '@/components'
import LayoutSetting from '@/components/common/LayoutSetting.vue'
import LanguageSelect from '@/i18n/LanguageSelect.vue'
import { BeginnerGuide, BreadCrumb, Fullscreen, MenuCollapse, UserAvatar } from '@/layouts/components'
import NotificationBell from '@/layouts/components/NotificationBell.vue'
import SearchButton from '@/layouts/navigation/SearchButton.vue'
import { demoMode } from '@/settings'
</script>

<style scoped>
@media (max-width: 900px) {
  :deep(#user-dropdown > div.ml-12) {
    display: none;
  }
}
</style>
