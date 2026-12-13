import axios from 'axios'
import { setupInterceptors } from './interceptors'

export function createAxios(options = {}) {
  const defaultOptions = {
    baseURL: import.meta.env.VITE_AXIOS_BASE_URL,
    timeout: 12000,
  }
  const service = axios.create({
    ...defaultOptions,
    ...options,
  })
  setupInterceptors(service)
  return service
}

// 列表及元数据由页面展示失败与重试。受保护请求仍由拦截器处理会话失效。
export const inlineRead = { needTip: false, headers: {} }

export const request = createAxios()

export const mockRequest = createAxios({
  baseURL: '/mock-api',
})
