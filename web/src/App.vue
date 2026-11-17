<template>
  <div class="app-shell">
    <header class="site-header">
      <div class="header-inner">
        <router-link to="/" class="brand" :aria-label="t('tpcoworkhub 首页')">
          <span class="brand-icon"><Blocks :size="23" :stroke-width="2.4" /></span>
          <span>tpcoworkhub<span class="brand-period">.</span></span>
        </router-link>
        <nav class="main-nav" :aria-label="t('主导航')">
          <router-link
            :to="{ path: '/', hash: '#skill-library' }"
            :class="{ active: route.path === '/' }"
            @click="scrollToLibrary"
            >{{ t('技能广场') }}</router-link
          >
          <router-link v-if="currentUser?.role === 'admin'" to="/admin/review" active-class="active"
            >{{ t('审核管理') }}</router-link
          >
        </nav>
        <div class="header-actions">
          <label class="language-switch">
            <Languages :size="16" aria-hidden="true" />
            <select
              :value="locale"
              aria-label="语言 / Language"
              @change="setLocale(($event.target as HTMLSelectElement).value)"
            >
              <option v-for="language in supportedLocales" :key="language.value" :value="language.value">
                {{ language.label }}
              </option>
            </select>
          </label>
          <router-link to="/skills/publish" class="button button-dark header-publish"
            :aria-label="t('发布 Skill')"
            ><Plus :size="15" /><span class="publish-label">{{ t('发布 Skill') }}</span></router-link
          >
          <template v-if="currentUser">
            <span class="user-avatar" :title="currentUser.username">{{
              currentUser.username.slice(0, 1).toUpperCase()
            }}</span>
            <button class="button button-ghost logout-button" @click="logout">{{ t('退出') }}</button>
          </template>
          <router-link
            v-else
            :to="{ name: 'login', query: { redirect: route.fullPath } }"
            class="button button-outline"
            >{{ t('登录') }} <ArrowUpRight :size="14"
          /></router-link>
        </div>
      </div>
    </header>
    <main class="app-main">
      <router-view :key="String(route.name || '') + String(route.params.owner || '') + String(route.params.slug || route.params.name || '')" />
    </main>
    <footer class="site-footer">
      <div class="footer-inner">
        <router-link to="/" class="brand footer-brand"
          ><span class="brand-icon"><Blocks :size="19" /></span> tpcoworkhub<span class="brand-period"
            >.</span
          ></router-link
        >
        <span>{{ t('让每一份专业能力，都能被发现与复用。') }}</span>
        <small>© {{ new Date().getFullYear() }} tpcoworkhub</small>
      </div>
    </footer>
  </div>
</template>
<script setup lang="ts">
import { locale, setLocale, supportedLocales, t } from './lib/i18n'
import { onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { Blocks, Plus, ArrowUpRight, Languages } from 'lucide-vue-next'
import { currentUser, checkAuth, logout } from './lib/auth'
const route = useRoute()
// The router ignores a link to the current page, so scroll here when already on the library page.
function scrollToLibrary() {
  if (route.path === '/') document.getElementById('skill-library')?.scrollIntoView({ behavior: 'smooth' })
}
onMounted(() => {
  checkAuth()
})
</script>
