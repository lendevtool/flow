import { t } from '@/i18n'
import { usePermissionStore, useUserStore } from '@/store'

function userPrefix() {
  const id = useUserStore().userId
  if (id == null || id === '')
    return ''
  const base = encodeURIComponent(import.meta.env.BASE_URL)
  return `flow:ux:v1:${base}:${encodeURIComponent(String(id))}:`
}

export function identityKey() {
  const prefix = userPrefix()
  const role = useUserStore().currentRole?.code
  if (!prefix || !role || usePermissionStore().startup !== 'ready')
    return ''
  return prefix + encodeURIComponent(role)
}

const memory = new Map<string, string | null>()
let warned = false
function warn() {
  if (warned)
    return
  warned = true
  window.$message?.warning(t('此设置仅在本次使用中有效'))
}

export function readPreference(key: string, session = false): unknown {
  if (!key)
    return
  try {
    const raw = memory.has(key)
      ? memory.get(key)
      : (session ? window.sessionStorage : window.localStorage).getItem(key)
    if (raw != null)
      return JSON.parse(raw)
  }
  catch {
    memory.set(key, null)
    warn()
  }
}

export function savePreference(key: string, value?: unknown, session = false) {
  if (!key)
    return
  const raw = value === undefined
    ? null
    : JSON.stringify(value)
  try {
    const store = session ? window.sessionStorage : window.localStorage
    if (raw === null)
      store.removeItem(key)
    else store.setItem(key, raw)
    memory.delete(key)
  }
  catch {
    memory.set(key, raw)
    warn()
  }
}

// 正常退出同时清理当前用户其他角色在本标签页中的访问历史。
export function clearRecent() {
  const prefix = userPrefix()
  if (!prefix)
    return
  const keys = new Set(memory.keys())
  try {
    for (const key of Object.keys(window.sessionStorage))
      keys.add(key)
  }
  catch {
    warn()
  }
  for (const key of keys) {
    if (key.startsWith(prefix) && key.endsWith(':recent'))
      savePreference(key, undefined, true)
  }
}

export function readCodes(key: string, session = false): string[] {
  const data = readPreference(key, session)
  if (data === undefined)
    return []
  if (Array.isArray(data) && data.every(code => typeof code === 'string')) {
    return [
      ...new Set<string>(data),
    ].slice(0, session ? 10 : 20)
  }
  warn()
  return []
}
