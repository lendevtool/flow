<template>
  <n-button
    text type="primary" :loading="busy"
    :aria-label="t(failed ? '重试下载「{0}」版本 ID {1}' : '下载「{0}」版本 ID {1}', name, file.versionId)"
    @click="download"
  >
    {{ t(failed ? '重试' : '下载') }}
  </n-button>
  <n-text v-if="failed" type="error" role="alert">
    {{ t('附件下载失败，请核对权限或稍后重试。') }}
  </n-text>
</template>

<script setup lang="ts">
import type { AttachmentRef } from './api'
import { ref } from 'vue'
import { t } from '@/i18n'
import { downloadBlob } from '@/utils/downloadBlob'
import api from './api'

const props = defineProps<{ instanceId: number, file: AttachmentRef, name: string }>()
const busy = ref(false)
const failed = ref(false)

async function download() {
  if (busy.value)
    return
  busy.value = true
  failed.value = false
  // 历史版本可能已从当前表单移除，按点击时的快照取文件和名称。
  const { instanceId, file, name } = props
  try {
    const { data } = await api.download(instanceId, file)
    downloadBlob(data, name)
  }
  catch {
    failed.value = true
  }
  finally {
    busy.value = false
  }
}
</script>
