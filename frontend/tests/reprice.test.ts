import { expect, it } from 'vitest'
import { newPriceDraft, priceDelta, priceIssue } from '../src/views/workbench/product-center/reprice'

it('切换规格不复用人民币金额，多个价格组合不擅自选择第一项', () => {
  const usd = { amount: '5', priceType: 'RETAIL', currency: 'USD' }
  const sku = {
    id: '9007199254740993',
    code: 'B',
    prices: [usd],
  }
  const draft = newPriceDraft({ pcl_next_price: '88', pcl_currency: 'CNY' }, sku)
  expect(draft).toMatchObject({ pcl_next_price: null, pcl_currency: 'USD' })
  expect(priceIssue(draft)).toBeTruthy()
  expect(newPriceDraft({}, {
    ...sku,
    prices: [
      usd,
      { ...usd, currency: 'EUR' },
    ],
  }).pcl_currency).toBeNull()
})

it('按服务端精度检查价格与币种，避免浮点溢出或舍入', () => {
  const draft = newPriceDraft({})
  for (const value of [
    '0',
    '0.000000',
    '1e2',
    '1.2345678',
    '123456789012345',
    '-1',
  ]) {
    expect(priceIssue({ ...draft, pcl_next_price: value })).toBeTruthy()
  }
  expect(priceIssue({ ...draft, pcl_next_price: '99999999999999.999999' })).toBe('')
  expect(priceIssue({ ...draft, pcl_next_price: '2', pcl_currency: 'usd' })).toBeTruthy()
  expect(priceDelta('3', '2')).toBe('-33.33%')
  expect(priceDelta('0.000001', '99999999999999.999999')).toBe('9999999999999999999800.00%')
})
