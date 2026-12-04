<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  AlertTriangle,
  Check,
  ChevronDown,
  ChevronRight,
  Copy,
  Cpu,
  Download,
  FileCode2,
  FileText,
  Image as ImageIcon,
  Inbox,
  Layers,
  Maximize2,
  MessageSquareText,
  Minimize2,
  RefreshCw,
  Search,
  Terminal,
  X,
  ZoomIn,
} from 'lucide-vue-next'
import { apiUrl } from '../../lib/api-url'
import { logout, token } from '../../lib/auth'
import { locale, t } from '../../lib/i18n'
import {
  buildTimelineQueryParams,
  buildTopErrorFilter,
  extractEnvironmentDigest,
  formatByteSize,
  formatLogTimestamp,
  formatPlatformDisplay,
  formatPrettyJson,
  formatVersionDisplay,
  isProtectedAttachmentUrl,
  isToolCallError,
  normalizeLogStatus,
  shortFeedbackId,
  type EntryContent,
  type FeedbackDetail,
  type FeedbackStatus,
  type FeedbackSummary,
  type LogLevel,
  type LogTimelineItem,
  type SessionView,
  type TimelinePage,
  type TopError,
} from '../../lib/feedback-diagnostics'
import { useRouter } from 'vue-router'

type DetailTab = 'timeline' | 'session' | 'files'

const props = defineProps<{ type: 'issue' | 'feature' }>()
const router = useRouter()
const statuses: Record<FeedbackStatus, string> = { new: '待处理', in_progress: '处理中', closed: '已结单' }
const logLevels: readonly LogLevel[] = ['error', 'warn', 'info', 'debug']

const heading = computed(() => t(props.type === 'issue' ? '问题上报' : '产品需求'))
const subtitle = computed(() =>
  t(props.type === 'issue'
    ? '查看并跟进用户通过 TP Cowork 上报的异常问题与诊断日志'
    : '收集并管理用户提交的产品功能建议与优化方案')
)
const isIssueView = computed(() => props.type === 'issue')

// List state
const rows = ref<FeedbackSummary[]>([])
const total = ref(0)
const page = ref(1)
const search = ref('')
const appliedSearch = ref('')
const status = ref('')
const platformFilter = ref('')
const versionFilter = ref('')
const appliedVersion = ref('')
const hasLogsOnly = ref(false)
const hasErrorsOnly = ref(false)
const busy = ref(false)
const loadError = ref('')
const copiedId = ref('')

// Detail state
const saving = ref(false)
const downloading = ref(false)
const detailError = ref('')
const detail = ref<FeedbackDetail>()
const selected = ref<string>()
const selectedStatus = ref<FeedbackStatus>('new')
const dialog = ref<HTMLDialogElement>()
const fullscreen = ref(false)
const activeTab = ref<DetailTab>('timeline')

// Timeline state
const timelineSection = ref<HTMLElement>()
const timeline = ref<TimelinePage>()
const timelineBusy = ref(false)
const timelineError = ref('')
const timelineLevels = ref<string[]>([])
const timelineModule = ref('')
const timelineProcess = ref('')
const timelineQuery = ref('')
const timelinePage = ref(1)
const timelinePageSize = ref(100)
const expandedLogKeys = ref<Record<string, boolean>>({})

// Session state
const sessionData = ref<SessionView>()
const sessionBusy = ref(false)
const sessionError = ref('')
const activeSubagent = ref<string>('main')

// Raw file preview state
const selectedEntryPath = ref('')
const entryContent = ref<EntryContent>()
const entryBusy = ref(false)
const entryError = ref('')
const entryOffset = ref(0)
const entryLimit = 300

// Protected screenshot blob URLs & lightbox
const resolvedImages = ref<string[]>([])
const createdBlobUrls: string[] = []
const lightboxUrl = ref<string | null>(null)
const lightboxTitle = ref('')

let listRequest: AbortController | undefined
let detailRequest: AbortController | undefined
let timelineRequest: AbortController | undefined
let sessionRequest: AbortController | undefined
let entryRequest: AbortController | undefined
let copyTimer: ReturnType<typeof setTimeout> | undefined

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / 20)))
const timelineTotalPages = computed(() =>
  Math.max(1, Math.ceil((timeline.value?.total ?? 0) / timelinePageSize.value))
)
const hasActiveFilters = computed(() =>
  Boolean(appliedSearch.value || status.value || platformFilter.value || appliedVersion.value || hasLogsOnly.value || hasErrorsOnly.value)
)
const envDigest = computed(() => (detail.value ? extractEnvironmentDigest(detail.value) : null))
const effectiveLogStatus = computed(() =>
  detail.value ? normalizeLogStatus(detail.value.logStatus, detail.value.hasLogs) : 'not_requested'
)
const showSessionTab = computed(() =>
  Boolean(detail.value && (detail.value.hasSessionLog || detail.value.sessionSummary?.hasSession))
)
const activeSessionTurns = computed(() => {
  if (!sessionData.value) return []
  if (activeSubagent.value === 'main') return sessionData.value.turns
  const sub = sessionData.value.subagents.find(s => s.subagentId === activeSubagent.value)
  return sub ? sub.turns : []
})

function statusBadgeClass(value: FeedbackStatus): string {
  if (value === 'in_progress') return 'adm-badge-warn'
  if (value === 'closed') return 'adm-badge-success'
  return 'adm-badge-info'
}

function logLevelClass(level: string): string {
  const lower = (level || 'info').toLowerCase()
  if (lower === 'error') return 'lvl-error'
  if (lower === 'warn') return 'lvl-warn'
  if (lower === 'debug') return 'lvl-debug'
  return 'lvl-info'
}

function turnStatusLabel(value: string): string {
  if (value === 'completed') return t('已完成')
  if (value === 'error' || value === 'failed') return t('执行出错')
  if (value === 'aborted') return t('已中止')
  return t('运行中')
}

function turnStatusClass(value: string): string {
  if (value === 'completed') return 'adm-badge-success'
  if (value === 'error' || value === 'failed') return 'adm-badge-danger'
  if (value === 'aborted') return 'adm-badge-warn'
  return 'adm-badge-info'
}

function proxyStateLabel(value: string | null): string {
  if (!value || value === 'none') return t('未配置')
  if (value === 'configured') return t('已配置')
  return value
}

function revokeImageBlobUrls() {
  while (createdBlobUrls.length > 0) {
    const url = createdBlobUrls.pop()
    if (url) URL.revokeObjectURL(url)
  }
}

async function copyText(text: string | null | undefined, key: string) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    copiedId.value = key
    if (copyTimer) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copiedId.value = '' }, 1600)
  } catch {
    // Clipboard access may be restricted on non-HTTPS origins.
  }
}

async function authorizedRawFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const headers: Record<string, string> = { Authorization: `Bearer ${token.value ?? ''}` }
  if (init.body && typeof init.body === 'string') {
    headers['Content-Type'] = 'application/json'
  }
  const response = await fetch(apiUrl(url), { ...init, headers })
  if (response.status === 401) {
    logout()
    void router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
  } else if (response.status === 403) {
    void router.replace({ name: 'home' })
  }
  if (!response.ok) throw new Error('feedback request failed')
  return response
}

async function authorizedFetch(path: string, init: RequestInit = {}): Promise<Response> {
  return authorizedRawFetch('/tpcoworkapi/admin/feedback' + path, init)
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await authorizedFetch(path, init)
  const body = await response.json() as { code: number; data: T }
  if (body.code !== 200) throw new Error('feedback request failed')
  return body.data
}

async function load() {
  listRequest?.abort()
  const active = listRequest = new AbortController()
  busy.value = true
  loadError.value = ''
  try {
    const query = new URLSearchParams({
      type: props.type,
      page: String(page.value),
      search: appliedSearch.value,
      status: status.value,
    })
    if (isIssueView.value) {
      if (platformFilter.value) query.set('platform', platformFilter.value)
      if (appliedVersion.value) query.set('version', appliedVersion.value)
      if (hasLogsOnly.value) query.set('hasLogs', 'true')
      if (hasErrorsOnly.value) query.set('hasErrors', 'true')
    }
    const result = await request<{ items: FeedbackSummary[]; total: number }>('?' + query, { signal: active.signal })
    if (active.signal.aborted) return
    rows.value = result.items
    total.value = result.total
    const lastPage = Math.max(1, Math.ceil(total.value / 20))
    if (page.value > lastPage) { page.value = lastPage; await load() }
  } catch {
    if (!active.signal.aborted) loadError.value = t('加载失败，请重试')
  } finally {
    if (!active.signal.aborted) busy.value = false
  }
}

function filter() {
  page.value = 1
  appliedSearch.value = search.value.trim()
  appliedVersion.value = versionFilter.value.trim()
  void load()
}

function resetListFilters() {
  search.value = ''
  appliedSearch.value = ''
  status.value = ''
  platformFilter.value = ''
  versionFilter.value = ''
  appliedVersion.value = ''
  hasLogsOnly.value = false
  hasErrorsOnly.value = false
  page.value = 1
  void load()
}

function resetDetailSubstate() {
  timelineRequest?.abort()
  sessionRequest?.abort()
  entryRequest?.abort()
  revokeImageBlobUrls()
  resolvedImages.value = []
  lightboxUrl.value = null
  timeline.value = undefined
  timelineError.value = ''
  timelineLevels.value = []
  timelineModule.value = ''
  timelineProcess.value = ''
  timelineQuery.value = ''
  timelinePage.value = 1
  expandedLogKeys.value = {}
  sessionData.value = undefined
  sessionError.value = ''
  activeSubagent.value = 'main'
  selectedEntryPath.value = ''
  entryContent.value = undefined
  entryError.value = ''
  entryOffset.value = 0
  activeTab.value = 'timeline'
}

async function resolveImagesForDetail(entry: FeedbackDetail, signal: AbortSignal) {
  revokeImageBlobUrls()
  const urls: string[] = []
  for (const raw of entry.images) {
    if (signal.aborted) return
    if (isProtectedAttachmentUrl(raw)) {
      try {
        const res = await authorizedRawFetch(raw, { signal })
        const blob = await res.blob()
        if (signal.aborted) return
        const objectUrl = URL.createObjectURL(blob)
        createdBlobUrls.push(objectUrl)
        urls.push(objectUrl)
      } catch {
        // Skip unreadable image without breaking the detail view.
      }
    } else {
      urls.push(raw)
    }
  }
  if (!signal.aborted && detail.value === entry) {
    resolvedImages.value = urls
  }
}

async function openEntry(id: string) {
  detailRequest?.abort()
  resetDetailSubstate()
  const active = detailRequest = new AbortController()
  detail.value = undefined
  detailError.value = ''
  selected.value = id
  if (dialog.value && !dialog.value.open) dialog.value.showModal()
  try {
    const result = await request<FeedbackDetail>('/' + encodeURIComponent(id), { signal: active.signal })
    if (active.signal.aborted) return
    detail.value = result
    selectedStatus.value = result.entry.status
    void resolveImagesForDetail(result, active.signal)
    if (isIssueView.value && result.hasLogs) {
      void loadTimeline()
    } else if (isIssueView.value) {
      activeTab.value = 'files'
    }
  } catch {
    if (!active.signal.aborted) detailError.value = t('加载失败，请重试')
  }
}

function closeEntry() {
  detailRequest?.abort()
  resetDetailSubstate()
  fullscreen.value = false
  dialog.value?.close()
  selected.value = undefined
  detail.value = undefined
}

async function loadTimeline() {
  const current = detail.value
  if (!current?.hasLogs) return
  timelineRequest?.abort()
  const active = timelineRequest = new AbortController()
  timelineBusy.value = true
  timelineError.value = ''
  try {
    const params = buildTimelineQueryParams({
      levels: timelineLevels.value,
      module: timelineModule.value,
      process: timelineProcess.value,
      q: timelineQuery.value,
      page: timelinePage.value,
      pageSize: timelinePageSize.value,
    })
    const data = await request<TimelinePage>(
      '/' + encodeURIComponent(current.entry.id) + '/logs/timeline?' + params,
      { signal: active.signal },
    )
    if (!active.signal.aborted && detail.value === current) {
      timeline.value = data
      expandedLogKeys.value = {}
    }
  } catch {
    if (!active.signal.aborted) timelineError.value = t('加载日志时间线失败，请重试')
  } finally {
    if (!active.signal.aborted) timelineBusy.value = false
  }
}

function toggleTimelineLevel(level: string) {
  const idx = timelineLevels.value.indexOf(level)
  if (idx >= 0) {
    timelineLevels.value = timelineLevels.value.filter(item => item !== level)
  } else {
    timelineLevels.value = [...timelineLevels.value, level]
  }
  timelinePage.value = 1
  void loadTimeline()
}

function applyTimelineFilters() {
  timelinePage.value = 1
  void loadTimeline()
}

function resetTimelineFilters() {
  timelineLevels.value = []
  timelineModule.value = ''
  timelineProcess.value = ''
  timelineQuery.value = ''
  timelinePage.value = 1
  void loadTimeline()
}

function jumpToTopError(err: TopError) {
  if (!detail.value?.hasLogs) return
  const filterSpec = buildTopErrorFilter(err)
  activeTab.value = 'timeline'
  timelineLevels.value = filterSpec.levels
  timelineModule.value = filterSpec.module
  timelineProcess.value = filterSpec.process
  timelineQuery.value = filterSpec.q
  timelinePage.value = 1
  void loadTimeline()
  void nextTick(() => {
    timelineSection.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  })
}

function jumpToCrashFile(path: string) {
  activeTab.value = 'files'
  void openArchiveEntry(path, 0)
}

function logRowKey(item: LogTimelineItem, index: number): string {
  return `${item.sourceFile ?? ''}:${item.lineNumber}:${index}`
}

function toggleLogRow(key: string) {
  expandedLogKeys.value = {
    ...expandedLogKeys.value,
    [key]: !expandedLogKeys.value[key],
  }
}

async function loadSession() {
  const current = detail.value
  if (!current?.hasLogs || sessionData.value || sessionBusy.value) return
  sessionRequest?.abort()
  const active = sessionRequest = new AbortController()
  sessionBusy.value = true
  sessionError.value = ''
  try {
    const data = await request<SessionView>(
      '/' + encodeURIComponent(current.entry.id) + '/logs/session',
      { signal: active.signal },
    )
    if (!active.signal.aborted && detail.value === current) {
      sessionData.value = data
      activeSubagent.value = 'main'
    }
  } catch {
    if (!active.signal.aborted) sessionError.value = t('加载会话记录失败，请重试')
  } finally {
    if (!active.signal.aborted) sessionBusy.value = false
  }
}

async function openArchiveEntry(entryPath: string, offset = 0) {
  const current = detail.value
  if (!current?.hasLogs) return
  entryRequest?.abort()
  const active = entryRequest = new AbortController()
  selectedEntryPath.value = entryPath
  entryOffset.value = offset
  entryBusy.value = true
  entryError.value = ''
  try {
    const params = new URLSearchParams({
      path: entryPath,
      offset: String(offset),
      limit: String(entryLimit),
    })
    const data = await request<EntryContent>(
      '/' + encodeURIComponent(current.entry.id) + '/logs/entry?' + params,
      { signal: active.signal },
    )
    if (!active.signal.aborted && detail.value === current) {
      entryContent.value = data
    }
  } catch {
    if (!active.signal.aborted) entryError.value = t('读取文件内容失败，请重试')
  } finally {
    if (!active.signal.aborted) entryBusy.value = false
  }
}

function switchTab(tab: DetailTab) {
  activeTab.value = tab
  if (tab === 'timeline' && detail.value?.hasLogs && !timeline.value && !timelineBusy.value) {
    void loadTimeline()
  } else if (tab === 'session' && detail.value?.hasLogs && !sessionData.value && !sessionBusy.value) {
    void loadSession()
  } else if (tab === 'files' && detail.value?.entries?.length && !selectedEntryPath.value) {
    const preferred = detail.value.entries.find(e => e.category === 'crash')
      ?? detail.value.entries.find(e => e.path === 'environment.json')
      ?? detail.value.entries[0]
    if (preferred) void openArchiveEntry(preferred.path, 0)
  }
}

async function saveStatus() {
  const entry = detail.value
  if (!entry || saving.value) return
  saving.value = true
  detailError.value = ''
  try {
    const next = selectedStatus.value
    await request('/' + encodeURIComponent(entry.entry.id) + '/status', { method: 'PUT', body: JSON.stringify({ status: next }) })
    if (detail.value === entry) entry.entry.status = next
    await load()
  } catch {
    detailError.value = t('保存失败，请重试')
  } finally {
    saving.value = false
  }
}

async function downloadLogs() {
  const entry = detail.value
  if (!entry?.hasLogs || downloading.value) return
  downloading.value = true
  detailError.value = ''
  try {
    const response = await authorizedFetch('/' + encodeURIComponent(entry.entry.id) + '/logs')
    const archive = await response.blob()
    if (detail.value !== entry) return
    const url = URL.createObjectURL(archive)
    const link = document.createElement('a')
    link.href = url
    link.download = `feedback-${entry.entry.id}-logs.zip`
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch {
    if (detail.value === entry) detailError.value = t('下载失败，请稍后重试。')
  } finally {
    downloading.value = false
  }
}

function openLightbox(url: string, index: number) {
  lightboxUrl.value = url
  lightboxTitle.value = `${t('截图附件')} ${index + 1}`
}

function closeLightbox() {
  lightboxUrl.value = null
}

function handleDialogCancel() {
  if (lightboxUrl.value) {
    closeLightbox()
    return
  }
  closeEntry()
}

const date = (timestamp: number) => new Date(timestamp).toLocaleString(locale.value)
const imageExtension = (image: string) => image.startsWith('data:image/jpeg;') ? 'jpg' : image.startsWith('data:image/webp;') ? 'webp' : 'png'

watch(() => props.type, () => {
  closeEntry()
  resetListFilters()
})

onMounted(load)
onBeforeUnmount(() => {
  listRequest?.abort()
  detailRequest?.abort()
  timelineRequest?.abort()
  sessionRequest?.abort()
  entryRequest?.abort()
  revokeImageBlobUrls()
  if (copyTimer) clearTimeout(copyTimer)
})
</script>

<template>
  <section class="adm-page">
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ heading }}</h1>
          <span class="adm-badge">{{ t('总计') }} {{ total }}</span>
        </div>
        <p class="adm-page-desc">{{ subtitle }}</p>
      </div>
      <div class="adm-page-actions">
        <button type="button" class="adm-btn" :disabled="busy" @click="load">
          <RefreshCw :size="14" :class="{ 'adm-spin': busy }" />
          <span>{{ t('刷新') }}</span>
        </button>
      </div>
    </header>

    <div class="adm-card">
      <form class="adm-toolbar feedback-toolbar" @submit.prevent="filter">
        <label class="adm-search">
          <Search :size="15" />
          <input
            v-model="search"
            type="search"
            maxlength="200"
            :placeholder="t('搜索描述、提交人或工单 ID')"
            :aria-label="t('搜索描述、提交人或工单 ID')"
          />
        </label>
        <select v-model="status" class="adm-select" :aria-label="t('处理状态')" @change="filter">
          <option value="">{{ t('全部状态') }}</option>
          <option v-for="(label, value) in statuses" :key="value" :value="value">{{ t(label) }}</option>
        </select>

        <template v-if="isIssueView">
          <select v-model="platformFilter" class="adm-select" :aria-label="t('全部平台')" @change="filter">
            <option value="">{{ t('全部平台') }}</option>
            <option value="macos">macOS</option>
            <option value="windows">Windows</option>
            <option value="linux">Linux</option>
          </select>
          <input
            v-model="versionFilter"
            type="text"
            class="adm-input feedback-version-input"
            maxlength="64"
            :placeholder="t('版本筛选，如 0.2.3')"
            :aria-label="t('版本筛选，如 0.2.3')"
          />
          <label class="feedback-toggle-chip" :class="{ active: hasLogsOnly }">
            <input v-model="hasLogsOnly" type="checkbox" @change="filter" />
            <span>{{ t('仅看含日志') }}</span>
          </label>
          <label class="feedback-toggle-chip danger" :class="{ active: hasErrorsOnly }">
            <input v-model="hasErrorsOnly" type="checkbox" @change="filter" />
            <span>{{ t('仅看含报错') }}</span>
          </label>
        </template>

        <button class="adm-btn adm-btn-primary" type="submit">{{ t('搜索') }}</button>
        <button v-if="hasActiveFilters" class="adm-btn adm-btn-ghost" type="button" @click="resetListFilters">
          {{ t('清空筛选') }}
        </button>
      </form>

      <div v-if="loadError" class="adm-card-body">
        <div class="adm-alert error" role="alert">
          <span>{{ loadError }}</span>
          <button type="button" class="adm-btn adm-btn-sm" @click="load">{{ t('重试') }}</button>
        </div>
      </div>

      <div v-else-if="busy && !rows.length" class="adm-empty" role="status">
        <span>{{ t('加载中…') }}</span>
      </div>

      <div v-else class="adm-table-wrap">
        <table class="adm-table">
          <thead>
            <tr>
              <th>{{ t('工单 ID') }}</th>
              <th>{{ t('描述') }}</th>
              <th>{{ t('版本与平台') }}</th>
              <th v-if="isIssueView">{{ t('诊断与报错') }}</th>
              <th v-if="isIssueView">{{ t('截图') }}</th>
              <th>{{ t('提交人') }}</th>
              <th>{{ t('提交时间') }}</th>
              <th>{{ t('处理状态') }}</th>
              <th>{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td class="feedback-nowrap">
                <button
                  type="button"
                  class="feedback-id-chip adm-mono"
                  :title="row.id"
                  @click="copyText(row.id, `row-${row.id}`)"
                >
                  <span>{{ shortFeedbackId(row.id) }}</span>
                  <Check v-if="copiedId === `row-${row.id}`" :size="12" />
                  <Copy v-else :size="12" />
                </button>
              </td>
              <td class="feedback-summary">{{ row.content }}</td>
              <td class="feedback-nowrap">
                <div class="feedback-env-cell">
                  <span class="adm-mono">{{ formatVersionDisplay(row.appVersion) }}</span>
                  <small>{{ formatPlatformDisplay(row.platform) }}</small>
                </div>
              </td>
              <td v-if="isIssueView" class="feedback-nowrap">
                <div class="feedback-diag-badges">
                  <span v-if="row.hasLogs" class="adm-badge adm-badge-info">
                    {{ formatByteSize(row.logSizeBytes) }}
                  </span>
                  <span v-else-if="row.logStatus === 'failed'" class="adm-badge adm-badge-danger" :title="row.logError || ''">
                    {{ t('采集失败') }}
                  </span>
                  <span v-else-if="row.logStatus === 'pending'" class="adm-badge adm-badge-warn">
                    {{ t('上传中') }}
                  </span>
                  <span v-else class="adm-badge">{{ t('无日志') }}</span>

                  <span v-if="(row.errorCount ?? 0) > 0" class="adm-badge adm-badge-danger">
                    ERROR {{ row.errorCount }}
                  </span>
                  <span v-if="row.hasSessionLog" class="adm-badge adm-badge-success">
                    {{ t('含会话') }}
                  </span>
                </div>
              </td>
              <td v-if="isIssueView" class="feedback-nowrap">
                <span v-if="(row.imageCount ?? 0) > 0" class="adm-badge">
                  <ImageIcon :size="12" />
                  {{ row.imageCount }}
                </span>
                <span v-else class="feedback-muted">—</span>
              </td>
              <td class="feedback-nowrap">{{ row.username || '—' }}</td>
              <td class="feedback-nowrap feedback-time">{{ date(row.createdAt) }}</td>
              <td class="feedback-nowrap">
                <span class="adm-badge" :class="statusBadgeClass(row.status)">
                  <span class="adm-dot" aria-hidden="true" />
                  {{ t(statuses[row.status]) }}
                </span>
              </td>
              <td class="feedback-nowrap">
                <button class="adm-link-btn" type="button" @click="openEntry(row.id)">{{ t('查看详情') }}</button>
              </td>
            </tr>
            <tr v-if="!rows.length">
              <td :colspan="isIssueView ? 9 : 7">
                <div class="adm-empty">
                  <span class="adm-empty-icon"><Inbox :size="20" /></span>
                  <p>{{ t('暂无记录') }}</p>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="adm-pager">
        <span class="adm-pager-meta">{{ t('总计') }} {{ total }} · {{ page }} / {{ totalPages }}</span>
        <button class="adm-btn adm-btn-sm" type="button" :disabled="busy || page <= 1" @click="page--; load()">
          {{ t('上一页') }}
        </button>
        <button class="adm-btn adm-btn-sm" type="button" :disabled="busy || page * 20 >= total" @click="page++; load()">
          {{ t('下一页') }}
        </button>
      </div>
    </div>

    <!-- Troubleshooting Detail Drawer -->
    <dialog
      ref="dialog"
      class="adm-drawer feedback-drawer"
      :class="{ 'is-wide': isIssueView, 'is-fullscreen': fullscreen }"
      aria-labelledby="feedback-detail-title"
      @cancel.prevent="handleDialogCancel"
    >
      <div class="adm-drawer-inner">
        <div class="adm-drawer-head feedback-drawer-head">
          <div class="feedback-drawer-head-left">
            <div class="feedback-drawer-title">
              <h2 id="feedback-detail-title">{{ heading }}</h2>
              <button
                v-if="detail"
                type="button"
                class="feedback-id-chip adm-mono"
                :aria-label="t('复制工单 ID')"
                @click="copyText(detail.entry.id, 'detail-id')"
              >
                <span>{{ detail.entry.id }}</span>
                <Check v-if="copiedId === 'detail-id'" :size="12" />
                <Copy v-else :size="12" />
              </button>
              <span v-if="detail" class="adm-badge" :class="statusBadgeClass(detail.entry.status)">
                {{ t(statuses[detail.entry.status]) }}
              </span>
            </div>
            <p v-if="detail" class="feedback-drawer-sub">
              {{ detail.entry.username || '—' }} · {{ date(detail.entry.createdAt) }}
              <template v-if="detail.contact"> · {{ t('联系方式') }}: {{ detail.contact }}</template>
            </p>
          </div>

          <div class="feedback-drawer-head-actions">
            <template v-if="detail">
              <select v-model="selectedStatus" class="adm-select feedback-head-select" :aria-label="t('处理状态')" :disabled="saving">
                <option v-for="(label, value) in statuses" :key="value" :value="value">{{ t(label) }}</option>
              </select>
              <button
                class="adm-btn adm-btn-sm adm-btn-primary"
                type="button"
                :disabled="saving || selectedStatus === detail.entry.status"
                @click="saveStatus"
              >
                {{ t('保存') }}
              </button>
              <button
                v-if="detail.hasLogs"
                type="button"
                class="adm-btn adm-btn-sm"
                :disabled="downloading"
                @click="downloadLogs"
              >
                <Download :size="14" />
                <span>{{ t(downloading ? '正在下载…' : '下载原始诊断包') }}</span>
                <small v-if="detail.logSizeBytes" class="adm-mono">({{ formatByteSize(detail.logSizeBytes) }})</small>
              </button>
            </template>
            <button
              v-if="isIssueView"
              type="button"
              class="adm-drawer-close"
              :title="t(fullscreen ? '退出全屏' : '全屏查看')"
              :aria-label="t(fullscreen ? '退出全屏' : '全屏查看')"
              @click="fullscreen = !fullscreen"
            >
              <Minimize2 v-if="fullscreen" :size="16" />
              <Maximize2 v-else :size="16" />
            </button>
            <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeEntry">
              <X :size="18" />
            </button>
          </div>
        </div>

        <div class="adm-drawer-body feedback-drawer-body">
          <div v-if="detailError" class="adm-alert error" role="alert">
            <span>{{ detailError }}</span>
            <button v-if="!detail && selected" class="adm-btn adm-btn-sm" type="button" @click="openEntry(selected)">
              {{ t('重试') }}
            </button>
          </div>

          <!-- Issue Troubleshooting Workspace -->
          <template v-if="detail && isIssueView">
            <div class="feedback-issue-banner">
              <span class="feedback-banner-label">{{ t('描述') }}</span>
              <p class="feedback-banner-text">{{ detail.entry.content }}</p>
            </div>

            <!-- Top Dual Summary Cards -->
            <div class="feedback-summary-grid">
              <!-- Environment Summary Card -->
              <section class="feedback-panel">
                <div class="feedback-panel-head">
                  <h3><Cpu :size="15" /><span>{{ t('环境摘要') }}</span></h3>
                </div>
                <dl v-if="envDigest" class="feedback-kv-grid">
                  <div>
                    <dt>{{ t('客户端版本') }}</dt>
                    <dd class="adm-mono">
                      {{ formatVersionDisplay(envDigest.appVersion) }}
                      <span v-if="envDigest.dshVersion" class="feedback-muted"> · dsh {{ envDigest.dshVersion }}</span>
                    </dd>
                  </div>
                  <div>
                    <dt>{{ t('系统与架构') }}</dt>
                    <dd>{{ envDigest.osSummary || t('未上报') }}</dd>
                  </div>
                  <div>
                    <dt>{{ t('设备 ID') }}</dt>
                    <dd class="adm-mono feedback-break">
                      <template v-if="envDigest.deviceId">
                        <span>{{ envDigest.deviceId }}</span>
                        <button type="button" class="feedback-inline-copy" @click="copyText(envDigest.deviceId, 'env-dev')">
                          {{ t(copiedId === 'env-dev' ? '已复制' : '复制') }}
                        </button>
                      </template>
                      <span v-else class="feedback-muted">—</span>
                    </dd>
                  </div>
                  <div>
                    <dt>{{ t('客户端 IP') }}</dt>
                    <dd class="adm-mono">{{ envDigest.clientIp || '—' }}</dd>
                  </div>
                  <div>
                    <dt>{{ t('Hub 环境') }}</dt>
                    <dd>
                      {{ envDigest.hubEnv || '—' }}
                      <span v-if="envDigest.hubOrigin" class="feedback-muted adm-mono"> · {{ envDigest.hubOrigin }}</span>
                    </dd>
                  </div>
                  <div>
                    <dt>{{ t('网络代理') }}</dt>
                    <dd>
                      <template v-if="envDigest.httpProxy || envDigest.httpsProxy || envDigest.extraCaCerts">
                        HTTP: {{ proxyStateLabel(envDigest.httpProxy) }} / HTTPS: {{ proxyStateLabel(envDigest.httpsProxy) }}
                        <span v-if="envDigest.extraCaCerts === 'configured'" class="adm-badge adm-badge-info">
                          {{ t('自定义 CA') }}
                        </span>
                      </template>
                      <span v-else class="feedback-muted">{{ t('直连无代理') }}</span>
                    </dd>
                  </div>
                  <div>
                    <dt>{{ t('模型与兜底') }}</dt>
                    <dd class="feedback-inline-badges">
                      <span v-if="envDigest.modelProvider || envDigest.activeModel" class="adm-mono">
                        {{ [envDigest.modelProvider, envDigest.activeModel].filter(Boolean).join(' / ') }}
                      </span>
                      <span v-else class="feedback-muted">—</span>
                      <span v-if="envDigest.fallbackActive" class="adm-badge adm-badge-warn">{{ t('兜底生效') }}</span>
                      <span v-if="envDigest.serverFallbackEnabled" class="adm-badge adm-badge-warn">
                        {{ t('服务端兜底开启') }}
                        <template v-if="envDigest.serverFallbackProvider"> · {{ envDigest.serverFallbackProvider }}</template>
                      </span>
                    </dd>
                  </div>
                  <div>
                    <dt>{{ t('MCP 服务') }}</dt>
                    <dd class="feedback-inline-badges">
                      <template v-if="envDigest.mcpTotal > 0">
                        <span class="adm-badge adm-badge-success">
                          {{ t('已连接 {connected}/{total}', { connected: envDigest.mcpConnected, total: envDigest.mcpTotal }) }}
                        </span>
                        <span v-if="envDigest.mcpErrors > 0" class="adm-badge adm-badge-danger">
                          {{ t('{count} 异常', { count: envDigest.mcpErrors }) }}
                        </span>
                      </template>
                      <span v-else class="feedback-muted">—</span>
                    </dd>
                  </div>
                  <div>
                    <dt>{{ t('已安装技能') }}</dt>
                    <dd>
                      {{ envDigest.installedSkillCount != null ? t('{count} 个技能', { count: envDigest.installedSkillCount }) : '—' }}
                    </dd>
                  </div>
                </dl>
                <div v-if="envDigest && envDigest.mcpServers.some(s => s.state === 'error')" class="feedback-mcp-errors">
                  <div v-for="srv in envDigest.mcpServers.filter(s => s.state === 'error')" :key="srv.name" class="feedback-mcp-err-row">
                    <strong>{{ srv.name }}</strong>
                    <span>{{ srv.lastError || srv.state }}</span>
                  </div>
                </div>
              </section>

              <!-- Error Summary Card -->
              <section class="feedback-panel">
                <div class="feedback-panel-head">
                  <h3><AlertTriangle :size="15" /><span>{{ t('错误摘要') }}</span></h3>
                  <span v-if="effectiveLogStatus === 'uploaded'" class="adm-badge adm-badge-success">
                    {{ t('已上传') }} · {{ formatByteSize(detail.logSizeBytes) }}
                  </span>
                  <span v-else-if="effectiveLogStatus === 'failed'" class="adm-badge adm-badge-danger">
                    {{ t('客户端采集失败') }}
                  </span>
                  <span v-else-if="effectiveLogStatus === 'pending'" class="adm-badge adm-badge-warn">
                    {{ t('上传中') }}
                  </span>
                  <span v-else class="adm-badge">{{ t('未附带日志') }}</span>
                </div>

                <div v-if="effectiveLogStatus === 'failed' && detail.logError" class="adm-alert error feedback-log-error-box">
                  <span>{{ detail.logError }}</span>
                </div>

                <div class="feedback-error-kpis">
                  <div class="feedback-mini-kpi" :class="{ danger: (detail.errorSummary?.errorCount ?? 0) > 0 }">
                    <span>ERROR</span>
                    <strong>{{ detail.errorSummary?.errorCount ?? 0 }}</strong>
                  </div>
                  <div class="feedback-mini-kpi" :class="{ warn: (detail.errorSummary?.warnCount ?? 0) > 0 }">
                    <span>WARN</span>
                    <strong>{{ detail.errorSummary?.warnCount ?? 0 }}</strong>
                  </div>
                  <div class="feedback-mini-kpi" :class="{ danger: (detail.errorSummary?.crashCount ?? 0) > 0 }">
                    <span>{{ t('崩溃文件') }}</span>
                    <strong>{{ detail.errorSummary?.crashCount ?? 0 }}</strong>
                  </div>
                </div>

                <div v-if="detail.errorSummary?.crashFiles?.length" class="feedback-crash-chips">
                  <button
                    v-for="crash in detail.errorSummary.crashFiles"
                    :key="crash"
                    type="button"
                    class="adm-badge adm-badge-danger feedback-clickable-badge adm-mono"
                    @click="jumpToCrashFile(crash)"
                  >
                    {{ crash }}
                  </button>
                </div>

                <div class="feedback-top-errors-head">
                  <strong>{{ t('Top 关键报错') }}</strong>
                  <span v-if="detail.errorSummary?.topErrors?.length">{{ t('点击报错可在下方日志时间线快速定位') }}</span>
                </div>

                <div v-if="detail.errorSummary?.topErrors?.length" class="feedback-top-errors-list">
                  <button
                    v-for="(err, idx) in detail.errorSummary.topErrors"
                    :key="idx"
                    type="button"
                    class="feedback-top-error-item"
                    @click="jumpToTopError(err)"
                  >
                    <div class="feedback-top-error-meta">
                      <span class="adm-badge adm-badge-danger">×{{ err.count }}</span>
                      <span v-if="err.process || err.module" class="adm-mono feedback-proc-tag">
                        {{ [err.process, err.module].filter(Boolean).join(' / ') }}
                      </span>
                      <span v-if="err.event" class="adm-mono feedback-event-tag">{{ err.event }}</span>
                      <span class="feedback-top-error-ts adm-mono">{{ formatLogTimestamp(err.ts) }}</span>
                    </div>
                    <p class="feedback-top-error-msg">{{ err.msg }}</p>
                  </button>
                </div>
                <p v-else class="feedback-muted-note">{{ t('未检测到 ERROR 级别日志') }}</p>
              </section>
            </div>

            <!-- Main 3-Tab Body -->
            <div ref="timelineSection" class="feedback-tabs-shell">
              <div class="feedback-tabs" role="tablist">
                <button
                  type="button"
                  role="tab"
                  class="feedback-tab"
                  :class="{ active: activeTab === 'timeline' }"
                  :aria-selected="activeTab === 'timeline'"
                  @click="switchTab('timeline')"
                >
                  <Terminal :size="15" />
                  <span>{{ t('日志时间线') }}</span>
                  <span v-if="timeline" class="adm-badge">{{ timeline.total }}</span>
                </button>
                <button
                  v-if="showSessionTab"
                  type="button"
                  role="tab"
                  class="feedback-tab"
                  :class="{ active: activeTab === 'session' }"
                  :aria-selected="activeTab === 'session'"
                  @click="switchTab('session')"
                >
                  <MessageSquareText :size="15" />
                  <span>{{ t('问题会话记录') }}</span>
                  <span v-if="detail.sessionSummary" class="adm-badge">
                    {{ detail.sessionSummary.turnCount }}
                  </span>
                </button>
                <button
                  type="button"
                  role="tab"
                  class="feedback-tab"
                  :class="{ active: activeTab === 'files' }"
                  :aria-selected="activeTab === 'files'"
                  @click="switchTab('files')"
                >
                  <FileCode2 :size="15" />
                  <span>{{ t('原始文件与截图') }}</span>
                  <span class="adm-badge">{{ (detail.entries?.length ?? 0) + resolvedImages.length }}</span>
                </button>
              </div>

              <!-- Tab 1: Log Timeline -->
              <div v-if="activeTab === 'timeline'" class="feedback-tab-panel">
                <div v-if="!detail.hasLogs" class="adm-empty">
                  <span class="adm-empty-icon"><Terminal :size="20" /></span>
                  <p>{{ t('该工单未包含可在线查看的诊断压缩包') }}</p>
                  <span v-if="detail.logError">{{ detail.logError }}</span>
                </div>

                <template v-else>
                  <form class="feedback-timeline-toolbar" @submit.prevent="applyTimelineFilters">
                    <div class="feedback-level-chips">
                      <button
                        v-for="lvl in logLevels"
                        :key="lvl"
                        type="button"
                        class="feedback-level-chip"
                        :class="[logLevelClass(lvl), { active: timelineLevels.includes(lvl) }]"
                        @click="toggleTimelineLevel(lvl)"
                      >
                        {{ lvl.toUpperCase() }}
                      </button>
                    </div>

                    <select v-model="timelineModule" class="adm-select" :aria-label="t('全部模块')" @change="applyTimelineFilters">
                      <option value="">{{ t('全部模块') }}</option>
                      <option v-for="mod in (timeline?.availableModules ?? detail.errorSummary?.modules ?? [])" :key="mod" :value="mod">
                        {{ mod }}
                      </option>
                    </select>

                    <select v-model="timelineProcess" class="adm-select" :aria-label="t('全部进程')" @change="applyTimelineFilters">
                      <option value="">{{ t('全部进程') }}</option>
                      <option v-for="proc in (timeline?.availableProcesses ?? detail.errorSummary?.processes ?? [])" :key="proc" :value="proc">
                        {{ proc }}
                      </option>
                    </select>

                    <label class="adm-search feedback-timeline-search">
                      <Search :size="14" />
                      <input
                        v-model="timelineQuery"
                        type="search"
                        maxlength="200"
                        :placeholder="t('搜索事件、消息、TraceId 或堆栈…')"
                        :aria-label="t('搜索事件、消息、TraceId 或堆栈…')"
                      />
                    </label>

                    <button type="submit" class="adm-btn adm-btn-sm adm-btn-primary">{{ t('筛选') }}</button>
                    <button
                      v-if="timelineLevels.length || timelineModule || timelineProcess || timelineQuery"
                      type="button"
                      class="adm-btn adm-btn-sm adm-btn-ghost"
                      @click="resetTimelineFilters"
                    >
                      {{ t('重置') }}
                    </button>
                  </form>

                  <div v-if="timelineError" class="adm-alert error" role="alert">
                    <span>{{ timelineError }}</span>
                    <button type="button" class="adm-btn adm-btn-sm" @click="loadTimeline">{{ t('重试') }}</button>
                  </div>

                  <div v-else-if="timelineBusy && !timeline" class="feedback-loading-text" role="status">
                    {{ t('加载中…') }}
                  </div>

                  <div v-else-if="timeline && !timeline.items.length" class="adm-empty">
                    <p>{{ t('当前筛选条件下没有匹配的日志') }}</p>
                  </div>

                  <div v-else-if="timeline" class="feedback-timeline-list">
                    <div class="feedback-timeline-header">
                      <span>{{ t('时间') }}</span>
                      <span>{{ t('级别') }}</span>
                      <span>{{ t('进程 / 模块') }}</span>
                      <span>{{ t('事件与消息') }}</span>
                    </div>

                    <div
                      v-for="(item, idx) in timeline.items"
                      :key="logRowKey(item, idx)"
                      class="feedback-log-entry"
                      :class="[logLevelClass(item.level), { expanded: Boolean(expandedLogKeys[logRowKey(item, idx)]) }]"
                    >
                      <button
                        type="button"
                        class="feedback-log-row"
                        @click="toggleLogRow(logRowKey(item, idx))"
                      >
                        <span class="feedback-log-ts adm-mono">
                          <ChevronDown v-if="expandedLogKeys[logRowKey(item, idx)]" :size="13" />
                          <ChevronRight v-else :size="13" />
                          {{ formatLogTimestamp(item.ts, item.tsMillis) }}
                        </span>
                        <span class="feedback-log-lvl" :class="logLevelClass(item.level)">
                          {{ item.level.toUpperCase() }}
                        </span>
                        <span class="feedback-log-mod adm-mono">
                          {{ [item.process, item.module].filter(Boolean).join(' / ') }}
                        </span>
                        <span class="feedback-log-msg">
                          <strong v-if="item.event" class="feedback-log-event adm-mono">{{ item.event }}</strong>
                          <span>{{ item.msg }}</span>
                          <em v-if="item.durationMs != null" class="feedback-log-dur adm-mono">{{ item.durationMs }}ms</em>
                        </span>
                      </button>

                      <div v-if="expandedLogKeys[logRowKey(item, idx)]" class="feedback-log-detail">
                        <div class="feedback-log-meta-tags adm-mono">
                          <span v-if="item.sourceFile">{{ t('来源文件') }}: {{ item.sourceFile }}:{{ item.lineNumber }}</span>
                          <span v-if="item.sessionId">sessionId: {{ item.sessionId }}</span>
                          <span v-if="item.turnId">turnId: {{ item.turnId }}</span>
                          <span v-if="item.requestId">requestId: {{ item.requestId }}</span>
                          <span v-if="item.traceId">traceId: {{ item.traceId }}</span>
                        </div>
                        <div v-if="item.data != null" class="feedback-log-block">
                          <h4>{{ t('结构化数据') }}</h4>
                          <pre class="feedback-pre">{{ formatPrettyJson(item.data) }}</pre>
                        </div>
                        <div v-if="item.error" class="feedback-log-block error">
                          <h4>{{ t('错误与堆栈') }}</h4>
                          <pre class="feedback-pre">{{ formatPrettyJson(item.error) }}</pre>
                        </div>
                      </div>
                    </div>

                    <div class="adm-pager feedback-sub-pager">
                      <span class="adm-pager-meta">
                        {{ t('总计') }} {{ timeline.total }} · {{ timelinePage }} / {{ timelineTotalPages }}
                      </span>
                      <select
                        v-model.number="timelinePageSize"
                        class="adm-select feedback-pagesize-select"
                        @change="timelinePage = 1; loadTimeline()"
                      >
                        <option :value="100">{{ t('每页 {size} 条', { size: 100 }) }}</option>
                        <option :value="200">{{ t('每页 {size} 条', { size: 200 }) }}</option>
                        <option :value="500">{{ t('每页 {size} 条', { size: 500 }) }}</option>
                      </select>
                      <button
                        class="adm-btn adm-btn-sm"
                        type="button"
                        :disabled="timelineBusy || timelinePage <= 1"
                        @click="timelinePage--; loadTimeline()"
                      >
                        {{ t('上一页') }}
                      </button>
                      <button
                        class="adm-btn adm-btn-sm"
                        type="button"
                        :disabled="timelineBusy || timelinePage >= timelineTotalPages"
                        @click="timelinePage++; loadTimeline()"
                      >
                        {{ t('下一页') }}
                      </button>
                    </div>
                  </div>
                </template>
              </div>

              <!-- Tab 2: Session Transcript -->
              <div v-else-if="activeTab === 'session'" class="feedback-tab-panel">
                <div v-if="sessionBusy" class="feedback-loading-text" role="status">{{ t('加载会话记录中…') }}</div>
                <div v-else-if="sessionError" class="adm-alert error" role="alert">
                  <span>{{ sessionError }}</span>
                  <button type="button" class="adm-btn adm-btn-sm" @click="loadSession">{{ t('重试') }}</button>
                </div>
                <div v-else-if="!sessionData?.hasSession" class="adm-empty">
                  <p>{{ t('该诊断包不包含问题会话记录') }}</p>
                </div>
                <template v-else>
                  <div class="feedback-session-bar">
                    <div class="feedback-session-meta adm-mono">
                      <span v-if="sessionData.meta?.sessionId">ID: {{ sessionData.meta.sessionId }}</span>
                      <span v-if="sessionData.meta?.provider || sessionData.meta?.model">
                        {{ [sessionData.meta.provider, sessionData.meta.model].filter(Boolean).join(' / ') }}
                      </span>
                      <span v-if="sessionData.meta?.agentPreset">{{ sessionData.meta.agentPreset }}</span>
                    </div>
                    <div v-if="sessionData.subagents.length" class="feedback-subagent-pills">
                      <button
                        type="button"
                        class="adm-btn adm-btn-sm"
                        :class="{ 'adm-btn-primary': activeSubagent === 'main' }"
                        @click="activeSubagent = 'main'"
                      >
                        <Layers :size="13" />
                        <span>{{ t('主会话') }}</span>
                      </button>
                      <button
                        v-for="sub in sessionData.subagents"
                        :key="sub.subagentId"
                        type="button"
                        class="adm-btn adm-btn-sm"
                        :class="{ 'adm-btn-primary': activeSubagent === sub.subagentId }"
                        @click="activeSubagent = sub.subagentId"
                      >
                        <span>{{ t('子代理') }} {{ shortFeedbackId(sub.subagentId) }}</span>
                      </button>
                    </div>
                  </div>

                  <div v-if="sessionData.truncated" class="adm-alert feedback-trunc-alert">
                    <span>{{ t('内容过长，部分字段已安全截断') }}</span>
                  </div>

                  <div class="feedback-turns">
                    <article v-for="turn in activeSessionTurns" :key="turn.turn" class="feedback-turn-card">
                      <header class="feedback-turn-head">
                        <strong>{{ t('轮次') }} #{{ turn.turn }}</strong>
                        <span class="adm-badge" :class="turnStatusClass(turn.status)">
                          {{ turnStatusLabel(turn.status) }}
                        </span>
                      </header>

                      <div v-if="turn.userPrompt" class="feedback-turn-block prompt">
                        <span class="feedback-turn-label">{{ t('用户提示词') }}</span>
                        <p>{{ turn.userPrompt }}</p>
                      </div>

                      <div v-for="(notice, nIdx) in turn.notices" :key="nIdx" class="feedback-turn-block notice">
                        <span class="feedback-turn-label">{{ t('系统通知') }}</span>
                        <p>{{ notice }}</p>
                      </div>

                      <div v-if="turn.retries.length" class="feedback-turn-block warn">
                        <span class="feedback-turn-label">{{ t('重试记录') }} ({{ turn.retries.length }})</span>
                        <div v-for="(retry, rIdx) in turn.retries" :key="rIdx" class="feedback-session-err-line">
                          <strong v-if="retry.code" class="adm-mono">[{{ retry.code }}]</strong>
                          <span>{{ retry.message }}</span>
                        </div>
                      </div>

                      <div v-if="turn.errors.length" class="feedback-turn-block danger">
                        <span class="feedback-turn-label">{{ t('异常详情') }} ({{ turn.errors.length }})</span>
                        <div v-for="(err, eIdx) in turn.errors" :key="eIdx" class="feedback-session-err-item">
                          <div class="feedback-session-err-line">
                            <strong v-if="err.code" class="adm-mono">[{{ err.code }}]</strong>
                            <span>{{ err.message }}</span>
                          </div>
                          <pre v-if="err.detail" class="feedback-pre">{{ err.detail }}</pre>
                        </div>
                      </div>

                      <div v-if="turn.assistantMessages.length" class="feedback-turn-block assistant">
                        <span class="feedback-turn-label">{{ t('模型回复') }}</span>
                        <div v-for="(msg, mIdx) in turn.assistantMessages" :key="mIdx" class="feedback-assistant-step">
                          <div class="feedback-step-meta adm-mono">
                            <span>Step {{ msg.step }}</span>
                            <span v-if="msg.model">{{ [msg.provider, msg.model].filter(Boolean).join(' / ') }}</span>
                          </div>
                          <details v-if="msg.reasoning" class="feedback-collapsible">
                            <summary>{{ t('查看思考过程') }}</summary>
                            <pre class="feedback-pre">{{ msg.reasoning }}</pre>
                          </details>
                          <p v-if="msg.text" class="feedback-assistant-text">{{ msg.text }}</p>
                        </div>
                      </div>

                      <div v-if="turn.toolCalls.length" class="feedback-turn-block tools">
                        <span class="feedback-turn-label">{{ t('工具调用') }} ({{ turn.toolCalls.length }})</span>
                        <details
                          v-for="(call, cIdx) in turn.toolCalls"
                          :key="call.callId || cIdx"
                          class="feedback-tool-card"
                          :class="{ 'is-error': isToolCallError(call) }"
                          :open="isToolCallError(call)"
                        >
                          <summary class="feedback-tool-summary">
                            <span class="adm-mono">{{ call.name || 'tool' }}</span>
                            <span class="adm-badge" :class="isToolCallError(call) ? 'adm-badge-danger' : 'adm-badge-success'">
                              {{ t(isToolCallError(call) ? '失败' : '成功') }}
                            </span>
                            <span v-if="call.errorMessage" class="feedback-tool-err-inline">{{ call.errorMessage }}</span>
                          </summary>
                          <div class="feedback-tool-body">
                            <div v-if="call.arguments">
                              <h5>{{ t('调用入参') }}</h5>
                              <pre class="feedback-pre">{{ formatPrettyJson(call.arguments) }}</pre>
                            </div>
                            <div v-if="call.output">
                              <h5>{{ t('执行结果') }}</h5>
                              <pre class="feedback-pre">{{ call.output }}</pre>
                            </div>
                          </div>
                        </details>
                      </div>
                    </article>
                  </div>
                </template>
              </div>

              <!-- Tab 3: Raw Files & Screenshots -->
              <div v-else class="feedback-tab-panel">
                <div class="feedback-files-section">
                  <h3>{{ t('原始描述') }}</h3>
                  <p class="feedback-description">{{ detail.entry.content }}</p>
                </div>

                <div class="feedback-files-section">
                  <h3>{{ t('截图附件') }} ({{ resolvedImages.length }})</h3>
                  <div v-if="resolvedImages.length" class="feedback-images-grid">
                    <div v-for="(image, index) in resolvedImages" :key="index" class="feedback-image-card">
                      <button type="button" class="feedback-image-preview-btn" @click="openLightbox(image, index)">
                        <img :src="image" :alt="`${t('截图附件')} ${index + 1}`" />
                        <span class="feedback-zoom-hint"><ZoomIn :size="14" />{{ t('放大查看') }}</span>
                      </button>
                      <div class="feedback-image-foot">
                        <span>#{{ index + 1 }}</span>
                        <a
                          :href="image"
                          :download="`feedback-${detail.entry.id}-${index + 1}.${imageExtension(image)}`"
                          class="adm-link-btn"
                        >
                          <Download :size="13" />
                          <span>{{ t('下载') }}</span>
                        </a>
                      </div>
                    </div>
                  </div>
                  <p v-else class="feedback-muted-note">{{ t('暂无截图附件') }}</p>
                </div>

                <div class="feedback-files-section">
                  <h3>{{ t('压缩包文件') }} ({{ detail.entries?.length ?? 0 }})</h3>
                  <div v-if="detail.entries?.length" class="feedback-archive-explorer">
                    <div class="feedback-file-tree">
                      <button
                        v-for="item in detail.entries"
                        :key="item.path"
                        type="button"
                        class="feedback-file-item"
                        :class="{ active: selectedEntryPath === item.path, crash: item.category === 'crash' }"
                        @click="openArchiveEntry(item.path, 0)"
                      >
                        <FileText :size="14" />
                        <span class="feedback-file-path adm-mono">{{ item.path }}</span>
                        <small class="adm-mono">
                          {{ formatByteSize(item.bytes) }}
                          <template v-if="item.lines >= 0"> · {{ t('{count} 行', { count: item.lines }) }}</template>
                        </small>
                      </button>
                    </div>

                    <div class="feedback-file-viewer">
                      <div v-if="!selectedEntryPath" class="feedback-muted-note">
                        {{ t('选择左侧文件在线预览') }}
                      </div>
                      <div v-else-if="entryBusy" class="feedback-loading-text" role="status">{{ t('加载中…') }}</div>
                      <div v-else-if="entryError" class="adm-alert error" role="alert">
                        <span>{{ entryError }}</span>
                        <button type="button" class="adm-btn adm-btn-sm" @click="openArchiveEntry(selectedEntryPath, entryOffset)">
                          {{ t('重试') }}
                        </button>
                      </div>
                      <template v-else-if="entryContent">
                        <div class="feedback-file-viewer-head">
                          <strong class="adm-mono">{{ entryContent.path }}</strong>
                          <div class="feedback-file-viewer-pager">
                            <span class="adm-mono">
                              {{ t('第 {start}-{end} 行 / 共 {total} 行', {
                                start: entryContent.totalLines === 0 ? 0 : entryContent.offset + 1,
                                end: entryContent.offset + entryContent.lines.length,
                                total: entryContent.totalLines,
                              }) }}
                            </span>
                            <button
                              type="button"
                              class="adm-btn adm-btn-sm"
                              :disabled="entryOffset <= 0"
                              @click="openArchiveEntry(selectedEntryPath, Math.max(0, entryOffset - entryLimit))"
                            >
                              {{ t('上一页') }}
                            </button>
                            <button
                              type="button"
                              class="adm-btn adm-btn-sm"
                              :disabled="!entryContent.hasMore"
                              @click="openArchiveEntry(selectedEntryPath, entryOffset + entryLimit)"
                            >
                              {{ t('下一页') }}
                            </button>
                          </div>
                        </div>
                        <pre class="feedback-file-code"><code><span
                          v-for="(line, lIdx) in entryContent.lines"
                          :key="lIdx"
                          class="feedback-code-line"
                        ><em class="feedback-line-no">{{ entryContent.offset + lIdx + 1 }}</em>{{ line }}</span></code></pre>
                      </template>
                    </div>
                  </div>
                  <p v-else class="feedback-muted-note">{{ t('暂无压缩包文件') }}</p>
                </div>
              </div>
            </div>
          </template>

          <!-- Feature Request Detail View -->
          <template v-else-if="detail">
            <div v-if="detail.appVersion || detail.platform || detail.contact" class="feedback-meta-grid">
              <div v-if="detail.appVersion || detail.platform" class="feedback-meta-box">
                <span>{{ t('客户端环境') }}</span>
                <strong>{{ [formatVersionDisplay(detail.appVersion), formatPlatformDisplay(detail.platform)].filter(v => v !== '—').join(' / ') }}</strong>
              </div>
              <div v-if="detail.contact" class="feedback-meta-box">
                <span>{{ t('联系方式') }}</span>
                <strong>{{ detail.contact }}</strong>
              </div>
            </div>

            <div class="feedback-section">
              <h3>{{ t('描述') }}</h3>
              <p class="feedback-description">{{ detail.entry.content }}</p>
            </div>

            <div v-if="detail.solution" class="feedback-section">
              <h3>{{ t('期望的解决方案') }}</h3>
              <p class="feedback-description">{{ detail.solution }}</p>
            </div>
          </template>

          <p v-else-if="!detailError" class="feedback-loading-text" role="status">{{ t('加载中…') }}</p>
        </div>

        <!-- Lightbox Modal inside dialog top-layer -->
        <div v-if="lightboxUrl" class="feedback-lightbox" role="dialog" :aria-label="t('截图预览')" @click.self="closeLightbox">
          <div class="feedback-lightbox-inner">
            <div class="feedback-lightbox-bar">
              <strong>{{ lightboxTitle }}</strong>
              <div class="feedback-lightbox-actions">
                <a :href="lightboxUrl" :download="`feedback-screenshot.${imageExtension(lightboxUrl)}`" class="adm-btn adm-btn-sm">
                  <Download :size="14" />
                  <span>{{ t('下载') }}</span>
                </a>
                <button type="button" class="adm-btn adm-btn-sm" @click="closeLightbox">
                  <X :size="14" />
                  <span>{{ t('关闭') }}</span>
                </button>
              </div>
            </div>
            <img :src="lightboxUrl" :alt="lightboxTitle" class="feedback-lightbox-img" />
          </div>
        </div>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.feedback-toolbar {
  gap: 8px;
}

.feedback-version-input {
  width: 148px;
}

.feedback-toggle-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 11px;
  border-radius: var(--adm-radius-sm);
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-2);
  font-size: 12.5px;
  font-weight: 550;
  cursor: pointer;
  user-select: none;
}

.feedback-toggle-chip input {
  margin: 0;
  accent-color: var(--adm-primary);
}

.feedback-toggle-chip.active {
  background: var(--adm-primary-soft);
  border-color: var(--adm-primary-border);
  color: var(--adm-primary-hover);
}

.feedback-toggle-chip.danger.active {
  background: var(--adm-danger-bg);
  border-color: var(--adm-danger-border);
  color: var(--adm-danger-fg);
}

.feedback-id-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 6px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface-subtle);
  color: var(--adm-ink-2);
  font-size: 12px;
  cursor: pointer;
}

.feedback-id-chip:hover {
  border-color: var(--adm-primary-border);
  color: var(--adm-primary);
}

.feedback-summary {
  min-width: 200px;
  max-width: 380px;
  overflow-wrap: anywhere;
  line-height: 1.5;
}

.feedback-env-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.feedback-env-cell small {
  color: var(--adm-ink-3);
  font-size: 11.5px;
}

.feedback-diag-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.feedback-nowrap {
  white-space: nowrap;
}

.feedback-muted {
  color: var(--adm-ink-3);
}

.feedback-time {
  color: var(--adm-ink-3);
  font-variant-numeric: tabular-nums;
  font-size: 13px;
}

/* Wide / Fullscreen Drawer */
.feedback-drawer.is-wide {
  width: min(1160px, 96vw);
}

.feedback-drawer.is-fullscreen {
  width: 100vw;
  border-left: 0;
}

.feedback-drawer-head {
  flex-wrap: wrap;
  gap: 12px;
}

.feedback-drawer-head-left {
  min-width: 0;
}

.feedback-drawer-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.feedback-drawer-sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.feedback-drawer-head-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.feedback-head-select {
  height: 32px;
  font-size: 12.5px;
}

.feedback-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.feedback-issue-banner {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
}

.feedback-banner-label {
  display: block;
  font-size: 11.5px;
  font-weight: 620;
  color: var(--adm-ink-3);
  margin-bottom: 4px;
}

.feedback-banner-text {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.55;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

/* Dual Summary Cards */
.feedback-summary-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.feedback-panel {
  border: 1px solid var(--adm-border);
  border-radius: 10px;
  background: var(--adm-surface);
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.feedback-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.feedback-panel-head h3 {
  margin: 0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13.5px;
  font-weight: 660;
  color: var(--adm-ink);
}

.feedback-kv-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
  margin: 0;
}

.feedback-kv-grid dt {
  font-size: 11.5px;
  color: var(--adm-ink-3);
  margin-bottom: 2px;
}

.feedback-kv-grid dd {
  margin: 0;
  font-size: 12.5px;
  color: var(--adm-ink);
  word-break: break-word;
}

.feedback-inline-copy {
  margin-left: 6px;
  border: 0;
  background: transparent;
  padding: 0;
  color: var(--adm-primary);
  font-size: 11.5px;
  cursor: pointer;
}

.feedback-inline-badges {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}

.feedback-mcp-errors {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--adm-danger-bg);
  border: 1px solid var(--adm-danger-border);
  font-size: 12px;
  color: var(--adm-danger-fg);
}

.feedback-mcp-err-row {
  display: flex;
  gap: 8px;
  overflow-wrap: anywhere;
}

.feedback-log-error-box {
  padding: 8px 12px;
  font-size: 12.5px;
}

.feedback-error-kpis {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.feedback-mini-kpi {
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--adm-border-subtle);
  background: var(--adm-canvas);
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.feedback-mini-kpi span {
  font-size: 11.5px;
  color: var(--adm-ink-3);
  font-weight: 600;
}

.feedback-mini-kpi strong {
  font-size: 18px;
  font-variant-numeric: tabular-nums;
}

.feedback-mini-kpi.danger {
  background: var(--adm-danger-bg);
  border-color: var(--adm-danger-border);
  color: var(--adm-danger-fg);
}

.feedback-mini-kpi.warn {
  background: var(--adm-warn-bg);
  border-color: var(--adm-warn-border);
  color: var(--adm-warn-fg);
}

.feedback-crash-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.feedback-clickable-badge {
  cursor: pointer;
}

.feedback-top-errors-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.feedback-top-errors-head span {
  color: var(--adm-ink-3);
  font-size: 11.5px;
}

.feedback-top-errors-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 210px;
  overflow-y: auto;
}

.feedback-top-error-item {
  width: 100%;
  text-align: left;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--adm-border-subtle);
  background: var(--adm-canvas);
  cursor: pointer;
  transition: border-color 0.14s ease, background 0.14s ease;
}

.feedback-top-error-item:hover {
  border-color: var(--adm-danger-border);
  background: var(--adm-danger-bg);
}

.feedback-top-error-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 4px;
}

.feedback-proc-tag {
  font-size: 11.5px;
  color: var(--adm-ink-2);
}

.feedback-event-tag {
  font-size: 11.5px;
  color: var(--adm-primary-hover);
}

.feedback-top-error-ts {
  margin-inline-start: auto;
  font-size: 11px;
  color: var(--adm-ink-3);
}

.feedback-top-error-msg {
  margin: 0;
  font-size: 12px;
  color: var(--adm-ink);
  overflow-wrap: anywhere;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.feedback-muted-note {
  margin: 0;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

/* Tabs */
.feedback-tabs-shell {
  border: 1px solid var(--adm-border);
  border-radius: 10px;
  background: var(--adm-surface);
  overflow: hidden;
}

.feedback-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  padding: 8px 12px 0;
  background: var(--adm-canvas);
  border-bottom: 1px solid var(--adm-border);
}

.feedback-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border: 1px solid transparent;
  border-bottom: 0;
  border-radius: 8px 8px 0 0;
  background: transparent;
  color: var(--adm-ink-2);
  font-size: 13px;
  font-weight: 560;
  cursor: pointer;
  margin-bottom: -1px;
}

.feedback-tab.active {
  background: var(--adm-surface);
  border-color: var(--adm-border);
  color: var(--adm-primary);
}

.feedback-tab-panel {
  padding: 14px 16px;
}

/* Log Timeline */
.feedback-timeline-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.feedback-level-chips {
  display: inline-flex;
  gap: 4px;
}

.feedback-level-chip {
  height: 32px;
  padding: 0 10px;
  border-radius: 6px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-2);
  font-size: 11.5px;
  font-weight: 650;
  cursor: pointer;
}

.feedback-level-chip.lvl-error.active {
  background: var(--adm-danger-bg);
  border-color: var(--adm-danger-border);
  color: var(--adm-danger-fg);
}

.feedback-level-chip.lvl-warn.active {
  background: var(--adm-warn-bg);
  border-color: var(--adm-warn-border);
  color: var(--adm-warn-fg);
}

.feedback-level-chip.lvl-info.active {
  background: var(--adm-primary-soft);
  border-color: var(--adm-primary-border);
  color: var(--adm-primary-hover);
}

.feedback-level-chip.lvl-debug.active {
  background: var(--adm-surface-subtle);
  border-color: #94a3b8;
  color: var(--adm-ink);
}

.feedback-timeline-search {
  flex: 1 1 200px;
  max-width: none;
  height: 36px;
}

.feedback-timeline-list {
  border: 1px solid var(--adm-border);
  border-radius: 8px;
  overflow: hidden;
}

.feedback-timeline-header {
  display: grid;
  grid-template-columns: 152px 68px 156px minmax(0, 1fr);
  gap: 8px;
  padding: 8px 12px;
  background: var(--adm-canvas);
  border-bottom: 1px solid var(--adm-border);
  font-size: 11.5px;
  font-weight: 620;
  color: var(--adm-ink-3);
}

.feedback-log-entry {
  border-bottom: 1px solid var(--adm-border-subtle);
}

.feedback-log-entry:last-of-type {
  border-bottom: 0;
}

.feedback-log-entry.lvl-error > .feedback-log-row {
  background: #fffafa;
}

.feedback-log-row {
  width: 100%;
  display: grid;
  grid-template-columns: 152px 68px 156px minmax(0, 1fr);
  gap: 8px;
  align-items: start;
  padding: 7px 12px;
  border: 0;
  background: transparent;
  text-align: left;
  font-size: 12.5px;
  cursor: pointer;
}

.feedback-log-row:hover {
  background: var(--adm-surface-hover);
}

.feedback-log-ts {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--adm-ink-3);
  font-size: 11.5px;
  white-space: nowrap;
}

.feedback-log-lvl {
  display: inline-flex;
  justify-content: center;
  padding: 1px 6px;
  border-radius: 4px;
  font-size: 10.5px;
  font-weight: 700;
  width: fit-content;
}

.feedback-log-lvl.lvl-error { background: var(--adm-danger-bg); color: var(--adm-danger-fg); }
.feedback-log-lvl.lvl-warn { background: var(--adm-warn-bg); color: var(--adm-warn-fg); }
.feedback-log-lvl.lvl-info { background: var(--adm-primary-soft); color: var(--adm-primary-hover); }
.feedback-log-lvl.lvl-debug { background: var(--adm-surface-subtle); color: var(--adm-ink-3); }

.feedback-log-mod {
  font-size: 11.5px;
  color: var(--adm-ink-2);
  overflow-wrap: anywhere;
}

.feedback-log-msg {
  color: var(--adm-ink);
  overflow-wrap: anywhere;
  line-height: 1.45;
}

.feedback-log-event {
  margin-right: 6px;
  color: var(--adm-primary-hover);
  font-size: 11.5px;
}

.feedback-log-dur {
  margin-left: 6px;
  font-style: normal;
  font-size: 11px;
  color: var(--adm-ink-3);
}

.feedback-log-detail {
  padding: 10px 14px 12px 28px;
  background: var(--adm-canvas);
  border-top: 1px dashed var(--adm-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.feedback-log-meta-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.feedback-log-block h4 {
  margin: 0 0 4px;
  font-size: 11.5px;
  font-weight: 640;
  color: var(--adm-ink-2);
}

.feedback-log-block.error h4 {
  color: var(--adm-danger-fg);
}

.feedback-pre {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-family: var(--font-mono);
  font-size: 11.5px;
  line-height: 1.5;
  overflow-x: auto;
  max-height: 320px;
  white-space: pre-wrap;
  word-break: break-word;
}

.feedback-sub-pager {
  border-radius: 0;
}

.feedback-pagesize-select {
  height: 32px;
  font-size: 12px;
}

/* Session Transcript */
.feedback-session-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.feedback-session-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 12px;
  color: var(--adm-ink-2);
}

.feedback-subagent-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.feedback-trunc-alert {
  margin-bottom: 12px;
}

.feedback-turns {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.feedback-turn-card {
  border: 1px solid var(--adm-border);
  border-radius: 9px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.feedback-turn-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.feedback-turn-block {
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
}

.feedback-turn-block.prompt {
  background: var(--adm-primary-soft);
  border-color: var(--adm-primary-border);
}

.feedback-turn-block.warn {
  background: var(--adm-warn-bg);
  border-color: var(--adm-warn-border);
}

.feedback-turn-block.danger {
  background: var(--adm-danger-bg);
  border-color: var(--adm-danger-border);
}

.feedback-turn-label {
  display: block;
  font-size: 11.5px;
  font-weight: 650;
  color: var(--adm-ink-2);
  margin-bottom: 4px;
}

.feedback-turn-block p {
  margin: 0;
  font-size: 13px;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.feedback-assistant-step + .feedback-assistant-step {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--adm-border);
}

.feedback-step-meta {
  display: flex;
  gap: 10px;
  font-size: 11.5px;
  color: var(--adm-ink-3);
  margin-bottom: 4px;
}

.feedback-collapsible summary {
  font-size: 12px;
  color: var(--adm-primary);
  cursor: pointer;
  margin-bottom: 6px;
}

.feedback-tool-card {
  border: 1px solid var(--adm-border);
  border-radius: 7px;
  background: var(--adm-surface);
  padding: 8px 10px;
}

.feedback-tool-card + .feedback-tool-card {
  margin-top: 6px;
}

.feedback-tool-card.is-error {
  border-color: var(--adm-danger-border);
}

.feedback-tool-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  cursor: pointer;
  font-size: 12.5px;
}

.feedback-tool-err-inline {
  color: var(--adm-danger-fg);
  font-size: 12px;
  overflow-wrap: anywhere;
}

.feedback-tool-body {
  margin-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.feedback-tool-body h5 {
  margin: 0 0 4px;
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.feedback-session-err-line {
  display: flex;
  gap: 6px;
  font-size: 12.5px;
}

/* Raw Files & Screenshots */
.feedback-files-section + .feedback-files-section {
  margin-top: 18px;
}

.feedback-files-section h3 {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 650;
  color: var(--adm-ink-2);
}

.feedback-images-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 10px;
}

.feedback-image-card {
  border: 1px solid var(--adm-border);
  border-radius: 9px;
  overflow: hidden;
  background: var(--adm-canvas);
}

.feedback-image-preview-btn {
  position: relative;
  display: block;
  width: 100%;
  border: 0;
  padding: 0;
  background: #ffffff;
  cursor: zoom-in;
}

.feedback-image-preview-btn img {
  display: block;
  width: 100%;
  height: 132px;
  object-fit: contain;
}

.feedback-zoom-hint {
  position: absolute;
  right: 6px;
  bottom: 6px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.72);
  color: #ffffff;
  font-size: 11px;
}

.feedback-image-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 10px;
  border-top: 1px solid var(--adm-border-subtle);
  font-size: 12px;
  color: var(--adm-ink-3);
}

.feedback-archive-explorer {
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr);
  gap: 12px;
  min-height: 340px;
}

.feedback-file-tree {
  border: 1px solid var(--adm-border);
  border-radius: 8px;
  background: var(--adm-canvas);
  padding: 6px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 480px;
  overflow-y: auto;
}

.feedback-file-item {
  width: 100%;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 7px 9px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.feedback-file-item:hover {
  background: var(--adm-surface);
}

.feedback-file-item.active {
  background: var(--adm-primary-soft);
  border-color: var(--adm-primary-border);
  color: var(--adm-primary-hover);
}

.feedback-file-item.crash {
  color: var(--adm-danger-fg);
}

.feedback-file-path {
  font-size: 12px;
  word-break: break-all;
}

.feedback-file-item small {
  font-size: 11px;
  color: var(--adm-ink-3);
}

.feedback-file-viewer {
  border: 1px solid var(--adm-border);
  border-radius: 8px;
  background: var(--adm-surface);
  overflow: hidden;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.feedback-file-viewer-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  background: var(--adm-canvas);
  border-bottom: 1px solid var(--adm-border);
  font-size: 12px;
}

.feedback-file-viewer-pager {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.feedback-file-code {
  margin: 0;
  padding: 10px 12px;
  background: #0f172a;
  color: #e2e8f0;
  font-family: var(--font-mono);
  font-size: 11.5px;
  line-height: 1.55;
  overflow: auto;
  max-height: 430px;
}

.feedback-code-line {
  display: block;
  white-space: pre;
}

.feedback-line-no {
  display: inline-block;
  min-width: 44px;
  padding-right: 12px;
  text-align: right;
  font-style: normal;
  color: #64748b;
  user-select: none;
}

/* Lightbox */
.feedback-lightbox {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgba(15, 23, 42, 0.76);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.feedback-lightbox-inner {
  max-width: 92vw;
  max-height: 92vh;
  background: var(--adm-surface);
  border-radius: 12px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.feedback-lightbox-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--adm-border);
}

.feedback-lightbox-actions {
  display: flex;
  gap: 8px;
}

.feedback-lightbox-img {
  display: block;
  max-width: 90vw;
  max-height: calc(90vh - 54px);
  object-fit: contain;
  background: #0f172a;
}

/* Feature request detail styles */
.feedback-meta-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.feedback-meta-box {
  padding: 10px 12px;
  border-radius: 9px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
}

.feedback-meta-box span {
  display: block;
  font-size: 11.5px;
  color: var(--adm-ink-3);
  margin-bottom: 2px;
}

.feedback-meta-box strong {
  font-size: 13px;
  word-break: break-word;
}

.feedback-section + .feedback-section {
  margin-top: 14px;
}

.feedback-section h3 {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 650;
  color: var(--adm-ink-2);
}

.feedback-description {
  margin: 0;
  padding: 12px 14px;
  border-radius: 9px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.6;
  font-size: 13.5px;
}

.feedback-loading-text {
  text-align: center;
  color: var(--adm-ink-3);
  padding: 32px 0;
}

@media (max-width: 960px) {
  .feedback-summary-grid,
  .feedback-archive-explorer {
    grid-template-columns: minmax(0, 1fr);
  }
  .feedback-timeline-header,
  .feedback-log-row {
    grid-template-columns: 110px 58px 110px minmax(0, 1fr);
  }
}
</style>
