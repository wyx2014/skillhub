<template>
  <div class="app-shell" style="display: flex; flex-direction: column; min-height: 100vh;">
    <!-- 导航栏 -->
    <header class="app-navbar">
      <div class="app-navbar-inner">
        <!-- Logo -->
        <router-link to="/" class="app-navbar-logo" style="text-decoration:none;">
          <span class="app-navbar-logo-icon">如</span>
          <span class="app-navbar-logo-text">如意Hub</span>
        </router-link>

        <!-- 导航链接 -->
        <nav class="app-navbar-nav">
          <router-link to="/" class="navbar-calm-rail-link" active-class="active-tab-link">探索技能</router-link>
          <router-link to="/skills/publish" class="navbar-calm-rail-link" active-class="active-tab-link">发布技能</router-link>
          <router-link
            v-if="currentUser?.role === 'admin'"
            to="/admin/review"
            class="navbar-calm-rail-link navbar-admin-link"
            active-class="active-tab-link"
          >
            <span class="navbar-admin-dot"></span>
            技能审核
          </router-link>
        </nav>

        <!-- 右侧弹性空间 -->
        <div style="flex:1;"></div>

        <!-- 用户操作 -->
        <div class="app-navbar-actions">
          <template v-if="currentUser">
            <span class="app-navbar-avatar">
              {{ currentUser.username.slice(0, 2).toUpperCase() }}
            </span>
            <span class="app-navbar-username">@{{ currentUser.username }}</span>
            <button class="github-sign-in-button" @click="handleLogout">退出登录</button>
          </template>
          <router-link v-else to="/login" class="github-sign-in-button" style="text-decoration:none;">登录</router-link>
        </div>
      </div>
    </header>

    <main class="app-shell-main" style="flex: 1; min-width: 0;">
      <router-view />
    </main>

  </div>
</template>

<script setup lang="ts">
import { onMounted } from 'vue'
import { currentUser, checkAuth, logout } from './lib/auth'

const handleLogout = () => {
  logout()
}

onMounted(() => {
  document.documentElement.dataset.themeFamily = 'ruyi'
  document.documentElement.dataset.theme = 'light'
  document.documentElement.dataset.themeResolved = 'light'
  document.documentElement.classList.remove('dark')
  
  checkAuth()
})
</script>

<style>
/* ===== 导航栏 ===== */
.app-navbar {
  position: sticky;
  top: 0;
  z-index: 100;
  background: rgba(249, 249, 249, 0.85);
  border-bottom: 1px solid rgba(0, 0, 0, 0.07);
  backdrop-filter: blur(16px) saturate(1.6);
  -webkit-backdrop-filter: blur(16px) saturate(1.6);
}

.app-navbar-inner {
  max-width: var(--page-max, 1280px);
  margin: 0 auto;
  padding: 0 24px;
  height: 56px;
  display: flex;
  align-items: center;
  gap: 8px;
}

/* Logo */
.app-navbar-logo {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  margin-right: 8px;
}

.app-navbar-logo-icon {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: var(--ink, #111);
  color: #fff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-weight: 800;
  font-size: 14px;
  flex-shrink: 0;
  transition: opacity 0.15s;
}

.app-navbar-logo:hover .app-navbar-logo-icon {
  opacity: 0.82;
}

.app-navbar-logo-text {
  font-weight: 700;
  font-size: 15px;
  color: var(--ink, #111);
  letter-spacing: -0.01em;
}

/* 导航链接容器 */
.app-navbar-nav {
  display: flex;
  align-items: center;
  gap: 2px;
}

/* 导航链接 */
.navbar-calm-rail-link {
  position: relative;
  display: inline-flex;
  align-items: center;
  padding: 5px 12px;
  border-radius: 8px;
  color: color-mix(in srgb, var(--ink-soft, #555) 90%, transparent);
  font-size: 0.875rem;
  font-weight: 450;
  line-height: 1;
  text-decoration: none;
  white-space: nowrap;
  transition: color 0.15s ease, background 0.15s ease;
}

.navbar-calm-rail-link:hover {
  color: var(--ink, #111);
  background: color-mix(in srgb, var(--ink, #111) 5%, transparent);
  text-decoration: none;
}

/* Active nav link */
.navbar-calm-rail-link.router-link-exact-active,
.navbar-calm-rail-link.router-link-active.active-tab-link,
.navbar-calm-rail-link.active-tab-link {
  color: var(--ink, #111) !important;
  font-weight: 560;
  background: color-mix(in srgb, var(--ink, #111) 7%, transparent) !important;
}

/* 用户操作区 */
.app-navbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.app-navbar-avatar {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--accent, #6366f1);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
  flex-shrink: 0;
  letter-spacing: 0.02em;
}

.app-navbar-username {
  font-size: 13px;
  color: var(--ink-soft, #666);
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 管理员专属链接 */
.navbar-admin-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.navbar-admin-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #7c3aed;
  flex-shrink: 0;
  box-shadow: 0 0 0 2px rgba(124, 58, 237, 0.2);
}

.navbar-admin-link:hover .navbar-admin-dot,
.navbar-admin-link.active-tab-link .navbar-admin-dot {
  box-shadow: 0 0 0 3px rgba(124, 58, 237, 0.25);
}

.ml-2 { margin-left: 0.5rem; }

</style>
