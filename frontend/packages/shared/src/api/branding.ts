// 系统名称等公开配置的获取与缓存（支持后台修改，全端动态展示）
import { request } from './client'

export interface SystemBranding {
  'system.name': string
  'system.short_name': string
  'system.company_name': string
  'system.copyright': string
  'system.logo_text': string
  'system.icp_owner': string
  'system.icp_code': string
  [key: string]: string
}

const FALLBACK: SystemBranding = {
  'system.name': '吊装业务管理系统',
  'system.short_name': '吊装系统',
  'system.company_name': '',
  'system.copyright': '',
  'system.logo_text': '吊装',
  // 备案信息兜底：接口异常时首页仍需展示，避免备案核查时空白
  'system.icp_owner': '济南鼎一盛吊装有限公司',
  'system.icp_code': '鲁ICP备2026066534号'
}

let cache: SystemBranding | null = null

export async function loadBranding(force = false): Promise<SystemBranding> {
  if (cache && !force) return cache
  try {
    cache = await request<SystemBranding>('/system/public-config')
  } catch {
    cache = FALLBACK
  }
  return cache
}

export function getBranding(): SystemBranding {
  return cache ?? FALLBACK
}

export function systemName(): string {
  return getBranding()['system.name'] ?? FALLBACK['system.name']
}

/** 工信部备案查询地址（首页备案号必须可跳转核验） */
export const ICP_URL = 'https://beian.miit.gov.cn'

/** 主办单位名称（备案主体） */
export function icpOwner(): string {
  return getBranding()['system.icp_owner'] || FALLBACK['system.icp_owner']
}

/** ICP 备案号 */
export function icpCode(): string {
  return getBranding()['system.icp_code'] || FALLBACK['system.icp_code']
}
