<template>
  <n-popover trigger="click" placement="bottom-end" :show="open" @update:show="toggle">
    <template #trigger>
      <n-button :id="triggerId" size="small" aria-haspopup="dialog" :aria-expanded="open">
        <i aria-hidden="true" class="i-fe:columns mr-4" />{{ t('列设置') }}
      </n-button>
    </template>
    <section ref="panel" tabindex="-1" role="dialog" style="max-width:calc(100vw - 50px)" :aria-label="t('列设置')" @keydown.esc.stop.prevent="dismiss" @keydown.tab="cycle">
      <div class="flex flex-col gap-6 overflow-y-auto py-8" style="max-height:clamp(76px, 50dvh - 94px, 360px)">
        <n-checkbox v-for="item in choices" :key="item.key" :checked="!settings.hidden.value.has(item.key)" :disabled="item.locked" @update:checked="flip(item.key)">
          {{ item.title }}
        </n-checkbox>
      </div>
      <n-space class="mt-8">
        <n-button size="small" @click="settings.previewKeys([])">
          {{ t('恢复默认') }}
        </n-button>
        <n-button size="small" @click="dismiss">
          {{ t('取消') }}
        </n-button>
        <n-button size="small" type="primary" @click="apply">
          {{ t('应用') }}
        </n-button>
      </n-space>
    </section>
  </n-popover>
</template>

<script setup lang="ts">
import type { ColumnChoice, useColumns } from './columns'
import { nextTick, onBeforeUnmount, onDeactivated, ref, useId } from 'vue'
import { t } from '@/i18n'

const props = defineProps<{ choices: ColumnChoice[], settings: ReturnType<typeof useColumns> }>()
const triggerId = useId()
const panel = ref<HTMLElement>()
const open = ref(false)
function controls() {
  return panel.value?.querySelectorAll<HTMLElement>('[role="checkbox"][tabindex="0"],button:not(:disabled)')
}
function cycle(event: KeyboardEvent) {
  const items = controls()
  if (!items?.length)
    return
  const first = items[0]
  const last = items[items.length - 1]
  if (event.target === (event.shiftKey ? first : last) || (event.shiftKey && event.target === panel.value)) {
    event.preventDefault()
    const target = event.shiftKey ? last : first
    target.focus()
  }
}
function toggle(value: boolean) {
  open.value = value
  props.settings.previewKeys(value
    ? [...props.settings.saved.value]
    : undefined)
  // 打开按钮的 Enter 松开时，不能让复选框收到同一次按键。
  if (value)
    void nextTick(() => panel.value?.focus({ preventScroll: true }))
}
function dismiss() {
  toggle(false)
  document.getElementById(triggerId)?.focus()
}
function flip(key: string) {
  const preview = props.settings.preview.value ?? []
  props.settings.previewKeys(preview.includes(key)
    ? preview.filter(item => item !== key)
    : [...preview, key])
}
function apply() {
  props.settings.apply(props.settings.preview.value ?? [])
  dismiss()
}
onDeactivated(() => toggle(false))
onBeforeUnmount(() => toggle(false))
</script>
