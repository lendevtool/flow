// @vitest-environment jsdom
import { afterEach, expect, it, vi } from 'vitest'
import { createApp, h, nextTick, ref } from 'vue'
import { deliveryStatusTag } from '@/views/pms/notification-group/deliveryPresentation'
import { statusLabel } from '@/views/workbench/product-center/lifecycle-model'
import api from '@/views/workbench/workflow/api'
import WorkflowFields from '@/views/workbench/workflow/WorkflowFields.vue'
import WorkflowPage from '@/views/workbench/workflow/WorkflowPage.vue'

afterEach(() => vi.restoreAllMocks())

it('未知状态使用可读的中性提示', () => {
  expect(statusLabel('EXPERIMENTAL')).toBe('状态待确认')
  expect(statusLabel(null)).toBe('—')
  const root = document.createElement('div')
  const app = createApp({
    render: () => deliveryStatusTag('EXPERIMENTAL'),
  })
  app.mount(root)
  try {
    expect(root.textContent).toContain('状态待确认')
  }
  finally { app.unmount() }
})

it('同一字段同时预览与编辑时，焦点落在编辑器，三个选择控件均关联标签和实时错误', async () => {
  const root = document.body.appendChild(document.createElement('div'))
  const fields = ['BOOLEAN', 'ENUM', 'ENUM_MULTI'].map(dataType => ({
    code: dataType,
    config: { dataType, name: dataType },
  }))
  const required = fields.map(item => item.code)
  const values = ref<Record<string, unknown>>({})
  const editor = ref<InstanceType<typeof WorkflowFields>>()
  const app = createApp({
    render: () => h('div', [false, true].map(edit => h(WorkflowFields, {
      fields,
      saved: {},
      editable: edit
        ? required
        : [],
      required,
      values: values.value,
      uploading: '',
      attachmentNames: {},
      disabled: !edit,
      ref: edit ? editor : undefined,
    }))),
  })
  app.mount(root)
  try {
    expect(editor.value!.validate()).toBe(false)
    await nextTick()
    const controls = root.querySelectorAll('[role="combobox"]')
    expect(controls).toHaveLength(3)
    expect(document.activeElement).toBe(controls[0])
    const ids = [
      ...root.querySelectorAll('[id]'),
    ].map(node => node.id)
    expect(new Set(ids).size).toBe(ids.length)
    controls.forEach((node, index) => {
      expect(document.getElementById(node.getAttribute('aria-labelledby')!)?.textContent).toContain(required[index])
      expect(document.getElementById(node.getAttribute('aria-describedby')!)?.textContent).toContain('此为必填项')
      expect(node.getAttribute('aria-invalid')).toBe('true')
    })
    values.value = {
      BOOLEAN: false,
      ENUM: 'A',
      ENUM_MULTI: ['B'],
    }
    await nextTick()
    expect(editor.value!.validate()).toBe(true)
    controls.forEach(node => expect(node.hasAttribute('aria-describedby')).toBe(false))
  }
  finally {
    app.unmount()
    root.remove()
  }
})

it('同名同大小附件按序号独立重试和移除，结果不明时不重发', async () => {
  vi.spyOn(api, 'history').mockResolvedValue({
    data: { pageData: [], total: 0 },
  })
  const upload = vi.spyOn(api, 'upload').mockRejectedValue({ code: 400 })
  const detail = {
    instance: { id: 1, version: 1 },
    values: {},
    definition: {
      fields: [
        {
          code: 'files',
          config: { name: '合同' },
        },
      ],
      nodes: [],
    },
    tasks: [
      { id: 2, todoId: 10, canSubmit: true },
    ],
  }
  const app = createApp({
    ...WorkflowPage,
    render: () => null,
  }, { mode: 'task', detail })
  app.mount(document.createElement('div'))
  try {
    const state = app._instance!.setupState
    state.upload('files', [
      new File(['a'], 'a.txt'),
      new File(['b'], 'a.txt'),
    ])
    await vi.waitFor(() => expect(state.uploading).toBe(''))
    expect(state.uploads.map(state.uploadLabel)).toEqual(['#1 · 合同 · a.txt · 1 B', '#2 · 合同 · a.txt · 1 B'])
    state.removeUpload(1)
    const second = state.uploads[0]
    expect(state.uploadLabel(second)).toContain('#2')
    upload.mockRejectedValueOnce({ code: 'ERR_NETWORK' })
    await state.sendFiles([second])
    await state.sendFiles([second])
    expect(upload).toHaveBeenCalledTimes(3)
    expect(second.status).toBe('unknown')
  }
  finally { app.unmount() }
})
