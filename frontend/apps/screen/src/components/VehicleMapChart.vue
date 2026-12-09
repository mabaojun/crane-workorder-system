<template>
  <ScreenPanel title="中央车辆分布图" class="map-panel">
    <template #extra>
      <span class="map-badge num">在图 {{ map ? map.onMap : 0 }} / 总 {{ map ? map.total : 0 }}</span>
    </template>
    <div v-if="mode === 'amap'" ref="amapEl" class="map-chart"></div>
    <div v-else ref="chartEl" class="map-chart"></div>
    <div v-if="mode === 'amap'" class="map-legend">
      <span v-for="g in GROUPS" :key="g.name" class="legend-item">
        <i :style="{ background: g.color }"></i>{{ g.name }}
      </span>
      <span class="legend-item"><i class="alarm"></i>异常高亮</span>
    </div>
    <div v-if="mode === 'echarts'" class="map-fallback">高德地图未配置，已降级为点位示意图</div>
    <div v-if="!points.length" class="map-empty">暂无在图点位</div>
  </ScreenPanel>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { VEHICLE_TYPE_LABEL, WORK_ORDER_STATUS_LABEL } from '@crane/shared'
import type { VehicleMapPoint } from '@crane/shared/api/stat'
import { getAmapPublicKeys } from '@crane/shared/api/map'
import { statStore } from '../store/stat'
import ScreenPanel from './ScreenPanel.vue'
import echarts from '../charts/echarts'
import { fmtHM, fmtMDHM } from '../utils/format'

// 优先加载高德 JSAPI 2.0 渲染真实底图；Key 未配置或加载失败时降级为 ECharts 点位示意图（06 §8.3）
const mode = ref<'amap' | 'echarts' | null>(null)
const amapEl = ref<HTMLElement>()
const chartEl = ref<HTMLElement>()
let chart: echarts.ECharts | null = null
let amap: any = null
let infoWindow: any = null
let markers: any[] = []
/** 当前打开气泡的点位键：15s 刷新后按坐标回填最新数据，避免弹窗内容变旧 */
let activeGroupKey: string | null = null
/** 当前气泡的数据签名：轮询数据未变化时不重建 DOM，避免列表滚动位置被重置 */
let activeSignature = ''

/** 同一坐标的多个工单合并为一个点位，点击气泡列出该位置的全部司机 / 车辆 / 作业时间 */
interface MapPointGroup {
  key: string
  lng: number
  latitude: number
  points: VehicleMapPoint[]
  alarm: boolean
  color: string
}

/** 默认中心点：公司驻地（济南），无点位时展示 */
const DEFAULT_CENTER = { lng: 116.467703, lat: 36.189255 }

const map = computed(() => statStore.vehicleMap)
const points = computed(() => statStore.vehicleMap?.points ?? [])

/** 工单点位按坐标聚合（5 位小数约 1 米），避免同一地址的多台车叠成一个点后只能看到一台 */
const groups = computed<MapPointGroup[]>(() => {
  const byKey = new Map<string, MapPointGroup>()
  for (const p of points.value) {
    const key = `${p.lng.toFixed(5)},${p.latitude.toFixed(5)}`
    let g = byKey.get(key)
    if (!g) {
      g = { key, lng: p.lng, latitude: p.latitude, points: [], alarm: false, color: '#38bdf8' }
      byKey.set(key, g)
    }
    g.points.push(p)
    if (p.alarm) g.alarm = true
  }
  const list = [...byKey.values()]
  for (const g of list) {
    g.points.sort(comparePoints)
    g.color = groupColor(g)
  }
  return list
})

// 三态图例（06 §6.2 语义色映射）
const GROUPS = [
  { name: '已到场', color: '#ffd54f', match: (s: string) => ['PENDING_ACCEPT', 'PENDING_ARRIVE'].includes(s) },
  { name: '进行中', color: '#38bdf8', match: (s: string) => s === 'IN_PROGRESS' },
  { name: '受阻', color: '#fb4d63', match: (s: string) => s === 'SUSPENDED' }
]

function groupOf(p: VehicleMapPoint) {
  return GROUPS.find((g) => g.match(p.status)) ?? GROUPS[0]
}

function statusLabel(s: string): string {
  return WORK_ORDER_STATUS_LABEL[s] ?? s
}

/** 车辆展示：规格优先（25吨 / 举升20米 / 板车），缺规格时回退用车种类 */
function vehicleText(p: VehicleMapPoint): string {
  const spec = (p.vehicleSpec || '').trim()
  const type = p.vehicleType ? (VEHICLE_TYPE_LABEL[p.vehicleType] ?? p.vehicleType) : ''
  if (!spec) return type || '--'
  if (!type) return spec
  const typeCore = type.replace(/（.*?）/g, '')
  return spec.includes(typeCore) ? spec : `${spec} · ${type}`
}

/** 作业时间：计划开工 → 实际开始 → 施工受阻（仅受阻状态展示），按发生顺序逐行给出 */
function workTimeLines(p: VehicleMapPoint): string[] {
  const lines: string[] = []
  if (p.expectedStartAt) lines.push(`${fmtMDHM(p.expectedStartAt)} 计划开工`)
  if (p.startedAt) lines.push(`${fmtMDHM(p.startedAt)} 实际开始`)
  if (p.status === 'SUSPENDED' && p.suspendedAt) lines.push(`${fmtMDHM(p.suspendedAt)} 施工受阻`)
  return lines.length ? lines : ['--']
}

const STATUS_RANK: Record<string, number> = {
  SUSPENDED: 0,
  IN_PROGRESS: 1,
  PENDING_ARRIVE: 2,
  PENDING_ACCEPT: 3
}

function comparePoints(a: VehicleMapPoint, b: VehicleMapPoint): number {
  if (a.alarm !== b.alarm) return a.alarm ? -1 : 1
  const ra = STATUS_RANK[a.status] ?? 9
  const rb = STATUS_RANK[b.status] ?? 9
  if (ra !== rb) return ra - rb
  return (a.plateNo || '').localeCompare(b.plateNo || '')
}

/** 多点位颜色取最高严重度：报警/受阻红、进行中蓝、其余黄 */
function groupColor(g: MapPointGroup): string {
  if (g.alarm) return '#fb4d63'
  if (g.points.some((p) => p.status === 'SUSPENDED')) return '#fb4d63'
  if (g.points.some((p) => p.status === 'IN_PROGRESS')) return '#38bdf8'
  return '#ffd54f'
}

function sameDay(a: string, b: string): boolean {
  const da = new Date(a)
  const db = new Date(b)
  return !isNaN(da.getTime()) && !isNaN(db.getTime()) && da.toDateString() === db.toDateString()
}

/** 多车列表的作业时间：按计划 / 开始 / 受阻逐行，同一天只显示时刻，跨天保留日期 */
function workTimeCompactLines(p: VehicleMapPoint): string[] {
  const lines: string[] = []
  if (p.expectedStartAt) lines.push(`计划 ${fmtMDHM(p.expectedStartAt)}`)
  if (p.startedAt) {
    const start = p.expectedStartAt && sameDay(p.expectedStartAt, p.startedAt)
      ? fmtHM(p.startedAt)
      : fmtMDHM(p.startedAt)
    lines.push(`开始 ${start}`)
  }
  if (p.status === 'SUSPENDED' && p.suspendedAt) {
    const ref = p.startedAt || p.expectedStartAt
    const susp = ref && sameDay(ref, p.suspendedAt) ? fmtHM(p.suspendedAt) : fmtMDHM(p.suspendedAt)
    lines.push(`受阻 ${susp}`)
  }
  return lines.length ? lines : ['--']
}

function popupRow(label: string, value: string): string {
  return `<div class="vmap-popup-row"><span class="vmap-popup-k">${label}</span>` +
    `<span class="vmap-popup-v">${value}</span></div>`
}

function escapeHtml(val: string | null | undefined): string {
  return String(val ?? '').replace(/[&<>"]/g, (ch) => {
    return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[ch] || ch
  })
}

/** 高德官方 script 动态加载（安全密钥须在脚本加载前注入） */
declare global {
  interface Window {
    _AMapSecurityConfig?: { securityJsCode: string }
    AMap?: any
  }
}

let amapLoader: Promise<any> | null = null
function loadAmapScript(jsapiKey: string, securityJscode: string): Promise<any> {
  if (window.AMap) return Promise.resolve(window.AMap)
  if (amapLoader) return amapLoader
  if (securityJscode) window._AMapSecurityConfig = { securityJsCode: securityJscode }
  amapLoader = new Promise((resolve, reject) => {
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(jsapiKey)}`
    script.onload = () => {
      if (window.AMap) resolve(window.AMap)
      else reject(new Error('高德地图脚本加载异常'))
    }
    script.onerror = () => {
      amapLoader = null
      reject(new Error('高德地图脚本加载失败'))
    }
    document.head.appendChild(script)
  })
  return amapLoader
}

async function initAmap(jsapiKey: string, securityJscode: string) {
  const AMap = await loadAmapScript(jsapiKey, securityJscode)
  if (!amapEl.value) throw new Error('地图容器未就绪')
  amap = new AMap.Map(amapEl.value, {
    zoom: 11,
    center: [DEFAULT_CENTER.lng, DEFAULT_CENTER.lat],
    mapStyle: 'amap://styles/dark',
    viewMode: '2D'
  })
  infoWindow = new AMap.InfoWindow({ isCustom: true, offset: new AMap.Pixel(0, -16) })
  infoWindow.on('close', () => {
    activeGroupKey = null
    activeSignature = ''
  })
}

function bindClose(root: HTMLElement) {
  root.querySelector('.vmap-popup-close')?.addEventListener('click', () => {
    activeGroupKey = null
    activeSignature = ''
    infoWindow?.close()
  })
}

/** 单车点位气泡：司机 / 车辆 / 作业时间为主，附工单号与最后更新时间 */
function buildSinglePopup(p: VehicleMapPoint): HTMLElement {
  const color = p.alarm ? '#fb4d63' : groupOf(p).color
  const root = document.createElement('div')
  root.className = 'vmap-popup'
  root.innerHTML =
    '<div class="vmap-popup-head">' +
      `<span class="vmap-popup-plate">${escapeHtml(p.plateNo || '未知车辆')}</span>` +
      `<span class="vmap-popup-status" style="color:${color};border-color:${color}66;background:${color}1f">` +
        `${escapeHtml(statusLabel(p.status))}</span>` +
      '<button type="button" class="vmap-popup-close" aria-label="关闭">×</button>' +
    '</div>' +
    '<div class="vmap-popup-body">' +
      popupRow('司机', escapeHtml(p.staffName || '--')) +
      popupRow('车辆', escapeHtml(vehicleText(p))) +
      popupRow('作业时间', workTimeLines(p).map((line) => escapeHtml(line)).join('<br/>')) +
      popupRow('工单', escapeHtml(p.orderNo || '--')) +
      popupRow('最后更新', escapeHtml(fmtMDHM(p.updatedAt))) +
    '</div>'
  bindClose(root)
  return root
}

/** 多点位气泡：列出同一位置的全部司机 / 车辆 / 作业时间，按报警与状态严重度排序 */
function buildGroupPopup(g: MapPointGroup): HTMLElement {
  const alarmCount = g.points.filter((p) => p.alarm).length
  const items = g.points
    .map((p) => {
      const color = p.alarm ? '#fb4d63' : groupOf(p).color
      const times = workTimeCompactLines(p)
        .map((line) => `<i>${escapeHtml(line)}</i>`)
        .join('')
      return (
        `<div class="vmap-grow" title="${escapeHtml(p.orderNo || '')}">` +
          `<span class="vmap-gveh"><b>${escapeHtml(p.plateNo || '未知车辆')}</b>` +
            `<em>${escapeHtml(vehicleText(p))}</em></span>` +
          `<span class="vmap-gdriver">${escapeHtml(p.staffName || '--')}</span>` +
          `<span class="vmap-gtime">${times}</span>` +
          `<span class="vmap-gstatus" style="color:${color};border-color:${color}66;background:${color}1f">` +
            `${escapeHtml(statusLabel(p.status))}</span>` +
        '</div>'
      )
    })
    .join('')

  const root = document.createElement('div')
  root.className = 'vmap-popup vmap-popup-group'
  root.innerHTML =
    '<div class="vmap-popup-head">' +
      `<span class="vmap-popup-title">该点位 ${g.points.length} 台车</span>` +
      (alarmCount ? `<span class="vmap-popup-alert">${alarmCount} 条报警</span>` : '') +
      '<button type="button" class="vmap-popup-close" aria-label="关闭">×</button>' +
    '</div>' +
    `<div class="vmap-popup-list">${items}</div>`
  bindClose(root)
  // 列表滚动时阻止事件冒泡到地图，避免滚轮被识别为地图缩放
  root.querySelector('.vmap-popup-list')?.addEventListener('wheel', (e) => e.stopPropagation(), { passive: true })
  return root
}

function buildPopup(g: MapPointGroup): HTMLElement {
  return g.points.length === 1 ? buildSinglePopup(g.points[0]) : buildGroupPopup(g)
}

function popupSignature(g: MapPointGroup): string {
  return g.points
    .map((p) => [
      p.orderNo,
      p.plateNo,
      p.staffName,
      p.status,
      p.alarm,
      p.expectedStartAt,
      p.startedAt,
      p.suspendedAt,
      p.updatedAt
    ].join('|'))
    .join(';')
}

function openInfo(g: MapPointGroup) {
  if (!amap || !infoWindow) return
  activeGroupKey = g.key
  activeSignature = popupSignature(g)
  infoWindow.setContent(buildPopup(g))
  infoWindow.open(amap, [g.lng, g.latitude])
}

/** 高德点位：同坐标聚合为一个圆点，多点位显示台数；异常点位叠加红色光圈 */
function renderAmap() {
  const AMap = window.AMap
  if (!amap || !AMap) return
  markers.forEach((m) => m.setMap(null))
  markers = []

  for (const g of groups.value) {
    const color = g.color
    const count = g.points.length
    const size = count > 1 ? Math.min(16 + (count - 2) * 2, 30) : 14
    if (g.alarm) {
      const halo = new AMap.CircleMarker({
        center: [g.lng, g.latitude],
        radius: size / 2 + 6,
        strokeColor: '#fb4d63',
        strokeOpacity: 0.45,
        strokeWeight: 1,
        fillColor: '#fb4d63',
        fillOpacity: 0.18,
        zIndex: 100
      })
      halo.setMap(amap)
      markers.push(halo)
    }
    const dot = document.createElement('div')
    dot.className = count > 1 ? 'vmap-dot multi' : 'vmap-dot'
    dot.style.width = `${size}px`
    dot.style.height = `${size}px`
    dot.style.background = color
    dot.title = count > 1 ? `该点位 ${count} 台车` : g.points[0].plateNo
    if (count > 1) dot.textContent = String(count)
    const marker = new AMap.Marker({
      position: [g.lng, g.latitude],
      content: dot,
      anchor: 'center',
      zIndex: g.alarm ? 120 : 110
    })
    marker.on('click', () => openInfo(g))
    marker.setMap(amap)
    markers.push(marker)
  }

  // 15s 刷新：气泡打开时按点位键回填最新数据；点位消失则收起气泡
  if (activeGroupKey) {
    const fresh = groups.value.find((g) => g.key === activeGroupKey)
    if (fresh) {
      const sig = popupSignature(fresh)
      if (sig !== activeSignature) {
        activeSignature = sig
        infoWindow?.setContent(buildPopup(fresh))
      }
    } else {
      activeGroupKey = null
      activeSignature = ''
      infoWindow?.close()
    }
  }

  if (points.value.length) {
    // 用户正在查看点位气泡时不重置视野，避免地图在刷新时跳回全量点位
    if (!activeGroupKey) amap.setFitView(markers, false, [60, 60, 60, 60])
  } else {
    amap.setZoomAndCenter(11, [DEFAULT_CENTER.lng, DEFAULT_CENTER.lat])
  }
}

// ---- ECharts 降级渲染 ----
function axisRange(values: number[], fallback: [number, number]): [number, number] {
  if (!values.length) return fallback
  const min = Math.min(...values)
  const max = Math.max(...values)
  const pad = Math.max((max - min) * 0.25, 0.008)
  return [Number((min - pad).toFixed(4)), Number((max + pad).toFixed(4))]
}

function render() {
  if (!chart) return
  const pts = points.value
  const normal = pts.filter((p) => !p.alarm)
  const alarmed = pts.filter((p) => p.alarm)

  const toData = (list: VehicleMapPoint[]) =>
    list.map((p) => ({
      value: [p.lng, p.latitude],
      name: p.plateNo,
      plateNo: p.plateNo,
      vehicleType: p.vehicleType,
      vehicleSpec: p.vehicleSpec,
      vehicleText: vehicleText(p),
      staffName: p.staffName,
      orderNo: p.orderNo,
      statusText: statusLabel(p.status),
      workTime: workTimeLines(p).join('<br/>'),
      updatedAtText: fmtMDHM(p.updatedAt)
    }))

  const series: Record<string, unknown>[] = GROUPS.map((g) => ({
    name: g.name,
    type: 'scatter',
    symbolSize: 12,
    itemStyle: { color: g.color, opacity: 0.95 },
    data: toData(normal.filter((p) => groupOf(p) === g))
  }))

  // 异常点位：effectScatter 橙红闪烁 + markPoint 放大标记
  series.push({
    name: '异常高亮',
    type: 'effectScatter',
    symbolSize: 18,
    rippleEffect: { scale: 2.8, brushType: 'stroke' },
    itemStyle: { color: '#fb4d63' },
    zlevel: 2,
    data: toData(alarmed),
    markPoint: {
      symbol: 'pin',
      symbolSize: 22,
      itemStyle: { color: '#fb4d63' },
      label: { show: false },
      data: alarmed.map((p) => ({ coord: [p.lng, p.latitude] }))
    }
  })

  const lngRange = axisRange(pts.map((p) => p.lng), [116.9, 117.25])
  const latRange = axisRange(pts.map((p) => p.latitude), [36.55, 36.85])

  chart.setOption(
    {
      animation: false,
      backgroundColor: 'rgba(6,12,26,.5)',
      tooltip: {
        trigger: 'item',
        backgroundColor: 'rgba(13,28,54,.92)',
        borderColor: 'rgba(64,156,255,.35)',
        textStyle: { color: '#dbe7f5', fontSize: 12 },
        formatter: (params: { data: Record<string, string> }) => {
          const d = params.data
          const lines = [
            `<b>${d.plateNo}</b>`,
            `司机：${d.staffName || '--'}`,
            `车辆：${d.vehicleText || '--'}`,
            `作业时间：${d.workTime || '--'}`,
            `工单：${d.orderNo || '--'}`,
            `状态：${d.statusText}`,
            `最后更新：${d.updatedAtText}`
          ]
          return lines.join('<br/>')
        }
      },
      legend: {
        top: 4,
        right: 8,
        icon: 'circle',
        itemWidth: 8,
        itemHeight: 8,
        textStyle: { color: '#7d93b5', fontSize: 12 },
        data: [...GROUPS.map((g) => g.name), '异常高亮']
      },
      grid: { left: 48, right: 20, top: 32, bottom: 28 },
      xAxis: {
        type: 'value',
        min: lngRange[0],
        max: lngRange[1],
        axisLine: { lineStyle: { color: 'rgba(64,156,255,.35)' } },
        axisLabel: { color: '#7d93b5', fontSize: 11 },
        splitLine: { lineStyle: { color: 'rgba(64,156,255,.12)', type: 'dashed' } }
      },
      yAxis: {
        type: 'value',
        min: latRange[0],
        max: latRange[1],
        axisLine: { lineStyle: { color: 'rgba(64,156,255,.35)' } },
        axisLabel: { color: '#7d93b5', fontSize: 11 },
        splitLine: { lineStyle: { color: 'rgba(64,156,255,.12)', type: 'dashed' } }
      },
      series
    },
    { notMerge: true }
  )
}

async function initFallbackChart() {
  mode.value = 'echarts'
  await nextTick()
  if (chartEl.value) {
    chart = echarts.init(chartEl.value)
    render()
  }
}

onMounted(async () => {
  try {
    const keys = await getAmapPublicKeys()
    if (keys.jsapiKey) {
      mode.value = 'amap'
      await nextTick()
      await initAmap(keys.jsapiKey, keys.securityJscode)
      renderAmap()
      return
    }
  } catch (e) {
    console.warn('高德地图加载失败，降级为 ECharts 点位图', e)
    amap?.destroy()
    amap = null
    infoWindow = null
  }
  await initFallbackChart()
})

watch(
  points,
  () => {
    if (mode.value === 'amap') renderAmap()
    else render()
  },
  { deep: true }
)

onUnmounted(() => {
  markers.forEach((m) => m.setMap(null))
  markers = []
  activeGroupKey = null
  activeSignature = ''
  infoWindow?.close()
  infoWindow = null
  amap?.destroy()
  amap = null
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.map-chart {
  width: 100%;
  height: 100%;
}

.map-badge {
  color: var(--cyan2);
  font-size: 13px;
}

.map-legend {
  position: absolute;
  left: 14px;
  bottom: 12px;
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 5px 10px;
  border-radius: 6px;
  background: rgba(6, 12, 26, 0.66);
  border: 1px solid rgba(64, 156, 255, 0.22);
  font-size: 12px;
  color: var(--sub);
  pointer-events: none;
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.legend-item i {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}
.legend-item i.alarm {
  background: #fb4d63;
  box-shadow: 0 0 0 3px rgba(251, 77, 99, 0.28);
}

.map-fallback {
  position: absolute;
  top: 8px;
  left: 50%;
  transform: translateX(-50%);
  padding: 3px 10px;
  border-radius: 10px;
  background: rgba(251, 77, 99, 0.16);
  border: 1px solid rgba(251, 77, 99, 0.35);
  color: #ffb3be;
  font-size: 12px;
  pointer-events: none;
}

.map-empty {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--sub);
  font-size: 13px;
  pointer-events: none;
}
</style>

<style>
/* 高德信息窗内容由 JS 动态创建，不经过 SFC 模板，需用全局样式（类名带 vmap- 前缀避免污染） */
.vmap-popup {
  min-width: 248px;
  max-width: 320px;
  padding: 10px 12px 11px;
  border-radius: 8px;
  background: linear-gradient(180deg, rgba(12, 26, 50, 0.98), rgba(7, 16, 33, 0.98));
  border: 1px solid rgba(64, 156, 255, 0.45);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.5), inset 0 0 0 1px rgba(56, 189, 248, 0.06);
  color: var(--txt);
  font-family: 'PingFang SC', 'Microsoft YaHei', system-ui, sans-serif;
  font-size: 13px;
  line-height: 1.65;
  pointer-events: auto;
}

.vmap-popup-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-bottom: 7px;
  margin-bottom: 6px;
  border-bottom: 1px solid rgba(64, 156, 255, 0.18);
}

.vmap-popup-plate {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 0.5px;
  color: var(--cyan2);
  white-space: nowrap;
}

.vmap-popup-status {
  margin-left: auto;
  padding: 0 7px;
  border: 1px solid;
  border-radius: 3px;
  font-size: 11px;
  line-height: 17px;
  white-space: nowrap;
}

.vmap-popup-close {
  flex: none;
  width: 20px;
  height: 20px;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--sub);
  font-size: 16px;
  line-height: 18px;
  cursor: pointer;
}

.vmap-popup-close:hover {
  color: var(--txt);
  background: rgba(64, 156, 255, 0.14);
}

.vmap-popup-row {
  display: flex;
  gap: 10px;
}

.vmap-popup-k {
  flex: none;
  width: 60px;
  color: var(--sub);
}

.vmap-popup-v {
  flex: 1;
  min-width: 0;
  color: var(--txt);
  word-break: break-all;
}

/* 点位圆点：单点无数字，多点显示台数 */
.vmap-dot {
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  border: 2px solid #0a1526;
  box-shadow: 0 0 10px rgba(56, 189, 248, 0.45);
  color: #06101f;
  font-family: 'PingFang SC', 'Microsoft YaHei', system-ui, sans-serif;
  font-size: 10px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  user-select: none;
}

.vmap-dot.multi {
  font-size: 11px;
}

/* 多点位气泡：同一位置多台车的清单 */
.vmap-popup-group {
  min-width: 384px;
  max-width: 440px;
  padding: 9px 11px 10px;
}

.vmap-popup-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--cyan2);
  white-space: nowrap;
}

.vmap-popup-alert {
  padding: 0 7px;
  border: 1px solid rgba(251, 77, 99, 0.5);
  border-radius: 3px;
  background: rgba(251, 77, 99, 0.12);
  color: #ff8a98;
  font-size: 11px;
  line-height: 17px;
  white-space: nowrap;
}

.vmap-popup-group .vmap-popup-close {
  margin-left: auto;
}

.vmap-popup-list {
  max-height: 240px;
  overflow-y: auto;
  margin: 0 -4px;
  padding: 0 4px;
  overscroll-behavior: contain;
}

/* 多车清单：车辆 / 司机 / 作业时间 / 状态 四列，一车一行 */
.vmap-grow {
  display: grid;
  grid-template-columns: 126px 46px minmax(0, 1fr) 50px;
  gap: 8px;
  align-items: center;
  padding: 4px 0;
  border-bottom: 1px solid rgba(64, 156, 255, 0.12);
}

.vmap-grow:last-child {
  border-bottom: 0;
}

.vmap-gveh {
  display: flex;
  align-items: baseline;
  gap: 5px;
  min-width: 0;
}

.vmap-gveh b {
  font-size: 13px;
  font-weight: 700;
  color: var(--txt);
  white-space: nowrap;
}

.vmap-gveh em {
  font-style: normal;
  font-size: 10px;
  color: var(--sub);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.vmap-gdriver {
  font-size: 12px;
  color: var(--txt);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.vmap-gtime {
  display: flex;
  flex-direction: column;
  min-width: 0;
  font-size: 11px;
  line-height: 1.4;
  color: var(--sub);
}

.vmap-gtime i {
  font-style: normal;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.vmap-gstatus {
  justify-self: end;
  padding: 0 6px;
  border: 1px solid;
  border-radius: 3px;
  font-size: 10px;
  line-height: 16px;
  white-space: nowrap;
}
</style>
