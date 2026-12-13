<template>
  <n-modal v-model:show="nav.open" preset="card" :title="t('搜索菜单')" style="width:min(600px,94vw)" @after-enter="input?.focus()">
    <div data-menu-search>
      <input ref="input" v-model="term" role="combobox" class="search-input" :placeholder="t('输入菜单名称或编码')" :aria-label="t('搜索菜单')" aria-controls="menu-options" aria-expanded="true" aria-autocomplete="list" :aria-activedescendant="active ? `option-${active}` : undefined" @keydown="keyDown">
      <div id="menu-options" ref="list" class="mt-8 overflow-y-auto" style="max-height:min(54dvh,520px)" role="listbox" :aria-label="t('搜索结果')">
        <div v-for="item in results" :key="item.code" role="presentation" class="menu-row flex items-center gap-8 rounded-6 px-8" :class="{ active: active === item.code }">
          <div :id="`option-${item.code}`" role="option" :aria-selected="active === item.code" class="min-w-0 flex-1 cursor-pointer py-8" @click="nav.navigate(item.code)">
            <div class="break-words font-600">
              {{ item.title }}
            </div>
            <n-text v-if="item.ancestors.length" depth="3" class="text-12">
              {{ item.ancestors.join(' / ') }}
            </n-text>
          </div>
          <FavoriteButton :code="item.code" />
        </div>
      </div>
      <n-empty v-if="!results.length" class="py-16" :description="t('未找到可访问的菜单')">
        <template #extra>
          <n-button @click="term = ''; input?.focus()">
            {{ t('清空') }}
          </n-button>
        </template>
      </n-empty>
      <n-text depth="3" class="mt-12 block text-12">
        {{ t('↑ ↓ 选择，Enter 打开，Esc 关闭') }}
      </n-text>
    </div>
  </n-modal>
  <n-modal :show="!!nav.external" preset="card" :title="t('请选择打开方式')" style="width:min(440px,94vw)" @update:show="nav.choosing = ''">
    <p class="mb-16 break-all">
      {{ nav.external?.external?.url }}
    </p>
    <n-space justify="end">
      <n-button @click="nav.choosing = ''">
        {{ t('取消') }}
      </n-button>
      <n-button @click="nav.navigate(nav.choosing, 'embed')">
        {{ t('在本站内嵌打开') }}
      </n-button>
      <n-button type="primary" @click="nav.navigate(nav.choosing, 'outside')">
        {{ t('外部打开') }}
      </n-button>
    </n-space>
  </n-modal>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { t } from '@/i18n'
import FavoriteButton from './FavoriteButton.vue'
import { searchMenu } from './menu'
import { useNavigation } from './navigation'

const nav = useNavigation()
const input = ref<HTMLInputElement>()
const list = ref<HTMLElement>()
const term = ref('')
const active = ref('')
const results = computed(() => searchMenu(nav.entries, term.value, [
  ...nav.favorites,
  ...nav.recent,
]))
watch([
  term,
  () => nav.open,
], () => {
  if (!nav.open)
    term.value = ''
  active.value = results.value[0]?.code ?? ''
  if (list.value)
    list.value.scrollTop = 0
})
watch(results, (rows) => {
  if (!rows.some(item => item.code === active.value))
    active.value = ''
})
function keyDown(event: KeyboardEvent) {
  if (event.defaultPrevented || event.isComposing || event.keyCode === 229 || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey)
    return
  if (event.key === 'Enter' && !event.repeat && active.value && results.value.some(item => item.code === active.value)) {
    event.preventDefault()
    void nav.navigate(active.value)
  }
  const rows = results.value
  if (!rows.length || !['ArrowDown', 'ArrowUp'].includes(event.key))
    return
  event.preventDefault()
  const current = rows.findIndex(item => item.code === active.value)
  const step = event.key === 'ArrowDown'
    ? 1
    : -1
  active.value = rows[((current < 0 && step < 0
    ? 0
    : current) + step + rows.length) % rows.length].code
  void nextTick(() => document.getElementById(`option-${active.value}`)?.scrollIntoView({ block: 'nearest' }))
}
</script>

<style scoped>
.search-input {
  display: block;
  width: 100%;
  padding: 10px 12px;
  border: 1px solid #8888;
  border-radius: 6px;
  color: inherit;
  background: transparent;
}
.search-input:focus {
  outline: 2px solid rgb(var(--primary-color));
}
.menu-row:hover {
  background: rgba(127, 127, 127, 0.06);
}
.menu-row.active {
  background: rgba(127, 127, 127, 0.14);
}
.menu-row.active {
  box-shadow: inset 3px 0 rgb(var(--primary-color));
}
</style>
