<template>
  <main class="login-page">
    <form class="login-panel" @submit.prevent="handleLogin">
      <div>
        <h1>登录如意Hub</h1>
        <p>登录后可以发布和管理技能包。</p>
      </div>

      <label>
        <span>用户名</span>
        <input v-model="username" type="text" autocomplete="username" required />
      </label>

      <label>
        <span>密码</span>
        <input v-model="password" type="password" autocomplete="current-password" required />
      </label>

      <p v-if="error" class="login-error">{{ error }}</p>

      <button type="submit" class="login-submit" :disabled="loading">
        {{ loading ? '登录中...' : '登录' }}
      </button>
    </form>
  </main>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { checkAuth } from '../lib/auth'

const router = useRouter()
const username = ref('')
const password = ref('')
const error = ref('')
const loading = ref(false)

const handleLogin = async () => {
  error.value = ''
  loading.value = true
  try {
    const res = await fetch('/api/users/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: username.value, passwordHash: password.value })
    })
    const body = await res.json()
    if (!res.ok || body.code !== 200) throw new Error(body.message || '登录失败')
    localStorage.setItem('prompthub.token', body.data.token)
    await checkAuth()
    router.push('/')
  } catch (err: any) {
    error.value = err.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: calc(100vh - 56px);
  display: grid;
  place-items: center;
  padding: 32px 16px;
}

.login-panel {
  width: min(100%, 380px);
  display: grid;
  gap: 18px;
  padding: 28px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 8px;
  box-shadow: var(--shadow);
}

.login-panel h1 {
  margin: 0 0 6px;
  font-size: 24px;
  font-weight: 800;
  color: var(--ink);
}

.login-panel p {
  margin: 0;
  color: var(--ink-soft);
  font-size: 14px;
}

.login-panel label {
  display: grid;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink);
}

.login-panel input {
  height: 40px;
  padding: 0 12px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--surface-muted);
  color: var(--ink);
  outline: none;
}

.login-panel input:focus {
  border-color: var(--ink);
}

.login-error {
  padding: 10px 12px;
  border: 1px solid var(--status-error-fg);
  border-radius: 8px;
  color: var(--status-error-fg) !important;
  background: var(--status-error-bg);
}

.login-submit {
  height: 42px;
  border: 0;
  border-radius: 8px;
  background: var(--ink);
  color: var(--bg);
  font-weight: 800;
  cursor: pointer;
}

.login-submit:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
</style>
