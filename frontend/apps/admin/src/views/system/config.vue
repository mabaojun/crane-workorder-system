<template>
  <div>
    <el-alert type="info" :closable="false" show-icon class="notice">
      <template #title>
        「系统名称」为本项目核心配置：修改 system.name 并保存后，全端（后台 / 客户端 / 司机端）的标题与页面展示将同步生效。system / map / auth / ai / sms 五组支持在线编辑（含高德 API、AI 接入与短信通道），其余组只读。
      </template>
    </el-alert>

    <el-card
      v-for="group in groups"
      :key="group.name"
      shadow="never"
      class="page-card"
    >
      <template #header>{{ group.label }}</template>
      <el-table :data="group.items" border size="small">
        <el-table-column label="配置键" prop="configKey" width="220" />
        <el-table-column label="说明" min-width="200">
          <template #default="{ row }">{{ rowTip(row) }}</template>
        </el-table-column>
        <el-table-column label="配置值" min-width="240">
          <template #default="{ row }">
            <template v-if="isSwitch(row)">
              <el-switch
                :model-value="row.configValue === 'true'"
                active-text="开启"
                inactive-text="关闭"
                @change="(val: boolean) => onSwitchChange(row, val)"
              />
            </template>
            <template v-else-if="editable(row)">
              <el-input
                v-model="row.configValue"
                size="small"
                :show-password="row.configKey.endsWith('api_key') || row.configKey.endsWith('secret_key')"
                :disabled="editingKey !== null && editingKey !== row.configKey"
              />
            </template>
            <template v-else>{{ row.configValue }}</template>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="140">
          <template #default="{ row }">{{ fmtTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column v-if="isEditableGroup(group.name)" label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <template v-if="editingKey === row.configKey">
              <el-button size="small" text type="success" @click="saveRow(row)">保存</el-button>
              <el-button size="small" text @click="cancelEdit(row)">取消</el-button>
            </template>
            <el-button
              v-else-if="!isSwitch(row)"
              size="small"
              text
              type="primary"
              @click="beginEdit(row)"
            >编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { listConfigs, updateConfig, type SysConfig } from '@crane/shared/api/iam'
import { loadBranding, systemName } from '@crane/shared/api/branding'
import { fmtTime } from '../../utils/format'

interface ConfigGroup {
  name: string
  label: string
  items: SysConfig[]
}

const configs = ref<SysConfig[]>([])
const loading = ref(false)
const editingKey = ref<string | null>(null)
const backupValue = ref('')

/** 允许行内编辑的配置组 */
const EDITABLE_GROUPS = ['system', 'map', 'auth', 'ai', 'sms']
/** 这些组的配置值允许清空（如清掉地图 Key / AI 接入信息） */
const EMPTY_VALUE_OK_GROUPS = ['map', 'auth', 'ai', 'sms']
/** 布尔开关类配置：true / false 字符串 */
const AUTH_SWITCH_KEY = 'auth.password_login_enabled'

const GROUP_LABEL: Record<string, string> = {
  system: '系统信息（可编辑）',
  map: '地图配置（可编辑）',
  auth: '登录配置（可编辑）',
  ai: 'AI 服务配置（可编辑，OpenAI 兼容接口）',
  sms: '短信通知（可编辑）'
}

/** ai 组各项说明（接入信息 + 简报/日报调度参数） */
const AI_TIPS: Record<string, string> = {
  'ai.enabled': 'AI 接入总开关，关闭时所有 AI 功能不调用外部接口（工作台/大屏「生成 AI 报告」也会被拒绝）',
  'ai.api_base_url': 'OpenAI 兼容接口 Base URL，如 https://api.deepseek.com 或 https://api.openai.com/v1（自动拼接 /chat/completions）',
  'ai.api_key': 'OpenAI 兼容接口 API Key，仅后台可见，不下发前端',
  'ai.model': '模型名称，如 deepseek-chat / deepseek-reasoner / gpt-4o-mini',
  'ai.mock': '演示模式：开启后不调用外部接口，返回固定演示文本（联调演示用）',
  'ai.timeout_seconds': 'AI 单次调用超时时间（秒）',
  'ai.daily_run_time': 'AI 日报每日执行时间（HH:mm），由后端调度任务读取',
  'ai.briefing_retention_days': 'AI 简报保留天数，超期自动清理',
  'ai.report_prompt': 'AI 日报提示词模板（支持占位符）：{date} 日期、{orderToday} 今日新增工单、{completedToday} 完成、{inProgress} 进行中、{pendingAccept} 待接单、{suspended} 暂停、{cancelled} 取消、{alarmCount} 报警数、{alarmTop} 报警分布、{exceptionToday} 异常上报、{demandPending} 待处理需求、{vehicleBusy} 作业车辆、{vehicleThird} 第三方外出、{vehicleMaintenance} 维保、{vehicleIdle} 空闲'
}

/** sms 组各项说明（事件开关 / 收件人 / 腾讯云通道 / 模板参数） */
const SMS_TIPS: Record<string, string> = {
  'sms.enabled': '短信通知总开关；关闭后所有短信事件都不发送',
  'sms.mock': '模拟模式：开启后只写通知记录并打日志，不调用真实通道、不计费；联调完成后再关闭',
  'sms.provider': '短信通道，目前支持 tencent（腾讯云短信）',
  'sms.tencent.secret_id': '腾讯云访问密钥 SecretId，仅后台可见',
  'sms.tencent.secret_key': '腾讯云访问密钥 SecretKey，仅后台可见',
  'sms.tencent.sdk_app_id': '短信应用 SdkAppId（短信控制台 → 应用管理）',
  'sms.tencent.sign_name': '短信签名内容（需已审核通过）',
  'sms.tencent.region': '短信接口地域，默认 ap-guangzhou',
  'sms.tpl.demand_created': '客户下单通知管理员模板；参数顺序：客户名、需求单号、联系电话、施工地址、期望时间',
  'sms.tpl.order_dispatched': '工单下发提醒司机模板；参数顺序：工单号、任务名、客户名、客户电话、施工地址、计划时间',
  'sms.tpl.order_accepted': '接单成功通知客户模板；参数顺序：工单号、任务名、司机姓名、司机电话、车牌号、施工地址、计划时间',
  'sms.admin_phones': '接收客户下单短信的管理员手机号，英文逗号分隔；留空表示发送给全部启用管理员',
  'sms.event.demand_created': '客户下单后是否给管理员发短信',
  'sms.event.order_dispatched': '工单下发/改派后是否提醒司机接单',
  'sms.event.order_accepted': '司机接单后是否给下单客户发短信'
}

/** map 组各项说明（与后端代理 / 前端渲染 / mock 联调方式对应） */
const MAP_TIPS: Record<string, string> = {
  'map.amap.web_key': '填高德 Web 服务 Key，供后端代理逆地理编码与 POI 关键词搜索',
  'map.amap.jsapi_key': '填高德 JSAPI Key，供前端地图选点渲染',
  'map.amap.security_jscode': '填高德 JSAPI 安全密钥，与 jsapi_key 配套使用',
  'map.mock': 'true 时后端返回模拟数据，便于无 Key 联调'
}

const groups = computed<ConfigGroup[]>(() => {
  const map = new Map<string, SysConfig[]>()
  for (const c of configs.value) {
    const key = c.groupName || 'other'
    if (!map.has(key)) map.set(key, [])
    map.get(key)!.push(c)
  }
  const ordered: ConfigGroup[] = []
  for (const [name, items] of map) {
    ordered.push({ name, label: GROUP_LABEL[name] || `${name}（只读）`, items })
  }
  // 可编辑组置顶：system → map → auth，其余按名称排序
  ordered.sort((a, b) => {
    const ia = EDITABLE_GROUPS.indexOf(a.name)
    const ib = EDITABLE_GROUPS.indexOf(b.name)
    const ra = ia === -1 ? 99 : ia
    const rb = ib === -1 ? 99 : ib
    if (ra !== rb) return ra - rb
    return a.name.localeCompare(b.name)
  })
  return ordered
})

onMounted(load)

async function load() {
  loading.value = true
  try {
    configs.value = await listConfigs()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '配置加载失败')
  } finally {
    loading.value = false
  }
}

function isEditableGroup(name: string) {
  return EDITABLE_GROUPS.includes(name)
}

function editable(row: SysConfig) {
  return isEditableGroup(row.groupName) && !isSwitch(row)
}

function isSwitch(row: SysConfig) {
  return row.valueType === 'BOOLEAN' || (row.groupName === 'auth' && row.configKey === AUTH_SWITCH_KEY)
}

function rowTip(row: SysConfig) {
  if (row.groupName === 'map' && MAP_TIPS[row.configKey]) return MAP_TIPS[row.configKey]
  if (row.groupName === 'ai' && AI_TIPS[row.configKey]) return AI_TIPS[row.configKey]
  if (row.groupName === 'sms' && SMS_TIPS[row.configKey]) return SMS_TIPS[row.configKey]
  return row.description || '-'
}

function beginEdit(row: SysConfig) {
  editingKey.value = row.configKey
  backupValue.value = row.configValue
}

function cancelEdit(row: SysConfig) {
  row.configValue = backupValue.value
  editingKey.value = null
}

async function saveRow(row: SysConfig) {
  // map / auth 组允许清空（如清除 Key），system 组仍要求非空
  if (!EMPTY_VALUE_OK_GROUPS.includes(row.groupName) && !row.configValue.trim()) {
    ElMessage.warning('配置值不能为空')
    return
  }
  try {
    await updateConfig(row.configKey, row.configValue.trim())
    ElMessage.success('已保存并全端生效')
    editingKey.value = null
    await load()
    // system.name 变更后刷新进程内品牌缓存，当前页面标题同步
    await loadBranding(true)
    document.title = `系统配置 - ${systemName()}`
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}

/** BOOLEAN 配置开关：true / false 字符串直存 */
async function onSwitchChange(row: SysConfig, val: boolean) {
  const next = val ? 'true' : 'false'
  try {
    await updateConfig(row.configKey, next)
    row.configValue = next
    ElMessage.success('已保存并全端生效')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  }
}
</script>

<style scoped>
.notice { margin-bottom: var(--gap); }
</style>
