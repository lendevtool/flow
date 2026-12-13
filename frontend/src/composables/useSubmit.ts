import { readonly, ref } from 'vue'

/** 在异步校验开始前取得锁。写请求不取消、不重放。 */
export function useSubmit() {
  const submitting = ref(false)
  async function submit<T>(task: () => Promise<T>) {
    if (submitting.value)
      return
    submitting.value = true
    try {
      return await task()
    }
    finally {
      submitting.value = false
    }
  }
  return {
    submitting: readonly(submitting),
    submit,
  }
}
