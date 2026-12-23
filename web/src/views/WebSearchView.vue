<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Activity, RefreshCw } from 'lucide-vue-next'
import { apiUrl } from '../lib/api-url'
import { t } from '../lib/i18n'

type ProviderId = 'bocha' | 'qianfan'

interface ProviderView {
  baseUrl: string
  hasApiKey: boolean
}

interface WebSearchSettings {
  enabled: boolean
  primaryProvider: ProviderId
  bocha: ProviderView
  qianfan: ProviderView
}

interface TestResult {
  ok: boolean
  latencyMs: number
  resultCount: number
  message: string
}

const DEFAULT_BOCHA_URL = 'https://api.bocha.cn/v1/web-search'
const DEFAULT_QIANFAN_URL = 'https://qianfan.baidubce.com/v2/ai_search/web_search'

const saved = ref<WebSearchSettings>()
const enabled = ref(false)
const primaryProvider = ref<ProviderId>('bocha')

const bochaBaseUrl = ref(DEFAULT_BOCHA_URL)
const bochaApiKey = ref('')
const bochaClearKey = ref(false)
const bochaTesting = ref(false)
const bochaTestResult = ref<TestResult | null>(null)

const qianfanBaseUrl = ref(DEFAULT_QIANFAN_URL)
const qianfanApiKey = ref('')
const qianfanClearKey = ref(false)
const qianfanTesting = ref(false)
const qianfanTestResult = ref<TestResult | null>(null)

const loading = ref(true)
const saving = ref(false)
const loadError = ref('')
const formError = ref('')
const notice = ref('')

const dirty = computed(() => {
  const current = saved.value
  if (!current) return false
  return enabled.value !== current.enabled
    || primaryProvider.value !== current.primaryProvider
    || bochaBaseUrl.value.trim() !== current.bocha.baseUrl
    || qianfanBaseUrl.value.trim() !== current.qianfan.baseUrl
    || Boolean(bochaApiKey.value.trim())
    || Boolean(qianfanApiKey.value.trim())
    || bochaClearKey.value
    || qianfanClearKey.value
})

function validUrl(raw: string): boolean {
  const value = raw.trim()
  if (!value || value.length > 2048) return false
  try {
    const parsed = new URL(value)
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:')
      && Boolean(parsed.hostname)
      && parsed.hostname !== '0.0.0.0'
      && !parsed.username
      && !parsed.password
      && !parsed.search
      && !parsed.hash
  } catch {
    return false
  }
}

function validOptionalKey(raw: string): boolean {
  const key = raw.trim()
  return !key || (key.length <= 2048 && /^[\x21-\x7e]+$/.test(key))
}

const canSave = computed(() => Boolean(
  saved.value
  && !saving.value
  && validUrl(bochaBaseUrl.value)
  && validUrl(qianfanBaseUrl.value)
  && validOptionalKey(bochaApiKey.value)
  && validOptionalKey(qianfanApiKey.value),
))

function authHeaders(withJson = false): Record<string, string> {
  const token = localStorage.getItem('tpcoworkhub.token') || ''
  return {
    Authorization: `Bearer ${token}`,
    ...(withJson ? { 'Content-Type': 'application/json' } : {}),
  }
}

function applySettings(data: WebSearchSettings) {
  saved.value = data
  enabled.value = data.enabled
  primaryProvider.value = data.primaryProvider === 'qianfan' ? 'qianfan' : 'bocha'
  bochaBaseUrl.value = data.bocha.baseUrl || DEFAULT_BOCHA_URL
  bochaApiKey.value = ''
  bochaClearKey.value = false
  qianfanBaseUrl.value = data.qianfan.baseUrl || DEFAULT_QIANFAN_URL
  qianfanApiKey.value = ''
  qianfanClearKey.value = false
}

async function readErrorMessage(response: Response, fallback: string): Promise<string> {
  try {
    const payload = await response.json() as { message?: unknown }
    if (typeof payload.message === 'string' && payload.message.trim()) {
      return payload.message.trim()
    }
  } catch {
    // Ignore non-JSON error bodies.
  }
  return fallback
}

async function load() {
  loading.value = true
  loadError.value = ''
  formError.value = ''
  notice.value = ''
  bochaTestResult.value = null
  qianfanTestResult.value = null
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/web-search'), {
      method: 'GET',
      cache: 'no-store',
      headers: authHeaders(false),
    })
    if (!response.ok) {
      loadError.value = await readErrorMessage(response, '无法读取网页搜索配置。')
      saved.value = undefined
      return
    }
    applySettings(await response.json() as WebSearchSettings)
  } catch {
    saved.value = undefined
    loadError.value = '无法读取网页搜索配置。'
  } finally {
    loading.value = false
  }
}

function markClear(provider: ProviderId) {
  if (provider === 'bocha') {
    bochaClearKey.value = true
    bochaApiKey.value = ''
    bochaTestResult.value = null
  } else {
    qianfanClearKey.value = true
    qianfanApiKey.value = ''
    qianfanTestResult.value = null
  }
  notice.value = ''
}

function cancelClear(provider: ProviderId) {
  if (provider === 'bocha') {
    bochaClearKey.value = false
  } else {
    qianfanClearKey.value = false
  }
}

function onKeyInput(provider: ProviderId) {
  if (provider === 'bocha') {
    if (bochaApiKey.value.trim()) bochaClearKey.value = false
    bochaTestResult.value = null
  } else {
    if (qianfanApiKey.value.trim()) qianfanClearKey.value = false
    qianfanTestResult.value = null
  }
}

async function testProvider(provider: ProviderId) {
  const isBocha = provider === 'bocha'
  const testingRef = isBocha ? bochaTesting : qianfanTesting
  const resultRef = isBocha ? bochaTestResult : qianfanTestResult
  const baseUrl = (isBocha ? bochaBaseUrl.value : qianfanBaseUrl.value).trim()
  const apiKey = (isBocha ? bochaApiKey.value : qianfanApiKey.value).trim()

  if (testingRef.value) return
  if (!validUrl(baseUrl)) {
    resultRef.value = { ok: false, latencyMs: 0, resultCount: 0, message: '请先填写有效的接口地址。' }
    return
  }
  if (!validOptionalKey(apiKey)) {
    resultRef.value = { ok: false, latencyMs: 0, resultCount: 0, message: 'API Key 格式无效，请检查是否包含空格或非法字符。' }
    return
  }

  testingRef.value = true
  resultRef.value = null
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/web-search/test'), {
      method: 'POST',
      cache: 'no-store',
      headers: authHeaders(true),
      body: JSON.stringify({
        provider,
        baseUrl,
        ...(apiKey ? { apiKey } : {}),
      }),
    })
    if (!response.ok) {
      resultRef.value = {
        ok: false,
        latencyMs: 0,
        resultCount: 0,
        message: await readErrorMessage(response, '连通性测试请求失败，请稍后重试。'),
      }
      return
    }
    resultRef.value = await response.json() as TestResult
  } catch {
    resultRef.value = {
      ok: false,
      latencyMs: 0,
      resultCount: 0,
      message: '连通性测试请求失败，请稍后重试。',
    }
  } finally {
    testingRef.value = false
  }
}

async function save() {
  if (!canSave.value) return
  saving.value = true
  formError.value = ''
  notice.value = ''
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/web-search'), {
      method: 'PUT',
      cache: 'no-store',
      headers: authHeaders(true),
      body: JSON.stringify({
        enabled: enabled.value,
        primaryProvider: primaryProvider.value,
        bocha: {
          baseUrl: bochaBaseUrl.value.trim(),
          ...(bochaApiKey.value.trim() ? { apiKey: bochaApiKey.value.trim() } : {}),
          ...(bochaClearKey.value ? { clearApiKey: true } : {}),
        },
        qianfan: {
          baseUrl: qianfanBaseUrl.value.trim(),
          ...(qianfanApiKey.value.trim() ? { apiKey: qianfanApiKey.value.trim() } : {}),
          ...(qianfanClearKey.value ? { clearApiKey: true } : {}),
        },
      }),
    })
    if (!response.ok) {
      formError.value = await readErrorMessage(response, '无法保存网页搜索配置。')
      return
    }
    applySettings(await response.json() as WebSearchSettings)
    notice.value = '网页搜索配置已保存并即时生效。'
  } catch {
    formError.value = '无法保存网页搜索配置。'
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <section class="adm-page">
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('网页搜索') }}</h1>
          <span v-if="saved" class="adm-badge" :class="saved.enabled ? 'adm-badge-success' : ''">
            <span class="adm-dot" aria-hidden="true" />
            {{ t(saved.enabled ? '已开启' : '已关闭') }}
          </span>
        </div>
        <p class="adm-page-desc">{{ t('统一托管网页搜索通道，客户端无需单独配置即可联网搜索。') }}</p>
      </div>
      <div class="adm-page-actions">
        <button type="button" class="adm-btn" :disabled="loading || saving" @click="load">
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('重新读取') }}</span>
        </button>
      </div>
    </header>

    <div v-if="loading" class="adm-card">
      <div class="adm-empty" role="status">
        <RefreshCw :size="20" class="adm-spin" />
        <span>{{ t('正在读取网页搜索配置…') }}</span>
      </div>
    </div>

    <div v-else-if="!saved" class="adm-alert error" role="alert">
      <span>{{ t(loadError) }}</span>
      <button type="button" class="adm-btn adm-btn-sm" @click="load">{{ t('重新读取') }}</button>
    </div>

    <form v-else class="ws-form" @submit.prevent="save">
      <fieldset :disabled="saving" class="ws-fieldset">
        <div class="ws-stack">
          <!-- Global Switch & Failover Priority -->
          <section class="adm-card">
            <div class="adm-card-head">
              <div>
                <h2 class="adm-card-title">{{ t('搜索通道配置') }}</h2>
                <p class="adm-card-subtitle">
                  {{
                    t(
                      saved.enabled
                        ? (saved.primaryProvider === 'qianfan' ? '当前千帆为主，博查自动兜底' : '当前博查为主，千帆自动兜底')
                        : '当前未开启网页搜索',
                    )
                  }}
                </p>
              </div>
              <span v-if="dirty" class="adm-badge adm-badge-warn" role="status">{{ t('未保存') }}</span>
            </div>

            <div class="adm-card-body ws-routing-body">
              <label class="ws-toggle-box" :class="{ active: enabled }">
                <div>
                  <strong>{{ t('启用网页搜索') }}</strong>
                  <p>{{ t('开启后，已登录的客户端将自动通过服务端联网搜索') }}</p>
                </div>
                <input v-model="enabled" type="checkbox" :aria-label="t('启用网页搜索')" />
              </label>

              <div class="ws-radio-group" role="radiogroup" :aria-label="t('主备优先级')">
                <span class="ws-label">{{ t('主备优先级') }}</span>
                <div class="ws-radio-grid">
                  <label class="ws-radio-card" :class="{ active: primaryProvider === 'bocha' }">
                    <input v-model="primaryProvider" type="radio" name="primaryProvider" value="bocha" />
                    <span>{{ t('博查为主，千帆自动兜底') }}</span>
                  </label>
                  <label class="ws-radio-card" :class="{ active: primaryProvider === 'qianfan' }">
                    <input v-model="primaryProvider" type="radio" name="primaryProvider" value="qianfan" />
                    <span>{{ t('千帆为主，博查自动兜底') }}</span>
                  </label>
                </div>
              </div>
            </div>
          </section>

          <!-- Side-by-side Provider Cards -->
          <div class="ws-providers-grid">
            <!-- Bocha Provider -->
            <section class="adm-card ws-provider-card" aria-labelledby="ws-bocha-heading">
              <div class="adm-card-head ws-provider-head">
                <div class="ws-provider-head-copy">
                  <div class="ws-provider-title-row">
                    <h2 id="ws-bocha-heading" class="adm-card-title">{{ t('博查（Bocha）') }}</h2>
                    <span class="adm-badge" :class="saved.bocha.hasApiKey && !bochaClearKey ? 'adm-badge-success' : ''">
                      <span v-if="saved.bocha.hasApiKey && !bochaClearKey" class="adm-dot" aria-hidden="true" />
                      {{ t(saved.bocha.hasApiKey && !bochaClearKey ? '已配置' : '未配置') }}
                    </span>
                  </div>
                  <p class="adm-card-subtitle">
                    {{ t(primaryProvider === 'bocha' ? '主用通道 · 优先处理搜索请求' : '备用通道 · 主通道异常时自动兜底') }}
                  </p>
                </div>
                <button
                  type="button"
                  class="adm-btn adm-btn-sm"
                  :disabled="bochaTesting || saving"
                  @click="testProvider('bocha')"
                >
                  <RefreshCw v-if="bochaTesting" :size="13" class="adm-spin" />
                  <Activity v-else :size="13" />
                  <span>{{ t(bochaTesting ? '测试中…' : '测试连通性') }}</span>
                </button>
              </div>

              <div class="adm-card-body ws-provider-body">
                <label class="adm-field">
                  <span>{{ t('接口地址') }}</span>
                  <input
                    v-model.trim="bochaBaseUrl"
                    class="adm-input adm-mono"
                    type="text"
                    maxlength="2048"
                    :placeholder="DEFAULT_BOCHA_URL"
                    required
                  />
                </label>

                <div class="adm-field">
                  <div class="ws-field-head">
                    <label for="ws-bocha-key">{{ t('API Key') }}</label>
                    <button
                      v-if="saved.bocha.hasApiKey && !bochaClearKey"
                      type="button"
                      class="ws-clear-link"
                      @click="markClear('bocha')"
                    >
                      {{ t('清除密钥') }}
                    </button>
                    <button
                      v-else-if="bochaClearKey"
                      type="button"
                      class="adm-link-btn ws-clear-undo"
                      @click="cancelClear('bocha')"
                    >
                      {{ t('撤销清除') }}
                    </button>
                  </div>
                  <input
                    id="ws-bocha-key"
                    v-model="bochaApiKey"
                    class="adm-input"
                    type="password"
                    maxlength="2048"
                    autocomplete="new-password"
                    :placeholder="saved.bocha.hasApiKey && !bochaClearKey ? t('留空则保持不变') : t('请输入 API Key')"
                    @input="onKeyInput('bocha')"
                  />
                  <small v-if="bochaClearKey" class="ws-clear-hint">{{ t('保存后将清除已保存的密钥') }}</small>
                </div>

                <div
                  v-if="bochaTestResult"
                  class="adm-alert ws-test-alert"
                  :class="bochaTestResult.ok ? 'success' : 'error'"
                  role="status"
                >
                  <span class="ws-test-message">{{ t(bochaTestResult.message) }}</span>
                  <span v-if="bochaTestResult.latencyMs > 0" class="adm-mono ws-latency">
                    {{ bochaTestResult.latencyMs }} ms
                  </span>
                </div>
              </div>
            </section>

            <!-- Qianfan Provider -->
            <section class="adm-card ws-provider-card" aria-labelledby="ws-qianfan-heading">
              <div class="adm-card-head ws-provider-head">
                <div class="ws-provider-head-copy">
                  <div class="ws-provider-title-row">
                    <h2 id="ws-qianfan-heading" class="adm-card-title">{{ t('百度千帆（Qianfan）') }}</h2>
                    <span class="adm-badge" :class="saved.qianfan.hasApiKey && !qianfanClearKey ? 'adm-badge-success' : ''">
                      <span v-if="saved.qianfan.hasApiKey && !qianfanClearKey" class="adm-dot" aria-hidden="true" />
                      {{ t(saved.qianfan.hasApiKey && !qianfanClearKey ? '已配置' : '未配置') }}
                    </span>
                  </div>
                  <p class="adm-card-subtitle">
                    {{ t(primaryProvider === 'qianfan' ? '主用通道 · 优先处理搜索请求' : '备用通道 · 主通道异常时自动兜底') }}
                  </p>
                </div>
                <button
                  type="button"
                  class="adm-btn adm-btn-sm"
                  :disabled="qianfanTesting || saving"
                  @click="testProvider('qianfan')"
                >
                  <RefreshCw v-if="qianfanTesting" :size="13" class="adm-spin" />
                  <Activity v-else :size="13" />
                  <span>{{ t(qianfanTesting ? '测试中…' : '测试连通性') }}</span>
                </button>
              </div>

              <div class="adm-card-body ws-provider-body">
                <label class="adm-field">
                  <span>{{ t('接口地址') }}</span>
                  <input
                    v-model.trim="qianfanBaseUrl"
                    class="adm-input adm-mono"
                    type="text"
                    maxlength="2048"
                    :placeholder="DEFAULT_QIANFAN_URL"
                    required
                  />
                </label>

                <div class="adm-field">
                  <div class="ws-field-head">
                    <label for="ws-qianfan-key">{{ t('API Key') }}</label>
                    <button
                      v-if="saved.qianfan.hasApiKey && !qianfanClearKey"
                      type="button"
                      class="ws-clear-link"
                      @click="markClear('qianfan')"
                    >
                      {{ t('清除密钥') }}
                    </button>
                    <button
                      v-else-if="qianfanClearKey"
                      type="button"
                      class="adm-link-btn ws-clear-undo"
                      @click="cancelClear('qianfan')"
                    >
                      {{ t('撤销清除') }}
                    </button>
                  </div>
                  <input
                    id="ws-qianfan-key"
                    v-model="qianfanApiKey"
                    class="adm-input"
                    type="password"
                    maxlength="2048"
                    autocomplete="new-password"
                    :placeholder="saved.qianfan.hasApiKey && !qianfanClearKey ? t('留空则保持不变') : t('请输入 API Key')"
                    @input="onKeyInput('qianfan')"
                  />
                  <small v-if="qianfanClearKey" class="ws-clear-hint">{{ t('保存后将清除已保存的密钥') }}</small>
                </div>

                <div
                  v-if="qianfanTestResult"
                  class="adm-alert ws-test-alert"
                  :class="qianfanTestResult.ok ? 'success' : 'error'"
                  role="status"
                >
                  <span class="ws-test-message">{{ t(qianfanTestResult.message) }}</span>
                  <span v-if="qianfanTestResult.latencyMs > 0" class="adm-mono ws-latency">
                    {{ qianfanTestResult.latencyMs }} ms
                  </span>
                </div>
              </div>
            </section>
          </div>

          <!-- Save Footer Bar -->
          <footer class="adm-card ws-save-bar">
            <div class="ws-footer-status">
              <div v-if="formError" class="adm-alert error ws-footer-alert" role="alert">{{ t(formError) }}</div>
              <div v-else-if="notice && !dirty" class="adm-alert success ws-footer-alert" role="status">{{ t(notice) }}</div>
              <span v-else class="adm-hint">{{ t('保存后即时生效，API Key 仅在服务端加密存储。') }}</span>
            </div>
            <button class="adm-btn adm-btn-primary" type="submit" :disabled="!canSave">
              {{ t(saving ? '保存中…' : '保存配置') }}
            </button>
          </footer>
        </div>
      </fieldset>
    </form>
  </section>
</template>

<style scoped>
.ws-form {
  min-width: 0;
}

.ws-fieldset {
  margin: 0;
  padding: 0;
  border: 0;
  min-width: 0;
}

.ws-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.ws-routing-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.ws-toggle-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--adm-border);
  background: var(--adm-canvas);
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.ws-toggle-box.active {
  border-color: var(--adm-primary-border);
  background: var(--adm-primary-soft);
}

.ws-toggle-box strong {
  display: block;
  font-size: 13.5px;
  font-weight: 640;
  color: var(--adm-ink);
}

.ws-toggle-box p {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--adm-ink-3);
}

.ws-toggle-box input {
  flex: none;
  width: 16px;
  height: 16px;
}

.ws-radio-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ws-label {
  font-size: 12.5px;
  font-weight: 580;
  color: var(--adm-ink-2);
}

.ws-radio-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.ws-radio-card {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 44px;
  padding: 10px 14px;
  border-radius: var(--adm-radius-sm);
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-2);
  font-size: 13px;
  font-weight: 540;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
}

.ws-radio-card:hover {
  border-color: #cbd5e1;
  color: var(--adm-ink);
}

.ws-radio-card.active {
  border-color: var(--adm-primary-border);
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
  font-weight: 600;
}

.ws-radio-card input {
  accent-color: var(--adm-primary);
  margin: 0;
  flex-shrink: 0;
}

.ws-providers-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
  align-items: stretch;
}

.ws-provider-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.ws-provider-head {
  flex-wrap: nowrap;
}

.ws-provider-head-copy {
  min-width: 0;
}

.ws-provider-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.ws-provider-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
  flex: 1;
}

.ws-field-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.ws-field-head label {
  font-size: 12.5px;
  font-weight: 580;
  color: var(--adm-ink-2);
}

.ws-clear-link {
  border: 0;
  background: transparent;
  padding: 0;
  font-size: 12px;
  font-weight: 560;
  color: var(--adm-danger-fg);
  cursor: pointer;
}

.ws-clear-link:hover {
  text-decoration: underline;
}

.ws-clear-undo {
  font-size: 12px;
}

.ws-clear-hint {
  font-size: 12px;
  color: var(--adm-warn-fg);
}

.ws-test-alert {
  padding: 10px 14px;
  font-size: 12.5px;
  align-items: flex-start;
}

.ws-test-message {
  min-width: 0;
  flex: 1;
  overflow-wrap: anywhere;
}

.ws-latency {
  font-size: 12px;
  opacity: 0.85;
  white-space: nowrap;
}

.ws-save-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px var(--adm-gutter);
}

.ws-footer-status {
  min-width: 0;
  flex: 1;
}

.ws-footer-alert {
  padding: 8px 12px;
  font-size: 12.5px;
}

@media (max-width: 1024px) {
  .ws-providers-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .ws-radio-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .ws-provider-head {
    flex-wrap: wrap;
  }
  .ws-save-bar {
    flex-wrap: wrap;
  }
}
</style>
