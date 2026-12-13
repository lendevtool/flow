import type { Router } from 'vue-router'
import type { Entry } from './menu'
import { defineStore } from 'pinia'
import { computed, ref, shallowRef, watch } from 'vue'
import { t } from '@/i18n'
import { usePermissionStore } from '@/store'
import { menuIndex } from './menu'
import { identityKey, readCodes, savePreference } from './preferences'

export const useNavigation = defineStore('menuNavigation', () => {
  const permissions = usePermissionStore()
  const identity = computed(identityKey)
  const router = shallowRef<Router>()
  const entries = computed(() => {
    const instance = router.value
    if (!instance || permissions.startup !== 'ready')
      return new Map<string, Entry>()
    return menuIndex(permissions.menus, permissions.resourcesByCode, (name, path) =>
      instance.hasRoute(name) && instance.resolve(path).name === name)
  })
  const open = ref(false)
  const choosing = ref('')
  const external = computed(() => entries.value.get(choosing.value))
  const favorites = ref<string[]>([])
  const recent = ref<string[]>([])
  const favoriteKey = computed(() => identity.value && `${identity.value}:favorites`)
  const recentKey = computed(() => identity.value && `${identity.value}:recent`)
  function visible(codes: string[]) {
    return codes.filter(code => entries.value.has(code))
  }
  function syncFavorites() {
    favorites.value = visible(readCodes(favoriteKey.value))
  }
  watch(identity, () => {
    open.value = false
    choosing.value = ''
    syncFavorites()
    recent.value = visible(readCodes(recentKey.value, true))
  }, { flush: 'sync' })
  watch(entries, () => {
    favorites.value = visible(favorites.value)
    recent.value = visible(recent.value)
    if (!external.value)
      choosing.value = ''
  })
  function remember(code: unknown) {
    if (typeof code !== 'string' || !entries.value.has(code) || recent.value[0] === code)
      return
    recent.value = [
      code,
      ...recent.value.filter(item => item !== code),
    ].slice(0, 10)
    savePreference(recentKey.value, recent.value, true)
  }
  function bind(instance: Router) {
    router.value = instance
    syncFavorites()
    recent.value = visible(readCodes(recentKey.value, true))
    remember(instance.currentRoute.value.name)
    const stop = instance.afterEach((to, from, failure) => {
      if (!failure && to.name !== from.name)
        remember(to.name)
    })
    function onStorage(event: StorageEvent) {
      if (favoriteKey.value && (event.key === favoriteKey.value || event.key === null))
        syncFavorites()
    }
    window.addEventListener('storage', onStorage)
    return () => {
      stop()
      window.removeEventListener('storage', onStorage)
    }
  }
  // storage 通知可能晚于点击。按用户看到的状态确定意图，取得当前身份的锁后再合并最新收藏。
  async function changeFavorites(code?: string) {
    const key = favoriteKey.value
    const remove = code !== undefined && favorites.value.includes(code)
    function apply() {
      if (key !== favoriteKey.value || (code !== undefined && !entries.value.has(code)))
        return
      if (code === undefined) {
        favorites.value = []
        savePreference(key)
        return
      }
      if (key)
        syncFavorites()
      if (remove) {
        favorites.value = favorites.value.filter(item => item !== code)
      }
      else if (favorites.value.includes(code)) {
        return
      }
      else if (favorites.value.length >= 20) {
        window.$message.warning(t('最多收藏 20 个菜单，请先移除一个'))
        return
      }
      else {
        favorites.value = [code, ...favorites.value]
      }
      savePreference(key, favorites.value)
    }

    if (key) {
      try {
        if (navigator.locks) {
          await navigator.locks.request(key, apply)
          return
        }
      }
      catch (error) {
        // 沙箱或浏览器策略禁用 Web Locks 时仍允许使用本地收藏。
        if (!(error instanceof DOMException))
          throw error
      }
    }
    apply()
  }
  function toggle(code: string) {
    return changeFavorites(code)
  }
  function clear(group: 'favorites' | 'recent') {
    if (group === 'favorites')
      return changeFavorites()
    recent.value = []
    savePreference(recentKey.value, undefined, true)
  }

  async function navigate(code: string, how?: 'embed' | 'outside') {
    const entry = entries.value.get(code)
    if (!entry || !router.value)
      return
    open.value = false
    choosing.value = ''
    if (entry.external) {
      if (!how && entry.external.kind === 'web') {
        choosing.value = code
        return
      }
      if (how !== 'embed') {
        window.open(entry.external.url, '_blank', 'noopener,noreferrer')
        return
      }
    }
    if (entry.path && router.value.resolve(entry.path).name === code) {
      try {
        await router.value.push(entry.path)
      }
      catch {
        window.$message.error(t('页面打开失败，请重试'))
      }
    }
  }
  return {
    open,
    choosing,
    external,
    entries,
    favorites,
    recent,
    bind,
    navigate,
    toggle,
    clear,
  }
})
