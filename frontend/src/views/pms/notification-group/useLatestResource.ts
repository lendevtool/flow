import { computed, ref, shallowRef, watch } from 'vue'
import { useAsyncResource } from '@/composables/useAsyncResource'

type Load<T> = (signal: AbortSignal) => Promise<T>

export function useLatestResource<T>(source: () => Load<T> | null) {
  const error = shallowRef<unknown>(null)
  const revision = ref(0)
  const resource = useAsyncResource<{ id: number, load: Load<T> }, T>({
    keyOf: request => String(request.id),
    load: (request, signal) => request.load(signal),
    isEmpty: value => value === null,
    onFailure: (failure) => {
      error.value = failure
    },
  })
  let id = 0
  watch([source, revision], ([load]) => {
    error.value = null
    if (load)
      void resource.run({ id: ++id, load })
    else
      resource.reset()
  }, { immediate: true })

  return {
    data: computed(() => resource.data.value ?? null),
    loading: computed(() => resource.status.value === 'loading'),
    error,
    reload: () => revision.value++,
  }
}
