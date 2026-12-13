import type { DelegationDetail } from '@/views/workbench/workflow/api'

const labels = new Map([
  ['FORWARDED', '已成功补发'],
  ['ALREADY_FORWARDED', '此前已补发'],
  ['CLOSED', '待办已关闭'],
  ['DENIED', '转办人不满足处理条件'],
])

/** 按用户选择关联结果。缺项和互相矛盾的结果需要核对，不能计为成功。 */
export function forwardResults(selected: DelegationDetail['pending'], outcomes: { todoId: number, status: string }[]) {
  const status = new Map<number, string>()
  for (const item of outcomes) {
    const previous = status.get(item.todoId)
    status.set(item.todoId, previous !== undefined && previous !== item.status
      ? ''
      : item.status)
  }
  return selected.map((todo) => {
    const code = status.get(todo.todoId) ?? ''
    return { ...todo, label: labels.get(code) ?? '结果待核实，请刷新后核对', success: code === 'FORWARDED' }
  })
}
