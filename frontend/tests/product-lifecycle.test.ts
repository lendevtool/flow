import type { ConfigNode, ConfigOperation, ConfigStep } from '../src/views/workbench/product-center/lifecycle-model'
import { describe, expect, it } from 'vitest'
import { arrangeLifecycle, fieldPatch, historyStepDetails, orderedSiblings, removeConfigNode, removeConfigStep, updatePermission } from '../src/views/workbench/product-center/lifecycle-model'

function node(key: string, order: number, parentKey: string | null = null): ConfigNode {
  return {
    key,
    order,
    parentKey,
    title: key,
    steps: [],
  }
}

function step(key: string): ConfigStep {
  return {
    key,
    title: key,
    roleCode: 'REVIEWER',
    visibleFields: [],
    editableFields: [],
    requiredFields: [],
  }
}

function operation(key: string, order: number): ConfigOperation {
  return {
    key,
    order,
    title: key,
    enabled: true,
    kind: 'REPRICE',
    steps: [],
  }
}

describe('商品生命周期页面模型', () => {
  it('旧接口的审批记录用对应步骤补充名称和角色，保留记录中的实际值', () => {
    const steps = [
      {
        key: 'delist',
        title: '下架审批',
        roleCode: 'OWNER',
        roleName: '负责人',
        status: 'DONE',
      },
    ]
    expect(historyStepDetails({ nodeKey: 'delist' }, steps)).toEqual({ stepTitle: '下架审批', roleName: '负责人' })
    expect(historyStepDetails({ nodeKey: 'delist', stepTitle: '原审批步骤', roleName: null }, steps)).toEqual({ stepTitle: '原审批步骤', roleName: null })
    expect(historyStepDetails({ nodeKey: 'other' }, steps)).toEqual({ stepTitle: null, roleName: null })
  })

  it('按服务端顺序展示两级节点，只给子节点增加缩进', () => {
    expect(arrangeLifecycle([
      { key: 'pack', parentKey: 'prep', title: '包装' },
      { key: 'prep', parentKey: null, title: '商品准备' },
      { key: 'quality', parentKey: 'prep', title: '质检' },
      { key: 'operations', parentKey: null, title: '运维' },
      { key: 'down', parentKey: 'operations', title: '下架' },
      { key: 'price', parentKey: 'operations', title: '调价' },
    ]).map(({ node, depth }) => [node.key, depth])).toEqual([
      ['prep', 0],
      ['pack', 1],
      ['quality', 1],
      ['operations', 0],
      ['down', 1],
      ['price', 1],
    ])
  })

  it('仅提交当前步骤授权字段的改动，并保留显式清空', () => {
    expect(fieldPatch({ name: 'old', currency: 'CNY', value: '9.00' }, { name: null, currency: 'USD', value: '9.00' }, ['name', 'value']))
      .toEqual({ name: null })
  })

  it('字段必填隐含可编辑和可见，取消可见清除更高权限', () => {
    const step = { visibleFields: [], editableFields: [], requiredFields: [] }
    updatePermission(step, 'price', 'requiredFields', true)
    expect(step).toEqual({
      visibleFields: ['price'],
      editableFields: ['price'],
      requiredFields: ['price'],
    })
    updatePermission(step, 'price', 'visibleFields', false)
    expect(step).toEqual({ visibleFields: [], editableFields: [], requiredFields: [] })
  })

  it('移动同级节点时保持连续顺序，其他父节点不受影响', () => {
    const entries = [
      { key: 'a', order: 1 },
      { key: 'b', order: 2 },
    ]
    expect(orderedSiblings(entries, 'b', -1)).toEqual([
      { key: 'b', order: 1 },
      { key: 'a', order: 2 },
    ])
    expect(entries[0]).toEqual({ key: 'a', order: 1 })
  })

  it('删除首发分组时移除子节点，并按原顺序重排同级节点', () => {
    const nodes = [
      node('last', 3),
      node('group', 2),
      node('first', 1),
      node('child', 1, 'group'),
    ]
    const operations = [
      operation('reprice', 1),
    ]
    expect(removeConfigNode({ nodes, operations }, 'group')).toEqual({
      nodes: [
        node('first', 1),
        node('last', 2),
      ],
      operations,
      selectedKey: 'last',
    })
    expect(nodes).toHaveLength(4)
  })

  it('删除子节点时重排所在分组，删完后选中父节点', () => {
    const parent = node('parent', 1)
    const child = node('next', 1, 'parent')
    const config = {
      nodes: [
        parent,
        node('first', 1, 'parent'),
        node('next', 2, 'parent'),
      ],
      operations: [],
    }
    const result = removeConfigNode(config, 'first')
    expect(result).toEqual({
      nodes: [parent, child],
      operations: [],
      selectedKey: 'next',
    })
    expect(removeConfigNode(result!, 'next')?.selectedKey).toBe('parent')
    expect(removeConfigNode(config, 'parent')).toBeUndefined()
  })

  it('删除运维节点时只重排运维组，并允许删除最后一个运维节点', () => {
    const nodes = [
      node('launch', 1),
    ]
    const config = {
      nodes,
      operations: [
        operation('first', 1),
        operation('next', 2),
      ],
    }
    const result = removeConfigNode(config, 'first')
    expect(result).toEqual({
      nodes,
      operations: [
        operation('next', 1),
      ],
      selectedKey: 'next',
    })
    expect(removeConfigNode(result!, 'next')).toEqual({ nodes, operations: [], selectedKey: undefined })
  })

  it('删除当前步骤后选择相邻步骤，并保留最少两步', () => {
    const steps = [
      step('fill'),
      step('review'),
      step('last'),
    ]
    expect(removeConfigStep(steps, 'review')).toEqual({
      steps: [steps[0], steps[2]],
      selectedStepKey: 'last',
    })
    expect(removeConfigStep(steps, 'last')?.selectedStepKey).toBe('review')
    expect(removeConfigStep(steps.slice(0, 2), 'review')).toBeUndefined()
    expect(removeConfigStep(steps, 'missing')).toBeUndefined()
  })
})
