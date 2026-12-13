import type { Origin, Scope, TodoQuery } from '../api'
import type { DimensionFilter } from '../model'
import type { DateRange } from '@/utils/businessDate'
import { dimensionQuery, originLabels, statusLabels } from '../model'

export interface TodoFilters {
  search: string
  origin: Origin | null
  status: TodoQuery['status'] | null
  dateField: 'due' | 'plan'
  dateRange: DateRange
  includeCompleted: boolean
  dimensionFilters: DimensionFilter
}

export function entryFilters(query: Record<string, unknown>) {
  const unscheduled = query.unscheduled === '1'
  const scope: Scope = query.scope === 'created'
    ? 'created'
    : 'mine'
  const filters: TodoFilters = {
    search: '',
    origin: typeof query.origin === 'string' && Object.hasOwn(originLabels, query.origin)
      ? query.origin as Origin
      : null,
    status: unscheduled
      ? 'UNSCHEDULED'
      : query.status === 'TODAY' || query.status === 'OVERDUE'
        ? query.status
        : null,
    dateField: 'due',
    dateRange: null,
    includeCompleted: unscheduled && query.includeCompleted === 'true',
    dimensionFilters: dimensionQuery(query),
  }
  return { scope, filters, unscheduled }
}

export function savedEnums(value: unknown) {
  const result: Pick<Partial<TodoFilters>, 'origin' | 'status'> = {}
  if (!value || typeof value !== 'object')
    return result
  if ('origin' in value && typeof value.origin === 'string' && Object.hasOwn(originLabels, value.origin))
    result.origin = value.origin as Origin
  if ('status' in value && typeof value.status === 'string' && (Object.hasOwn(statusLabels, value.status) || ['TODAY', 'OVERDUE', 'UNSCHEDULED'].includes(value.status)))
    result.status = value.status as TodoFilters['status']
  return result
}

export function snapshot(input: TodoFilters): TodoFilters {
  return {
    ...input,
    search: input.search.trim(),
    dateRange: input.dateRange
      ? [...input.dateRange]
      : null,
    dimensionFilters: dimensionQuery(input.dimensionFilters),
  }
}

export function toQuery(state: TodoFilters, scope: Scope, unscheduled: boolean): TodoQuery {
  return {
    scope,
    keyword: state.search,
    origin: state.origin ?? undefined,
    status: state.status ?? undefined,
    dateField: state.dateField,
    fromDate: state.dateRange?.[0] ?? undefined,
    toDate: state.dateRange?.[1] ?? undefined,
    includeCompleted: unscheduled && state.status === 'UNSCHEDULED'
      ? state.includeCompleted
      : undefined,
    ...state.dimensionFilters,
  }
}
