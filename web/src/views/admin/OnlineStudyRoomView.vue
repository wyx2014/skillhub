<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Activity,
  Check,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Clock,
  Copy,
  Download,
  Info,
  Laptop,
  LayoutGrid,
  List,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldCheck,
  TrendingUp,
  UserCheck,
  Users,
  Wifi,
  X,
} from 'lucide-vue-next'
import AdminFilterActions from '../../components/AdminFilterActions.vue'
import AdminPager from '../../components/AdminPager.vue'
import AdminPopover from '../../components/AdminPopover.vue'
import { apiUrl } from '../../lib/api-url'
import { logout, token } from '../../lib/auth'
import { locale, t } from '../../lib/i18n'
import {
  buildTrendChartGeometry,
  dateSpanDays,
  emptyDeskCount,
  extractFilenameFromDisposition,
  formatChangePct,
  formatClientPlatform,
  formatClientVersion,
  formatFocusDuration,
  formatHeartbeatAgo,
  formatSeatMeta,
  formatShanghaiTime,
  formatWeekday,
  isKnownPlatform,
  maskDeviceId,
  normalizeDisplayVersion,
  platformLabel,
  seatAvatarPalette,
  seatInitials,
  shiftDateString,
  shortMonthDay,
  todayInShanghai,
  type DailyActiveUserItem,
  type DailyStatItem,
  type DailyUsersResponse,
  type OnlineDashboard,
  type OnlineDeviceInfo,
  type OnlineHistoryResponse,
  type OnlineUserSeat,
} from '../../lib/online-room'

type MainTab = 'live' | 'history'
type ViewMode = 'room' | 'table'
type RangePreset = 7 | 30 | 90 | 'custom'
type ExportType = 'summary' | 'daily-users' | 'range-users'

const POLL_SECONDS = 30
const route = useRoute()
const router = useRouter()

const mainTab = ref<MainTab>(route.query.tab === 'history' ? 'history' : 'live')

// Real-time view state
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

// History archive view state
const todayDate = computed(() => todayInShanghai(nowTick.value + clockOffsetMs.value))
const rangePreset = ref<RangePreset>(30)
const startDate = ref(shiftDateString(todayInShanghai(), -29))
const endDate = ref(todayInShanghai())
const selectedDate = ref(todayInShanghai())
const historyData = ref<OnlineHistoryResponse | null>(null)
const historyLoading = ref(false)
const historyError = ref('')
const showDau = ref(true)
const showPeak = ref(true)
const chartWrapRef = ref<HTMLDivElement>()
const chartContainerWidth = ref(920)
const hoveredIndex = ref<number | null>(null)

// Daily active users list state
const dailyData = ref<DailyUsersResponse | null>(null)
const dailyLoading = ref(false)
const dailyError = ref('')
const dailySearch = ref('')
const appliedDailySearch = ref('')
const dailyDepartment = ref('')
const dailyPlatform = ref('')
const dailyPage = ref(1)
const dailyPageSize = ref(20)

// History detail drawer state
const selectedArchiveUser = ref<DailyActiveUserItem | null>(null)
const historyDialog = ref<HTMLDialogElement>()

// Export state
const exporting = ref(false)
const exportNotice = ref('')
const exportError = ref('')

let activeRequest: AbortController | undefined
let historyRequest: AbortController | undefined
let dailyRequest: AbortController | undefined
let tickTimer: ReturnType<typeof setInterval> | undefined
let arrivalResetTimer: ReturnType<typeof setTimeout> | undefined
let copyResetTimer: ReturnType<typeof setTimeout> | undefined
let exportNoticeTimer: ReturnType<typeof setTimeout> | undefined
let chartObserver: ResizeObserver | undefined
let knownUserIds = new Set<string>()
let initialized = false
let lastSeenBusinessDate = todayInShanghai()
let drawerPressedOutside = false
let historyDrawerPressedOutside = false

const effectiveNow = computed(() => nowTick.value + clockOffsetMs.value)
const seats = computed(() => dashboard.value?.items ?? [])
const summary = computed(() => dashboard.value?.summary ?? {
  onlineUsers: 0,
  onlineDevices: 0,
  todayActiveUsers: 0,
  todayPeakOnlineUsers: 0,
  todayPeakOnlineAt: null,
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

const todayPeakUsers = computed(() => summary.value.todayPeakOnlineUsers ?? summary.value.onlineUsers)
const todayPeakTimeText = computed(() =>
  summary.value.todayPeakOnlineAt && todayPeakUsers.value > 0
    ? formatShanghaiTime(summary.value.todayPeakOnlineAt)
    : ''
)

const retentionDays = computed(() => historyData.value?.retentionDays ?? 365)

const historyDays = computed<DailyStatItem[]>(() => historyData.value?.days ?? [])
const historySummary = computed(() => historyData.value?.summary ?? null)
const hasHistoryData = computed(() =>
  historyDays.value.some(day => day.dauUsers > 0 || day.peakOnlineUsers > 0)
)
const changePctText = computed(() => formatChangePct(historySummary.value?.dauChangePct))
const changePctBadgeClass = computed(() => {
  const pct = historySummary.value?.dauChangePct
  if (pct == null) return ''
  if (pct > 0) return 'adm-badge-success'
  if (pct < 0) return 'adm-badge-danger'
  return ''
})

const chartGeometry = computed(() =>
  buildTrendChartGeometry(historyDays.value, chartContainerWidth.value, 248)
)

const selectedChartPoint = computed(() =>
  chartGeometry.value.points.find(p => p.date === selectedDate.value) ?? null
)

const hoveredChartPoint = computed(() => {
  if (hoveredIndex.value == null) return null
  return chartGeometry.value.points[hoveredIndex.value] ?? null
})

const tooltipStyle = computed(() => {
  const pt = hoveredChartPoint.value
  if (!pt) return {}
  const maxLeft = Math.max(12, chartGeometry.value.width - 215)
  const preferredLeft = pt.x + 14 > maxLeft ? Math.max(12, pt.x - 210) : pt.x + 14
  return {
    left: `${preferredLeft}px`,
    top: '12px',
  }
})

const activeDailyData = computed<DailyUsersResponse | null>(() =>
  dailyData.value && dailyData.value.date === selectedDate.value ? dailyData.value : null
)
const dailyRows = computed(() => activeDailyData.value?.items ?? [])
const dailySummary = computed(() => activeDailyData.value?.summary ?? null)
const dailyDepartments = computed(() => activeDailyData.value?.departments ?? [])
const dailyRecent7dDates = computed(() => activeDailyData.value?.recent7dDates ?? [])
const dailyTotal = computed(() => activeDailyData.value?.total ?? 0)
const dailyTotalPages = computed(() => activeDailyData.value?.totalPages ?? 0)
const uniqueUsersUnavailable = computed(() =>
  historySummary.value != null
  && (historySummary.value.totalUniqueUsersComplete === false || historySummary.value.totalUniqueUsers == null)
)
const hasDailyFilters = computed(() =>
  Boolean(appliedDailySearch.value || dailyDepartment.value || dailyPlatform.value)
)
const canGoNextDay = computed(() => selectedDate.value < todayDate.value)
const rangeSpanDays = computed(() => dateSpanDays(startDate.value, endDate.value))

const platformOptions = [
  { value: 'macos', label: 'macOS' },
  { value: 'windows', label: 'Windows' },
  { value: 'linux', label: 'Linux' },
  { value: 'unknown', label: '未知 / 未上报' },
]

function handleAuthStatus(response: Response): boolean {
  if (response.status === 401) {
    logout()
    void router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
    return true
  }
  if (response.status === 403) {
    void router.replace({ name: 'home' })
    return true
  }
  return false
}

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
    if (handleAuthStatus(response)) return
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

async function fetchHistory() {
  historyRequest?.abort()
  const controller = historyRequest = new AbortController()
  historyLoading.value = true
  historyError.value = ''
  try {
    const query = new URLSearchParams({
      startDate: startDate.value,
      endDate: endDate.value,
    })
    const response = await fetch(apiUrl(`/tpcoworkapi/admin/online-users/history?${query.toString()}`), {
      signal: controller.signal,
      headers: { Authorization: `Bearer ${token.value ?? ''}` },
    })
    if (handleAuthStatus(response)) return
    const body = await response.json().catch(() => null) as { code?: number; message?: string; data?: OnlineHistoryResponse } | null
    if (!response.ok || !body || body.code !== 200 || !body.data) {
      throw new Error(body?.message || 'failed to load history')
    }
    if (controller.signal.aborted) return
    historyData.value = body.data
    if (body.data.days.length > 0 && !body.data.days.some(d => d.date === selectedDate.value)) {
      selectedDate.value = body.data.days[body.data.days.length - 1].date
      dailyPage.value = 1
      closeArchiveUser()
      void fetchDailyUsers()
    }
    void nextTick(measureChartWidth)
  } catch (err) {
    if (!controller.signal.aborted) {
      const msg = err instanceof Error && err.message !== 'failed to load history' ? t(err.message) : t('无法加载历史趋势数据，请重试')
      historyError.value = msg
    }
  } finally {
    if (!controller.signal.aborted) historyLoading.value = false
  }
}

async function fetchDailyUsers() {
  dailyRequest?.abort()
  const controller = dailyRequest = new AbortController()
  dailyLoading.value = true
  dailyError.value = ''
  try {
    const query = new URLSearchParams({
      date: selectedDate.value,
      page: String(dailyPage.value),
      pageSize: String(dailyPageSize.value),
    })
    if (appliedDailySearch.value) query.set('search', appliedDailySearch.value)
    if (dailyDepartment.value) query.set('department', dailyDepartment.value)
    if (dailyPlatform.value) query.set('platform', dailyPlatform.value)
    const response = await fetch(apiUrl(`/tpcoworkapi/admin/online-users/daily-users?${query.toString()}`), {
      signal: controller.signal,
      headers: { Authorization: `Bearer ${token.value ?? ''}` },
    })
    if (handleAuthStatus(response)) return
    const body = await response.json().catch(() => null) as { code?: number; message?: string; data?: DailyUsersResponse } | null
    if (!response.ok || !body || body.code !== 200 || !body.data) {
      throw new Error(body?.message || 'failed to load daily users')
    }
    if (controller.signal.aborted) return
    dailyData.value = body.data
  } catch (err) {
    if (!controller.signal.aborted) {
      const msg = err instanceof Error && err.message !== 'failed to load daily users' ? t(err.message) : t('无法加载当日活跃名单，请重试')
      dailyError.value = msg
    }
  } finally {
    if (!controller.signal.aborted) dailyLoading.value = false
  }
}

async function exportReport(type: ExportType) {
  if (exporting.value) return
  exportError.value = ''
  exportNotice.value = ''
  if (type === 'range-users' && rangeSpanDays.value > 90) {
    exportError.value = t('区间活跃明细导出最多支持 90 天，请缩短日期范围')
    return
  }
  exporting.value = true
  try {
    const query = new URLSearchParams({ type })
    if (type === 'summary' || type === 'range-users') {
      query.set('startDate', startDate.value)
      query.set('endDate', endDate.value)
    }
    if (type === 'daily-users') {
      query.set('date', selectedDate.value)
    }
    if (type === 'daily-users' || type === 'range-users') {
      if (appliedDailySearch.value) query.set('search', appliedDailySearch.value)
      if (dailyDepartment.value) query.set('department', dailyDepartment.value)
      if (dailyPlatform.value) query.set('platform', dailyPlatform.value)
    }

    const response = await fetch(apiUrl(`/tpcoworkapi/admin/online-users/export?${query.toString()}`), {
      headers: { Authorization: `Bearer ${token.value ?? ''}` },
    })
    if (handleAuthStatus(response)) return
    if (!response.ok) {
      const body = await response.json().catch(() => null) as { message?: string } | null
      throw new Error(body?.message || 'export failed')
    }
    const blob = await response.blob()
    const fallbackName = type === 'summary'
      ? `online-users-summary-${startDate.value}_${endDate.value}.csv`
      : type === 'daily-users'
        ? `online-users-${selectedDate.value}.csv`
        : `online-users-detail-${startDate.value}_${endDate.value}.csv`
    const filename = extractFilenameFromDisposition(response.headers.get('Content-Disposition'), fallbackName)
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = filename
    document.body.appendChild(link)
    link.click()
    link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
    exportNotice.value = t('已开始下载 {filename}', { filename })
    if (exportNoticeTimer) clearTimeout(exportNoticeTimer)
    exportNoticeTimer = setTimeout(() => { exportNotice.value = '' }, 4000)
  } catch (err) {
    const msg = err instanceof Error && err.message !== 'export failed' ? t(err.message) : t('导出失败，请稍后重试')
    exportError.value = msg
  } finally {
    exporting.value = false
  }
}

function syncBusinessDateRollover() {
  const today = todayDate.value
  if (today === lastSeenBusinessDate) return
  const prevToday = lastSeenBusinessDate
  lastSeenBusinessDate = today
  if (rangePreset.value !== 'custom') {
    endDate.value = today
    startDate.value = shiftDateString(today, -(rangePreset.value - 1))
    if (selectedDate.value === prevToday) {
      selectedDate.value = today
    }
  }
}

function switchMainTab(tab: MainTab) {
  if (mainTab.value === tab) return
  mainTab.value = tab
  exportError.value = ''
  if (tab === 'history') {
    syncBusinessDateRollover()
    void fetchHistory()
    void fetchDailyUsers()
    void nextTick(() => {
      observeChartContainer()
      measureChartWidth()
    })
  }
}

function jumpToTodayArchive() {
  const today = todayDate.value
  lastSeenBusinessDate = today
  selectedDate.value = today
  dailyPage.value = 1
  closeArchiveUser()
  if (endDate.value < today) {
    endDate.value = today
    if (rangePreset.value !== 'custom') {
      startDate.value = shiftDateString(today, -(rangePreset.value - 1))
    }
  }
  if (startDate.value > endDate.value || dateSpanDays(startDate.value, endDate.value) > 366) {
    rangePreset.value = 30
    endDate.value = today
    startDate.value = shiftDateString(today, -29)
  }
  mainTab.value = 'history'
  void fetchHistory()
  void fetchDailyUsers()
  void nextTick(() => {
    observeChartContainer()
    measureChartWidth()
  })
}

function selectPreset(days: 7 | 30 | 90) {
  const today = todayDate.value
  lastSeenBusinessDate = today
  rangePreset.value = days
  endDate.value = today
  startDate.value = shiftDateString(today, -(days - 1))
  selectedDate.value = endDate.value
  dailyPage.value = 1
  closeArchiveUser()
  exportError.value = ''
  void fetchHistory()
  void fetchDailyUsers()
}

function onCustomDateChange() {
  if (!startDate.value || !endDate.value) return
  if (startDate.value > endDate.value) {
    historyError.value = t('开始日期不能晚于结束日期')
    return
  }
  if (dateSpanDays(startDate.value, endDate.value) > 366) {
    historyError.value = t('日期跨度不能超过 366 天')
    return
  }
  rangePreset.value = 'custom'
  exportError.value = ''
  void fetchHistory()
}

function selectHistoryDate(dateStr: string) {
  if (selectedDate.value === dateStr) return
  selectedDate.value = dateStr
  dailyPage.value = 1
  closeArchiveUser()
  void fetchDailyUsers()
}

function stepSelectedDate(delta: number) {
  const next = shiftDateString(selectedDate.value, delta)
  if (next > todayDate.value) return
  selectedDate.value = next
  dailyPage.value = 1
  closeArchiveUser()
  if (next < startDate.value) {
    rangePreset.value = 'custom'
    startDate.value = next
    if (dateSpanDays(startDate.value, endDate.value) > 366) {
      endDate.value = shiftDateString(startDate.value, 365)
    }
    void fetchHistory()
  } else if (next > endDate.value) {
    rangePreset.value = 'custom'
    endDate.value = next
    if (dateSpanDays(startDate.value, endDate.value) > 366) {
      startDate.value = shiftDateString(endDate.value, -365)
    }
    void fetchHistory()
  }
  void fetchDailyUsers()
}

function toggleDauSeries() {
  showDau.value = !showDau.value
  if (!showDau.value && !showPeak.value) showPeak.value = true
}

function togglePeakSeries() {
  showPeak.value = !showPeak.value
  if (!showDau.value && !showPeak.value) showDau.value = true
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

function applyDailyFilters() {
  appliedDailySearch.value = dailySearch.value.trim()
  dailyPage.value = 1
  void fetchDailyUsers()
}

function resetDailyFilters() {
  dailySearch.value = ''
  appliedDailySearch.value = ''
  dailyDepartment.value = ''
  dailyPlatform.value = ''
  dailyPage.value = 1
  void fetchDailyUsers()
}

function changeDailyPage(nextPage: number) {
  dailyPage.value = nextPage
  void fetchDailyUsers()
}

function changeDailyPageSize(nextSize: number) {
  dailyPageSize.value = nextSize
  dailyPage.value = 1
  void fetchDailyUsers()
}

function togglePlatformFilter(key: string) {
  platform.value = platform.value === key ? '' : key
  void fetchDashboard(false)
}

function toggleVersionFilter(ver: string) {
  version.value = version.value === ver ? '' : ver
  void fetchDashboard(false)
}

function isPointerOutsideDialog(event: PointerEvent, el: HTMLDialogElement | undefined): boolean {
  if (!el) return false
  const rect = el.getBoundingClientRect()
  return event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom
}

function onLiveDialogPointerDown(event: PointerEvent) {
  drawerPressedOutside = isPointerOutsideDialog(event, dialog.value)
}

function onLiveDialogPointerUp(event: PointerEvent) {
  if (drawerPressedOutside && isPointerOutsideDialog(event, dialog.value)) closeSeat()
  drawerPressedOutside = false
}

function onHistoryDialogPointerDown(event: PointerEvent) {
  historyDrawerPressedOutside = isPointerOutsideDialog(event, historyDialog.value)
}

function onHistoryDialogPointerUp(event: PointerEvent) {
  if (historyDrawerPressedOutside && isPointerOutsideDialog(event, historyDialog.value)) closeArchiveUser()
  historyDrawerPressedOutside = false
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

function openArchiveUser(user: DailyActiveUserItem) {
  selectedArchiveUser.value = user
  if (historyDialog.value && !historyDialog.value.open) historyDialog.value.showModal()
}

function closeArchiveUser() {
  historyDialog.value?.close()
  selectedArchiveUser.value = null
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

function avatarStyle(seed: string) {
  const palette = seatAvatarPalette(seed)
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

function archiveUserPlatformText(user: DailyActiveUserItem): string {
  return formatClientPlatform(user.platform, user.arch, {
    legacy: user.source === 'client_config',
    legacyLabel: t('旧版客户端未上报'),
    unknownLabel: t('未知'),
  })
}

function archiveUserVersionText(user: DailyActiveUserItem): string {
  return formatClientVersion(user.appVersion, {
    legacy: user.source === 'client_config',
    legacyLabel: t('旧版客户端未上报'),
    unknownLabel: t('未知版本'),
  })
}

function archiveUserPlatformVersion(user: DailyActiveUserItem): string {
  const plat = isKnownPlatform(user.platform)
    ? platformLabel(user.platform, t('未知'))
    : (user.source === 'client_config' ? t('旧版客户端未上报') : t('未知'))
  const ver = normalizeDisplayVersion(user.appVersion)
  if (!ver) return plat
  return `${plat} · v${ver}`
}

function isLegacyMetadataIncomplete(device: OnlineDeviceInfo): boolean {
  return device.source === 'client_config'
    && (!normalizeDisplayVersion(device.appVersion) || !isKnownPlatform(device.platform))
}

function measureChartWidth() {
  const el = chartWrapRef.value
  if (!el) return
  const width = Math.floor(el.clientWidth)
  if (width >= 260) {
    chartContainerWidth.value = width
  }
}

function observeChartContainer() {
  if (typeof ResizeObserver === 'undefined') return
  const el = chartWrapRef.value
  if (!el) return
  chartObserver?.disconnect()
  chartObserver = new ResizeObserver(() => {
    measureChartWidth()
  })
  chartObserver.observe(el)
}

watch(chartWrapRef, el => {
  if (el) {
    observeChartContainer()
    measureChartWidth()
  }
})

onMounted(() => {
  void fetchDashboard(false)
  if (mainTab.value === 'history') {
    void fetchHistory()
    void fetchDailyUsers()
    void nextTick(() => {
      observeChartContainer()
      measureChartWidth()
    })
  }
  tickTimer = setInterval(() => {
    nowTick.value = Date.now()
    if (document.visibilityState === 'hidden' || mainTab.value !== 'live') return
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
  historyRequest?.abort()
  dailyRequest?.abort()
  chartObserver?.disconnect()
  if (tickTimer) clearInterval(tickTimer)
  if (arrivalResetTimer) clearTimeout(arrivalResetTimer)
  if (copyResetTimer) clearTimeout(copyResetTimer)
  if (exportNoticeTimer) clearTimeout(exportNoticeTimer)
})
</script>

<template>
  <section class="adm-page">
    <!-- Unified Page Header -->
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('在线用户') }}</h1>

          <AdminPopover
            align="left"
            keep-open
            trigger-class="adm-icon-btn"
            panel-class="adm-popover-info"
            :aria-label="t('在线与存档口径说明')"
          >
            <template #trigger>
              <Info :size="14" aria-hidden="true" />
            </template>
            <p class="info-popover-title">{{ t('统计口径与归档规则') }}</p>
            <ul class="info-popover-list">
              <li>{{ t('客户端每 60 秒上报心跳，3 分钟内无心跳自动视为离线（老版本按 7 分钟兜底）。') }}</li>
              <li>{{ t('每日活跃名单与每日汇总均按北京时间 00:00 切日，次日 00:01 后自动终态封账。') }}</li>
              <li>
                {{ retentionDays > 0
                  ? t('每日汇总永久保存；每日活跃名单默认保留 {days} 天。', { days: retentionDays })
                  : t('每日汇总与每日活跃名单均永久保存。') }}
              </li>
            </ul>
          </AdminPopover>

          <span v-if="mainTab === 'live'" class="adm-badge" :class="summary.onlineUsers > 0 ? 'adm-badge-success' : ''">
            <span class="adm-dot" :class="{ 'live-pulse': summary.onlineUsers > 0 }" aria-hidden="true" />
            <span>{{ t('{seconds} 秒后自动刷新', { seconds: countdown }) }}</span>
          </span>
        </div>
      </div>

      <div class="adm-page-actions">
        <div class="adm-segmented" role="group" :aria-label="t('页面模式')">
          <button
            type="button"
            :class="{ active: mainTab === 'live' }"
            :aria-pressed="mainTab === 'live'"
            @click="switchMainTab('live')"
          >
            <span>{{ t('实时在线') }}</span>
          </button>
          <button
            type="button"
            :class="{ active: mainTab === 'history' }"
            :aria-pressed="mainTab === 'history'"
            @click="switchMainTab('history')"
          >
            <span>{{ t('历史归档') }}</span>
          </button>
        </div>

        <button v-if="mainTab === 'live'" type="button" class="adm-btn" :disabled="loading" @click="fetchDashboard(false)">
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('刷新') }}</span>
        </button>
      </div>
    </header>

    <!-- ===================== REAL-TIME LIVE TAB ===================== -->
    <template v-if="mainTab === 'live'">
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

        <button type="button" class="adm-kpi-card kpi-card-action" @click="jumpToTodayArchive">
          <div class="adm-kpi-head">
            <span>{{ t('今日活跃') }}</span>
            <span class="adm-kpi-icon warn"><Clock :size="15" /></span>
          </div>
          <div class="kpi-value-row">
            <span class="adm-kpi-value">{{ summary.todayActiveUsers }}</span>
            <span v-if="todayPeakUsers > 0" class="adm-badge adm-badge-teal">
              {{ t('峰值 {count}', { count: todayPeakUsers }) }}
            </span>
          </div>
          <div class="kpi-foot-row">
            <span>
              {{ todayPeakTimeText
                ? t('今日最高 {time}', { time: todayPeakTimeText })
                : t('今日登录活跃人数 (DAU)') }}
            </span>
            <span class="kpi-foot-link">{{ t('查看名单') }} →</span>
          </div>
        </button>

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

          <div class="toolbar-right">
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
          </div>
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
                  <div class="seat-avatar" :style="avatarStyle(seat.userId || seat.username)">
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
        <div v-else class="adm-table-wrap" tabindex="0" role="region" :aria-label="t('实时在线用户列表')">
          <table class="adm-table">
            <thead>
              <tr>
                <th scope="col">{{ t('用户') }}</th>
                <th scope="col">{{ t('设备数') }}</th>
                <th scope="col">{{ t('平台与版本') }}</th>
                <th scope="col">{{ t('接入方式') }}</th>
                <th scope="col">{{ t('客户端 IP') }}</th>
                <th scope="col">{{ t('在线时长') }}</th>
                <th scope="col">{{ t('最近心跳') }}</th>
                <th scope="col" class="adm-action-cell">{{ t('操作') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="seat in seats" :key="seat.userId">
                <td>
                  <div class="table-user">
                    <span class="table-avatar" :style="avatarStyle(seat.userId || seat.username)">{{ seatInitials(seat.username) }}</span>
                    <strong>{{ seat.username }}</strong>
                    <span v-if="seat.role === 'admin'" class="adm-badge adm-badge-info">{{ t('管理员') }}</span>
                  </div>
                </td>
                <td class="adm-tabular">{{ seat.deviceCount }}</td>
                <td>{{ seatMetaText(seat) }}</td>
                <td>
                  <span class="adm-badge" :class="seat.legacyOnly ? '' : 'adm-badge-success'">
                    {{ seat.legacyOnly ? t('配置刷新兼容') : t('实时心跳') }}
                  </span>
                </td>
                <td class="adm-mono">{{ primaryIp(seat) }}</td>
                <td class="adm-tabular">{{ formatFocusDuration(seat.onlineSince, effectiveNow, locale) }}</td>
                <td class="adm-tabular">{{ formatHeartbeatAgo(seat.lastSeenAt, effectiveNow, locale) }}</td>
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
    </template>

    <!-- ===================== HISTORY ARCHIVE TAB ===================== -->
    <template v-else>
      <!-- Range Control Bar -->
      <div class="adm-card archive-range-bar">
        <div class="archive-range-left">
          <div class="adm-segmented" role="group" :aria-label="t('快捷时间区间')">
            <button
              v-for="preset in ([7, 30, 90] as const)"
              :key="preset"
              type="button"
              :class="{ active: rangePreset === preset }"
              @click="selectPreset(preset)"
            >
              <span>{{ t('近 {days} 天', { days: preset }) }}</span>
            </button>
          </div>

          <div class="archive-date-pair">
            <input
              v-model="startDate"
              type="date"
              class="adm-input"
              :max="endDate || todayDate"
              :aria-label="t('开始日期')"
              @change="onCustomDateChange"
            />
            <span class="archive-date-sep">{{ t('至') }}</span>
            <input
              v-model="endDate"
              type="date"
              class="adm-input"
              :min="startDate"
              :max="todayDate"
              :aria-label="t('结束日期')"
              @change="onCustomDateChange"
            />
          </div>
        </div>

        <AdminPopover
          align="right"
          trigger-class="adm-btn adm-btn-primary"
          panel-class="adm-popover-menu"
          :disabled="exporting"
        >
          <template #trigger>
            <Download :size="14" :class="{ 'adm-spin': exporting }" aria-hidden="true" />
            <span>{{ t(exporting ? '导出中…' : '导出报表') }}</span>
            <ChevronDown :size="14" aria-hidden="true" />
          </template>
          <button type="button" :disabled="exporting" @click="exportReport('summary')">
            <strong>{{ t('导出每日汇总趋势 (.csv)') }}</strong>
            <span>{{ t('{start} 至 {end} · 每日 DAU 与峰值', { start: startDate, end: endDate }) }}</span>
          </button>
          <button type="button" :disabled="exporting" @click="exportReport('daily-users')">
            <strong>{{ t('导出选中日活跃名单 (.csv)') }}</strong>
            <span>{{ t('{date} · 含姓名、部门与版本', { date: selectedDate }) }}</span>
          </button>
          <button type="button" :disabled="exporting" @click="exportReport('range-users')">
            <strong>{{ t('导出所选区间活跃明细 (.csv)') }}</strong>
            <span>{{ t('{start} 至 {end} · 最多 90 天', { start: startDate, end: endDate }) }}</span>
          </button>
        </AdminPopover>
      </div>

      <div v-if="exportError" class="adm-alert error" role="alert">
        <span>{{ exportError }}</span>
        <button type="button" class="adm-btn adm-btn-sm" @click="exportError = ''">{{ t('关闭') }}</button>
      </div>
      <div v-else-if="exportNotice" class="adm-alert success" role="status">
        <span>{{ exportNotice }}</span>
      </div>

      <!-- 4 Equal KPI Cards -->
      <div class="adm-kpi-grid archive-kpi-grid">
        <article class="adm-kpi-card">
          <div class="adm-kpi-head">
            <span>{{ t('日均活跃人数') }}</span>
            <span class="adm-kpi-icon primary"><Users :size="15" /></span>
          </div>
          <div class="kpi-value-row">
            <span class="adm-kpi-value">{{ historySummary && hasHistoryData ? historySummary.avgDau : '—' }}</span>
            <span v-if="hasHistoryData && changePctText" class="adm-badge" :class="changePctBadgeClass">
              {{ changePctText }}
            </span>
          </div>
          <div class="kpi-foot-row">
            <span>{{ t('{days} 天均值', { days: historyData?.dayCount ?? rangeSpanDays }) }}</span>
            <span>{{ t('人/天') }}</span>
          </div>
        </article>

        <article class="adm-kpi-card">
          <div class="adm-kpi-head">
            <span>{{ t('单日最高活跃') }}</span>
            <span class="adm-kpi-icon warn"><TrendingUp :size="15" /></span>
          </div>
          <div class="kpi-value-row">
            <span class="adm-kpi-value">{{ historySummary && historySummary.maxDau > 0 ? historySummary.maxDau : '—' }}</span>
          </div>
          <div class="kpi-foot-row">
            <span>{{ historySummary?.maxDauDate || t('暂无记录') }}</span>
            <span>DAU</span>
          </div>
        </article>

        <article class="adm-kpi-card">
          <div class="adm-kpi-head">
            <span>{{ t('最高同时在线峰值') }}</span>
            <span class="adm-kpi-icon teal"><Activity :size="15" /></span>
          </div>
          <div class="kpi-value-row">
            <span class="adm-kpi-value">{{ historySummary && historySummary.peakOnlineUsers > 0 ? historySummary.peakOnlineUsers : '—' }}</span>
          </div>
          <div class="kpi-foot-row">
            <span>
              {{ historySummary?.peakOnlineDate
                ? `${shortMonthDay(historySummary.peakOnlineDate)}${historySummary.peakOnlineAt ? ' ' + formatShanghaiTime(historySummary.peakOnlineAt) : ''}`
                : t('暂无记录') }}
            </span>
            <span v-if="historySummary && historySummary.peakOnlineDevices > 0">
              {{ t('{count} 终端', { count: historySummary.peakOnlineDevices }) }}
            </span>
          </div>
        </article>

        <article class="adm-kpi-card">
          <div class="adm-kpi-head">
            <span>{{ t('区间累计活跃') }}</span>
            <span class="adm-kpi-icon success"><UserCheck :size="15" /></span>
          </div>
          <div class="kpi-value-row">
            <span class="adm-kpi-value">
              {{ !uniqueUsersUnavailable && historySummary && (historySummary.totalUniqueUsers ?? 0) > 0
                ? historySummary.totalUniqueUsers
                : '—' }}
            </span>
          </div>
          <div class="kpi-foot-row">
            <span>{{ uniqueUsersUnavailable ? t('超出明细保留期') : t('区间去重账号') }}</span>
            <span v-if="!uniqueUsersUnavailable">{{ t('人') }}</span>
          </div>
        </article>
      </div>

      <!-- Dual-Curve Trend Chart Card -->
      <section class="adm-card">
        <div class="adm-card-head">
          <div class="card-title-row">
            <h2 class="adm-card-title">{{ t('活跃与同时在线趋势') }}</h2>
            <AdminPopover
              align="left"
              keep-open
              trigger-class="adm-icon-btn"
              panel-class="adm-popover-info"
              :aria-label="t('图表口径说明')"
            >
              <template #trigger>
                <Info :size="14" aria-hidden="true" />
              </template>
              <p class="info-popover-title">{{ t('趋势统计口径') }}</p>
              <ul class="info-popover-list">
                <li>{{ t('每日活跃人数 (DAU)：当日 00:00–24:00（北京时间）产生过心跳或配置拉取的去重账号数。') }}</li>
                <li>{{ t('最高同时在线峰值：后台每 60 秒采样当前在线去重账号数，记录全天最高值与出现时刻。') }}</li>
                <li>{{ t('点击图表中任意日期，下方活跃名单自动联动切换至该日。') }}</li>
              </ul>
            </AdminPopover>
          </div>

          <div class="chart-legend">
            <button
              type="button"
              class="legend-toggle"
              :class="{ off: !showDau }"
              :aria-pressed="showDau"
              @click="toggleDauSeries"
            >
              <span class="legend-swatch swatch-dau" aria-hidden="true" />
              <span>{{ t('每日活跃人数') }}</span>
            </button>
            <button
              type="button"
              class="legend-toggle"
              :class="{ off: !showPeak }"
              :aria-pressed="showPeak"
              @click="togglePeakSeries"
            >
              <span class="legend-swatch swatch-peak" aria-hidden="true" />
              <span>{{ t('最高同时在线') }}</span>
            </button>
          </div>
        </div>

        <div ref="chartWrapRef" class="trend-chart-body">
          <div v-if="historyError" class="adm-alert error" role="alert">
            <span>{{ historyError }}</span>
            <button type="button" class="adm-btn adm-btn-sm" @click="fetchHistory">{{ t('重试') }}</button>
          </div>

          <div v-else-if="historyLoading && !historyData" class="adm-empty" role="status">
            <span>{{ t('正在加载趋势数据…') }}</span>
          </div>

          <div v-else-if="!historyDays.length || !hasHistoryData" class="adm-empty chart-empty">
            <p>{{ t('所选日期范围内暂无归档趋势数据') }}</p>
          </div>

          <div v-else class="trend-chart-stage" @mouseleave="hoveredIndex = null">
            <svg
              class="trend-svg"
              :viewBox="`0 0 ${chartGeometry.width} ${chartGeometry.height}`"
              :width="chartGeometry.width"
              :height="chartGeometry.height"
              role="img"
              :aria-label="t('活跃与同时在线趋势图')"
            >
              <defs>
                <linearGradient id="shOnlineDauGrad" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stop-color="#2563eb" stop-opacity="0.20" />
                  <stop offset="100%" stop-color="#2563eb" stop-opacity="0.01" />
                </linearGradient>
              </defs>

              <!-- Weekend subtle bands -->
              <rect
                v-for="(band, idx) in chartGeometry.weekendBands"
                :key="'wk-' + idx"
                :x="band.x"
                :y="chartGeometry.padTop"
                :width="band.width"
                :height="chartGeometry.innerHeight"
                fill="#f1f5f9"
                opacity="0.82"
              />

              <!-- Horizontal grid & Y axis labels -->
              <g v-for="(tick, idx) in chartGeometry.yTicks" :key="'yt-' + idx">
                <line
                  :x1="chartGeometry.padLeft"
                  :y1="tick.y"
                  :x2="chartGeometry.width - chartGeometry.padRight"
                  :y2="tick.y"
                  stroke="#e2e8f0"
                  :stroke-dasharray="idx === 0 ? undefined : '3 3'"
                />
                <text
                  :x="chartGeometry.padLeft - 8"
                  :y="tick.y + 4"
                  text-anchor="end"
                  font-size="11"
                  fill="#64748b"
                  class="svg-tabular"
                >
                  {{ tick.value }}
                </text>
              </g>

              <!-- DAU area & curve -->
              <path v-if="showDau && chartGeometry.dauAreaPath" :d="chartGeometry.dauAreaPath" fill="url(#shOnlineDauGrad)" />
              <polyline
                v-if="showDau && chartGeometry.points.length > 1"
                fill="none"
                stroke="#2563eb"
                stroke-width="2.2"
                stroke-linejoin="round"
                stroke-linecap="round"
                :points="chartGeometry.dauPolyline"
              />
              <circle
                v-if="showDau && chartGeometry.points.length === 1"
                :cx="chartGeometry.points[0].x"
                :cy="chartGeometry.points[0].yDau"
                r="4.5"
                fill="#2563eb"
              />

              <!-- Peak concurrency curve -->
              <polyline
                v-if="showPeak && chartGeometry.points.length > 1"
                fill="none"
                stroke="#0d9488"
                stroke-width="2"
                stroke-linejoin="round"
                stroke-linecap="round"
                :points="chartGeometry.peakPolyline"
              />
              <circle
                v-if="showPeak && chartGeometry.points.length === 1"
                :cx="chartGeometry.points[0].x"
                :cy="chartGeometry.points[0].yPeak"
                r="4"
                fill="#0d9488"
              />

              <!-- Hover guide -->
              <line
                v-if="hoveredChartPoint"
                :x1="hoveredChartPoint.x"
                :y1="chartGeometry.padTop"
                :x2="hoveredChartPoint.x"
                :y2="chartGeometry.padTop + chartGeometry.innerHeight"
                stroke="#94a3b8"
                stroke-width="1"
              />

              <!-- Selected day marker -->
              <g v-if="selectedChartPoint">
                <line
                  :x1="selectedChartPoint.x"
                  :y1="chartGeometry.padTop"
                  :x2="selectedChartPoint.x"
                  :y2="chartGeometry.padTop + chartGeometry.innerHeight"
                  stroke="#2563eb"
                  stroke-width="1.5"
                  stroke-dasharray="4 3"
                />
                <circle
                  v-if="showDau"
                  :cx="selectedChartPoint.x"
                  :cy="selectedChartPoint.yDau"
                  r="5"
                  fill="#2563eb"
                  stroke="#ffffff"
                  stroke-width="2"
                />
                <circle
                  v-if="showPeak"
                  :cx="selectedChartPoint.x"
                  :cy="selectedChartPoint.yPeak"
                  r="4.5"
                  fill="#0d9488"
                  stroke="#ffffff"
                  stroke-width="2"
                />
              </g>

              <!-- X axis date labels -->
              <text
                v-for="idx in chartGeometry.xLabelIndices"
                :key="'xl-' + idx"
                :x="chartGeometry.points[idx].x"
                :y="chartGeometry.height - 8"
                text-anchor="middle"
                font-size="11"
                :fill="chartGeometry.points[idx].date === selectedDate ? '#2563eb' : '#64748b'"
                :font-weight="chartGeometry.points[idx].date === selectedDate ? '600' : '400'"
                class="svg-tabular"
              >
                {{ chartGeometry.points[idx].shortDate }}
              </text>

              <!-- Interactive hit targets -->
              <rect
                v-for="zone in chartGeometry.hitZones"
                :key="'hz-' + zone.index"
                :x="zone.x"
                :y="chartGeometry.padTop"
                :width="zone.width"
                :height="chartGeometry.innerHeight"
                fill="transparent"
                class="chart-hit-rect"
                @mouseenter="hoveredIndex = zone.index"
                @click="selectHistoryDate(chartGeometry.points[zone.index].date)"
              />
            </svg>

            <!-- Hover Tooltip -->
            <div v-if="hoveredChartPoint" class="chart-tooltip" :style="tooltipStyle">
              <div class="chart-tooltip-date">
                {{ t('{date}（{weekday}）', { date: hoveredChartPoint.date, weekday: formatWeekday(hoveredChartPoint.date, locale) }) }}
              </div>
              <div class="chart-tooltip-row">
                <span>{{ t('日活人数 (DAU)') }}</span>
                <strong>{{ t('{count} 人', { count: hoveredChartPoint.day.dauUsers }) }}</strong>
              </div>
              <div class="chart-tooltip-row">
                <span>{{ t('最高同时在线') }}</span>
                <strong>
                  {{ hoveredChartPoint.day.peakOnlineAt && hoveredChartPoint.day.peakOnlineUsers > 0
                    ? t('{count} 人（{time}）', {
                        count: hoveredChartPoint.day.peakOnlineUsers,
                        time: formatShanghaiTime(hoveredChartPoint.day.peakOnlineAt),
                      })
                    : t('{count} 人', { count: hoveredChartPoint.day.peakOnlineUsers }) }}
                </strong>
              </div>
              <div class="chart-tooltip-row">
                <span>{{ t('活跃终端总数') }}</span>
                <strong>{{ t('{count} 台', { count: hoveredChartPoint.day.activeDevices }) }}</strong>
              </div>
              <div class="chart-tooltip-hint">{{ t('点击查看当日活跃名单') }}</div>
            </div>
          </div>
        </div>
      </section>

      <!-- Daily Active Users List Card -->
      <section class="adm-card">
        <div class="adm-card-head">
          <div class="card-title-row">
            <h2 class="adm-card-title">{{ t('{date} 活跃名单', { date: selectedDate }) }}</h2>

            <div class="day-nav-group">
              <button
                type="button"
                class="adm-btn adm-btn-sm day-step-btn"
                :aria-label="t('前一天')"
                @click="stepSelectedDate(-1)"
              >
                <ChevronLeft :size="14" />
              </button>
              <button
                type="button"
                class="adm-btn adm-btn-sm day-step-btn"
                :disabled="!canGoNextDay"
                :aria-label="t('后一天')"
                @click="stepSelectedDate(1)"
              >
                <ChevronRight :size="14" />
              </button>
            </div>

            <span v-if="dailySummary" class="adm-badge adm-badge-info">
              {{ t('日活 {count} 人', { count: dailySummary.dauUsers }) }}
            </span>
            <span v-if="dailySummary && dailySummary.peakOnlineUsers > 0" class="adm-badge adm-badge-teal">
              {{ dailySummary.peakOnlineAt
                ? t('峰值 {count} 人 · {time}', {
                    count: dailySummary.peakOnlineUsers,
                    time: formatShanghaiTime(dailySummary.peakOnlineAt),
                  })
                : t('峰值 {count} 人', { count: dailySummary.peakOnlineUsers }) }}
            </span>
          </div>

          <button
            type="button"
            class="adm-btn adm-btn-sm"
            :disabled="exporting || dailyTotal === 0"
            @click="exportReport('daily-users')"
          >
            <Download :size="14" />
            <span>{{ t('导出当日名单') }}</span>
          </button>
        </div>

        <form class="adm-toolbar" @submit.prevent="applyDailyFilters">
          <label class="adm-search">
            <Search :size="15" />
            <input
              v-model="dailySearch"
              type="search"
              maxlength="200"
              :placeholder="t('搜索姓名、账号或部门')"
              :aria-label="t('搜索姓名、账号或部门')"
            />
          </label>

          <select v-model="dailyDepartment" class="adm-select" :aria-label="t('按部门筛选')" @change="applyDailyFilters">
            <option value="">{{ t('全部部门') }}</option>
            <option v-for="dept in dailyDepartments" :key="dept" :value="dept">{{ dept }}</option>
          </select>

          <select v-model="dailyPlatform" class="adm-select" :aria-label="t('按平台筛选')" @change="applyDailyFilters">
            <option value="">{{ t('全部平台') }}</option>
            <option v-for="item in platformOptions" :key="item.value" :value="item.value">
              {{ item.value === 'unknown' ? t('未知 / 未上报') : item.label }}
            </option>
          </select>

          <AdminFilterActions :active="!!(hasDailyFilters || dailySearch)" @reset="resetDailyFilters" />

          <span class="toolbar-count">{{ t('共 {total} 人', { total: dailyTotal }) }}</span>
        </form>

        <div v-if="dailyError" class="adm-card-body">
          <div class="adm-alert error" role="alert">
            <span>{{ dailyError }}</span>
            <button type="button" class="adm-btn adm-btn-sm" @click="fetchDailyUsers">{{ t('重试') }}</button>
          </div>
        </div>

        <div v-else-if="dailyLoading && !activeDailyData" class="adm-empty" role="status">
          <span>{{ t('正在加载活跃名单…') }}</span>
        </div>

        <div v-else class="adm-table-wrap" tabindex="0" role="region" :aria-label="t('{date} 活跃名单', { date: selectedDate })">
          <table class="adm-table">
            <thead>
              <tr>
                <th scope="col">{{ t('用户') }}</th>
                <th scope="col">{{ t('部门') }}</th>
                <th scope="col">{{ t('平台与版本') }}</th>
                <th scope="col">{{ t('活跃终端') }}</th>
                <th scope="col">{{ t('首次活跃') }}</th>
                <th scope="col">{{ t('最后活跃') }}</th>
                <th scope="col">{{ t('接入方式') }}</th>
                <th scope="col" class="adm-action-cell">{{ t('操作') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="user in dailyRows" :key="user.userId">
                <td>
                  <div class="table-user">
                    <span class="table-avatar" :style="avatarStyle(user.userId || user.username)">
                      {{ seatInitials(user.displayName || user.username) }}
                    </span>
                    <div class="archive-user-copy">
                      <div class="archive-user-name">
                        <strong>{{ user.displayName || user.username }}</strong>
                        <span v-if="user.role === 'admin'" class="adm-badge adm-badge-info">{{ t('管理员') }}</span>
                      </div>
                      <span class="archive-user-acct adm-mono">{{ user.username }}</span>
                    </div>
                  </div>
                </td>
                <td>{{ user.department || '—' }}</td>
                <td class="adm-mono">{{ archiveUserPlatformVersion(user) }}</td>
                <td class="adm-tabular">{{ t('{count} 台', { count: user.deviceCount }) }}</td>
                <td class="adm-mono adm-tabular">{{ formatShanghaiTime(user.firstSeenAt) }}</td>
                <td class="adm-mono adm-tabular">{{ formatShanghaiTime(user.lastSeenAt) }}</td>
                <td>
                  <span class="adm-badge" :class="user.source === 'heartbeat' ? 'adm-badge-success' : 'adm-badge-warn'">
                    {{ user.source === 'heartbeat' ? t('实时心跳') : t('配置兼容') }}
                  </span>
                </td>
                <td class="adm-action-cell">
                  <button type="button" class="adm-link-btn" @click="openArchiveUser(user)">{{ t('详情') }}</button>
                </td>
              </tr>
              <tr v-if="!dailyRows.length">
                <td colspan="8">
                  <div class="adm-empty">
                    <p>{{ hasDailyFilters ? t('没有符合筛选条件的活跃用户') : t('该日期暂无活跃用户归档记录') }}</p>
                    <button v-if="hasDailyFilters" type="button" class="adm-btn adm-btn-sm" @click="resetDailyFilters">
                      <RotateCcw :size="14" />
                      <span>{{ t('清空筛选') }}</span>
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <AdminPager
          v-if="dailyTotal > 0"
          :page="dailyPage"
          :total="dailyTotal"
          :total-pages="dailyTotalPages"
          :page-size="dailyPageSize"
          :busy="dailyLoading"
          users
          @page="changeDailyPage"
          @size="changeDailyPageSize"
        />
      </section>
    </template>

    <!-- Live Online Seat Right Drawer -->
    <dialog
      ref="dialog"
      class="adm-drawer"
      aria-labelledby="seat-drawer-title"
      @cancel.prevent="closeSeat"
      @pointerdown="onLiveDialogPointerDown"
      @pointerup="onLiveDialogPointerUp"
    >
      <div v-if="selectedSeat" class="adm-drawer-inner">
        <div class="adm-drawer-head">
          <div class="drawer-user-head">
            <div class="drawer-avatar" :style="avatarStyle(selectedSeat.userId || selectedSeat.username)">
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

    <!-- Historical Daily User Right Drawer -->
    <dialog
      ref="historyDialog"
      class="adm-drawer"
      aria-labelledby="archive-drawer-title"
      @cancel.prevent="closeArchiveUser"
      @pointerdown="onHistoryDialogPointerDown"
      @pointerup="onHistoryDialogPointerUp"
    >
      <div v-if="selectedArchiveUser" class="adm-drawer-inner">
        <div class="adm-drawer-head">
          <div class="drawer-user-head">
            <div class="drawer-avatar" :style="avatarStyle(selectedArchiveUser.userId || selectedArchiveUser.username)">
              {{ seatInitials(selectedArchiveUser.displayName || selectedArchiveUser.username) }}
            </div>
            <div>
              <div class="drawer-title-row">
                <h2 id="archive-drawer-title">{{ selectedArchiveUser.displayName || selectedArchiveUser.username }}</h2>
                <span class="adm-badge" :class="selectedArchiveUser.role === 'admin' ? 'adm-badge-info' : ''">
                  {{ selectedArchiveUser.role === 'admin' ? t('管理员') : t('普通用户') }}
                </span>
              </div>
              <p class="drawer-status-line">
                <span class="adm-mono">{{ selectedArchiveUser.username }}</span>
                <template v-if="selectedArchiveUser.department">
                  <span>·</span>
                  <span>{{ selectedArchiveUser.department }}</span>
                </template>
              </p>
            </div>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeArchiveUser">
            <X :size="18" />
          </button>
        </div>

        <div class="adm-drawer-body">
          <div class="drawer-summary-grid">
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('统计日期') }}</span>
              <strong class="adm-mono">{{ selectedArchiveUser.date }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('活跃终端') }}</span>
              <strong>{{ t('{count} 台', { count: selectedArchiveUser.deviceCount }) }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('当日首次活跃') }}</span>
              <strong class="adm-mono">{{ formatShanghaiTime(selectedArchiveUser.firstSeenAt, true) }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('当日最后活跃') }}</span>
              <strong class="adm-mono">{{ formatShanghaiTime(selectedArchiveUser.lastSeenAt, true) }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('平台与架构') }}</span>
              <strong>{{ archiveUserPlatformText(selectedArchiveUser) }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('客户端版本') }}</span>
              <strong class="adm-mono">{{ archiveUserVersionText(selectedArchiveUser) }}</strong>
            </div>
          </div>

          <h3 class="drawer-section-title">{{ t('近 7 日活跃情况') }}</h3>
          <div class="week-strip">
            <div
              v-for="(hit, idx) in selectedArchiveUser.recent7dActive"
              :key="idx"
              class="week-day"
              :class="{ hit }"
            >
              <span class="week-day-label">
                {{ dailyRecent7dDates[idx] ? formatWeekday(dailyRecent7dDates[idx], locale) : '' }}
              </span>
              <span class="week-day-date adm-mono">
                {{ dailyRecent7dDates[idx] ? shortMonthDay(dailyRecent7dDates[idx]) : '' }}
              </span>
              <span class="week-day-status">{{ hit ? t('活跃') : '—' }}</span>
            </div>
          </div>

          <h3 class="drawer-section-title">{{ t('连接与终端信息') }}</h3>
          <div class="drawer-summary-grid">
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('最近接入 IP') }}</span>
              <strong class="adm-mono">{{ selectedArchiveUser.clientIp || '—' }}</strong>
            </div>
            <div class="drawer-stat">
              <span class="drawer-stat-label">{{ t('接入方式') }}</span>
              <strong>{{ selectedArchiveUser.source === 'heartbeat' ? t('实时心跳') : t('配置兼容') }}</strong>
            </div>
          </div>

          <div v-if="selectedArchiveUser.deviceIds.length" class="archive-device-list">
            <div v-for="devId in selectedArchiveUser.deviceIds" :key="devId" class="archive-device-chip">
              <Laptop :size="14" />
              <code class="adm-mono" :title="devId">{{ maskDeviceId(devId) }}</code>
              <button
                type="button"
                class="adm-btn adm-btn-sm"
                :aria-label="t('复制设备 ID')"
                @click="copyDeviceId(devId)"
              >
                <Check v-if="copiedDeviceId === devId" :size="12" />
                <Copy v-else :size="12" />
                <span>{{ copiedDeviceId === devId ? t('已复制') : t('复制') }}</span>
              </button>
            </div>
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

.info-popover-title {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 660;
  color: var(--adm-ink);
}

.info-popover-list {
  margin: 0;
  padding-left: 16px;
  list-style: disc;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.adm-tabular {
  font-variant-numeric: tabular-nums;
}

.kpi-card-action {
  text-align: left;
  cursor: pointer;
  width: 100%;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.kpi-card-action:hover {
  border-color: var(--adm-primary-border);
  box-shadow: 0 3px 10px rgba(37, 99, 235, 0.08);
}

.kpi-value-row {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
}

.kpi-foot-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--adm-ink-3);
  font-variant-numeric: tabular-nums;
}

.kpi-foot-link {
  color: var(--adm-primary);
  font-weight: 560;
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

.toolbar-right,
.toolbar-count {
  margin-inline-start: auto;
}

.toolbar-count {
  font-size: 12.5px;
  color: var(--adm-ink-3);
  font-variant-numeric: tabular-nums;
}

/* History archive layout */
.archive-range-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px var(--adm-gutter);
}

.archive-range-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.archive-date-pair {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.archive-date-sep {
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.archive-kpi-grid {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}

.card-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.day-nav-group {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.day-step-btn {
  padding: 0 7px;
  min-width: 28px;
  height: 28px;
}

/* Dual-curve trend chart */
.chart-legend {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.legend-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-2);
  font-size: 12px;
  font-weight: 540;
  cursor: pointer;
  transition: opacity 0.14s ease, border-color 0.14s ease;
}

.legend-toggle:hover {
  border-color: #cbd5e1;
  color: var(--adm-ink);
}

.legend-toggle.off {
  opacity: 0.45;
}

.legend-swatch {
  width: 9px;
  height: 9px;
  border-radius: 3px;
  display: inline-block;
}

.swatch-dau { background: #2563eb; }
.swatch-peak { background: #0d9488; }

.trend-chart-body {
  padding: 14px var(--adm-gutter) 16px;
}

.chart-empty {
  padding: 40px 16px;
}

.trend-chart-stage {
  position: relative;
  width: 100%;
}

.trend-svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}

.svg-tabular {
  font-variant-numeric: tabular-nums;
}

.chart-hit-rect {
  cursor: pointer;
}

.chart-tooltip {
  position: absolute;
  pointer-events: none;
  min-width: 196px;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  box-shadow: 0 10px 26px rgba(15, 23, 42, 0.12);
  font-size: 12px;
  z-index: 20;
}

.chart-tooltip-date {
  font-weight: 660;
  color: var(--adm-ink);
  margin-bottom: 6px;
}

.chart-tooltip-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 2px 0;
  color: var(--adm-ink-2);
  font-variant-numeric: tabular-nums;
}

.chart-tooltip-row strong {
  color: var(--adm-ink);
}

.chart-tooltip-hint {
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px solid var(--adm-border-subtle);
  font-size: 11.5px;
  color: var(--adm-primary);
}

.archive-user-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.archive-user-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.archive-user-acct {
  font-size: 12px;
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
  flex-shrink: 0;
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

.week-strip {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 6px;
}

.week-day {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 4px;
  border-radius: 8px;
  border: 1px solid var(--adm-border);
  background: var(--adm-canvas);
  color: var(--adm-ink-3);
  font-size: 11.5px;
}

.week-day.hit {
  background: var(--adm-primary-soft);
  border-color: var(--adm-primary-border);
  color: var(--adm-primary-hover);
}

.week-day-label {
  font-weight: 600;
}

.week-day-date {
  font-size: 11px;
  opacity: 0.85;
}

.week-day-status {
  margin-top: 2px;
  font-weight: 600;
}

.archive-device-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.archive-device-chip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 8px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-2);
}

.archive-device-chip code {
  margin-inline-end: auto;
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
  .archive-kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 780px) {
  .workspace-canvas {
    padding: 14px;
  }
  .desk-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .toolbar-right,
  .toolbar-count {
    margin-inline-start: 0;
  }
}

@media (max-width: 520px) {
  .desk-grid,
  .archive-kpi-grid,
  .drawer-summary-grid,
  .device-meta-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .week-strip {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
