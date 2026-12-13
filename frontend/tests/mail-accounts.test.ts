// @vitest-environment jsdom
import type { MailAccount } from '@/views/pms/mail/api'
import { afterEach, expect, it, vi } from 'vitest'
import { createApp } from 'vue'
import AccountEditor from '@/views/pms/mail/AccountEditor.vue'
import api from '@/views/pms/mail/api'

const account: MailAccount = {
  id: 12,
  name: '邮箱验收',
  code: 'UAT',
  enable: false,
  provider: 'IMAP_SMTP',
  mailboxAddress: 'test@example.invalid',
  credentialConfigured: true,
  config: {
    imap: {
      host: 'imap.example.invalid',
      username: 'reader',
      tls: 'SSL',
      port: 993,
    },
    smtp: {
      host: 'smtp.example.invalid',
      username: 'writer',
      tls: 'STARTTLS',
      port: 587,
    },
  },
}
const cleanup: (() => void)[] = []
function mount(initial: MailAccount | null) {
  const app = createApp({
    ...AccountEditor,
    render: () => null,
  }, { initial })
  app.mount(document.createElement('div'))
  cleanup.push(() => app.unmount())
  return app._instance!.setupState
}
afterEach(() => {
  cleanup.splice(0).forEach(dispose => dispose())
  vi.restoreAllMocks()
})

it('更改 SMTP 服务器不沿用原目标的输入，也不影响 IMAP，失败后保留修正值', async () => {
  const state = mount(account)
  const save = vi.spyOn(api, 'updateAccount').mockRejectedValueOnce(new Error('offline'))
  state.form.smtp.password = 'test-before'
  state.form.imap.password = 'test-independent'
  state.form.smtp.host = 'SMTP.example.invalid'
  expect(state.form.smtp.password).toBe('test-before')
  state.form.smtp.host = 'new.example.invalid'
  expect(state.form.smtp.password).toBe('')
  expect(state.form.imap.password).toBe('test-independent')
  expect(state.complete).toBe(false)
  await state.save()
  expect(save).not.toHaveBeenCalled()
  state.form.smtp.password = 'test-after'
  await state.save()
  expect(save).toHaveBeenCalledOnce()
  expect(state.form.smtp.password).toBe('test-after')
  expect(state.complete).toBe(true)
})

it('只修改显示名时凭据留空，区域标识和用户名按大小写精确匹配', async () => {
  const state = mount(account)
  const save = vi.spyOn(api, 'updateAccount').mockResolvedValue({})
  state.form.name = '验收邮箱'
  await state.save()
  expect(save).toHaveBeenCalledOnce()
  expect(JSON.stringify(save.mock.calls[0][1].credentials)).toBe('{}')
  state.form.imap.username = 'Reader'
  expect(state.needsPassword('imap')).toBe(true)
  state.form.imap.host = 'fe80::1%en0'
  state.form.imap.password = 'test'
  state.form.imap.host = 'fe80::1%EN0'
  expect(state.form.imap.password).toBe('')
})

it('graph 租户和应用标识忽略大小写，切换认证目标或服务商清除输入', () => {
  const state = mount({
    ...account,
    provider: 'GRAPH',
    config: {
      graph: { tenantId: 'example.invalid', clientId: 'abc' },
    },
  })
  state.form.clientSecret = 'test-only'
  state.form.graph.clientId = 'ABC'
  expect(state.needsSecret).toBe(false)
  expect(state.form.clientSecret).toBe('test-only')
  state.form.graph.tenantId = 'tenant.invalid'
  expect(state.form.clientSecret).toBe('')
  expect(state.needsSecret).toBe(true)
  const fresh = mount(null)
  fresh.form.imap.password = 'test'
  fresh.form.provider = 'GRAPH'
  expect(fresh.form.imap.password).toBe('')
})
