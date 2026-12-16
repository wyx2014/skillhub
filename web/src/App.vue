<template>
  <RouterView v-if="route.meta.requiresAdmin" />
  <div v-else class="app-shell">
    <header class="site-header">
      <div class="header-inner">
        <router-link to="/" class="brand" :aria-label="t('TP Cowork 首页')">
          <span class="brand-icon"><Blocks :size="23" :stroke-width="2.4" /></span>
          <span>TP Cowork</span>
        </router-link>
        <nav class="main-nav" :aria-label="t('主导航')">
          <router-link
            :to="{ path: '/', query: route.name === 'home' ? route.query : {}, hash: '#skill-library' }"
            :class="{ active: route.path === '/' }"
            @click="scrollToLibrary"
            >{{ t('技能广场') }}</router-link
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
          <router-link to="/skills/publish" class="button button-outline header-publish"
            :aria-label="t('发布 Skill')"
            ><Plus :size="15" /><span class="publish-label">{{ t('发布 Skill') }}</span></router-link
          >
          <details v-if="currentUser" class="hub-account-menu">
            <summary class="user-avatar" :aria-label="currentUser.username" :title="currentUser.username">
              {{ currentUser.username.slice(0, 1).toUpperCase() }}
            </summary>
            <div class="hub-account-popover">
              <router-link v-if="currentUser.role === 'admin'" :to="{ name: 'admin' }">
                <LayoutDashboard :size="16" />{{ t('管理后台') }}
              </router-link>
              <button type="button" @click="logout"><LogOut :size="16" />{{ t('退出') }}</button>
            </div>
          </details>
          <router-link
            v-else-if="route.name !== 'login'"
            :to="{ name: 'login', query: { redirect: route.fullPath } }"
            class="button button-dark"
            >{{ t('登录') }} <ArrowUpRight :size="14"
          /></router-link>
        </div>
      </div>
    </header>
    <main class="app-main">
      <router-view :key="route.name === 'publish' ? route.fullPath : route.path" />
    </main>
    <footer class="site-footer">
      <div class="footer-inner">
        <router-link to="/" class="brand footer-brand"
          ><span class="brand-icon"><Blocks :size="19" /></span> TP Cowork</router-link
        >
        <span>{{ t('让每一份专业能力，都能被发现与复用。') }}</span>
        <small>© {{ new Date().getFullYear() }} TP Cowork</small>
      </div>
    </footer>
  </div>
</template>
<script setup lang="ts">
import { locale, setLocale, supportedLocales, t } from './lib/i18n'
import { onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { Blocks, Plus, ArrowUpRight, Languages, LayoutDashboard, LogOut } from 'lucide-vue-next'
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
<style scoped>
.hub-account-menu { position: relative; }
.hub-account-menu summary { cursor: pointer; list-style: none; }
.hub-account-menu summary::-webkit-details-marker { display: none; }
.hub-account-popover {
  position: absolute; inset: calc(100% + 8px) 0 auto auto; z-index: 30; min-width: 160px;
  padding: 5px; border: 1px solid #e2e8f0; border-radius: 10px; background: white;
  box-shadow: 0 8px 24px #0f172a1a;
}
.hub-account-popover :is(a, button) {
  display: flex; align-items: center; gap: 8px; width: 100%; padding: 9px 12px;
  color: #1e293b; text-align: left; border-radius: 6px;
}
.hub-account-popover :is(a, button):hover { background: #f1f5f9; }
</style>
