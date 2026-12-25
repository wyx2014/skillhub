<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { AlertTriangle, Check, Copy, Download, Image as ImageIcon, Inbox, RefreshCw, Search, X, ZoomIn } from 'lucide-vue-next'
import AdminFilterActions from '../../components/AdminFilterActions.vue'
import AdminPager from '../../components/AdminPager.vue'
import AdminPopover from '../../components/AdminPopover.vue'
import { apiUrl } from '../../lib/api-url'
import { logout, token } from '../../lib/auth'
import { locale, t } from '../../lib/i18n'
import {
  extractEnvironmentDigest, formatByteSize, formatDurationMs, formatLogTimestamp, formatPlatformDisplay,
  formatVersionDisplay, isSameFeedbackDetail, normalizeLogStatus, resolveFeedbackImages,
  serverEventBadgeClass, serverEventCategoryLabel, shortFeedbackId, shortRequestId,
  type FeedbackDetail, type FeedbackStatus, type FeedbackSummary, type ResolvedFeedbackImage,
} from '../../lib/feedback-diagnostics'
import { useRouter } from 'vue-router'

const props = defineProps<{ type: 'issue' | 'feature' }>()
const router = useRouter()
const statuses: Record<FeedbackStatus, string> = { new: '待处理', in_progress: '处理中', closed: '已结单' }

const isIssueView = computed(() => props.type === 'issue')
const heading = computed(() => t(isIssueView.value ? '问题上报' : '产品需求'))
const subtitle = computed(() => t(isIssueView.value
  ? '查看并跟进用户通过 TP Cowork 上报的异常问题与诊断日志'
  : '收集并管理用户提交的产品功能建议与优化方案'))

const rows = ref<FeedbackSummary[]>([])
const total = ref(0), page = ref(1), search = ref(''), appliedSearch = ref(''), status = ref('')
const platformFilter = ref(''), versionFilter = ref(''), appliedVersion = ref('')
const hasLogsOnly = ref(false), hasErrorsOnly = ref(false)
const busy = ref(false), saving = ref(false), downloading = ref(false)
const loadError = ref(''), detailError = ref(''), copiedId = ref('')
const detail = ref<FeedbackDetail>(), selected = ref<string>(), selectedStatus = ref<FeedbackStatus>('new')
const dialog = ref<HTMLDialogElement>()
const resolvedImages = ref<ResolvedFeedbackImage[]>([])
const createdBlobUrls: string[] = []
const lightboxUrl = ref<string | null>(null), lightboxTitle = ref('')
let listRequest: AbortController | undefined, detailRequest: AbortController | undefined
let copyTimer: ReturnType<typeof setTimeout> | undefined

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / 20)))
const hasActiveFilters = computed(() => Boolean(appliedSearch.value || status.value || platformFilter.value || appliedVersion.value || hasLogsOnly.value || hasErrorsOnly.value))
const envDigest = computed(() => (detail.value ? extractEnvironmentDigest(detail.value) : null))
const effectiveLogStatus = computed(() => (detail.value ? normalizeLogStatus(detail.value.logStatus, detail.value.hasLogs) : 'not_requested'))
const isTruncated = computed(() => Boolean(detail.value && (detail.value.truncated || (detail.value.omittedLines ?? 0) > 0)))
const serverEvents = computed(() => detail.value?.serverEvents ?? [])

const statusBadgeClass = (value: FeedbackStatus) => value === 'in_progress' ? 'adm-badge-warn' : value === 'closed' ? 'adm-badge-success' : 'adm-badge-info'
const date = (timestamp: number) => new Date(timestamp).toLocaleString(locale.value)

function revokeImageBlobUrls() {
  while (createdBlobUrls.length > 0) { const url = createdBlobUrls.pop(); if (url) URL.revokeObjectURL(url) }
}

async function copyText(text: string | null | undefined, key: string) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    copiedId.value = key
    if (copyTimer) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copiedId.value = '' }, 1600)
  } catch { /* clipboard may be blocked on non-HTTPS origins */ }
}

async function authorizedRawFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const headers: Record<string, string> = { Authorization: `Bearer ${token.value ?? ''}` }
  if (typeof init.body === 'string') headers['Content-Type'] = 'application/json'
  const response = await fetch(apiUrl(url), { ...init, headers })
  if (response.status === 401) { logout(); void router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } }) }
  else if (response.status === 403) void router.replace({ name: 'home' })
  if (!response.ok) throw new Error('feedback request failed')
  return response
}

const authorizedFetch = (path: string, init: RequestInit = {}) => authorizedRawFetch('/tpcoworkapi/admin/feedback' + path, init)

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const body = await (await authorizedFetch(path, init)).json() as { code: number; data: T }
  if (body.code !== 200) throw new Error('feedback request failed')
  return body.data
}

async function load() {
  listRequest?.abort()
  const active = listRequest = new AbortController()
  busy.value = true; loadError.value = ''
  try {
    const query = new URLSearchParams({ type: props.type, page: String(page.value), search: appliedSearch.value, status: status.value })
    if (isIssueView.value) {
      if (platformFilter.value) query.set('platform', platformFilter.value)
      if (appliedVersion.value) query.set('version', appliedVersion.value)
      if (hasLogsOnly.value) query.set('hasLogs', 'true')
      if (hasErrorsOnly.value) query.set('hasErrors', 'true')
    }
    const result = await request<{ items: FeedbackSummary[]; total: number }>('?' + query, { signal: active.signal })
    if (active.signal.aborted) return
    rows.value = result.items; total.value = result.total
    const lastPage = Math.max(1, Math.ceil(total.value / 20))
    if (page.value > lastPage) { page.value = lastPage; await load() }
  } catch {
    if (!active.signal.aborted) loadError.value = t('加载失败，请重试')
  } finally {
    if (!active.signal.aborted) busy.value = false
  }
}

function filter() { page.value = 1; appliedSearch.value = search.value.trim(); appliedVersion.value = versionFilter.value.trim(); void load() }

function resetListFilters() {
  search.value = ''; appliedSearch.value = ''; status.value = ''; platformFilter.value = ''
  versionFilter.value = ''; appliedVersion.value = ''; hasLogsOnly.value = false; hasErrorsOnly.value = false; page.value = 1
  void load()
}

async function resolveImagesForDetail(entry: FeedbackDetail, signal: AbortSignal) {
  revokeImageBlobUrls()
  const resolved = await resolveFeedbackImages(entry, {
    fetchProtectedBlob: async (url, reqSignal) => (await authorizedRawFetch(url, { signal: reqSignal })).blob(),
    createObjectUrl: blob => URL.createObjectURL(blob),
    revokeObjectUrl: url => URL.revokeObjectURL(url),
    isCurrentDetail: () => isSameFeedbackDetail(detail.value, entry),
    signal,
  })
  if (!resolved) return
  if (signal.aborted || !isSameFeedbackDetail(detail.value, entry)) {
    for (const url of resolved.blobUrls) URL.revokeObjectURL(url)
    return
  }
  createdBlobUrls.push(...resolved.blobUrls)
  resolvedImages.value = resolved.images
}

async function openEntry(id: string) {
  detailRequest?.abort(); revokeImageBlobUrls(); resolvedImages.value = []; lightboxUrl.value = null
  const active = detailRequest = new AbortController()
  detail.value = undefined; detailError.value = ''; selected.value = id
  if (dialog.value && !dialog.value.open) dialog.value.showModal()
  try {
    const result = await request<FeedbackDetail>('/' + encodeURIComponent(id), { signal: active.signal })
    if (active.signal.aborted) return
    detail.value = result; selectedStatus.value = result.entry.status
    void resolveImagesForDetail(result, active.signal)
  } catch {
    if (!active.signal.aborted) detailError.value = t('加载失败，请重试')
  }
}

function closeEntry() {
  detailRequest?.abort(); revokeImageBlobUrls(); resolvedImages.value = []; lightboxUrl.value = null
  dialog.value?.close(); selected.value = undefined; detail.value = undefined
}

async function saveStatus() {
  const entry = detail.value
  if (!entry || saving.value) return
  const id = entry.entry.id
  saving.value = true; detailError.value = ''
  try {
    const next = selectedStatus.value
    await request('/' + encodeURIComponent(id) + '/status', { method: 'PUT', body: JSON.stringify({ status: next }) })
    if (isSameFeedbackDetail(detail.value, id)) detail.value = { ...detail.value, entry: { ...detail.value.entry, status: next } }
    rows.value = rows.value.map(row => row.id === id ? { ...row, status: next } : row)
  } catch {
    if (isSameFeedbackDetail(detail.value, id)) detailError.value = t('保存失败，请重试')
  } finally { saving.value = false }
}

async function downloadLogs() {
  const entry = detail.value
  if (!entry || downloading.value) return
  const id = entry.entry.id
  downloading.value = true; detailError.value = ''
  try {
    const blob = await (await authorizedFetch('/' + encodeURIComponent(id) + '/logs')).blob()
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url; link.download = `feedback-${id}-logs.zip`; link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch {
    if (isSameFeedbackDetail(detail.value, id)) detailError.value = t('下载失败，请稍后重试。')
  } finally { downloading.value = false }
}

function openLightbox(url: string, index: number) { lightboxUrl.value = url; lightboxTitle.value = `${t('截图附件')} ${index + 1}` }
function handleDialogCancel() { if (lightboxUrl.value) { lightboxUrl.value = null; return } closeEntry() }

watch(() => props.type, () => { closeEntry(); resetListFilters() })
onMounted(load)
onBeforeUnmount(() => { listRequest?.abort(); detailRequest?.abort(); revokeImageBlobUrls(); if (copyTimer) clearTimeout(copyTimer) })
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
          <RefreshCw :size="14" :class="{ 'adm-spin': busy }" /><span>{{ t('刷新') }}</span>
        </button>
      </div>
    </header>

    <div class="adm-card">
      <form class="adm-toolbar" @submit.prevent="filter">
        <label class="adm-search">
          <Search :size="15" />
          <input v-model="search" type="search" maxlength="200" :placeholder="t('搜索描述、提交人或工单 ID')" :aria-label="t('搜索描述、提交人或工单 ID')" />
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
          <input v-model="versionFilter" type="text" class="adm-input feedback-version-input" maxlength="64" :placeholder="t('版本筛选，如 0.2.3')" :aria-label="t('版本筛选，如 0.2.3')" />
          <AdminPopover filters :count="Number(hasLogsOnly) + Number(hasErrorsOnly)">
            <label><input v-model="hasLogsOnly" type="checkbox" @change="filter" />{{ t('仅看含日志') }}</label>
            <label><input v-model="hasErrorsOnly" type="checkbox" @change="filter" />{{ t('仅看含报错') }}</label>
          </AdminPopover>
        </template>
        <AdminFilterActions :active="!!(hasActiveFilters || search || versionFilter)" @reset="resetListFilters" />
      </form>

      <div v-if="loadError" class="adm-card-body">
        <div class="adm-alert error" role="alert">
          <span>{{ loadError }}</span>
          <button type="button" class="adm-btn adm-btn-sm" @click="load">{{ t('重试') }}</button>
        </div>
      </div>
      <div v-else-if="busy && !rows.length" class="adm-empty" role="status"><span>{{ t('加载中…') }}</span></div>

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
              <th class="adm-action-cell">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td class="feedback-nowrap">
                <button type="button" class="feedback-id-chip adm-mono" :title="row.id" @click="copyText(row.id, `row-${row.id}`)">
                  <span>{{ shortFeedbackId(row.id) }}</span>
                  <Check v-if="copiedId === `row-${row.id}`" :size="12" /><Copy v-else :size="12" />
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
                  <span v-if="row.hasLogs" class="adm-badge adm-badge-info">{{ formatByteSize(row.logSizeBytes) }}</span>
                  <span v-else-if="row.logStatus === 'failed'" class="adm-badge adm-badge-danger" :title="row.logError || ''">{{ t('采集失败') }}</span>
                  <span v-else-if="row.logStatus === 'pending'" class="adm-badge adm-badge-warn">{{ t('上传中') }}</span>
                  <span v-else class="adm-badge">{{ t('无日志') }}</span>
                  <span v-if="(row.errorCount ?? 0) > 0" class="adm-badge adm-badge-danger">ERROR {{ row.errorCount }}</span>
                  <span v-if="row.hasSessionLog" class="adm-badge adm-badge-success">{{ t('含会话') }}</span>
                </div>
              </td>
              <td v-if="isIssueView" class="feedback-nowrap">
                <span v-if="(row.imageCount ?? 0) > 0" class="adm-badge"><ImageIcon :size="12" />{{ row.imageCount }}</span>
                <span v-else class="feedback-muted">—</span>
              </td>
              <td class="feedback-nowrap">{{ row.username || '—' }}</td>
              <td class="feedback-nowrap feedback-time">{{ date(row.createdAt) }}</td>
              <td class="feedback-nowrap">
                <span class="adm-badge" :class="statusBadgeClass(row.status)"><span class="adm-dot" aria-hidden="true" />{{ t(statuses[row.status]) }}</span>
              </td>
              <td class="adm-action-cell"><button class="adm-link-btn" type="button" @click="openEntry(row.id)">{{ t('查看详情') }}</button></td>
            </tr>
            <tr v-if="!rows.length">
              <td :colspan="isIssueView ? 9 : 7">
                <div class="adm-empty"><span class="adm-empty-icon"><Inbox :size="20" /></span><p>{{ t('暂无记录') }}</p></div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <AdminPager v-if="totalPages > 1" :page="page" :total="total" :total-pages="totalPages"
        :busy="busy" @page="page = $event; load()" />
    </div>

    <dialog ref="dialog" class="adm-drawer feedback-drawer" :aria-label="heading" @cancel.prevent="handleDialogCancel" @click.self="closeEntry">
      <div class="adm-drawer-inner">
        <header class="adm-drawer-head">
          <div>
            <div class="feedback-drawer-title">
              <h2>{{ heading }}</h2>
              <span v-if="detail" class="adm-badge" :class="statusBadgeClass(detail.entry.status)">{{ t(statuses[detail.entry.status]) }}</span>
              <button v-if="detail" type="button" class="feedback-id-chip adm-mono" :title="t('复制工单 ID')" @click="copyText(detail.entry.id, 'detail-id')">
                <span>{{ shortFeedbackId(detail.entry.id) }}</span>
                <Check v-if="copiedId === 'detail-id'" :size="12" /><Copy v-else :size="12" />
              </button>
            </div>
            <p v-if="detail" class="feedback-drawer-sub">{{ detail.entry.username || '—' }} · {{ date(detail.entry.createdAt) }}</p>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeEntry"><X :size="18" /></button>
        </header>

        <div class="adm-drawer-body">
          <div v-if="detailError" class="adm-alert error" role="alert" style="margin-bottom: 16px;">
            <span>{{ detailError }}</span>
            <button v-if="selected" type="button" class="adm-btn adm-btn-sm" @click="openEntry(selected)">{{ t('重试') }}</button>
          </div>

          <template v-if="detail">
            <div v-if="isIssueView" class="feedback-download-bar">
              <template v-if="detail.hasLogs">
                <div class="feedback-download-copy">
                  <div class="feedback-download-meta">
                    <strong>{{ t('诊断日志') }}</strong>
                    <span class="adm-badge adm-badge-info">{{ formatByteSize(detail.logSizeBytes) }}</span>
                    <span v-if="detail.hasSessionLog" class="adm-badge adm-badge-success">{{ t('含会话') }}</span>
                  </div>
                  <p class="feedback-download-hint">{{ t('下载包已自动附带服务端关联异常记录') }}</p>
                </div>
                <button type="button" class="adm-btn adm-btn-primary" :disabled="downloading" @click="downloadLogs">
                  <Download :size="15" /><span>{{ t(downloading ? '正在下载…' : '下载完整诊断日志包（本地查看）') }}</span>
                </button>
              </template>
              <div v-else-if="effectiveLogStatus === 'failed'" class="adm-alert error" style="width: 100%;">
                <span>{{ t('客户端采集失败') }}<template v-if="detail.logError">：{{ detail.logError }}</template></span>
              </div>
              <span v-else class="feedback-muted">{{ effectiveLogStatus === 'pending' ? t('上传中') : t('未附带日志') }}</span>
            </div>

            <div v-if="envDigest" class="feedback-section">
              <h3>{{ t('环境摘要') }}</h3>
              <div class="feedback-meta-grid">
                <div class="feedback-meta-box">
                  <span>{{ t('客户端版本') }}</span>
                  <strong class="adm-mono">{{ formatVersionDisplay(envDigest.appVersion) }}<template v-if="envDigest.dshVersion"> · dsh {{ formatVersionDisplay(envDigest.dshVersion) }}</template></strong>
                </div>
                <div class="feedback-meta-box"><span>{{ t('系统与架构') }}</span><strong>{{ envDigest.osSummary || '—' }}</strong></div>
                <div v-if="envDigest.deviceId" class="feedback-meta-box"><span>{{ t('设备 ID') }}</span><strong class="adm-mono">{{ envDigest.deviceId }}</strong></div>
                <div v-if="envDigest.clientIp" class="feedback-meta-box"><span>{{ t('客户端 IP') }}</span><strong class="adm-mono">{{ envDigest.clientIp }}</strong></div>
                <div v-if="envDigest.hubEnv" class="feedback-meta-box"><span>{{ t('Hub 环境') }}</span><strong>{{ envDigest.hubEnv }}</strong></div>
                <div v-if="envDigest.proxyConfigured !== null" class="feedback-meta-box">
                  <span>{{ t('网络代理') }}</span><strong>{{ envDigest.proxyConfigured ? t('已配置') : t('直连无代理') }}</strong>
                </div>
                <div v-if="envDigest.model || envDigest.fallbackActive || envDigest.serverFallbackEnabled" class="feedback-meta-box">
                  <span>{{ t('模型与兜底') }}</span>
                  <strong>
                    {{ envDigest.model || '—' }}
                    <span v-if="envDigest.fallbackActive" class="adm-badge adm-badge-warn feedback-inline-badge">{{ t('兜底生效') }}</span>
                    <span v-if="envDigest.serverFallbackEnabled" class="adm-badge adm-badge-info feedback-inline-badge">
                      {{ t('服务端兜底开启') }}<template v-if="envDigest.serverFallbackProvider"> ({{ envDigest.serverFallbackProvider }})</template>
                    </span>
                  </strong>
                </div>
                <div v-if="detail.contact" class="feedback-meta-box"><span>{{ t('联系方式') }}</span><strong>{{ detail.contact }}</strong></div>
              </div>
            </div>

            <div v-if="isIssueView && (detail.hasLogs || detail.errorSummary)" class="feedback-section">
              <h3>{{ t('错误摘要') }}</h3>
              <div v-if="detail.errorSummary" class="feedback-diag-badges" style="margin-bottom: 10px;">
                <span class="adm-badge" :class="detail.errorSummary.errorCount > 0 ? 'adm-badge-danger' : ''">ERROR {{ detail.errorSummary.errorCount }}</span>
                <span class="adm-badge" :class="detail.errorSummary.warnCount > 0 ? 'adm-badge-warn' : ''">WARN {{ detail.errorSummary.warnCount }}</span>
                <span v-if="detail.errorSummary.infoCount > 0" class="adm-badge">INFO {{ detail.errorSummary.infoCount }}</span>
                <span v-if="detail.errorSummary.crashCount > 0" class="adm-badge adm-badge-danger">{{ t('崩溃文件') }} {{ detail.errorSummary.crashCount }}</span>
              </div>
              <div v-if="isTruncated" class="feedback-truncation-notice">
                <AlertTriangle :size="15" />
                <div>
                  <strong>{{ t('日志已按时间裁剪（保留最近日志以符合 10 MB 上限）') }}</strong>
                  <p v-if="(detail.omittedLines ?? 0) > 0 || detail.omittedTimeRange">
                    <template v-if="(detail.omittedLines ?? 0) > 0">{{ t('已省略 {count} 行', { count: detail.omittedLines ?? 0 }) }}</template>
                    <template v-if="detail.omittedTimeRange?.from || detail.omittedTimeRange?.to"> · {{ formatLogTimestamp(detail.omittedTimeRange.from) }} ~ {{ formatLogTimestamp(detail.omittedTimeRange.to) }}</template>
                  </p>
                </div>
              </div>
              <div v-if="detail.errorSummary?.crashFiles?.length" class="feedback-diag-badges" style="margin-bottom: 10px;">
                <span v-for="cf in detail.errorSummary.crashFiles" :key="cf" class="adm-badge adm-badge-danger adm-mono">{{ cf }}</span>
              </div>
              <div v-if="detail.errorSummary?.topErrors?.length" class="feedback-top-errors">
                <div v-for="(err, idx) in detail.errorSummary.topErrors" :key="idx" class="feedback-top-error-item">
                  <div class="feedback-top-error-head">
                    <span class="adm-badge adm-badge-danger">×{{ err.count }}</span>
                    <span v-if="err.process || err.module" class="adm-badge adm-mono">{{ [err.process, err.module].filter(Boolean).join('/') }}</span>
                    <strong v-if="err.event" class="adm-mono">{{ err.event }}</strong>
                    <button v-if="err.requestId" type="button" class="feedback-id-chip adm-mono" :title="err.requestId" @click="copyText(err.requestId, `err-${idx}-${err.requestId}`)">
                      <span>{{ shortRequestId(err.requestId) }}</span>
                      <Check v-if="copiedId === `err-${idx}-${err.requestId}`" :size="12" /><Copy v-else :size="12" />
                    </button>
                    <span class="feedback-time feedback-top-error-ts">{{ formatLogTimestamp(err.ts) }}</span>
                  </div>
                  <p v-if="err.msg" class="feedback-top-error-msg adm-mono">{{ err.msg }}</p>
                </div>
              </div>
              <p v-else-if="detail.hasLogs" class="feedback-muted">{{ t('未检测到 ERROR 级别日志') }}</p>
            </div>

            <div v-if="isIssueView" class="feedback-section">
              <div class="feedback-section-head">
                <h3>{{ t('服务端关联异常') }}</h3>
                <span v-if="serverEvents.length" class="adm-badge adm-badge-warn">{{ serverEvents.length }}</span>
              </div>
              <div v-if="serverEvents.length" class="feedback-server-events">
                <div v-for="(ev, idx) in serverEvents" :key="`${ev.requestId || 'srv'}-${ev.ts || idx}-${idx}`" class="feedback-server-event-item">
                  <div class="feedback-server-event-head">
                    <span class="adm-badge" :class="serverEventBadgeClass(ev)">
                      {{ ev.status ? `HTTP ${ev.status}` : (ev.level || 'WARN') }}
                    </span>
                    <span class="adm-badge">{{ t(serverEventCategoryLabel(ev.category)) }}</span>
                    <span v-if="ev.matchedByRequestId" class="adm-badge adm-badge-info">{{ t('单号精确匹配') }}</span>
                    <strong v-if="ev.errorCode" class="adm-mono feedback-server-code">{{ ev.errorCode }}</strong>
                    <span class="feedback-time feedback-top-error-ts">
                      <template v-if="ev.durationMs != null">{{ formatDurationMs(ev.durationMs) }} · </template>{{ formatLogTimestamp(ev.ts) }}
                    </span>
                  </div>
                  <div v-if="ev.path || ev.requestId" class="feedback-server-event-meta">
                    <span v-if="ev.path" class="adm-mono feedback-server-path">{{ [ev.method, ev.path].filter(Boolean).join(' ') }}</span>
                    <button v-if="ev.requestId" type="button" class="feedback-id-chip adm-mono" :title="`${t('复制请求单号')}：${ev.requestId}`" @click="copyText(ev.requestId, `srv-${idx}-${ev.requestId}`)">
                      <span>{{ shortRequestId(ev.requestId) }}</span>
                      <Check v-if="copiedId === `srv-${idx}-${ev.requestId}`" :size="12" /><Copy v-else :size="12" />
                    </button>
                  </div>
                  <p v-if="ev.summary" class="feedback-top-error-msg adm-mono">{{ ev.summary }}</p>
                </div>
              </div>
              <p v-else class="feedback-muted">{{ t('近 30 分钟内无服务端关联异常') }}</p>
            </div>

            <div class="feedback-section">
              <h3>{{ t('描述') }}</h3>
              <p class="feedback-description">{{ detail.entry.content }}</p>
            </div>
            <div v-if="detail.solution" class="feedback-section">
              <h3>{{ t('期望的解决方案') }}</h3>
              <p class="feedback-description">{{ detail.solution }}</p>
            </div>

            <div v-if="detail.images.length" class="feedback-section">
              <h3>{{ t('截图附件') }} ({{ detail.images.length }})</h3>
              <div class="feedback-images">
                <div v-for="(image, index) in resolvedImages" :key="index" class="feedback-image-card">
                  <button type="button" class="feedback-image-thumb" :aria-label="t('放大查看')" @click="openLightbox(image.url, index)">
                    <img :src="image.url" :alt="`${t('截图附件')} ${index + 1}`" />
                    <span class="feedback-image-zoom"><ZoomIn :size="14" /></span>
                  </button>
                  <a class="feedback-image-download" :href="image.url" :download="`feedback-${detail.entry.id}-${index + 1}.${image.ext}`">
                    <Download :size="13" /><span>{{ t('下载') }} {{ index + 1 }}</span>
                  </a>
                </div>
              </div>
            </div>

            <div class="feedback-status-bar">
              <label class="feedback-status-label">
                <span>{{ t('处理状态') }}</span>
                <select v-model="selectedStatus" class="adm-select" :disabled="saving">
                  <option v-for="(label, value) in statuses" :key="value" :value="value">{{ t(label) }}</option>
                </select>
              </label>
              <button class="adm-btn adm-btn-primary" type="button" :disabled="saving || selectedStatus === detail.entry.status" @click="saveStatus">{{ t('保存') }}</button>
            </div>
          </template>
          <p v-else-if="!detailError" class="feedback-loading-text" role="status">{{ t('加载中…') }}</p>
        </div>
      </div>

      <div v-if="lightboxUrl" class="feedback-lightbox" @click.self="lightboxUrl = null">
        <div class="feedback-lightbox-box">
          <div class="feedback-lightbox-bar">
            <span>{{ lightboxTitle }}</span>
            <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="lightboxUrl = null"><X :size="18" /></button>
          </div>
          <img :src="lightboxUrl" :alt="lightboxTitle" />
        </div>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.feedback-version-input { width: 148px; }
.feedback-id-chip { display: inline-flex; align-items: center; gap: 5px; padding: 2px 8px; border-radius: 6px; border: 1px solid var(--adm-border); background: var(--adm-canvas); color: var(--adm-ink-2); cursor: pointer; }
.feedback-id-chip:hover { border-color: var(--adm-primary-border); color: var(--adm-primary); }
.feedback-summary { min-width: 200px; max-width: 360px; overflow-wrap: anywhere; line-height: 1.5; }
.feedback-nowrap { white-space: nowrap; }
.feedback-muted { color: var(--adm-ink-3); font-size: 13px; margin: 0; }
.feedback-time { color: var(--adm-ink-3); font-variant-numeric: tabular-nums; font-size: 12.5px; }
.feedback-env-cell { display: flex; flex-direction: column; gap: 2px; }
.feedback-env-cell small { font-size: 11.5px; color: var(--adm-ink-3); }
.feedback-diag-badges { display: flex; flex-wrap: wrap; align-items: center; gap: 5px; }
.feedback-drawer { width: min(680px, 100vw); }
.feedback-drawer-title { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.feedback-drawer-sub { margin: 4px 0 0; font-size: 12.5px; color: var(--adm-ink-3); }
.feedback-download-bar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px; padding: 12px 14px; margin-bottom: 18px; border-radius: 10px; border: 1px solid var(--adm-primary-border); background: var(--adm-primary-soft); }
.feedback-download-copy { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.feedback-download-meta { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 13.5px; }
.feedback-download-hint { margin: 0; font-size: 12px; color: var(--adm-ink-2); }
.feedback-meta-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.feedback-meta-box { padding: 10px 12px; border-radius: 9px; background: var(--adm-canvas); border: 1px solid var(--adm-border-subtle); }
.feedback-meta-box span { display: block; font-size: 11.5px; color: var(--adm-ink-3); margin-bottom: 2px; }
.feedback-meta-box strong { font-size: 13px; word-break: break-word; }
.feedback-inline-badge { margin-left: 6px; }
.feedback-section + .feedback-section { margin-top: 18px; }
.feedback-section h3 { margin: 0 0 8px; font-size: 13px; font-weight: 650; color: var(--adm-ink-2); }
.feedback-section-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.feedback-section-head h3 { margin: 0; }
.feedback-truncation-notice { display: flex; align-items: flex-start; gap: 8px; padding: 10px 12px; margin-bottom: 10px; border-radius: 9px; border: 1px solid var(--adm-warn-border); background: var(--adm-warn-bg); color: var(--adm-warn-fg); font-size: 12.5px; }
.feedback-truncation-notice p { margin: 3px 0 0; font-size: 12px; }
.feedback-top-errors, .feedback-server-events { display: flex; flex-direction: column; gap: 8px; }
.feedback-top-error-item, .feedback-server-event-item { padding: 10px 12px; border-radius: 9px; border: 1px solid var(--adm-border-subtle); background: var(--adm-canvas); }
.feedback-top-error-head, .feedback-server-event-head { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; font-size: 12.5px; }
.feedback-server-code { font-size: 12px; color: var(--adm-ink); overflow-wrap: anywhere; }
.feedback-server-event-meta { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; margin-top: 6px; }
.feedback-server-path { font-size: 12px; color: var(--adm-ink-2); overflow-wrap: anywhere; }
.feedback-top-error-ts { margin-inline-start: auto; }
.feedback-top-error-msg { margin: 6px 0 0; font-size: 12px; color: var(--adm-ink-2); white-space: pre-wrap; overflow-wrap: anywhere; }
.feedback-description { margin: 0; padding: 12px 14px; border-radius: 9px; background: var(--adm-canvas); border: 1px solid var(--adm-border-subtle); white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.6; font-size: 13.5px; }
.feedback-images { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.feedback-image-card { border: 1px solid var(--adm-border); border-radius: 9px; background: var(--adm-canvas); overflow: hidden; }
.feedback-image-thumb { position: relative; display: block; width: 100%; border: 0; padding: 0; background: #ffffff; cursor: zoom-in; }
.feedback-image-thumb img { display: block; width: 100%; height: 128px; object-fit: contain; }
.feedback-image-zoom { position: absolute; right: 8px; bottom: 8px; width: 26px; height: 26px; border-radius: 6px; display: grid; place-items: center; background: rgba(15, 23, 42, 0.65); color: #ffffff; }
.feedback-image-download { display: flex; align-items: center; gap: 5px; padding: 7px 10px; border-top: 1px solid var(--adm-border-subtle); color: var(--adm-primary); font-size: 12.5px; }
.feedback-status-bar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px; margin-top: 24px; padding-top: 16px; border-top: 1px solid var(--adm-border-subtle); }
.feedback-status-label { display: inline-flex; align-items: center; gap: 10px; font-size: 13px; font-weight: 560; color: var(--adm-ink-2); }
.feedback-loading-text { text-align: center; color: var(--adm-ink-3); padding: 32px 0; }
.feedback-lightbox { position: fixed; inset: 0; z-index: 40; display: grid; place-items: center; padding: 24px; background: rgba(15, 23, 42, 0.72); }
.feedback-lightbox-box { max-width: min(92vw, 1080px); max-height: 90vh; display: flex; flex-direction: column; border-radius: 12px; background: var(--adm-surface); overflow: hidden; }
.feedback-lightbox-bar { display: flex; align-items: center; justify-content: space-between; padding: 10px 14px; border-bottom: 1px solid var(--adm-border); font-size: 13px; font-weight: 600; }
.feedback-lightbox-box img { max-width: 100%; max-height: calc(90vh - 54px); object-fit: contain; background: #0f172a; }
</style>
