// 客户档案与联系人域接口封装（管理端专用）
import { request } from './client'
import type { PageData } from '../index'

/** 客户档案，字段与后端 Customer 一致 */
export interface Customer {
  id: number
  customerNo: string
  name: string
  /** COMPANY / PERSON */
  type: string
  creditCode: string | null
  industry: string | null
  address: string | null
  phone: string
  /** PENDING / APPROVED / REJECTED */
  auditStatus: string
  /** ACTIVE / DISABLED */
  status: string
  /** 绑定登录账号 sys_user.id，null 表示未创建 */
  userId: number | null
  remark: string | null
  createdAt: string
  updatedAt: string
}

export interface CustomerContact {
  id: number
  customerId: number
  /** 绑定登录账号 sys_user.id，null 表示未建号 */
  userId: number | null
  name: string
  gender: string | null
  position: string | null
  phone: string
  wechat: string | null
  email: string | null
  /** 1 默认 / 0 普通 */
  isDefault: number
  remark: string | null
  createdAt: string
  updatedAt: string
}

export interface CustomerUpsertRequest {
  name: string
  /** COMPANY / PERSON */
  type: string
  creditCode?: string
  industry?: string
  address?: string
  phone: string
  remark?: string
  /** 创建时是否顺带创建登录账号 */
  createAccount?: boolean
  /** 登录账号初始密码（仅创建账号时生效，选填，≥6 位） */
  initialPassword?: string
}

export interface ContactUpsertRequest {
  customerId: number
  name: string
  phone: string
  gender?: string
  position?: string
  wechat?: string
  email?: string
  isDefault?: number
  remark?: string
  /** 创建时同时为该联系人创建登录账号（企业多联系人独立提报） */
  createAccount?: boolean
  /** 登录账号初始密码（选填，≥6 位） */
  initialPassword?: string
}

export function pageCustomers(query: { name?: string; phone?: string; status?: string; pageNum?: number; pageSize?: number }) {
  return request<PageData<Customer>>('/customer/customers', { query })
}

export function createCustomer(body: CustomerUpsertRequest) {
  return request<Customer>('/customer/customers', { method: 'POST', body })
}

export function updateCustomer(id: number | string, body: CustomerUpsertRequest) {
  return request<Customer>(`/customer/customers/${id}`, { method: 'PUT', body })
}

export function deleteCustomer(id: number | string) {
  return request<void>(`/customer/customers/${id}`, { method: 'DELETE' })
}

/** 客户端：读取本客户联系人（下单页预设选择用） */
export function listMyContacts() {
  return request<CustomerContact[]>('/customer/my-contacts')
}

export function listContacts(customerId: number | string) {
  return request<CustomerContact[]>(`/customer/customers/${customerId}/contacts`)
}

export function createContact(body: ContactUpsertRequest) {
  return request<CustomerContact>('/customer/contacts', { method: 'POST', body })
}

export function updateContact(id: number | string, body: ContactUpsertRequest) {
  return request<CustomerContact>(`/customer/contacts/${id}`, { method: 'PUT', body })
}

/** 为已有联系人补建 / 绑定登录账号（管理员绑定入口） */
export function createContactAccount(id: number | string, initialPassword?: string) {
  return request<CustomerContact>(`/customer/contacts/${id}/account`, {
    method: 'POST',
    body: initialPassword ? { initialPassword } : {}
  })
}

export function deleteContact(id: number | string) {
  return request<void>(`/customer/contacts/${id}`, { method: 'DELETE' })
}
