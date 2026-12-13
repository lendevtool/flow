import type { Sku, Values } from './lifecycle-model'
import { t } from '@/i18n'

export function activePrices(sku?: Sku) {
  return sku?.prices?.filter(price => !price.validTo) ?? []
}

/** 新规格只继承本节点初值，不能把前一笔申请或首发价当成新价格。 */
export function newPriceDraft(initial: Values, sku?: Sku): Values {
  const prices = activePrices(sku)
  const price = prices.length === 1
    ? prices[0]
    : undefined
  return {
    ...initial,
    pcl_next_price: null,
    pcl_price_type: price?.priceType ?? (prices.length ? null : 'RETAIL'),
    pcl_currency: price?.currency ?? (prices.length ? null : 'CNY'),
  }
}

function amount(value: unknown) {
  const text = String(value)
  if (!/^\d{1,14}(?:\.\d{1,6})?$/.test(text))
    return null
  const [whole, fraction = ''] = text.split('.')
  return BigInt(whole + fraction.padEnd(6, '0'))
}

export function priceIssue(values: Values) {
  if (!/^[\w-]{1,32}$/.test(String(values.pcl_price_type ?? '')))
    return t('价格类型限 1 至 32 位字母、数字、下划线或连字符')
  if (!/^[A-Z]{3}$/.test(String(values.pcl_currency ?? '')))
    return t('请输入三位大写币种编码')
  if (!amount(values.pcl_next_price))
    return t('价格须大于零，最多 14 位整数和 6 位小数')
  return ''
}

/** 金额统一放大 10^6 倍，按绝对值四舍五入到百分比小数点后两位。 */
export function priceDelta(previous: string | undefined, next: unknown) {
  const a = amount(previous)
  const b = amount(next)
  if (!a || !b)
    return t('不可比较')
  const diff = a > b
    ? a - b
    : b - a
  const units = (diff * 10000n + a / 2n) / a
  return `${a > b && units
    ? '-'
    : ''}${units / 100n}.${String(units % 100n).padStart(2, '0')}%`
}
