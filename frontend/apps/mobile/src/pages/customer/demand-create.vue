<script setup lang="ts">
// 客户端需求提报（T-33）：表单提交 → POST /demand/orders
// 位置：自动定位 / 地图选点 / 常用地点下拉（本客户历史工单地点），统一全量提交（经纬度+地址），转工单时管理员二次选点
import { computed, ref } from 'vue'
import { onLoad, onShow } from '@dcloudio/uni-app'
import { createDemandOrder, listDemands } from '../../api/modules/biz'
import { listMyPlaces } from '@crane/shared/api/place'
import type { MyPlace } from '@crane/shared/api/place'
import { listMyContacts, type CustomerContact } from '@crane/shared/api/customer'
import type { DemandOrder } from '../../api/types'
import MapPicker from '../../components/MapPicker.vue'
import type { MapPickResult } from '../../components/MapPicker.vue'
import RoleTabbar from '../../components/RoleTabbar.vue'
import { useAuthStore } from '../../stores/auth'
import { chooseImages, getLocation, toastError, toastOk, uploadLocalFile } from '../../utils'
import { DATE_QUICKS, DAYS_PRESETS, TONNAGE_PRESETS, dateByOffset } from '../../utils/order-presets'
import { VEHICLE_TYPE_OPTIONS, isCraneType } from '@crane/shared'

const auth = useAuthStore()

const contactName = ref('')
const contactPhone = ref('')
/** 联系人预设：管理员在后台为该客户维护的联系人，下单可直接点选；也可切换为自定义 */
const contacts = ref<CustomerContact[]>([])
const selectedContactId = ref<number | null>(null)
let contactsLoaded = false
const address = ref('')
const coords = ref<{ longitude: number; latitude: number } | null>(null)
const locating = ref(false)
const description = ref('')
/** 用车种类：客户必选，默认吊车 */
const vehicleType = ref('CRANE')
const isCraneVehicle = computed(() => isCraneType(vehicleType.value))
const cargoWeight = ref('')
const craneTonnage = ref('')
const estimatedDays = ref('')
const expectDate = ref('')
const expectTime = ref('')
/** 期望开始时间预选项：7 点 / 7 点半 / 13 点 / 13 点半 */
const TIME_PRESETS = ['07:00', '07:30', '13:00', '13:30']
const photos = ref<string[]>([])
const parentDemandId = ref<number | undefined>(undefined)
/** 结算主体：企业联系人默认按所属企业结算，可手动切换为个人用车 */
const settlementType = ref<'ENTERPRISE' | 'PERSONAL'>('ENTERPRISE')
/** 仅企业客户展示结算主体切换（个人客户只能个人结算） */
const isCompanyCustomer = computed(() => auth.me?.customerType === 'COMPANY')

const showPicker = ref(false)

// ---- 常用地点：本客户历史工单使用过的施工地点；下拉菜单式展示，输入即时过滤，一次最多 5 条 ----
const places = ref<MyPlace[]>([])
const filteredPlaces = computed(() => {
  const kw = address.value.trim().toLowerCase()
  const matched = kw
    ? places.value.filter((p) => p.placeName.toLowerCase().includes(kw))
    : places.value
  return matched.slice(0, 5)
})

function pickPlace(p: MyPlace) {
  address.value = p.placeName
  // 常用地点自带经纬度时直接带入，免去重复定位/选点
  if (p.longitude != null && p.latitude != null) {
    coords.value = { longitude: p.longitude, latitude: p.latitude }
  }
}

/** 期望日期快捷：今天 / 明天 / 后天 */
function setQuickDate(offset: number) {
  expectDate.value = dateByOffset(offset)
}

/** 需求描述常用项：点选追加、再点移除（与后台转工单备注一致） */
const DESC_PRESETS = ['带吊笼', '带顶笼']

function toggleDescPreset(text: string) {
  if (description.value.includes(text)) {
    description.value = description.value
      .split(/[，,]/)
      .map((s) => s.trim())
      .filter((s) => s && s !== text)
      .join('，')
  } else {
    description.value = description.value.trim()
      ? `${description.value.trim().replace(/[，,]$/, '')}，${text}`
      : text
  }
}

onLoad((opts) => {
  // 「再次提报」：读取驳回单草稿（由需求列表页写入）
  const draftRaw = uni.getStorageSync('demand_draft')
  if (opts?.parentDemandId && draftRaw) {
    const d = draftRaw as DemandOrder
    parentDemandId.value = Number(opts.parentDemandId)
    contactName.value = d.contactName ?? ''
    contactPhone.value = d.contactPhone ?? ''
    address.value = d.address ?? ''
    description.value = d.description ?? ''
    cargoWeight.value = d.cargoWeight != null ? String(d.cargoWeight) : ''
    estimatedDays.value = d.estimatedDays != null ? String(d.estimatedDays) : ''
    settlementType.value = d.settlementType === 'PERSONAL' ? 'PERSONAL' : 'ENTERPRISE'
    uni.removeStorageSync('demand_draft')
  }
})

onShow(() => {
  if (auth.me) {
    contactName.value = contactName.value || auth.me.name || ''
    contactPhone.value = contactPhone.value || auth.me.phone || ''
  }
  // 常用地点（管理员维护的客户专属地点 + 本客户历史工单地点）静默加载
  if (!places.value.length) {
    listMyPlaces()
      .then((list) => (places.value = list))
      .catch(() => {})
  }
  // 联系人预设：首次加载时默认选中「当前登录人 / 默认联系人 / 第一个」
  if (!contactsLoaded) {
    listMyContacts()
      .then((list) => {
        contacts.value = list ?? []
        contactsLoaded = true
        // 驳回后重提沿用原草稿联系人，不自动覆盖
        if (!parentDemandId.value) {
          const preferred =
            contacts.value.find((c) => c.phone === auth.me?.phone) ||
            contacts.value.find((c) => c.isDefault === 1) ||
            contacts.value[0]
          if (preferred) selectContact(preferred)
        }
      })
      .catch(() => {
        contactsLoaded = true
      })
  }
})

/** 选中预设联系人：姓名/电话随快照带入，后端以联系人档案为准 */
function selectContact(contact: CustomerContact) {
  selectedContactId.value = contact.id
  contactName.value = contact.name
  contactPhone.value = contact.phone
}

/** 手动修改姓名/电话即视为自定义联系人，不再绑定预设档案 */
function clearContactPreset() {
  selectedContactId.value = null
}

/** 手动修改地址后，原点位不再匹配，清空坐标避免导航到旧点位 */
function onAddressInput() {
  coords.value = null
}

async function locate() {
  locating.value = true
  try {
    coords.value = await getLocation()
    toastOk('已定位')
  } catch {
    toastError(new Error('定位失败，请检查定位权限'))
  } finally {
    locating.value = false
  }
}

/** 地图选点确认：回填经纬度；无地址（regeo 失败）时生成占位文本兜底 */
function onPicked(p: MapPickResult) {
  coords.value = { longitude: p.lng, latitude: p.lat }
  address.value = p.address || `自定义点位（经度${p.lng}，纬度${p.lat}）`
  showPicker.value = false
  toastOk('已选择点位')
}

async function takePhoto() {
  try {
    const paths = await chooseImages(1)
    photos.value = [...photos.value, ...paths].slice(0, 3)
  } catch {
    // 用户取消
  }
}

async function submit() {
  if (!contactPhone.value.trim()) {
    uni.showToast({ title: '请填写联系电话', icon: 'none' })
    return
  }
  if (!/^1\d{10}$/.test(contactPhone.value.trim())) {
    uni.showToast({ title: '联系电话须为 11 位手机号', icon: 'none' })
    return
  }
  // 位置统一全量提交：经纬度+地址文本（转工单时管理员可地图二次选点校准）
  const submitAddress = address.value.trim()
  const submitLng = coords.value?.longitude
  const submitLat = coords.value?.latitude
  if (!submitAddress) {
    uni.showToast({ title: '请填写施工地址', icon: 'none' })
    return
  }
  try {
    // 现场照片先上传到文件服务，提交需求单时只携带可鉴权下载的地址
    let imageUrls: string[] | undefined
    if (photos.value.length) {
      uni.showLoading({ title: '上传照片中' })
      imageUrls = await Promise.all(photos.value.map(uploadLocalFile))
    }
    uni.showLoading({ title: '提交中' })
    const expectedStartAt = expectDate.value && expectTime.value ? `${expectDate.value}T${expectTime.value}:00` : undefined
    await createDemandOrder({
      source: 'CUSTOMER_MP',
      contactId: selectedContactId.value ?? undefined,
      contactName: contactName.value.trim(),
      contactPhone: contactPhone.value.trim(),
      address: submitAddress,
      longitude: submitLng,
      latitude: submitLat,
      description: description.value.trim() || undefined,
      imageUrls,
      vehicleType: vehicleType.value,
      cargoWeight: cargoWeight.value ? Number(cargoWeight.value) : undefined,
      // 设备吨位：仅吊车类型需要，点选常用档位或直接输入
      craneTonnage: isCraneVehicle.value && craneTonnage.value ? Number(craneTonnage.value) : undefined,
      // 预计使用时长：点选常用档位或直接输入，仅备注提示不作换算
      estimatedDays: estimatedDays.value ? Number(estimatedDays.value) : undefined,
      // 企业联系人默认按所属企业结算，可切换个人用车；个人客户由后端强制个人主体
      settlementType: isCompanyCustomer.value ? settlementType.value : undefined,
      expectedStartAt,
      parentDemandId: parentDemandId.value
    })
    uni.hideLoading()
    toastOk('需求已提交，管理员将尽快处置')
    setTimeout(() => {
      uni.redirectTo({ url: '/pages/customer/demands' })
    }, 800)
  } catch (e) {
    uni.hideLoading()
    toastError(e)
  }
}
</script>

<template>
  <view class="page">
    <view class="hero">
      <text class="hero-kicker">NEW DEMAND · 需求提报</text>
      <text class="hero-title">需要用车？告诉我们</text>
      <text class="hero-sub">选好联系人与施工地点，管理员确认后安排车辆</text>
      <view class="hero-steps">
        <view class="hero-step"><text class="dot">1</text><text>联系人</text></view>
        <view class="hero-step"><text class="dot">2</text><text>施工地点</text></view>
        <view class="hero-step"><text class="dot">3</text><text>用车需求</text></view>
      </view>
    </view>

    <!-- 联系人：预设 + 自定义 -->
    <view class="card">
      <view class="card-head">
        <text class="card-title">联系人</text>
        <text class="card-sub">点选常用联系人，或<text class="card-link" @tap="clearContactPreset">自定义填写</text></text>
      </view>
      <scroll-view v-if="contacts.length" scroll-x class="contact-scroll" :show-scrollbar="false">
        <view class="contact-chips">
          <view
            v-for="c in contacts"
            :key="c.id"
            class="contact-chip"
            :class="{ active: selectedContactId === c.id }"
            @tap="selectContact(c)"
          >
            <view class="contact-line">
              <text class="contact-name">{{ c.name }}</text>
              <text v-if="c.isDefault === 1" class="default-tag">默认</text>
            </view>
            <text class="contact-phone">{{ c.phone }}</text>
          </view>
          <view class="contact-chip custom" :class="{ active: selectedContactId === null }" @tap="clearContactPreset">
            <view class="contact-line"><text class="contact-name">自定义</text></view>
            <text class="contact-phone">手动填写</text>
          </view>
        </view>
      </scroll-view>
      <view class="field-row">
        <text class="field-label">姓名</text>
        <input v-model="contactName" class="input" placeholder="联系人姓名" placeholder-class="ph" @input="clearContactPreset" />
      </view>
      <view class="field-row">
        <text class="field-label">电话</text>
        <input v-model="contactPhone" class="input" type="number" maxlength="11" placeholder="11 位手机号" placeholder-class="ph" @input="clearContactPreset" />
      </view>
    </view>

    <!-- 施工地点 -->
    <view class="card">
      <view class="card-head">
        <text class="card-title">施工地点</text>
        <text class="card-sub">常用地点一键带入，也可输入或地图选点</text>
      </view>
      <view v-if="places.length" class="place-chips">
        <view
          v-for="p in places.slice(0, 8)"
          :key="p.placeName"
          class="place-chip"
          :class="{ active: address === p.placeName }"
          @tap="pickPlace(p)"
        >{{ p.placeName }}</view>
      </view>
      <view class="address-box">
        <input v-model="address" class="address-input" placeholder="填写施工地址" placeholder-class="ph" @input="onAddressInput" />
      </view>
      <view class="address-actions">
        <view class="addr-btn" @tap="locate">{{ locating ? '定位中…' : '自动定位' }}</view>
        <view class="addr-btn primary" @tap="showPicker = true">地图选点</view>
      </view>
      <view v-if="coords" class="coord-ok">已定位 · {{ coords.longitude.toFixed(4) }}, {{ coords.latitude.toFixed(4) }}</view>
      <view v-else class="coord-warn">未选点位：转单时管理员可补点，司机端暂时无法导航</view>
    </view>

    <!-- 用车需求 -->
    <view class="card">
      <view class="card-head"><text class="card-title">用车需求</text></view>
      <view class="type-grid">
        <view
          v-for="opt in VEHICLE_TYPE_OPTIONS"
          :key="opt.value"
          class="type-chip"
          :class="{ active: vehicleType === opt.value }"
          @tap="vehicleType = opt.value"
        >{{ opt.label }}</view>
      </view>
      <view class="field-row">
        <text class="field-label">货物重量</text>
        <input v-model="cargoWeight" class="input" type="digit" placeholder="吨，选填" placeholder-class="ph" />
      </view>
      <view v-if="isCraneVehicle" class="sub-block">
        <text class="field-label block">设备吨位</text>
        <view class="tonnage-chips">
          <view
            v-for="t in TONNAGE_PRESETS"
            :key="t"
            class="tonnage-chip"
            :class="{ active: craneTonnage === String(t) }"
            @tap="craneTonnage = craneTonnage === String(t) ? '' : String(t)"
          >{{ t }}吨</view>
        </view>
        <input v-model="craneTonnage" class="input line" type="digit" placeholder="也可直接输入吨位" placeholder-class="ph" />
      </view>
      <view class="sub-block">
        <text class="field-label block">预计用时</text>
        <view class="tonnage-chips">
          <view
            v-for="d in DAYS_PRESETS"
            :key="d"
            class="tonnage-chip"
            :class="{ active: estimatedDays === String(d) }"
            @tap="estimatedDays = estimatedDays === String(d) ? '' : String(d)"
          >{{ d }}天</view>
        </view>
        <input v-model="estimatedDays" class="input line" type="digit" placeholder="也可直接输入天数" placeholder-class="ph" />
        <text class="hint-line">仅作备注提示，帮助司机与调度安排</text>
      </view>
    </view>

    <!-- 时间安排 -->
    <view class="card">
      <view class="card-head"><text class="card-title">时间安排</text></view>
      <view class="half-wrap">
        <view class="half">
          <text class="field-label">期望日期</text>
          <picker mode="date" :value="expectDate" @change="(e: any) => (expectDate = e.detail.value)">
            <view class="picker-value">{{ expectDate || '选择日期' }}</view>
          </picker>
          <view class="quick-row">
            <view
              v-for="q in DATE_QUICKS"
              :key="q.label"
              class="quick"
              :class="{ active: expectDate === dateByOffset(q.offset) }"
              @tap="setQuickDate(q.offset)"
            >{{ q.label }}</view>
          </view>
        </view>
        <view class="half">
          <text class="field-label">期望时间</text>
          <picker mode="time" :value="expectTime" @change="(e: any) => (expectTime = e.detail.value)">
            <view class="picker-value">{{ expectTime || '选择时间' }}</view>
          </picker>
          <view class="time-chips">
            <view
              v-for="t in TIME_PRESETS"
              :key="t"
              class="time-chip"
              :class="{ active: expectTime === t }"
              @tap="expectTime = t"
            >{{ t }}</view>
          </view>
        </view>
      </view>
    </view>

    <!-- 补充信息 -->
    <view class="card">
      <view class="card-head"><text class="card-title">补充信息</text></view>
      <view class="desc-chips">
        <view
          v-for="t in DESC_PRESETS"
          :key="t"
          class="desc-chip"
          :class="{ active: description.includes(t) }"
          @tap="toggleDescPreset(t)"
        >{{ t }}</view>
      </view>
      <textarea v-model="description" class="textarea" placeholder="用车任务内容、现场条件等" :maxlength="500" />
      <view class="photo-row">
        <view v-for="(p, i) in photos" :key="i" class="photo"><image :src="p" mode="aspectFill" /></view>
        <view v-if="photos.length < 3" class="photo add" @tap="takePhoto">拍照</view>
      </view>
      <view v-if="isCompanyCustomer" class="settle-block">
        <text class="field-label block">结算主体</text>
        <view class="desc-chips">
          <view class="desc-chip" :class="{ active: settlementType === 'ENTERPRISE' }" @tap="settlementType = 'ENTERPRISE'">
            企业主体{{ auth.me?.customerName ? `（${auth.me.customerName}）` : '' }}
          </view>
          <view class="desc-chip" :class="{ active: settlementType === 'PERSONAL' }" @tap="settlementType = 'PERSONAL'">个人用车</view>
        </view>
        <text class="hint-line">默认归属所属企业结算；切换为个人用车后以您个人名义结算</text>
      </view>
    </view>

    <button class="submit" @tap="submit">提交需求</button>

    <RoleTabbar role="customer" current="pages/customer/demand-create" />
    <MapPicker v-if="showPicker" :initial-lng="coords?.longitude" :initial-lat="coords?.latitude" @confirm="onPicked" @close="showPicker = false" />
  </view>
</template>

<style scoped>
.page {
  min-height: 100vh;
  background: #f2f6fc;
  padding: 12px 14px calc(100px + env(safe-area-inset-bottom));
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 顶部品牌区 */
.hero {
  position: relative;
  overflow: hidden;
  border-radius: 18px;
  padding: 18px;
  background: linear-gradient(135deg, #0b1f3a 0%, #123a6b 58%, #0e7490 100%);
  color: #fff;
  box-shadow: 0 10px 24px rgba(11, 31, 58, 0.22);
}
.hero::after {
  content: '';
  position: absolute;
  right: -46px;
  top: -64px;
  width: 180px;
  height: 180px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(34, 211, 238, 0.36), transparent 68%);
  pointer-events: none;
}
.hero-kicker {
  font-size: 11px;
  letter-spacing: 2px;
  color: rgba(255, 255, 255, 0.62);
}
.hero-title {
  display: block;
  margin: 6px 0 4px;
  font-size: 22px;
  font-weight: 700;
  line-height: 1.3;
}
.hero-sub {
  display: block;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.7);
}
.hero-steps {
  display: flex;
  gap: 8px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid rgba(255, 255, 255, 0.14);
}
.hero-step {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: rgba(255, 255, 255, 0.8);
}
.hero-step .dot {
  width: 16px;
  height: 16px;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: rgba(34, 211, 238, 0.2);
  border: 1px solid rgba(103, 232, 249, 0.45);
  color: #a5f3fc;
  font-size: 10px;
  font-weight: 700;
}

/* 分区卡片 */
.card {
  background: #fff;
  border: 1px solid #e2e8f0;
  border-radius: 16px;
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.045);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.card-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.card-title {
  font-size: 16px;
  font-weight: 700;
  color: #0f172a;
}
.card-title::before {
  content: '';
  display: inline-block;
  width: 3px;
  height: 14px;
  margin-right: 7px;
  border-radius: 2px;
  background: linear-gradient(180deg, #1a6bff, #0e7490);
  vertical-align: -2px;
}
.card-sub {
  font-size: 11px;
  color: #94a3b8;
}
.card-link {
  color: #1a6bff;
  font-weight: 600;
}

/* 联系人 */
.contact-scroll {
  width: 100%;
  white-space: nowrap;
}
.contact-chips {
  display: inline-flex;
  gap: 8px;
  padding-bottom: 2px;
}
.contact-chip {
  flex: none;
  min-width: 100px;
  max-width: 150px;
  padding: 9px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  background: #f8fafc;
}
.contact-chip.active {
  border-color: #1a6bff;
  background: #eef5ff;
  box-shadow: 0 2px 8px rgba(26, 107, 255, 0.12);
}
.contact-chip.custom {
  min-width: 90px;
  border-style: dashed;
}
.contact-line {
  display: flex;
  align-items: center;
  gap: 6px;
}
.contact-name {
  font-size: 15px;
  font-weight: 600;
  color: #0f172a;
  overflow: hidden;
  text-overflow: ellipsis;
}
.contact-phone {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: #64748b;
  font-variant-numeric: tabular-nums;
}
.default-tag {
  flex: none;
  padding: 0 6px;
  border-radius: 999px;
  background: rgba(5, 150, 105, 0.12);
  color: #059669;
  font-size: 10px;
  line-height: 16px;
}

/* 通用行 */
.field-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  background: #f8fafc;
}
.field-label {
  flex: none;
  width: 64px;
  font-size: 13px;
  color: #64748b;
}
.field-label.block {
  width: auto;
  display: block;
  margin-bottom: 6px;
}
.input {
  flex: 1;
  min-height: 30px;
  font-size: 16px;
  color: #0f172a;
}
.input.line {
  margin-top: 8px;
  padding: 8px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
}
.ph {
  color: #94a3b8;
}

/* 地点 */
.place-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.place-chip {
  max-width: 100%;
  padding: 8px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  background: #f8fafc;
  font-size: 13px;
  color: #334155;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.place-chip.active {
  border-color: #1a6bff;
  background: #eef5ff;
  color: #1a6bff;
  font-weight: 600;
}
.address-box {
  display: flex;
  align-items: center;
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  background: #f8fafc;
}
.address-input {
  flex: 1;
  min-height: 30px;
  font-size: 16px;
}
.address-actions {
  display: flex;
  gap: 8px;
}
.addr-btn {
  flex: 1;
  min-height: 38px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid #dbe4f0;
  border-radius: 10px;
  background: #fff;
  color: #1a6bff;
  font-size: 13px;
  font-weight: 600;
}
.addr-btn.primary {
  border-color: transparent;
  background: linear-gradient(135deg, #1a6bff, #0e7490);
  color: #fff;
}
.coord-ok {
  font-size: 12px;
  color: #059669;
}
.coord-warn {
  font-size: 12px;
  color: #d97706;
}

/* 用车需求 */
.type-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.type-chip {
  min-height: 44px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  background: #f8fafc;
  font-size: 14px;
  color: #334155;
}
.type-chip.active {
  border-color: #1a6bff;
  background: #eef5ff;
  color: #1a6bff;
  font-weight: 600;
}
.sub-block {
  padding-top: 4px;
}
.tonnage-chips {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 6px;
}
.tonnage-chip {
  min-width: 0;
  min-height: 36px;
  padding: 0 4px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
  font-size: 13px;
  color: #334155;
}
.tonnage-chip.active {
  border-color: #1a6bff;
  background: #eef5ff;
  color: #1a6bff;
  font-weight: 600;
}
.hint-line {
  display: block;
  margin-top: 6px;
  font-size: 11px;
  color: #94a3b8;
}

/* 时间 */
.half-wrap {
  display: flex;
  gap: 10px;
}
.half {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.picker-value {
  min-height: 40px;
  display: flex;
  align-items: center;
  padding: 0 12px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
  font-size: 15px;
  color: #0f172a;
}
.quick-row {
  display: flex;
  gap: 6px;
}
.quick {
  flex: 1;
  min-height: 34px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  font-size: 12px;
  color: #334155;
}
.quick.active {
  border-color: #1a6bff;
  background: #eef5ff;
  color: #1a6bff;
  font-weight: 600;
}
.time-chips {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}
.time-chip {
  min-height: 34px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  font-size: 12px;
  color: #334155;
}
.time-chip.active {
  border-color: #1a6bff;
  background: #eef5ff;
  color: #1a6bff;
  font-weight: 600;
}

/* 补充信息 */
.desc-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.desc-chip {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  padding: 4px 14px;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  background: #f8fafc;
  font-size: 13px;
  color: #334155;
}
.desc-chip.active {
  border-color: #1a6bff;
  background: #eef5ff;
  color: #1a6bff;
  font-weight: 600;
}
.textarea {
  width: 100%;
  box-sizing: border-box;
  min-height: 92px;
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  background: #f8fafc;
  font-size: 15px;
}
.photo-row {
  display: flex;
  gap: 10px;
}
.photo {
  width: 72px;
  height: 72px;
  border-radius: 12px;
  overflow: hidden;
  background: #f1f5f9;
}
.photo image {
  width: 100%;
  height: 100%;
}
.photo.add {
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px dashed #cbd5e1;
  color: #94a3b8;
  font-size: 13px;
}
.settle-block {
  padding-top: 4px;
}

/* 提交 */
.submit {
  width: 100%;
  box-sizing: border-box;
  margin-top: 2px;
  height: 52px;
  line-height: 52px;
  border-radius: 14px;
  background: linear-gradient(135deg, #1a6bff, #0b4fd6);
  color: #fff;
  font-size: 17px;
  font-weight: 700;
  box-shadow: 0 8px 20px rgba(26, 107, 255, 0.24);
}
.submit::after {
  border: none;
}
</style>
