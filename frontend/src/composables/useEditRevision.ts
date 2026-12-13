import { ref } from 'vue'

/** 从开始校验到写入完成只允许一次提交。冲突后必须由用户确认重新加载。 */
export function useEditRevision() {
  const saving = ref(false)
  const conflict = ref(false)

  async function save(write: () => Promise<void>) {
    if (saving.value || conflict.value)
      return
    saving.value = true
    try {
      await write()
    }
    catch (error) {
      // 其余请求错误由 HTTP 拦截器提示。
      if (error && typeof error === 'object' && 'code' in error && error.code === 409)
        conflict.value = true
    }
    finally {
      saving.value = false
    }
  }

  async function reload(read: () => Promise<void>) {
    if (saving.value || !conflict.value)
      return
    saving.value = true
    try {
      await read()
      conflict.value = false
    }
    catch {
      // 保留冲突和草稿，允许重试。
    }
    finally {
      saving.value = false
    }
  }

  return { saving, conflict, save, reload }
}
