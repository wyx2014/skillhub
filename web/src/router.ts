import { createRouter, createWebHistory } from 'vue-router'
import HomeView from './views/HomeView.vue'
import SkillDetailView from './views/SkillDetailView.vue'
import PublishView from './views/PublishView.vue'
import LoginView from './views/LoginView.vue'
import AdminReviewView from './views/AdminReviewView.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/',
      name: 'home',
      component: HomeView
    },
    {
      path: '/skills/publish',
      name: 'publish',
      component: PublishView
    },
    {
      path: '/login',
      name: 'login',
      component: LoginView
    },
    {
      path: '/admin/review',
      name: 'admin-review',
      component: AdminReviewView
    },
    {
      path: '/:owner/skills/:slug',
      name: 'skill-detail',
      component: SkillDetailView
    }
  ]
})

export default router
