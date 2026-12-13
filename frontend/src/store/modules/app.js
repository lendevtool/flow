import { getRgbStr } from '@arco-design/color'
import { useColorMode } from '@vueuse/core'
import { defineStore } from 'pinia'
import { computed } from 'vue'
import { defaultLayout, defaultPrimaryColor, naiveThemeOverrides } from '@/settings'
import { primaryPalette } from '@/store/primaryPalette'
import { updateFavicon } from '@/utils/favicon'

function readSessionAppearance() {
  try {
    // 升级前外观偏好保存在会话中，已有长期偏好会在 Pinia 恢复时覆盖这里的初始值。
    return JSON.parse(sessionStorage.getItem('app')) ?? {}
  }
  catch {
    return {}
  }
}

export const useAppStore = defineStore('app', {
  state: () => {
    const previous = readSessionAppearance()
    // 账号偏好在登录时恢复，其他标签页的浏览器缓存不能覆盖当前选择。
    const colorMode = useColorMode({ emitAuto: true, listenToStorageChanges: false })
    return {
      collapsed: false,
      colorMode,
      isDark: computed(() => colorMode.state.value === 'dark'),
      layout: ['simple', 'normal', 'full', 'empty'].includes(previous.layout)
        ? previous.layout
        : defaultLayout,
      tableSize: previous.tableSize ?? 'medium',
      primaryColor: previous.primaryColor ?? defaultPrimaryColor,
      loadingPalette: null,
      layoutSettingVisible: true,
      naiveThemeOverrides: {
        common: { ...naiveThemeOverrides.common },
      },
    }
  },
  actions: {
    switchCollapsed() {
      this.collapsed = !this.collapsed
    },
    setCollapsed(b) {
      this.collapsed = b
    },
    toggleDark() {
      this.colorMode = this.isDark ? 'light' : 'dark'
    },
    setLayout(v) {
      this.layout = v
    },
    setPrimaryColor(color) {
      this.primaryColor = color
    },
    setThemeColor(color = this.primaryColor, isDark = this.isDark) {
      const { primary, hover, pressed } = primaryPalette(color, isDark)
      if (this.loadingPalette?.source !== color || this.loadingPalette?.[isDark ? 'dark' : 'light'] !== primary) {
        const other = primaryPalette(color, !isDark).primary
        this.loadingPalette = {
          source: color,
          light: isDark ? other : primary,
          dark: isDark ? primary : other,
        }
      }
      document.body.style.setProperty('--primary-color', getRgbStr(primary))
      updateFavicon(getRgbStr(primary))
      Object.assign(this.naiveThemeOverrides.common, {
        primaryColor: primary,
        primaryColorHover: hover,
        primaryColorSuppl: hover,
        primaryColorPressed: pressed,
      })
    },
  },
  persist: [
    {
      pick: ['collapsed'],
      storage: sessionStorage,
    },
    {
      key: 'flow-appearance',
      pick: [
        'layout',
        'tableSize',
        'primaryColor',
        'loadingPalette',
        'layoutSettingVisible',
      ],
      afterHydrate: ({ store }) => store.$persist(),
    },
  ],
})
