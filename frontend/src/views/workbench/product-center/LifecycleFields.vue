<template>
  <div class="lifecycle-fields">
    <div v-for="field in fields" :key="field.code" class="lifecycle-field" :class="{ 'field-full': field.type === 'ATTACHMENT' }">
      <label :for="`${formId}-${field.code}`">{{ field.label }}<span v-if="field.required && editable(field)" class="required"> *</span></label>
      <div v-if="field.type === 'ATTACHMENT'" class="min-w-0">
        <div v-for="item in files(field.code)" :key="item.versionId" class="flex flex-wrap items-center gap-8">
          <n-button text type="primary" :disabled="disabled" @click="emit('download', item)">
            {{ item.name || item.documentId }}
          </n-button>
          <n-button v-if="editable(field)" text type="error" :disabled="disabled" @click="emit('change', field.code, files(field.code).filter(file => file.versionId !== item.versionId))">
            {{ t('移除') }}
          </n-button>
        </div>
        <input
          v-if="editable(field)"
          :id="`${formId}-${field.code}`"
          type="file"
          :disabled="disabled"
          class="max-w-full"
          @change="choose(field.code, $event)"
        >
        <span v-else-if="!files(field.code).length">—</span>
      </div>
      <span v-else-if="!editable(field)" class="read-field">{{ display(field) }}</span>
      <n-select
        v-else-if="field.type === 'BOOLEAN'"
        :aria-label="field.label"
        size="small"
        :value="typeof values[field.code] === 'boolean' ? String(values[field.code]) : null"
        :options="booleanOptions"
        :disabled="disabled"
        clearable
        @update:value="emit('change', field.code, $event == null ? null : $event === 'true')"
      />
      <n-select
        v-else-if="field.type === 'ENUM_MULTI'"
        :aria-label="field.label"
        size="small"
        :value="list(field.code)"
        :options="options(field)"
        :disabled="disabled"
        multiple
        clearable
        @update:value="emit('change', field.code, $event)"
      />
      <n-select
        v-else-if="field.type === 'ENUM'"
        :aria-label="field.label"
        size="small"
        :value="text(field.code)"
        :options="options(field)"
        :disabled="disabled"
        clearable
        @update:value="emit('change', field.code, $event)"
      />
      <input
        v-else-if="field.type === 'DATE' || field.type === 'DATETIME'"
        :id="`${formId}-${field.code}`"
        :type="field.type === 'DATE' ? 'date' : 'datetime-local'"
        :value="text(field.code) ?? ''"
        :disabled="disabled"
        class="date-input"
        @change="emit('change', field.code, ($event.target as HTMLInputElement).value || null)"
      >
      <n-input
        v-else
        size="small"
        :input-props="{ id: `${formId}-${field.code}`, inputmode: field.type === 'DECIMAL' ? 'decimal' : field.type === 'INTEGER' ? 'numeric' : undefined }"
        :value="text(field.code)"
        :disabled="disabled"
        placeholder=""
        @update:value="emit('change', field.code, $event === '' ? null : $event)"
        @blur="emit('finish', field.code)"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import type { FileRef, LifecycleField, Value, Values } from './lifecycle-model'
import { useId } from 'vue'
import { t } from '@/i18n'

const props = defineProps<{ fields: LifecycleField[], values: Values, readonly?: boolean, disabled?: boolean }>()
const emit = defineEmits<{ finish: [code: string], change: [code: string, value: Value], upload: [code: string, file: File], download: [file: FileRef] }>()
const formId = useId()
const booleanOptions = [
  {
    label: t('是'),
    value: 'true',
  },
  {
    label: t('否'),
    value: 'false',
  },
]
const editable = (field: LifecycleField) => !props.readonly && field.editable
const options = (field: LifecycleField) => (field.options ?? []).map(option => ({ value: option.code, label: option.name }))
function files(code: string) {
  const value = props.values[code]
  return Array.isArray(value)
    ? value.filter((entry): entry is FileRef => typeof entry === 'object')
    : []
}
function list(code: string) {
  const value = props.values[code]
  return Array.isArray(value)
    ? value.filter((entry): entry is string => typeof entry === 'string')
    : []
}
function text(code: string) {
  const value = props.values[code]
  return typeof value === 'string' || typeof value === 'number'
    ? String(value)
    : null
}
function display(field: LifecycleField) {
  const value = props.values[field.code]
  if (typeof value === 'boolean')
    return t(value ? '是' : '否')
  const displayOption = (code: string) => field.options?.find(option => option.code === code)?.name ?? code
  return Array.isArray(value)
    ? list(field.code).map(displayOption).join('、') || '—'
    : value == null || value === ''
      ? '—'
      : displayOption(String(value))
}
function choose(code: string, event: Event) {
  const input = event.target as HTMLInputElement
  const [file] = input.files ?? []
  if (file)
    emit('upload', code, file)
  input.value = ''
}
</script>

<style scoped>
.lifecycle-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 16px;
}
.lifecycle-field {
  display: grid;
  grid-template-columns: minmax(70px, 27%) minmax(0, 1fr);
  align-items: center;
  gap: 8px;
  min-height: 28px;
}
.field-full {
  grid-column: 1 / -1;
}
.read-field {
  overflow-wrap: anywhere;
}
.required {
  color: var(--n-error-color, #be3b3f);
}
.date-input {
  width: 100%;
  min-width: 0;
  color: inherit;
  background: transparent;
  border: 1px solid #8886;
  border-radius: 4px;
  padding: 4px 6px;
}
@media (max-width: 980px) {
  .lifecycle-fields {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
