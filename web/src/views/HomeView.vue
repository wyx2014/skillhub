<template>
  <main class="home-v2-main">
    <!-- 目录列表区 -->
    <section id="home-v2-listing" class="home-v2-listing" aria-label="浏览技能库" style="max-width: var(--page-max); margin: 0 auto; padding: var(--space-6) var(--space-4) var(--space-8);">
      
      <!-- 工具栏控制区 -->
      <div class="home-v2-listing-controls">
        <div class="home-v2-listing-toolbar">
          <div class="home-v2-listing-kind" role="group" aria-label="内容类型">
            <button
              type="button"
              class="home-v2-listing-kind-btn is-active"
              aria-pressed="true"
            >
              技能包
            </button>
          </div>

          <span class="home-v2-listing-divider" aria-hidden="true" />

          <!-- 排序选项卡 -->
          <div class="home-v2-listing-sort">
            <div class="home-v2-listing-sort-tabs" role="tablist" aria-label="排序方式">
              <button
                v-for="tab in sortTabs"
                :key="tab.id"
                type="button"
                role="tab"
                :aria-selected="activeSortTab === tab.id"
                :class="['home-v2-listing-tab', activeSortTab === tab.id ? 'is-active' : '']"
                @click="activeSortTab = tab.id"
              >
                {{ tab.label }}
              </button>
            </div>
          </div>

          <!-- 搜索框 + 视图切换 -->
          <div class="home-v2-listing-actions">
            <div class="home-v2-listing-actions-rail">
              <input
                v-model="searchQuery"
                type="search"
                class="home-v2-listing-search-input"
                placeholder="搜索技能包..."
                aria-label="搜索技能包"
                autocomplete="off"
                style="width: 200px; padding: 6px 12px; font-size: 14px; border-radius: 8px; border: 1px solid var(--line); background: var(--surface-muted); color: var(--ink); outline: none;"
              />

              <div class="home-v2-listing-view" role="group" aria-label="视图切换">
                <button
                  type="button"
                  :class="['home-v2-listing-view-btn', viewMode === 'list' ? 'is-active' : '']"
                  :aria-pressed="viewMode === 'list'"
                  aria-label="列表视图"
                  @click="viewMode = 'list'"
                >
                  <span style="font-size: 14px; font-weight: 700; line-height: 1;">☰</span>
                </button>
                <button
                  type="button"
                  :class="['home-v2-listing-view-btn', viewMode === 'grid' ? 'is-active' : '']"
                  :aria-pressed="viewMode === 'grid'"
                  aria-label="网格视图"
                  @click="viewMode = 'grid'"
                >
                  <span style="font-size: 14px; font-weight: 700; line-height: 1;">⊞</span>
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 分类过滤标签 -->
      <div style="display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 16px;">
        <button 
          v-for="cat in availableCategories" 
          :key="cat.id"
          type="button"
          :class="['home-v2-listing-filter-chip', activeCategory === cat.id ? 'is-summary' : '']"
          @click="activeCategory = cat.id"
          style="padding: 4px 10px; border-radius: 99px; font-size: 13px; font-weight: 550; cursor: pointer; border: 1px solid var(--line); background: var(--bg-soft); color: var(--ink-soft);"
        >
          {{ cat.label }}
        </button>
      </div>

      <!-- 加载状态 -->
      <div v-if="loading" style="display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 100px 0; color: var(--ink-soft); font-size: 1.1rem; gap: 12px;">
        <div class="spinner"></div>
        <p>正在加载技能包...</p>
      </div>

      <!-- 空状态 -->
      <div v-else-if="sortedSkills.length === 0" style="display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 100px 0; color: var(--ink-soft); text-align: center;">
        <h3 style="font-size: 1.25rem; font-weight: 600; color: var(--ink); margin-bottom: 8px;">未找到技能包</h3>
        <p>尝试放宽搜索词或切换其他分类。</p>
      </div>

      <!-- 列表视图表头 -->
      <div v-else-if="viewMode === 'list'" class="home-v2-listing-head" aria-hidden="true" style="margin-top: 16px;">
        <span class="home-v2-listing-head-icon-spacer" style="width: 32px;" />
        <span class="home-v2-listing-head-label">技能包</span>
        <span class="home-v2-listing-head-stat">热度</span>
      </div>

      <!-- 结果列表 -->
      <div v-if="sortedSkills.length > 0" style="margin-top: 12px;">
        <!-- 网格模式 -->
        <div v-if="viewMode === 'grid'" class="home-v2-listing-grid">
          <router-link 
            v-for="item in sortedSkills" 
            :key="item.skill._id"
            :to="{ name: 'skill-detail', params: { owner: item.ownerHandle, slug: item.skill.slug }}"
            class="home-v2-listing-card"
          >
            <div class="home-v2-listing-card-head">
              <div class="home-v2-listing-card-icon">
                <span class="marketplace-icon" style="display: flex; align-items: center; justify-content: center; font-weight: 700; font-size: 12px;">
                  {{ item.ownerHandle.slice(0, 2).toUpperCase() }}
                </span>
              </div>
              <div class="home-v2-listing-card-id">
                <div class="home-v2-listing-card-by-row">
                  <span class="home-v2-listing-card-name">{{ item.skill.displayName }}</span>
                  <span v-if="item.skill.approvalStatus === 'pending'" class="skill-status-badge pending">审核中</span>
                  <span v-else-if="item.skill.approvalStatus === 'rejected'" class="skill-status-badge rejected">已拒绝</span>
                </div>
                <span class="home-v2-listing-card-by">@{{ item.ownerHandle }}</span>
              </div>
            </div>
            
            <p class="home-v2-listing-card-summary">{{ cleanSummary(item.skill.description || item.skill.summary) }}</p>
            
            <div class="home-v2-listing-card-stats">
              <span>v{{ item.latestVersion?.version || '1.0.0' }}</span>
              <span>更新于 {{ formatDate(item.skill.updatedAt) }}</span>
            </div>
          </router-link>
        </div>

        <!-- 列表模式 -->
        <div v-else class="home-v2-listing-list">
          <router-link 
            v-for="item in sortedSkills" 
            :key="item.skill._id"
            :to="{ name: 'skill-detail', params: { owner: item.ownerHandle, slug: item.skill.slug }}"
            class="home-v2-listing-row"
          >
            <span class="home-v2-listing-row-icon" aria-hidden="true">
              <span class="marketplace-icon" style="display: flex; align-items: center; justify-content: center; font-weight: 700; font-size: 10px; width: 24px; height: 24px; border-radius: 6px; background: color-mix(in srgb, var(--ink) 4%, transparent);">
                {{ item.ownerHandle.slice(0, 2).toUpperCase() }}
              </span>
            </span>
            <div class="home-v2-listing-row-body">
              <div class="home-v2-listing-row-title">
                <span class="home-v2-listing-row-name">{{ item.skill.displayName }}</span>
                <span v-if="item.skill.approvalStatus === 'pending'" class="skill-status-badge pending">审核中</span>
                <span v-else-if="item.skill.approvalStatus === 'rejected'" class="skill-status-badge rejected">已拒绝</span>
                <span class="home-v2-listing-row-by">@{{ item.ownerHandle }}</span>
              </div>
              <p class="home-v2-listing-row-summary">{{ cleanSummary(item.skill.description || item.skill.summary) }}</p>
            </div>
            <div class="home-v2-listing-row-stats" aria-label="热度">
              <span>⭐ 1</span>
            </div>
          </router-link>
        </div>
      </div>

    </section>
  </main>
</template>

<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'

interface SkillItem {
  skill: {
    _id: string;
    slug: string;
    displayName: string;
    summary: string;
    updatedAt: number;
    tags: string[];
    categories: string[];
  };
  latestVersion?: {
    version: string;
  };
  ownerHandle: string;
}

const skills = ref<SkillItem[]>([])
const loading = ref(true)
const searchQuery = ref('')
const activeCategory = ref('all')
const activeSortTab = ref<'popular' | 'trending' | 'new'>('popular')
const viewMode = ref<'grid' | 'list'>('grid')

const availableCategories = [
  { id: 'all',     label: '全部' },
  { id: 'general', label: '通用' },
  { id: 'coding',  label: '编程' },
  { id: 'ui',      label: '界面' },
  { id: 'writing', label: '写作' },
]

const sortTabs = [
  { id: 'popular',  label: '最热' },
  { id: 'trending', label: '趋势' },
  { id: 'new',      label: '最新' },
] as const

const fetchSkills = async () => {
  loading.value = true
  try {
    const t = localStorage.getItem('prompthub.token')
    const headers: Record<string, string> = { 'Content-Type': 'application/json' }
    if (t) headers['Authorization'] = `Bearer ${t}`
    const res = await fetch('/api/convex/query', {
      method: 'POST',
      headers,
      body: JSON.stringify({ path: 'skills:listPublicPageV4', args: {} })
    })
    if (res.ok) {
      const data = await res.json()
      skills.value = data.page || []
    }
  } catch (err) {
    console.error('Fetch skills error:', err)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  fetchSkills()
})

const filteredSkills = computed(() => {
  return skills.value.filter(item => {
    const query = searchQuery.value.toLowerCase()
    const matchQuery =
      item.skill.displayName.toLowerCase().includes(query) ||
      (item.skill.description && item.skill.description.toLowerCase().includes(query)) ||
      (item.skill.summary && item.skill.summary.toLowerCase().includes(query)) ||
      item.ownerHandle.toLowerCase().includes(query) ||
      item.skill.tags.some(tag => tag.toLowerCase().includes(query))

    let matchCategory = true
    if (activeCategory.value !== 'all') {
      matchCategory = item.skill.categories.some(
        c => c.toLowerCase() === activeCategory.value
      )
    }

    return matchQuery && matchCategory
  })
})

const sortedSkills = computed(() => {
  const list = [...filteredSkills.value]
  list.sort((a, b) => b.skill.updatedAt - a.skill.updatedAt)
  return list
})

const formatDate = (timestamp: number) => {
  if (!timestamp) return ''
  const date = new Date(timestamp)
  return date.toLocaleDateString('zh-CN', { month: 'long', day: 'numeric', year: 'numeric' })
}

// 过滤掉 YAML 元数据格式的 summary（如 "name: xxx"、"description: xxx"）
const cleanSummary = (summary: string | undefined): string => {
  if (!summary) return '暂无描述。'
  // 如果内容看起来是 YAML 元数据（多行包含 key: value 格式）就过滤
  const yamlLike = /^\s*\w[\w-]*\s*:/m.test(summary)
  if (yamlLike) return '暂无描述。'
  return summary.trim()
}
</script>

<style scoped>
.spinner {
  width: 32px;
  height: 32px;
  border: 2px solid var(--line);
  border-top-color: var(--ink);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

.home-v2-listing-filter-chip.is-summary {
  background: var(--ink) !important;
  color: var(--bg) !important;
  border-color: var(--ink) !important;
}

.skill-status-badge {
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: 99px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
  flex-shrink: 0;
}
.skill-status-badge.pending {
  background: #fef3c7;
  color: #92400e;
  border: 1px solid #fde68a;
}
.skill-status-badge.rejected {
  background: #fee2e2;
  color: #991b1b;
  border: 1px solid #fecaca;
}

</style>
