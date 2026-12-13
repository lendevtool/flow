// @vitest-environment jsdom
import axios from 'axios'
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, h, nextTick } from 'vue'
import api from '@/api'
import DeniedSubmission from '@/components/common/DeniedSubmission.vue'
import { setupStore, useAuthStore, useUserStore } from '@/store'
import { setupInterceptors } from '@/utils/http/interceptors'
import { hasSubmitPermission, permissionDenied } from '@/utils/http/permission'

vi.mock('@/api', () => ({
  default: {
    getRolePermissions: vi.fn(),
  },
}))

const action = 'DocumentCenterUpload'
const menu = 'DocumentCenterView'
const upload = { type: 'BUTTON', code: action, enable: true }
const documents = {
  type: 'MENU',
  code: menu,
  enable: true,
  children: [upload],
}
const business = {
  type: 'MENU',
  code: 'BusinessInfo',
  enable: true,
  children: [documents],
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.resetAllMocks()
  localStorage.clear()
})

it.each([401, 11007, 11008])('会话失效 %i 后取消重登，不再发送旧页写入，新会话正常提交', async (code) => {
  setupStore(createApp({}))
  const auth = useAuthStore()
  auth.setToken({ accessToken: 'first' })
  const confirm = vi.fn()
  vi.stubGlobal('$dialog', { confirm })
  const adapter = vi.fn(async config => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: { 'content-type': 'application/json' },
    data: {
      code: config.headers.Authorization === 'Bearer first'
        ? code
        : 0,
    },
  }))
  const client = axios.create({ adapter })
  setupInterceptors(client)
  const submit = () => client.post('/workflow/instances/3/actions/submit', { todoId: 8 })
  await expect(submit()).rejects.toMatchObject({ code })
  expect(confirm).toHaveBeenCalledOnce()
  confirm.mock.calls[0][0].cancel?.()
  await expect(submit()).rejects.toMatchObject({ code: 'ERR_CANCELED' })
  expect(adapter).toHaveBeenCalledOnce()
  expect(auth.sessionExpired).toBe(true)
  await expect(client.get('/auth/login/options', { needToken: false })).resolves.toMatchObject({ code: 0 })
  auth.setToken({ accessToken: 'second' })
  expect(auth.sessionExpired).toBe(false)
  await expect(submit()).resolves.toMatchObject({ code: 0 })
  expect(adapter).toHaveBeenCalledTimes(3)
})

it('旧账号迟到的 401 响应不会锁定新会话', async () => {
  setupStore(createApp({}))
  const auth = useAuthStore()
  auth.setToken({ accessToken: 'first' })
  const confirm = vi.fn()
  vi.stubGlobal('$dialog', { confirm })
  const client = axios.create({
    adapter: async (config) => {
      auth.setToken({ accessToken: 'second' })
      throw new axios.AxiosError('expired', 'ERR_BAD_REQUEST', config, undefined, {
        config,
        status: 401,
        statusText: 'Unauthorized',
        headers: { 'content-type': 'application/json' },
        data: { code: 401 },
      })
    },
  })
  setupInterceptors(client)
  await expect(client.post('/workflow/instances/3/actions/submit')).rejects.toMatchObject({ code: 401 })
  expect(confirm).not.toHaveBeenCalled()
  expect(auth.sessionExpired).toBe(false)
})

it('只处理明确的权限错误，不拦截版本冲突、身份失效和网络异常', () => {
  expect(permissionDenied({ code: 11003 })).toBe(true)
  expect(permissionDenied({ code: 403 })).toBe(true)
  for (const code of [
    401,
    409,
    11007,
    'ERR_NETWORK',
    undefined,
  ])
    expect(permissionDenied({ code })).toBe(false)
})

it('恢复提交必须同时具备启用的祖先、对应菜单和直属按钮', () => {
  expect(hasSubmitPermission([business], menu, action)).toBe(true)
  expect(hasSubmitPermission([
    { ...business, enable: false },
  ], menu, action)).toBe(false)
  expect(hasSubmitPermission([
    { ...documents, enable: false },
  ], menu, action)).toBe(false)
  expect(hasSubmitPermission([
    { ...documents, code: 'Other' },
  ], menu, action)).toBe(false)
  expect(hasSubmitPermission([
    {
      ...documents,
      children: [
        { ...upload, enable: false },
      ],
    },
  ], menu, action)).toBe(false)
  expect(hasSubmitPermission([business], menu, 'DocumentCenterEdit')).toBe(false)
})

function mount() {
  const root = document.createElement('div')
  document.body.append(root)
  const restored = vi.fn()
  const app = createApp({
    render: () => h(DeniedSubmission, { menu, action, onRestored: restored }),
  })
  setupStore(app)
  useUserStore().setUser({
    id: 1,
    currentRole: { code: 'REVIEWER' },
  })
  useAuthStore().setToken({ accessToken: 'first' })
  vi.stubGlobal('$message', {
    success: vi.fn(),
  })
  app.mount(root)
  return {
    root,
    restored,
    check: () => root.querySelector('button')!.click(),
    close: () => {
      app.unmount()
      root.remove()
    },
  }
}

it('无权限、网络错误和响应格式异常均保留重查入口，恢复后仅通知表单', async () => {
  const read = vi.mocked(api.getRolePermissions)
    .mockResolvedValueOnce({ data: [] })
    .mockRejectedValueOnce({ code: 11005 })
    .mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce({ data: null })
    .mockResolvedValueOnce({
      data: [business],
    })
  const form = mount()
  try {
    expect(form.root.contains(document.activeElement)).toBe(true)
    for (const message of [
      '仍无提交权限',
      '当前角色不可用',
      '暂时无法检查权限',
      '暂时无法检查权限',
    ]) {
      form.check()
      await nextTick()
      await nextTick()
      expect(form.root.textContent).toContain(message)
      expect(form.restored).not.toHaveBeenCalled()
    }
    form.check()
    await nextTick()
    expect(read).toHaveBeenCalledTimes(5)
    expect(form.restored).toHaveBeenCalledOnce()
  }
  finally {
    form.close()
  }
})

it.each(['会话切换', '角色切换', '关闭表单'])('%s 后忽略迟到的授权结果，连续点击只发一次请求', async (change) => {
  let finish!: () => void
  const read = vi.mocked(api.getRolePermissions).mockImplementationOnce(() => new Promise((resolve) => {
    finish = () => resolve({
      data: [business],
    })
  }))
  const form = mount()
  try {
    form.check()
    form.check()
    expect(read).toHaveBeenCalledOnce()
    if (change === '会话切换') {
      useAuthStore().setToken({ accessToken: 'second' })
    }
    else if (change === '角色切换') {
      useUserStore().setUser({
        id: 1,
        currentRole: { code: 'OTHER' },
      })
    }
    else {
      form.close()
    }
    finish()
    await nextTick()
    expect(form.restored).not.toHaveBeenCalled()
    expect(window.$message.success).not.toHaveBeenCalled()
  }
  finally {
    if (form.root.isConnected)
      form.close()
  }
})
