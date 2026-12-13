<template>
  <n-card class="mt-20" :title="t('休假转办')">
    <n-form :disabled="saving || reviewRequired" label-placement="left" label-align="left" :label-width="100" @submit.prevent="save">
      <n-form-item :label="t('转办人')" required>
        <n-select
          v-model:value="delegateUserId"
          :input-props="{ 'aria-label': t('转办人'), 'maxlength': 100 }"
          :options="options"
          :loading="searching"
          filterable remote clearable
          @search="search"
        />
      </n-form-item>
      <n-form-item :label="t('休假开始')" required>
        <input v-model="startsAt" :disabled="saving || reviewRequired" type="datetime-local" :aria-label="t('休假开始')" class="delegation-date">
      </n-form-item>
      <n-form-item :label="t('休假结束')" required>
        <input v-model="endsAt" :disabled="saving || reviewRequired" type="datetime-local" :aria-label="t('休假结束')" class="delegation-date">
      </n-form-item>
      <p class="mb-12">
        {{ t('休假期间，新待办同时发给主办和转办人。时间使用北京时间。') }}
      </p>
      <n-alert v-if="issue && !reviewRequired" type="warning" class="mb-12">
        <template v-if="issue.kind === 'overlap'">
          {{ t('与转办给「{0}」的时段重叠，请调整时间。', issue.overlap.delegateName || issue.overlap.delegateUserId) }}
          {{ time(issue.overlap.startsAt) }} – {{ time(issue.overlap.endsAt) }}
          <n-button text :loading="loading" :disabled="saving" @click="load">
            {{ t('刷新转办记录') }}
          </n-button>
        </template>
        <template v-else>
          {{ t(issue.kind === 'expired' ? '休假结束时间必须晚于当前北京时间' : '休假结束时间必须晚于开始时间') }}
        </template>
      </n-alert>
      <n-button type="primary" attr-type="submit" :disabled="!valid" :loading="saving">
        {{ t('保存并查看可补发待办') }}
      </n-button>
    </n-form>

    <n-divider>{{ t('流程转办记录') }}</n-divider>
    <n-alert v-if="reviewRequired" type="warning" class="mb-12">
      {{ t('保存结果未知，请核对下方记录中的转办人和休假时段。已保存的记录无需再次提交。') }}
      <n-button text :disabled="loading || listFailed || saving" @click="reviewRequired = false">
        {{ t('已核对转办记录') }}
      </n-button>
    </n-alert>
    <n-alert v-if="listFailed" type="error">
      {{ t('加载失败') }}
      <n-button text @click="load">
        {{ t('重试') }}
      </n-button>
    </n-alert>
    <n-spin v-else-if="loading" />
    <n-table v-else size="small" :bordered="false">
      <thead><tr><th>{{ t('转办人') }}</th><th>{{ t('休假开始') }}</th><th>{{ t('休假结束') }}</th><th>{{ t('状态') }}</th><th>{{ t('操作') }}</th></tr></thead>
      <tbody>
        <tr v-for="row in rows" :key="row.id">
          <td>{{ row.delegateName || row.delegateUserId }}</td><td>{{ time(row.startsAt) }}</td><td>{{ time(row.endsAt) }}</td>
          <td>{{ t(status[row.status]) }}</td>
          <td>
            <n-button text type="primary" :disabled="saving" @click="open(row.id)">
              {{ t('查看详情') }}
            </n-button>
          </td>
        </tr>
      </tbody>
    </n-table>
    <n-empty v-if="!rows.length && !loading && !listFailed" class="mt-12" :description="t('暂无流程转办记录')" />

    <n-modal v-if="requestedId != null" :show="true" preset="card" :title="title" :closable="!saving" style="width:min(620px, calc(100vw - 32px))" @update:show="!$event && close()">
      <n-alert v-if="result.length" class="mb-12" :type="successful === result.length ? 'success' : 'warning'" :title="t('本次成功补发 {0} 条，共选择 {1} 条', successful, result.length)">
        <div class="delegation-items" tabindex="0" role="region" :aria-label="t('补发结果')">
          <p v-for="item in result" :key="item.todoId">
            {{ item.title }} · WF-{{ item.flowId }} · {{ t('原待办 #{0}', item.todoId) }} · {{ t(item.label) }}
          </p>
        </div>
      </n-alert>
      <n-spin v-if="reading" />
      <n-alert v-else-if="!current" type="error">
        {{ t(newlySaved ? '已保存，重新查看可补发待办' : '转办详情读取失败') }}
        <n-button text @click="close">
          {{ t('关闭') }}
        </n-button>
        <n-button text :disabled="saving" @click="read(requestedId)">
          {{ t('重试') }}
        </n-button>
      </n-alert>
      <template v-else>
        <n-descriptions :column="1">
          <n-descriptions-item :label="t('转办人')">
            {{ current.delegation.delegateName }}
          </n-descriptions-item>
          <n-descriptions-item :label="t('休假开始')">
            {{ time(current.delegation.startsAt) }}
          </n-descriptions-item>
          <n-descriptions-item :label="t('休假结束')">
            {{ time(current.delegation.endsAt) }}
          </n-descriptions-item>
          <n-descriptions-item :label="t('状态')">
            {{ t(status[current.delegation.status]) }}
          </n-descriptions-item>
        </n-descriptions>
        <n-divider>{{ t('已分派给转办人') }}</n-divider>
        <div v-if="current.forwarded.length" class="delegation-items" tabindex="0" role="region" :aria-label="t('已分派给转办人')">
          <p v-for="todo in current.forwarded" :key="todo.todoId">
            {{ todo.title }} · WF-{{ todo.flowId }} · {{ t('转办待办 #{0}', todo.todoId) }}
          </p>
        </div>
        <n-empty v-else :description="t('尚未分派待办')" />
        <n-divider>{{ t('可补发待办') }}</n-divider>
        <template v-if="current.pending.length">
          <p class="mb-8" role="status">
            {{ t('已选 {0} 条，共 {1} 条', chosen.length, current.pending.length) }}
            <n-text v-if="current.pending.length > forwardLimit" :type="chosen.length >= forwardLimit ? 'warning' : 'default'">
              {{ t('每次最多补发 {0} 条，剩余待办可分批选择。', forwardLimit) }}
            </n-text>
          </p>
          <p v-if="current.delegation.status === 'SCHEDULED'" class="mb-8">
            {{ t('补发会立即分派给转办人，无需等到休假开始。') }}
          </p>
          <n-checkbox-group v-model:value="chosen" class="delegation-items" :max="forwardLimit" :disabled="saving" :aria-label="t('可补发待办')">
            <n-space vertical>
              <n-checkbox v-for="todo in current.pending" :key="todo.todoId" :value="todo.todoId">
                {{ todo.title }} · WF-{{ todo.flowId }} · {{ t('原待办 #{0}', todo.todoId) }}
              </n-checkbox>
            </n-space>
          </n-checkbox-group>
        </template>
        <n-empty v-else :description="t('暂无可补发待办')" />
        <n-space justify="end" class="mt-16">
          <n-popconfirm v-if="['ACTIVE', 'SCHEDULED'].includes(current.delegation.status)" @positive-click="end">
            <template #trigger>
              <n-button :disabled="saving" secondary type="warning">
                {{ t('终止转办') }}
              </n-button>
            </template>
            <p>{{ t('确认终止转办给「{0}」的本次安排？', current.delegation.delegateName) }}</p>
            <p>{{ t('终止后不再自动转办，已分派的待办不会撤回。') }}</p>
          </n-popconfirm>
          <n-button :disabled="saving" @click="close">
            {{ t('关闭') }}
          </n-button>
          <n-button type="primary" :disabled="!chosen.length || chosen.length > forwardLimit" :loading="saving" @click="forward">
            {{ t('补发所选') }}
          </n-button>
        </n-space>
      </template>
    </n-modal>
  </n-card>
</template>

<script setup lang="ts">
import type { Delegation, DelegationDetail } from '@/views/workbench/workflow/api'
import { useIntervalFn } from '@vueuse/core'
import { computed, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import { uncertainWrite } from '@/composables/useConfirmAction'
import { useDirtyGuard } from '@/composables/useDirtyGuard'
import { t } from '@/i18n'
import api from '@/views/workbench/workflow/api'
import { delegationIssue } from './delegationPeriod'
import { forwardResults } from './forwardResults'

const delegateUserId = ref<number | null>(null)
const startsAt = ref('')
const endsAt = ref('')
const rows = ref<Delegation[]>([])
const options = ref<{ value: number, label: string }[]>([])
// 对齐后端 Forward.todoIds 的单批上限，保留用户对每次补发的选择。
const forwardLimit = 100
const chosen = ref<number[]>([])
const current = ref<DelegationDetail>()
const saving = ref(false)
const reviewRequired = ref(false)
useDirtyGuard(() => reviewRequired.value, () => saving.value)
const searching = ref(false)
const status = {
  ACTIVE: '生效中',
  ENDED: '已结束',
  SCHEDULED: '待生效',
  CANCELLED: '已终止',
}
const listFailed = ref(false)
const loading = ref(true)
const now = ref(Date.now())
useIntervalFn(() => now.value = Date.now(), 15_000)
const issue = computed(() => delegationIssue(startsAt.value, endsAt.value, rows.value, now.value))
const valid = computed(() => !!delegateUserId.value && !!startsAt.value && !!endsAt.value && !issue.value && !loading.value && !reviewRequired.value && !listFailed.value)
const requestedId = ref<number>()
const newlySaved = ref(false)
const reading = ref(false)
const result = ref<ReturnType<typeof forwardResults>>([])
const successful = computed(() => result.value.filter(item => item.success).length)
const time = (value: string) => value.replace('T', ' ').slice(0, 16)

const title = computed(() => {
  const row = current.value?.delegation
  return row
    ? `${t('流程转办详情')} · ${row.delegateName} · ${time(row.startsAt)} – ${time(row.endsAt)}`
    : t('流程转办详情')
})
let latestSearch = 0
let listRequest = 0
let detailRequest = 0
let session = 0

async function search(keyword: string) {
  const id = ++latestSearch
  searching.value = true
  try {
    const { data } = await api.candidates(keyword)
    if (id === latestSearch) {
      const selected = options.value.find(item => item.value === delegateUserId.value)
      options.value = data.map(user => ({ value: user.id, label: user.name }))
      if (selected && !options.value.some(item => item.value === selected.value))
        options.value.push(selected)
    }
  }
  catch {
    // 请求错误由统一拦截器显示。
  }
  finally {
    if (id === latestSearch)
      searching.value = false
  }
}
async function load() {
  const seq = ++listRequest
  listFailed.value = false
  loading.value = true
  try {
    const { data } = await api.delegations()
    if (seq === listRequest)
      rows.value = data
  }
  catch {
    if (seq === listRequest)
      listFailed.value = true
  }
  finally {
    if (seq === listRequest)
      loading.value = false
  }
}
function close() {
  if (saving.value)
    return
  detailRequest++
  newlySaved.value = false
  requestedId.value = undefined
  current.value = undefined
  chosen.value = []
  result.value = []
}
function open(id: number) {
  if (saving.value)
    return
  newlySaved.value = false
  result.value = []
  return read(id)
}
async function read(id: number) {
  const seq = ++detailRequest
  requestedId.value = id
  current.value = undefined
  chosen.value = []
  reading.value = true
  try {
    const { data } = await api.delegation(id)
    if (seq === detailRequest && data.delegation.id === id) {
      current.value = data
      newlySaved.value = false
    }
  }
  catch {
    // 无匹配详情时展示内联重试，不能沿用原记录。
  }
  finally {
    if (seq === detailRequest)
      reading.value = false
  }
}

async function save() {
  now.value = Date.now()
  if (saving.value || !delegateUserId.value || !valid.value)
    return
  saving.value = true
  const generation = session
  try {
    const { data } = await api.addDelegation({ delegateUserId: delegateUserId.value, startsAt: startsAt.value, endsAt: endsAt.value })
    if (generation !== session)
      return
    newlySaved.value = true
    startsAt.value = ''
    endsAt.value = ''
    window.$message.success(t('保存成功'))
    await Promise.all([
      load(),
      read(data.id),
    ])
  }
  catch (error) {
    if (generation !== session)
      return
    if (uncertainWrite(error))
      reviewRequired.value = true
    if (reviewRequired.value || (error && typeof error === 'object' && 'code' in error && error.code === 400))
      await load()
  }
  finally {
    if (generation === session)
      saving.value = false
  }
}
async function forward() {
  const row = current.value
  if (saving.value || !row || row.delegation.id !== requestedId.value)
    return
  const ids = [
    ...new Set(chosen.value),
  ]
  const byId = new Map(row.pending.map(todo => [todo.todoId, todo]))
  const selected = ids.flatMap(id => byId.get(id) ?? [])
  if (!ids.length || ids.length > forwardLimit || selected.length !== ids.length)
    return
  saving.value = true
  const generation = session
  const seq = detailRequest
  const id = row.delegation.id
  try {
    const { data } = await api.forward(id, ids)
    if (seq !== detailRequest)
      return
    result.value = forwardResults(selected, data)
    await read(id)
  }
  catch (error) {
    if (seq !== detailRequest)
      return
    if (error && typeof error === 'object' && 'code' in error && (error.code === 409 || error.code === 404)) {
      // 委托或待办在确认前已变化。重新核对可选项，不重放写请求。
      result.value = []
      await Promise.all([
        load(),
        read(id),
      ])
    }
    else if (uncertainWrite(error)) {
      result.value = forwardResults(selected, [])
      await read(id)
    }
  }
  finally {
    if (generation === session)
      saving.value = false
  }
}
async function end() {
  if (saving.value || !current.value || current.value.delegation.id !== requestedId.value)
    return
  saving.value = true
  const generation = session
  const id = current.value.delegation.id
  const seq = detailRequest
  try {
    await api.endDelegation(id)
    if (seq === detailRequest) {
      window.$message.success(t('已终止'))
      await Promise.all([
        load(),
        read(id),
      ])
    }
  }
  catch (error) {
    if (seq === detailRequest && uncertainWrite(error)) {
      window.$message.warning(t('操作结果待核实，请刷新后核对，避免重复操作。'))
      await Promise.all([
        load(),
        read(id),
      ])
    }
  }
  finally {
    if (generation === session)
      saving.value = false
  }
}

function invalidate() {
  session++
  detailRequest++
  saving.value = false
  close()
}
onDeactivated(invalidate)
onBeforeUnmount(() => {
  invalidate()
  latestSearch++
  listRequest++
})
onMounted(() => Promise.all([
  search(''),
  load(),
]))
</script>

<style scoped>
.delegation-items {
  max-height: min(28vh, 240px);
  overflow-y: auto;
  overflow-wrap: anywhere;
  overscroll-behavior: contain;
}
.delegation-items p + p {
  margin-top: 8px;
}

.delegation-date {
  border: 1px solid #8886;
  border-radius: 4px;
  background: transparent;
  max-width: 100%;
  padding: 6px 9px;
  color: inherit;
}
</style>
