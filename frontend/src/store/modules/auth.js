import { defineStore } from 'pinia'
import { clearEditors } from '@/composables/useDirtyGuard'
import { clearRecent } from '@/layouts/navigation/preferences'
import { usePermissionStore, useRouterStore, useTabStore, useUserStore } from '@/store'

export const useAuthStore = defineStore('auth', {
  state: () => ({
    accessToken: undefined,
    sessionExpired: false,
    passwordChangeRequired: false,
  }),
  actions: {
    setToken({ accessToken, passwordChangeRequired = false }) {
      this.sessionExpired = false
      this.accessToken = accessToken
      this.passwordChangeRequired = passwordChangeRequired
    },
    resetToken() {
      this.$reset()
    },
    toLogin() {
      const { router, route } = useRouterStore()
      router.replace({
        path: '/login',
        query: route.query,
      })
    },
    async switchCurrentRole(data) {
      this.resetLoginState(true)
      await nextTick()
      this.setToken(data)
    },
    resetLoginState(switchingRole = false) {
      if (!switchingRole)
        clearRecent()
      clearEditors()
      const { resetUser } = useUserStore()
      const { resetRouter } = useRouterStore()
      const { resetPermission, accessRoutes } = usePermissionStore()
      const { resetTabs } = useTabStore()
      // 重置路由
      resetRouter(accessRoutes)
      // 重置用户
      resetUser()
      // 重置权限
      resetPermission()
      // 重置Tabs
      resetTabs()
      // 重置token
      this.resetToken()
    },
    async logout() {
      this.resetLoginState()
      this.toLogin()
    },
  },
  persist: {
    key: 'vue-naivue-admin_auth',
    pick: ['accessToken', 'passwordChangeRequired'],
  },
})
