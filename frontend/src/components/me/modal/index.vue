<template>
  <n-modal
    :key="generation"
    :show="show"
    :close-on-esc="!busy"
    :mask-closable="!busy"
    class="modal-box"
    :style="{ width: modalOptions.width, ...modalOptions.modalStyle }"
    :preset="undefined"
    size="huge"
    :bordered="false"
    :on-after-leave="modalOptions.afterLeave"
    @update:show="!$event && requestClose()"
  >
    <n-card :style="modalOptions.contentStyle" :role="role || 'dialog'" :aria-label="modalOptions.title" :closable="modalOptions.closable && !busy" @close="requestClose()" @submit.prevent="handleOk()" @keydown.enter="enter">
      <template #header>
        <header ref="header" class="modal-header">
          {{ modalOptions.title }}
        </header>
      </template>
      <div :inert="submitting || okLoading">
        <slot />
      </div>

      <!-- 底部按钮 -->
      <template #footer>
        <slot name="footer">
          <footer v-if="modalOptions.showFooter" class="flex justify-end">
            <n-button v-if="modalOptions.showCancel" :disabled="busy" @click="requestClose()">
              {{ modalOptions.cancelText ?? t('取消') }}
            </n-button>
            <n-button
              v-if="modalOptions.showOk"
              type="primary"
              :loading="submitting || okLoading"
              :disabled="closing"
              :title="saveShortcut ? shortcutLabel('S') : undefined"
              :aria-keyshortcuts="saveShortcut ? 'Control+s Meta+s' : undefined"
              class="ml-20"
              @click="handleOk()"
            >
              {{ modalOptions.okText ?? t('确定') }}
            </n-button>
          </footer>
        </slot>
      </template>
    </n-card>
  </n-modal>
</template>

<script setup>
import { cloneDeep, isEqual } from 'lodash-es'
import { onBeforeUnmount, onDeactivated } from 'vue'
import { shortcutLabel, useSaveShortcut } from '@/composables/shortcuts'
import { confirmDiscard, useDirtyGuard } from '@/composables/useDirtyGuard'
import { focusFirstError } from '@/composables/useForm'
import { useSubmit } from '@/composables/useSubmit'
import { t } from '@/i18n'
import { initDrag } from './utils'

const props = defineProps({
  saveShortcut: Boolean,
  role: {
    type: String,
    default: undefined,
  },
  width: {
    type: String,
    default: '800px',
  },
  title: {
    type: String,
    default: '',
  },
  closable: {
    type: Boolean,
    default: true,
  },
  cancelText: {
    type: String,
    default: undefined,
  },
  okText: {
    type: String,
    default: undefined,
  },
  showFooter: {
    type: Boolean,
    default: true,
  },
  showCancel: {
    type: Boolean,
    default: true,
  },
  showOk: {
    type: Boolean,
    default: true,
  },
  modalStyle: {
    type: Object,
    default: () => {},
  },
  contentStyle: {
    type: Object,
    default: () => {},
  },
  onOk: {
    type: Function,
    default: () => {},
  },
  onCancel: {
    type: Function,
    default: () => {},
  },
})
const show = ref(false)
const modalOptions = ref({})
const header = ref(null)
const closing = ref(false)
const { submit, submitting } = useSubmit()
const okLoading = computed({
  get: () => !!modalOptions.value.okLoading,
  set: (value) => {
    modalOptions.value.okLoading = value
  },
})
const busy = computed(() => submitting.value || okLoading.value || closing.value)
let generation = 0
let baseline
const dirty = computed(() => show.value && !!modalOptions.value.model
  && !isEqual(modalOptions.value.model(), baseline))
useDirtyGuard(() => dirty.value, () => show.value && busy.value)

async function open(options = {}) {
  if (show.value && busy.value)
    return
  const current = ++generation
  const trigger = document.activeElement
  baseline = cloneDeep(options.model?.())
  modalOptions.value = {
    ...props,
    ...options,
    afterLeave() {
      if (current !== generation || show.value)
        return
      baseline = undefined
      modalOptions.value = {}
      if (trigger instanceof HTMLElement && trigger.isConnected)
        trigger.focus({ preventScroll: true })
    },
  }
  show.value = true
  await nextTick()
  if (current === generation && show.value)
    initDrag(header.value, header.value?.closest('.modal-box'))
}

async function handleOk(data) {
  if (!show.value || busy.value)
    return
  const current = generation
  const outcome = await submit(async () => {
    try {
      const result = await modalOptions.value.onOk?.(data)
      if (current === generation && result !== false)
        show.value = false
      return result
    }
    catch {
      // 表单规则与接口负责错误文案，保留当前输入。
      return false
    }
    finally {
      if (current === generation)
        okLoading.value = false
    }
  })
  if (outcome === false && current === generation) {
    await nextTick()
    focusFirstError(header.value?.closest('.modal-box'))
  }
  return outcome
}

async function requestClose(data) {
  if (!show.value || busy.value)
    return false
  const current = generation
  closing.value = true
  try {
    if (dirty.value && !(await confirmDiscard(t('关闭将丢失本次未保存的修改。'))))
      return false
    if (await modalOptions.value.onCancel?.(data) === false || current !== generation)
      return false
    show.value = false
    return true
  }
  catch {
    return false
  }
  finally {
    closing.value = false
  }
}

useSaveShortcut(header, () => props.saveShortcut && show.value && !busy.value && modalOptions.value.showFooter && modalOptions.value.showOk, handleOk)
function enter(event) {
  if (event.isComposing || event.defaultPrevented || !(event.target instanceof HTMLInputElement)
    || event.target.closest('[role="combobox"], .n-base-selection, .n-date-picker')
    || !modalOptions.value.showFooter || !modalOptions.value.showOk) {
    return
  }
  event.preventDefault()
  void handleOk()
}
onDeactivated(() => {
  show.value = false
})
onBeforeUnmount(() => {
  generation++
})

defineExpose({
  open,
  close: requestClose,
  requestClose,
  handleOk,
  handleCancel: requestClose,
  okLoading,
  options: modalOptions,
})
</script>

<style scoped>
.modal-box {
  max-width: calc(100vw - 24px);
  max-height: calc(100dvh - 24px);
}
.modal-box :deep(.n-card__content) {
  overflow-y: auto;
  min-height: 0;
}
</style>
