import { computed, ref } from 'vue'
import { identityKey, readPreference, savePreference } from '@/layouts/navigation/preferences'

export interface ColumnChoice {
  key: string
  title: string
  locked?: boolean
  optional?: boolean
}

export function columnToken(key: string, name: string, version?: number) {
  let hash = 0
  for (const letter of name)
    hash = (Math.imul(hash, 31) + letter.charCodeAt(0)) >>> 0
  return [key, hash, version ?? 0].join(':')
}

export function useColumns(code: string, choices: () => ColumnChoice[], sizes?: number[]) {
  const owner = code && identityKey()
  const key = owner && `${owner}:${code}:columns`
  const data = readPreference(key)
  const settings = data && typeof data === 'object' && 'schema' in data && data.schema === 1
    ? data
    : null
  const saved = ref<string[]>(settings && 'overrides' in settings && Array.isArray(settings.overrides)
    ? settings.overrides.filter(item => typeof item === 'string')
    : [])
  const pageSize = ref(settings && 'pageSize' in settings && typeof settings.pageSize === 'number' && sizes?.includes(settings.pageSize)
    ? settings.pageSize
    : undefined)
  const preview = ref<string[]>()
  const hidden = computed(() => new Set(choices().filter(item =>
    !item.locked && ((preview.value ?? saved.value).includes(item.key) !== !!item.optional)).map(item => item.key)))
  function persist() {
    if (owner && owner === identityKey())
      savePreference(key, { schema: 1, overrides: saved.value, pageSize: pageSize.value })
  }
  function apply(keys: string[]) {
    saved.value = choices().filter(item => !item.locked && keys.includes(item.key)).map(item => item.key)
    persist()
  }
  function resize(size: number) {
    if (sizes?.includes(size)) {
      pageSize.value = size
      persist()
    }
  }
  return {
    hidden,
    preview,
    previewKeys(keys?: string[]) {
      preview.value = keys
    },
    saved,
    pageSize,
    apply,
    resize,
  }
}
