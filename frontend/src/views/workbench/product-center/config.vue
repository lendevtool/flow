<template>
  <CommonPage :title="t('业务节点配置')">
    <template #action>
      <div class="config-actions">
        <n-select v-if="versions.length" key="versions" :value="current?.id ?? null" :options="versionOptions" :disabled="busy" :aria-label="t('配置版本')" class="version-select" @update:value="selectVersion" />
        <n-button key="new-config" :disabled="busy" @click="openConfig(false)">
          {{ t('新建配置') }}
        </n-button>
        <n-button v-if="editing" key="save-draft" :disabled="busy" @click="save">
          {{ t('保存草稿') }}
        </n-button>
        <n-button v-if="editing" key="publish" type="primary" :loading="busy" @click="publish">
          {{ t('发布配置') }}
        </n-button>
      </div>
    </template>

    <n-spin :show="loading">
      <n-alert v-if="error" type="error" class="mb-12" closable @close="error = ''">
        {{ error }}
        <n-button v-if="!current" text class="ml-8" @click="load">
          {{ t('重试') }}
        </n-button>
      </n-alert>
      <n-empty v-if="!current && !loading" :description="t('请选择或新建配置')" class="py-24" />
      <template v-if="current">
        <div class="config-heading">
          <div class="heading-name">
            <h2>{{ current.name }}</h2>
            <NTag size="small">
              {{ t(statusLabel(current.status)) }} · v{{ current.revision }}
            </NTag>
            <span>{{ current.code }}</span>
          </div>
          <div class="config-actions">
            <n-button size="small" :disabled="busy" @click="openConfig(true)">
              {{ t('编辑配置') }}
            </n-button>
            <n-button v-if="current.id && current.status === 'PUBLISHED'" size="small" :disabled="busy" @click="retiring = true">
              {{ t('退役') }}
            </n-button>
          </div>
        </div>
        <div class="config-layout">
          <nav class="config-nav" :aria-label="t('业务节点')">
            <div class="nav-heading">
              <h3>{{ t('业务节点') }}</h3>
              <n-button v-if="editing" text type="primary" :disabled="busy" @click="openNode('root')">
                {{ t('添加一级节点') }}
              </n-button>
            </div>
            <n-tree
              block-line show-line :indent="18" :cancelable="false" :disabled="busy"
              :theme-overrides="treeThemeOverrides"
              :data="tree" :selected-keys="selectedKey ? [selectedKey] : []" :expanded-keys="expandedKeys"
              @update:selected-keys="selectTreeNode" @update:expanded-keys="updateExpandedKeys"
            />
          </nav>

          <section class="config-content">
            <div class="section-heading">
              <h3>{{ selectedKey === operationRoot ? t('运维') : selected?.title || t('业务节点') }}</h3>
              <div v-if="editing" class="config-actions">
                <n-button v-if="selected" size="small" :disabled="busy || !canMove(-1)" @click="move(-1)">
                  {{ t('上移') }}
                </n-button>
                <n-button v-if="selected" size="small" :disabled="busy || !canMove(1)" @click="move(1)">
                  {{ t('下移') }}
                </n-button>
                <n-button v-if="selected" size="small" :disabled="busy" @click="openNode('edit')">
                  {{ t('编辑节点') }}
                </n-button>
                <n-tooltip v-if="selected" :disabled="Boolean(nodeDeletion)">
                  <template #trigger>
                    <span>
                      <n-button size="small" type="error" secondary :disabled="busy || !nodeDeletion" @click="confirmDeleteNode">
                        {{ t('删除节点') }}
                      </n-button>
                    </span>
                  </template>
                  {{ t('至少保留一个首发节点') }}
                </n-tooltip>
                <n-button v-if="canAddChild" size="small" type="primary" :disabled="busy" @click="openNode('child')">
                  {{ t('添加子节点') }}
                </n-button>
              </div>
            </div>

            <template v-if="group">
              <p class="supporting-text">
                {{ t(selectedKey === operationRoot ? '运维节点按配置顺序展示，各自独立发起并审批。' : '子节点按配置顺序执行，全部完成后自动推进。') }}
              </p>
              <n-table v-if="children.length" :size="appStore.tableSize">
                <thead><tr><th>{{ t('同级顺序') }}</th><th>{{ t('业务节点') }}</th><th>{{ t('填报角色') }}</th></tr></thead>
                <tbody>
                  <tr v-for="child in children" :key="child.key">
                    <td>{{ child.order }}</td><td>
                      <n-button text type="primary" @click="select(child.key)">
                        {{ child.title }}
                      </n-button>
                    </td>
                    <td>{{ roleName(child.steps[0]?.roleCode) }}</td>
                  </tr>
                </tbody>
              </n-table>
              <n-empty v-else size="small" :description="t('暂无子节点')" />
            </template>

            <template v-else-if="selected">
              <div class="node-description">
                <div><span>{{ t('节点编码') }}</span>{{ selected.key }}</div>
                <div><span>{{ t('同级顺序') }}</span>{{ selected.order }}</div>
                <div v-if="selectedOperation">
                  <span>{{ t('业务动作') }}</span>{{ t(operationTitles[selectedOperation.kind]) }}
                </div>
                <div v-if="selectedOperation">
                  <span>{{ t('办理方式') }}</span>{{ t('独立发起，串行审批') }}
                </div>
              </div>

              <section class="configuration-section">
                <div class="section-heading">
                  <h4>{{ t('填报和审批步骤') }}</h4>
                  <div v-if="editing" class="config-actions">
                    <n-button v-if="selectedStep" size="small" :disabled="busy" @click="openStep(true)">
                      {{ t('编辑步骤') }}
                    </n-button>
                    <n-tooltip v-if="selectedStep" :disabled="selected.steps.length > 2">
                      <template #trigger>
                        <span>
                          <n-button size="small" type="error" secondary :disabled="busy || selected.steps.length <= 2" @click="confirmDeleteStep">
                            {{ t('删除步骤') }}
                          </n-button>
                        </span>
                      </template>
                      {{ t('办理节点至少保留两步') }}
                    </n-tooltip>
                    <n-button size="small" :disabled="busy" @click="openStep(false)">
                      {{ t('添加审批步骤') }}
                    </n-button>
                  </div>
                </div>
                <div class="step-buttons">
                  <div v-for="(step, index) in selected.steps" :key="step.key" class="step-button">
                    <span v-if="index" aria-hidden="true">→</span>
                    <n-button size="small" :type="step.key === selectedStep?.key ? 'primary' : 'default'" :secondary="step.key === selectedStep?.key" @click="selectedStepKey = step.key">
                      {{ step.title }}
                    </n-button>
                  </div>
                </div>
              </section>

              <section v-if="selectedStep" class="configuration-section">
                <div class="section-heading">
                  <h4>{{ selectedStep.title }} · {{ t('字段权限') }}</h4>
                  <n-button v-if="editing" size="small" :disabled="busy" @click="openFields">
                    {{ t('添加字段') }}
                  </n-button>
                </div>
                <div class="node-description mb-10">
                  <div><span>{{ t('办理角色') }}</span>{{ roleName(selectedStep.roleCode) }}</div>
                </div>
                <div v-if="selectedFields.length" class="table-wrap">
                  <n-table :size="appStore.tableSize">
                    <thead><tr><th>{{ t('字段') }}</th><th>{{ t('可见') }}</th><th>{{ t('可编辑') }}</th><th>{{ t('必填') }}</th></tr></thead>
                    <tbody>
                      <tr v-for="field in selectedFields" :key="field">
                        <td>{{ fieldName(field) }}</td>
                        <td v-for="permission in permissionColumns" :key="permission.key">
                          <n-checkbox :checked="selectedStep[permission.key].includes(field)" :disabled="!editing || busy" :aria-label="`${fieldName(field)} · ${t(permission.title)}`" @update:checked="setFieldPermission(field, permission.key, $event)" />
                        </td>
                      </tr>
                    </tbody>
                  </n-table>
                </div>
                <n-empty v-else size="small" :description="t('暂无配置字段')" />
              </section>
            </template>
          </section>
        </div>
      </template>
    </n-spin>

    <n-modal v-if="dialog" :show="true" preset="card" :title="t(dialog.title)" style="width: min(540px, calc(100vw - 24px))" @update:show="!$event && (dialog = null)">
      <n-form label-placement="left" label-align="left" :label-width="100" @submit.prevent="applyDialog">
        <template v-if="dialog.kind === 'config'">
          <n-form-item :label="t('配置编码')" required>
            <n-input v-model:value="dialog.code" :disabled="dialog.editing" :input-props="{ 'aria-label': t('配置编码') }" :maxlength="64" placeholder="" />
          </n-form-item>
          <n-form-item :label="t('配置名称')" required>
            <n-input v-model:value="dialog.name" :input-props="{ 'aria-label': t('配置名称') }" :maxlength="100" placeholder="" />
          </n-form-item>
        </template>
        <template v-else-if="dialog.kind === 'node'">
          <n-form-item :label="t('节点名称')" required>
            <n-input v-model:value="dialog.name" :input-props="{ 'aria-label': t('节点名称') }" :maxlength="100" placeholder="" />
          </n-form-item>
          <n-form-item v-if="dialog.mode === 'root'" :label="t('节点类型')">
            <n-select v-model:value="dialog.nodeType" :options="nodeTypes" :aria-label="t('节点类型')" />
          </n-form-item>
          <n-form-item v-else-if="dialog.operation" :label="t('业务动作')" required>
            <n-select v-model:value="dialog.operationKind" :options="operationTypes" :disabled="dialog.mode === 'edit'" :aria-label="t('业务动作')" />
          </n-form-item>
          <n-form-item v-if="dialog.operation" :label="t('启用')">
            <n-switch v-model:value="dialog.enabled" :aria-label="t('启用')" />
          </n-form-item>
          <template v-if="dialog.mode !== 'edit' && dialog.nodeType === 'leaf'">
            <n-form-item :label="t('填报角色')" required>
              <n-select v-model:value="dialog.fillRole" :options="roleOptions" filterable :aria-label="t('填报角色')" />
            </n-form-item>
            <n-form-item :label="t('审批角色')" required>
              <n-select v-model:value="dialog.reviewRole" :options="roleOptions" filterable :aria-label="t('审批角色')" />
            </n-form-item>
          </template>
        </template>
        <template v-else-if="dialog.kind === 'step'">
          <n-form-item :label="t('步骤名称')" required>
            <n-input v-model:value="dialog.name" :input-props="{ 'aria-label': t('步骤名称') }" :maxlength="100" placeholder="" />
          </n-form-item>
          <n-form-item :label="t('办理角色')" required>
            <n-select v-model:value="dialog.role" :options="roleOptions" filterable :aria-label="t('办理角色')" />
          </n-form-item>
        </template>
        <n-form-item v-else :label="t('字段')" required>
          <n-select v-model:value="dialog.codes" :options="fieldOptions" filterable multiple :aria-label="t('字段')" />
        </n-form-item>
        <n-space justify="end">
          <n-button @click="dialog = null">
            {{ t('取消') }}
          </n-button>
          <n-button attr-type="submit" type="primary" :disabled="!dialogValid">
            {{ t('确认') }}
          </n-button>
        </n-space>
      </n-form>
    </n-modal>
    <n-modal
      :show="deletion !== null" preset="dialog" type="warning" :title="deletion?.title" :content="deletion?.content"
      :positive-text="t('删除')" :negative-text="t('取消')" :positive-button-props="{ type: 'error' }"
      @positive-click="applyDeletion" @update:show="!$event && (deletion = null)"
    />
    <n-modal v-model:show="retiring" preset="dialog" type="warning" :title="t('退役配置')" :content="t('退役后，此版本将停止用于发起新流程。')" :positive-text="t('确认')" :negative-text="t('取消')" @positive-click="retire" />
  </CommonPage>
</template>

<script setup lang="ts">
import type { ConfigDetail, ConfigStep, ConfigSummary, ConfigWrite, FieldChoice, FieldPermission, OperationKind, RoleChoice } from './lifecycle-model'
import { NTag } from 'naive-ui'
import { computed, h, onMounted, ref } from 'vue'
import { t } from '@/i18n'
import { useAppStore } from '@/store'
import { newWorkbenchKey, workbenchError } from '../model'
import { configApi } from './lifecycle-api'
import { orderedSiblings, removeConfigNode, removeConfigStep, statusLabel, updatePermission } from './lifecycle-model'

defineOptions({ name: 'ProductLifecycleConfig' })

type NodeMode = 'root' | 'child' | 'edit'
type Dialog = { kind: 'config', title: string, editing: boolean, name: string, code: string }
  | { kind: 'node', title: string, mode: NodeMode, name: string, nodeType: 'group' | 'leaf', operation: boolean, operationKind: OperationKind, enabled: boolean, fillRole: string | null, reviewRole: string | null }
  | { kind: 'step', title: string, editing: boolean, name: string, role: string | null }
  | { kind: 'fields', title: string, codes: string[] }

const appStore = useAppStore()
const treeThemeOverrides = computed(() => ({
  nodeHeight: appStore.tableSize === 'small'
    ? '28px'
    : appStore.tableSize === 'large'
      ? '40px'
      : '32px',
}))

const operationRoot = '_operations'
const operationTitles: Record<OperationKind, string> = { REPRICE: '修改定价', DELIST: '下架' }
const nodeTypes = [
  {
    value: 'leaf',
    label: t('办理节点'),
  },
  {
    value: 'group',
    label: t('分组节点'),
  },
]
const operationTypes = [
  {
    value: 'REPRICE',
    label: t('修改定价'),
  },
  {
    value: 'DELIST',
    label: t('下架'),
  },
]
const permissionColumns = [
  { key: 'visibleFields', title: '可见' },
  { key: 'editableFields', title: '可编辑' },
  { key: 'requiredFields', title: '必填' },
] as const
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const versions = ref<ConfigSummary[]>([])
const current = ref<ConfigDetail>()
const roles = ref<RoleChoice[]>([])
const fields = ref<FieldChoice[]>([])
const selectedKey = ref<string>()
const selectedStepKey = ref<string>()
const collapsedKeys = ref<string[]>([])
const dialog = ref<Dialog | null>(null)
const deletion = ref<{ draft: ConfigDetail, nodeKey: string, stepKey?: string, title: string, content: string } | null>(null)
const retiring = ref(false)
let lastLoad = 0
const editing = computed(() => current.value?.status === 'DRAFT')
const versionOptions = computed(() => versions.value.map(item => ({ label: `${item.name} · v${item.revision} · ${t(statusLabel(item.status))}`, value: item.id })))
const roleOptions = computed(() => roles.value.map(item => ({ value: item.code, label: item.name })))
const launchNodes = computed(() => [
  ...(current.value?.nodes ?? []),
].sort((a, b) => a.order - b.order))
const operations = computed(() => [
  ...(current.value?.operations ?? []),
].sort((a, b) => a.order - b.order))
const tree = computed(() => [
  ...launchNodes.value.filter(node => !node.parentKey).map(node => ({
    key: node.key,
    label: node.title,
    children: launchNodes.value.filter(child => child.parentKey === node.key).map(child => ({ key: child.key, label: child.title })),
  })),
  {
    key: operationRoot,
    label: t('运维'),
    children: operations.value.map(operation => ({
      key: operation.key,
      label: operation.title,
      suffix: operation.enabled
        ? undefined
        : () => h(NTag, { size: 'tiny' }, () => t('停用')),
    })),
  },
])
const branchKeys = computed(() => tree.value.filter(node => node.children.length).map(node => node.key))
const expandedKeys = computed(() => branchKeys.value.filter(key => !collapsedKeys.value.includes(key)))
const selectedNode = computed(() => current.value?.nodes.find(node => node.key === selectedKey.value))
const selectedOperation = computed(() => current.value?.operations.find(node => node.key === selectedKey.value))
const selected = computed(() => selectedNode.value ?? selectedOperation.value)
const selectedStep = computed(() => selected.value?.steps.find(step => step.key === selectedStepKey.value) ?? selected.value?.steps[0])
const nodeDeletion = computed(() => current.value && selected.value && removeConfigNode(current.value, selected.value.key))
const group = computed(() => selectedKey.value === operationRoot || Boolean(selectedNode.value && !selectedNode.value.steps.length))
const canAddChild = computed(() => selectedKey.value === operationRoot || Boolean(group.value && selectedNode.value && !selectedNode.value.parentKey))
const children = computed(() => selectedKey.value === operationRoot
  ? operations.value
  : launchNodes.value.filter(node => node.parentKey === selectedKey.value))
const siblings = computed(() => selectedOperation.value
  ? operations.value
  : launchNodes.value.filter(node => node.parentKey === selectedNode.value?.parentKey))
const selectedFields = computed(() => [
  ...new Set(selected.value?.steps.flatMap(step => step.visibleFields) ?? []),
])
const fieldOptions = computed(() => fields.value.map(field => ({ value: field.code, label: `${field.label} · ${field.code}` })).filter(item => !selectedStep.value?.visibleFields.includes(item.value)))
const dialogValid = computed(() => {
  const entry = dialog.value
  if (!entry)
    return false
  if (entry.kind === 'fields')
    return entry.codes.length > 0
  if (!entry.name.trim())
    return false
  if (entry.kind === 'config')
    return /^[A-Z]\w{0,63}$/i.test(entry.code)
  if (entry.kind === 'node' && entry.mode !== 'edit' && entry.nodeType === 'leaf')
    return Boolean(entry.fillRole && entry.reviewRole)
  return entry.kind !== 'step' || Boolean(entry.role)
})

function select(key?: string) {
  selectedKey.value = key ?? tree.value[0]?.key ?? operationRoot
  selectedStepKey.value = undefined
  const parent = tree.value.find(node => node.children.some(child => child.key === selectedKey.value))
  if (parent && collapsedKeys.value.includes(parent.key))
    collapsedKeys.value = collapsedKeys.value.filter(key => key !== parent.key)
}
function selectTreeNode(keys: Array<string | number>) {
  if (typeof keys[0] === 'string')
    select(keys[0])
}
function updateExpandedKeys(keys: Array<string | number>) {
  collapsedKeys.value = branchKeys.value.filter(key => !keys.includes(key))
}
function roleName(code?: string | null) {
  return roles.value.find(role => role.code === code)?.name || code || '—'
}
function fieldName(code: string) {
  return fields.value.find(field => field.code === code)?.label || code
}
function clone<T>(data: T): T {
  return JSON.parse(JSON.stringify(data)) as T
}
function temporaryKey(prefix: string) {
  return `${prefix}_${newWorkbenchKey().slice(0, 8)}`
}

async function load() {
  const token = ++lastLoad
  loading.value = true
  error.value = ''
  try {
    const result = await Promise.all([
      configApi.list({ pageNo: 1, pageSize: 100 }),
      configApi.roles(),
      configApi.fields(),
    ])
    if (token !== lastLoad)
      return
    versions.value = result[0].data.pageData
    roles.value = result[1].data
    fields.value = result[2].data
    const first = versions.value.find(item => item.status === 'DRAFT') ?? versions.value[0]
    if (first)
      await selectVersion(first.id)
  }
  catch (failure) {
    if (token === lastLoad)
      report(failure)
  }
  finally {
    if (token === lastLoad)
      loading.value = false
  }
}
async function selectVersion(id: string | null) {
  if (!id)
    return
  const token = ++lastLoad
  loading.value = true
  error.value = ''
  try {
    const { data } = await configApi.detail(String(id))
    if (token === lastLoad) {
      current.value = data
      collapsedKeys.value = []
      select()
    }
  }
  catch (failure) {
    if (token === lastLoad)
      report(failure)
  }
  finally {
    if (token === lastLoad)
      loading.value = false
  }
}
function report(failure: unknown) {
  error.value = workbenchError(failure, t('商品配置操作失败'))
}
function replace(value: ConfigDetail) {
  current.value = value
  const position = versions.value.findIndex(entry => entry.id === value.id)
  if (position === -1)
    versions.value.unshift(value)
  else
    versions.value.splice(position, 1, value)
}
function openConfig(edit: boolean) {
  const source = current.value
  dialog.value = {
    kind: 'config',
    title: edit ? '编辑配置' : '新建配置',
    editing: edit,
    name: edit
      ? source?.name ?? ''
      : '',
    code: source?.code ?? 'PRODUCT_LIFECYCLE',
  }
}
function openNode(mode: NodeMode) {
  const reference = current.value?.nodes.find(node => node.steps.length >= 2)?.steps
  dialog.value = {
    kind: 'node',
    mode,
    title: mode === 'edit'
      ? '编辑节点'
      : mode === 'root'
        ? '添加一级节点'
        : '添加子节点',
    name: mode === 'edit'
      ? selected.value?.title ?? ''
      : '',
    nodeType: 'leaf',
    operation: (selectedKey.value === operationRoot && mode === 'child') || Boolean(selectedOperation.value && mode === 'edit'),
    operationKind: selectedOperation.value?.kind ?? 'REPRICE',
    enabled: selectedOperation.value?.enabled ?? true,
    fillRole: reference?.[0].roleCode || null,
    reviewRole: reference?.[1].roleCode || null,
  }
}
function openStep(edit: boolean) {
  dialog.value = {
    kind: 'step',
    title: edit ? '编辑步骤' : '添加审批步骤',
    editing: edit,
    name: edit
      ? selectedStep.value?.title ?? ''
      : '',
    role: edit
      ? selectedStep.value?.roleCode ?? null
      : null,
  }
}
function confirmDeleteNode() {
  const draft = current.value
  const node = selected.value
  if (!editing.value || busy.value || !draft || !node || !nodeDeletion.value)
    return
  deletion.value = {
    draft,
    nodeKey: node.key,
    title: t('删除节点'),
    content: selectedNode.value && children.value.length
      ? t('删除「{0}」及其全部子节点、步骤和字段权限？', node.title)
      : t('删除「{0}」及其步骤和字段权限？', node.title),
  }
}
function confirmDeleteStep() {
  const draft = current.value
  const node = selected.value
  const step = selectedStep.value
  if (!editing.value || busy.value || !draft || !node || !step || node.steps.length <= 2)
    return
  deletion.value = {
    draft,
    nodeKey: node.key,
    stepKey: step.key,
    title: t('删除步骤'),
    content: node.steps[0].key === step.key
      ? t('删除步骤「{0}」及其字段权限？下一步骤将成为填报步骤。', step.title)
      : t('删除步骤「{0}」及其字段权限？', step.title),
  }
}
function applyDeletion() {
  const intent = deletion.value
  deletion.value = null
  const draft = current.value
  const node = selected.value
  if (!editing.value || busy.value || !intent || !draft || intent.draft !== draft || intent.nodeKey !== node?.key)
    return
  if (intent.stepKey) {
    const remaining = removeConfigStep(node.steps, intent.stepKey)
    if (remaining) {
      node.steps = remaining.steps
      selectedStepKey.value = remaining.selectedStepKey
    }
  }
  else {
    const remaining = nodeDeletion.value
    if (remaining) {
      const fallbackKey = selectedOperation.value ? operationRoot : undefined
      draft.nodes = remaining.nodes
      draft.operations = remaining.operations
      select(remaining.selectedKey ?? fallbackKey)
    }
  }
}
function openFields() {
  dialog.value = { kind: 'fields', title: '添加字段', codes: [] }
}
function startStep(title: string): ConfigStep {
  return {
    key: temporaryKey('step'),
    title: t(title),
    roleCode: '',
    visibleFields: [],
    editableFields: [],
    requiredFields: [],
  }
}
function starter(title: string, fillRole: string | null, reviewRole: string | null, kind?: OperationKind) {
  const steps = [
    startStep(title),
    startStep('负责人审批'),
  ]
  steps[0].roleCode = fillRole ?? ''
  steps[1].roleCode = reviewRole ?? ''
  if (kind) {
    const context = kind === 'REPRICE'
      ? [
          'pcl_sku_code',
          'pcl_price_type',
          'pcl_currency',
          'pcl_next_price',
        ]
      : []
    steps[0].visibleFields = [...context, 'pcl_reason']
    steps[1].visibleFields = [...steps[0].visibleFields]
    steps[0].editableFields = kind === 'REPRICE'
      ? ['pcl_next_price', 'pcl_reason']
      : ['pcl_reason']
    steps[0].requiredFields = [...steps[0].editableFields]
  }
  return steps
}
function applyDialog() {
  const entry = dialog.value
  if (!entry || !dialogValid.value)
    return
  if (entry.kind === 'config') {
    if (entry.editing && editing.value && current.value) {
      current.value.name = entry.name.trim()
    }
    else {
      const from = current.value
      current.value = {
        id: '',
        code: entry.code,
        name: entry.name.trim(),
        revision: 0,
        status: 'DRAFT',
        version: 0,
        nodes: clone(from?.nodes ?? []),
        operations: clone(from?.operations ?? []),
      }
      collapsedKeys.value = []
      select()
    }
  }
  else if (entry.kind === 'node' && current.value) {
    if (entry.mode === 'edit' && selected.value) {
      selected.value.title = entry.name.trim()
      if (selectedOperation.value)
        selectedOperation.value.enabled = entry.enabled
    }
    else if (entry.operation) {
      const key = temporaryKey(entry.operationKind === 'REPRICE'
        ? 'reprice'
        : 'delist')
      current.value.operations.push({
        key,
        title: entry.name.trim(),
        order: operations.value.length + 1,
        kind: entry.operationKind,
        enabled: entry.enabled,
        steps: starter('运营填报', entry.fillRole, entry.reviewRole, entry.operationKind),
      })
      select(key)
    }
    else {
      const key = temporaryKey('node')
      const parentKey = entry.mode === 'child'
        ? selectedKey.value ?? null
        : null
      const order = current.value.nodes.filter(node => node.parentKey === parentKey).length + 1
      current.value.nodes.push({
        key,
        parentKey,
        title: entry.name.trim(),
        order,
        steps: entry.nodeType === 'group'
          ? []
          : starter('资料填报', entry.fillRole, entry.reviewRole),
      })
      select(key)
    }
  }
  else if (entry.kind === 'step' && selected.value && entry.role) {
    if (entry.editing && selectedStep.value) {
      selectedStep.value.title = entry.name.trim()
      selectedStep.value.roleCode = entry.role
    }
    else {
      const step = {
        ...startStep(entry.name.trim()),
        roleCode: entry.role,
      }
      selected.value.steps.push(step)
      selectedStepKey.value = step.key
    }
  }
  else if (entry.kind === 'fields' && selectedStep.value) {
    for (const field of entry.codes)
      updatePermission(selectedStep.value, field, 'visibleFields', true)
  }
  dialog.value = null
}
function setFieldPermission(code: string, permission: keyof FieldPermission, checked: boolean) {
  if (selectedStep.value)
    updatePermission(selectedStep.value, code, permission, checked)
}
function canMove(direction: -1 | 1) {
  const target = siblings.value.findIndex(entry => entry.key === selectedKey.value) + direction
  return target >= 0 && target < siblings.value.length
}
function move(direction: -1 | 1) {
  if (!current.value || !selected.value || !canMove(direction))
    return
  if (selectedOperation.value) {
    current.value.operations = orderedSiblings(operations.value, selected.value.key, direction)
  }
  else if (selectedNode.value) {
    const parent = selectedNode.value.parentKey
    const changed = orderedSiblings(current.value.nodes.filter(node => node.parentKey === parent), selected.value.key, direction)
    current.value.nodes = [
      ...current.value.nodes.filter(node => node.parentKey !== parent),
      ...changed,
    ]
  }
}
function configBody(detail: ConfigDetail): ConfigWrite {
  return {
    code: detail.code,
    name: detail.name,
    version: detail.version,
    nodes: clone(detail.nodes),
    operations: clone(detail.operations),
  }
}
async function writeDraft() {
  if (!current.value)
    return
  const payload = configBody(current.value)
  const response = current.value.id
    ? await configApi.edit(current.value.id, payload)
    : await configApi.create(payload)
  replace(response.data)
  return response.data
}
async function run(action: () => Promise<void>, success: string) {
  if (busy.value)
    return
  busy.value = true
  error.value = ''
  try {
    await action()
    window.$message.success(t(success))
  }
  catch (failure) { report(failure) }
  finally { busy.value = false }
}
async function save() {
  await run(async () => {
    await writeDraft()
  }, '草稿已保存')
}
async function publish() {
  await run(async () => {
    const saved = await writeDraft()
    if (saved)
      replace((await configApi.transition(saved.id, 'publish', saved.version)).data)
  }, '配置已发布')
}
async function retire() {
  const version = current.value
  if (version)
    await run(async () => { replace((await configApi.transition(version.id, 'retire', version.version)).data) }, '配置已退役')
}
onMounted(load)
</script>

<style scoped>
.version-select {
  width: 210px;
}
.config-heading,
.config-actions,
.heading-name,
.section-heading,
.nav-heading,
.step-buttons,
.step-button {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.config-heading,
.section-heading,
.nav-heading {
  justify-content: space-between;
}
.config-heading {
  margin-bottom: 14px;
}
.config-actions {
  justify-content: flex-end;
}
.heading-name h2 {
  margin: 0;
  font-size: 18px;
}
.heading-name > span,
.supporting-text {
  opacity: 0.72;
}
.config-layout {
  display: grid;
  grid-template-columns: clamp(160px, 24%, 230px) minmax(0, 1fr);
  gap: 14px;
}
.config-nav {
  border-inline-end: 1px solid #8884;
  padding-inline-end: 12px;
}
.nav-heading {
  padding: 4px 8px 8px;
}
.nav-heading h3,
.section-heading h3 {
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  margin: 0;
}
.config-content {
  min-width: 0;
}
.section-heading {
  margin-bottom: 8px;
}
.section-heading h4 {
  margin: 0;
}
.node-description {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 7px;
}
.node-description span {
  display: inline-block;
  min-width: 75px;
  opacity: 0.72;
}
.configuration-section {
  border-top: 1px solid #8884;
  padding-top: 10px;
  margin-top: 12px;
}
.table-wrap {
  overflow-x: auto;
}
.table-wrap table {
  min-width: 320px;
}
@media (max-width: 680px) {
  .config-layout,
  .node-description {
    grid-template-columns: minmax(0, 1fr);
  }
  .config-nav {
    border: 0;
    border-bottom: 1px solid #8884;
    padding-bottom: 7px;
    padding-inline-end: 0;
  }
}
</style>
