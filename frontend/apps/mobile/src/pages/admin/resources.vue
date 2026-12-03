<script setup lang="ts">
// 管理员资源看板：车辆 / 人员实时状态，空闲资源可直接带去新建工单，作业中可查看当前工单
import { computed, ref } from 'vue'
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app'
import StatusTag from '../../components/StatusTag.vue'
import {
  fetchStatusBoard,
  type StatusBoard,
  type StatusBoardStaff,
  type StatusBoardVehicle
} from '@crane/shared/api/stat'
import { vehicleSpecLabel } from '@crane/shared/api/staff'
import { fmtDateTime } from '../../utils'

const VEHICLE_STATUS_TEXT: Record<string, string> = {
  IDLE: '空闲',
  BUSY: '作业中',
  BUSY_THIRD: '第三方外出',
  MAINTENANCE: '维保',
  DISABLED: '停用'
}
const STAFF_STATUS_TEXT: Record<string, string> = {
  IDLE: '空闲',
  BUSY: '作业中',
  AWAY: '请假',
  RESIGNED: '离职'
}
const POSITION_TEXT: Record<string, string> = { DRIVER: '司机', EMPLOYEE: '员工' }

const board = ref<StatusBoard | null>(null)
const loading = ref(false)
const errors = ref('')
const tab = ref<'vehicle' | 'staff'>('vehicle')

const vehicles = computed(() => board.value?.vehicles ?? [])
const staff = computed(() => (board.value?.staff ?? []).filter((s) => s.status !== 'RESIGNED'))
const drivers = computed(() => staff.value.filter((s) => s.position === 'DRIVER'))

const vehicleIdle = computed(() => vehicles.value.filter((v) => v.status === 'IDLE').length)
const vehicleBusy = computed(
  () =>
    vehicles.value.filter(
      (v) => v.status === 'BUSY' || v.status === 'BUSY_THIRD' || !!v.currentOrder
    ).length
)
const staffIdle = computed(
  () => drivers.value.filter((s) => s.status === 'IDLE' && !s.currentOrder).length
)
const staffBusy = computed(
  () => drivers.value.filter((s) => s.status === 'BUSY' || !!s.currentOrder).length
)

const activeList = computed(() => (tab.value === 'vehicle' ? vehicles.value : staff.value))

async function load() {
  loading.value = true
  errors.value = ''
  try {
    board.value = await fetchStatusBoard()
  } catch (e) {
    errors.value = e instanceof Error ? e.message : '状态加载失败'
    board.value = null
  } finally {
    loading.value = false
    uni.stopPullDownRefresh()
  }
}

onShow(load)
onPullDownRefresh(load)

function vehicleLabel(v: StatusBoardVehicle) {
  return VEHICLE_STATUS_TEXT[v.status] || v.status
}
function staffLabel(s: StatusBoardStaff) {
  return s.currentOrder ? '作业中' : STAFF_STATUS_TEXT[s.status] || s.status
}
function positionLabel(position?: string | null) {
  return POSITION_TEXT[position || ''] || position || '-'
}

function openOrder(id?: number | null) {
  if (!id) return
  uni.navigateTo({ url: `/pages/admin/order-detail?id=${id}` })
}

/** 空闲资源带入新建工单：复用 order-create 的一次性回填通道 */
function prefillOrder(payload: Record<string, unknown>) {
  uni.setStorageSync('resource_order_prefill', payload)
  uni.navigateTo({ url: '/pages/admin/order-create' })
}

function onVehicleTap(v: StatusBoardVehicle) {
  if (v.currentOrder) return openOrder(v.currentOrder.id)
  if (v.status === 'IDLE') prefillOrder({ vehicleId: v.vehicleId, plateNo: v.plateNo, vehicleType: v.type })
}

function onStaffTap(s: StatusBoardStaff) {
  if (s.currentOrder) return openOrder(s.currentOrder.id)
  if (s.status === 'IDLE') prefillOrder({ staffId: s.staffId, staffName: s.name })
}
</script>

<template>
  <view class="adm-page res-page">
    <view class="adm-hero">
      <text class="adm-hero-kicker">RESOURCE BOARD</text>
      <text class="adm-hero-title">车辆与人员状态</text>
      <text class="adm-hero-sub">空闲的可直接带去开单，作业中的可查看当前工单</text>
      <view class="res-hero-row">
        <view class="res-hero-item">
          <text class="res-hero-num ok">{{ vehicleIdle }}</text>
          <text class="res-hero-label">空闲车辆</text>
        </view>
        <view class="res-hero-item">
          <text class="res-hero-num">{{ vehicleBusy }}</text>
          <text class="res-hero-label">作业车辆</text>
        </view>
        <view class="res-hero-item">
          <text class="res-hero-num ok">{{ staffIdle }}</text>
          <text class="res-hero-label">空闲司机</text>
        </view>
        <view class="res-hero-item">
          <text class="res-hero-num">{{ staffBusy }}</text>
          <text class="res-hero-label">作业司机</text>
        </view>
      </view>
    </view>

    <view v-if="errors" class="adm-error">{{ errors }}</view>

    <view class="res-tabs">
      <view class="res-tab" :class="{ active: tab === 'vehicle' }" @tap="tab = 'vehicle'">
        车辆<text class="res-tab-n">{{ vehicles.length }}</text>
      </view>
      <view class="res-tab" :class="{ active: tab === 'staff' }" @tap="tab = 'staff'">
        人员<text class="res-tab-n">{{ staff.length }}</text>
      </view>
    </view>

    <view v-if="loading && !board" class="adm-loading">加载中...</view>
    <view v-else-if="!activeList.length" class="adm-empty">暂无数据</view>

    <view v-else-if="tab === 'vehicle'" class="adm-list">
      <view
        v-for="v in vehicles"
        :key="v.vehicleId"
        class="adm-item res-item"
        @tap="onVehicleTap(v)"
      >
        <view class="res-item-head">
          <view class="res-item-title">
            <text class="res-name">{{ v.plateNo }}</text>
            <text class="res-spec">{{ vehicleSpecLabel(v) }}</text>
          </view>
          <StatusTag :status="v.status" :label="vehicleLabel(v)" />
        </view>

        <view v-if="v.currentOrder" class="res-order">
          <text class="res-order-task">{{ v.currentOrder.taskName }}</text>
          <text class="res-order-meta">
            {{ v.currentOrder.customerName || '未知客户' }} ·
            {{ fmtDateTime(v.currentOrder.expectedStartAt) }}
          </text>
          <text class="res-order-addr">{{ v.currentOrder.address || '未填地址' }}</text>
        </view>
        <view v-else class="res-idle">
          {{ v.status === 'IDLE' ? '当前空闲，可直接派单' : '当前状态不可派单' }}
        </view>

        <view class="adm-item-foot">
          <text class="adm-time">{{ v.orders.length ? `当日 ${v.orders.length} 单` : '当日无排班' }}</text>
          <text class="adm-section-link">
            {{ v.currentOrder ? '查看工单' : v.status === 'IDLE' ? '用此车开单' : '不可派单' }}
          </text>
        </view>
      </view>
    </view>

    <view v-else class="adm-list">
      <view
        v-for="s in staff"
        :key="s.staffId"
        class="adm-item res-item"
        @tap="onStaffTap(s)"
      >
        <view class="res-item-head">
          <view class="res-item-title">
            <text class="res-name">{{ s.name }}</text>
            <text class="res-spec">
              {{ positionLabel(s.position) }}<text v-if="s.phone"> · {{ s.phone }}</text>
            </text>
          </view>
          <StatusTag :status="s.status" :label="staffLabel(s)" />
        </view>

        <view v-if="s.currentOrder" class="res-order">
          <text class="res-order-task">{{ s.currentOrder.taskName }}</text>
          <text class="res-order-meta">
            {{ s.currentOrder.customerName || '未知客户' }} ·
            {{ fmtDateTime(s.currentOrder.expectedStartAt) }}
          </text>
          <text class="res-order-addr">
            {{ s.currentOrder.vehiclePlateNo || '未派车' }} · {{ s.currentOrder.address || '未填地址' }}
          </text>
        </view>
        <view v-else class="res-idle">
          {{ s.status === 'IDLE' ? '当前空闲，可派新工单' : '当前状态不可派单' }}
        </view>

        <view class="adm-item-foot">
          <text class="adm-time">{{ s.orders.length ? `当日 ${s.orders.length} 单` : '当日无排班' }}</text>
          <text class="adm-section-link">
            {{ s.currentOrder ? '查看工单' : s.status === 'IDLE' ? '用此人开单' : '不可派单' }}
          </text>
        </view>
      </view>
    </view>
  </view>
</template>

<style scoped>
.res-hero-row {
  display: flex;
  gap: 8px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid rgba(255, 255, 255, 0.14);
}
.res-hero-item {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
}
.res-hero-num {
  font-size: 22px;
  font-weight: 700;
  line-height: 1.2;
  color: #fff;
  font-variant-numeric: tabular-nums;
}
.res-hero-num.ok {
  color: #67e8f9;
}
.res-hero-label {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.66);
}

.res-tabs {
  display: flex;
  gap: 8px;
  padding: 4px;
  background: #e8eef8;
  border-radius: 12px;
}
.res-tab {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 8px 0;
  border-radius: 9px;
  font-size: 14px;
  font-weight: 600;
  color: #5f708a;
}
.res-tab.active {
  background: #fff;
  color: #0b1f3a;
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.08);
}
.res-tab-n {
  min-width: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: rgba(26, 107, 255, 0.12);
  color: #1a6bff;
  font-size: 11px;
  text-align: center;
}

.res-item-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.res-item-title {
  min-width: 0;
}
.res-name {
  display: block;
  font-size: 17px;
  font-weight: 700;
  color: #0f172a;
  line-height: 1.35;
}
.res-spec {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: #64748b;
}
.res-order {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 10px;
  background: #f0f7ff;
  border: 1px solid #dbeafe;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.res-order-task {
  font-size: 14px;
  font-weight: 600;
  color: #0b1f3a;
}
.res-order-meta,
.res-order-addr {
  font-size: 12px;
  color: #5f708a;
  word-break: break-all;
}
.res-idle {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 10px;
  background: #f0fdf4;
  border: 1px solid #dcfce7;
  font-size: 12px;
  color: #15803d;
}
</style>
