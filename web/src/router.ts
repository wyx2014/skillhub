import { createRouter, createWebHistory } from 'vue-router'
import HomeView from './views/HomeView.vue'
import SkillDetailView from './views/SkillDetailView.vue'
import PublishView from './views/PublishView.vue'
import LoginView from './views/LoginView.vue'
import DesktopAuthorizeView from './views/DesktopAuthorizeView.vue'
import AdminReviewView from './views/AdminReviewView.vue'
import AdminLayout from './views/admin/AdminLayout.vue'
import FeedbackView from './views/admin/FeedbackView.vue'
import { currentUser, checkAuth } from './lib/auth.ts'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return { ...savedPosition, behavior: 'instant' }
    // Filters update the query string in place; only page changes move the scroll position.
    if (from.matched.length && to.path === from.path) return false
    return to.hash ? { el: to.hash, top: window.innerWidth <= 640 ? 125 : 90 } : { top: 0, behavior: 'instant' }
  },
  routes: [
    // Plugin plaza is temporarily hidden; existing links return to the skill library.
    { path: '/plugins/:pathMatch(.*)*', redirect: { name: 'home' } },
    {
      path: '/',
      name: 'home',
      component: HomeView
    },
    {
      path: '/skills/publish',
      name: 'publish',
      component: PublishView,
      meta: { requiresAuth: true }
    },
    {
      path: '/login',
      name: 'login',
      component: LoginView
    },
    {
      path: '/desktop/authorize',
      name: 'desktop-authorize',
      component: DesktopAuthorizeView
    },
    {
      path: '/admin',
      component: AdminLayout,
      meta: { requiresAuth: true, requiresAdmin: true },
      children: [
        { path: '', name: 'admin', redirect: { name: 'admin-issues' } },
        { path: 'online-users', name: 'admin-online-users', component: () => import('./views/admin/OnlineStudyRoomView.vue') },
        { path: 'issues', name: 'admin-issues', component: FeedbackView, props: { type: 'issue' } },
        { path: 'feature-requests', name: 'admin-features', component: FeedbackView, props: { type: 'feature' } },
        { path: 'review', name: 'admin-review', component: AdminReviewView },
        { path: 'skill-auth', name: 'admin-skill-auth', component: () => import('./views/SkillAuthPolicyView.vue') },
        {
          path: 'mcp',
          name: 'admin-mcp',
          component: () => import('./views/McpManagementView.vue'),
          meta: { requiresAuth: true, requiresAdmin: true },
        },
        { path: 'model-fallback', name: 'admin-model-fallback', component: () => import('./views/ModelFallbackView.vue') },
        { path: 'web-search', name: 'admin-web-search', component: () => import('./views/WebSearchView.vue') },
        { path: 'client-releases', name: 'admin-client-releases', component: () => import('./views/admin/ClientReleasesView.vue') },
      ],
    },
    {
      path: '/:owner/skills/:slug',
      name: 'skill-detail',
      component: SkillDetailView
    }
  ]
})

router.beforeEach(async (to) => {
  if (!to.meta.requiresAuth) return true
  if (!currentUser.value) await checkAuth()
  if (!currentUser.value) return { name: 'login', query: { redirect: to.fullPath } }
  if (to.meta.requiresAdmin && currentUser.value.role !== 'admin') return { name: 'home' }
  return true
})

export default router
