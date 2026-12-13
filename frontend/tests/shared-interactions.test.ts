// @vitest-environment jsdom
import { createPinia } from 'pinia'
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, effectScope, h, nextTick, ref } from 'vue'
import MeCrud from '@/components/me/crud/index.vue'
import { querySnapshot, readPage } from '@/components/me/crud/query'
import MeModal from '@/components/me/modal/index.vue'
import { useAsyncResource } from '@/composables/useAsyncResource'
import WorkflowFields from '@/views/workbench/workflow/WorkflowFields.vue'

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((ok, fail) => {
    resolve = ok
    reject = fail
  })
  return { resolve, reject, promise }
}

const cleanups: (() => void)[] = []
afterEach(() => {
  for (const dispose of cleanups.splice(0))
    dispose()
  vi.unstubAllGlobals()
})

// 保留真实的组件状态和生命周期，无需虚拟表格的浏览器尺寸。
function mountList(getData: ReturnType<typeof vi.fn>, remote = true, failureMode = 'inline') {
  const draft = ref<Record<string, unknown>>({
    range: ['2026-12-13', null],
    enable: 0,
    archived: false,
  })
  const scope = ref({ parentId: 10 })
  const disabled = ref(false)
  const change = vi.fn()
  const checked = vi.fn()
  const failure = vi.fn()
  const component = {
    ...MeCrud,
    render: () => null,
  }
  const instance = ref<InstanceType<typeof MeCrud>>()
  const app = createApp({
    render: () => h(component, {
      'ref': instance,
      getData,
      remote,
      failureMode,
      'columns': [
        { type: 'selection' },
      ],
      'queryItems': draft.value,
      'scope': scope.value,
      'queryDisabled': disabled.value,
      'pageSizes': [20, 50, 100],
      'onOnDataChange': change,
      'onOnChecked': checked,
      'onUpdate:queryItems': (value: Record<string, unknown>) => { draft.value = value },
      'onUpdate:queryFailed': failure,
    }),
  })
  app.use(createPinia())
  app.mount(document.createElement('div'))
  cleanups.push(() => app.unmount())
  return {
    table: instance.value!,
    draft,
    scope,
    disabled,
    change,
    checked,
    failure,
  }
}

// 核对每处模板的失败事件、提示条件和重试引用，实际异步状态由下方 MeCrud 组件测试覆盖。
const views = import.meta.glob('../src/views/**/*.vue', { query: '?raw', import: 'default', eager: true })
const lists = Object.entries(views).filter(([,source]) => typeof source === 'string' && source.includes('<MeCrud'))
it.each(lists)('列表失败提示与重试指向同一张表 %s', (path, template) => {
  const source = String(template)
  const markup = source.match(/<MeCrud\b[^>]*>/)?.[0] ?? ''
  expect(markup).toContain(':get-data=')
  if (!markup.includes('failure-mode="external"')) {
    expect(markup).not.toContain('failure-mode=')
    return
  }
  const table = markup.match(/ref="([^"]+)"/)?.[1]
  const flag = markup.match(/@update:query-failed="(\w+) = \$event"/)?.[1]
  expect(table).toBeTruthy()
  expect(flag).toBeTruthy()
  const alert = source.match(/<n-alert\b[^>]*>[\s\S]*?<\/n-alert>/gi)?.find(section => section.split('>')[0].includes(String(flag)))
  expect(alert, path).toContain('t(\'重试\')')
  if (alert?.includes('@click="retryFailed"')) {
    expect(source).toContain(`if (${flag}.value)`)
    expect(source).toContain(`${table}.value?.retry()`)
  }
  else {
    expect(alert).toContain(`@click="${table}?.retry()"`)
  }
})

it.each([
  [true, 'external'],
  [true, 'inline'],
  [false, 'inline'],
] as const)('已有列表读取失败后清空旧行，重试为空再恢复，远程分页 %s 提示 %s', async (remote, mode) => {
  const response = (rows: { id: number }[]) => ({
    data: remote
      ? { pageData: rows, total: rows.length }
      : rows,
  })
  const read = vi.fn().mockResolvedValueOnce(response([
    { id: 1 },
  ])).mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(response([])).mockResolvedValueOnce(response([
    { id: 2 },
  ]))
  const { table, change, failure } = mountList(read, remote, mode)
  await table.handleSearch()
  expect(change).toHaveBeenLastCalledWith([
    { id: 1 },
  ])
  await table.refresh()
  expect(failure).toHaveBeenLastCalledWith(true)
  expect(change).toHaveBeenLastCalledWith([])
  await table.retry()
  expect(failure).toHaveBeenLastCalledWith(false)
  expect(change).toHaveBeenLastCalledWith([])
  await table.refresh()
  expect(change).toHaveBeenLastCalledWith([
    { id: 2 },
  ])
})

it('失败时隐藏空状态，重试确认为空才显示提示', async () => {
  const root = document.body.appendChild(document.createElement('div'))
  const getData = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValue({ data: [] })
  const list = ref<InstanceType<typeof MeCrud>>()
  const queryItems = ref({ keyword: '' })
  const app = createApp({
    render: () => h(MeCrud, {
      ref: list,
      getData,
      queryItems: queryItems.value,
      columns: [
        { key: 'id', title: 'ID' },
      ],
      flexHeight: false,
    }),
  })
  app.use(createPinia())
  app.mount(root)
  cleanups.push(() => {
    app.unmount()
    root.remove()
  })
  await list.value!.handleSearch()
  await nextTick()
  expect(root.textContent).toContain('重试')
  expect(root.textContent).not.toContain('暂无数据')
  await list.value!.retry()
  await nextTick()
  expect(root.textContent).toContain('暂无数据')
  queryItems.value.keyword = 'missing'
  await nextTick()
  await list.value!.handleSearch()
  await nextTick()
  expect(root.textContent).toContain('没有匹配的记录')
  expect(root.textContent).toContain('重置')
})

function page(id: number, total = 45) {
  return {
    data: {
      pageData: [
        { id },
      ],
      total,
    },
  }
}

it('短列表保留输入，收起不查询，提交一次后归还筛选按钮焦点', async () => {
  vi.stubGlobal('ResizeObserver', class {
    constructor(readonly callback: (entries: object[]) => void) {}
    observe(target: HTMLElement) {
      if (target.matches('.me-crud')) {
        this.callback([
          {
            target,
            contentRect: { width: 420, height: 180 },
          },
        ])
      }
    }

    unobserve() {}
    disconnect() {}
  })
  const container = document.body.appendChild(document.createElement('div'))
  const getData = vi.fn().mockResolvedValue(page(1))
  const draft = ref({ keyword: '' })
  const app = createApp({
    render: () => h(MeCrud, {
      getData,
      columns: [
        { key: 'id', title: 'ID' },
      ],
      queryItems: draft.value,
    }, {
      default: () => h('input', { value: draft.value.keyword }),
    }),
  })
  app.use(createPinia())
  app.mount(container)
  cleanups.push(() => {
    app.unmount()
    container.remove()
  })
  await vi.waitFor(() => expect(container.querySelector('button[aria-controls]')).toBeTruthy())
  const toggle = container.querySelector<HTMLButtonElement>('button[aria-controls]')!
  expect(toggle.getAttribute('aria-expanded')).toBe('false')
  toggle.click()
  await nextTick()
  draft.value.keyword = 'demo'
  toggle.click()
  await nextTick()
  expect(getData).not.toHaveBeenCalled()
  toggle.click()
  await nextTick()
  expect(container.querySelector('input')?.value).toBe('demo')
  container.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
  await nextTick()
  expect(getData).toHaveBeenCalledTimes(1)
  expect(getData).toHaveBeenCalledWith({ keyword: 'demo', pageNo: 1, pageSize: 20 })
  expect(toggle.getAttribute('aria-expanded')).toBe('false')
  expect(document.activeElement).toBe(toggle)
})

it('参数快照隔离嵌套值，丢弃传输对象和函数，异常分页结构不冒充空列表', () => {
  const raw = {
    dates: [null, '2026-12-13'],
    values: { flag: false, count: 0 },
    signal: new AbortController().signal,
    fn: vi.fn(),
  }
  const snapshot = querySnapshot(raw)
  raw.dates[0] = '2026-12-09'
  expect(snapshot).toEqual({
    dates: [null, '2026-12-13'],
    values: { flag: false, count: 0 },
  })
  expect(readPage([])).toEqual({ rows: [], total: 0 })
  expect(() => readPage({ pageData: null, total: 0 })).toThrow()
  expect(() => readPage({ pageData: [], total: -1 })).toThrow()
})

it('翻页、刷新、改变页大小都使用已查询条件，重置清理临时字段，保留范围', async () => {
  const read = vi.fn().mockResolvedValue(page(1))
  const { table, draft, disabled } = mountList(read)
  expect(read).not.toHaveBeenCalled()
  await table.handleSearch()
  const original = read.mock.calls[0][0]
  ;(draft.value.range as string[])[0] = '2026-12-14'
  draft.value.keyword = 'later'
  await table.onPageChange(2)
  await table.refresh()
  expect(read).toHaveBeenLastCalledWith({ ...original, pageNo: 2 })
  expect(original.range).toEqual(['2026-12-13', null])
  await table.onSizeChange(50)
  expect(read).toHaveBeenLastCalledWith({ ...original, pageSize: 50 })
  await table.handleSearch(true)
  expect(read.mock.calls.at(-1)?.[0].keyword).toBe('later')
  disabled.value = true
  await nextTick()
  await table.handleSearch()
  await table.onPageChange(2)
  expect(read).toHaveBeenCalledTimes(5)
  disabled.value = false
  await nextTick()
  await table.handleReset()
  expect(draft.value.keyword).toBeUndefined()
  expect(read).toHaveBeenLastCalledWith({ ...original, parentId: 10, pageSize: 50 })
  expect(read).toHaveBeenCalledTimes(6)
})

it('切范围后丢弃旧结果，重试冻结失败页和条件，末页删空仅向前补查', async () => {
  const old = deferred<ReturnType<typeof page>>()
  const read = vi.fn().mockReturnValueOnce(old.promise).mockResolvedValue(page(2))
  const { table, draft, scope, change, failure } = mountList(read)
  const first = table.handleSearch()
  scope.value = { parentId: 12 }
  await vi.waitFor(() => expect(change).toHaveBeenCalledOnce())
  old.resolve(page(1))
  await first
  expect(change).toHaveBeenCalledExactlyOnceWith([
    { id: 2 },
  ])
  expect(read.mock.calls[1][0]).toMatchObject({ parentId: 12, pageNo: 1 })
  read.mockRejectedValueOnce(new Error('offline'))
  await table.onPageChange(3)
  expect(failure).toHaveBeenLastCalledWith(true)
  draft.value.query = 'unsent'
  read.mockResolvedValueOnce({
    data: { pageData: [], total: 40 },
  })
  await table.retry()
  expect(read.mock.calls[3]).toEqual(read.mock.calls[2])
  expect(read.mock.calls[4][0]).toEqual({ ...read.mock.calls[2][0], pageNo: 2 })
  await table.retry()
  expect(read).toHaveBeenCalledTimes(5)
})

it('本地分页仅首次读取，翻页和更改页大小不访问接口', async () => {
  const read = vi.fn().mockResolvedValue({
    data: Array.from({ length: 30 }, (_, id) => ({ id })),
  })
  const { table } = mountList(read, false)
  await table.handleSearch()
  await table.onPageChange(2)
  await table.onSizeChange(50)
  expect(read).toHaveBeenCalledOnce()
  expect(read.mock.calls[0][0]).not.toHaveProperty('pageNo')
})

it('同键重试只接受新响应，零值有效，保留同键过期数据，销毁后不能重试', async () => {
  const scope = effectScope()
  const old = deferred<number>()
  const late = deferred<number>()
  const load = vi.fn().mockReturnValueOnce(old.promise).mockResolvedValueOnce(0).mockRejectedValueOnce({ code: 409 }).mockResolvedValueOnce(1).mockReturnValueOnce(late.promise)
  const resource = scope.run(() => useAsyncResource<string, number>({
    keyOf: key => key,
    isEmpty: value => value < 0,
    retainOnRefresh: true,
    load,
  }))!
  const first = resource.run('a')
  await resource.run('a')
  old.reject(new Error('late'))
  await first
  expect(load.mock.calls[0][1].aborted).toBe(true)
  expect(resource.status.value).toBe('success')
  const refreshing = resource.refresh()
  expect(resource.status.value).toBe('refreshing')
  await refreshing
  expect(resource.data.value).toBe(0)
  expect(resource.stale.value).toBe(true)
  await resource.retry()
  expect(resource.data.value).toBe(1)
  const pending = resource.run('b')
  expect(resource.data.value).toBeUndefined()
  scope.stop()
  late.resolve(2)
  await pending
  await resource.retry()
  expect(resource.status.value).toBe('idle')
  expect(load).toHaveBeenCalledTimes(5)
})

it('弹窗校验期间拒绝重复写入和关闭，回调拒绝或异常时保留原表单', async () => {
  const app = createApp({
    ...MeModal,
    render: () => null,
  })
  const modal = app.mount(document.createElement('div'))
  cleanups.push(() => app.unmount())
  const validation = deferred<boolean>()
  const onOk = vi.fn().mockReturnValueOnce(validation.promise).mockRejectedValueOnce(new Error('validation')).mockResolvedValue(true)
  const onCancel = vi.fn().mockReturnValue(false)
  await modal.open({ onOk, onCancel })
  const first = modal.handleOk()
  expect(modal.okLoading).toBe(false)
  await modal.handleOk()
  expect(await modal.close()).toBe(false)
  expect(onCancel).not.toHaveBeenCalled()
  validation.resolve(false)
  await first
  expect(onOk).toHaveBeenCalledOnce()
  expect(await modal.handleCancel()).toBe(false)
  expect(await modal.handleOk()).toBe(false)
  expect(await modal.handleOk()).toBe(true)
  expect(await modal.close()).toBe(false)
})

it('动态工作流只检查可编辑必填项，允许 false，显式清空需要修正', async () => {
  const values = ref({
    flag: false,
    labels: ['A'],
  })
  const app = createApp({
    ...WorkflowFields,
    render: () => null,
  }, {
    fields: ['flag', 'labels', 'readonly'].map(code => ({ code })),
    required: ['flag', 'labels', 'readonly'],
    editable: ['flag', 'labels'],
    values: values.value,
    saved: {},
    uploading: '',
    attachmentNames: {},
    disabled: false,
  })
  const fields = app.mount(document.createElement('div'))
  cleanups.push(() => app.unmount())
  expect(fields.validate()).toBe(true)
  values.value.labels = []
  expect(fields.validate()).toBe(false)
  values.value.labels = ['B']
  expect(fields.validate()).toBe(true)
})
