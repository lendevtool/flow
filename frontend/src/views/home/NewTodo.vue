<template>
  <TodoForm v-if="ready" :public-dimensions="publicRequest.data.value" :personal-dimensions="personalRequest.data.value" @close="emit('close')" @saved="emit('saved')" />
  <n-modal v-else :show="true" preset="card" class="max-w-95vw w-520" :title="t('新建待办')" @update:show="emit('close')">
    <n-alert v-if="error" type="error">
      {{ error }}
      <n-button text @click="reload">
        {{ t('重试') }}
      </n-button>
    </n-alert>
    <n-skeleton v-else text :repeat="3" />
  </n-modal>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { t } from '@/i18n'
import TodoForm from '../workbench/TodoForm.vue'
import { useDimensionMetadata } from '../workbench/useWorkbench'

const emit = defineEmits<{ close: [], saved: [] }>()
const { publicRequest, personalRequest, reload } = useDimensionMetadata()
const started = ref(false)
onMounted(() => {
  started.value = true
})
const error = computed(() => publicRequest.error.value || personalRequest.error.value)
const ready = computed(() => started.value && !error.value && !personalRequest.loading.value && !publicRequest.loading.value)
</script>
