<template>
  <main class="authorize-page">
    <section class="authorize-panel" aria-labelledby="authorize-title">
      <h1 id="authorize-title">{{ t('登录 TP Cowork') }}</h1>
      <template v-if="result === 'signed_in'">
        <p role="status">{{ t('登录成功，请返回 TP Cowork。') }}</p>
      </template>
      <template v-else-if="result === 'cancelled'">
        <p role="status">{{ t('已取消登录，可以关闭此页面。') }}</p>
      </template>
      <template v-else>
        <p v-if="redirecting" role="status">{{ t('正在前往登录…') }}</p>
        <p v-else-if="checking" role="status">{{ t('正在检查登录状态…') }}</p>
        <template v-else-if="request && currentUser">
          <p>{{ t('使用以下 TP Cowork 账号登录 TP Cowork：') }}</p>
          <div class="authorize-account">
            <strong>{{ currentUser.name || currentUser.username }}</strong>
            <span>@{{ currentUser.username }}</span>
          </div>
          <button type="button" class="authorize-confirm" :disabled="loading" @click="confirm">
            {{ loading ? t('正在登录…') : t('确认登录') }}
          </button>
          <button type="button" class="authorize-secondary" :disabled="loading" @click="useAnotherAccount">{{ t('使用其他账号') }}</button>
          <button type="button" class="authorize-secondary" :disabled="loading" @click="cancel">{{ t('取消') }}</button>
        </template>
        <p v-if="error" role="alert" class="authorize-error">{{ t(error) }}</p>
        <template v-if="ssoAuthFailed && request && !checking && !redirecting">
          <button v-if="resolvedSsoUrl" type="button" class="authorize-confirm" :disabled="loading" @click="retrySsoLogin">
            {{ t('重新前往统一登录') }}
          </button>
          <button
            type="button"
            :class="resolvedSsoUrl ? 'authorize-secondary' : 'authorize-confirm'"
            :disabled="loading"
            @click="goLocalLogin"
          >
            {{ t('使用账号密码登录') }}
          </button>
        </template>
      </template>
    </section>
  </main>
</template>

<script setup lang="ts">
import { t } from '../lib/i18n'
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { checkAuth, currentUser, token, logout } from '../lib/auth'
import {
  buildDesktopAuthorizeRedirect,
  clearPendingDesktopAuth,
  fetchDesktopSsoConfig,
  isSsoReturnQuery,
  resolveDesktopAuthRequest,
  resolveDesktopSsoUrl,
  savePendingDesktopAuth,
} from '../lib/desktop-auth'

const route = useRoute()
const router = useRouter()
const resolution = resolveDesktopAuthRequest(route.query)
const request = resolution.status === 'ok' ? resolution.request : null
const fromSso = isSsoReturnQuery(route.query)
const checking = ref(true)
const redirecting = ref(false)
const loading = ref(false)
const error = ref('')
const ssoAuthFailed = ref(false)
const resolvedSsoUrl = ref<string | null>(null)
const result = ref<'signed_in' | 'cancelled' | null>(null)
const lifetime = new AbortController()
let verifiedToken: string | null = null
let cachedConfiguredSsoUrl: string | null | undefined

async function resolveEffectiveSsoUrl(): Promise<string | null> {
  if (cachedConfiguredSsoUrl === undefined) {
    cachedConfiguredSsoUrl = await fetchDesktopSsoConfig({ signal: lifetime.signal })
  }
  return resolveDesktopSsoUrl(window.location.hostname, cachedConfiguredSsoUrl)
}

function goLocalLogin() {
  if (!request) return
  return router.replace({ name: 'login', query: { redirect: buildDesktopAuthorizeRedirect(request) } })
}

async function redirectToLogin() {
  if (!request) return
  redirecting.value = true
  error.value = ''
  ssoAuthFailed.value = false
  const ssoUrl = await resolveEffectiveSsoUrl()
  if (lifetime.signal.aborted) return
  if (ssoUrl) {
    savePendingDesktopAuth(request)
    window.location.replace(ssoUrl)
    return
  }
  await goLocalLogin()
}

function retrySsoLogin() {
  if (!request || !resolvedSsoUrl.value || loading.value || redirecting.value) return
  redirecting.value = true
  error.value = ''
  ssoAuthFailed.value = false
  savePendingDesktopAuth(request)
  window.location.replace(resolvedSsoUrl.value)
}

onBeforeUnmount(() => lifetime.abort())
onMounted(async () => {
  if (!request) {
    checking.value = false
    error.value = resolution.status === 'expired'
      ? '登录请求已过期，请从 TP Cowork 重新发起登录。'
      : '登录请求无效，请从 TP Cowork 重新发起登录。'
    return
  }
  await checkAuth()
  if (lifetime.signal.aborted) return
  if (!currentUser.value || !token.value) {
    if (fromSso) {
      resolvedSsoUrl.value = await resolveEffectiveSsoUrl()
      if (lifetime.signal.aborted) return
      ssoAuthFailed.value = true
      error.value = '统一登录凭证校验失败，请重新登录或联系管理员。'
      checking.value = false
      return
    }
    await redirectToLogin()
    return
  }
  verifiedToken = token.value
  checking.value = false
})

async function submit(action: 'confirm' | 'cancel') {
  if (!request || loading.value || redirecting.value) return
  let currentToken: string | null = null
  try {
    currentToken = localStorage.getItem('tpcoworkhub.token')
  } catch {
    currentToken = null
  }
  if (action === 'confirm' && (!currentUser.value || !currentToken || currentToken !== verifiedToken)) {
    await redirectToLogin()
    return
  }
  loading.value = true
  error.value = ''
  if (action === 'cancel') {
    clearPendingDesktopAuth()
  }
  try {
    const response = await fetch(request.callback, {
      method: 'POST', credentials: 'omit', signal: lifetime.signal,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ action, state: request.state, ...(action === 'confirm' ? { token: currentToken } : {}) }),
    })
    const body: unknown = await response.json()
    const expected = action === 'confirm' ? 'signed_in' : 'cancelled'
    if (!response.ok || typeof body !== 'object' || body === null || !('status' in body) || body.status !== expected) {
      throw new Error('Authorization rejected')
    }
    clearPendingDesktopAuth()
    result.value = expected
  } catch {
    if (!lifetime.signal.aborted) error.value = '登录未完成，请返回 TP Cowork 重新点击登录，并允许浏览器连接本机应用。'
  } finally {
    loading.value = false
  }
}

const confirm = () => submit('confirm')
const cancel = () => submit('cancel')
async function useAnotherAccount() {
  if (loading.value || redirecting.value) return
  logout()
  await redirectToLogin()
}
</script>

<style scoped>
.authorize-page { min-height: calc(100vh - 56px); display: grid; place-items: center; padding: 32px 16px; }
.authorize-panel { width: min(100%, 400px); display: grid; gap: 18px; padding: 28px; background: var(--surface); border: 1px solid var(--line); border-radius: 8px; box-shadow: var(--shadow); }
.authorize-panel h1 { margin: 0; font-size: 24px; color: var(--ink); }
.authorize-panel p { margin: 0; color: var(--ink-soft); font-size: 14px; }
.authorize-account { display: grid; gap: 6px; padding: 16px; background: var(--surface-muted); border-radius: 8px; color: var(--ink); }
.authorize-account span { font-size: 13px; color: var(--ink-soft); }
.authorize-confirm, .authorize-secondary { min-height: 42px; border-radius: 8px; cursor: pointer; font-weight: 700; }
.authorize-confirm { border: 0; background: var(--ink); color: var(--bg); }
.authorize-secondary { border: 1px solid var(--line); background: var(--surface); color: var(--ink); }
button:disabled { opacity: 0.55; cursor: not-allowed; }
.authorize-panel .authorize-error { color: var(--status-error-fg); }
</style>
