<template>
  <n-drawer :show="true" width="min(720px, 100vw)" :mask-closable="!saving" :close-on-esc="!saving" @update:show="close">
    <n-drawer-content :title="t(initial ? '编辑邮箱' : '新增邮箱')" :closable="!saving">
      <n-form :disabled="saving" label-placement="left" label-align="left" :label-width="110" @submit.prevent="requestSave">
        <div class="mail-form-grid">
          <n-form-item :label="t('编码')" required :validation-status="codeTouched && !isMailCode(form.code.trim()) ? 'error' : undefined" :feedback="t('编码须以字母或数字开头，限 64 位，可含点、下划线和连字符')">
            <n-input v-model:value="form.code" :maxlength="64" @blur="codeTouched = true" />
          </n-form-item>
          <n-form-item :label="t('名称')" required>
            <n-input v-model:value="form.name" :maxlength="100" />
          </n-form-item>
          <n-form-item :label="t('邮箱地址')" required>
            <n-input v-model:value="form.mailboxAddress" :maxlength="254" />
          </n-form-item>
          <n-form-item :label="t('接入方式')" required>
            <n-select v-model:value="form.provider" :options="providers" :disabled="!!initial || saving" />
          </n-form-item>
        </div>
        <div class="mb-12 flex items-center gap-12">
          <n-switch v-model:value="form.enable" :aria-label="t('启用')" />
          <span>{{ t(form.enable ? '启用' : '停用') }}</span>
        </div>

        <n-alert v-if="clearedTargets.length" type="warning" class="mb-8" aria-live="polite">
          {{ t('连接目标已更改，已清空本次输入的 {0} 凭据。', clearedTargets.join('、')) }}
        </n-alert>
        <n-alert v-if="keepCredentials" type="info" class="mb-8">
          {{ form.provider === 'GRAPH'
            ? t('更改租户 ID 或应用客户端 ID 时，请重新填写客户端密钥。保留原设置时，密钥可以留空。')
            : t('更改服务器、端口、安全连接或用户名时，请重新填写对应协议的密码。保留原设置时，密码可以留空。') }}
        </n-alert>
        <template v-if="form.provider === 'IMAP_SMTP'">
          <template v-for="protocol in protocols" :key="protocol">
            <n-divider title-placement="left">
              {{ protocol.toUpperCase() }}
            </n-divider>
            <div class="mail-form-grid">
              <n-form-item :label="t('服务器')" required>
                <n-input v-model:value="form[protocol].host" :maxlength="253" />
              </n-form-item>
              <n-form-item :label="t('端口')" required>
                <n-input-number v-model:value="form[protocol].port" class="w-full" :min="1" :max="65535" :precision="0" />
              </n-form-item>
              <n-form-item :label="t('安全连接')" required>
                <n-select v-model:value="form[protocol].tls" :options="tlsOptions" />
              </n-form-item>
              <n-form-item :label="t('用户名')" required>
                <n-input v-model:value="form[protocol].username" :maxlength="254" />
              </n-form-item>
              <n-form-item :label="t('密码')" :required="needsPassword(protocol)">
                <n-input v-model:value="form[protocol].password" type="password" :maxlength="2048" :input-props="{ autocomplete: 'new-password' }" />
              </n-form-item>
            </div>
          </template>
        </template>
        <template v-else>
          <n-divider title-placement="left">
            Microsoft Graph
          </n-divider>
          <div class="mail-form-grid">
            <n-form-item :label="t('租户 ID')" required>
              <n-input v-model:value="form.graph.tenantId" :maxlength="253" />
            </n-form-item>
            <n-form-item :label="t('应用客户端 ID')" required>
              <n-input v-model:value="form.graph.clientId" :maxlength="36" />
            </n-form-item>
            <n-form-item :label="t('Graph 邮箱标识')">
              <n-input v-model:value="form.graph.mailboxId" :maxlength="254" :placeholder="t('Entra 用户 ID 或 UPN，默认使用邮箱地址')" />
            </n-form-item>
            <n-form-item :label="t('客户端密钥')" :required="needsSecret">
              <n-input v-model:value="form.clientSecret" type="password" :maxlength="2048" :input-props="{ autocomplete: 'new-password' }" />
            </n-form-item>
          </div>
        </template>
      </n-form>

      <template #footer>
        <n-text v-if="missing.length" role="status" type="warning" class="mr-12">
          {{ t('请检查以下项目：{0}', missing.join('、')) }}
        </n-text>
        <n-space justify="end">
          <n-button :disabled="saving" @click="close">
            {{ t('取消') }}
          </n-button>
          <n-button type="primary" :loading="saving" :disabled="!complete" @click="requestSave">
            {{ t('保存') }}
          </n-button>
        </n-space>
      </template>
    </n-drawer-content>
  </n-drawer>
</template>

<script setup lang="ts">
import type { AccountWrite, MailAccount, MailEndpoint, Provider } from './api'
import { computed, reactive, ref, watch } from 'vue'
import { t } from '@/i18n'
import api from './api'
import { isMailCode, providerLabels } from './presentation'

const props = defineProps<{ initial: MailAccount | null }>()
const emit = defineEmits<{ close: [], saved: [] }>()
const providers = Object.entries(providerLabels).map(([value, label]) => ({ value, label }))
const protocols = ['imap', 'smtp'] as const
const tlsOptions = ['SSL', 'STARTTLS'].map(value => ({ value, label: value }))

function endpoint(initial: MailEndpoint | undefined, port: number) {
  return {
    host: '',
    port: port as number | null,
    username: '',
    tls: 'SSL' as const,
    ...initial,
    password: '',
  }
}

const initial = props.initial
const form = reactive({
  code: initial?.code ?? '',
  name: initial?.name ?? '',
  enable: initial?.enable ?? true,
  provider: initial?.provider ?? 'IMAP_SMTP' as Provider,
  mailboxAddress: initial?.mailboxAddress ?? '',
  imap: endpoint(initial?.config.imap, 993),
  smtp: endpoint(initial?.config.smtp, 465),
  graph: {
    tenantId: '',
    clientId: '',
    mailboxId: '',
    ...initial?.config.graph,
  },
  clientSecret: '',
})
const codeTouched = ref(false)
const saving = ref(false)
const keepCredentials = computed(() => initial?.credentialConfigured === true && form.provider === initial.provider)
function hostKey(host: string) {
  const value = host.trim()
  return value.includes('%')
    ? value
    : value.toLowerCase()
}

function endpointKey(endpoint: MailEndpoint) {
  return JSON.stringify([
    hostKey(endpoint.host),
    endpoint.port,
    endpoint.tls,
    endpoint.username.trim(),
  ])
}

function graphKey(tenantId: string, clientId: string) {
  return JSON.stringify([
    tenantId.trim().toLowerCase(),
    clientId.trim().toLowerCase(),
  ])
}

const graphTarget = computed(() => graphKey(form.graph.tenantId, form.graph.clientId))
const clearedTargets = ref<string[]>([])

function protectInput(label: string, target: () => string, secret: () => string, clear: () => void) {
  watch([
    () => form.provider,
    target,
  ], () => {
    if (!secret())
      return
    clear()
    if (!clearedTargets.value.includes(label))
      clearedTargets.value.push(label)
  }, { flush: 'sync' })
  watch(secret, (value) => {
    if (value)
      clearedTargets.value = clearedTargets.value.filter(item => item !== label)
  }, { flush: 'sync' })
}

for (const protocol of protocols) {
  protectInput(protocol.toUpperCase(), () => endpointKey(connection(form[protocol])), () => form[protocol].password, () => {
    form[protocol].password = ''
  })
}
protectInput('Graph', () => graphTarget.value, () => form.clientSecret, () => {
  form.clientSecret = ''
})

function needsPassword(protocol: typeof protocols[number]) {
  const saved = initial?.config[protocol]
  const current = connection(form[protocol])
  return !keepCredentials.value || !saved || endpointKey(saved) !== endpointKey(current)
}
const needsSecret = computed(() => {
  const saved = initial?.config.graph
  return !keepCredentials.value || !saved || graphTarget.value !== graphKey(saved.tenantId, saved.clientId)
})
const missing = computed(() => {
  const errors: string[] = []
  if (!isMailCode(form.code.trim()))
    errors.push(t('编码'))
  if (!form.name.trim())
    errors.push(t('名称'))
  if (!form.mailboxAddress.trim())
    errors.push(t('邮箱地址'))
  if (form.provider === 'GRAPH') {
    if (!form.graph.tenantId.trim())
      errors.push(t('租户 ID'))
    if (!form.graph.clientId.trim())
      errors.push(t('应用客户端 ID'))
    if (needsSecret.value && !form.clientSecret.trim())
      errors.push(t('客户端密钥'))
  }
  else {
    for (const protocol of protocols) {
      const prefix = protocol.toUpperCase()
      const { host, port, username, password } = form[protocol]
      if (!host.trim())
        errors.push(`${prefix} ${t('服务器')}`)
      if (!port || port < 1 || port > 65535)
        errors.push(`${prefix} ${t('端口')}`)
      if (!username.trim())
        errors.push(`${prefix} ${t('用户名')}`)
      if (needsPassword(protocol) && !password.trim())
        errors.push(`${prefix} ${t('密码')}`)
    }
  }
  return errors
})
const complete = computed(() => !missing.value.length)

function close() {
  if (!saving.value)
    emit('close')
}

function connection({ host, port, username, tls }: typeof form.imap): MailEndpoint {
  return {
    host: host.trim(),
    port: port ?? 0,
    username: username.trim(),
    tls,
  }
}

function requestSave() {
  if (saving.value || !complete.value)
    return
  if (initial?.enable && !form.enable) {
    window.$dialog.warning({
      title: t('停用邮箱'),
      content: t('停用邮箱「{0}」后，无法使用该邮箱收发邮件。', initial.name),
      positiveText: t('停用'),
      negativeText: t('取消'),
      onPositiveClick: save,
    })
    return
  }
  void save()
}

async function save() {
  if (saving.value || !complete.value)
    return
  saving.value = true
  const graph = form.provider === 'GRAPH'
  const data: AccountWrite = {
    code: form.code.trim().toUpperCase(),
    name: form.name.trim(),
    enable: form.enable,
    provider: form.provider,
    mailboxAddress: form.mailboxAddress.trim(),
    config: graph
      ? {
          graph: {
            tenantId: form.graph.tenantId.trim(),
            clientId: form.graph.clientId.trim(),
            mailboxId: form.graph.mailboxId?.trim() || undefined,
          },
        }
      : {
          imap: connection(form.imap),
          smtp: connection(form.smtp),
        },
    credentials: graph
      ? {
          clientSecret: form.clientSecret.trim()
            ? form.clientSecret
            : undefined,
        }
      : {
          imapPassword: form.imap.password.trim()
            ? form.imap.password
            : undefined,
          smtpPassword: form.smtp.password.trim()
            ? form.smtp.password
            : undefined,
        },
  }
  try {
    if (initial)
      await api.updateAccount(initial.id, data)
    else
      await api.createAccount(data)
    emit('saved')
  }
  catch {
    // 请求处理器显示服务端错误，保留本次输入以便修正。
  }
  finally {
    saving.value = false
  }
}
</script>

<style scoped>
.mail-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  column-gap: 16px;
}

@media (max-width: 600px) {
  .mail-form-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
