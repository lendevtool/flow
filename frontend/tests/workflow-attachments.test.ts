// @vitest-environment jsdom

import type { History } from '@/views/workbench/workflow/api'
import { AxiosHeaders } from 'axios'
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import * as blob from '@/utils/downloadBlob'
import api from '@/views/workbench/workflow/api'
import WorkflowHistory from '@/views/workbench/workflow/WorkflowHistory.vue'

afterEach(() => vi.restoreAllMocks())

function event(id: number, versionId: string, name: string): History {
  return {
    id,
    type: 'ADVANCED',
    nodeKey: 'request',
    targetNodeKey: null,
    actorName: '经办员',
    stepTitle: '提交合同',
    roleName: '经办角色',
    identity: 'PRIMARY',
    reason: null,
    opinion: null,
    createdAt: '2026-12-13T09:00:00',
    attachments: {
      contract: [
        {
          documentId: String(id),
          versionId,
        },
      ],
    },
    attachmentNames: { [versionId]: name },
  }
}

function mount(records: History[]) {
  const root = document.createElement('div')
  const app = createApp(WorkflowHistory, {
    records,
    fields: [
      {
        code: 'contract',
        config: { name: '业务附件' },
      },
    ],
    names: { request: '流转起点' },
    page: 1,
    total: records.length,
    instanceId: 37,
  })
  app.mount(root)
  return { root, app }
}

function response(data: Blob) {
  return {
    data,
    status: 200,
    statusText: 'OK',
    headers: {},
    config: {
      headers: new AxiosHeaders(),
    },
  }
}

it('换件后各审批记录按快照下载，保留长整数版本号、原文件名和实际办理步骤', async () => {
  const old = event(1, '9007199254740993', '原件.txt')
  const current = event(2, '9007199254740994', '更新.txt')
  const data = new Blob(['old'])
  const read = vi.spyOn(api, 'download').mockResolvedValue(response(data))
  const save = vi.spyOn(blob, 'downloadBlob').mockImplementation(() => {})
  const { root, app } = mount([current, old])
  try {
    expect(root.textContent).toContain('提交合同')
    expect(root.textContent).toContain('经办角色')
    expect(root.textContent).toContain('业务附件')
    const buttons = root.querySelectorAll('button')
    expect(buttons).toHaveLength(2)
    expect(buttons[1].getAttribute('aria-label')).toContain('原件.txt')
    buttons[1].click()
    buttons[1].click()
    await nextTick()
    expect(read).toHaveBeenCalledExactlyOnceWith(37, old.attachments.contract[0])
    expect(save).toHaveBeenCalledExactlyOnceWith(data, '原件.txt')
    buttons[0].click()
    await nextTick()
    expect(read).toHaveBeenLastCalledWith(37, current.attachments.contract[0])
    expect(save).toHaveBeenLastCalledWith(data, '更新.txt')
  }
  finally {
    app.unmount()
  }
})

it('历史附件下载失败保留记录，重试仍指向同一版本', async () => {
  const row = event(3, '88', '同名.txt')
  const read = vi.spyOn(api, 'download').mockRejectedValueOnce({ code: 404 }).mockResolvedValueOnce(response(new Blob()))
  const save = vi.spyOn(blob, 'downloadBlob').mockImplementation(() => {})
  const { root, app } = mount([
    row,
    event(4, '89', '同名.txt'),
  ])
  try {
    root.querySelector('button')!.click()
    await nextTick()
    await nextTick()
    expect(root.querySelector('[role="alert"]')?.textContent).toContain('下载失败')
    expect(save).not.toHaveBeenCalled()
    const retry = root.querySelector('button')!
    expect(retry.getAttribute('aria-label')).toContain('重试下载「同名.txt」版本 ID 88')
    retry.click()
    await nextTick()
    await nextTick()
    expect(read).toHaveBeenCalledTimes(2)
    expect(read).toHaveBeenLastCalledWith(37, row.attachments.contract[0])
    expect(save).toHaveBeenCalledOnce()
    expect(root.querySelector('[role="alert"]')).toBeNull()
  }
  finally {
    app.unmount()
  }
})

it('没有可见附件引用时不从文件名映射推断文件或生成下载入口', () => {
  const row = event(1, '11', '不应显示.txt')
  const { root, app } = mount([
    { ...row, attachments: {}, stepTitle: null },
  ])
  try {
    expect(root.textContent).toContain('流转起点')
    expect(root.textContent).not.toContain('不应显示.txt')
    expect(root.querySelector('button')).toBeNull()
  }
  finally {
    app.unmount()
  }
})
