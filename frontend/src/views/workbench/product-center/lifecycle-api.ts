import type { AxiosResponse } from 'axios'
import type { ConfigDetail, ConfigSummary, ConfigWrite, FieldChoice, FileRef, FlowAction, LifecycleView, OperationSummary, ProductSummary, ProductWrite, RoleChoice, Sku, StartOperation, Submission } from './lifecycle-model'
import { request } from '@/utils'

interface Result<T> { data: T }
interface Page<T> { pageData: T[], total: number }
interface Pagination { pageNo: number, pageSize: number }
interface Selection { nodeKey?: string, operationId?: string }

const products = '/workbench/products'
const configs = '/workbench/product-lifecycle-definitions'
const workflow = '/workflow/instances'
const quiet = { needTip: false, headers: {} }
const downloadOptions = { responseType: 'blob' as const, keepAttachmentResponse: true }

export const lifecycleApi = {
  list: (params: Pagination): Promise<Result<Page<ProductSummary>>> => request.get(products, { ...quiet, params }),
  create: (body: ProductWrite): Promise<Result<ProductSummary>> => request.post(products, body, quiet),
  view: (id: string, params: Selection): Promise<Result<LifecycleView>> => request.get(`${products}/${id}/lifecycle`, { ...quiet, params }),
  submit: (id: string, body: Submission, params: Selection): Promise<Result<LifecycleView>> =>
    request.post(`${products}/${id}/lifecycle/actions/submit`, body, { ...quiet, params }),
  skus: (id: string): Promise<Result<Sku[]>> => request.get(`${products}/${id}/skus`, quiet),
  startOperation: (id: string, body: StartOperation): Promise<Result<OperationSummary>> => request.post(`${products}/${id}/operations`, body, quiet),
  flowAction: (id: string, action: 'reject' | 'cancel' | 'recall', body: FlowAction): Promise<Result<unknown>> =>
    request.post(`${workflow}/${id}/actions/${action}`, body, quiet),
  upload: (instance: string, task: string, field: string, file: File): Promise<Result<FileRef>> => {
    const form = new FormData()
    form.append('file', file)
    return request.post(`${workflow}/${instance}/tasks/${task}/attachments/${encodeURIComponent(field)}`, form, quiet)
  },
  download: (instance: string, ref: FileRef) => request.get<Blob, AxiosResponse<Blob>>(
    `${workflow}/${instance}/attachments/${ref.documentId}/${ref.versionId}`,
    downloadOptions,
  ),
}

export const configApi = {
  list: (params: Pagination): Promise<Result<Page<ConfigSummary>>> => request.get(configs, { ...quiet, params }),
  detail: (id: string): Promise<Result<ConfigDetail>> => request.get(`${configs}/${id}`, quiet),
  create: (body: ConfigWrite): Promise<Result<ConfigDetail>> => request.post(configs, body, quiet),
  edit: (id: string, body: ConfigWrite): Promise<Result<ConfigDetail>> => request.patch(`${configs}/${id}`, body, quiet),
  transition: (id: string, action: 'publish' | 'retire', version: number): Promise<Result<ConfigDetail>> =>
    request.post(`${configs}/${id}/${action}`, { version }, quiet),
  fields: (): Promise<Result<FieldChoice[]>> => request.get(`${configs}/fields`, quiet),
  roles: (): Promise<Result<RoleChoice[]>> => request.get(`${configs}/roles`, quiet),
}
