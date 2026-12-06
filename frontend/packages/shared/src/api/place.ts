// 常用施工地点域接口封装（管理端增删 + 移动端/管理端读取）
import { request } from './client'

/** 常用施工地点，字段与后端 CommonPlace 一致 */
export interface CommonPlace {
  id: number
  /** 所属客户 id；null 表示全公司通用地点 */
  customerId: number | null
  /** 所属客户名称（后台列表展示） */
  customerName?: string | null
  placeName: string
  /** 经度（GCJ-02），可空 */
  longitude: number | null
  /** 纬度（GCJ-02），可空 */
  latitude: number | null
  sortOrder: number
  createdAt: string
  updatedAt: string
}

export interface CommonPlaceUpsertRequest {
  /** 所属客户 id：留空表示全公司通用地点 */
  customerId?: number
  placeName: string
  longitude?: number
  latitude?: number
  sortOrder?: number
}

/** 全量地点列表（keyword 可选模糊过滤），按 sort_order 降序 */
export function listCommonPlaces(keyword?: string, customerId?: number) {
  const query: Record<string, string | number> = {}
  if (keyword) query.keyword = keyword
  if (customerId != null) query.customerId = customerId
  return request<CommonPlace[]>('/place/common-places', {
    method: 'GET',
    query: Object.keys(query).length ? query : undefined,
  })
}

/** 客户端常用地点：本客户历史工单中使用过的施工地点（含经纬度，最近使用在前） */
export interface MyPlace {
  placeName: string
  longitude: number | null
  latitude: number | null
}

/** 我的常用地点：客户调用返回本客户历史工单地点；管理员可传 customerId 查指定客户的历史地点 */
export function listMyPlaces(customerId?: number) {
  return request<MyPlace[]>('/place/my-places', {
    query: customerId ? { customerId } : undefined,
  })
}

/** 新增地点（仅管理员） */
export function createCommonPlace(data: CommonPlaceUpsertRequest) {
  return request<CommonPlace>('/place/common-places', {
    method: 'POST',
    body: data,
  })
}

/** 删除地点（仅管理员） */
export function deleteCommonPlace(id: number) {
  return request<void>(`/place/common-places/${id}`, {
    method: 'DELETE',
  })
}
