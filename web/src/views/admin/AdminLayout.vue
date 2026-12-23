<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  Blocks,
  ChevronRight,
  ClipboardCheck,
  Flag,
  Globe,
  Languages,
  Lightbulb,
  LogOut,
  Package,
  Plug,
  Server,
  ShieldCheck,
  Users,
} from 'lucide-vue-next'
import { currentUser, logout } from '../../lib/auth'
import { locale, setLocale, supportedLocales, t } from '../../lib/i18n'
import '../../styles/admin.css'

const route = useRoute()
const router = useRouter()

const navGroups = [
  {
    title: '运行监控',
    items: [
      { name: 'admin-online-users', label: '在线用户', icon: Users },
    ],
  },
  {
    title: '用户反馈',
    items: [
      { name: 'admin-issues', label: '问题上报', icon: Flag },
      { name: 'admin-features', label: '产品需求', icon: Lightbulb },
    ],
  },
  {
    title: '内容与服务',
    items: [
      { name: 'admin-review', label: '审核管理', icon: ClipboardCheck },
      { name: 'admin-skill-auth', label: 'Skill 白名单', icon: ShieldCheck },
      { name: 'admin-mcp', label: 'MCP 管理', icon: Plug },
      { name: 'admin-model-fallback', label: '模型兜底', icon: Server },
      { name: 'admin-web-search', label: '网页搜索', icon: Globe },
      { name: 'admin-client-releases', label: '客户端版本', icon: Package },
    ],
  },
]

const currentSection = computed(() => {
  for (const group of navGroups) {
    const found = group.items.find(item => item.name === route.name)
    if (found) return { group: group.title, label: found.label }
  }
  return { group: '管理后台', label: '管理后台' }
})

const adminInitial = computed(() => (currentUser.value?.username?.trim().slice(0, 1) || 'A').toUpperCase())

function handleLogout() {
  logout()
  void router.replace({ name: 'login' })
}
</script>

<template>
  <div class="adm-shell">
    <aside class="adm-sidebar">
      <RouterLink :to="{ name: 'admin' }" class="adm-brand">
        <span class="adm-brand-mark" aria-hidden="true">
          <Blocks :size="18" :stroke-width="2.2" />
        </span>
        <span class="adm-brand-copy">
          <strong>TP Cowork</strong>
          <small>{{ t('管理控制台') }}</small>
        </span>
      </RouterLink>

      <nav class="adm-nav" :aria-label="t('管理后台')">
        <div v-for="group in navGroups" :key="group.title" class="adm-nav-group">
          <div class="adm-nav-group-title">{{ t(group.title) }}</div>
          <div class="adm-nav-links">
            <RouterLink
              v-for="item in group.items"
              :key="item.name"
              :to="{ name: item.name }"
              class="adm-nav-link"
            >
              <component :is="item.icon" :size="16" class="adm-nav-icon" />
              <span>{{ t(item.label) }}</span>
            </RouterLink>
          </div>
        </div>
      </nav>

      <div class="adm-sidebar-foot">
        <RouterLink to="/" class="adm-exit-link">
          <ArrowLeft :size="15" />
          <span>{{ t('返回技能中心') }}</span>
        </RouterLink>
      </div>
    </aside>

    <div class="adm-main">
      <header class="adm-topbar">
        <div class="adm-breadcrumb" aria-label="Breadcrumb">
          <span class="adm-crumb-root">{{ t('管理后台') }}</span>
          <ChevronRight :size="14" class="adm-crumb-sep" aria-hidden="true" />
          <span class="adm-crumb-group">{{ t(currentSection.group) }}</span>
          <ChevronRight :size="14" class="adm-crumb-sep" aria-hidden="true" />
          <strong class="adm-crumb-current">{{ t(currentSection.label) }}</strong>
        </div>

        <div class="adm-topbar-actions">
          <label class="adm-locale-select">
            <Languages :size="14" aria-hidden="true" />
            <select
              :value="locale"
              aria-label="语言 / Language"
              @change="setLocale(($event.target as HTMLSelectElement).value)"
            >
              <option v-for="item in supportedLocales" :key="item.value" :value="item.value">
                {{ item.label }}
              </option>
            </select>
          </label>

          <div class="adm-account-chip">
            <span class="adm-account-avatar" aria-hidden="true">{{ adminInitial }}</span>
            <span class="adm-account-name">{{ currentUser?.username }}</span>
          </div>

          <button type="button" class="adm-logout-btn" :title="t('退出登录')" @click="handleLogout">
            <LogOut :size="15" />
            <span class="adm-logout-text">{{ t('退出') }}</span>
          </button>
        </div>
      </header>

      <main class="adm-content">
        <div class="adm-content-inner">
          <RouterView :key="$route.name ?? undefined" />
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
.adm-sidebar {
  position: sticky;
  top: 0;
  height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--adm-surface);
  border-right: 1px solid var(--adm-border);
  padding: 16px 12px 14px;
}

.adm-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 10px 14px;
  margin-bottom: 6px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.adm-brand-mark {
  width: 34px;
  height: 34px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #1e293b 0%, #2563eb 100%);
  color: #ffffff;
  flex-shrink: 0;
  box-shadow: 0 2px 6px rgba(37, 99, 235, 0.24);
}

.adm-brand-copy {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
}

.adm-brand-copy strong {
  font-size: 14.5px;
  font-weight: 720;
  color: var(--adm-ink);
  letter-spacing: -0.01em;
}

.adm-brand-copy small {
  margin-top: 2px;
  font-size: 11px;
  color: var(--adm-ink-3);
  font-weight: 500;
}

.adm-nav {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 8px 0;
}

.adm-nav-group-title {
  padding: 0 10px 6px;
  font-size: 11px;
  font-weight: 640;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: #94a3b8;
}

.adm-nav-links {
  display: grid;
  gap: 2px;
}

.adm-nav-link {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 11px;
  border-radius: 8px;
  color: var(--adm-ink-2);
  font-size: 13.5px;
  font-weight: 520;
  transition: background 0.14s ease, color 0.14s ease;
}

.adm-nav-icon {
  color: #64748b;
  transition: color 0.14s ease;
}

.adm-nav-link:hover {
  background: var(--adm-surface-subtle);
  color: var(--adm-ink);
}

.adm-nav-link:hover .adm-nav-icon {
  color: var(--adm-ink);
}

.adm-nav-link.router-link-exact-active {
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
  font-weight: 620;
}

.adm-nav-link.router-link-exact-active .adm-nav-icon {
  color: var(--adm-primary);
}

.adm-nav-link.router-link-exact-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 7px;
  bottom: 7px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--adm-primary);
}

.adm-sidebar-foot {
  padding-top: 12px;
  border-top: 1px solid var(--adm-border-subtle);
}

.adm-exit-link {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 11px;
  border-radius: 8px;
  font-size: 13px;
  font-weight: 520;
  color: var(--adm-ink-2);
  transition: background 0.14s ease, color 0.14s ease;
}

.adm-exit-link:hover {
  background: var(--adm-surface-subtle);
  color: var(--adm-ink);
}

.adm-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.adm-topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  height: 58px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 28px;
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(10px);
  border-bottom: 1px solid var(--adm-border);
}

.adm-breadcrumb {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: 13px;
  color: var(--adm-ink-3);
}

.adm-crumb-sep {
  color: #cbd5e1;
  flex-shrink: 0;
}

.adm-crumb-current {
  color: var(--adm-ink);
  font-weight: 620;
  white-space: nowrap;
}

.adm-topbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.adm-locale-select {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 9px;
  border-radius: 8px;
  border: 1px solid var(--adm-border);
  background: var(--adm-surface);
  color: var(--adm-ink-2);
  font-size: 12.5px;
}

.adm-locale-select select {
  border: 0 !important;
  box-shadow: none !important;
  background: transparent;
  color: var(--adm-ink);
  font-size: 12.5px;
  cursor: pointer;
}

.adm-account-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 10px 0 4px;
  border-radius: 999px;
  border: 1px solid var(--adm-border);
  background: var(--adm-canvas);
}

.adm-account-avatar {
  width: 24px;
  height: 24px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
  font-size: 11.5px;
  font-weight: 700;
}

.adm-account-name {
  font-size: 12.5px;
  font-weight: 580;
  color: var(--adm-ink);
}

.adm-logout-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--adm-ink-3);
  font-size: 12.5px;
  font-weight: 540;
}

.adm-logout-btn:hover {
  background: var(--adm-danger-bg);
  color: var(--adm-danger-fg);
}

.adm-content {
  flex: 1;
  padding: 24px 28px 40px;
}

.adm-content-inner {
  width: min(100%, 1360px);
  margin: 0 auto;
}

@media (max-width: 820px) {
  .adm-sidebar {
    position: static;
    height: auto;
    border-right: 0;
    border-bottom: 1px solid var(--adm-border);
    padding: 12px;
  }
  .adm-brand {
    padding: 2px 4px 10px;
  }
  .adm-nav {
    flex-direction: row;
    flex-wrap: wrap;
    gap: 10px;
    padding: 4px 0;
  }
  .adm-nav-group {
    flex: 1 1 160px;
  }
  .adm-nav-group-title {
    display: none;
  }
  .adm-nav-links {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
  }
  .adm-sidebar-foot {
    padding-top: 8px;
  }
  .adm-topbar {
    padding: 0 16px;
  }
  .adm-crumb-root,
  .adm-crumb-group,
  .adm-crumb-sep,
  .adm-logout-text {
    display: none;
  }
  .adm-content {
    padding: 16px 16px 32px;
  }
}
</style>
