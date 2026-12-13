import { t } from '@/i18n'

export function uncertainWrite(error: unknown) {
  return ['ERR_NETWORK', 'ECONNABORTED', 'ETIMEDOUT'].includes((error as { code?: string })?.code ?? '')
}

let nextId = 0
export function focusCancel() {
  const id = `cancel-action-${++nextId}`
  return {
    negativeButtonProps: { class: id, focusable: true },
    onAfterEnter: () => document.querySelector<HTMLElement>(`.${id}`)?.focus(),
  }
}

interface Action<T> {
  action: string
  target: string
  impact?: string
  write: () => Promise<T>
  refresh: () => unknown
}

export function confirmAction<T>({ action, target, impact, write, refresh }: Action<T>) {
  let finished = false
  const dialog = window.$dialog.warning({
    ...focusCancel(),
    title: action,
    content: [
      t('确认{0}「{1}」？', action, target),
      impact,
    ].filter(Boolean).join(' '),
    positiveText: action,
    negativeText: t('取消'),
    onNegativeClick: () => !dialog.loading,
    onClose: () => !dialog.loading,
    async onPositiveClick(): Promise<boolean> {
      if (dialog.loading || finished)
        return false
      dialog.loading = true
      dialog.maskClosable = dialog.closeOnEsc = dialog.closable = false
      try {
        await write()
        window.$message.success(t('已{0}「{1}」', action, target))
      }
      catch (error) {
        if (!uncertainWrite(error)) {
          dialog.loading = false
          dialog.maskClosable = dialog.closeOnEsc = dialog.closable = true
          return false
        }
        window.$message.warning(t('操作结果待核实，请刷新后核对，避免重复操作。'))
      }
      finished = true
      try {
        await refresh()
      }
      catch {
        window.$message.warning(t('列表刷新失败，请重新加载列表。'))
      }
      return true
    },
  })
}
