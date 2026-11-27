<template>
  <section class="adm-page">
    <!-- Unified Page Header -->
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('模型兜底') }}</h1>
          <span v-if="saved" class="adm-badge" :class="saved.enabled ? 'adm-badge-success' : ''">
            <span class="adm-dot" aria-hidden="true" />
            {{ t(saved.enabled ? '已开启' : '已关闭') }}
          </span>
        </div>
        <p class="adm-page-desc">{{ t('开启并保存后，已登录的 TP Cowork 会切换到备用模型。关闭后恢复 New API。') }}</p>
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
        <span>{{ t('正在读取兜底配置…') }}</span>
      </div>
    </div>

    <div v-else-if="!saved" class="adm-alert error" role="alert">
      <span>{{ t(error) }}</span>
      <button type="button" class="adm-btn adm-btn-sm" @click="load">{{ t('重新读取') }}</button>
    </div>

    <div v-else class="fallback-grid">
      <!-- Primary Configuration Form -->
      <form class="adm-card" @submit.prevent="save">
        <div class="adm-card-head">
          <div>
            <h2 class="adm-card-title">{{ t('备用模型路由配置') }}</h2>
            <p class="adm-card-subtitle">{{ t(saved.enabled ? '当前使用备用供应商' : '当前使用 New API') }}</p>
          </div>
          <span class="adm-badge" :class="saved.enabled ? 'adm-badge-success' : ''">
            {{ t(saved.enabled ? '已开启' : '已关闭') }}
          </span>
        </div>

        <fieldset :disabled="saving" class="adm-card-body fallback-fields">
          <!-- Switch Banner -->
          <label class="fallback-toggle-box" :class="{ active: enabled }">
            <div>
              <strong>{{ t('启用兜底') }}</strong>
              <p>{{ t('开启并保存后，已登录的 TP Cowork 会切换到备用模型。关闭后恢复 New API。') }}</p>
            </div>
            <span class="toggle-control">
              <input v-model="enabled" type="checkbox" role="switch" />
              <span class="toggle-track" aria-hidden="true" />
            </span>
          </label>

          <label class="adm-field">
            <span>{{ t('供应商名称') }}</span>
            <input v-model.trim="providerName" class="adm-input" maxlength="120" placeholder="Backup" />
          </label>

          <div class="adm-field-row">
            <label class="adm-field">
              <span>{{ t('API 地址') }}</span>
              <input
                v-model.trim="baseURL"
                class="adm-input"
                type="text"
                maxlength="2048"
                placeholder="http://192.168.1.118:1025/v1"
                required
              />
              <small class="fallback-field-note">{{ t('客户端将直连此地址，请确保用户设备网络可达') }}</small>
            </label>
            <label class="adm-field">
              <span>{{ t('API 协议') }}</span>
              <input class="adm-input" value="OpenAI Chat Completions" readonly />
            </label>
          </div>

          <label class="adm-field">
            <span>{{ t('API 密钥') }}</span>
            <input
              v-model.trim="apiKey"
              class="adm-input"
              type="password"
              maxlength="2048"
              autocomplete="new-password"
              :placeholder="hasSavedKeyForBase ? t('已配置，留空保留') : t('选填，无密钥可留空')"
            />
          </label>

          <!-- Model Discovery & Selection -->
          <section class="fallback-models" aria-labelledby="fallback-models-heading">
            <div class="fallback-models-head">
              <div>
                <h3 id="fallback-models-heading">{{ t('可用模型') }}</h3>
                <p v-if="options.length" class="fallback-hint" role="status">
                  {{ t('已选 {count} 个模型', { count: models.length }) }}
                  <template v-if="models.length === 1000"> · {{ t('已达到选择上限') }}</template>
                </p>
              </div>
              <div class="fallback-models-actions">
                <button
                  v-if="filteredOptions.length"
                  type="button"
                  class="adm-btn adm-btn-sm"
                  @click="toggleSelectAll"
                >
                  {{ t(allFilteredSelected ? '取消全选' : '全选') }}
                </button>
                <button
                  type="button"
                  class="adm-btn adm-btn-sm"
                  :disabled="!canDiscover"
                  @click="discover"
                >
                  <RefreshCw :size="13" :class="{ 'adm-spin': discovering }" />
                  <span>{{ t(discovering ? '正在获取模型…' : catalog ? '刷新模型列表' : '获取可用模型') }}</span>
                </button>
              </div>
            </div>

            <div v-if="discoveryError" class="adm-alert error" role="alert">{{ t(discoveryError) }}</div>
            <p v-else-if="!options.length && !discovering" class="fallback-empty-hint" role="status">
              {{ t(catalog ? '供应商未返回可用模型。' : '填写 API 地址后，点击获取可用模型。') }}
            </p>

            <template v-if="options.length">
              <label v-if="options.length > 6" class="adm-search fallback-model-search">
                <Search :size="14" />
                <input
                  v-model="search"
                  type="search"
                  :placeholder="t('输入模型名称')"
                  :aria-label="t('搜索模型')"
                />
              </label>

              <p v-if="!filteredOptions.length" class="fallback-empty-hint" role="status">{{ t('没有匹配的模型。') }}</p>
              <ul v-else class="fallback-model-list" :aria-busy="discovering">
                <li v-for="model in filteredOptions" :key="model">
                  <label>
                    <input
                      v-model="models"
                      type="checkbox"
                      :value="model"
                      :disabled="!models.includes(model) && models.length >= 1000"
                    />
                    <span class="adm-mono">{{ model }}</span>
                  </label>
                </li>
              </ul>
            </template>
          </section>

          <label class="adm-field">
            <span>{{ t('默认模型') }}</span>
            <select v-model="defaultModel" class="adm-select" :disabled="!models.length" required>
              <option value="" disabled>{{ t('请选择默认模型') }}</option>
              <option v-for="model in models" :key="model" :value="model">{{ model }}</option>
            </select>
          </label>

          <div v-if="error" class="adm-alert error" role="alert">{{ t(error) }}</div>
          <div v-else-if="notice" class="adm-alert success" role="status">{{ t(notice) }}</div>

          <div class="fallback-actions">
            <button v-if="conflict" type="button" class="adm-btn" @click="load">{{ t('重新读取') }}</button>
            <button class="adm-btn adm-btn-primary" type="submit" :disabled="!canSave">
              {{ t('保存配置') }}
            </button>
          </div>
        </fieldset>
      </form>

      <!-- Live Effective Status Sidebar Card -->
      <aside class="adm-card fallback-side-card">
        <div class="adm-card-head">
          <h2 class="adm-card-title">{{ t('当前生效状态') }}</h2>
        </div>
        <div class="adm-card-body">
          <dl class="fallback-status-list">
            <div>
              <dt>{{ t('路由模式') }}</dt>
              <dd>{{ t(saved.enabled ? '当前使用备用供应商' : '当前使用 New API') }}</dd>
            </div>
            <div>
              <dt>{{ t('连接方式') }}</dt>
              <dd>{{ t('客户端直连') }}</dd>
            </div>
            <div>
              <dt>{{ t('供应商名称') }}</dt>
              <dd>{{ saved.providerName || '—' }}</dd>
            </div>
            <div>
              <dt>{{ t('API 地址') }}</dt>
              <dd class="adm-mono fallback-break">{{ saved.baseURL || '—' }}</dd>
            </div>
            <div>
              <dt>{{ t('API 密钥') }}</dt>
              <dd>{{ t(saved.keyConfigured ? '已配置' : '未配置') }}</dd>
            </div>
            <div>
              <dt>{{ t('已发布模型') }}</dt>
              <dd>{{ t('已选 {count} 个模型', { count: saved.models.length }) }}</dd>
            </div>
            <div>
              <dt>{{ t('默认模型') }}</dt>
              <dd class="adm-mono fallback-break">{{ saved.defaultModel || '—' }}</dd>
            </div>
          </dl>
        </div>
      </aside>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RefreshCw, Search } from 'lucide-vue-next'
import { apiUrl } from '../lib/api-url'
import { t } from '../lib/i18n'

interface Settings {
  revision: string
  enabled: boolean
  providerName: string
  baseURL: string
  models: string[]
  defaultModel: string
  keyConfigured: boolean
}

const saved = ref<Settings>()
const enabled = ref(false)
const providerName = ref('')
const baseURL = ref('')
const apiKey = ref('')
const models = ref<string[]>([])
const catalog = ref<string[] | null>(null)
const search = ref('')
const defaultModel = ref('')
const base = computed(() => baseURL.value.replace(/\/+$/, ''))
const validAddress = computed(() => {
  try { return ['http:', 'https:'].includes(new URL(base.value).protocol) } catch { return false }
})
const keyValid = computed(() => !apiKey.value || /^[\x21-\x7e]+$/.test(apiKey.value))
const hasSavedKeyForBase = computed(() => Boolean(saved.value?.keyConfigured && base.value === saved.value.baseURL))
const options = computed(() => catalog.value ?? (base.value === saved.value?.baseURL ? saved.value.models : []))
const filteredOptions = computed(() => options.value.filter(model => model.toLowerCase().includes(search.value.trim().toLowerCase())))
const allFilteredSelected = computed(() => filteredOptions.value.length > 0 && filteredOptions.value.every(model => models.value.includes(model)))
const loading = ref(true)
const saving = ref(false)
const conflict = ref(false)
const error = ref('')
const notice = ref('')
const discovering = ref(false)
const discoveryError = ref('')
let discoveryRequest: AbortController | undefined
const canDiscover = computed(() => Boolean(saved.value && validAddress.value && keyValid.value
  && !discovering.value && !saving.value && !conflict.value))
const canSave = computed(() => !discovering.value && !conflict.value && validAddress.value && keyValid.value
  && models.value.length > 0 && models.value.includes(defaultModel.value))

function toggleSelectAll() {
  if (allFilteredSelected.value) {
    const visibleSet = new Set(filteredOptions.value)
    models.value = models.value.filter(model => !visibleSet.has(model))
    return
  }
  const next = new Set(models.value)
  for (const model of filteredOptions.value) {
    if (next.size >= 1000) break
    next.add(model)
  }
  models.value = [...next]
}

watch(models, items => {
  if (!items.includes(defaultModel.value)) defaultModel.value = items[0] ?? ''
})

function resetDiscovery() {
  discoveryRequest?.abort()
  discoveryRequest = undefined
  discovering.value = false
  discoveryError.value = ''
  catalog.value = null
  search.value = ''
}

watch([base, apiKey], resetDiscovery, { flush: 'sync' })
watch(base, () => {
  models.value = base.value === saved.value?.baseURL ? [...saved.value.models] : []
  defaultModel.value = base.value === saved.value?.baseURL ? saved.value.defaultModel : ''
}, { flush: 'sync' })

async function request(method: 'GET' | 'PUT' | 'POST', data?: object, signal?: AbortSignal) {
  const token = localStorage.getItem('tpcoworkhub.token') || ''
  const path = '/tpcoworkapi/admin/model-fallback' + (method === 'POST' ? '/models' : '')
  return fetch(apiUrl(path), {
    method, cache: 'no-store', signal,
    headers: { Authorization: `Bearer ${token}`, ...(data ? { 'Content-Type': 'application/json' } : {}) },
    body: data ? JSON.stringify(data) : undefined,
  })
}

function fill(settings: Settings, knownCatalog: string[] | null = null) {
  saved.value = settings
  enabled.value = settings.enabled
  providerName.value = settings.providerName
  baseURL.value = settings.baseURL
  apiKey.value = ''
  models.value = [...settings.models]
  catalog.value = knownCatalog
  defaultModel.value = settings.defaultModel
}

async function load() {
  resetDiscovery()
  loading.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await request('GET')
    if (!response.ok) throw new Error()
    fill(await response.json())
    conflict.value = false
  } catch {
    saved.value = undefined
    error.value = '无法读取兜底配置。'
  } finally {
    loading.value = false
  }
}

async function discover() {
  if (!saved.value || !canDiscover.value) return
  const controller = new AbortController()
  discoveryRequest = controller
  discovering.value = true
  discoveryError.value = ''
  try {
    const response = await request('POST', {
      revision: saved.value.revision, baseURL: base.value, apiKey: apiKey.value,
    }, controller.signal)
    if (discoveryRequest !== controller) return
    if (!response.ok) {
      switch (response.status) {
        case 400: discoveryError.value = '请检查 API 地址和密钥。'; break
        case 409:
          conflict.value = true
          error.value = '配置已被其他管理员修改，请重新读取。'
          break
        case 422: discoveryError.value = '供应商拒绝了请求，请检查密钥和模型列表权限。'; break
        case 424: discoveryError.value = '此地址未提供模型列表，请检查供应商的 API 基础地址。'; break
        case 504: discoveryError.value = '获取模型超时，请重试。'; break
        default: discoveryError.value = '无法获取模型列表，请检查供应商服务。'
      }
      return
    }
    const result: { models?: unknown } = await response.json()
    if (discoveryRequest !== controller) return
    if (!Array.isArray(result.models) || !result.models.every(model => typeof model === 'string')) throw new Error()
    const available: string[] = result.models
    const previous = models.value
    const selected = previous.filter(model => available.includes(model))
    catalog.value = available
    search.value = ''
    models.value = !selected.length && available.length === 1 ? [...available] : selected
    if (previous.some(model => !available.includes(model))) {
      discoveryError.value = '供应商未返回部分已选模型，请核对当前选择。'
    }
  } catch {
    if (discoveryRequest === controller) discoveryError.value = '无法获取模型列表，请检查供应商服务。'
  } finally {
    if (discoveryRequest === controller) {
      discoveryRequest = undefined
      discovering.value = false
    }
  }
}

async function save() {
  if (!saved.value || saving.value || !canSave.value) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await request('PUT', {
      revision: saved.value.revision, enabled: enabled.value, providerName: providerName.value,
      baseURL: base.value, apiKey: apiKey.value, models: models.value, defaultModel: defaultModel.value,
    })
    if (response.status === 409) {
      conflict.value = true
      error.value = '配置已被其他管理员修改，请重新读取。'
    } else if (response.status === 400) {
      error.value = '请检查供应商地址、API 密钥和默认模型。'
    } else {
      if (!response.ok) throw new Error()
      fill(await response.json(), catalog.value)
      notice.value = '兜底配置已保存。'
    }
  } catch {
    error.value = '无法保存兜底配置。'
  } finally {
    saving.value = false
  }
}

onMounted(load)
onBeforeUnmount(resetDiscovery)
</script>

<style scoped>
.fallback-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 18px;
  align-items: start;
}

.fallback-fields {
  min-width: 0;
  margin: 0;
  border: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.fallback-toggle-box {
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

.fallback-toggle-box.active {
  border-color: var(--adm-primary-border);
  background: var(--adm-primary-soft);
}

.fallback-toggle-box strong {
  display: block;
  font-size: 13.5px;
  font-weight: 640;
  color: var(--adm-ink);
}

.fallback-toggle-box p {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--adm-ink-3);
}

.toggle-control {
  position: relative;
  display: inline-flex;
  align-items: center;
  flex-shrink: 0;
}

.toggle-control input {
  position: absolute;
  opacity: 0;
  width: 40px;
  height: 22px;
  margin: 0;
  cursor: pointer;
}

.toggle-track {
  width: 40px;
  height: 22px;
  border-radius: 999px;
  background: #cbd5e1;
  position: relative;
  transition: background 0.18s ease;
}

.toggle-track::after {
  content: '';
  position: absolute;
  top: 2px;
  left: 2px;
  width: 18px;
  height: 18px;
  border-radius: 999px;
  background: #ffffff;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.25);
  transition: transform 0.18s ease;
}

.toggle-control input:checked + .toggle-track {
  background: var(--adm-primary);
}

.toggle-control input:checked + .toggle-track::after {
  transform: translateX(18px);
}

.toggle-control input:focus-visible + .toggle-track {
  outline: 2px solid var(--adm-primary);
  outline-offset: 2px;
}

.fallback-models {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--adm-border);
  background: var(--adm-canvas);
}

.fallback-models-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.fallback-models-head h3 {
  margin: 0;
  font-size: 13.5px;
  font-weight: 640;
  color: var(--adm-ink);
}

.fallback-models-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.fallback-hint {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--adm-ink-3);
}

.fallback-field-note {
  font-size: 12px;
  color: var(--adm-ink-3);
}

.fallback-empty-hint {
  margin: 0;
  padding: 16px 12px;
  border-radius: 8px;
  border: 1px dashed var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-3);
  font-size: 12.5px;
  text-align: center;
}

.fallback-model-search {
  max-width: none;
  width: 100%;
}

.fallback-model-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid var(--adm-border);
  border-radius: 8px;
  background: var(--adm-surface);
}

.fallback-model-list li + li {
  border-top: 1px solid var(--adm-border-subtle);
}

.fallback-model-list label {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  cursor: pointer;
  transition: background 0.12s ease;
}

.fallback-model-list label:hover {
  background: #f8fafc;
}

.fallback-model-list label span {
  overflow-wrap: anywhere;
  min-width: 0;
}

.fallback-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 12px;
  border-top: 1px solid var(--adm-border-subtle);
}

.fallback-status-list {
  margin: 0;
  display: grid;
  gap: 14px;
}

.fallback-status-list dt {
  font-size: 12px;
  color: var(--adm-ink-3);
}

.fallback-status-list dd {
  margin: 3px 0 0;
  font-size: 13px;
  font-weight: 560;
  color: var(--adm-ink);
}

.fallback-break {
  word-break: break-all;
}

@media (max-width: 1024px) {
  .fallback-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
