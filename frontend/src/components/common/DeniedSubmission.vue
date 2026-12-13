<template>
  <div ref="alert" class="mb-12" role="alert" tabindex="-1">
    <n-alert type="warning">
      <p>{{ message }}</p>
      <n-button class="mt-8" secondary size="small" :loading="checking" @click="recheck">
        {{ t('重新检查权限') }}
      </n-button>
    </n-alert>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import api from '@/api'
import { t } from '@/i18n'
import { useAuthStore, useUserStore } from '@/store'
import { hasSubmitPermission } from '@/utils/http/permission'

const props = defineProps<{ menu: string, action: string }>()
const emit = defineEmits<{ restored: [] }>()
const auth = useAuthStore()
const user = useUserStore()
const checking = ref(false)
const alert = ref<HTMLElement>()
const state = ref<'initial' | 'denied' | 'failed' | 'unavailable'>('initial')
const message = computed(() => {
  if (state.value === 'unavailable')
    return t('当前角色不可用，已保留本次输入。请联系管理员恢复角色后重新检查。')
  if (state.value === 'failed')
    return t('暂时无法检查权限，请稍后重试。')
  if (state.value === 'denied')
    return t('当前角色仍无提交权限，已保留本次输入。')
  return t('当前角色无法提交，已保留本次输入。请联系管理员授权后重新检查。')
})

const token = auth.accessToken
const role = user.currentRole.code
let disposed = false
onMounted(() => alert.value?.focus())
onBeforeUnmount(() => {
  disposed = true
})

function current() {
  return !disposed && token && token === auth.accessToken && role === user.currentRole.code
}

// 只检查本次操作，不重建路由、不卸载编辑器，也不自动重放写请求。
async function recheck() {
  if (checking.value || !current())
    return
  checking.value = true
  try {
    const { data } = await api.getRolePermissions(false)
    if (!current())
      return
    if (!Array.isArray(data)) {
      state.value = 'failed'
    }
    else if (hasSubmitPermission(data, props.menu, props.action)) {
      emit('restored')
      window.$message.success(t('权限已恢复，请核对后再提交。'))
    }
    else {
      state.value = 'denied'
    }
  }
  catch (error) {
    state.value = error && typeof error === 'object' && 'code' in error && error.code === 11005
      ? 'unavailable'
      : 'failed'
  }
  finally {
    checking.value = false
  }
}
</script>
