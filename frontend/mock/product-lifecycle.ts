import type { ConfigDetail, ConfigNode, ConfigOperation, ConfigStep, ConfigWrite, FieldChoice, LifecycleHistory, LifecycleView, OperationSummary, ProductSummary, RecordChanges, Values } from '../src/views/workbench/product-center/lifecycle-model'
import type { ProductDetail } from '../src/views/workbench/product-center/model'
import { at, checkVersion, route, text } from './admin/common.ts'
import { mockTime } from './fixtures.ts'
import { MockError, object, workflowPage } from './protocol.ts'

interface Products {
  rows: () => ProductDetail[]
  get: (id: string | number) => ProductDetail
  create: (values: Omit<ProductDetail, 'id'>) => ProductDetail
}
interface Approval {
  step: number
  version: number
  cancelled?: boolean
  values: Values
  history: LifecycleView['history']
}
interface Operation extends OperationSummary {
  approval: Approval
  definition: ConfigOperation
}
const configPath = '/workbench/product-lifecycle-definitions'
const productsPath = '/workbench/products'
const launchFlowOffset = 910000
const operationFlowOffset = 940000
const roles = [
  { code: 'PCL_OPERATOR', name: '商品运营' },
  { code: 'PCL_QUALITY', name: '质控专员' },
  { code: 'PCL_FINANCE', name: '财务专员' },
  { code: 'PCL_OWNER', name: '商品负责人' },
]
const fieldChoices: FieldChoice[] = [
  { code: 'pcl_name', label: '商品名称', type: 'TEXT' },
  { code: 'pcl_category', label: '商品分类', type: 'TEXT' },
  { code: 'pcl_brand', label: '品牌', type: 'TEXT' },
  { code: 'pcl_unit', label: '计量单位', type: 'TEXT' },
  { code: 'pcl_package_type', label: '包装方式', type: 'TEXT' },
  { code: 'pcl_transport_conditions', label: '运输条件', type: 'TEXT' },
  { code: 'pcl_sku_code', label: '销售规格', type: 'TEXT' },
  { code: 'pcl_next_price', label: '新价格', type: 'DECIMAL' },
  { code: 'pcl_price_type', label: '价格类型', type: 'TEXT' },
  { code: 'pcl_currency', label: '币种', type: 'TEXT' },
  { code: 'pcl_reason', label: '申请原因', type: 'TEXT' },
]
function step(key: string, title: string, roleCode: string, visibleFields: string[], editableFields: string[] = [], requiredFields: string[] = []): ConfigStep {
  return {
    key,
    title,
    roleCode,
    visibleFields,
    editableFields,
    requiredFields,
  }
}
function initialConfig(): ConfigDetail {
  const basic = [
    'pcl_name',
    'pcl_category',
    'pcl_brand',
    'pcl_unit',
  ]
  const packaging = ['pcl_package_type', 'pcl_transport_conditions']
  const pricing = [
    'pcl_sku_code',
    'pcl_next_price',
    'pcl_price_type',
    'pcl_currency',
    'pcl_reason',
  ]
  return {
    id: '1',
    code: 'PRODUCT_LIFECYCLE',
    name: '商品生命周期',
    revision: 1,
    version: 0,
    status: 'PUBLISHED',
    nodes: [
      {
        key: 'prepare',
        parentKey: null,
        order: 1,
        title: '商品准备',
        steps: [],
      },
      {
        key: 'basic',
        parentKey: 'prepare',
        order: 1,
        title: '基础资料',
        steps: [
          step('basic_fill', '运营填报', roles[0].code, basic, basic, ['pcl_name']),
          step('basic_review', '资料复核', roles[3].code, basic),
        ],
      },
      {
        key: 'pack',
        parentKey: 'prepare',
        order: 2,
        title: '包装资料',
        steps: [
          step('pack_fill', '运营填报', roles[0].code, packaging, packaging),
          step('pack_quality', '质控审批', roles[1].code, packaging, ['pcl_transport_conditions']),
        ],
      },
      {
        key: 'pricing',
        parentKey: null,
        order: 2,
        title: '销售定价',
        steps: [
          step('pricing_fill', '定价填报', roles[0].code, pricing, pricing.slice(0, 4)),
          step('pricing_review', '定价审批', roles[2].code, pricing, ['pcl_next_price']),
        ],
      },
      {
        key: 'listing',
        parentKey: null,
        order: 3,
        title: '上架确认',
        steps: [
          step('listing_fill', '申请上架', roles[0].code, [
            ...basic,
            ...packaging,
          ]),
          step('listing_review', '上架确认审批', roles[3].code, [
            ...basic,
            ...packaging,
          ]),
        ],
      },
    ],
    operations: [
      {
        key: 'reprice',
        order: 1,
        enabled: true,
        kind: 'REPRICE',
        title: '修改定价',
        steps: [
          step('reprice_fill', '运营填报', roles[0].code, pricing, pricing.slice(1)),
          step('reprice_review', '财务审批', roles[2].code, pricing, ['pcl_next_price'], ['pcl_next_price']),
        ],
      },
      {
        key: 'delist',
        order: 2,
        enabled: true,
        kind: 'DELIST',
        title: '下架',
        steps: [
          step('delist_fill', '运营填报', roles[0].code, ['pcl_reason'], ['pcl_reason'], ['pcl_reason']),
          step('delist_review', '负责人审批', roles[3].code, ['pcl_reason']),
        ],
      },
    ],
  }
}

function byOrder<T extends { order: number }>(items: T[]) {
  return [...items].sort((a, b) => a.order - b.order)
}

function sequence(config: ConfigDetail) {
  const nodes = byOrder(config.nodes)
  return nodes.filter(node => node.parentKey == null)
    .flatMap(node => node.steps.length
      ? [node]
      : nodes.filter(child => child.parentKey === node.key))
    .flatMap(node => node.steps.map((entry, index) => ({ node, entry, index })))
}
function approval(): Approval {
  return {
    step: 0,
    version: 0,
    values: {},
    history: [],
  }
}

function roleName(step: ConfigStep) {
  return roles.find(role => role.code === step.roleCode)?.name ?? step.roleCode
}

function operationRole(row: Operation) {
  const current = row.definition.steps[row.approval.step]
  return row.status === 'WAITING_APPROVAL' && current
    ? roleName(current)
    : null
}

function flowId(product: ProductDetail, operation?: Operation) {
  return String(operation
    ? operationFlowOffset + Number(operation.id)
    : launchFlowOffset + product.id)
}

function record(current: Approval, step: ConfigStep, type: string, details: Partial<LifecycleHistory> = {}) {
  current.history.unshift({
    nodeKey: step.key,
    targetNodeKey: null,
    stepTitle: step.title,
    roleName: roleName(step),
    type,
    actorName: '演示用户',
    reason: null,
    opinion: null,
    createdAt: mockTime(),
    ...details,
  })
}

function stepValues(step: ConfigStep, fields: unknown): Values {
  const input = object(fields ?? {})
  const values: Values = {}
  for (const code of step.editableFields) {
    const value = input[code]
    if (value === null || typeof value === 'string' || typeof value === 'number')
      values[code] = value
  }
  return values
}

function applyPrice(product: ProductDetail, row: Operation, values: Values, now: string) {
  const skuId = Number(row.skuId)
  const amount = Number(values.pcl_next_price)
  const priceType = text(values.pcl_price_type).trim() || 'RETAIL'
  const currency = text(values.pcl_currency).trim() || 'CNY'
  if (!Number.isFinite(amount) || amount <= 0 || !product.records.skus.some(sku => sku.id === skuId))
    throw new MockError(400, '请选择有效的销售规格并填写大于零的价格')
  const prices = product.records.prices
  const valuesToSave = {
    skuId,
    priceType,
    currency,
    amount,
    effectiveDate: now.slice(0, 10),
  }
  const existing = prices.find(price => price.values.skuId === skuId && price.values.priceType === priceType && price.values.currency === currency)
  if (existing)
    existing.values = valuesToSave
  else
    prices.push({ id: Math.max(0, ...prices.map(price => price.id)) + 1, values: valuesToSave })
}

export function productLifecycleRoutes(products: Products) {
  const initial = initialConfig()
  const configs = new Map([
    [initial.id, initial],
  ])
  const launches = new Map<number, Approval>()
  const productConfigs = new Map<number, ConfigDetail>()
  const requests = new Map<string, ProductSummary>()
  const operations = new Map<number, Operation[]>()
  let nextConfig = 2
  let nextOperation = 1
  function config(id: string) {
    const item = configs.get(id)
    if (!item)
      throw new MockError(404, '配置不存在')
    return item
  }
  function published() {
    return [
      ...configs.values(),
    ].findLast(item => item.status === 'PUBLISHED') ?? initial
  }
  function launch(product: ProductDetail) {
    if (!launches.has(product.id))
      launches.set(product.id, approval())
    return launches.get(product.id)!
  }
  function summary(product: ProductDetail): ProductSummary {
    return {
      id: String(product.id),
      code: product.code,
      name: product.name,
      category: product.category,
      brand: product.brand,
      unit: product.unit,
      status: product.status === 'ENABLED'
        ? 'LISTED'
        : product.status === 'DISABLED'
          ? 'DELISTED'
          : 'PENDING_LIST',
      updatedAt: product.updatedAt,
      progress: progress(product),
    }
  }
  function progress(product: ProductDetail) {
    if (product.status === 'DRAFT') {
      const current = launch(product)
      if (current.cancelled)
        return '首发已取消'
      const active = sequence(productConfigs.get(product.id) ?? initial)[current.step]
      return active
        ? [
            active.node.title,
            active.entry.title,
            roleName(active.entry),
          ].join(' · ')
        : '已完成'
    }
    if (product.status === 'DISABLED')
      return '运维已结束'
    const active = operations.get(product.id)?.find(item => item.status === 'WAITING_APPROVAL')
    return active
      ? [
          active.title,
          '运维中',
          operationRole(active),
        ].filter(Boolean).join(' · ')
      : '运维'
  }
  function operationView(operation: Operation): OperationSummary {
    const { approval: _, definition: __, ...row } = operation
    return {
      ...row,
      currentRoleName: operationRole(operation),
    }
  }
  function getOperation(product: ProductDetail, id: string | null) {
    return (operations.get(product.id) ?? []).find(item => item.id === id)
  }
  function createOperation(product: ProductDetail, definition: ConfigOperation, reason: string, skuId: string | null, fields: unknown, startedAt = mockTime()) {
    const [fill, review] = definition.steps
    if (!fill || !review)
      throw new MockError(409, '运维节点至少需要填报和审批两个步骤')
    const sku = product.records.skus.find(item => String(item.id) === skuId)
    const current = approval()
    current.step = 1
    current.values = {
      ...stepValues(fill, fields),
      pcl_reason: reason,
      pcl_sku_code: text(sku?.values.code) || null,
    }
    record(current, fill, 'ADVANCED', { createdAt: startedAt, targetNodeKey: review.key })
    const row: Operation = {
      id: String(nextOperation++),
      nodeKey: definition.key,
      approval: current,
      definition: structuredClone(definition),
      title: definition.title,
      status: 'WAITING_APPROVAL',
      reason,
      skuId,
      startedAt,
    }
    operations.set(product.id, [
      row,
      ...(operations.get(product.id) ?? []),
    ])
    return row
  }
  function skuRecords(product: ProductDetail) {
    return product.records.skus.map(row => ({
      id: String(row.id),
      code: String(row.values.code),
      specification: String(row.values.specification ?? ''),
      unit: String(row.values.unit ?? ''),
      prices: product.records.prices.filter(price => price.values.skuId === row.id).map(item => ({
        priceType: item.values.priceType,
        currency: item.values.currency,
        amount: String(item.values.amount),
        validTo: null,
      })),
    }))
  }
  function view(product: ProductDetail, requested: string | null, operationId: string | null): LifecycleView {
    const prod = summary(product)
    const model = productConfigs.get(product.id) ?? initial
    const plan = sequence(model)
    const current = launch(product)
    const launchStep = plan[current.step]
    const launchNode = launchStep?.node
    const operationHistory = operations.get(product.id) ?? []
    const pendingOperations = operationHistory.filter(item => item.status === 'WAITING_APPROVAL')
    const openOps = byOrder(published().operations).filter(item => item.enabled)
    const selectedOp = getOperation(product, operationId)
    const defaultOperation = prod.status === 'DELISTED'
      ? operationHistory.find(item => item.status === 'APPLIED' && item.definition.kind === 'DELIST')
      : pendingOperations[0]
    const selected = requested || selectedOp?.nodeKey || (prod.status === 'PENDING_LIST'
      ? launchNode?.key
      : defaultOperation?.nodeKey) || 'operations'
    const node = model.nodes.find(item => item.key === selected)
    const opConfig = openOps.find(item => item.key === selected)
    const matchingOperations = prod.status === 'DELISTED'
      ? operationHistory
      : pendingOperations
    const candidate = operationId
      ? selectedOp
      : matchingOperations.find(item => item.nodeKey === selected)
    const operation = candidate?.nodeKey === selected
      ? candidate
      : undefined
    const operationApproval = operation?.approval
    const lifecycleStatus = (entry: ConfigNode): string => {
      if (!entry.steps.length) {
        const children = model.nodes.filter(child => child.parentKey === entry.key)
        if (children.every(child => lifecycleStatus(child) === 'DONE'))
          return 'DONE'
        const active = children.find(child => child.key === launchNode?.key)
        return active
          ? lifecycleStatus(active)
          : 'NOT_STARTED'
      }
      if (prod.status !== 'PENDING_LIST' || plan.findLastIndex(item => item.node.key === entry.key) < current.step)
        return 'DONE'
      if (entry.key === launchNode?.key)
        return current.cancelled ? 'CANCELLED' : 'ACTIVE'
      return 'NOT_STARTED'
    }
    const nodes: LifecycleView['nodes'] = [
      ...byOrder(model.nodes).map(entry => ({
        key: entry.key,
        title: entry.title,
        parentKey: entry.parentKey,
        status: lifecycleStatus(entry),
        kind: entry.steps.length ? 'LAUNCH' : 'GROUP',
        currentRoleNames: launchStep && !current.cancelled && prod.status === 'PENDING_LIST' && (entry.key === launchNode?.key || entry.key === launchNode?.parentKey)
          ? [
              roleName(launchStep.entry),
            ]
          : [],
      })),
      {
        key: 'operations',
        title: '运维',
        parentKey: null,
        status: prod.status === 'PENDING_LIST'
          ? 'NOT_STARTED'
          : prod.status === 'DELISTED'
            ? 'DONE'
            : pendingOperations.length
              ? 'ACTIVE'
              : 'AVAILABLE',
        kind: 'GROUP',
        currentRoleNames: pendingOperations.flatMap(row => operationRole(row) ?? []),
      },
      ...openOps.map((entry) => {
        const pending = pendingOperations.find(item => item.nodeKey === entry.key)
        const role = pending
          ? operationRole(pending)
          : null
        const applied = product.status === 'DISABLED' && operationHistory.some(item => item.nodeKey === entry.key && item.status === 'APPLIED')
        let status = applied ? 'DONE' : 'NOT_STARTED'
        if (prod.status === 'LISTED')
          status = pending ? 'WAITING_APPROVAL' : 'AVAILABLE'
        return {
          key: entry.key,
          parentKey: 'operations',
          title: entry.title,
          kind: entry.kind,
          status,
          currentRoleNames: role
            ? [role]
            : [],
        }
      }),
    ]
    const definition = operation?.definition ?? opConfig
    const steps = definition?.steps ?? node?.steps ?? []
    const approved = operationApproval?.step ?? (node
      ? Math.max(0, prod.status === 'PENDING_LIST'
          ? current.step - plan.findIndex(item => item.node.key === node.key)
          : steps.length)
      : 0)
    const callable = Boolean((prod.status === 'PENDING_LIST' && !current.cancelled && launchNode && node?.key === launchNode.key) || operation?.status === 'WAITING_APPROVAL')
    const cancelled = operationApproval?.cancelled || (node?.key === launchNode?.key && current.cancelled)
    const stepStatus = callable
      ? 'ACTIVE'
      : cancelled ? 'CANCELLED' : 'NOT_STARTED'
    const stepInfo = steps[Math.min(approved, steps.length - 1)]
    const canStartOperation = Boolean(prod.status === 'LISTED' && opConfig && !operation && !operationHistory.some(item => item.status === 'WAITING_APPROVAL'))
    const values = operationApproval?.values ?? {
      pcl_name: product.name,
      pcl_brand: product.brand,
      pcl_category: product.category,
      pcl_unit: product.unit,
      pcl_package_type: product.packaging.packagingType,
      pcl_transport_conditions: product.packaging.transportConditions,
      ...current.values,
    }
    const flowInstanceId = operation
      ? flowId(product, operation)
      : node
        ? flowId(product)
        : null
    return {
      product: prod,
      nodes,
      selectedNodeKey: selected,
      steps: steps.map((entry, i) => ({
        key: entry.key,
        title: entry.title,
        roleCode: entry.roleCode,
        roleName: roleName(entry),
        status: i < approved
          ? 'DONE'
          : i === approved
            ? stepStatus
            : 'NOT_STARTED',
      })),
      fields: (stepInfo?.visibleFields ?? []).flatMap((code) => {
        const field = fieldChoices.find(item => item.code === code)
        return field
          ? [
              {
                ...field,
                value: values[code] ?? null,
                editable: (callable || canStartOperation) && stepInfo.editableFields.includes(code),
                required: stepInfo.requiredFields.includes(code),
              },
            ]
          : []
      }),
      task: callable
        ? {
            todoId: flowId(product, operation),
            version: operationApproval?.version ?? current.version,
            rejectTargets: approved > 0 && steps[0]
              ? [steps[0].key]
              : [],
          }
        : null,
      flowInstanceId,
      flowVersion: operationApproval?.version ?? current.version,
      history: operationApproval?.history ?? current.history.filter(entry => steps.some(step => step.key === entry.nodeKey)),
      operations: operationHistory.filter(item => !opConfig || item.nodeKey === opConfig.key).map(operationView),
      canStartOperation,
      operationKind: definition?.kind,
      canCancel: callable,
      canRecall: callable && approved > 0,
      blockReason: opConfig && !operation && !canStartOperation && prod.status === 'LISTED'
        ? '本商品已有运维申请在途'
        : null,
      records: {
        skus: skuRecords(product).map(sku => ({
          key: sku.id,
          code: sku.code,
          specification: sku.specification,
          unit: sku.unit,
        })),
        prices: skuRecords(product).flatMap(sku => sku.prices.map(price => ({
          skuKey: sku.id,
          priceType: String(price.priceType),
          currency: String(price.currency),
          amount: price.amount,
        }))),
      },
      recordPermissions: callable && selected === 'pricing' && !operation
        ? ['skus', 'prices']
        : [],
    }
  }
  function overwrite(product: ProductDetail, changes: RecordChanges) {
    if (changes.skus) {
      product.records.skus = changes.skus.map((sku, i) => ({
        id: Number(sku.key) || i + 1,
        values: {
          code: sku.code,
          specification: sku.specification,
          unit: sku.unit,
          status: 'ENABLED',
        },
      }))
    }
    if (changes.prices) {
      product.records.prices = changes.prices.map((price, i) => ({
        id: i + 1,
        values: {
          skuId: Number(price.skuKey) || product.records.skus[0]?.id || 0,
          priceType: price.priceType,
          currency: price.currency,
          amount: Number(price.amount),
          effectiveDate: '2026-12-03',
        },
      }))
    }
  }
  function returnConfig(write: unknown) {
    return object(write) as unknown as ConfigWrite
  }

  const [reprice, delist] = initial.operations
  const charger = products.get(2)
  const chargerPrice = charger.records.prices[0].values
  createOperation(charger, reprice, '双 SKU 调价演示', String(chargerPrice.skuId), {
    pcl_next_price: '129.00',
    pcl_price_type: text(chargerPrice.priceType),
    pcl_currency: text(chargerPrice.currency),
  }, charger.updatedAt)
  const towel = products.get(4)
  const archived = createOperation(towel, delist, '商品停产，库存已清理', null, {}, mockTime(-2))
  archived.approval.step = delist.steps.length
  archived.approval.version++
  archived.status = 'APPLIED'
  record(archived.approval, delist.steps[1], 'COMPLETED', {
    createdAt: mockTime(-1),
    opinion: '同意下架',
  })

  return {
    summary,
    routes: [
      route('POST', productsPath, ({ body }) => {
        const name = text(body.name).trim()
        const key = text(body.requestKey)
        if (!name || !key)
          throw new MockError(400, '请输入商品名称')
        if (requests.has(key))
          return requests.get(key)
        const row = products.create({
          code: `P-${1001 + products.rows().length}`,
          name,
          category: text(body.category),
          brand: text(body.brand),
          unit: text(body.unit),
          version: 0,
          status: 'DRAFT',
          updatedAt: mockTime(),
          packaging: {
            weightGrams: null,
            dimensions: '',
            packagingType: '',
            transportConditions: '',
          },
          records: {
            codes: [],
            skus: [],
            prices: [],
            suppliers: [],
            inventory: [],
            channels: [],
            files: [],
          },
        })
        productConfigs.set(row.id, structuredClone(published()))
        const result = summary(row)
        requests.set(key, result)
        return result
      }),
      route('GET', at(`${productsPath}/:id/lifecycle`), ({ params, query }) => view(products.get(params[1]), query.get('nodeKey'), query.get('operationId'))),
      route('GET', at(`${productsPath}/:id/skus`), ({ params }) => skuRecords(products.get(params[1]))),
      route('POST', at(`${productsPath}/:id/lifecycle/actions/submit`), (request) => {
        const product = products.get(request.params[1])
        const operationId = request.query.get('operationId')
        const row = operationId
          ? getOperation(product, operationId)
          : operations.get(product.id)?.find(item => flowId(product, item) === request.body.todoId)
        const current = row?.approval ?? launch(product)
        checkVersion(request, current.version)
        if (request.body.todoId !== flowId(product, row) || (operationId && !row))
          throw new MockError(409, '当前流程待办已变化，请刷新后重试')
        const plan = sequence(productConfigs.get(product.id) ?? initial)
        const steps = row
          ? row.definition.steps
          : plan.map(item => item.entry)
        const active = steps[current.step]
        if (!active || current.cancelled || (row
          ? row.status !== 'WAITING_APPROVAL'
          : product.status !== 'DRAFT')) {
          throw new MockError(409, '流程已结束')
        }
        const values = {
          ...current.values,
          ...stepValues(active, request.body.fields),
        }
        const next = steps[current.step + 1]
        const now = mockTime()
        if (!next && row?.definition.kind === 'REPRICE')
          applyPrice(product, row, values, now)
        current.values = values
        record(current, active, next ? 'ADVANCED' : 'COMPLETED', {
          targetNodeKey: next?.key ?? null,
          opinion: text(request.body.opinion),
          createdAt: now,
        })
        current.version++
        current.step++
        if (row && current.step === row.definition.steps.length) {
          row.status = 'APPLIED'
          if (row.definition.kind === 'DELIST')
            product.status = 'DISABLED'
        }
        else if (!row) {
          if (request.body.recordChanges)
            overwrite(product, object(request.body.recordChanges) as RecordChanges)
          product.name = text(current.values.pcl_name, product.name)
          product.category = text(current.values.pcl_category, product.category)
          product.brand = text(current.values.pcl_brand, product.brand)
          product.unit = text(current.values.pcl_unit, product.unit)
          product.packaging.packagingType = text(current.values.pcl_package_type, product.packaging.packagingType)
          product.packaging.transportConditions = text(current.values.pcl_transport_conditions, product.packaging.transportConditions)
          if (current.step === plan.length)
            product.status = 'ENABLED'
        }
        product.updatedAt = now
        return view(product, row?.nodeKey ?? null, row?.id ?? null)
      }),
      route('POST', at(`${productsPath}/:id/operations`), ({ params, body }) => {
        const product = products.get(params[1])
        const selected = published().operations.find(item => item.key === body.actionCode && item.enabled)
        const history = operations.get(product.id) ?? []
        if (product.status !== 'ENABLED' || !selected || history.some(item => item.status === 'WAITING_APPROVAL'))
          throw new MockError(409, '当前商品不能发起此申请')
        if (selected.kind === 'DELIST' && body.confirmed !== true)
          throw new MockError(400, '请确认下架生效后不可恢复')
        const reason = text(body.reason).trim()
        if (!reason)
          throw new MockError(400, '请输入申请原因')
        const now = mockTime()
        const row = createOperation(product, selected, reason, text(body.skuId) || null, body.fields, now)
        product.updatedAt = now
        return operationView(row)
      }),
      route('POST', /^\/workflow\/instances\/((?:91|94)\d{4})\/actions\/(reject|cancel|recall)$/, (request) => {
        const [, id, action] = request.params
        const operationId = Number(id) - operationFlowOffset
        const product = operationId > 0
          ? products.rows().find(item => getOperation(item, String(operationId)))
          : products.get(Number(id) - launchFlowOffset)
        if (!product)
          throw new MockError(404, '流程不存在')
        const operation = getOperation(product, String(operationId))
        const current = operation?.approval ?? launch(product)
        checkVersion(request, current.version)
        const launchStep = sequence(productConfigs.get(product.id) ?? initial)[current.step]
        const steps = operation?.definition.steps ?? launchStep?.node.steps ?? []
        const stepIndex = operation
          ? current.step
          : launchStep?.index ?? 0
        const active = steps[stepIndex]
        if (!active || current.cancelled || (operation
          ? operation.status !== 'WAITING_APPROVAL'
          : product.status !== 'DRAFT')) {
          throw new MockError(409, '流程已结束')
        }
        const reason = text(request.body.reason).trim()
        if (action !== 'recall' && !reason)
          throw new MockError(400, '请输入办理原因')
        if (action === 'cancel') {
          current.cancelled = true
          if (operation)
            operation.status = 'CANCELLED'
          record(current, active, 'CANCELLED', { reason })
        }
        else {
          const target = action === 'reject'
            ? 0
            : stepIndex - 1
          if (!stepIndex || (action === 'reject' && (request.body.todoId !== id || request.body.targetNodeKey !== steps[target].key)))
            throw new MockError(409, '当前步骤无法执行该操作')
          current.step -= stepIndex - target
          record(current, active, action === 'reject'
            ? 'RETURNED'
            : 'RECALLED', { targetNodeKey: steps[target].key, reason: reason || null })
        }
        current.version++
        product.updatedAt = mockTime()
        return view(product, operation?.nodeKey ?? null, operation?.id ?? null)
      }),
      route('GET', configPath, ({ query }) => workflowPage([
        ...configs.values(),
      ].reverse(), query)),
      route('GET', `${configPath}/roles`, () => roles),
      route('GET', `${configPath}/fields`, () => fieldChoices),
      route('GET', at(`${configPath}/:id`), ({ params }) => config(params[1])),
      route('POST', configPath, ({ body }) => {
        const { code, name, nodes, operations } = returnConfig(body)
        const revision = [
          ...configs.values(),
        ].filter(item => item.code === code).length + 1
        const item: ConfigDetail = {
          id: String(nextConfig++),
          code,
          name,
          nodes,
          operations,
          revision,
          version: 0,
          status: 'DRAFT',
        }
        configs.set(item.id, item)
        return item
      }),
      route('PATCH', at(`${configPath}/:id`), (request) => {
        const item = config(request.params[1])
        checkVersion(request, item.version)
        const { name, nodes, operations } = returnConfig(request.body)
        if (item.status !== 'DRAFT')
          throw new MockError(409, '仅草稿可编辑')
        Object.assign(item, {
          name,
          nodes,
          operations,
          version: item.version + 1,
        })
        return item
      }),
      ...(['publish', 'retire'] as const).map(action => route('POST', at(`${configPath}/:id/${action}`), (request) => {
        const item = config(request.params[1])
        checkVersion(request, item.version)
        item.status = action === 'publish'
          ? 'PUBLISHED'
          : 'RETIRED'
        item.version++
        return item
      })),
    ],
  }
}
