<template>
  <CommonPage :show-header="false">
    <div class="wh-full flex">
      <n-result
        m-auto
        status="404"
        :title="t('404 您访问的页面不存在')"
        :description="t('地址可能已失效，或页面已移动。')"
        size="large"
      >
        <template #footer>
          <n-button v-if="back" class="mr-12" @click="router.replace(back)">
            {{ t('返回上一页') }}
          </n-button>
          <n-button type="primary" ghost @click="router.replace('/')">
            {{ t('返回首页') }}
          </n-button>
        </template>
      </n-result>
    </div>
  </CommonPage>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'
import { t } from '@/i18n'
import { recoveryTarget } from './recovery'

const router = useRouter()
const back = recoveryTarget(router, history.state?.back)
</script>
