<template>
  <div class="login-layout page-container">
    <section class="login-story">
      <span class="eyebrow">YOUR NEXT SUPERPOWER STARTS HERE</span>
      <h1>{{ t('好用的技能，') }}<br />{{ t('让每一天') }}<br /><span>{{ t('多一点可能。') }}</span></h1>
      <p>{{ t('加入 TP Cowork，与创作者一起') }}<br />{{ t('发现、分享与复用专业能力。') }}</p>
      <div class="login-illustration" aria-hidden="true">
        <span class="login-piece piece-one">✳</span><span class="login-piece piece-two">↗</span
        ><span class="login-piece piece-three">⌘</span
        ><span class="login-art-label">SMALL SKILLS. BIG POSSIBILITIES.</span>
      </div>
    </section>
    <section class="login-form-area">
      <form class="login-panel" @submit.prevent="handleLogin">
        <span class="eyebrow">WELCOME TO TP COWORK</span>
        <h2>{{ t('欢迎回来') }}<span>{{ t('。') }}</span></h2>
        <p class="login-description">{{ t('登录，开启你的下一段创造。') }}</p>
        <label class="field"
          ><span>{{ t('用户名') }}</span
          ><input
            v-model="username"
            type="text"
            autocomplete="username"
            :placeholder="t('输入你的用户名')"
            required
            autofocus /></label
        ><label class="field"
          ><span>{{ t('密码') }}</span
          ><input
            v-model="password"
            type="password"
            autocomplete="current-password"
            :placeholder="t('输入你的密码')"
            required
        /></label>
        <p v-if="error" class="notice error" role="alert">{{ t(error) }}</p>
        <button type="submit" class="button button-purple login-submit" :disabled="loading">
          {{ loading ? t('正在登录…') : t('登录 TP Cowork') }}<span aria-hidden="true">↗</span></button
        ><p class="login-account-hint">{{ t('还没有账号？请联系管理员开通。') }}</p>
        <router-link to="/" class="login-back">{{ t('← 先去技能广场逛逛') }}</router-link>
      </form>
    </section>
  </div>
</template>
<script setup lang="ts">
import { t } from '../lib/i18n'
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { useRoute } from 'vue-router'
import { checkAuth } from '../lib/auth'
import { apiUrl } from '../lib/api-url'
import { encryptLoginPassword, LOGIN_BASIC_AUTH } from '../lib/login-encryption'

const router = useRouter()
const route = useRoute()
const username = ref('')
const password = ref('')
const error = ref('')
const loading = ref(false)

const handleLogin = async () => {
  error.value = ''
  loading.value = true
  try {
    const res = await fetch(apiUrl('/tpcoworkapi/users/login'), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: LOGIN_BASIC_AUTH },
      body: JSON.stringify({ username: username.value.trim(), passwordHash: encryptLoginPassword(password.value) }),
    })
    const body = await res.json()
    if (!res.ok || body.code !== 200) throw new Error(body.message || '登录失败')
    const accessToken = body.data?.accessToken ?? body.data?.token
    if (typeof accessToken !== 'string' || !accessToken.trim()) throw new Error('登录响应缺少有效凭证')
    localStorage.setItem('tpcoworkhub.token', accessToken)
    await checkAuth()
    const target = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    const redirect = target.startsWith('/') && !target.startsWith('//') ? target : '/'
    await router.replace(router.resolve(redirect).name === 'login' ? '/' : redirect)
  } catch (err: any) {
    error.value = err.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>
<style scoped>
.login-layout {
  max-width: 1100px;
  min-height: calc(100vh - 167px);
  display: grid;
  grid-template-columns: 1fr 1fr;
  align-items: center;
  gap: 90px;
  padding: 52px 0;
}
.login-story {
  position: relative;
  padding: 35px;
  background: #f7f5fc;
  border: 1px solid #f0ebf7;
  border-radius: 18px;
  min-height: 515px;
  overflow: hidden;
}
.login-story .eyebrow {
  font-size: 12px;
}
.login-story h1 {
  font-size: 42px;
  font-weight: 650;
  line-height: 1.5;
  margin: 23px 0 17px;
  letter-spacing: -1px;
  color: var(--ink-soft);
}
.login-story h1 > span {
  color: var(--ink-soft);
}
.login-story p {
  font-size: 12px;
  line-height: 1.95;
  color: var(--ink-soft);
}
.login-illustration {
  height: 150px;
  position: relative;
  margin-top: 10px;
}
.login-piece {
  display: grid;
  place-items: center;
  position: absolute;
  width: 90px;
  height: 90px;
  border-radius: 20px;
  font-size: 50px;
}
.piece-one {
  background: #e8e0f4;
  color: var(--ink-soft);
  left: 5px;
  top: 23px;
  transform: rotate(-12deg);
}
.piece-two {
  background: #eeecdc;
  color: var(--ink-soft);
  left: 98px;
  top: 2px;
  transform: rotate(9deg);
}
.piece-three {
  background: #f0e3e8;
  color: var(--ink-soft);
  left: 195px;
  top: 29px;
  transform: rotate(-7deg);
}
.login-art-label {
  position: absolute;
  bottom: -9px;
  left: 0;
  font: 12px var(--font-mono);
  color: var(--ink-soft);
  letter-spacing: 1.2px;
}
.login-panel {
  width: 100%;
  max-width: 345px;
  margin: auto;
  display: flex;
  flex-direction: column;
  gap: 21px;
}
.login-panel > .eyebrow {
  font-size: 12px;
}
.login-panel h2 {
  font-size: 31px;
  font-weight: 600;
  color: var(--ink-soft);
  margin: 0;
  letter-spacing: -1px;
}
.login-panel h2 > span {
  color: var(--ink-soft);
}
.login-description {
  font-size: 12px;
  color: var(--ink-soft);
  margin: -12px 0 7px;
}
.login-submit {
  margin-top: 5px;
  padding: 13px;
  min-height: 45px;
  justify-content: space-between;
  font-size: 12px;
}
.login-account-hint {
  margin: 14px 0 0;
  text-align: center;
  color: var(--ink-soft);
  font-size: 12px;
}
.login-back {
  text-align: center;
  font-size: 12px;
  color: var(--ink-soft);
  margin-top: 3px;
}
.login-panel .notice {
  margin: 0;
  font-size: 12px;
}
@media (max-width: 850px) {
  .login-layout {
    gap: 30px;
  }
  .login-story {
    padding: 28px;
  }
  .login-story h1 {
    font-size: 34px;
  }
  .login-piece {
    width: 75px;
    height: 75px;
  }
  .piece-two {
    left: 80px;
  }
  .piece-three {
    left: 160px;
  }
}
@media (max-width: 640px) {
  .login-layout {
    display: block;
    padding: 48px 15px 65px;
    min-height: calc(100vh - 150px);
  }
  .login-story {
    display: none;
  }
  .login-form-area {
    padding: 20px 0;
  }
  .login-panel {
    gap: 23px;
  }
}
.login-story h1,
.login-panel h2 {
  color: var(--ink);
}
.login-story h1 > span,
.login-panel h2 > span {
  color: var(--accent);
}
</style>
