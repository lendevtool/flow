import { computed, onScopeDispose, readonly, ref, shallowRef } from 'vue'
import { t } from '@/i18n'

type ReadStatus = 'idle' | 'loading' | 'success' | 'empty' | 'error' | 'refreshing'
interface ReadOptions<K, T> {
  keyOf: (params: K) => string
  load: (params: K, signal: AbortSignal) => Promise<T>
  isEmpty: (value: T) => boolean
  retainOnRefresh?: boolean
  onFailure?: (error: unknown) => void
}
interface ReadFailure {
  code?: number | string
  message: string
  retryable: boolean
}

/** 仅用于读取。调用者传入参数快照，取消不依赖传输层是否支持 AbortSignal。 */
export function useAsyncResource<K, T>(options: ReadOptions<K, T>) {
  const status = ref<ReadStatus>('idle')
  const data = shallowRef<T>()
  const failure = shallowRef<ReadFailure>()
  const stale = computed(() => status.value === 'error' && data.value !== undefined)
  let displayedKey: string | undefined
  let last: { params: K } | undefined
  let active: AbortController | undefined
  let disposed = false

  async function run(params: K) {
    if (disposed)
      return
    active?.abort()
    const current = new AbortController()
    active = current
    last = { params }
    const key = options.keyOf(params)
    failure.value = undefined
    if (key === displayedKey && options.retainOnRefresh) {
      status.value = 'refreshing'
    }
    else {
      displayedKey = undefined
      data.value = undefined
      status.value = 'loading'
    }
    try {
      const result = await options.load(params, current.signal)
      if (current !== active)
        return
      const empty = options.isEmpty(result)
      displayedKey = key
      data.value = result
      status.value = empty ? 'empty' : 'success'
      return result
    }
    catch (error) {
      if (current !== active)
        return
      const code = (error as { code?: string | number })?.code
      failure.value = {
        code,
        message: t('加载失败，请重试'),
        retryable: ![401, 11007, 11008].includes(Number(code)),
      }
      status.value = 'error'
      options.onFailure?.(error)
    }
    finally {
      if (current === active)
        active = undefined
    }
  }

  function reset() {
    active?.abort()
    active = undefined
    last = undefined
    displayedKey = undefined
    failure.value = undefined
    data.value = undefined
    status.value = 'idle'
  }
  function refresh() {
    if (last)
      return run(last.params)
  }
  function retry() {
    if (failure.value?.retryable)
      return refresh()
  }
  onScopeDispose(() => {
    disposed = true
    reset()
  })
  return {
    status: readonly(status),
    data: computed(() => data.value),
    failure: readonly(failure),
    stale,
    run,
    refresh,
    retry,
    reset,
  }
}
