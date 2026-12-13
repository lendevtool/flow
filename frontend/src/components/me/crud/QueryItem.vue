<template>
  <div class="flex items-center">
    <label v-if="label || label === 0" :id="labelId" :for="controlId || generated" class="flex-shrink-0 pr-6" :style="{ minWidth: `${labelWidth}px` }">
      {{ label }}
    </label>
    <div ref="control" :style="{ width: `${contentWidth}px` }" class="min-w-0">
      <slot :id="controlId || generated" />
    </div>
  </div>
</template>

<script setup>
import { onUpdated, useId } from 'vue'

const props = defineProps({
  controlId: String,
  label: {
    type: String,
    default: '',
  },
  labelWidth: {
    type: Number,
    default: 80,
  },
  contentWidth: {
    type: Number,
    default: 220,
  },
})
const generated = useId()
const labelId = `${generated}-label`
const control = ref(null)
// 兼容尚未传入 ID 的查询项。仅为缺少可访问名称的控件补上标签。
function associate() {
  if (!props.label || !control.value)
    return
  const input = control.value.querySelector('input:not([type="hidden"]),textarea,select')
  if (input && !input.id)
    input.id = props.controlId || generated
  for (const element of control.value.querySelectorAll('input, textarea, [role="combobox"]')) {
    if (!element.hasAttribute('aria-label') && !element.hasAttribute('aria-labelledby'))
      element.setAttribute('aria-labelledby', labelId)
  }
}
onMounted(associate)
onUpdated(associate)
</script>
