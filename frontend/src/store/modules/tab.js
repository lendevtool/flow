import { defineStore } from 'pinia'
import { canLeaveEditor, closeWithEditors } from '@/composables/useDirtyGuard'
import { useRouterStore } from './router'

export const useTabStore = defineStore('tab', {
  state: () => ({
    tabs: [],
    activeTab: '',
    reloading: false,
  }),
  getters: {
    activeIndex() {
      return this.tabs.findIndex(item => item.path === this.activeTab)
    },
  },
  actions: {
    async setActiveTab(path) {
      await nextTick() // tab栏dom更新完再设置激活，让tab栏定位到新增的tab上生效
      this.activeTab = path
    },
    setTabs(tabs) {
      this.tabs = tabs
    },
    addTab(tab = {}) {
      const findIndex = this.tabs.findIndex(item => (item.key ?? item.path) === (tab.key ?? tab.path))
      if (findIndex !== -1) {
        this.tabs.splice(findIndex, 1, tab)
      }
      else {
        this.setTabs([...this.tabs, tab])
      }
      this.setActiveTab(tab.path)
    },
    async reloadTab(path, keepAlive) {
      const findItem = this.tabs.find(item => item.path === path)
      if (!findItem || !(await canLeaveEditor()))
        return
      // 更新key可让keepAlive失效
      if (keepAlive)
        findItem.keepAlive = false
      $loadingBar.start()
      this.reloading = true
      await nextTick()
      this.reloading = false
      findItem.keepAlive = !!keepAlive
      setTimeout(() => {
        document.documentElement.scrollTo({ left: 0, top: 0 })
        $loadingBar.finish()
      }, 100)
    },
    async closeTabs(paths) {
      const keys = this.tabs.filter(tab => paths.includes(tab.path)).map(tab => tab.key ?? tab.path)
      const remove = () => this.setTabs(this.tabs.filter(tab => !paths.includes(tab.path)))
      if (!paths.includes(this.activeTab))
        return closeWithEditors(keys, remove)
      const to = this.tabs.filter(tab => !paths.includes(tab.path)).at(-1)?.path || '/'
      return closeWithEditors(keys, remove, {
        from: this.activeTab,
        to,
        push: () => useRouterStore().router.push(to),
      })
    },
    removeTab(path) {
      return this.closeTabs([path])
    },
    removeOther(curPath = this.activeTab) {
      if (this.tabs.some(tab => tab.path === curPath))
        return this.closeTabs(this.tabs.filter(tab => tab.path !== curPath).map(tab => tab.path))
    },
    removeLeft(curPath) {
      const index = this.tabs.findIndex(tab => tab.path === curPath)
      if (index > 0)
        return this.closeTabs(this.tabs.slice(0, index).map(tab => tab.path))
    },
    removeRight(curPath) {
      const index = this.tabs.findIndex(tab => tab.path === curPath)
      if (index >= 0)
        return this.closeTabs(this.tabs.slice(index + 1).map(tab => tab.path))
    },
    resetTabs() {
      this.$reset()
    },
  },
  persist: {
    pick: ['tabs'],
    storage: sessionStorage,
  },
})
