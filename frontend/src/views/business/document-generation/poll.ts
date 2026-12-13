import type { Generation } from './api'
import { ref } from 'vue'

type Read = (id: string, signal: AbortSignal) => Promise<{ data: Generation }>

// 只管理同一条生成记录的 GET，写入请求及幂等键由编辑器持有。
export function createGenerationPoll(read: Read, finish: (row: Generation) => void) {
  const checking = ref(false)
  const paused = ref(false)
  const failed = ref(false)
  let id: string | undefined
  let visible = false
  let deadline = 0
  let attempt = 0
  let failures = 0
  let timer: ReturnType<typeof setTimeout> | undefined
  let active: AbortController | undefined

  function cancel() {
    clearTimeout(timer)
    active?.abort()
    active = undefined
    checking.value = false
  }
  function renew() {
    attempt = failures = 0
    deadline = Date.now() + 120000
    paused.value = failed.value = false
  }
  function schedule() {
    if (!visible || !id)
      return
    const remaining = deadline - Date.now()
    if (remaining <= 0 || failures >= 3) {
      paused.value = true
      return
    }
    const wait = [2000, 4000, 8000][attempt++] ?? 15000
    timer = setTimeout(check, Math.min(remaining, wait))
  }
  async function check(manual = false) {
    if (!id || !visible || active)
      return
    clearTimeout(timer)
    if (manual && (paused.value || Date.now() >= deadline))
      renew()
    if (Date.now() >= deadline || paused.value) {
      paused.value = true
      return
    }
    const controller = new AbortController()
    active = controller
    checking.value = true
    try {
      const { data } = await read(id, controller.signal)
      if (active !== controller)
        return
      if (data.id !== id)
        throw new Error('Unexpected generation')
      failures = 0
      failed.value = false
      if (data.status !== 'RUNNING') {
        id = undefined
        finish(data)
      }
    }
    catch {
      if (active === controller) {
        failures++
        failed.value = true
      }
    }
    finally {
      if (active === controller) {
        checking.value = false
        active = undefined
        schedule()
      }
    }
  }
  function setRecord(next?: string) {
    cancel()
    id = next
    renew()
    schedule()
  }
  function setVisible(next: boolean) {
    if (next === visible)
      return
    visible = next
    if (!next)
      cancel()
    else if (id && !paused.value)
      void check()
  }
  return {
    checking,
    failed,
    paused,
    setRecord,
    setVisible,
    refresh: () => check(true),
  }
}
