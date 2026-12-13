<template>
  <n-spin :show="loading">
    <n-alert v-if="loadError" type="error">
      {{ loadError }}
      <n-button text class="ml-8" @click="load()">
        {{ t('重试') }}
      </n-button>
    </n-alert>
    <div v-else-if="view" class="workspace-panel">
      <header class="workspace-heading">
        <div class="heading-name">
          <h2>{{ view.product.name }}</h2>
          <LifecycleStatus :status="view.product.status" />
          <span class="workspace-code">{{ view.product.code }}</span>
        </div>
        <n-space :size="8">
          <n-button size="small" :loading="loading" :disabled="busy" @click="refreshView">
            {{ t('刷新') }}
          </n-button>
          <n-button v-if="!readonly" size="small" :disabled="busy" @click="emit('preview', activeNode?.key, activeOperation)">
            {{ t('查看信息') }}
          </n-button>
        </n-space>
      </header>

      <div class="lifecycle-layout">
        <nav class="lifecycle-nav" :data-density="appStore.tableSize" :aria-label="t('业务节点')">
          <template v-for="{ node, depth } in tree" :key="node.key">
            <n-button v-if="node.kind === 'GROUP'" text size="small" class="group-toggle" :aria-expanded="!collapsed.includes(node.key)" @click="toggleGroup(node.key)">
              {{ t(collapsed.includes(node.key) ? '展开子节点' : '收起子节点') }} · {{ node.title }}
            </n-button>
            <button
              v-show="!node.parentKey || !collapsed.includes(node.parentKey)"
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
          </template>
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

          <n-alert v-if="headingStatus === 'PENDING_EFFECT'" type="info" class="mb-10">
            {{ t('审批已完成，商品资料以实际生效结果为准。') }}
            <n-button text :disabled="busy" @click="refreshView">
              {{ t('刷新生效状态') }}
            </n-button>
          </n-alert>
          <n-alert v-if="message" :type="message.type" class="mb-10" closable @close="message = null">
            {{ message.text }}
          </n-alert>
          <n-alert v-if="conflict" type="warning" class="mb-10">
            {{ t('数据已变化，请刷新后重试') }}
            <n-button text :disabled="busy" @click="refreshView">
              {{ t('重新加载') }}
            </n-button>
          </n-alert>
          <n-alert v-if="skuError" type="error" class="mb-10">
            {{ skuError }}
            <n-button text :disabled="busy || loadingSkus" @click="readSkus()">
              {{ t('重试') }}
            </n-button>
          </n-alert>
          <p v-if="operationSkuId && !skuError" role="status" class="mb-10">
            {{ t('当前售价') }} ·
            <template v-if="loadingSkus">
              {{ t('加载中') }}
            </template>
            <template v-else-if="operationPrice">
              {{ operationPrice.amount }} {{ operationPrice.currency }} · {{ operationPrice.priceType }}
            </template>
            <template v-else>
              {{ t('未找到该价格类型和币种的现价') }}
            </template>
          </p>
          <n-alert v-if="!readonly && view.blockReason && !canStart" type="info" class="mb-10">
            {{ view.blockReason }}
          </n-alert>

          <form v-if="canStart && kind" class="workspace-form" @submit.prevent="startOperation">
            <n-form label-placement="left" label-align="left" :label-width="90" :disabled="busy">
              <n-form-item v-if="kind === 'REPRICE'" :label="t('销售规格')" required>
                <n-select :value="skuId" clearable filterable :loading="loadingSkus" :options="skuOptions" :aria-label="t('销售规格')" @update:value="selectSku" />
              </n-form-item>
              <n-form-item v-if="prices.length > 1" :label="t('选择现价')">
                <n-select :value="currentPrice ? prices.indexOf(currentPrice) : null" :options="priceOptions" :aria-label="t('选择现价')" @update:value="selectPrice" />
              </n-form-item>
              <n-form-item v-if="currentPrice" :label="t('当前售价')">
                {{ currentPrice.amount }} {{ currentPrice.currency }}
              </n-form-item>
              <p v-else-if="skuId && !skuError && !loadingSkus" class="mb-10">
                {{ t('未找到该价格类型和币种的现价') }}
              </p>
              <n-form-item :label="t(kind === 'DELIST' ? '下架原因' : '调价原因')" required>
                <n-input v-model:value="reason" :input-props="{ 'aria-label': t('申请原因') }" :maxlength="500" placeholder="" />
              </n-form-item>
              <n-form-item v-if="kind === 'DELIST'" :label="t('确认')">
                <n-checkbox v-model:checked="confirmed">
                  {{ t('我确认下架生效后不可恢复') }}
                </n-checkbox>
              </n-form-item>
            </n-form>
            <LifecycleFields v-if="operationFields.length" :key="`operation-fields-${fieldKey}`" :fields="operationFields" :values="draftValues" :disabled="busy" class="mb-12" @change="change" @finish="finishBasis" />
            <n-alert v-if="issue && values.pcl_next_price != null" type="warning" class="mb-10">
              {{ issue }}
            </n-alert>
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
                <thead><tr><th>{{ t('申请 ID') }}</th><th>{{ t('业务节点') }}</th><th>{{ t('状态') }}</th><th>{{ t('申请原因') }}</th><th>{{ t('发起时间') }}</th></tr></thead>
                <tbody>
                  <tr v-for="operation in view.operations" :key="operation.id" :class="{ 'operation-selected': operation.id === activeOperation }">
                    <td>{{ operation.id }}</td>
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
              <n-button attr-type="submit" type="primary" :loading="busy" :disabled="conflict">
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
    </div>
  </n-spin>

  <n-modal v-if="pending" :show="true" preset="card" :title="t(actionTitles[pending])" :mask-closable="!busy" :closable="!busy" style="width: min(460px, calc(100vw - 24px))" @update:show="!$event && dismissAction()">
    <n-alert v-if="hasEdits" type="warning" class="mb-12">
      {{ t('此操作会放弃未提交的表单内容、意见和附件修改。') }}
    </n-alert>
    <n-alert v-if="conflict" type="warning">
      {{ t('数据已变化，请刷新后重试') }}
      <n-button text :disabled="busy" @click="refreshView">
        {{ t('重新加载') }}
      </n-button>
    </n-alert>
    <n-form label-placement="left" label-align="left" :label-width="92" :disabled="busy" @submit.prevent="confirmAction">
      <n-form-item v-if="pending === 'reject'" :label="t('目标节点')" required>
        <n-select v-model:value="target" :options="targetOptions" :aria-label="t('目标节点')" />
      </n-form-item>
      <n-form-item v-if="pending !== 'recall'" :label="t('原因')" required>
        <n-input v-model:value="actionReason" type="textarea" :input-props="{ 'aria-label': t('原因') }" :maxlength="500" />
      </n-form-item>
      <n-space justify="end">
        <n-button :disabled="busy" @click="dismissAction">
          {{ t('取消') }}
        </n-button>
        <n-button attr-type="submit" type="primary" :loading="busy" :disabled="conflict || !actionValid">
          {{ t('确认') }}
        </n-button>
      </n-space>
    </n-form>
  </n-modal>
</template>

<script setup lang="ts">
import type { FileRef, FlowAction, LifecycleField, LifecycleView, RecordChanges, Sku, Value, Values } from './lifecycle-model'
import { useThemeVars } from 'naive-ui'
import { computed, onActivated, onBeforeUnmount, onDeactivated, ref, toRaw, watch } from 'vue'
import { focusCancel, uncertainWrite } from '@/composables/useConfirmAction'
import { canLeaveEditor, confirmDiscard, useDirtyGuard } from '@/composables/useDirtyGuard'
import { t } from '@/i18n'
import { useAppStore } from '@/store'
import { formatDateTime } from '@/utils'
import { downloadBlob } from '@/utils/downloadBlob'
import { newWorkbenchKey, workbenchError } from '../model'
import { lifecycleApi } from './lifecycle-api'
import { arrangeLifecycle, fieldPatch, historyStepDetails, operationKind, statusLabel } from './lifecycle-model'
import LifecycleFields from './LifecycleFields.vue'
import LifecycleRecords from './LifecycleRecords.vue'
import LifecycleStatus from './LifecycleStatus.vue'
import { activePrices, newPriceDraft, priceDelta, priceIssue } from './reprice'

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
const basisEdit = ref<{ code: string, value: Value }>()
const draftValues = computed(() => basisEdit.value
  ? { ...values.value, [basisEdit.value.code]: basisEdit.value.value }
  : values.value)
const conflict = ref(false)
const records = ref<RecordChanges>({})
const initialValues = ref<Values>({})
const initialRecord = ref<RecordChanges>({})
const loading = ref(false)
const writing = ref(false)
const reviewing = ref(false)
const busy = computed(() => writing.value || loading.value || reviewing.value)
const loadingSkus = ref(false)
const skuError = ref('')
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

const collapsed = ref<string[]>([])
function toggleGroup(key: string) {
  collapsed.value = collapsed.value.includes(key)
    ? collapsed.value.filter(item => item !== key)
    : [...collapsed.value, key]
}
const tree = computed(() => arrangeLifecycle(view.value?.nodes ?? []))
const activeNode = computed(() => view.value?.nodes.find(node => node.key === view.value?.selectedNodeKey))
const activeOperation = computed(() => selection.value.operationId)
const selectedOperation = computed(() => view.value?.operations.find(row => row.id === activeOperation.value))
const headingStatus = computed(() => selectedOperation.value?.status ?? activeNode.value?.status)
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
const fieldKey = ref(0)
const issue = computed(() => {
  if (kind.value === 'REPRICE' && skuId.value)
    return priceIssue(values.value)
  return ''
})
const actionValid = computed(() => pending.value === 'recall' || Boolean(actionReason.value.trim() && (pending.value !== 'reject' || target.value)))
const skuChoices = computed(() => skus.value.filter(item => item.availableForReprice ?? (!item.status || item.status === 'ACTIVE')).map(sku => ({
  label: [sku.code, sku.specification].filter(Boolean).join(' · '),
  value: String(sku.id),
})))
const selectedLabel = ref('')
// 已失效的原规格仍需显示名称，但不可再次选中或据此提交。
const skuOptions = computed(() => {
  if (!skuId.value || skuChoices.value.some(option => option.value === skuId.value))
    return skuChoices.value
  return [
    { value: skuId.value, label: selectedLabel.value, disabled: true },
    ...skuChoices.value,
  ]
})
const selectedSku = computed(() => skus.value.find(sku => String(sku.id) === skuId.value && skuChoices.value.some(option => option.value === skuId.value)))
const prices = computed(() => activePrices(selectedSku.value))
const priceOptions = computed(() => prices.value.map((price, i) => ({ label: `${price.priceType} · ${price.amount} ${price.currency}`, value: i })))
const currentPrice = computed(() => prices.value.find(price => price.priceType === values.value.pcl_price_type && price.currency === values.value.pcl_currency))
// 在途申请会锁定对应规格。读取生效价时不能使用只包含可发起规格的列表。
const operationSkuId = computed(() => kind.value === 'REPRICE' && selectedOperation.value?.nodeKey === activeNode.value?.key
  && initialValues.value.pcl_price_type && initialValues.value.pcl_currency
  ? selectedOperation.value?.skuId
  : undefined)
const operationPrice = computed(() => {
  const sku = skus.value.find(item => item.id === operationSkuId.value)
  const { pcl_price_type: type, pcl_currency: currency } = initialValues.value
  return activePrices(sku).find(item => item.priceType === type && item.currency === currency)
})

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
        // 固定字段只在发起申请时可填写。审批中的表单直接使用服务端权限。
        ...configured.map(field => standardPriceFields.some(item => item.code === field.code)
          ? { ...field, editable: true, required: true }
          : field),
        ...standardPriceFields.filter(field => !seen.has(field.code)),
      ]
    : configured
})

const requiredFieldsValid = computed(() => operationFields.value.every((field) => {
  if (!field.required || !field.editable)
    return true
  const value = values.value[field.code]
  return value != null && (Array.isArray(value)
    ? value.length > 0
    : !!String(value).trim())
}))
const startValid = computed(() => {
  if (busy.value || conflict.value || basisEdit.value || issue.value || !reason.value.trim() || !requiredFieldsValid.value)
    return false
  return kind.value === 'DELIST'
    ? confirmed.value
    : !loadingSkus.value && !skuError.value && !!selectedSku.value
})

function stepTitle(key: string | null) {
  return view.value?.steps.find(step => step.key === key)?.title || key || '—'
}

const priceBaseline = ref<Values>({})
const hasEdits = computed(() => !props.readonly && !!view.value && (!!skuId.value || !!reason.value
  || confirmed.value || !!opinion.value || JSON.stringify(values.value) !== JSON.stringify(initialValues.value)
  || JSON.stringify(records.value) !== JSON.stringify(initialRecord.value)))
useDirtyGuard(() => hasEdits.value || !!(pending.value && actionReason.value), () => writing.value || reviewing.value)

async function readSkus() {
  const current = latestLoad
  loadingSkus.value = true
  skuError.value = ''
  try {
    const { data } = await lifecycleApi.skus(props.id)
    if (current === latestLoad) {
      skus.value = data
      if (skuId.value && !selectedSku.value)
        skuError.value = t('该规格已不可调价，请重新选择。')
    }
  }
  catch (failure) {
    if (current === latestLoad)
      skuError.value = workbenchError(failure, t('加载销售规格失败'))
  }
  finally {
    if (current === latestLoad)
      loadingSkus.value = false
  }
}

async function refreshView() {
  if (props.readonly || await canLeaveEditor())
    await load()
}

// 先读候选节点，失败时原草稿仍可编辑。
async function load(next = selection.value, submitted = false) {
  const current = ++latestLoad
  loading.value = true
  loadingSkus.value = false
  loadError.value = ''
  try {
    const { data } = await lifecycleApi.view(props.id, next)
    if (current !== latestLoad)
      return
    basisEdit.value = undefined
    conflict.value = false
    selection.value = next
    view.value = data
    skuId.value = null
    skus.value = []
    reason.value = ''
    confirmed.value = false
    opinion.value = ''
    pending.value = null
    if (!submitted)
      message.value = null
    lastRequest = ''
    requestKey = newWorkbenchKey()
    const collected = Object.fromEntries(data.fields.map(field => [field.code, field.value]))
    const reprice = canStart.value && kind.value === 'REPRICE'
    const initial = reprice
      ? newPriceDraft(collected)
      : collected
    initialValues.value = initial
    values.value = structuredClone(initial)
    priceBaseline.value = { ...initial }
    initialRecord.value = structuredClone(data.records ?? data.recordChanges ?? {})
    records.value = structuredClone(data.records ?? data.recordChanges ?? {})
    skuError.value = ''
    if (reprice || operationSkuId.value)
      await readSkus()
  }
  catch (failure) {
    if (current !== latestLoad)
      return
    if (view.value) {
      message.value = {
        type: 'error',
        text: t('读取失败，仍在编辑原节点。请重试。'),
      }
    }
    else {
      loadError.value = submitted
        ? t('已提交，最新状态读取失败')
        : workbenchError(failure, t('加载商品失败'))
    }
  }
  finally {
    if (current === latestLoad) {
      loadingSkus.value = false
      loading.value = false
    }
  }
}
async function select(nodeKey?: string, operationId?: string) {
  if (busy.value || (nodeKey === activeNode.value?.key && operationId === activeOperation.value))
    return
  if (props.readonly || await canLeaveEditor())
    await load({ nodeKey, operationId })
}
let inactive = false
function loadRequested() {
  if (!inactive)
    void load({ nodeKey: props.nodeKey, operationId: props.operationId })
}
watch(() => [props.id, props.nodeKey, props.operationId] as const, loadRequested, { immediate: true })
onDeactivated(() => {
  inactive = true
  latestLoad++
  view.value = null
})
onActivated(() => {
  if (inactive) {
    inactive = false
    loadRequested()
  }
})
onBeforeUnmount(() => {
  latestLoad++
})

async function replacePriceBasis(update: Values) {
  if (busy.value)
    return
  const generation = latestLoad
  if (values.value.pcl_next_price != null) {
    reviewing.value = true
    const discard = await confirmDiscard(t('更改价格类型或币种将清空已填写的新价格。'))
    reviewing.value = false
    if (!discard || generation !== latestLoad) {
      fieldKey.value++
      return
    }
  }
  values.value = {
    ...values.value,
    ...update,
    pcl_next_price: null,
  }
}
function change(code: string, value: Value) {
  if (canStart.value && kind.value === 'REPRICE' && ['pcl_price_type', 'pcl_currency'].includes(code)) {
    if (values.value.pcl_next_price != null)
      basisEdit.value = { code, value }
    else
      values.value[code] = value
    return
  }
  values.value[code] = value
}
function finishBasis(code: string) {
  if (basisEdit.value?.code !== code)
    return
  const { value } = basisEdit.value
  basisEdit.value = undefined
  if (values.value[code] !== value)
    void replacePriceBasis({ [code]: value })
}
function selectPrice(index: number) {
  const price = prices.value[index]
  if (price && price !== currentPrice.value)
    void replacePriceBasis({ pcl_price_type: price.priceType, pcl_currency: price.currency })
}
async function selectSku(id: string | null) {
  if (id === skuId.value || busy.value || loadingSkus.value)
    return
  const generation = latestLoad
  if (reason.value || Object.keys(fieldPatch(priceBaseline.value, values.value, operationFields.value.map(field => field.code))).length) {
    reviewing.value = true
    const discard = await confirmDiscard(t('切换销售规格将清除新价格、调价原因和本次填写的申请字段。'))
    reviewing.value = false
    if (!discard || generation !== latestLoad)
      return
  }
  if (id && !skuChoices.value.some(option => option.value === id)) {
    await readSkus()
    return
  }
  skuError.value = ''
  selectedLabel.value = skuChoices.value.find(option => option.value === id)?.label ?? ''
  skuId.value = id
  reason.value = ''
  values.value = newPriceDraft(initialValues.value, selectedSku.value)
  priceBaseline.value = { ...values.value }
  fieldKey.value++
}
function keyFor(request: unknown) {
  const signature = JSON.stringify(request)
  if (lastRequest && lastRequest !== signature)
    requestKey = newWorkbenchKey()
  lastRequest = signature
  return requestKey
}
async function mutate(callback: () => Promise<void>, success: string) {
  if (busy.value || conflict.value || !view.value)
    return
  writing.value = true
  message.value = null
  try {
    await callback()
    message.value = {
      type: 'success',
      text: t(success),
    }
    view.value = null
    await load(selection.value, true)
  }
  catch (failure) {
    if ((failure as { code?: number })?.code === 409) {
      conflict.value = true
      return
    }
    message.value = {
      type: 'error',
      text: uncertainWrite(failure)
        ? t('操作结果待核实，请刷新后核对，避免重复操作。')
        : workbenchError(failure, t('办理失败')),
    }
  }
  finally {
    writing.value = false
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
        [
          field.code,
          toRaw(values.value[field.code]),
        ],
      ]))
  const payload = {
    actionCode: node.key,
    skuId: skuId.value ?? undefined,
    reason: reason.value.trim(),
    confirmed: kind.value === 'DELIST'
      ? confirmed.value
      : undefined,
    fields: structuredClone(fields),
  }
  if (kind.value === 'REPRICE') {
    const generation = latestLoad
    reviewing.value = true
    await readSkus()
    if (generation !== latestLoad || skuError.value || !selectedSku.value) {
      reviewing.value = false
      return
    }
    const price = currentPrice.value
    const currency = fields.pcl_currency
    const summary = [
      view.value?.product.name,
      skuChoices.value.find(option => option.value === skuId.value)?.label,
      fields.pcl_price_type,
      `${price?.amount ?? '—'} → ${fields.pcl_next_price} ${currency}`,
      priceDelta(price?.amount, fields.pcl_next_price),
      payload.reason,
    ].join(' · ')
    const accepted = await new Promise<boolean>((resolve) => {
      window.$dialog.warning({
        ...focusCancel(),
        title: t('确认提交调价申请'),
        content: summary,
        positiveText: t('提交审批'),
        negativeText: t('继续编辑'),
        onPositiveClick: () => resolve(true),
        onAfterLeave: () => resolve(false),
      })
    })
    reviewing.value = false
    if (!accepted || generation !== latestLoad || !startValid.value)
      return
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
async function dismissAction() {
  if (!busy.value && (!actionReason.value || await confirmDiscard(t('关闭将丢失已填写的原因。'))))
    pending.value = null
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
  writing.value = true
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
  finally { writing.value = false }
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
.group-toggle {
  max-width: 100%;
  min-height: 32px;
  white-space: normal;
  overflow-wrap: anywhere;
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
.workspace-panel {
  container-type: inline-size;
}
@container (max-width: 720px) {
  .lifecycle-layout {
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
  }
  .lifecycle-nav {
    border: 0;
    border-bottom: 1px solid #8884;
    padding: 0 0 8px;
    display: grid;
    max-height: 32vh;
    overflow: auto;
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
