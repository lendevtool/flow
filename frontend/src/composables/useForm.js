import { cloneDeep } from 'lodash-es'
import { t } from '@/i18n'

export function focusFirstError(container) {
  const input = container?.querySelector('.n-form-item-blank--error input:not([disabled]), .n-form-item-blank--error textarea, .n-form-item-blank--error [tabindex="0"], [aria-invalid="true"]')
  input?.setAttribute('aria-invalid', 'true')
  input?.addEventListener('input', () => input.removeAttribute('aria-invalid'), { once: true })
  input?.scrollIntoView?.({ block: 'nearest' })
  input?.focus()
}

export function useForm(initFormData = {}) {
  const formRef = ref(null)
  const formModel = ref(cloneDeep(initFormData))
  const rules = {
    required: {
      required: true,
      message: t('此为必填项'),
      trigger: ['blur', 'change'],
    },
  }
  async function validation() {
    try {
      return await formRef.value?.validate()
    }
    catch (error) {
      await nextTick()
      focusFirstError(formRef.value?.$el)
      throw error
    }
  }
  return [formRef, formModel, validation, rules]
}
