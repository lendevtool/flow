// @vitest-environment jsdom

import { expect, it, vi } from 'vitest'
import { createApp } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { setupStore, useUserStore } from '@/store'
import api from '@/views/business/document-generation/api'
import DocumentGeneration from '@/views/business/document-generation/index.vue'

it('仅有查看权限时可选模板查看说明，不加载输入表单', async () => {
  const templates = vi.spyOn(api, 'templates').mockResolvedValue({
    data: [
      {
        id: '1',
        code: 'fields',
        name: '基础字段',
        description: '模板只读示例',
        enabled: true,
        currentVersionId: '2',
      },
    ],
  })
  const current = vi.spyOn(api, 'currentTemplate').mockRejectedValue(new Error('unexpected request'))
  const root = document.createElement('div')
  document.body.append(root)
  const app = createApp(DocumentGeneration)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'DocumentGenerationView', component: DocumentGeneration },
    ],
  })
  setupStore(app)
  useUserStore().setUser({
    id: 2,
    currentRole: { code: 'VIEWER' },
  })
  await router.push('/')
  app.use(router)
  const scrollTo = HTMLElement.prototype.scrollTo
  try {
    HTMLElement.prototype.scrollTo = vi.fn()
    vi.stubGlobal('matchMedia', () => ({ matches: false }))
    app.mount(root)
    await vi.waitFor(() => expect(root.textContent).toContain('可用模板'))
    expect(root.textContent).toContain('生成记录')
    expect(root.textContent).not.toContain('模板管理')
    const selection = root.querySelector<HTMLElement>('.docgen-input .n-base-selection')!
    selection.click()
    await vi.waitFor(() => expect(selection.className).toContain('active'))
    selection.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
    await vi.waitFor(() => expect(root.textContent).toContain('模板只读示例'))
    expect(current).not.toHaveBeenCalled()
    expect(document.body.textContent).not.toContain('编辑输入')
    expect(document.body.textContent).not.toContain('载入样例')
  }
  finally {
    app.unmount()
    root.remove()
    HTMLElement.prototype.scrollTo = scrollTo
    vi.unstubAllGlobals()
    templates.mockRestore()
    current.mockRestore()
  }
})
