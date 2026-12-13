// @vitest-environment jsdom

import type { App } from 'vue'
import { AxiosError } from 'axios'
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, h, nextTick, ref } from 'vue'
import { setupStore } from '@/store'
import { request } from '@/utils'
import { editOptions } from '@/utils/http/editOptions'
import FieldEditor from '@/views/pms/field/FieldEditor.vue'
import { newField } from '@/views/pms/field/model'
import GroupEditor from '@/views/pms/param/components/GroupEditor.vue'
import ItemEditor from '@/views/pms/param/components/ItemEditor.vue'

const adapter = request.defaults.adapter
let app: App
const root = document.createElement('div')
afterEach(() => {
  app?.unmount()
  root.remove()
  vi.unstubAllGlobals()
  request.defaults.adapter = adapter
})

function button(name: string, parent: Document | Element = document) {
  const button = Array.from(parent.querySelectorAll('button')).find(b => b.textContent?.trim() === name)
  if (!button)
    throw new Error(name)
  return button
}

function input(value: string) {
  return Array.from(document.querySelectorAll('input')).find(node => node.value === value)
}

it.each(['group', 'item', 'field'])('keeps the %s draft until a confirmed reload succeeds', async (kind) => {
  const message = {
    success: vi.fn(),
    error: vi.fn(),
  }
  vi.stubGlobal('$message', message)
  const param = {
    code: 'sample',
    name: '初始名称',
    sort: 1,
    enable: true,
    id: 3,
    editRevision: 0,
  }
  const category = { ...param, id: 2, fieldConfig: {} }
  const field = {
    id: 3,
    config: {
      ...newField('BOOLEAN'),
      code: 'sample',
      name: '初始名称',
      nameEn: 'Sample',
    },
    editRevision: 0,
  }
  const path = { group: '/param/groups/2', item: '/param/groups/2/items/3', field: '/field-definition/3' }[kind]!
  const reads: string[] = []
  const writes: { path: string, body: Record<string, unknown>, revision: number }[] = []
  let failReload = true
  request.defaults.adapter = async (config) => {
    const response = {
      config,
      headers: { 'content-type': 'application/json' },
      statusText: '',
      status: 200,
      data: { code: 0, data: {} },
    }
    if (config.method === 'get') {
      reads.push(config.url!)
      if (failReload) {
        throw new AxiosError('Failure', 'ERR_BAD_RESPONSE', config, null, {
          ...response,
          status: 500,
          data: { code: 500 },
        })
      }
      if (kind === 'field') {
        response.data.data = {
          ...field,
          config: { ...field.config, name: '最新名称' },
          editRevision: 7,
        }
      }
      else {
        response.data.data = {
          ...(config.url === '/param/groups/2'
            ? category
            : param),
          name: '最新名称',
          editRevision: 7,
        }
      }
    }
    else {
      writes.push({
        path: config.url!,
        body: JSON.parse(config.data),
        revision: config.params?.expectedRevision,
      })
      if (writes.length === 1) {
        throw new AxiosError('Conflict', 'ERR_BAD_REQUEST', config, null, {
          ...response,
          status: 409,
          data: { code: 409 },
        })
      }
    }
    return response
  }
  const group = ref<InstanceType<typeof GroupEditor>>()
  const item = ref<InstanceType<typeof ItemEditor>>()
  const saved = vi.fn()
  document.body.append(root)
  app = createApp({
    render() {
      if (kind === 'group')
        return h(GroupEditor, { ref: group, onSaved: saved })
      if (kind === 'item')
        return h(ItemEditor, { ref: item, onSaved: saved })
      return h(FieldEditor, {
        initial: field,
        readonly: false,
        metadata: { types: [], formats: [], characters: [] },
        onSaved: saved,
      })
    },
  })
  setupStore(app)
  app.mount(root)
  group.value?.open(category)
  item.value?.open(category, param)
  await vi.waitFor(() => expect(input('初始名称')).toBeDefined())
  const name = input('初始名称')!
  name.value = '草稿'
  name.dispatchEvent(new Event('input', { bubbles: true }))
  await nextTick()
  const save = button('保存')
  save.click()
  save.click()
  await vi.waitFor(() => expect(document.body.textContent).toContain('当前草稿已保留'))
  expect(input('草稿')).toBeDefined()
  expect(save.disabled).toBe(true)
  expect(message.error).not.toHaveBeenCalled()
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({
    path,
    revision: 0,
    body: { name: '草稿' },
  })
  expect(writes[0]!.body).not.toHaveProperty('editRevision')
  expect(writes[0]!.body).not.toHaveProperty('expectedRevision')

  async function confirmReload() {
    button('重新加载', document.querySelector('.n-alert')!).click()
    await vi.waitFor(() => expect(document.body.textContent).toContain('放弃未保存修改并重新加载'))
    button('重新加载', document.querySelector('.n-popconfirm')!).click()
  }
  expect(reads).toHaveLength(0)
  await confirmReload()
  await vi.waitFor(() => expect(message.error).toHaveBeenCalled())
  expect(input('草稿')).toBeDefined()
  expect(save.disabled).toBe(true)
  expect(saved).not.toHaveBeenCalled()
  failReload = false
  await vi.waitFor(() => expect(document.querySelector('.n-popconfirm')).toBeNull())
  await confirmReload()
  await vi.waitFor(() => expect(input('最新名称')).toBeDefined())
  expect(reads).toContain(kind === 'field'
    ? `${path}/edit`
    : path)
  expect(writes).toHaveLength(1)
  button('保存').click()
  await vi.waitFor(() => expect(saved).toHaveBeenCalledOnce())
  expect(writes[1]).toMatchObject({
    path,
    revision: 7,
    body: { name: '最新名称' },
  })
})

it('keeps an independent draft when another editor saves the same group first', async () => {
  vi.stubGlobal('$message', {
    success: vi.fn(),
    error: vi.fn(),
  })
  let current = {
    id: 2,
    code: 'sample',
    name: '共同初稿',
    sort: 1,
    enable: true,
    editRevision: 0,
    fieldConfig: {},
  }
  const versions: number[] = []
  request.defaults.adapter = async (config) => {
    expect(config.url).toBe('/param/groups/2')
    const response = {
      config,
      headers: { 'content-type': 'application/json' },
      statusText: '',
      status: 200,
    }
    if (config.method === 'patch') {
      const revision = config.params?.expectedRevision
      versions.push(revision)
      if (revision !== current.editRevision) {
        throw new AxiosError('Conflict', 'ERR_BAD_REQUEST', config, null, {
          ...response,
          status: 409,
          data: { code: 409 },
        })
      }
      current = { ...current, name: JSON.parse(config.data).name, editRevision: revision + 1 }
    }
    return {
      ...response,
      data: {
        code: 0,
        data: { ...current },
      },
    }
  }
  const first = ref<InstanceType<typeof GroupEditor>>()
  const second = ref<InstanceType<typeof GroupEditor>>()
  const saved = vi.fn()
  document.body.append(root)
  app = createApp(() => h(GroupEditor, { ref: first, onSaved: saved }))
  setupStore(app)
  app.mount(root)
  const peer = createApp(() => h(GroupEditor, { ref: second, onSaved: saved }))
  setupStore(peer)
  peer.mount(document.createElement('div'))
  try {
    for (const [editor, draft] of [
      [first, '先保存'],
      [second, '本地草稿'],
    ] as const) {
      editor.value!.open({ ...current })
      await vi.waitFor(() => expect(input('共同初稿')).toBeDefined())
      const name = input('共同初稿')!
      name.value = draft
      name.dispatchEvent(new Event('input', { bubbles: true }))
      await nextTick()
    }
    const peerModal = input('本地草稿')!.closest('.param-modal')!
    button('保存', input('先保存')!.closest('.param-modal')!).click()
    await vi.waitFor(() => expect(saved).toHaveBeenCalledOnce())
    button('保存', peerModal).click()
    await vi.waitFor(() => expect(document.body.textContent).toContain('当前草稿已保留'))
    expect(input('本地草稿')).toBeDefined()
    expect(current.name).toBe('先保存')
    button('重新加载', document.querySelector('.n-alert')!).click()
    await vi.waitFor(() => expect(document.querySelector('.n-popconfirm')).not.toBeNull())
    button('重新加载', document.querySelector('.n-popconfirm')!).click()
    await vi.waitFor(() => {
      expect(input('本地草稿')).toBeUndefined()
      expect(button('保存', peerModal).disabled).toBe(false)
    })
    button('保存', peerModal).click()
    await vi.waitFor(() => expect(saved).toHaveBeenCalledTimes(2))
    expect(versions).toEqual([0, 0, 1])
  }
  finally {
    peer.unmount()
  }
})

it('refuses to omit the expected revision when a stale server returns no usable version', () => {
  const error = vi.fn()
  vi.stubGlobal('$message', { error })
  for (const version of [Number.NaN, -1, Number.MAX_SAFE_INTEGER + 1])
    expect(() => editOptions(version)).toThrow()
  expect(error).toHaveBeenCalledTimes(3)
})
