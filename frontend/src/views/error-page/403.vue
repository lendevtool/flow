<template>
  <CommonPage :show-header="false">
    <div class="wh-full flex">
      <n-result
        class="m-auto"
        status="403"
        :title="t('403 禁止访问')"
        :description="t('当前角色 {0} 无权访问此页面，请联系管理员申请权限。', navigationLabel(role.code, role.name, role.nameEn))"
        size="large"
      >
        <template #footer>
          <n-button v-if="target" class="mr-12" :loading="checking" @click="recheck">
            {{ t('重新检查权限') }}
          </n-button>
          <n-button v-if="back" type="primary" ghost @click="router.replace(back)">
            {{ t('返回上一页') }}
          </n-button>
          <n-button type="primary" class="ml-20" @click="router.replace('/')">
            {{ t('返回首页') }}
          </n-button>
        </template>
      </n-result>
    </div>
  </CommonPage>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { t } from '@/i18n'
import { navigationLabel } from '@/i18n/navigation'
import { usePermissionStore, useUserStore } from '@/store'
import { recoveryTarget } from './recovery'

const router = useRouter()
const route = useRoute()
const role = useUserStore().currentRole
const permissions = usePermissionStore()
const checking = ref(false)
const back = recoveryTarget(router, history.state?.back)
const target = computed(() => recoveryTarget(router, route.query.path, true))
if (target.value && history.state?.from !== 'permission-guard' && recoveryTarget(router, target.value))
  void router.replace(target.value)

async function recheck() {
  if (!target.value || checking.value)
    return
  checking.value = true
  try {
    // 让守卫重新获取用户和授权树，再匹配保留查询与锚点的目标地址。
    permissions.startup = 'idle'
    await router.replace(target.value)
    if (router.currentRoute.value.name === '403' && ['ready', 'empty'].includes(permissions.startup))
      window.$message.warning(t('当前角色仍无访问权限，请联系管理员。'))
  }
  finally {
    checking.value = false
  }
}
</script>
