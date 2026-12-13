import type { Delegation } from '@/views/workbench/workflow/api'

// 表单和接口均使用北京时间，精度分别为分钟和秒。结束时刻不属于本次委托。
function instant(value: string) {
  return Date.parse(`${value}+08:00`)
}

export function delegationIssue(start: string, end: string, rows: Delegation[], now: number) {
  if (!start || !end)
    return
  const from = instant(start)
  const to = instant(end)
  if (!(from < to))
    return { kind: 'order' } as const
  if (to <= now)
    return { kind: 'expired' } as const
  const overlap = rows.find(row => row.status !== 'CANCELLED' && instant(row.startsAt) < to && instant(row.endsAt) > from)
  if (overlap)
    return { kind: 'overlap', overlap } as const
}
