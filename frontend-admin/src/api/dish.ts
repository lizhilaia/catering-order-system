import http from '@/api/http'
import type { PageResult } from '@/api/store'

/** 菜品排序取值，与后端 DishSort 白名单一一对应；非法值后端返回 4001。 */
export const DISH_SORTS = [
  { value: 'sort_asc', label: '默认（排序号）' },
  { value: 'sort_desc', label: '排序号倒序' },
  { value: 'price_asc', label: '价格从低到高' },
  { value: 'price_desc', label: '价格从高到低' },
  { value: 'name_asc', label: '名称' },
  { value: 'updated_desc', label: '最近更新' }
] as const

export type DishSort = (typeof DISH_SORTS)[number]['value']

export interface DishCategoryVO {
  id: number
  storeId: number
  categoryName: string
  sortNo: number
  status: number
  statusLabel: string
  dishCount: number
}

export interface DishCategorySavePayload {
  categoryName: string
  sortNo: number
}

export interface DishSkuVO {
  id: number
  dishId: number
  skuName: string
  priceExtra: number
  salePrice: number
  stock: number
  soldOut: boolean
  status: number
  sortNo: number
}

/** 提交用的规格：id 为空表示新增；全量保存时未提交的既有规格会被逻辑删除。 */
export interface DishSkuPayload {
  id?: number
  skuName: string
  priceExtra: number
  stock: number
  sortNo?: number
}

export interface DishVO {
  id: number
  storeId: number
  categoryId: number
  categoryName: string
  dishName: string
  imageUrl: string
  price: number
  unit: string
  description: string
  status: number
  statusLabel: string
  sortNo: number
  minPrice: number
  priceFrom: boolean
  soldOut: boolean
  skus: DishSkuVO[] | null
}

export interface DishSavePayload {
  categoryId: number
  dishName: string
  imageUrl: string
  price: number
  unit: string
  description: string
  sortNo: number
  skus: DishSkuPayload[]
}

export interface DishQuery {
  storeId?: number
  categoryId?: number
  status?: number
  sort?: DishSort
  pageNum?: number
  pageSize?: number
}

/** 分类列表最多返回 100 条，菜品编辑抽屉的分类下拉直接复用该接口，不另建 /options。 */
export const CATEGORY_PAGE_SIZE = 100

export const dishCategoryApi = {
  page: (params: { storeId?: number; pageNum?: number; pageSize?: number }) =>
    http
      .get<never, PageResult<DishCategoryVO>>('/admin/dish-categories', {
        params: { pageNum: 1, pageSize: CATEGORY_PAGE_SIZE, ...params }
      })
      .then((data) => data as PageResult<DishCategoryVO>),
  create: (storeId: number, payload: DishCategorySavePayload) =>
    http
      .post<never, DishCategoryVO>('/admin/dish-categories', payload, { params: { storeId } })
      .then((data) => data as DishCategoryVO),
  update: (categoryId: number, payload: DishCategorySavePayload) =>
    http
      .put<never, DishCategoryVO>(`/admin/dish-categories/${categoryId}`, payload)
      .then((data) => data as DishCategoryVO),
  updateStatus: (categoryId: number, status: number) =>
    http
      .patch<never, DishCategoryVO>(`/admin/dish-categories/${categoryId}/status`, { status })
      .then((data) => data as DishCategoryVO),
  remove: (categoryId: number) => http.delete<never, void>(`/admin/dish-categories/${categoryId}`)
}

export interface DishTemplatePublishResult {
  storeId: number
  storeName: string
  categoriesCreated: number
  categoriesUpdated: number
  dishesCreated: number
  dishesUpdated: number
  skusCreated: number
  skusUpdated: number
}

export interface DishTemplatePublishPayload {
  storeIds: number[]
  defaultStock?: number
}

/** 总部菜库下发（仅 HQ_ADMIN）：把 storeId=0 的模板下发到所选门店。 */
export const dishTemplateApi = {
  publish: (payload: DishTemplatePublishPayload) =>
    http
      .post<never, { results: DishTemplatePublishResult[] }>('/admin/dish-templates/publish', payload)
      .then((data) => data as { results: DishTemplatePublishResult[] })
}

export const dishApi = {
  page: (params: DishQuery) =>
    http
      .get<never, PageResult<DishVO>>('/admin/dishes', { params })
      .then((data) => data as PageResult<DishVO>),
  detail: (dishId: number) =>
    http.get<never, DishVO>(`/admin/dishes/${dishId}`).then((data) => data as DishVO),
  create: (storeId: number, payload: DishSavePayload) =>
    http
      .post<never, DishVO>('/admin/dishes', payload, { params: { storeId } })
      .then((data) => data as DishVO),
  update: (dishId: number, payload: DishSavePayload) =>
    http.put<never, DishVO>(`/admin/dishes/${dishId}`, payload).then((data) => data as DishVO),
  updateStatus: (dishId: number, status: number) =>
    http.patch<never, DishVO>(`/admin/dishes/${dishId}/status`, { status }).then((data) => data as DishVO),
  remove: (dishId: number) => http.delete<never, void>(`/admin/dishes/${dishId}`),
  listSkus: (dishId: number) =>
    http.get<never, DishSkuVO[]>(`/admin/dishes/${dishId}/skus`).then((data) => data as DishSkuVO[]),
  addSku: (dishId: number, payload: DishSkuPayload) =>
    http
      .post<never, DishSkuVO>(`/admin/dishes/${dishId}/skus`, payload)
      .then((data) => data as DishSkuVO),
  updateSku: (dishId: number, skuId: number, payload: DishSkuPayload) =>
    http
      .put<never, DishSkuVO>(`/admin/dishes/${dishId}/skus/${skuId}`, payload)
      .then((data) => data as DishSkuVO),
  updateStock: (dishId: number, skuId: number, stock: number) =>
    http
      .patch<never, DishSkuVO>(`/admin/dishes/${dishId}/skus/${skuId}/stock`, { stock })
      .then((data) => data as DishSkuVO),
  removeSku: (dishId: number, skuId: number) =>
    http.delete<never, void>(`/admin/dishes/${dishId}/skus/${skuId}`)
}

/** 图片上传：multipart；storeId 由服务端按令牌决定，总部须显式传。返回相对 URL。 */
export const uploadApi = {
  image: (storeId: number | undefined, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return http
      .post<never, string>('/admin/uploads/images', form, {
        params: storeId === undefined ? {} : { storeId },
        headers: { 'Content-Type': 'multipart/form-data' }
      })
      .then((data) => data as string)
  }
}

/** 图片相对 URL → 可直接用于 <img src> 的地址。上传接口只返回相对路径，不带域名。 */
export function imageSrc(url: string): string {
  if (!url) return ''
  return url.startsWith('/') ? url : `/${url}`
}