<template>
  <n-spin :show="loading">
    <n-alert v-if="loadError" type="error">
      {{ loadError }}
      <n-button text class="ml-8" @click="load">
        {{ t('重试') }}
      </n-button>
    </n-alert>
    <template v-else-if="view">
      <header class="workspace-heading">
        <div class="heading-name">
          <h2>{{ view.product.name }}</h2>
          <LifecycleStatus :status="view.product.status" :label="t(productStatusLabels[view.product.status] || view.product.status)" />
          <span class="workspace-code">{{ view.product.code }}</span>
        </div>
        <n-space :size="8">
          <n-button size="small" :loading="loading" :disabled="busy" @click="load">
            {{ t('刷新') }}
          </n-button>
          <n-button v-if="!readonly" size="small" :disabled="busy" @click="emit('preview', activeNode?.key, activeOperation)">
            {{ t('查看信息') }}
          </n-button>
        </n-space>
      </header>

      <div class="lifecycle-layout">
        <nav class="lifecycle-nav" :data-density="appStore.tableSize" :aria-label="t('业务节点')">
          <button
            v-for="{ node, depth } in tree" :key="node.key"
            class="nav-row" :class="{ child: depth === 1, selected: node.key === activeNode?.key }"
            type="button" :data-status="node.status" :aria-current="node.key === activeNode?.key ? 'page' : undefined" :disabled="busy"
            @click="select(node.key)"
          >
            <span class="nav-label">
              <i class="lifecycle-icon node-icon" :class="node.kind === 'GROUP' ? 'i-fe:folder' : 'i-fe:document'" aria-hidden="true" />
              <span>{{ node.title }}</span>
            </span>
            <LifecycleStatus :status="node.status" size="tiny" />
            <span v-if="node.currentRoleNames?.length" class="nav-role role-label">
              <i class="lifecycle-icon role-icon i-fe:users" aria-hidden="true" />
              <span>{{ node.currentRoleNames.join('、') }}</span>
            </span>
          </button>
        </nav>

        <div class="workspace-content">
          <div class="content-heading">
            <h3>{{ activeNode?.title || t('流程') }}</h3>
            <div v-if="headingStatus" class="heading-status">
              <LifecycleStatus :status="headingStatus" />
              <span v-if="headingRoleNames.length" class="role-label">
                <i class="lifecycle-icon role-icon i-fe:users" aria-hidden="true" />
                <span>{{ headingRoleNames.join('、') }}</span>
              </span>
            </div>
          </div>
          <ol v-if="view.steps.length" class="step-line" :aria-label="t('审批步骤')">
            <li v-for="(step, index) in view.steps" :key="step.key" class="step-item" :aria-current="step.status === 'ACTIVE' ? 'step' : undefined">
              <i v-if="index" class="lifecycle-icon step-arrow i-fe:arrow-right" aria-hidden="true" />
              <LifecycleStatus :status="step.status" :label="step.title">
                <span v-if="step.roleName || step.roleCode" class="role-label">
                  <i class="lifecycle-icon role-icon i-fe:users" aria-hidden="true" />
                  <span>{{ step.roleName || step.roleCode }}</span>
                </span>
                <span v-else>{{ t(statusLabel(step.status)) }}</span>
              </LifecycleStatus>
            </li>
          </ol>

          <n-alert v-if="message" :type="message.type" class="mb-10" closable @close="message = null">
            {{ message.text }}
          </n-alert>
          <n-alert v-if="!readonly && view.blockReason && !canStart" type="info" class="mb-10">
            {{ view.blockReason }}
          </n-alert>

          <form v-if="canStart && kind" class="workspace-form" @submit.prevent="startOperation">
            <n-form label-placement="left" label-align="left" :label-width="90" :disabled="busy">
              <n-form-item v-if="kind === 'REPRICE'" :label="t('销售规格')" required>
                <n-select v-model:value="skuId" clearable filterable :loading="loadingSkus" :options="skuChoices" :aria-label="t('销售规格')" @update:value="selectSku" />
              </n-form-item>
              <n-form-item v-if="currentPrice" :label="t('当前售价')">
                {{ currentPrice.amount }} {{ currentPrice.currency }}
              </n-form-item>
              <n-form-item :label="t(kind === 'DELIST' ? '下架原因' : '调价原因')" required>
                <n-input v-model:value="reason" :input-props="{ 'aria-label': t('申请原因') }" :maxlength="500" placeholder="" />
              </n-form-item>
              <n-form-item v-if="kind === 'DELIST'" :label="t('确认')">
                <n-checkbox v-model:checked="confirmed">
                  {{ t('我确认下架生效后不可恢复') }}
                </n-checkbox>
              </n-form-item>
            </n-form>
            <LifecycleFields v-if="operationFields.length" :fields="operationFields" :values="values" :disabled="busy" class="mb-12" @change="change" />
            <div class="button-bar">
              <n-button attr-type="submit" type="primary" :loading="busy" :disabled="!startValid">
                {{ t('提交审批') }}
              </n-button>
            </div>
          </form>

          <template v-else-if="view.fields.length || view.records || canHandle">
            <LifecycleFields :fields="view.fields" :values="values" :readonly="!canHandle" :disabled="busy" @change="change" @upload="uploadFile" @download="downloadFile" />
            <LifecycleRecords v-model="records" :sku-editable="canHandle && recordPermissions.includes('skus')" :price-editable="canHandle && recordPermissions.includes('prices')" :disabled="busy" />
          </template>

          <div v-if="groupChildren.length && !view.steps.length" class="section">
            <n-table :size="appStore.tableSize" :bordered="false">
              <thead><tr><th>{{ t('子节点') }}</th><th>{{ t('流程进度') }}</th></tr></thead>
              <tbody>
                <tr v-for="child in groupChildren" :key="child.key">
                  <td>
                    <n-button text type="primary" :disabled="busy" @click="select(child.key)">
                      {{ child.title }}
                    </n-button>
                  </td>
                  <td>
                    <div class="status-with-role">
                      <LifecycleStatus :status="child.status" size="tiny" />
                      <span v-if="child.currentRoleNames?.length">{{ child.currentRoleNames.join('、') }}</span>
                    </div>
                  </td>
                </tr>
              </tbody>
            </n-table>
          </div>

          <section v-if="historyRows.length" class="section">
            <h4>{{ t('审批记录') }}</h4>
            <div class="table-wrap">
              <n-table :size="appStore.tableSize" :bordered="false">
                <thead><tr><th>{{ t('步骤') }}</th><th>{{ t('办理角色') }}</th><th>{{ t('办理人') }}</th><th>{{ t('结果') }}</th><th>{{ t('时间') }}</th><th>{{ t('办理意见') }}</th></tr></thead>
                <tbody>
                  <tr v-for="(record, index) in historyRows" :key="index">
                    <td>{{ record.stepTitle || '—' }}</td><td>{{ record.roleName || '—' }}</td><td>{{ record.actorName || '—' }}</td>
                    <td><LifecycleStatus :status="record.type" size="tiny" /></td><td>{{ formatDateTime(record.createdAt) }}</td><td class="history-opinion">
                      {{ record.reason || record.opinion || '—' }}
                    </td>
                  </tr>
                </tbody>
              </n-table>
            </div>
          </section>

          <section v-if="view.operations.length" class="section">
            <h4>{{ t('运维申请') }}</h4>
            <div class="table-wrap">
              <n-table :size="appStore.tableSize" :bordered="false">
                <thead><tr><th>{{ t('业务节点') }}</th><th>{{ t('状态') }}</th><th>{{ t('申请原因') }}</th><th>{{ t('发起时间') }}</th></tr></thead>
                <tbody>
                  <tr v-for="operation in view.operations" :key="operation.id" :class="{ 'operation-selected': operation.id === activeOperation }">
                    <td>
                      <n-button text type="primary" :disabled="busy" @click="select(operation.nodeKey, operation.id)">
                        {{ operation.title }}
                      </n-button>
                    </td>
                    <td>
                      <div class="status-with-role">
                        <LifecycleStatus :status="operation.status" size="tiny" />
                        <span v-if="operation.currentRoleName">{{ operation.currentRoleName }}</span>
                      </div>
                    </td><td>{{ operation.reason || '—' }}</td><td>{{ operation.startedAt ? formatDateTime(operation.startedAt) : '—' }}</td>
                  </tr>
                </tbody>
              </n-table>
            </div>
          </section>

          <form v-if="canHandle" class="button-form" @submit.prevent="submit">
            <n-form label-placement="left" label-align="left" :label-width="90">
              <n-form-item :label="t('办理意见')">
                <n-input v-model:value="opinion" type="textarea" :autosize="{ minRows: 2, maxRows: 5 }" :disabled="busy" :input-props="{ 'aria-label': t('办理意见') }" :maxlength="500" placeholder="" />
              </n-form-item>
            </n-form>
            <div class="button-bar">
              <n-button v-if="view.task?.rejectTargets.length" type="error" secondary :disabled="busy" @click="openAction('reject')">
                {{ t('驳回补正') }}
              </n-button>
              <n-button attr-type="submit" type="primary" :loading="busy">
                {{ t(view.task?.rejectTargets.length ? '通过审批' : '提交并推进') }}
              </n-button>
            </div>
          </form>
          <div v-if="!readonly && !terminal && (view.canCancel || view.canRecall)" class="secondary-actions">
            <n-button v-if="view.canCancel" size="small" :disabled="busy" @click="openAction('cancel')">
              {{ t('取消流程') }}
            </n-button>
            <n-button v-if="view.canRecall" size="small" :disabled="busy" @click="openAction('recall')">
              {{ t('收回') }}
            </n-button>
          </div>
        </div>
      </div>
    </template>
  </n-spin>

  <n-modal v-if="pending" :show="true" preset="card" :title="t(actionTitles[pending])" :mask-closable="!busy" :closable="!busy" style="width: min(460px, calc(100vw - 24px))" @update:show="!$event && (pending = null)">
    <n-form label-placement="left" label-align="left" :label-width="92" @submit.prevent="confirmAction">
      <n-form-item v-if="pending === 'reject'" :label="t('目标节点')" required>
        <n-select v-model:value="target" :options="targetOptions" :aria-label="t('目标节点')" />
      </n-form-item>
      <n-form-item v-if="pending !== 'recall'" :label="t('原因')" required>
        <n-input v-model:value="actionReason" type="textarea" :input-props="{ 'aria-label': t('原因') }" :maxlength="500" />
      </n-form-item>
      <n-space justify="end">
        <n-button :disabled="busy" @click="pending = null">
          {{ t('取消') }}
        </n-button>
        <n-button attr-type="submit" type="primary" :loading="busy" :disabled="!actionValid">
          {{ t('确认') }}
        </n-button>
      </n-space>
    </n-form>
  </n-modal>
</template>

<script setup lang="ts">
import type { FileRef, FlowAction, LifecycleField, LifecycleView, RecordChanges, Sku, Value, Values } from './lifecycle-model'
import { useThemeVars } from 'naive-ui'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { t } from '@/i18n'
import { useAppStore } from '@/store'
import { formatDateTime } from '@/utils'
import { downloadBlob } from '@/utils/downloadBlob'
import { newWorkbenchKey, workbenchError } from '../model'
import { lifecycleApi } from './lifecycle-api'
import { arrangeLifecycle, fieldPatch, historyStepDetails, operationKind, productStatusLabels, statusLabel } from './lifecycle-model'
import LifecycleFields from './LifecycleFields.vue'
import LifecycleRecords from './LifecycleRecords.vue'
import LifecycleStatus from './LifecycleStatus.vue'

type WorkflowAction = 'reject' | 'cancel' | 'recall'
const props = defineProps<{ id: string, nodeKey?: string, operationId?: string, readonly?: boolean }>()
const emit = defineEmits<{ preview: [nodeKey?: string, operationId?: string] }>()
const theme = useThemeVars()
const appStore = useAppStore()
const actionTitles: Record<WorkflowAction, string> = { reject: '驳回补正', cancel: '取消流程', recall: '收回' }
const view = ref<LifecycleView | null>(null)
const historyRows = computed(() => view.value?.history.map(record => ({
  ...record,
  ...historyStepDetails(record, view.value?.steps ?? []),
})) ?? [])
const selection = ref<{ nodeKey?: string, operationId?: string }>({})
const values = ref<Values>({})
const records = ref<RecordChanges>({})
const initialValues = ref<Values>({})
const initialRecord = ref<RecordChanges>({})
const loading = ref(false)
const busy = ref(false)
const loadingSkus = ref(false)
const loadError = ref('')
const message = ref<{ type: 'success' | 'error', text: string } | null>(null)
const opinion = ref('')
const skuId = ref<string | null>(null)
const skus = ref<Sku[]>([])
const reason = ref('')
const confirmed = ref(false)
const pending = ref<WorkflowAction | null>(null)
const actionReason = ref('')
const target = ref<string | null>(null)
let latestLoad = 0
let requestKey = newWorkbenchKey()
let lastRequest = ''

const tree = computed(() => arrangeLifecycle(view.value?.nodes ?? []))
const activeNode = computed(() => view.value?.nodes.find(node => node.key === view.value?.selectedNodeKey))
const activeOperation = computed(() => selection.value.operationId)
const headingStatus = computed(() => view.value?.operations.find(row => row.id === activeOperation.value)?.status ?? activeNode.value?.status)
const headingRoleNames = computed(() => {
  if (view.value?.operationKind && view.value.flowInstanceId) {
    const step = view.value.steps.find(step => step.status === 'ACTIVE' || step.status === 'WAITING_ASSIGNMENT')
    const role = step?.roleName || step?.roleCode
    return role
      ? [role]
      : []
  }
  return activeNode.value?.currentRoleNames ?? []
})
const kind = computed(() => view.value?.operationKind ?? operationKind(activeNode.value))
const groupChildren = computed(() => (view.value?.nodes ?? []).filter(node => node.parentKey === activeNode.value?.key))
const terminal = computed(() => view.value?.product.status === 'DELISTED')
const canHandle = computed(() => !props.readonly && !terminal.value && Boolean(view.value?.task))
const canStart = computed(() => !props.readonly && !terminal.value && Boolean(view.value?.canStartOperation && !view.value.task && !activeOperation.value))
const recordPermissions = computed(() => view.value?.recordPermissions ?? [])
const startValid = computed(() => Boolean(reason.value.trim() && (kind.value === 'DELIST'
  ? confirmed.value
  : skuId.value && Number(values.value.pcl_next_price) > 0)))
const actionValid = computed(() => pending.value === 'recall' || Boolean(actionReason.value.trim() && (pending.value !== 'reject' || target.value)))
const skuChoices = computed(() => skus.value.filter(item => item.availableForReprice ?? (!item.status || item.status === 'ACTIVE')).map(sku => ({
  label: [sku.code, sku.specification].filter(Boolean).join(' · '),
  value: String(sku.id),
})))
const currentPrice = computed(() => skus.value.find(sku => String(sku.id) === skuId.value)?.prices?.find(price => !price.validTo && price.priceType === values.value.pcl_price_type && price.currency === values.value.pcl_currency))
const targetOptions = computed(() => (view.value?.task?.rejectTargets ?? []).map(code => ({
  value: code,
  label: stepTitle(code),
})))

const standardPriceFields: LifecycleField[] = [
  {
    code: 'pcl_price_type',
    label: t('价格类型'),
    value: 'RETAIL',
    type: 'TEXT',
    required: true,
    editable: true,
  },
  {
    code: 'pcl_currency',
    label: t('币种'),
    value: 'CNY',
    type: 'TEXT',
    required: true,
    editable: true,
  },
  {
    code: 'pcl_next_price',
    label: t('新价格'),
    value: null,
    type: 'DECIMAL',
    required: true,
    editable: true,
  },
]
const operationFields = computed(() => {
  const configured = (view.value?.fields ?? []).filter(field => field.code !== 'pcl_reason' && field.code !== 'pcl_sku_code')
  const seen = new Set(configured.map(field => field.code))
  return kind.value === 'REPRICE'
    ? [
        ...configured,
        ...standardPriceFields.filter(field => !seen.has(field.code)),
      ]
    : configured
})

function stepTitle(key: string | null) {
  return view.value?.steps.find(step => step.key === key)?.title || key || '—'
}

async function load() {
  const current = ++latestLoad
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await lifecycleApi.view(props.id, selection.value)
    if (current !== latestLoad)
      return
    view.value = data
    const collected = Object.fromEntries(data.fields.map(field => [field.code, field.value]))
    initialValues.value = collected
    values.value = { ...collected }
    initialRecord.value = structuredClone(data.records ?? data.recordChanges ?? {})
    records.value = structuredClone(data.records ?? data.recordChanges ?? {})
    opinion.value = ''
    if (canStart.value && kind.value === 'REPRICE') {
      for (const field of standardPriceFields) {
        values.value[field.code] ??= field.value
      }
      loadingSkus.value = true
      try {
        const response = await lifecycleApi.skus(props.id)
        if (current === latestLoad)
          skus.value = response.data
      }
      catch (failure) {
        if (current === latestLoad) {
          message.value = {
            type: 'error',
            text: workbenchError(failure, t('加载销售规格失败')),
          }
        }
      }
      finally {
        if (current === latestLoad)
          loadingSkus.value = false
      }
    }
  }
  catch (failure) {
    if (current === latestLoad)
      loadError.value = workbenchError(failure, t('加载商品失败'))
  }
  finally {
    if (current === latestLoad)
      loading.value = false
  }
}
function select(nodeKey?: string, operationId?: string) {
  selection.value = { nodeKey, operationId }
  skuId.value = null
  skus.value = []
  reason.value = ''
  confirmed.value = false
  message.value = null
  void load()
}
watch(() => [props.id, props.nodeKey, props.operationId] as const, ([, nodeKey, operationId]) => select(nodeKey, operationId), { immediate: true })
onBeforeUnmount(() => {
  latestLoad++
})

function change(code: string, value: Value) {
  values.value[code] = value
}
function selectSku(id: string | null) {
  const activePrice = skus.value.find(sku => String(sku.id) === id)?.prices?.find(price => !price.validTo)
  if (activePrice) {
    change('pcl_price_type', activePrice.priceType)
    change('pcl_currency', activePrice.currency)
  }
}
function keyFor(request: unknown) {
  const signature = JSON.stringify(request)
  if (lastRequest && lastRequest !== signature)
    requestKey = newWorkbenchKey()
  lastRequest = signature
  return requestKey
}
async function mutate(callback: () => Promise<void>, success: string) {
  if (busy.value)
    return
  busy.value = true
  message.value = null
  try {
    await callback()
    lastRequest = ''
    requestKey = newWorkbenchKey()
    message.value = {
      type: 'success',
      text: t(success),
    }
    await load()
  }
  catch (failure) {
    message.value = {
      type: 'error',
      text: workbenchError(failure, t('办理失败')),
    }
  }
  finally {
    busy.value = false
  }
}
async function submit() {
  const task = view.value?.task
  if (!task || !canHandle.value)
    return
  const allowedFields = (view.value?.fields ?? []).filter(field => field.editable)
  const fields = fieldPatch(initialValues.value, values.value, allowedFields.map(field => field.code))
  const recordChanges: RecordChanges = {}
  if (recordPermissions.value.includes('skus') && JSON.stringify(records.value.skus) !== JSON.stringify(initialRecord.value.skus))
    recordChanges.skus = records.value.skus
  if (recordPermissions.value.includes('prices') && JSON.stringify(records.value.prices) !== JSON.stringify(initialRecord.value.prices))
    recordChanges.prices = records.value.prices
  const payload = {
    version: task.version,
    todoId: String(task.todoId),
    opinion: opinion.value.trim() || undefined,
    fields,
    recordChanges: Object.keys(recordChanges).length
      ? recordChanges
      : undefined,
  }
  await mutate(async () => {
    const response = await lifecycleApi.submit(props.id, {
      ...payload,
      requestKey: keyFor(payload),
    }, selection.value)
    if (!selection.value.operationId)
      selection.value = { nodeKey: response.data.selectedNodeKey ?? undefined }
  }, '已提交')
}
async function startOperation() {
  const node = activeNode.value
  if (!node || !canStart.value || !startValid.value)
    return
  const fields = Object.fromEntries(operationFields.value.filter(field => field.editable).flatMap(field => values.value[field.code] == null
    ? []
    : [
        [field.code, values.value[field.code]],
      ]))
  const payload = {
    actionCode: node.key,
    skuId: skuId.value ?? undefined,
    reason: reason.value.trim(),
    confirmed: kind.value === 'DELIST'
      ? confirmed.value
      : undefined,
    fields,
  }
  await mutate(async () => {
    const response = await lifecycleApi.startOperation(props.id, {
      ...payload,
      requestKey: keyFor(payload),
    })
    selection.value = {
      nodeKey: node.key,
      operationId: String(response.data.id),
    }
  }, '已提交审批')
}
function openAction(action: WorkflowAction) {
  pending.value = action
  actionReason.value = ''
  target.value = action === 'reject'
    ? targetOptions.value[0]?.value ?? null
    : null
}
async function confirmAction() {
  const instance = view.value?.flowInstanceId
  const version = view.value?.flowVersion ?? view.value?.task?.version
  if (!pending.value || !instance || version == null || !actionValid.value)
    return
  const action = pending.value
  const payload: Omit<FlowAction, 'requestKey'> = {
    version,
    todoId: view.value?.task
      ? String(view.value.task.todoId)
      : undefined,
    targetNodeKey: target.value ?? undefined,
    reason: actionReason.value.trim() || undefined,
  }
  await mutate(async () => {
    await lifecycleApi.flowAction(String(instance), action, {
      ...payload,
      requestKey: keyFor([action, payload]),
    })
    pending.value = null
  }, '已提交')
}
async function uploadFile(code: string, file: File) {
  const instance = view.value?.flowInstanceId
  const task = view.value?.task?.id
  if (!instance || !task) {
    message.value = {
      type: 'error',
      text: t('当前步骤无法上传附件'),
    }
    return
  }
  busy.value = true
  try {
    const { data } = await lifecycleApi.upload(String(instance), String(task), code, file)
    const existing = values.value[code]
    const refs = Array.isArray(existing)
      ? existing.filter((value): value is FileRef => typeof value === 'object')
      : []
    change(code, [...refs, data])
  }
  catch (failure) {
    message.value = {
      type: 'error',
      text: workbenchError(failure, t('上传附件失败')),
    }
  }
  finally { busy.value = false }
}
async function downloadFile(file: FileRef) {
  const instance = view.value?.flowInstanceId
  if (!instance)
    return
  try {
    const data = await lifecycleApi.download(String(instance), file)
    downloadBlob(data.data, file.name || file.documentId)
  }
  catch (failure) {
    message.value = {
      type: 'error',
      text: workbenchError(failure, t('下载失败')),
    }
  }
}
</script>

<style scoped>
.workspace-heading,
.heading-name,
.content-heading {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.workspace-heading {
  justify-content: space-between;
  padding-bottom: 12px;
}
.heading-name h2 {
  margin: 0;
  font-size: 20px;
}
.workspace-code {
  opacity: 0.68;
}
.lifecycle-layout {
  display: grid;
  grid-template-columns: clamp(165px, 24%, 230px) minmax(0, 1fr);
  gap: 18px;
}
.lifecycle-nav {
  border-inline-end: 1px solid #8884;
  padding-inline-end: 12px;
  min-width: 0;
}
.lifecycle-nav[data-density='small'] {
  --node-row-height: 28px;
}
.lifecycle-nav[data-density='large'] {
  --node-row-height: 40px;
}
.nav-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 2px 6px;
  width: 100%;
  min-height: var(--node-row-height, 32px);
  padding: 4px 7px;
  text-align: start;
  border: none;
  color: inherit;
  background: transparent;
  border-radius: 5px;
  cursor: pointer;
}
.nav-row.child {
  padding-inline-start: 19px;
}
.nav-row:hover {
  background: v-bind('theme.hoverColor');
}
.nav-row.selected {
  background: color-mix(in srgb, v-bind('theme.primaryColor') 12%, transparent);
  color: v-bind('theme.primaryColor');
  font-weight: 600;
}
.nav-label,
.role-label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.lifecycle-icon {
  flex: none;
  font-size: 14px;
}
.node-icon,
.step-arrow {
  color: v-bind('theme.primaryColor');
}
.nav-row[data-status='DONE'] .node-icon {
  color: v-bind('theme.successColor');
}
.nav-row[data-status='WAITING_ASSIGNMENT'] .node-icon {
  color: v-bind('theme.warningColor');
}
.role-icon {
  color: v-bind('theme.infoColor');
}
.nav-role {
  grid-column: 1 / -1;
  font-size: 12px;
  color: v-bind('theme.textColor2');
}
.workspace-content {
  min-width: 0;
}
.content-heading {
  justify-content: space-between;
  margin-bottom: 9px;
}
.content-heading h3 {
  margin: 0;
}
.heading-status {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 4px 8px;
  overflow-wrap: anywhere;
}
.step-line {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  list-style: none;
  border-bottom: 1px solid #8884;
  padding: 0 0 10px;
  margin: 0 0 12px;
}
.step-item {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  max-width: 100%;
}
.status-with-role {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
}
.history-opinion {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.section {
  border-top: 1px solid #8884;
  padding-top: 7px;
  margin-top: 12px;
}
.section h4 {
  margin: 0 0 6px;
}
.table-wrap {
  overflow-x: auto;
}
.table-wrap table {
  min-width: 420px;
}
.workspace-form {
  margin-top: 6px;
}
.button-form {
  padding-top: 14px;
}
.button-bar {
  display: flex;
  gap: 8px;
  justify-content: flex-end;
  border-top: 1px solid #8884;
  padding-top: 8px;
}
.secondary-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 8px;
}
.operation-selected {
  background: #8882;
}
@media (max-width: 650px) {
  .lifecycle-layout {
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
  }
  .lifecycle-nav {
    border: 0;
    border-bottom: 1px solid #8884;
    padding: 0 0 8px;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
