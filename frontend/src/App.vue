<template>
  <ProConfigProvider
    class="wh-full"
    :locale="proLocale"
    :date-locale="naiveDateLocale"
    :theme="appStore.isDark ? darkTheme : undefined"
    :theme-overrides="themeOverrides"
  >
    <main v-if="auth.sessionExpired" class="wh-full f-c-c p-16">
      <n-result status="warning" :title="t('登录已过期，请重新登录')" :description="t('旧页面已关闭。重新登录后，请核对最新的办理记录。')">
        <template #footer>
          <n-button type="primary" @click="auth.logout()">
            {{ t('重新登录') }}
          </n-button>
        </template>
      </n-result>
    </main>
    <main v-else-if="permissions.startup === 'loading' || permissions.startup === 'failed'" class="wh-full f-c-c p-16">
      <n-spin v-if="permissions.startup === 'loading'" :description="t('正在加载用户和菜单')" />
      <n-result
        v-else
        status="error"
        :title="permissions.roleUnavailable ? t('当前角色不可用') : t('用户或菜单加载失败')"
        :description="permissions.roleUnavailable ? t('请联系管理员恢复角色后重新加载，或退出登录后选择其他角色。') : t('请检查网络连接后重新加载。')"
      >
        <template #footer>
          <n-space justify="center">
            <n-button @click="auth.logout()">
              {{ t('退出登录') }}
            </n-button>
            <n-button type="primary" @click="router.replace({ ...permissions.retryTarget, force: true })">
              {{ t('重新加载') }}
            </n-button>
          </n-space>
        </template>
      </n-result>
    </main>
    <router-view v-else-if="Layout" v-slot="{ Component, route: curRoute }">
      <component :is="Layout">
        <transition name="fade-slide" mode="out-in" appear>
          <KeepAlive :include="keepAliveNames">
            <component :is="Component" v-if="!tabStore.reloading" :key="routeTabKey(router, curRoute)" />
          </KeepAlive>
        </transition>
      </component>
    </router-view>
    <template v-if="!auth.sessionExpired">
      <MenuSearch />
      <PersonDetailsDrawer />
    </template>
  </ProConfigProvider>
</template>

<script setup>
import { darkTheme } from 'naive-ui'
import { enUS, ProConfigProvider, zhCN } from 'pro-naive-ui'
import { onBeforeUnmount } from 'vue'
import PersonDetailsDrawer from '@/components/common/PersonDetailsDrawer.vue'
import { pruneLists } from '@/composables/listMemory'
import { installShortcuts } from '@/composables/shortcuts'
import { language, naiveDateLocale, t } from '@/i18n'
import MenuSearch from '@/layouts/navigation/MenuSearch.vue'
import { useNavigation } from '@/layouts/navigation/navigation'
import { identityKey } from '@/layouts/navigation/preferences'
import { routeTabKey } from '@/router/routeTabKey'
import { useAppStore, useAuthStore, usePermissionStore, useTabStore } from '@/store'

const proLocale = computed(() => language.value === 'en-US'
  ? enUS
  : zhCN)
watchEffect(() => {
  document.documentElement.lang = language.value
})

const layouts = new Map()
function getLayout(name) {
  // 利用map将加载过的layout缓存起来，防止重新加载layout导致页面闪烁
  if (layouts.get(name))
    return layouts.get(name)
  const layout = markRaw(defineAsyncComponent(() => import(`@/layouts/${name}/index.vue`)))
  layouts.set(name, layout)
  return layout
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const nav = useNavigation()
onBeforeUnmount(nav.bind(router))
onBeforeUnmount(installShortcuts(
  () => !auth.sessionExpired && nav.entries.size > 0 && ![
    'Login',
    '403',
    '404',
    'UnmatchedRoute',
  ].includes(route.name),
  () => {
    if (nav.open)
      document.querySelector('[data-menu-search] input')?.focus()
    else nav.open = true
  },
))
const appStore = useAppStore()
const permissions = usePermissionStore()
const themeOverrides = computed(() => ({
  ...appStore.naiveThemeOverrides,
  DataTable: {
    fontSizeSmall: '12px',
    thPaddingSmall: '6px',
    tdPaddingSmall: '2px 6px 2px 6px',
    thPaddingLarge: '16px 12px',
    tdPaddingLarge: '16px 12px',
  },
}))
const Layout = computed(() => {
  if (!route.matched?.length)
    return null
  return getLayout(route.meta?.layout || appStore.layout)
})

const tabStore = useTabStore()
watchEffect(() => {
  pruneLists(identityKey(), new Set(tabStore.tabs.map(item => item.key ?? item.path)), permissions.resourcesByCode)
})
const keepAliveNames = computed(() => {
  return tabStore.tabs.filter(item => item.keepAlive).map(item => item.name)
})

watchEffect(() => {
  appStore.setThemeColor(appStore.primaryColor, appStore.isDark)
})
</script>
