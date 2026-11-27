<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Download, Inbox, RefreshCw, Search, X } from 'lucide-vue-next'
import { apiUrl } from '../../lib/api-url'
import { logout, token } from '../../lib/auth'
import { locale, t } from '../../lib/i18n'
import { useRouter } from 'vue-router'

type Status = 'new' | 'in_progress' | 'closed'
type Summary = { id: string; username: string | null; content: string; status: Status; createdAt: number }
type Detail = { entry: Summary; solution?: string; contact?: string; appVersion?: string; platform?: string; images: string[]; hasLogs: boolean }

const props = defineProps<{ type: 'issue' | 'feature' }>()
const router = useRouter()
const statuses: Record<Status, string> = { new: '待处理', in_progress: '处理中', closed: '已结单' }

const heading = computed(() => t(props.type === 'issue' ? '问题上报' : '产品需求'))
const subtitle = computed(() =>
  t(props.type === 'issue'
    ? '查看并跟进用户通过 TP Cowork 上报的异常问题与诊断日志'
    : '收集并管理用户提交的产品功能建议与优化方案')
)

const rows = ref<Summary[]>([])
const total = ref(0)
const page = ref(1)
const search = ref('')
const appliedSearch = ref('')
const status = ref('')
const busy = ref(false)
const saving = ref(false)
const downloading = ref(false)
const loadError = ref('')
const detailError = ref('')
const detail = ref<Detail>()
const selected = ref<string>()
const selectedStatus = ref<Status>('new')
const dialog = ref<HTMLDialogElement>()
let listRequest: AbortController | undefined
let detailRequest: AbortController | undefined

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / 20)))

function statusBadgeClass(value: Status): string {
  if (value === 'in_progress') return 'adm-badge-warn'
  if (value === 'closed') return 'adm-badge-success'
  return 'adm-badge-info'
}

async function authorizedFetch(path: string, init: RequestInit = {}): Promise<Response> {
  const response = await fetch(apiUrl('/tpcoworkapi/admin/feedback' + path), {
    ...init,
    headers: { Authorization: `Bearer ${token.value ?? ''}`, 'Content-Type': 'application/json' },
  })
  if (response.status === 401) {
    logout()
    void router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
  } else if (response.status === 403) {
    void router.replace({ name: 'home' })
  }
  if (!response.ok) throw new Error('feedback request failed')
  return response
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
    const query = new URLSearchParams({ type: props.type, page: String(page.value), search: appliedSearch.value, status: status.value })
    const result = await request<{ items: Summary[]; total: number }>('?' + query, { signal: active.signal })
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
  void load()
}

async function openEntry(id: string) {
  detailRequest?.abort()
  const active = detailRequest = new AbortController()
  detail.value = undefined
  detailError.value = ''
  selected.value = id
  if (dialog.value && !dialog.value.open) dialog.value.showModal()
  try {
    const result = await request<Detail>('/' + encodeURIComponent(id), { signal: active.signal })
    if (!active.signal.aborted) {
      detail.value = result
      selectedStatus.value = result.entry.status
    }
  } catch {
    if (!active.signal.aborted) detailError.value = t('加载失败，请重试')
  }
}

function closeEntry() {
  detailRequest?.abort()
  dialog.value?.close()
  selected.value = undefined
  detail.value = undefined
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

const date = (timestamp: number) => new Date(timestamp).toLocaleString(locale.value)
const imageExtension = (image: string) => image.startsWith('data:image/jpeg;') ? 'jpg' : image.startsWith('data:image/webp;') ? 'webp' : 'png'

onMounted(load)
onBeforeUnmount(() => { listRequest?.abort(); detailRequest?.abort() })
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
      <form class="adm-toolbar" @submit.prevent="filter">
        <label class="adm-search">
          <Search :size="15" />
          <input
            v-model="search"
            type="search"
            maxlength="200"
            :placeholder="t('搜索描述或提交人')"
            :aria-label="t('搜索描述或提交人')"
          />
        </label>
        <select v-model="status" class="adm-select" :aria-label="t('处理状态')" @change="filter">
          <option value="">{{ t('全部状态') }}</option>
          <option v-for="(label, value) in statuses" :key="value" :value="value">{{ t(label) }}</option>
        </select>
        <button class="adm-btn adm-btn-primary" type="submit">{{ t('搜索') }}</button>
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
              <th>{{ t('描述') }}</th>
              <th>{{ t('提交人') }}</th>
              <th>{{ t('提交时间') }}</th>
              <th>{{ t('处理状态') }}</th>
              <th>{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td class="feedback-summary">{{ row.content }}</td>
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
              <td colspan="5">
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

    <!-- Unified Detail Drawer -->
    <dialog ref="dialog" class="adm-drawer" aria-labelledby="feedback-detail-title" @cancel.prevent="closeEntry">
      <div class="adm-drawer-inner">
        <div class="adm-drawer-head">
          <div>
            <div class="feedback-drawer-title">
              <h2 id="feedback-detail-title">{{ heading }}</h2>
              <span v-if="detail" class="adm-badge" :class="statusBadgeClass(detail.entry.status)">
                {{ t(statuses[detail.entry.status]) }}
              </span>
            </div>
            <p v-if="detail" class="feedback-drawer-sub">
              {{ detail.entry.username || '—' }} · {{ date(detail.entry.createdAt) }}
            </p>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeEntry">
            <X :size="18" />
          </button>
        </div>

        <div class="adm-drawer-body">
          <div v-if="detailError" class="adm-alert error" role="alert">
            <span>{{ detailError }}</span>
            <button v-if="!detail && selected" class="adm-btn adm-btn-sm" type="button" @click="openEntry(selected)">
              {{ t('重试') }}
            </button>
          </div>

          <template v-if="detail">
            <div v-if="detail.appVersion || detail.platform || detail.contact" class="feedback-meta-grid">
              <div v-if="detail.appVersion || detail.platform" class="feedback-meta-box">
                <span>{{ t('客户端环境') }}</span>
                <strong>{{ [detail.appVersion, detail.platform].filter(Boolean).join(' / ') }}</strong>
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

            <div v-if="detail.images.length" class="feedback-section">
              <h3>{{ t('截图附件') }}</h3>
              <div class="feedback-images">
                <a
                  v-for="(image, index) in detail.images"
                  :key="index"
                  :href="image"
                  :download="`feedback-${detail.entry.id}-${index + 1}.${imageExtension(image)}`"
                >
                  <img :src="image" :alt="`${t('截图附件')} ${index + 1}`" />
                  <span><Download :size="13" />{{ t('下载') }} {{ index + 1 }}</span>
                </a>
              </div>
            </div>

            <div v-if="detail.hasLogs" class="feedback-section">
              <h3>{{ t('诊断日志') }}</h3>
              <button type="button" class="adm-btn adm-btn-sm" :disabled="downloading" @click="downloadLogs">
                <Download :size="14" />
                <span>{{ t(downloading ? '正在下载…' : '下载日志压缩包') }}</span>
              </button>
            </div>

            <div class="feedback-status-bar">
              <label class="feedback-status-label">
                <span>{{ t('处理状态') }}</span>
                <select v-model="selectedStatus" class="adm-select" :disabled="saving">
                  <option v-for="(label, value) in statuses" :key="value" :value="value">{{ t(label) }}</option>
                </select>
              </label>
              <button
                class="adm-btn adm-btn-primary"
                type="button"
                :disabled="saving || selectedStatus === detail.entry.status"
                @click="saveStatus"
              >
                {{ t('保存') }}
              </button>
            </div>
          </template>

          <p v-else-if="!detailError" class="feedback-loading-text" role="status">{{ t('加载中…') }}</p>
        </div>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.feedback-summary {
  min-width: 220px;
  width: 56%;
  overflow-wrap: anywhere;
  line-height: 1.5;
}

.feedback-nowrap {
  white-space: nowrap;
}

.feedback-time {
  color: var(--adm-ink-3);
  font-variant-numeric: tabular-nums;
  font-size: 13px;
}

.feedback-drawer-title {
  display: flex;
  align-items: center;
  gap: 8px;
}

.feedback-drawer-sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.feedback-meta-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 18px;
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
  margin-top: 18px;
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

.feedback-images {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.feedback-images a {
  border: 1px solid var(--adm-border);
  border-radius: 9px;
  background: var(--adm-canvas);
  overflow: hidden;
  color: var(--adm-primary);
  font-size: 12.5px;
}

.feedback-images img {
  display: block;
  width: 100%;
  height: 128px;
  object-fit: contain;
  background: #ffffff;
}

.feedback-images span {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 7px 10px;
  border-top: 1px solid var(--adm-border-subtle);
}

.feedback-status-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 24px;
  padding-top: 16px;
  border-top: 1px solid var(--adm-border-subtle);
}

.feedback-status-label {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  font-weight: 560;
  color: var(--adm-ink-2);
}

.feedback-loading-text {
  text-align: center;
  color: var(--adm-ink-3);
  padding: 32px 0;
}
</style>
