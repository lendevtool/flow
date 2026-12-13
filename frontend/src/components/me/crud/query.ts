import { toRaw } from 'vue'

type Filters = Record<string, unknown>

/** 仅复制查询值，避免函数、请求配置及组件实例进入下次请求。 */
function copyValue(value: unknown): unknown {
  if (value == null || ['string', 'number', 'boolean'].includes(typeof value))
    return value
  if (value instanceof Date)
    return new Date(value.getTime())
  if (Array.isArray(value))
    return value.map(copyValue)
  if (typeof value === 'object' && Object.getPrototypeOf(toRaw(value)) === Object.prototype)
    return querySnapshot(value as Filters)
}

export function querySnapshot(filters: Filters): Filters {
  return Object.fromEntries(Object.keys(filters).sort().flatMap((key) => {
    const value = copyValue(filters[key])
    return value === undefined
      ? []
      : [
          [key, value],
        ]
  }))
}

export function readPage(data: unknown) {
  if (Array.isArray(data))
    return { rows: data, total: data.length }
  if (data && typeof data === 'object' && 'pageData' in data && Array.isArray(data.pageData)
    && 'total' in data && typeof data.total === 'number' && Number.isSafeInteger(data.total)
    && data.total >= data.pageData.length) {
    return { rows: data.pageData, total: data.total }
  }
  throw new TypeError('Invalid list response')
}
