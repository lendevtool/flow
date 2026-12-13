export type ProductStatus = 'PENDING_LIST' | 'LISTED' | 'DELISTED'
export type OperationKind = 'REPRICE' | 'DELIST'
export type FieldType = 'TEXT' | 'DECIMAL' | 'INTEGER' | 'DATE' | 'DATETIME' | 'BOOLEAN' | 'ENUM' | 'ENUM_MULTI' | 'ATTACHMENT' | 'SKU' | 'PRICE'
export interface FileRef { documentId: string, versionId: string, name?: string }
export type Value = string | number | boolean | string[] | FileRef[] | null
export type Values = Record<string, Value>
export interface SkuDraft { key: string, code: string, specification: string, unit: string }
export interface PriceDraft { skuKey: string, priceType: string, currency: string, amount: string }
export interface RecordChanges {
  skus?: SkuDraft[]
  prices?: PriceDraft[]
  packaging?: Record<string, string>
}
export interface ProductSummary {
  id: string
  code: string
  name: string
  category: string | null
  brand: string | null
  unit: string | null
  status: ProductStatus
  updatedAt: string | null
  progress: string | null
}
export interface ProductWrite {
  requestKey: string
  name: string
  category?: string
  brand?: string
  unit?: string
}
export interface NodeIdentity { key: string, parentKey?: string | null, title: string }
export interface LifecycleNode extends NodeIdentity {
  status: string
  kind: string
  operationKind?: OperationKind | null
  currentRoleNames?: string[]
}
export interface LifecycleStep { key: string, title: string, roleCode: string | null, status: string, roleName?: string | null }
export interface LifecycleTask { id?: string, todoId: string, version: number, rejectTargets: string[] }
export interface LifecycleField {
  code: string
  label: string
  value: Value
  editable: boolean
  required: boolean
  type: FieldType
  options?: { code: string, name: string }[]
}
export interface LifecycleHistory {
  nodeKey: string | null
  targetNodeKey: string | null
  stepTitle?: string | null
  roleName?: string | null
  type: string
  actorName: string | null
  reason: string | null
  opinion: string | null
  createdAt: string
}
export interface OperationSummary {
  id: string
  nodeKey: string
  title: string
  status: string
  reason: string | null
  skuId: string | null
  startedAt: string | null
  currentRoleName?: string | null
}
export interface LifecycleView {
  product: ProductSummary
  nodes: LifecycleNode[]
  selectedNodeKey: string | null
  steps: LifecycleStep[]
  fields: LifecycleField[]
  task: LifecycleTask | null
  flowInstanceId: string | null
  flowVersion?: number | null
  history: LifecycleHistory[]
  operations: OperationSummary[]
  canStartOperation: boolean
  operationKind?: OperationKind | null
  canCancel: boolean
  canRecall: boolean
  blockReason?: string | null
  records?: RecordChanges
  recordChanges?: RecordChanges
  recordPermissions?: (keyof RecordChanges)[]
}
export interface Sku { id: string, code: string, specification?: string | null, unit?: string | null, status?: string, availableForReprice?: boolean, prices?: { priceType: string, currency: string, amount: string, validTo?: string | null }[] }
export interface Submission {
  requestKey: string
  version: number
  todoId: string
  opinion?: string
  fields?: Values
  recordChanges?: RecordChanges
}
export interface FlowAction {
  requestKey: string
  version: number
  todoId?: string
  targetNodeKey?: string
  reason?: string
}
export interface StartOperation { requestKey: string, actionCode: string, skuId?: string, reason: string, confirmed?: boolean, fields: Values }
export interface FieldPermission {
  visibleFields: string[]
  editableFields: string[]
  requiredFields: string[]
}
export interface ConfigStep extends FieldPermission { key: string, title: string, roleCode: string }
export interface ConfigNode extends NodeIdentity { parentKey: string | null, order: number, steps: ConfigStep[] }
export interface ConfigOperation {
  key: string
  title: string
  order: number
  enabled: boolean
  kind: OperationKind
  steps: ConfigStep[]
}
export interface ConfigWrite {
  code: string
  name: string
  version?: number
  nodes: ConfigNode[]
  operations: ConfigOperation[]
}
export type ConfigStatus = 'DRAFT' | 'PUBLISHED' | 'RETIRED'
export interface ConfigSummary { id: string, code: string, name: string, revision: number, version: number, status: ConfigStatus }
export interface ConfigDetail extends Omit<ConfigWrite, 'version'>, ConfigSummary {}
export type FieldChoice = Pick<LifecycleField, 'code' | 'label' | 'type' | 'options'>
export interface RoleChoice { code: string, name: string }

export const productStatusLabels: Record<ProductStatus, string> = { PENDING_LIST: '待上架', LISTED: '已上架', DELISTED: '已下架' }
export const workflowStatusLabels: Record<string, string> = {
  NOT_STARTED: '待开始',
  READY: '可发起',
  PENDING: '待开始',
  RUNNING: '办理中',
  UNAVAILABLE: '暂不可办',
  TODO: '待开始',
  WAITING: '待开始',
  WAITING_ASSIGNMENT: '待分派',
  ACTIVE: '办理中',
  IN_PROGRESS: '办理中',
  DONE: '已完成',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
  RETURNED: '待补正',
  RECALLED: '已收回',
  WITHDRAWN: '已收回',
  WAITING_APPROVAL: '审批中',
  PENDING_EFFECT: '待生效',
  AVAILABLE: '可发起',
  BLOCKED: '暂不可办',
  APPLIED: '已生效',
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  RETIRED: '已退役',
  STARTED: '已发起',
  ADVANCED: '已推进',
  APPROVED: '已通过',
  ASSIGNED: '已分派',
}

export function statusLabel(status: string | null | undefined) {
  return status
    ? workflowStatusLabels[status] ?? productStatusLabels[status as ProductStatus] ?? '状态待确认'
    : '—'
}

export function historyStepDetails(record: Pick<LifecycleHistory, 'nodeKey' | 'stepTitle' | 'roleName'>, steps: readonly LifecycleStep[]) {
  const step = record.stepTitle === undefined || record.roleName === undefined
    ? steps.find(step => step.key === record.nodeKey)
    : undefined
  return {
    stepTitle: record.stepTitle === undefined
      ? step?.title ?? null
      : record.stepTitle,
    roleName: record.roleName === undefined
      ? step?.roleName ?? null
      : record.roleName,
  }
}

export function arrangeLifecycle<T extends NodeIdentity>(nodes: readonly T[]): { node: T, depth: 0 | 1 }[] {
  return nodes.filter(node => !node.parentKey).flatMap(node => [
    { node, depth: 0 as const },
    ...nodes.filter(child => child.parentKey === node.key).map(child => ({ node: child, depth: 1 as const })),
  ])
}

export function fieldPatch(previous: Values, edited: Values, allowed: readonly string[]): Values {
  return Object.fromEntries(allowed
    .filter(key => Object.hasOwn(edited, key) && JSON.stringify(edited[key]) !== JSON.stringify(previous[key]))
    .map(key => [key, edited[key]]))
}

const fieldPermissions = ['visibleFields', 'editableFields', 'requiredFields'] as const
export function updatePermission(step: FieldPermission, field: string, permission: keyof FieldPermission, checked: boolean) {
  const boundary = fieldPermissions.indexOf(permission)
  fieldPermissions.forEach((key, index) => {
    if (checked && index <= boundary && !step[key].includes(field))
      step[key].push(field)
    else if (!checked && index >= boundary)
      step[key] = step[key].filter(code => code !== field)
  })
}

export function orderedSiblings<T extends { key: string, order: number }>(rows: readonly T[], key: string, direction: -1 | 1) {
  const sorted = [...rows].sort((left, right) => left.order - right.order)
  const from = sorted.findIndex(row => row.key === key)
  const to = from + direction
  if (from >= 0 && to >= 0 && to < sorted.length) {
    const [item] = sorted.splice(from, 1)
    sorted.splice(to, 0, item)
  }
  return renumberSiblings(sorted)
}

function renumberSiblings<T extends { order: number }>(rows: readonly T[]) {
  return rows.map((row, index) => ({ ...row, order: index + 1 }))
}

function removeSibling<T extends { key: string, order: number }>(rows: readonly T[], key: string) {
  const sorted = [...rows].sort((left, right) => left.order - right.order)
  const index = sorted.findIndex(row => row.key === key)
  sorted.splice(index, 1)
  return {
    rows: renumberSiblings(sorted),
    selectedKey: (sorted[index] ?? sorted.at(-1))?.key,
  }
}

export function removeConfigNode({ nodes, operations }: Pick<ConfigDetail, 'nodes' | 'operations'>, key: string) {
  if (operations.some(operation => operation.key === key)) {
    const remaining = removeSibling(operations, key)
    return { nodes, operations: remaining.rows, selectedKey: remaining.selectedKey }
  }

  const node = nodes.find(node => node.key === key)
  if (!node)
    return
  const remaining = nodes.filter(node => node.key !== key && node.parentKey !== key)
  if (!remaining.length)
    return
  const siblings = removeSibling(nodes.filter(other => other.parentKey === node.parentKey), key)
  return {
    nodes: [
      ...remaining.filter(other => other.parentKey !== node.parentKey),
      ...siblings.rows,
    ],
    operations,
    selectedKey: siblings.selectedKey ?? node.parentKey ?? undefined,
  }
}

export function removeConfigStep(steps: ConfigStep[], key: string) {
  const index = steps.findIndex(step => step.key === key)
  if (steps.length <= 2 || index === -1)
    return
  const remaining = steps.filter(step => step.key !== key)
  return { steps: remaining, selectedStepKey: (remaining[index] ?? remaining.at(-1))?.key }
}

export function operationKind(node: LifecycleNode | undefined): OperationKind | undefined {
  const kind = node?.operationKind ?? node?.kind
  return kind === 'REPRICE' || kind === 'DELIST'
    ? kind
    : undefined
}
