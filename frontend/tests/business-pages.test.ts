// @vitest-environment jsdom
import type { Generation } from '@/views/business/document-generation/api'
import { afterEach, expect, it, vi } from 'vitest'
import { effectScope } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import messages from '@/api/in-app-messages/api'
import { request } from '@/utils/http'
import { createGenerationPoll } from '@/views/business/document-generation/poll'
import { uploadPercentage } from '@/views/business/documents/api'
import institutions from '@/views/business/institutions/api'
import { institutionDraft, institutionWrite } from '@/views/business/institutions/model'
import { recoveryTarget } from '@/views/error-page/recovery'
import { useDashboard } from '@/views/home/dashboard'
import todo from '@/views/workbench/api'
import { entryFilters, snapshot, toQuery } from '@/views/workbench/todos/filters'
import workflow from '@/views/workbench/workflow/api'

afterEach(() => {
  vi.restoreAllMocks()
  vi.useRealTimers()
})

it('仅机构编辑的版本冲突使用内联提示，新增和启停仍由全局提示', async () => {
  const post = vi.spyOn(request, 'post').mockRejectedValue({ code: 409 })
  const put = vi.spyOn(request, 'put').mockRejectedValue({ code: 409 })
  const draft = institutionDraft(null)
  const data = institutionWrite(draft, 0)
  await expect(institutions.update(1, data)).rejects.toMatchObject({ code: 409 })
  expect(put).toHaveBeenCalledWith('/institutions/1', data, expect.objectContaining({
    silentCodes: [403, 11003, 409],
  }))
  await expect(institutions.status(1, false, 0)).rejects.toMatchObject({ code: 409 })
  expect(put).toHaveBeenLastCalledWith('/institutions/1/status', { enabled: false, version: 0 })
  await expect(institutions.create(institutionWrite(draft))).rejects.toMatchObject({ code: 409 })
  expect(post).toHaveBeenCalledWith('/institutions', institutionWrite(draft), expect.objectContaining({
    silentCodes: [403, 11003],
  }))
})

it('首页无权限不读取，全部权限复用流程请求，并发至多三个', async () => {
  const scope = effectScope()
  const home = scope.run(useDashboard)!
  const list = vi.spyOn(todo, 'list').mockResolvedValue({
    data: {
      records: [],
      total: 0,
      scopeCounts: { mine: 0, created: 0, done: 0, all: 0 },
    },
  })
  const calendar = vi.spyOn(todo, 'calendar').mockResolvedValue({ data: [] })
  const flows = vi.spyOn(workflow, 'list').mockRejectedValueOnce(new Error('offline')).mockResolvedValue({
    data: {
      pageData: [],
      total: 0,
      scopeCounts: {
        MINE: 4,
        STARTED: 0,
        APPROVED: 0,
        DONE: 0,
        ALL: 0,
      },
    },
  })
  const notifications = vi.spyOn(messages, 'list').mockResolvedValue({
    data: { items: [], nextBeforeId: null },
  })
  await home.refresh({
    todo: false,
    calendar: false,
    workflow: false,
    notifications: false,
  })
  for (const fn of [list, calendar, flows, notifications])
    expect(fn).not.toHaveBeenCalled()
  const ready = home.refresh({
    todo: true,
    calendar: true,
    workflow: true,
    notifications: true,
  })
  expect(list).toHaveBeenCalledTimes(2)
  expect(flows).toHaveBeenCalledTimes(1)
  expect(calendar).not.toHaveBeenCalled()
  expect(notifications).not.toHaveBeenCalled()
  expect(home.resources.mine.data.value).toBeUndefined()
  await ready
  expect(list.mock.calls.map(([p]) => p.status)).toEqual([undefined, 'TODAY', 'OVERDUE'])
  expect(calendar).toHaveBeenCalledOnce()
  expect(notifications).toHaveBeenCalledOnce()
  expect(home.resources.flows.status.value).toBe('error')
  await home.resources.flows.retry()
  expect(home.resources.flows.data.value?.scopeCounts.MINE).toBe(4)
  expect(list).toHaveBeenCalledTimes(3)
  scope.stop()
})

it('详情定位不进入筛选快照，日历未排期优先且专属选项不会泄漏', () => {
  const { filters, scope } = entryFilters({
    scope: 'created',
    status: 'TODAY',
    unscheduled: '1',
    includeCompleted: 'true',
    public1: ['3', '5'],
    personal2: 'x',
    todo: '8',
  })
  filters.dateRange = [null, '2026-12-31']
  const applied = snapshot(filters)
  filters.dimensionFilters.public1?.push('7')
  filters.dateRange[0] = '2027-01-01'
  expect(toQuery(applied, scope, true)).toMatchObject({
    scope: 'created',
    status: 'UNSCHEDULED',
    includeCompleted: true,
    public1: ['3', '5'],
    personal2: ['x'],
    fromDate: undefined,
    toDate: '2026-12-31',
  })
  filters.status = 'TODAY'
  expect(toQuery(filters, scope, true).includeCompleted).toBeUndefined()
  expect(entryFilters({
    status: ['TODAY'],
  }).filters.status).toBeNull()
  expect(entryFilters({ status: 'OVERDUE' }).filters.status).toBe('OVERDUE')
})

it('上传只在字节总数可靠时显示百分比，最后一个字节前不会显示 100%', () => {
  expect(uploadPercentage({ loaded: 1 })).toBeNull()
  expect(uploadPercentage({ loaded: 1, total: 0 })).toBeNull()
  expect(uploadPercentage({ loaded: 999, total: 1000 })).toBe(99)
  expect(uploadPercentage({ loaded: 1000, total: 1000 })).toBe(100)
})

function generation(status: Generation['status'], id = '1'): { data: Generation } {
  return {
    data: {
      status,
      id,
      templateId: 't',
      templateVersionId: 'v',
      versionNo: 1,
      templateName: 'test',
      createdAt: '',
      finishedAt: null,
      errorCode: null,
      hasInput: true,
      hasFile: status === 'SUCCEEDED',
    },
  }
}

it.each(['SUCCEEDED', 'FAILED'] as const)('生成轮询按 2、4、8 秒退避，%s 后停止', async (status) => {
  vi.useFakeTimers()
  const read = vi.fn().mockResolvedValueOnce(generation('RUNNING')).mockResolvedValueOnce(generation('RUNNING')).mockResolvedValue(generation(status))
  const finish = vi.fn()
  const poll = createGenerationPoll(read, finish)
  poll.setVisible(true)
  poll.setRecord()
  await vi.advanceTimersByTimeAsync(3000)
  expect(read).not.toHaveBeenCalled()
  poll.setRecord('1')
  await vi.advanceTimersByTimeAsync(13999)
  expect(read).toHaveBeenCalledTimes(2)
  await vi.advanceTimersByTimeAsync(150000)
  expect(read).toHaveBeenCalledTimes(3)
  expect(finish).toHaveBeenCalledExactlyOnceWith(generation(status).data)
})

it('连续失败三次或超时两分钟只暂停，手动刷新可恢复', async () => {
  vi.useFakeTimers()
  const read = vi.fn().mockRejectedValue(new Error('timeout'))
  const finish = vi.fn()
  const poll = createGenerationPoll(read, finish)
  poll.setVisible(true)
  poll.setRecord('1')
  await vi.advanceTimersByTimeAsync(16000)
  expect(read).toHaveBeenCalledTimes(3)
  expect(poll.paused.value).toBe(true)
  read.mockResolvedValue(generation('RUNNING'))
  await poll.refresh()
  expect(poll.paused.value).toBe(false)
  await vi.advanceTimersByTimeAsync(120000)
  expect(poll.paused.value).toBe(true)
  expect(finish).not.toHaveBeenCalled()
  expect(vi.getTimerCount()).toBe(0)
})

it('合并并发刷新，关闭时取消，在途旧结果不覆盖重开或新记录', async () => {
  vi.useFakeTimers()
  const late = Promise.withResolvers<{ data: Generation }>()
  const read = vi.fn().mockReturnValue(late.promise)
  const finish = vi.fn()
  const poll = createGenerationPoll(read, finish)
  poll.setVisible(true)
  poll.setRecord('1')
  await vi.advanceTimersByTimeAsync(2000)
  await poll.refresh()
  expect(read).toHaveBeenCalledOnce()
  poll.setVisible(false)
  expect(read.mock.calls[0][1].aborted).toBe(true)
  poll.setVisible(true)
  expect(read).toHaveBeenCalledTimes(2)
  poll.setRecord('2')
  late.resolve(generation('FAILED'))
  await vi.advanceTimersByTimeAsync(1)
  expect(finish).not.toHaveBeenCalled()
  poll.setRecord()
  await vi.advanceTimersByTimeAsync(15000)
  expect(read).toHaveBeenCalledTimes(2)
})

it('错误页只返回已知站内页面，拒绝外链和错误页循环', () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: ['403', '404', 'work'].map(name => ({ name, path: `/${name}`, component: {} })),
  })
  for (const target of [
    '//example.org',
    '/404?path=/work',
    '/403',
    '/\\host',
    ['/work'],
  ])
    expect(recoveryTarget(router, target)).toBeUndefined()
  expect(recoveryTarget(router, '/work?a=1#x')).toBe('/work?a=1#x')
})
