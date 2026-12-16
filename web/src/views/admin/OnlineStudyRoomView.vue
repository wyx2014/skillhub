<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  Check,
  Clock,
  Copy,
  Laptop,
  LayoutGrid,
  List,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  Users,
  Wifi,
  X,
} from 'lucide-vue-next'
import AdminFilterActions from '../../components/AdminFilterActions.vue'
import { apiUrl } from '../../lib/api-url'
import { logout, token } from '../../lib/auth'
import { locale, t } from '../../lib/i18n'
import {
  emptyDeskCount,
  formatClientPlatform,
  formatClientVersion,
  formatFocusDuration,
  formatHeartbeatAgo,
  formatSeatMeta,
  isKnownPlatform,
  maskDeviceId,
  normalizeDisplayVersion,
  platformLabel,
  seatAvatarPalette,
  seatInitials,
  type OnlineDashboard,
  type OnlineDeviceInfo,
  type OnlineUserSeat,
} from '../../lib/online-room'

type ViewMode = 'room' | 'table'

const POLL_SECONDS = 30
const router = useRouter()

const viewMode = ref<ViewMode>('room')
const dashboard = ref<OnlineDashboard | null>(null)
const loading = ref(false)
const loadError = ref('')
const search = ref('')
const appliedSearch = ref('')
const platform = ref('')
const version = ref('')
const countdown = ref(POLL_SECONDS)
const clockOffsetMs = ref(0)
const nowTick = ref(Date.now())
const newlyArrived = ref<Set<string>>(new Set())
const selectedUserId = ref<string | null>(null)
const selectedSnapshot = ref<OnlineUserSeat | null>(null)
const copiedDeviceId = ref<string | null>(null)
const dialog = ref<HTMLDialogElement>()

let activeRequest: AbortController | undefined
let tickTimer: ReturnType<typeof setInterval> | undefined
let arrivalResetTimer: ReturnType<typeof setTimeout> | undefined
let copyResetTimer: ReturnType<typeof setTimeout> | undefined
let knownUserIds = new Set<string>()
let initialized = false

const effectiveNow = computed(() => nowTick.value + clockOffsetMs.value)
const seats = computed(() => dashboard.value?.items ?? [])
const summary = computed(() => dashboard.value?.summary ?? {
  onlineUsers: 0,
  onlineDevices: 0,
  todayActiveUsers: 0,
  platforms: [],
  versions: [],
})

const hasActiveFilters = computed(() =>
  Boolean(appliedSearch.value || platform.value || version.value)
)

const openDesks = computed(() => emptyDeskCount(seats.value.length, hasActiveFilters.value))

const selectedSeat = computed<OnlineUserSeat | null>(() => {
  if (!selectedUserId.value) return null
  return seats.value.find(item => item.userId === selectedUserId.value) ?? selectedSnapshot.value
})

const selectedStillOnline = computed(() => {
  if (!selectedUserId.value) return false
  return seats.value.some(item => item.userId === selectedUserId.value)
})

const subtitleText = computed(() => {
  const count = summary.value.onlineUsers
  if (count <= 0) return t('当前暂无在线用户，等待 TP Cowork 客户端接入')
  return t('当前有 {count} 位用户正在使用 TP Cowork', { count })
})

const platformOptions = [
  { value: 'macos', label: 'macOS' },
  { value: 'windows', label: 'Windows' },
  { value: 'linux', label: 'Linux' },
  { value: 'unknown', label: '未知 / 未上报' },
]

async function fetchDashboard(silent = false) {
  activeRequest?.abort()
  const controller = activeRequest = new AbortController()
  if (!silent) loading.value = true
  loadError.value = ''
  try {
    const query = new URLSearchParams()
    if (appliedSearch.value) query.set('search', appliedSearch.value)
    if (platform.value) query.set('platform', platform.value)
    if (version.value) query.set('version', version.value)
    const suffix = query.toString() ? `?${query.toString()}` : ''
    const response = await fetch(apiUrl(`/tpcoworkapi/admin/online-users${suffix}`), {
      signal: controller.signal,
      headers: { Authorization: `Bearer ${token.value ?? ''}` },
    })
    if (response.status === 401) {
      logout()
      void router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
      return
    }
    if (response.status === 403) {
      void router.replace({ name: 'home' })
      return
    }
    if (!response.ok) throw new Error('failed to load online users')
    const body = await response.json() as { code: number; data: OnlineDashboard }
    if (body.code !== 200 || !body.data) throw new Error('failed to load online users')
    if (controller.signal.aborted) return

    const nextIds = new Set(body.data.items.map(item => item.userId))
    if (initialized) {
      const arrived = new Set<string>()
      for (const id of nextIds) {
        if (!knownUserIds.has(id)) arrived.add(id)
      }
      if (arrived.size > 0) {
        newlyArrived.value = arrived
        if (arrivalResetTimer) clearTimeout(arrivalResetTimer)
        arrivalResetTimer = setTimeout(() => { newlyArrived.value = new Set() }, 4500)
      }
    }
    knownUserIds = nextIds
    initialized = true

    dashboard.value = body.data
    clockOffsetMs.value = body.data.serverTime - Date.now()
    nowTick.value = Date.now()
    countdown.value = POLL_SECONDS

    if (selectedUserId.value) {
      const refreshed = body.data.items.find(item => item.userId === selectedUserId.value)
      if (refreshed) selectedSnapshot.value = refreshed
    }
  } catch {
    if (!controller.signal.aborted) {
      loadError.value = t('无法加载在线用户数据，请重试')
    }
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

function applyFilters() {
  appliedSearch.value = search.value.trim()
  void fetchDashboard(false)
}

function resetFilters() {
  search.value = ''
  appliedSearch.value = ''
  platform.value = ''
  version.value = ''
  void fetchDashboard(false)
}

function togglePlatformFilter(key: string) {
  platform.value = platform.value === key ? '' : key
  void fetchDashboard(false)
}

function toggleVersionFilter(ver: string) {
  version.value = version.value === ver ? '' : ver
  void fetchDashboard(false)
}

function openSeat(seat: OnlineUserSeat) {
  selectedUserId.value = seat.userId
  selectedSnapshot.value = seat
  if (dialog.value && !dialog.value.open) dialog.value.showModal()
}

function closeSeat() {
  dialog.value?.close()
  selectedUserId.value = null
  selectedSnapshot.value = null
}

async function copyDeviceId(deviceId: string) {
  try {
    await navigator.clipboard.writeText(deviceId)
    copiedDeviceId.value = deviceId
    if (copyResetTimer) clearTimeout(copyResetTimer)
    copyResetTimer = setTimeout(() => { copiedDeviceId.value = null }, 1800)
  } catch {
    // Ignore clipboard permission errors.
  }
}

function avatarStyle(seat: OnlineUserSeat) {
  const palette = seatAvatarPalette(seat.userId || seat.username)
  return { background: palette.bg, color: palette.fg }
}

function formatDateTime(ts: number): string {
  return new Date(ts).toLocaleString(locale.value)
}

function primaryIp(seat: OnlineUserSeat): string {
  const first = seat.devices.find(device => Boolean(device.clientIp))
  return first?.clientIp ?? '—'
}

function devicePlatformText(device: OnlineDeviceInfo): string {
  return formatClientPlatform(device.platform, device.arch, {
    legacy: device.source === 'client_config',
    legacyLabel: t('旧版客户端未上报'),
    unknownLabel: t('未知'),
  })
}

function deviceVersionText(device: OnlineDeviceInfo): string {
  return formatClientVersion(device.appVersion, {
    legacy: device.source === 'client_config',
    legacyLabel: t('旧版客户端未上报'),
    unknownLabel: t('未知版本'),
  })
}

function seatMetaText(seat: OnlineUserSeat): string {
  return formatSeatMeta(seat, {
    legacyUnreported: t('旧版客户端未上报'),
    unknownPlatform: t('未知'),
    unknownVersion: t('未知版本'),
  })
}

function isLegacyMetadataIncomplete(device: OnlineDeviceInfo): boolean {
  return device.source === 'client_config'
    && (!normalizeDisplayVersion(device.appVersion) || !isKnownPlatform(device.platform))
}

onMounted(() => {
  void fetchDashboard(false)
  tickTimer = setInterval(() => {
    nowTick.value = Date.now()
    if (document.visibilityState === 'hidden') return
    if (countdown.value <= 1) {
      countdown.value = POLL_SECONDS
      void fetchDashboard(true)
    } else {
      countdown.value -= 1
    }
  }, 1000)
})

onBeforeUnmount(() => {
  activeRequest?.abort()
  if (tickTimer) clearInterval(tickTimer)
  if (arrivalResetTimer) clearTimeout(arrivalResetTimer)
  if (copyResetTimer) clearTimeout(copyResetTimer)
})
</script>

<template>
  <section class="adm-page">
    <!-- Unified Page Header -->
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('在线用户') }}</h1>
          <span class="adm-badge" :class="summary.onlineUsers > 0 ? 'adm-badge-success' : ''">
            <span class="adm-dot" :class="{ 'live-pulse': summary.onlineUsers > 0 }" aria-hidden="true" />
            <span>{{ t('{seconds} 秒后自动刷新', { seconds: countdown }) }}</span>
          </span>
        </div>
        <p class="adm-page-desc">{{ subtitleText }}</p>
      </div>

      <div class="adm-page-actions">
        <div class="adm-segmented" role="group" :aria-label="t('视图切换')">
          <button type="button" :class="{ active: viewMode === 'room' }" @click="viewMode = 'room'">
            <LayoutGrid :size="14" />
            <span>{{ t('工位') }}</span>
          </button>
          <button type="button" :class="{ active: viewMode === 'table' }" @click="viewMode = 'table'">
            <List :size="14" />
            <span>{{ t('列表') }}</span>
          </button>
        </div>

        <button type="button" class="adm-btn" :disabled="loading" @click="fetchDashboard(false)">
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('刷新') }}</span>
        </button>
      </div>
    </header>

    <!-- Unified KPI Row -->
    <div class="adm-kpi-grid adm-kpi-grid-4">
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('当前在线人数') }}</span>
          <span class="adm-kpi-icon success"><Users :size="15" /></span>
        </div>
        <div class="adm-kpi-value">{{ summary.onlineUsers }}</div>
        <p class="adm-kpi-foot">{{ t('去重在线 Cowork 账号') }}</p>
      </article>

      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('在线终端数') }}</span>
          <span class="adm-kpi-icon primary"><Laptop :size="15" /></span>
        </div>
        <div class="adm-kpi-value">{{ summary.onlineDevices }}</div>
        <p class="adm-kpi-foot">{{ t('当前活跃桌面终端总数') }}</p>
      </article>

      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('今日活跃') }}</span>
          <span class="adm-kpi-icon warn"><Clock :size="15" /></span>
        </div>
        <div class="adm-kpi-value">{{ summary.todayActiveUsers }}</div>
        <p class="adm-kpi-foot">{{ t('今日登录活跃人数 (DAU)') }}</p>
      </article>

      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('平台与版本分布') }}</span>
          <span class="adm-kpi-icon"><Wifi :size="15" /></span>
        </div>
        <div v-if="summary.platforms.length || summary.versions.length" class="dist-groups">
          <div class="pill-row">
            <button
              v-for="bucket in summary.platforms"
              :key="'p-' + bucket.key"
              type="button"
              class="dist-pill"
              :class="{ selected: platform === bucket.key }"
              @click="togglePlatformFilter(bucket.key)"
            >
              <span>{{ platformLabel(bucket.key, t('未知 / 未上报')) }}</span>
              <strong>{{ bucket.count }}</strong>
            </button>
          </div>
          <div class="pill-row">
            <button
              v-for="bucket in summary.versions.slice(0, 4)"
              :key="'v-' + bucket.key"
              type="button"
              class="dist-pill"
              :class="{ selected: version === bucket.key }"
              @click="toggleVersionFilter(bucket.key)"
            >
              <span>{{ bucket.key === 'unknown' ? t('未知 / 未上报版本') : `v${normalizeDisplayVersion(bucket.key) ?? bucket.key}` }}</span>
              <strong>{{ bucket.count }}</strong>
            </button>
          </div>
        </div>
        <p v-else class="adm-kpi-foot">{{ t('暂无在线终端分布') }}</p>
      </article>
    </div>

    <!-- Main Surface Card -->
    <div class="adm-card">
      <form class="adm-toolbar" @submit.prevent="applyFilters">
        <label class="adm-search">
          <Search :size="15" />
          <input
            v-model="search"
            type="search"
            maxlength="200"
            :placeholder="t('搜索用户名、设备 ID 或 IP')"
            :aria-label="t('搜索用户名、设备 ID 或 IP')"
          />
        </label>

        <select v-model="platform" class="adm-select" :aria-label="t('筛选平台')" @change="applyFilters">
          <option value="">{{ t('全部平台') }}</option>
          <option v-for="item in platformOptions" :key="item.value" :value="item.value">
            {{ item.value === 'unknown' ? t('未知 / 未上报') : item.label }}
          </option>
        </select>

        <select v-model="version" class="adm-select" :aria-label="t('筛选版本')" @change="applyFilters">
          <option value="">{{ t('全部版本') }}</option>
          <option v-for="bucket in summary.versions" :key="bucket.key" :value="bucket.key">
            {{ bucket.key === 'unknown' ? t('未知 / 未上报版本') : `v${normalizeDisplayVersion(bucket.key) ?? bucket.key}` }} ({{ bucket.count }})
          </option>
        </select>

        <AdminFilterActions :active="!!(hasActiveFilters || search)" @reset="resetFilters" />
        <span class="toolbar-hint">
          {{ hasActiveFilters ? t('筛选命中 {count} 位在线用户', { count: seats.length })
            : viewMode === 'room' ? t('点击任意工位查看设备与连接详情') : t('共 {count} 位在线用户', { count: seats.length }) }}
        </span>
      </form>

      <div v-if="loadError" class="adm-card-body">
        <div class="adm-alert error" role="alert">
          <span>{{ loadError }}</span>
          <button type="button" class="adm-btn adm-btn-sm" @click="fetchDashboard(false)">{{ t('重试') }}</button>
        </div>
      </div>

      <div v-else-if="loading && !dashboard" class="adm-empty" role="status">
        <span>{{ t('正在加载在线用户…') }}</span>
      </div>

      <!-- Spatial Workspace Desk View -->
      <div v-else-if="viewMode === 'room'" class="workspace-canvas">
        <div v-if="hasActiveFilters && !seats.length" class="adm-empty">
          <p>{{ t('当前筛选条件下没有在线用户') }}</p>
          <button type="button" class="adm-btn adm-btn-sm" @click="resetFilters">
            <RotateCcw :size="14" />
            <span>{{ t('清空筛选') }}</span>
          </button>
        </div>

        <template v-else>
          <div v-if="!seats.length" class="quiet-banner">
            {{ t('当前暂无在线用户，客户端连接后将自动点亮下方工位') }}
          </div>

          <div class="desk-grid">
            <button
              v-for="seat in seats"
              :key="seat.userId"
              type="button"
              class="desk-card occupied"
              :class="{ arrived: newlyArrived.has(seat.userId), legacy: seat.legacyOnly }"
              @click="openSeat(seat)"
            >
              <span class="lamp-halo" aria-hidden="true" />

              <div class="desk-top">
                <div class="lamp-status">
                  <svg class="desk-lamp lit" viewBox="0 0 28 28" width="20" height="20" aria-hidden="true">
                    <path d="M10 23h8M14 23v-7M14 16l-3-7h9l-2.5 5.5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
                    <path class="lamp-shade" d="M8.5 9.5L12 5h8l2 4.5z" />
                    <circle class="lamp-bulb" cx="15" cy="11.2" r="2.2" />
                  </svg>
                  <span class="focus-chip">
                    <span class="focus-dot" aria-hidden="true" />
                    {{ formatFocusDuration(seat.onlineSince, effectiveNow, locale) }}
                  </span>
                </div>

                <div class="desk-badges">
                  <span v-if="seat.deviceCount > 1" class="mini-badge multi">
                    <Laptop :size="11" />
                    ×{{ seat.deviceCount }}
                  </span>
                  <span v-if="seat.legacyOnly" class="mini-badge compat">
                    {{ t('兼容') }}
                  </span>
                </div>
              </div>

              <div class="desk-avatar-stage">
                <div class="seat-avatar" :style="avatarStyle(seat)">
                  <span>{{ seatInitials(seat.username) }}</span>
                  <span v-if="seat.role === 'admin'" class="admin-crown" :title="t('管理员')">
                    <ShieldCheck :size="12" />
                  </span>
                </div>
                <div class="desk-laptop" aria-hidden="true">
                  <span class="laptop-screen" />
                  <span class="laptop-base" />
                </div>
              </div>

              <div class="desk-surface" aria-hidden="true" />

              <div class="desk-nameplate">
                <strong class="seat-name" :title="seat.username">{{ seat.username }}</strong>
                <div class="seat-meta">
                  <span>{{ seatMetaText(seat) }}</span>
                </div>
              </div>
            </button>

            <div
              v-for="idx in openDesks"
              :key="'empty-' + idx"
              class="desk-card vacant"
              aria-hidden="true"
            >
              <div class="desk-top">
                <svg class="desk-lamp off" viewBox="0 0 28 28" width="19" height="19">
                  <path d="M10 23h8M14 23v-7M14 16l-3-7h9l-2.5 5.5" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
                  <path d="M8.5 9.5L12 5h8l2 4.5z" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round" />
                </svg>
                <span class="vacant-tag">{{ t('空闲') }}</span>
              </div>
              <div class="vacant-middle">
                <span class="vacant-chair" />
              </div>
              <div class="desk-surface vacant-surface" />
              <div class="vacant-caption">{{ t('空闲工位') }}</div>
            </div>
          </div>
        </template>
      </div>

      <!-- Compact Table View -->
      <div v-else class="adm-table-wrap">
        <table class="adm-table">
          <thead>
            <tr>
              <th>{{ t('用户') }}</th>
              <th>{{ t('设备数') }}</th>
              <th>{{ t('平台与版本') }}</th>
              <th>{{ t('接入方式') }}</th>
              <th>{{ t('客户端 IP') }}</th>
              <th>{{ t('在线时长') }}</th>
              <th>{{ t('最近心跳') }}</th>
              <th class="adm-action-cell">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="seat in seats" :key="seat.userId">
              <td>
                <div class="table-user">
                  <span class="table-avatar" :style="avatarStyle(seat)">{{ seatInitials(seat.username) }}</span>
                  <strong>{{ seat.username }}</strong>
                  <span v-if="seat.role === 'admin'" class="adm-badge adm-badge-info">{{ t('管理员') }}</span>
                </div>
              </td>
              <td>{{ seat.deviceCount }}</td>
              <td>{{ seatMetaText(seat) }}</td>
              <td>
                <span class="adm-badge" :class="seat.legacyOnly ? '' : 'adm-badge-success'">
                  {{ seat.legacyOnly ? t('配置刷新兼容') : t('实时心跳') }}
                </span>
              </td>
              <td class="adm-mono">{{ primaryIp(seat) }}</td>
              <td>{{ formatFocusDuration(seat.onlineSince, effectiveNow, locale) }}</td>
              <td>{{ formatHeartbeatAgo(seat.lastSeenAt, effectiveNow, locale) }}</td>
              <td class="adm-action-cell">
                <button type="button" class="adm-link-btn" @click="openSeat(seat)">{{ t('查看详情') }}</button>
              </td>
            </tr>
            <tr v-if="!seats.length">
              <td colspan="8">
                <div class="adm-empty">
                  <p>{{ hasActiveFilters ? t('当前筛选条件下没有在线用户') : t('当前暂无在线 Cowork 用户') }}</p>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Unified Right Drawer -->
    <dialog ref="dialog" class="adm-drawer" aria-labelledby="seat-drawer-title" @cancel.prevent="closeSeat">
      <div v-if="selectedSeat" class="adm-drawer-inner">
        <div class="adm-drawer-head">
          <div class="drawer-user-head">
            <div class="drawer-avatar" :style="avatarStyle(selectedSeat)">
              {{ seatInitials(selectedSeat.username) }}
            </div>
            <div>
              <div class="drawer-title-row">
                <h2 id="seat-drawer-title">{{ selectedSeat.username }}</h2>
                <span class="adm-badge" :class="selectedSeat.role === 'admin' ? 'adm-badge-info' : ''">
                  {{ selectedSeat.role === 'admin' ? t('管理员') : t('普通用户') }}
                </span>
              </div>
              <p class="drawer-status-line">
                <span class="drawer-status-dot" :class="{ offline: !selectedStillOnline }" />
                <span v-if="selectedStillOnline">
                  {{ t('当前在线 · 已连续在线 {duration}', { duration: formatFocusDuration(selectedSeat.onlineSince, effectiveNow, locale) }) }}
                </span>
                <span v-else>{{ t('该用户已离线') }}</span>
              </p>
            </div>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeSeat">
            <X :size="18" />
          </button>
        </div>

        <div class="adm-drawer-body">
          <div class="drawer-summary-grid">
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('本次上线时间') }}</span>
              <strong>{{ formatDateTime(selectedSeat.onlineSince) }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('最近活跃') }}</span>
              <strong>{{ formatHeartbeatAgo(selectedSeat.lastSeenAt, effectiveNow, locale) }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('在线设备数') }}</span>
              <strong>{{ selectedSeat.deviceCount }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('用户 ID') }}</span>
              <strong class="adm-mono">{{ selectedSeat.userId }}</strong>
            </div>
          </div>

          <h3 class="drawer-section-title">{{ t('在线设备明细') }}</h3>

          <div class="device-list">
            <article v-for="device in selectedSeat.devices" :key="device.deviceId" class="device-card">
              <div class="device-card-head">
                <div class="device-id-wrap">
                  <Laptop :size="15" />
                  <code class="adm-mono" :title="device.deviceId">{{ maskDeviceId(device.deviceId) }}</code>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm"
                    :aria-label="t('复制设备 ID')"
                    @click="copyDeviceId(device.deviceId)"
                  >
                    <Check v-if="copiedDeviceId === device.deviceId" :size="12" />
                    <Copy v-else :size="12" />
                    <span>{{ copiedDeviceId === device.deviceId ? t('已复制') : t('复制') }}</span>
                  </button>
                </div>
                <span class="adm-badge" :class="device.source === 'heartbeat' ? 'adm-badge-success' : ''">
                  {{ device.source === 'heartbeat' ? t('实时心跳') : t('配置刷新兼容') }}
                </span>
              </div>

              <dl class="device-meta-grid">
                <div>
                  <dt>{{ t('客户端版本') }}</dt>
                  <dd>{{ deviceVersionText(device) }}</dd>
                </div>
                <div>
                  <dt>{{ t('操作系统') }}</dt>
                  <dd>{{ devicePlatformText(device) }}</dd>
                </div>
                <div>
                  <dt>{{ t('客户端 IP') }}</dt>
                  <dd class="adm-mono">{{ device.clientIp || '—' }}</dd>
                </div>
                <div>
                  <dt>{{ t('最近心跳') }}</dt>
                  <dd>{{ formatHeartbeatAgo(device.lastSeenAt, effectiveNow, locale) }}</dd>
                </div>
                <div>
                  <dt>{{ t('本次上线时间') }}</dt>
                  <dd>{{ formatDateTime(device.onlineSince) }}</dd>
                </div>
                <div>
                  <dt>{{ t('持续在线') }}</dt>
                  <dd>{{ formatFocusDuration(device.onlineSince, effectiveNow, locale) }}</dd>
                </div>
              </dl>
              <p v-if="isLegacyMetadataIncomplete(device)" class="device-legacy-note">
                {{ t('该设备当前通过配置刷新兼容感知在线，升级至新版 TP Cowork 后将自动上报客户端版本与操作系统') }}
              </p>
            </article>
          </div>
        </div>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.live-pulse {
  box-shadow: 0 0 0 0 rgba(4, 120, 87, 0.45);
  animation: livePulse 2.4s ease-out infinite;
}

@keyframes livePulse {
  0% { box-shadow: 0 0 0 0 rgba(4, 120, 87, 0.45); }
  70% { box-shadow: 0 0 0 6px rgba(4, 120, 87, 0); }
  100% { box-shadow: 0 0 0 0 rgba(4, 120, 87, 0); }
}

.dist-groups {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 2px;
}

.pill-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.dist-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: 999px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface-subtle);
  color: var(--adm-ink-2);
  font-size: 12px;
  transition: border-color 0.14s ease, background 0.14s ease, color 0.14s ease;
}

.dist-pill:hover {
  border-color: var(--adm-primary);
  color: var(--adm-ink);
}

.dist-pill.selected {
  border-color: var(--adm-primary);
  background: var(--adm-primary);
  color: #ffffff;
}

.dist-pill strong {
  font-variant-numeric: tabular-nums;
}

.toolbar-hint {
  margin-inline-start: auto;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

/* Integrated Spatial Workspace Canvas */
.workspace-canvas {
  --ws-bg: #f8fafc;
  --ws-dot: rgba(148, 163, 184, 0.24);
  --ws-card: #ffffff;
  --ws-card-hover: #ffffff;
  --ws-border: #e2e8f0;
  --ws-ink: #0f172a;
  --ws-ink-soft: #64748b;
  --ws-chip-bg: #f1f5f9;
  --ws-chip-fg: #475569;
  --ws-desk-edge: linear-gradient(90deg, #cbd5e1 0%, #94a3b8 50%, #cbd5e1 100%);
  --ws-lamp-lit: #d97706;
  --ws-lamp-bulb: #f59e0b;
  --ws-lamp-halo: radial-gradient(ellipse at 28% 4%, rgba(245, 158, 11, 0.15) 0%, rgba(245, 158, 11, 0.03) 48%, transparent 74%);
  --ws-vacant-bg: rgba(255, 255, 255, 0.65);
  --ws-vacant-border: #dbe3ee;
  --ws-live: #10b981;
  --ws-accent: #2563eb;

  padding: 20px;
  border-radius: 0 0 var(--adm-radius) var(--adm-radius);
  background-color: var(--ws-bg);
  background-image: radial-gradient(var(--ws-dot) 1px, transparent 1px);
  background-size: 18px 18px;
  color: var(--ws-ink);
}

.quiet-banner {
  margin-bottom: 14px;
  padding: 10px 14px;
  border-radius: 9px;
  border: 1px dashed var(--ws-border);
  background: var(--ws-vacant-bg);
  color: var(--ws-ink-soft);
  font-size: 12.5px;
  text-align: center;
}

.desk-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.desk-card {
  position: relative;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  text-align: left;
  border-radius: 12px;
  padding: 13px 14px 14px;
  border: 1px solid var(--ws-border);
  background: var(--ws-card);
  color: var(--ws-ink);
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.05);
  transition: transform 0.16s ease, box-shadow 0.16s ease, border-color 0.16s ease, background 0.16s ease;
}

.desk-card.occupied:hover {
  transform: translateY(-2px);
  background: var(--ws-card-hover);
  border-color: var(--ws-accent);
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.09);
}

.desk-card.occupied.legacy {
  border-style: dashed;
}

.desk-card.occupied.arrived {
  animation: seatArrive 1.2s ease-out;
}

@keyframes seatArrive {
  0% { opacity: 0.45; transform: translateY(6px); box-shadow: 0 0 0 4px rgba(37, 99, 235, 0.25); }
  100% { opacity: 1; transform: translateY(0); }
}

.lamp-halo {
  position: absolute;
  inset: 0;
  background: var(--ws-lamp-halo);
  pointer-events: none;
}

.desk-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.lamp-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.desk-lamp.lit { color: var(--ws-lamp-lit); }
.desk-lamp.lit .lamp-shade { fill: var(--ws-lamp-lit); opacity: 0.9; }
.desk-lamp.lit .lamp-bulb { fill: var(--ws-lamp-bulb); filter: drop-shadow(0 0 4px var(--ws-lamp-bulb)); }
.desk-lamp.off { color: var(--ws-ink-soft); opacity: 0.42; }

.focus-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--ws-chip-bg);
  color: var(--ws-chip-fg);
  font-size: 11.5px;
  font-weight: 560;
  font-variant-numeric: tabular-nums;
}

.focus-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--ws-live);
}

.desk-badges {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.mini-badge {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 6px;
  border-radius: 6px;
  font-size: 11px;
  font-weight: 600;
}

.mini-badge.multi {
  background: rgba(37, 99, 235, 0.12);
  color: var(--ws-accent);
}

.mini-badge.compat {
  background: var(--ws-chip-bg);
  color: var(--ws-ink-soft);
}

.desk-avatar-stage {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-top: 14px;
  margin-bottom: 6px;
}

.seat-avatar {
  position: relative;
  width: 46px;
  height: 46px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  font-size: 15px;
  font-weight: 700;
}

.admin-crown {
  position: absolute;
  right: -3px;
  bottom: -2px;
  width: 18px;
  height: 18px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  background: var(--ws-card);
  color: var(--ws-accent);
  border: 1px solid var(--ws-border);
}

.desk-laptop {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-top: 6px;
}

.laptop-screen {
  width: 32px;
  height: 13px;
  border-radius: 3px 3px 1px 1px;
  background: var(--ws-chip-bg);
  border: 1.5px solid var(--ws-border);
}

.laptop-base {
  width: 42px;
  height: 3px;
  border-radius: 999px;
  background: var(--ws-border);
}

.desk-surface {
  position: relative;
  z-index: 1;
  height: 4px;
  border-radius: 999px;
  background: var(--ws-desk-edge);
  margin: 0 2px 10px;
  opacity: 0.72;
}

.desk-nameplate {
  position: relative;
  z-index: 1;
  text-align: center;
}

.seat-name {
  display: block;
  font-size: 14px;
  font-weight: 660;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.seat-meta {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  margin-top: 3px;
  font-size: 12px;
  color: var(--ws-ink-soft);
}

.desk-card.vacant {
  border-style: dashed;
  border-color: var(--ws-vacant-border);
  background: var(--ws-vacant-bg);
  box-shadow: none;
  cursor: default;
}

.vacant-tag {
  font-size: 11px;
  color: var(--ws-ink-soft);
  opacity: 0.72;
}

.vacant-middle {
  flex: 1;
  display: grid;
  place-items: center;
  min-height: 74px;
}

.vacant-chair {
  width: 32px;
  height: 32px;
  border-radius: 999px;
  border: 1.5px dashed var(--ws-vacant-border);
}

.vacant-surface { opacity: 0.35; }

.vacant-caption {
  text-align: center;
  font-size: 12px;
  color: var(--ws-ink-soft);
  opacity: 0.68;
  padding-bottom: 4px;
}

/* Table helpers */
.table-user {
  display: inline-flex;
  align-items: center;
  gap: 9px;
}

.table-avatar {
  width: 28px;
  height: 28px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  font-size: 11px;
  font-weight: 700;
}

/* Drawer specifics */
.drawer-user-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.drawer-avatar {
  width: 42px;
  height: 42px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  font-size: 14.5px;
  font-weight: 700;
  flex-shrink: 0;
}

.drawer-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.drawer-status-line {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.drawer-status-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: #10b981;
}

.drawer-status-dot.offline {
  background: #94a3b8;
}

.drawer-summary-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.drawer-stat {
  padding: 11px 13px;
  border-radius: 9px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
}

.drawer-stat-label {
  display: block;
  font-size: 12px;
  color: var(--adm-ink-3);
  margin-bottom: 3px;
}

.drawer-stat strong {
  font-size: 13px;
  word-break: break-all;
}

.drawer-section-title {
  margin: 22px 0 12px;
  font-size: 14px;
  font-weight: 660;
  color: var(--adm-ink);
}

.device-list {
  display: grid;
  gap: 12px;
}

.device-card {
  border: 1px solid var(--adm-border);
  border-radius: 10px;
  padding: 14px;
  background: var(--adm-surface);
}

.device-card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.device-id-wrap {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--adm-ink-2);
}

.device-meta-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 14px;
  margin: 12px 0 0;
}

.device-meta-grid dt {
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.device-meta-grid dd {
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--adm-ink);
  font-weight: 540;
}

.device-legacy-note {
  margin: 12px 0 0;
  padding: 8px 10px;
  border-radius: 7px;
  background: var(--adm-canvas);
  border: 1px dashed var(--adm-border);
  font-size: 12px;
  line-height: 1.5;
  color: var(--adm-ink-3);
}

@media (max-width: 1120px) {
  .desk-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 780px) {
  .workspace-canvas {
    padding: 14px;
  }
  .desk-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .toolbar-hint {
    margin-inline-start: 0;
    width: 100%;
  }
}

@media (max-width: 520px) {
  .desk-grid,
  .drawer-summary-grid,
  .device-meta-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
