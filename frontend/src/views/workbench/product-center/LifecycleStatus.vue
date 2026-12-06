<template>
  <n-tag class="status-tag" :size="size" :type="appearance.type" :title="label ? t(statusLabel(status)) : undefined">
    <span class="status-content">
      <span class="status-label">
        <i class="status-icon" :class="appearance.icon" aria-hidden="true" />
        <span>{{ label ?? t(statusLabel(status)) }}</span>
      </span>
      <slot />
    </span>
  </n-tag>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { statusLabel } from './lifecycle-model'

const props = withDefaults(defineProps<{ status: string, size?: 'tiny' | 'small', label?: string }>(), { size: 'small' })

interface Appearance { type: 'default' | 'primary' | 'success' | 'warning' | 'error', icon: string }
const completed: Appearance = { type: 'success', icon: 'i-fe:check-circle' }
const processing: Appearance = { type: 'primary', icon: 'i-fe:edit' }
const waiting: Appearance = { type: 'default', icon: 'i-fe:clock' }
const available: Appearance = { type: 'primary', icon: 'i-fe:play' }
const held: Appearance = { type: 'warning', icon: 'i-fe:pause' }
const closed: Appearance = { type: 'default', icon: 'i-fe:disabled' }
const appearances: Partial<Record<string, Appearance>> = {
  ACTIVE: processing,
  IN_PROGRESS: processing,
  RUNNING: processing,
  WAITING_APPROVAL: processing,
  DONE: completed,
  COMPLETED: completed,
  APPROVED: completed,
  APPLIED: completed,
  LISTED: completed,
  DELISTED: closed,
  AVAILABLE: available,
  READY: available,
  STARTED: available,
  WAITING_ASSIGNMENT: held,
  PENDING_EFFECT: held,
  RECALLED: held,
  WITHDRAWN: held,
  RETURNED: { type: 'warning', icon: 'i-fe:arrow-left' },
  ADVANCED: { type: 'success', icon: 'i-fe:arrow-right' },
  ASSIGNED: { type: 'primary', icon: 'i-fe:user' },
  BLOCKED: closed,
  UNAVAILABLE: closed,
  CANCELLED: { type: 'error', icon: 'i-fe:disabled' },
}
const appearance = computed(() => appearances[props.status] ?? waiting)
</script>

<style scoped>
.status-tag {
  height: auto;
  min-height: var(--n-height);
  min-width: 0;
  white-space: normal;
}
.status-content {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px 8px;
  min-width: 0;
}
.status-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.status-icon {
  flex: none;
}
</style>
