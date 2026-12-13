<template>
  <n-drawer
    :show="true"
    placement="left"
    width="88%"
    :aria-label="drawerTitle"
    :mask-closable="canClose"
    :close-on-esc="canClose"
    @update:show="!$event && requestClose()"
  >
    <n-drawer-content :title="drawerTitle" :closable="canClose">
      <div v-if="definition" class="workflow-page">
        <div class="workflow-heading">
          <h1>{{ detail?.instance.title ?? definition.name }}</h1>
          <n-tag :type="detail?.instance.status === 'DONE' ? 'success' : 'default'">
            {{ status }}
          </n-tag>
          <HelpTip v-if="!unavailable && (active?.rejectTargets.length || detail?.canRecall || detail?.canCancel)">
            <p v-if="active?.rejectTargets.length">
              {{ t('驳回需选择目标并填写原因，字段改动不会提交。') }}
            </p>
            <p v-if="detail?.canRecall">
              {{ t('收回后关闭下一节点待办，并重新开放原节点。') }}
            </p>
            <p v-if="detail?.canCancel">
              {{ t('取消将结束流程，需填写原因。') }}
            </p>
          </HelpTip>
          <n-dropdown v-if="actions.length" trigger="click" :options="actions" @select="perform">
            <n-button secondary type="primary" :disabled="working || !!uploading">
              {{ t('更多操作') }} <i class="i-fe:chevron-down ml-4" aria-hidden="true" />
            </n-button>
          </n-dropdown>
        </div>
        <n-alert v-if="unavailable" type="warning">
          {{ t('此待办已处理或不可办理，请返回列表选择其他待办。') }}
          <n-button text @click="requestClose">
            {{ t('返回列表') }}
          </n-button>
        </n-alert>
        <n-alert v-if="uncertain && mode === 'start'" type="warning">
          {{ t('发起结果未知，请核对我发起的流程，避免重复发起。') }}
          <RouterLink to="/workbench/workflows?scope=STARTED" target="_blank">{{ t('我发起的流程') }}</RouterLink>
          <n-button text :loading="working" @click="checkStarts">
            {{ t('刷新') }}
          </n-button>
          <template v-if="recent">
            <p v-if="!recent.length">
              {{ t('未查到近期同名流程') }}
            </p>
            <p v-for="row in recent" :key="row.id">
              WF-{{ row.id }} · {{ row.title }} · {{ formatTime(row.startedAt) }}
            </p>
            <n-button :disabled="working" @click="uncertain = false">
              {{ t('已核对，未发起') }}
            </n-button>
          </template>
        </n-alert>
        <n-alert v-if="uncertain && detail && !pending" type="warning">
          {{ t('操作结果未知，请核对最新内容和办理记录，避免重复提交。') }}
          <n-button text :loading="working" @click="loadLatest">
            {{ t('查看最新内容') }}
          </n-button>
        </n-alert>
        <n-alert v-if="conflict" type="warning">
          {{ t('数据已变化，请刷新后重试') }}
          <n-button text :disabled="working" @click="loadLatest">
            {{ t('查看最新内容') }}
          </n-button>
        </n-alert>
        <div v-if="detail" class="workflow-meta">
          <n-text depth="3">
            WF-{{ detail.instance.id }} · {{ t('发起人') }} {{ detail.instance.ownerName || '—' }} · {{ t('发起时间') }} {{ formatTime(detail.instance.startedAt) }}
          </n-text>
          <div v-if="active" class="workflow-current">
            <strong>{{ t('当前节点') }}</strong>
            <n-select
              v-if="focusTodo === undefined && available.length > 1"
              :value="todoId"
              :aria-label="t('当前节点')"
              :disabled="uncertain || !!uploading || working"
              :options="taskOptions"
              class="workflow-task-select"
              size="small"
              @update:value="switchTask"
            />
            <span v-else>{{ names[active.nodeKey] }}</span>
            <n-tag size="small" type="success">
              {{ t(identities[active.identity]) }}
            </n-tag>
          </div>
          <div v-else-if="detail.instance.currentNodes?.length" class="workflow-current">
            <strong>{{ t('当前节点') }}</strong>
            <span v-for="node in detail.instance.currentNodes" :key="node.nodeKey">{{ node.title }}</span>
          </div>
        </div>
        <n-tabs v-model:value="activePanel" type="line">
          <n-tab-pane name="flow" :tab="t('流程')" display-directive="show">
            <div class="workflow-page">
              <n-alert v-if="waitingNodes.length" type="warning" :title="t('待分派')">
                <p v-for="node in waitingNodes" :key="node.nodeKey">
                  {{ node.title }}<template v-if="node.roleName">
                    · {{ node.roleName }}
                  </template>
                </p>
                {{ t(detail?.canRetry ? '请在更多操作中重新分派' : '请联系管理员分派处理人') }}
              </n-alert>
              <div v-if="countersigns.length" class="workflow-signatures" role="status">
                <p v-for="node in countersigns" :key="node.key">
                  <strong>{{ node.title }}</strong> · {{ t('会签进度：{0} 人已处理，{1} 人待处理', node.processed, node.remaining) }}
                </p>
              </div>
              <RouterLink v-if="definition.code === 'INSTITUTION_CHANGE' && source" :to="source">
                {{ t('查看送审原值') }}
              </RouterLink>

              <WorkflowFields
                ref="formFields"
                :key="todoId ?? 'readonly'"
                :fields="definition.fields"
                :values="values"
                :saved="detail?.values ?? {}"
                :editable="active?.editableFields ?? []"
                :required="active?.requiredFields ?? []"
                :instance-id="detail?.instance.id"
                :attachment-names="attachmentNames"
                :uploading="uploading"
                :disabled="working || uncertain"
                @change="change"
                @upload="upload"
              />

              <n-alert v-if="uploads.length" type="warning" aria-live="polite">
                <div v-for="item in uploads" :key="item.id" class="flex flex-wrap items-center gap-8 break-all">
                  <span>{{ uploadLabel(item) }} · {{ t(uploadStates[item.status]) }}</span>
                  <n-button v-if="item.status === 'failed'" text :aria-label="`${t('重试')} ${uploadLabel(item)}`" :disabled="!!uploading || working || uncertain" @click="sendFiles([item])">
                    {{ t('重试') }}
                  </n-button>
                  <n-button v-if="item.status === 'failed' || item.status === 'unknown'" text :aria-label="`${t('移除')} ${uploadLabel(item)}`" :disabled="!!uploading || working || uncertain" @click="removeUpload(item.id)">
                    {{ t('移除') }}
                  </n-button>
                </div>
              </n-alert>
              <n-card v-if="active || mode === 'start'" size="small">
                <div v-if="active && !initial" class="opinion-row">
                  <span>{{ t('审批意见') }}</span>
                  <div :inert="working || uncertain">
                    <WorkflowOpinion v-model="opinion" />
                  </div>
                </div>
                <n-space justify="end" :class="{ 'mt-10': active && !initial }">
                  <n-button v-if="active?.rejectTargets.length" type="error" secondary :disabled="uncertain || conflict || working || !!uploading" @click="perform('reject')">
                    {{ t('驳回') }}
                  </n-button>
                  <n-button type="primary" :loading="working" :disabled="uncertain || conflict || !!uploads.length" @click="perform(mode === 'start' ? 'start' : 'submit')">
                    {{ t(mode === 'start' ? '确认发起' : initial ? '提交到下一节点' : '通过并提交') }}
                  </n-button>
                </n-space>
              </n-card>

              <n-alert v-if="failedPage" type="warning">
                {{ records.length ? t('审批记录未更新，仍显示上次结果。') : t('审批记录读取失败') }}
                <n-button text @click="loadHistory(failedPage)">
                  {{ t('重试') }}
                </n-button>
              </n-alert>
              <n-spin v-if="historyLoading" :description="t('正在读取审批记录')" />
              <WorkflowHistory
                v-if="detail && (records.length || (!historyLoading && !failedPage))"
                :instance-id="detail.instance.id" :fields="definition.fields" :records="records"
                :page="historyPage" :total="historyTotal" :names="names" @page="loadHistory"
              />
            </div>
          </n-tab-pane>
          <n-tab-pane name="info" :tab="t('流程信息')" display-directive="show:lazy">
            <div class="workflow-page">
              <n-card size="small" :title="t('其他流程信息')">
                {{ t('流程模板') }} · {{ definition.code }} / {{ definition.revision }}
                <RouterLink v-if="source" class="ml-12" :to="source">
                  {{ t('打开来源') }}
                </RouterLink>
              </n-card>
              <WorkflowDiagram :definition="definition" :detail="detail" />
            </div>
          </n-tab-pane>
        </n-tabs>
        <n-modal v-if="pending" preset="card" :show="true" :title="t(labels[pending])" style="width: min(510px, calc(100vw - 32px))" @update:show="!$event && cancelAction()">
          <n-alert v-if="uncertain" type="warning">
            {{ t('操作结果未知，请核对最新内容和办理记录，避免重复提交。') }}
          </n-alert>
          <n-button v-if="conflict || uncertain" text :disabled="working" @click="loadLatest">
            {{ t('查看最新内容') }}
          </n-button>
          <n-alert v-if="dirty || pending === 'reject'" type="warning" class="mb-12">
            {{ t(pending === 'reject' ? '驳回仅提交原因和意见，未提交的字段及附件修改将丢失。' : '此操作会放弃未提交的表单内容、意见和附件修改。') }}
          </n-alert>
          <n-form v-if="pending === 'reject' || pending === 'cancel'" label-placement="left" label-align="left" label-width="clamp(84px, 22vw, 112px)" :disabled="working || uncertain" @submit.prevent="confirm">
            <n-form-item v-if="pending === 'reject'" :label="t('目标节点')" required>
              <n-select v-model:value="target" :aria-label="t('目标节点')" :options="targets" />
            </n-form-item>
            <n-form-item :label="t('原因')" required>
              <n-input v-model:value="reason" :input-props="{ 'aria-label': t('原因') }" type="textarea" :maxlength="500" />
            </n-form-item>
          </n-form>
          <p v-else>
            {{ t('收回后关闭下一节点待办，并重新开放原节点。') }}
          </p>
          <n-space justify="end">
            <n-button :disabled="working" @click="cancelAction">
              {{ t('取消') }}
            </n-button>
            <n-button type="primary" :loading="working" :disabled="uncertain || conflict || !canConfirm" @click="confirm">
              {{ t(pending === 'reject' ? '确认驳回' : labels[pending]) }}
            </n-button>
          </n-space>
        </n-modal>
        <n-modal v-if="latest" :show="true" preset="card" :title="t('查看最新内容')" style="width: min(820px, calc(100vw - 32px))" @update:show="latest = undefined">
          <p>{{ latest.instance.title }} · {{ t(states[latest.instance.status] ?? '状态待确认') }} · v{{ detail?.instance.version }} → v{{ latest.instance.version }}</p>
          <WorkflowFields
            :fields="latest.definition.fields" :values="latest.values" :saved="latest.values"
            :editable="[]" :required="[]" uploading="" :attachment-names="latest.attachmentNames" disabled
          />
          <n-space justify="end" class="mt-12">
            <n-button @click="latest = undefined">
              {{ t(uncertain ? '返回' : '继续编辑') }}
            </n-button>
            <n-button v-if="uncertain && latest.instance.version === detail?.instance.version" @click="resumeEditing">
              {{ t('已核对，保留输入') }}
            </n-button>
            <n-button v-else type="warning" @click="adoptLatest">
              {{ t('放弃未保存修改并重新加载') }}
            </n-button>
          </n-space>
        </n-modal>
      </div>
      <n-space v-else-if="loading" aria-busy="true" aria-live="polite" align="center" justify="center" class="py-40">
        <n-spin size="small" />
        <n-text depth="3">
          {{ t('正在加载流程') }}
        </n-text>
      </n-space>
      <n-empty v-else class="py-40" :description="t('无法读取流程')">
        <template #extra>
          <n-button size="small" @click="emit('retry')">
            {{ t('重试') }}
          </n-button>
        </template>
      </n-empty>
    </n-drawer-content>
  </n-drawer>
</template>

<script setup lang="ts">
import type { Action, AttachmentRef, Detail, History, Instance, WorkflowValue, WorkflowValues } from './api'
import type { WorkflowDefinition } from '@/views/pms/workflow/api'
import { computed, ref, watch } from 'vue'
import WorkflowDiagram from '@/components/workflow/WorkflowDiagram.vue'
import { uncertainWrite } from '@/composables/useConfirmAction'
import { canLeaveEditor, confirmDiscard, useDirtyGuard } from '@/composables/useDirtyGuard'
import { t } from '@/i18n'
import { displayName } from '@/i18n/names'
import { internalNavigationPath } from '@/utils/navigationTarget'
import { formatDocumentSize } from '@/views/business/documents/model'
import { isCountersign } from '@/views/pms/workflow/presentation'
import api from './api'
import WorkflowFields from './WorkflowFields.vue'
import WorkflowHistory from './WorkflowHistory.vue'
import WorkflowOpinion from './WorkflowOpinion.vue'

const props = defineProps<{ mode: 'start' | 'detail' | 'task', definition?: WorkflowDefinition, detail?: Detail, focusTodo?: number, loading?: boolean }>()
const emit = defineEmits<{ changed: [Detail], started: [Detail], close: [], retry: [] }>()
type Pending = 'reject' | 'cancel' | 'recall'
const labels: Record<Action | 'start', string> = {
  'submit': '通过并提交',
  'reject': '驳回',
  'recall': '收回',
  'cancel': '取消流程',
  'retry-assignment': '重新分派',
  'start': '确认发起',
}
const identities = {
  PRIMARY: '主办',
  DELEGATE: '转办人',
  BROADCAST: '广播成员',
  COUNTERSIGN: '会签成员',
}
const states = { RUNNING: '流程进行中', DONE: '已完成', CANCELLED: '已取消' }
const patch = ref<WorkflowValues>({})
const localNames = ref<Record<string, string>>({})
const opinion = ref('')
const todoId = ref<number | null>(null)
const activePanel = ref('flow')
const formFields = ref<InstanceType<typeof WorkflowFields>>()
const working = ref(false)
const uncertain = ref(false)
const recent = ref<Instance[]>()
const conflict = ref(false)
const latest = ref<Detail>()
const uploadStates = {
  waiting: '等待上传',
  sending: '正在上传',
  failed: '上传失败，请重试或移除',
  unknown: '上传结果未知，请先核对再移除',
}
interface Upload { id: number, file: File, code: string, status: keyof typeof uploadStates }
let nextUpload = 0
const uploads = ref<Upload[]>([])
const uploading = ref('')
const pending = ref<Pending | null>(null)
const canClose = computed(() => !working.value && !uploading.value && !pending.value && !latest.value)
const drawerTitle = computed(() => t({ start: '发起流程', task: '流程处理', detail: '流程详情' }[props.mode]))
const reason = ref('')
const target = ref<string | null>(null)
const records = ref<History[]>([])
const historyPage = ref(1)
const historyTotal = ref(0)
const failedPage = ref(0)
const historyLoading = ref(false)
let historyId: number | undefined
let historyRequest = 0
let actionKey: { signature: string, key: string } | undefined

const source = computed(() => internalNavigationPath(props.detail?.sourceUrl))
const definition = computed(() => props.detail?.definition ?? props.definition)
const nodes = computed(() => definition.value?.nodes ?? [])
const names = computed(() => Object.fromEntries(nodes.value.map(node => [node.key, node.title])))
const stages = computed(() => nodes.value.filter(node => !node.parentKey).sort((first, second) => first.order - second.order))
const waitingNodes = computed(() => props.detail?.instance.currentNodes?.filter(node => node.status === 'WAITING_ASSIGNMENT') ?? [])
const countersigns = computed(() => {
  const detail = props.detail
  if (!detail?.instance.currentNodes?.length)
    return []
  const activeKeys = new Set(detail.instance.currentNodes.filter(node => node.status === 'ACTIVE').map(node => node.nodeKey))
  const signatures = new Set(nodes.value.filter(node => isCountersign(node.mode)).map(node => node.key))
  // 驳回、收回后可能有同名历史轮次。只统计正在办理的节点，人数由后端按用户去重。
  return detail.nodes.filter(node => node.status === 'ACTIVE' && activeKeys.has(node.nodeKey) && signatures.has(node.nodeKey))
    .map(node => ({
      key: node.nodeKey,
      title: names.value[node.nodeKey] || node.nodeKey,
      processed: node.processedNames.length,
      remaining: node.assigneeNames.length,
    }))
})
const available = computed(() => props.detail?.tasks.filter(task => task.canSubmit) ?? [])
const taskOptions = computed(() => available.value.map(task => ({ value: task.todoId, label: names.value[task.nodeKey] })))
const active = computed(() => props.mode === 'task'
  ? available.value.find(task => task.todoId === todoId.value)
  : undefined)
const unavailable = computed(() => props.mode === 'task' && props.focusTodo !== undefined && !!props.detail && !active.value)
const initial = computed(() => props.detail?.instance.currentStepNo === 1
  && nodes.value.find(node => node.key === active.value?.nodeKey)?.mode !== 'MULTI_ALL')
const values = computed(() => ({
  ...(props.detail?.values ?? {}),
  ...patch.value,
}))
const attachmentNames = computed(() => ({
  ...(props.detail?.attachmentNames ?? {}),
  ...localNames.value,
}))
const status = computed(() => t(props.detail
  ? states[props.detail.instance.status] ?? '状态待确认'
  : '待发起'))
const targets = computed(() => active.value?.rejectTargets.map(key => ({ value: key, label: names.value[key] || key })) ?? [])
const canConfirm = computed(() => pending.value === 'recall' || (reason.value.trim() !== ''
  && (pending.value === 'cancel' || targets.value.some(item => item.value === target.value))))
const actions = computed(() => {
  if (uncertain.value || conflict.value || unavailable.value)
    return []
  const keys: Action[] = []
  if (props.detail?.canRecall)
    keys.push('recall')
  if (props.detail?.canRetry)
    keys.push('retry-assignment')
  if (props.detail?.canCancel)
    keys.push('cancel')
  return keys.map(key => ({
    key,
    label: t(labels[key]),
  }))
})

watch([
  () => props.detail?.instance.id,
  () => props.detail?.instance.version,
  () => props.focusTodo,
  available,
], () => {
  todoId.value = props.focusTodo === undefined
    ? available.value[0]?.todoId ?? null
    : available.value.find(task => task.todoId === props.focusTodo)?.todoId ?? null
  void loadHistory(1)
}, { immediate: true })
function changedField(code: string, value: WorkflowValue) {
  const saved = props.detail?.values[code]
  if (saved == null && (value === null || value === '' || (Array.isArray(value) && !value.length)))
    return false
  return JSON.stringify(saved) !== JSON.stringify(value)
}
const dirty = computed(() => uploads.value.length > 0 || opinion.value !== '' || Object.entries(patch.value)
  .some(([code, value]) => changedField(code, value)))
useDirtyGuard(() => uncertain.value || dirty.value || !!(pending.value && reason.value), () => working.value || !!uploading.value)

async function requestClose() {
  if (canClose.value && await canLeaveEditor())
    emit('close')
}

async function switchTask(id: number) {
  if (uncertain.value || props.focusTodo !== undefined || !canClose.value || todoId.value === id || !(await canLeaveEditor()))
    return
  if (available.value.some(task => task.todoId === id)) {
    todoId.value = id
    clearDraft()
  }
}

function clearDraft() {
  uploads.value = []
  patch.value = {}
  localNames.value = {}
  opinion.value = ''
}

async function cancelAction() {
  if (!working.value && !latest.value && (!reason.value || await confirmDiscard(t('关闭将丢失已填写的原因。'))))
    pending.value = null
}

function formatTime(value: string) {
  return value.replace('T', ' ').slice(0, 16)
}
function change(code: string, value: WorkflowValue) {
  if (changedField(code, value))
    patch.value[code] = value
  else
    delete patch.value[code]
}

async function loadHistory(page: number) {
  const id = props.detail?.instance.id
  const current = ++historyRequest
  if (historyId !== id) {
    records.value = []
    historyTotal.value = 0
    historyPage.value = 1
    historyId = id
  }
  failedPage.value = 0
  historyLoading.value = !!id
  if (!id)
    return
  try {
    const { data } = await api.history(id, page)
    if (current !== historyRequest)
      return
    records.value = data.pageData
    historyTotal.value = data.total
    historyPage.value = page
  }
  catch {
    if (current === historyRequest)
      failedPage.value = page
  }
  finally {
    if (current === historyRequest)
      historyLoading.value = false
  }
}

function uploadLabel(item: Upload) {
  const config = definition.value?.fields.find(field => field.code === item.code)?.config
  const name = config
    ? displayName(config.name, config.nameEn)
    : item.code
  return `#${item.id} · ${name} · ${item.file.name} · ${formatDocumentSize(item.file.size)}`
}

function removeUpload(id: number) {
  uploads.value = uploads.value.filter(item => item.id !== id)
}

function upload(code: string, files: File[]) {
  if (uncertain.value || !active.value || uploading.value || working.value || !files.length)
    return
  const batch = files.map<Upload>(file => ({
    file,
    id: ++nextUpload,
    code,
    status: 'waiting',
  }))
  uploads.value.push(...batch)
  void sendFiles(uploads.value.slice(-batch.length))
}

async function sendFiles(batch: Upload[]) {
  const id = props.detail?.instance.id
  const task = active.value
  if (uncertain.value || !id || !task || uploading.value || working.value || !batch.length || batch.some(item => item.status === 'unknown'))
    return
  uploading.value = batch[0].code
  try {
    for (const item of batch) {
      const { code, file } = item
      item.status = 'sending'
      try {
        const { data } = await api.upload(id, task.id, code, file)
        const current = values.value[code]
        const refs = Array.isArray(current)
          ? current.filter((value): value is AttachmentRef => typeof value === 'object')
          : []
        if (!refs.some(ref => ref.documentId === data.documentId && ref.versionId === data.versionId)) {
          change(code, [
            ...refs,
            { documentId: data.documentId, versionId: data.versionId },
          ])
        }
        localNames.value[data.versionId] = data.name
        removeUpload(item.id)
      }
      catch (error) {
        const code = Number((error as { code?: unknown })?.code)
        item.status = code >= 400 && code < 500 && code !== 408
          ? 'failed'
          : 'unknown'
      }
    }
  }
  finally {
    uploading.value = ''
  }
}

function requestKey(signature: string) {
  if (actionKey?.signature !== signature) {
    actionKey = {
      signature,
      key: Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join(''),
    }
  }
  return actionKey.key
}

async function execute(key: Action | 'start') {
  const currentDefinition = definition.value
  if (unavailable.value || ((key === 'submit' || key === 'reject') && !active.value) || (key === 'start' && props.mode !== 'start'))
    return
  if (!currentDefinition || uncertain.value || conflict.value || working.value || uploading.value)
    return
  if (key === 'submit' && uploads.value.length)
    return
  if (key === 'submit' && formFields.value && !formFields.value.validate()) {
    activePanel.value = 'flow'
    return
  }
  working.value = true
  try {
    if (key === 'start') {
      const body = { definitionId: currentDefinition.id, title: currentDefinition.name }
      const { data } = await api.start({
        ...body,
        requestKey: requestKey(JSON.stringify(body)),
      })
      emit('started', data)
    }
    else if (props.detail) {
      const body = {
        version: props.detail.instance.version,
        todoId: active.value?.todoId,
        targetNodeKey: key === 'reject'
          ? target.value ?? undefined
          : undefined,
        reason: key === 'cancel' || key === 'reject'
          ? reason.value
          : undefined,
        opinion: key === 'submit' || key === 'reject'
          ? opinion.value
          : undefined,
        fields: key === 'submit'
          ? patch.value
          : undefined,
      }
      const { data } = await api.act(props.detail.instance.id, key, {
        ...body,
        requestKey: requestKey(JSON.stringify([key, body])),
      })
      clearDraft()
      pending.value = null
      emit('changed', data)
    }
    actionKey = undefined
  }
  catch (error) {
    if (uncertainWrite(error)) {
      uncertain.value = true
      if (key === 'start')
        await readStarts()
      else
        await loadHistory(1)
    }
    else if (props.detail && (error as { code?: number })?.code === 409) {
      conflict.value = true
    }
  }
  finally {
    working.value = false
  }
}

async function readStarts() {
  recent.value = undefined
  try {
    const { data } = await api.list({
      scope: 'STARTED',
      pageNo: 1,
      pageSize: 5,
      title: definition.value?.name,
    })
    recent.value = data.pageData
  }
  catch {
    window.$message.warning(t('列表刷新失败，请重新加载列表。'))
  }
}
async function checkStarts() {
  if (working.value)
    return
  working.value = true
  await readStarts()
  working.value = false
}

function resumeEditing() {
  if (!latest.value || latest.value.instance.version !== props.detail?.instance.version)
    return
  uncertain.value = false
  latest.value = undefined
}

async function loadLatest() {
  const id = props.detail?.instance.id
  if (!id || working.value)
    return
  working.value = true
  try {
    const { data } = await api.detail(id)
    if (data.instance.id === id && props.detail?.instance.id === id)
      latest.value = data
  }
  catch {
    // 读取失败时仍保留旧表单及原因。
  }
  finally {
    working.value = false
  }
}

function adoptLatest() {
  if (!latest.value)
    return
  clearDraft()
  pending.value = null
  reason.value = ''
  actionKey = undefined
  uncertain.value = false
  conflict.value = false
  emit('changed', latest.value)
  latest.value = undefined
}

function perform(key: string) {
  if (key === 'reject' || key === 'cancel' || key === 'recall') {
    reason.value = ''
    target.value = null
    if (key === 'reject' && props.detail) {
      const previous = stages.value.find(node => node.order === props.detail!.instance.currentStepNo - 1)?.key
      target.value = targets.value.find(item => item.value === previous)?.value ?? null
    }
    pending.value = key
  }
  else if (key === 'start' || key === 'submit' || key === 'retry-assignment') {
    if (key === 'retry-assignment' && dirty.value) {
      void canLeaveEditor().then((allowed) => {
        if (allowed)
          void execute('retry-assignment')
      })
      return
    }
    void execute(key)
  }
}
function confirm() {
  if (pending.value && canConfirm.value)
    void execute(pending.value)
}
</script>

<style scoped>
.workflow-page {
  display: grid;
  gap: 12px;
  grid-template-columns: minmax(0, 1fr);
}
.workflow-heading {
  display: flex;
  align-items: start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.workflow-heading h1 {
  flex: 1 1 50%;
  font-size: 24px;
  font-weight: 650;
  overflow-wrap: anywhere;
}
.workflow-meta,
.workflow-current {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.workflow-meta {
  justify-content: space-between;
}
.workflow-current {
  margin-inline-start: auto;
}
.workflow-signatures {
  overflow-wrap: anywhere;
  font-size: 14px;
}
.workflow-task-select {
  width: min(200px, 100%);
}
.opinion-row {
  display: grid;
  grid-template-columns: 112px minmax(0, 1fr);
  gap: 8px;
  align-items: start;
}
.opinion-row > span {
  text-align: right;
  padding-top: 7px;
}
@media (max-width: 580px) {
  .opinion-row {
    grid-template-columns: 1fr;
  }
  .opinion-row > span {
    text-align: left;
  }
}
</style>
