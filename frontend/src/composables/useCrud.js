import { cloneDeep } from 'lodash-es'
import { t } from '@/i18n'
import { useForm, useModal } from '.'
import { confirmAction } from './useConfirmAction'

const ACTIONS = {
  view: '查看{0}',
  edit: '编辑{0}',
  add: '新增{0}',
}

export function useCrud({ name, initForm = {}, doCreate, doDelete, doUpdate, refresh }) {
  const modalAction = ref('')
  const [modalRef, okLoading] = useModal()
  const [modalFormRef, modalForm, validation] = useForm(initForm)

  /** 新增 */
  function handleAdd(row = {}, title) {
    handleOpen({
      action: 'add',
      title,
      row: Object.assign({}, cloneDeep(initForm), cloneDeep(row)),
    })
  }

  /** 修改 */
  function handleEdit(row, title) {
    handleOpen({ action: 'edit', title, row })
  }

  /** 查看 */
  function handleView(row, title) {
    handleOpen({ action: 'view', title, row })
  }

  /** 打开modal */
  function handleOpen(options = {}) {
    const { action, row, title, onOk } = options
    modalAction.value = action
    modalForm.value = cloneDeep(row || {})
    modalRef.value?.open({
      ...options,
      model: action === 'view'
        ? undefined
        : () => modalForm.value,
      async onOk() {
        if (typeof onOk === 'function') {
          return await onOk()
        }
        else {
          return await handleSave()
        }
      },
      title: title ?? (ACTIONS[action]
        ? t(ACTIONS[action], t(name))
        : t(name)),
    })
  }

  /** 保存 */
  async function handleSave(action) {
    if (!action && !['edit', 'add'].includes(modalAction.value)) {
      return false
    }
    await validation()
    const actions = {
      add: {
        api: () => doCreate(modalForm.value),
        cb: () => $message.success(t('新增成功')),
      },
      edit: {
        api: () => doUpdate(modalForm.value),
        cb: () => $message.success(t('保存成功')),
      },
    }

    action = action || actions[modalAction.value]

    try {
      okLoading.value = true
      const data = await action.api()
      action.cb()
      okLoading.value = false
      if (data)
        refresh(data, true)
    }
    catch {
      okLoading.value = false
      return false
    }
  }

  /** 删除 */
  function handleDelete(id, target, impact) {
    if (!id && id !== 0)
      return
    confirmAction({
      action: t('删除{0}', t(name)),
      target,
      impact,
      write: () => doDelete(id),
      refresh: () => refresh(undefined, true),
    })
  }

  return {
    modalRef,
    modalFormRef,
    modalAction,
    modalForm,
    okLoading,
    validation,
    handleAdd,
    handleDelete,
    handleEdit,
    handleView,
    handleOpen,
    handleSave,
  }
}
