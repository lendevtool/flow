import { t } from '@/i18n'

/** 仅在有内联冲突提示的编辑器里关闭全局 409 消息。 */
export function editOptions(expectedRevision: number) {
  // Axios 会省略 undefined 或 null 的查询参数，不能因此退回旧客户端的无版本写入。
  if (!Number.isSafeInteger(expectedRevision) || expectedRevision < 0) {
    const message = t('加载失败，请重试')
    window.$message.error(message)
    throw new Error(message)
  }
  return {
    params: { expectedRevision },
    silentCodes: [409],
  }
}
