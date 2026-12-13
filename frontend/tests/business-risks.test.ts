// @vitest-environment jsdom

import type { DialogOptions } from 'naive-ui'
import type { DelegationDetail } from '@/views/workbench/workflow/api'
import { createPinia } from 'pinia'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp, h, KeepAlive, nextTick, ref } from 'vue'
import { routeLocationKey } from 'vue-router'
import { confirmAction } from '@/composables/useConfirmAction'
import { canLeaveEditor, canNavigate, closeWithEditors, useDirtyGuard } from '@/composables/useDirtyGuard'
import { delegationIssue } from '@/views/profile/delegationPeriod'
import { forwardResults } from '@/views/profile/forwardResults'
import WorkflowDelegation from '@/views/profile/WorkflowDelegation.vue'
import { lifecycleApi } from '@/views/workbench/product-center/lifecycle-api'
import LifecycleWorkspace from '@/views/workbench/product-center/LifecycleWorkspace.vue'
import api from '@/views/workbench/workflow/api'
import WorkflowPage from '@/views/workbench/workflow/WorkflowPage.vue'

let dialog: DialogOptions

it.each([10, 0, 999])('指定待办 %s 已失效或非法时禁止自动改办其他任务', async (focusTodo) => {
  vi.spyOn(api, 'history').mockResolvedValue({
    data: { pageData: [], total: 0 },
  })
  const act = vi.spyOn(api, 'act')
  const detail = {
    instance: { id: 7, version: 1 },
    definition: { nodes: [] },
    values: {},
    canCancel: true,
    tasks: [
      { todoId: 10, canSubmit: false },
      { todoId: 20, canSubmit: true },
    ],
  }
  const app = createApp({
    ...WorkflowPage,
    render: () => null,
  }, { mode: 'task', focusTodo, detail })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    expect(state.unavailable).toBe(true)
    expect(state.actions).toEqual([])
    await state.switchTask(20)
    expect(state.active).toBeUndefined()
    for (const action of ['submit', 'reject', 'cancel'])
      await state.execute(action)
    expect(act).not.toHaveBeenCalled()
  }
  finally { app.unmount() }
})

it('转办创建超时自动刷新，读取失败、未核对时都不能重发', async () => {
  vi.spyOn(api, 'candidates').mockResolvedValue({ data: [] })
  const read = vi.spyOn(api, 'delegations').mockResolvedValueOnce({ data: [] }).mockRejectedValueOnce(new Error('read failed')).mockResolvedValue({ data: [] })
  const submit = vi.spyOn(api, 'addDelegation').mockRejectedValue({ code: 'ECONNABORTED' })
  const app = createApp({
    ...WorkflowDelegation,
    render: () => null,
  })
  app.mount(document.createElement('div'))
  try {
    await nextTick()
    const state = app._instance!.setupState
    state.startsAt = '2099-12-12T09:00'
    state.endsAt = '2099-12-12T10:00'
    state.delegateUserId = 3
    await state.save()
    expect(read).toHaveBeenCalledTimes(2)
    expect(state.listFailed).toBe(true)
    await state.save()
    await state.load()
    await state.save()
    expect(submit).toHaveBeenCalledOnce()
    expect(state.reviewRequired).toBe(true)
    state.reviewRequired = false
    expect(state.valid).toBe(true)
    read.mockResolvedValueOnce({
      data: [
        {
          id: 1,
          delegateUserId: 3,
          delegateName: '复核人',
          status: 'SCHEDULED',
          startsAt: state.startsAt,
          endsAt: state.endsAt,
        },
      ],
    })
    await state.save()
    expect(state.reviewRequired).toBe(true)
    state.reviewRequired = false
    expect(state.issue.kind).toBe('overlap')
    await state.save()
    expect(submit).toHaveBeenCalledTimes(2)
  }
  finally { app.unmount() }
})

it('keepAlive 暂停时仍保护草稿，仅关闭对应标签才询问', async () => {
  const show = ref(true)
  const editor = {
    setup() {
      useDirtyGuard(() => true, () => false)
      return () => h('div')
    },
  }
  const app = createApp({
    render: () => h(KeepAlive, null, {
      default: () => show.value
        ? h(editor)
        : null,
    }),
  })
  app.provide(routeLocationKey, {
    fullPath: '/paused',
    meta: { title: '暂停的表单' },
  })
  app.mount(document.createElement('div'))
  try {
    show.value = false
    await nextTick()
    expect(await canLeaveEditor()).toBe(true)
    const remove = vi.fn()
    await closeWithEditors(['/other'], remove)
    expect(remove).toHaveBeenCalledOnce()
    const check = closeWithEditors(['/paused'], remove)
    expect(dialog.content).toContain('暂停的表单')
    dialog.onAfterLeave?.()
    await check
    expect(remove).toHaveBeenCalledOnce()
    expect(window.dispatchEvent(new Event('beforeunload', { cancelable: true }))).toBe(false)
  }
  finally { app.unmount() }
})

it('标签按实例收集草稿，忽略无关页面，同一次导航不再询问，导航失败不移除', async () => {
  const busy = ref(false)
  const apps = ['/a', '/b', '/other'].map((path) => {
    const app = createApp({
      setup() {
        useDirtyGuard(() => true, () => path === '/b' && busy.value)
        return () => null
      },
    })
    app.provide(routeLocationKey, {
      fullPath: path,
      meta: { title: path },
    })
    app.mount(document.createElement('div'))
    return app
  })
  try {
    const remove = vi.fn()
    const choose = closeWithEditors(['/a', '/b'], remove)
    expect(dialog.content).toContain('/a')
    expect(dialog.content).toContain('/b')
    expect(dialog.content).not.toContain('/other')
    dialog.onAfterLeave?.()
    await choose
    busy.value = true
    await closeWithEditors(['/b'], remove)
    expect(remove).not.toHaveBeenCalled()
    busy.value = false
    const push = vi.fn(async () => {
      expect(await canNavigate('/a', '/keep')).toBe(true)
      return new Error('cancelled')
    })
    const close = closeWithEditors(['/a', '/b'], remove, { from: '/a', to: '/keep', push })
    dialog.onPositiveClick?.()
    await close
    expect(push).toHaveBeenCalledOnce()
    expect(remove).not.toHaveBeenCalled()
    const confirmed = closeWithEditors(['/b'], remove)
    dialog.onPositiveClick?.()
    await confirmed
    expect(remove).toHaveBeenCalledOnce()
  }
  finally { apps.forEach(app => app.unmount()) }
})

it.each(['task', 'start'])('%s 超时阻止重复写入，核对后同一请求沿用幂等键', async (mode) => {
  vi.spyOn(api, 'history').mockResolvedValue({
    data: { pageData: [], total: 0 },
  })
  const definition = { id: 2, nodes: [], name: '测试' }
  const detail = {
    instance: { id: 1, version: 2 },
    tasks: [
      { todoId: 20, canSubmit: true },
    ],
    values: {},
    definition,
  }
  vi.spyOn(api, 'detail').mockResolvedValue({ data: detail })
  const list = vi.spyOn(api, 'list').mockResolvedValue({
    data: { pageData: [], total: 0 },
  })
  const start = vi.spyOn(api, 'start').mockRejectedValue({ code: 'ERR_NETWORK' })
  const act = vi.spyOn(api, 'act').mockRejectedValue({ code: 'ETIMEDOUT' })
  const app = createApp({
    ...WorkflowPage,
    render: () => null,
  }, mode === 'task'
    ? { mode, detail, focusTodo: 20 }
    : { mode, definition })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    const key = mode === 'task'
      ? 'submit'
      : 'start'
    const writes = mode === 'task'
      ? act
      : start
    await state.execute(key)
    await state.execute(key)
    expect(writes).toHaveBeenCalledOnce()
    expect(state.uncertain).toBe(true)
    if (mode === 'task') {
      expect(act.mock.calls[0][2].todoId).toBe(20)
      await state.loadLatest()
      state.resumeEditing()
    }
    else {
      expect(list).toHaveBeenCalledOnce()
      expect(state.recent).toEqual([])
      state.uncertain = false
    }
    await state.execute(key)
    expect(writes).toHaveBeenCalledTimes(2)
    expect(writes.mock.calls[1]).toEqual(writes.mock.calls[0])
  }
  finally { app.unmount() }
})

beforeEach(() => {
  vi.stubGlobal('$dialog', {
    warning: (options: DialogOptions) => {
      dialog = options
      return options
    },
  })
  vi.stubGlobal('$message', {
    success: vi.fn(),
    warning: vi.fn(),
  })
})
afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('只在修改和写入期间拦截离开，取消和重复点击不丢稿', async () => {
  const dirty = ref(false)
  const busy = ref(false)
  const app = createApp({
    setup() {
      useDirtyGuard(() => dirty.value, () => busy.value)
      return () => null
    },
  })
  app.mount(document.createElement('div'))
  const unload = () => window.dispatchEvent(new Event('beforeunload', { cancelable: true }))
  try {
    expect(unload()).toBe(true)
    dirty.value = true
    expect(unload()).toBe(false)
    const choice = canLeaveEditor()
    expect(await canLeaveEditor()).toBe(false)
    dialog.onAfterLeave?.()
    expect(await choice).toBe(false)
    expect(unload()).toBe(false)
    dirty.value = false
    expect(unload()).toBe(true)
    busy.value = true
    expect(await canLeaveEditor()).toBe(false)
  }
  finally {
    app.unmount()
  }
  expect(unload()).toBe(true)
})

it('危险操作取消不写，重复确认仅一次，刷新失败不能重复执行', async () => {
  const write = vi.fn(async () => true)
  const refresh = vi.fn().mockRejectedValue(new Error('read failed'))
  const action = {
    action: '停用角色',
    target: '审核 (review)',
    write,
    refresh,
  }
  confirmAction(action)
  const click = new MouseEvent('click')
  dialog.onNegativeClick?.(click)
  expect(write).not.toHaveBeenCalled()
  confirmAction(action)
  const result = dialog.onPositiveClick?.(click)
  expect(await dialog.onPositiveClick?.(click)).toBe(false)
  expect(await result).toBe(true)
  expect(await dialog.onPositiveClick?.(click)).toBe(false)
  expect(write).toHaveBeenCalledTimes(1)
  expect(refresh).toHaveBeenCalledTimes(1)
  expect(window.$message.warning).toHaveBeenCalledOnce()
})

it('跨规格调价必须重填金额，提交成功后读取失败只能重读', async () => {
  const data = {
    product: { id: '899', status: 'LISTED' },
    nodes: [
      { key: 'price', title: '定价', kind: 'REPRICE' },
    ],
    selectedNodeKey: 'price',
    operations: [],
    canStartOperation: true,
    operationKind: 'REPRICE',
    fields: ['pcl_currency', 'pcl_price_type', 'pcl_next_price'].map(code => ({ code, editable: false, value: null })),
  }
  const read = vi.spyOn(lifecycleApi, 'view').mockResolvedValue({ data })
  vi.spyOn(lifecycleApi, 'skus').mockResolvedValue({
    data: ['CNY', 'USD'].map((currency, index) => ({
      id: String(index + 1),
      code: currency,
      prices: [
        { currency, priceType: 'RETAIL', amount: '80' },
      ],
    })),
  })
  const write = vi.spyOn(lifecycleApi, 'startOperation').mockResolvedValue({
    data: { id: '3' },
  })
  const app = createApp({
    ...LifecycleWorkspace,
    render: () => null,
  }, { id: '899' })
  app.use(createPinia())
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    await vi.waitFor(() => expect(state.skus).toHaveLength(2))
    await state.selectSku('1')
    state.change('pcl_next_price', '88')
    state.reason = '申请 A'
    const cancel = state.selectSku('2')
    dialog.onAfterLeave?.()
    await cancel
    expect(state.skuId).toBe('1')
    expect(state.values.pcl_next_price).toBe('88')
    const switchSku = state.selectSku('2')
    dialog.onPositiveClick?.(new MouseEvent('click'))
    await switchSku
    expect(state.values).toMatchObject({ pcl_next_price: null, pcl_currency: 'USD' })
    expect(state.reason).toBe('')
    await state.startOperation()
    expect(write).not.toHaveBeenCalled()
    state.reason = '申请 B'
    state.change('pcl_next_price', '91.500001')
    read.mockRejectedValueOnce(new Error('status unavailable'))
    const submit = state.startOperation()
    await vi.waitFor(() => expect(dialog.title).toBe('确认提交调价申请'))
    await state.startOperation()
    dialog.onPositiveClick?.(new MouseEvent('click'))
    await submit
    expect(write).toHaveBeenCalledExactlyOnceWith('899', expect.objectContaining({
      skuId: '2',
      reason: '申请 B',
      fields: expect.objectContaining({ pcl_currency: 'USD', pcl_next_price: '91.500001' }),
    }))
    expect(state.view).toBeNull()
    expect(state.loadError).toContain('已提交')
    await state.load()
    expect(read).toHaveBeenLastCalledWith('899', { nodeKey: 'price', operationId: '3' })
    expect(write).toHaveBeenCalledOnce()
  }
  finally {
    app.unmount()
  }
})

it('审批中的规格不可再次发起调价，仍按该申请的规格、币种和类型展示现价', async () => {
  const data = {
    product: { id: '3', status: 'LISTED' },
    nodes: [
      {
        key: 'reprice',
        title: '调价',
        kind: 'REPRICE',
        status: 'AVAILABLE',
      },
    ],
    selectedNodeKey: 'reprice',
    operationKind: 'REPRICE',
    operations: [
      {
        id: '4',
        skuId: '1',
        nodeKey: 'reprice',
        status: 'PENDING_EFFECT',
      },
    ],
    fields: [
      { code: 'pcl_price_type', value: 'RETAIL' },
      { code: 'pcl_currency', value: 'CNY' },
      { code: 'pcl_next_price', value: '69.01' },
    ],
    canStartOperation: false,
  }
  const price = { priceType: 'RETAIL', currency: 'CNY', amount: '69' }
  const read = vi.spyOn(lifecycleApi, 'view').mockResolvedValue({ data })
  const sku = {
    id: '1',
    code: 'SALE-STD',
    availableForReprice: false,
    prices: [
      { ...price, currency: 'USD', amount: '7' },
      { ...price, priceType: 'COST', amount: '60' },
      { ...price, validTo: '2026-01-01', amount: '50' },
      price,
    ],
  }
  const skus = vi.spyOn(lifecycleApi, 'skus').mockResolvedValue({
    data: [
      {
        id: '2',
        prices: [
          { ...price, amount: '89' },
        ],
      },
      sku,
    ],
  })
  const app = createApp({
    ...LifecycleWorkspace,
    render: () => null,
  }, {
    id: '3',
    nodeKey: 'reprice',
    operationId: '4',
    readonly: true,
  })
  app.use(createPinia())
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    await vi.waitFor(() => expect(state.headingStatus).toBe('PENDING_EFFECT'))
    expect(state.operationPrice?.amount).toBe('69')
    expect(state.values.pcl_next_price).toBe('69.01')
    read.mockResolvedValueOnce({
      data: {
        ...data,
        operations: [
          { ...data.operations[0], status: 'APPLIED' },
        ],
      },
    })
    skus.mockRejectedValueOnce(new Error('offline'))
    await state.refreshView()
    expect(state.headingStatus).toBe('APPLIED')
    expect(state.skuError).toBeTruthy()
    expect(state.operationPrice).toBeUndefined()
    skus.mockResolvedValueOnce({
      data: [
        {
          ...sku,
          prices: [
            { ...price, amount: '69.01' },
          ],
        },
      ],
    })
    await state.readSkus()
    expect(state.operationPrice.amount).toBe('69.01')
    expect(read).toHaveBeenCalledTimes(2)
  }
  finally { app.unmount() }
})

it('再次读取时原规格已失效，保留金额和原因，禁止写入剩余规格', async () => {
  const data = {
    product: { id: '899', status: 'LISTED' },
    nodes: [
      { key: 'price', title: '定价', kind: 'REPRICE' },
    ],
    selectedNodeKey: 'price',
    operations: [],
    canStartOperation: true,
    operationKind: 'REPRICE',
    fields: ['pcl_currency', 'pcl_price_type', 'pcl_next_price'].map(code => ({ code, editable: false, value: null })),
  }
  const read = vi.spyOn(lifecycleApi, 'view').mockResolvedValue({ data })
  const items = ['1', '2'].map(id => ({
    id,
    code: id,
    prices: [
      { currency: 'CNY', priceType: 'RETAIL', amount: '80' },
    ],
  }))
  vi.spyOn(lifecycleApi, 'skus').mockResolvedValueOnce({ data: items }).mockResolvedValue({
    data: items.slice(1),
  })
  const write = vi.spyOn(lifecycleApi, 'startOperation')
  const app = createApp({
    ...LifecycleWorkspace,
    render: () => null,
  }, { id: '899' })
  app.use(createPinia())
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    await vi.waitFor(() => expect(state.skus).toHaveLength(2))
    await state.selectSku('1')
    state.change('pcl_next_price', '88')
    state.reason = '调价'
    await state.startOperation()
    expect(state.skuError).toContain('不可调价')
    expect(state.skuOptions.find(option => option.value === '1')).toMatchObject({ disabled: true, label: '1' })
    expect(state.skuId).toBe('1')
    expect(state.values.pcl_next_price).toBe('88')
    expect(state.reason).toBe('调价')
    expect(write).not.toHaveBeenCalled()
    for (const status of ['PENDING_EFFECT', 'APPLIED']) {
      read.mockResolvedValueOnce({
        data: {
          ...data,
          canStartOperation: false,
          nodes: [
            { ...data.nodes[0], status },
          ],
        },
      })
      await state.load()
      expect(state.headingStatus).toBe(status)
      expect(state.canStart).toBe(false)
    }
    expect(write).not.toHaveBeenCalled()
  }
  finally { app.unmount() }
})

function fixture(id: number): DelegationDetail {
  return {
    delegation: {
      id,
      delegateUserId: id,
      delegateName: String(id),
      startsAt: '2026-12-13T10:00',
      endsAt: '2026-12-13T12:00',
      status: 'ACTIVE',
    },
    pending: [
      { todoId: id, flowId: id, title: '任务' },
    ],
    forwarded: [],
  }
}

it('休假结束时间按北京时间校验，开始时间可以早于当前时间', () => {
  const now = Date.parse('2026-12-13T02:00:00Z')
  const start = '2026-12-13T09:00'
  expect(delegationIssue(start, '', [], now)).toBeUndefined()
  expect(delegationIssue(start, start, [], now)?.kind).toBe('order')
  expect(delegationIssue(start, '2026-12-13T10:00', [], now)?.kind).toBe('expired')
  expect(delegationIssue(start, '2026-12-13T10:01', [], now)).toBeUndefined()
})

it('委托时段允许首尾相接，重叠时定位原记录，已终止记录不占用时段', () => {
  const row = {
    ...fixture(1).delegation,
    startsAt: '2026-12-13T10:00:00',
    endsAt: '2026-12-13T12:00:00',
  }
  const check = (start: string, end: string, record = row) =>
    delegationIssue(`2026-12-13T${start}`, `2026-12-13T${end}`, [record], Date.parse('2026-12-13T00:00Z'))
  expect(check('09:00', '10:00')).toBeUndefined()
  expect(check('12:00', '13:00')).toBeUndefined()
  expect(check('09:00', '10:01')).toEqual({ kind: 'overlap', overlap: row })
  expect(check('11:00', '13:00')?.kind).toBe('overlap')
  expect(check('09:00', '13:00', { ...row, status: 'CANCELLED' })).toBeUndefined()
  expect(check('12:00', '13:00', { ...row, endsAt: '2026-12-13T12:00:10' })?.kind).toBe('overlap')
})

it('休假提交前再次校验时间，后端拒绝后保留输入并显示其他页面创建的冲突', async () => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date('2026-12-13T01:00:00Z'))
  vi.spyOn(api, 'candidates').mockResolvedValue({ data: [] })
  const list = vi.spyOn(api, 'delegations').mockResolvedValueOnce({ data: [] }).mockResolvedValue({
    data: [fixture(1).delegation],
  })
  const create = vi.spyOn(api, 'addDelegation').mockRejectedValue({ code: 400 })
  const app = createApp({
    ...WorkflowDelegation,
    render: () => null,
  })
  app.mount(document.createElement('div'))
  try {
    await nextTick()
    const state = app._instance!.setupState
    state.startsAt = '2026-12-13T09:00'
    state.endsAt = '2026-12-13T10:00'
    state.delegateUserId = 2
    expect(state.valid).toBe(true)
    vi.setSystemTime(new Date('2026-12-13T02:00:00Z'))
    await state.save()
    expect(state.issue.kind).toBe('expired')
    expect(create).not.toHaveBeenCalled()
    state.endsAt = '2026-12-13T11:00'
    await state.save()
    expect(state.issue.overlap.id).toBe(1)
    expect(state.delegateUserId).toBe(2)
    expect(state.endsAt).toBe('2026-12-13T11:00')
    await state.save()
    expect(create).toHaveBeenCalledOnce()
    list.mockResolvedValueOnce({ data: [] })
    await state.load()
    expect(state.valid).toBe(true)
  }
  finally {
    app.unmount()
    vi.useRealTimers()
  }
})

it('补发结果按选择顺序关联，忽略额外 ID，缺项与矛盾项不计成功', () => {
  const selected = [4, 1, 2, 3, 5, 6].map(id => fixture(id).pending[0])
  const results = forwardResults(selected, [
    { todoId: 1, status: 'CLOSED' },
    { todoId: 2, status: 'ALREADY_FORWARDED' },
    { todoId: 3, status: 'DENIED' },
    { todoId: 4, status: 'FORWARDED' },
    { todoId: 5, status: 'FORWARDED' },
    { todoId: 5, status: 'DENIED' },
    { todoId: 7, status: 'FORWARDED' },
  ])
  expect(results.map(row => row.todoId)).toEqual([4, 1, 2, 3, 5, 6])
  expect(results.filter(row => row.success)).toHaveLength(1)
  expect(results.slice(4).every(row => row.label.includes('核实'))).toBe(true)
})

it('一次最多补发 100 条，取消后可换选，提交时再次检查范围和上限', async () => {
  const detail = fixture(1)
  detail.pending = Array.from({ length: 101 }, (_, i) => fixture(i + 1).pending[0])
  const ids = detail.pending.map(todo => todo.todoId)
  vi.spyOn(api, 'candidates').mockResolvedValue({ data: [] })
  vi.spyOn(api, 'delegations').mockResolvedValue({ data: [] })
  vi.spyOn(api, 'delegation').mockResolvedValue({ data: detail })
  const send = vi.spyOn(api, 'forward').mockResolvedValue({ data: [] })
  const app = createApp(WorkflowDelegation)
  app.use(createPinia())
  const root = document.body.appendChild(document.createElement('div'))
  app.mount(root)
  try {
    const state = app._instance!.setupState
    await state.open(1)
    state.chosen = ids.slice(0, 100)
    await nextTick()
    const boxes = document.querySelectorAll<HTMLElement>('[role="checkbox"]')
    expect(boxes).toHaveLength(101)
    expect(document.body.textContent).toContain('每次最多补发 100 条')
    boxes[100].click()
    expect(state.chosen).toEqual(ids.slice(0, 100))
    boxes[0].click()
    await nextTick()
    boxes[100].click()
    expect(state.chosen).toEqual(ids.slice(1))
    state.chosen = ids
    await state.forward()
    state.chosen = [102]
    await state.forward()
    expect(send).not.toHaveBeenCalled()
    state.chosen = [
      ...ids.slice(1),
      101,
    ]
    await state.forward()
    expect(send).toHaveBeenCalledExactlyOnceWith(1, ids.slice(1))
  }
  finally {
    app.unmount()
    root.remove()
  }
})

it.each([404, 409])('补发被拒 %i 时清除旧选择并重新读取委托，不自动重发', async (code) => {
  vi.spyOn(api, 'candidates').mockResolvedValue({ data: [] })
  const list = vi.spyOn(api, 'delegations').mockResolvedValue({ data: [] })
  vi.spyOn(api, 'delegation')
    .mockResolvedValueOnce({
      data: fixture(1),
    })
    .mockResolvedValueOnce({
      data: {
        ...fixture(1),
        pending: [],
      },
    })
  const send = vi.spyOn(api, 'forward').mockRejectedValue({ code })
  const app = createApp({
    ...WorkflowDelegation,
    render: () => null,
  })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    await state.open(1)
    state.chosen = [1]
    await state.forward()
    expect(list).toHaveBeenCalledTimes(2)
    expect(state.current.pending).toEqual([])
    expect(state.chosen).toEqual([])
    expect(state.result).toEqual([])
    expect(send).toHaveBeenCalledOnce()
  }
  finally {
    app.unmount()
  }
})

it('会签进度逐个统计当前轮次，排除广播和历史节点，待分派缺少角色时仍提示', () => {
  const nodes = [
    'MULTI_ALL',
    'ALL',
    'BROADCAST',
    'PRIMARY',
  ].map(mode => ({ key: mode, title: mode, mode }))
  const currentNodes = nodes.map(({ key }) => ({
    nodeKey: key,
    title: key,
    status: key === 'PRIMARY'
      ? 'WAITING_ASSIGNMENT'
      : 'ACTIVE',
  }))
  const detail = ref({
    instance: { id: 3, version: 1, currentNodes },
    tasks: [],
    definition: { nodes },
    nodes: [
      {
        ...currentNodes[0],
        status: 'RETURNED',
        processedNames: ['甲'],
        assigneeNames: [],
      },
      ...currentNodes.map(node => ({
        ...node,
        processedNames: ['乙'],
        assigneeNames: ['丙', '丙'],
      })),
    ],
  })
  vi.spyOn(api, 'history').mockResolvedValue({
    data: { pageData: [], total: 0 },
  })
  const app = createApp({
    ...WorkflowPage,
    render: () => null,
  }, { mode: 'task', detail: detail.value })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    expect(state.countersigns).toEqual([
      {
        key: 'MULTI_ALL',
        title: 'MULTI_ALL',
        processed: 1,
        remaining: 2,
      },
      {
        key: 'ALL',
        title: 'ALL',
        processed: 1,
        remaining: 2,
      },
    ])
    expect(state.waitingNodes).toEqual([currentNodes[3]])
    detail.value.instance.currentNodes = []
    expect(state.countersigns).toEqual([])
    expect(state.waitingNodes).toEqual([])
  }
  finally {
    app.unmount()
  }
})

// 使用真实 setup、响应式状态和生命周期，将并发请求的完成顺序交给测试控制。
it('先开 A 再开 B，迟到的 A 不能覆盖 B 的选择，写后刷新失败仍保留明细', async () => {
  vi.spyOn(api, 'candidates').mockResolvedValue({ data: [] })
  vi.spyOn(api, 'delegations').mockResolvedValue({ data: [] })
  let resolveA!: (value: { data: DelegationDetail }) => void
  const read = vi.spyOn(api, 'delegation')
    .mockImplementationOnce(() => new Promise((resolve) => { resolveA = resolve }))
    .mockResolvedValueOnce({
      data: fixture(2),
    })
    .mockRejectedValueOnce(new Error('failed'))
  const forward = vi.spyOn(api, 'forward').mockResolvedValue({
    data: [
      { todoId: 2, status: 'FORWARDED' },
    ],
  })
  const end = vi.spyOn(api, 'endDelegation')
  const app = createApp({
    ...WorkflowDelegation,
    render: () => null,
  })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    const first = state.open(1)
    await state.open(2)
    state.chosen = [2]
    resolveA({
      data: fixture(1),
    })
    await first
    expect(state.current.delegation.id).toBe(2)
    expect(state.chosen).toEqual([2])
    await Promise.all([
      state.forward(),
      state.end(),
      state.forward(),
    ])
    expect(forward).toHaveBeenCalledExactlyOnceWith(2, [2])
    expect(end).not.toHaveBeenCalled()
    expect(state.current).toBeUndefined()
    expect(state.successful).toBe(1)
    read.mockResolvedValueOnce({
      data: fixture(2),
    })
    const repeat = state.read(2)
    state.close()
    await repeat
    expect(state.current).toBeUndefined()
    expect(state.requestedId).toBeUndefined()
  }
  finally {
    app.unmount()
  }
})

it('审批切换保留原值，历史记录保留成功页码，版本冲突需显式采用新内容', async () => {
  const detail = {
    instance: { id: 3, version: 1 },
    tasks: [10, 20].map(todoId => ({ todoId, canSubmit: true })),
    definition: { nodes: [] },
    values: { flag: true },
  }
  const history = vi.spyOn(api, 'history').mockResolvedValue({
    data: { pageData: [], total: 0 },
  })
  const change = vi.fn()
  const app = createApp({
    ...WorkflowPage,
    render: () => null,
  }, { mode: 'task', detail, onChanged: change })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    state.change('flag', false)
    state.opinion = '保留意见'
    const switching = state.switchTask(20)
    dialog.onAfterLeave?.()
    await switching
    expect(state.todoId).toBe(10)
    expect(state.patch.flag).toBe(false)
    expect(state.opinion).toBe('保留意见')
    history.mockRejectedValueOnce(new Error('page 2'))
    await state.loadHistory(2)
    expect(state.failedPage).toBe(2)
    expect(state.historyPage).toBe(1)
    const act = vi.spyOn(api, 'act').mockRejectedValue({ code: 409 })
    await state.execute('submit')
    await state.execute('submit')
    expect(act).toHaveBeenCalledOnce()
    expect(state.conflict).toBe(true)
    expect(state.opinion).toBe('保留意见')
    vi.spyOn(api, 'detail').mockResolvedValue({
      data: {
        ...detail,
        instance: { id: 3, version: 2 },
      },
    })
    await state.loadLatest()
    expect(change).not.toHaveBeenCalled()
    state.adoptLatest()
    expect(state.dirty).toBe(false)
    expect(change).toHaveBeenCalledOnce()
  }
  finally {
    app.unmount()
  }
})
