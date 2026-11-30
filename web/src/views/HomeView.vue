<template>
  <div class="home-page">
    <section class="discovery-hero">
      <h1>
        {{ t('让 AI 多一项技能，') }}<br class="mobile-break" /><span class="hero-title-accent"
          >{{ t('让工作多一种可能') }}<svg viewBox="0 0 440 15" aria-hidden="true">
            <path d="M3 11 Q220 -3 437 8" /></svg></span
        ><span class="hero-spark">✳</span>
      </h1>
      <p class="hero-description">{{ t('发现、分享与复用优质 Skills，让专业能力成为你的日常生产力。') }}</p>
      <form class="hero-search" @submit.prevent="browse">
        <Search :size="21" />
        <input
          v-model="searchQuery"
          type="search"
          :placeholder="t('搜索技能、创作者，或你想完成的事…')"
          :aria-label="t('搜索技能')"
        />
        <kbd v-if="!searchQuery" aria-hidden="true">{{ shortcutLabel }}</kbd>
        <button type="submit" class="button button-dark">{{ t('发现技能') }} <ArrowRight :size="16" /></button>
      </form>
      <div v-if="suggestions.length" class="search-suggestions">
        <span>{{ t('试试搜索') }}</span
        ><button
          v-for="word in suggestions"
          :key="word"
          @click="suggestSearch(word)"
        >
          {{ word }} <ArrowUpRight :size="11" />
        </button>
      </div>
      <div class="hero-footnote">
        <ShieldCheck :size="14" /> {{ t('审核后公开') }} <span>·</span><GitBranch :size="14" /> {{ t('每个版本，清晰可溯') }}
        <span>·</span><PackageOpen :size="14" /> {{ t('下载即用') }}
      </div>
    </section>

    <section id="skill-library" class="skill-library page-container">
      <div class="section-heading">
        <h2>{{ t('发现值得一试的') }} Skills</h2>
      </div>
      <div class="library-toolbar">
        <div class="sort-tabs" role="tablist" :aria-label="t('技能排序')">
          <button
            v-for="tab in sortTabs"
            :key="tab.id"
            role="tab"
            :aria-selected="sort === tab.id"
            :class="{ active: sort === tab.id }"
            @click="sort = tab.id"
          >
            <component :is="tab.icon" :size="15" />{{ t(tab.label) }}
          </button>
        </div>
        <div class="library-tools">
          <span>{{ t('{count} 个结果', { count: filteredSkills.length }) }}</span>
          <div class="view-switch">
            <button
              :class="{ active: view === 'grid' }"
              :aria-label="t('网格视图')"
              :aria-pressed="view === 'grid'"
              @click="view = 'grid'"
            >
              <LayoutGrid :size="16" /></button
            ><button
              :class="{ active: view === 'list' }"
              :aria-label="t('列表视图')"
              :aria-pressed="view === 'list'"
              @click="view = 'list'"
            >
              <List :size="17" />
            </button>
          </div>
        </div>
      </div>
      <div v-if="filterChips.some((chip) => chip.count < skills.length)" class="category-filters" :aria-label="t('技能分类')">
        <button
          v-for="chip in filterChips"
          :key="chip.id"
          :class="{ active: category === chip.id }"
          :aria-pressed="category === chip.id"
          @click="category = chip.id"
        >
          {{ t(chip.label) }}<span>{{ chip.count }}</span>
        </button>
      </div>
      <div v-if="searchQuery" class="search-context">
        {{ t('搜索「{query}」', { query: searchQuery }) }}<button @click="searchQuery = ''"><X :size="13" /> {{ t('清除') }}</button>
      </div>
      <div v-if="loading && !skills.length" class="skills-grid" :aria-label="t('正在加载技能')" aria-busy="true">
        <div v-for="n in 6" :key="n" class="skill-card skeleton-card">
          <div class="skeleton skeleton-icon" />
          <div class="skeleton" />
          <div class="skeleton" />
          <div class="skeleton skeleton-short" />
        </div>
      </div>
      <div v-else-if="error && !skills.length" class="empty-panel" role="alert">
        <CloudOff :size="36" />
        <h3>{{ t('技能库暂时没有连接上') }}</h3>
        <p>{{ t(error) }}</p>
        <button class="button button-outline" @click="fetchSkills">{{ t('重新加载') }} <RefreshCw :size="14" /></button>
      </div>
      <div v-else-if="!filteredSkills.length" class="empty-panel">
        <PackageSearch :size="40" />
        <h3>{{ skills.length ? t('还没有找到合适的 Skill') : t('下一个好用的 Skill，从你开始') }}</h3>
        <p>
          {{ skills.length ? t('换个关键词，或试试其他分类。') : t('分享你的专业能力，成为这里的第一位创作者。') }}
        </p>
        <button v-if="skills.length" class="button button-outline" @click="resetFilters">{{ t('查看全部技能') }}</button
        ><router-link v-else to="/skills/publish" class="button button-dark"
          ><Plus :size="15" /> {{ t('发布第一个 Skill') }}</router-link
        >
      </div>
      <div v-else :class="['skills-grid', { 'skills-list': view === 'list' }]">
        <router-link
          v-for="item in filteredSkills"
          :key="item.skill._id"
          :to="{ name: 'skill-detail', params: { owner: item.ownerHandle, slug: item.skill.slug } }"
          class="skill-card"
        >
          <div class="skill-card-top">
            <span :class="['skill-icon', `tone-${item.skill.categories?.[0] || 'general'}`]"
              ><component :is="categoryIcon(item.skill.categories?.[0])" :size="23" /></span
            ><span v-if="item.skill.approvalStatus === 'pending'" class="status-badge pending">{{ t('审核中') }}</span
            ><span v-else-if="item.skill.approvalStatus === 'rejected'" class="status-badge rejected"
              >{{ t('已拒绝') }}</span
            ><span v-else-if="item.skill.categories?.[0] !== 'general'" class="card-category">{{
              categoryLabel(item.skill.categories?.[0])
            }}</span
            ><ArrowUpRight :size="17" class="card-arrow" />
          </div>
          <div class="skill-card-content">
            <h3>{{ item.skill.displayName }}</h3>
            <span v-if="slugify(item.skill.displayName) !== item.skill.slug" class="skill-slug">{{ item.skill.slug }}</span>
            <p>{{ cleanSummary(item.skill.summary || item.skill.description) }}</p>
          </div>
          <div class="skill-card-meta">
            <span class="card-owner"
              ><span class="tiny-avatar">{{ (item.ownerHandle || '?').slice(0, 1).toUpperCase() }}</span
              >{{ item.ownerHandle }}</span
            ><span v-if="item.latestVersion?.version || item.skill.version" class="version-badge"
              >v{{ item.latestVersion?.version || item.skill.version }}</span
            ><span v-else class="muted">{{ t('尚未发布') }}</span>
          </div>
          <div class="skill-card-footer">
            <span v-if="item.skill.downloadCount"
              ><Download :size="13" /> {{ formatCount(item.skill.downloadCount) }}</span
            ><span>{{ t('{date} 更新', { date: formatDate(item.skill.updatedAt) }) }}</span>
          </div>
        </router-link>
      </div>
    </section>
    <section class="community-banner page-container">
      <div>
        <h2>{{ t('让你的经验，成为他人的超能力。') }}</h2>
        <p>{{ t('把工作中的好方法，封装成一个可以复用的 Skill。') }}</p>
      </div>
      <router-link to="/skills/publish" class="button button-dark"
        >{{ t('分享我的 Skill') }} <ArrowUpRight :size="16"
      /></router-link>
    </section>
  </div>
</template>
<script setup lang="ts">
import { t } from '../lib/i18n'
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { currentUser } from '../lib/auth'
import {
  Search,
  ArrowRight,
  ArrowUpRight,
  ShieldCheck,
  GitBranch,
  PackageOpen,
  Flame,
  Clock3,
  LayoutGrid,
  List,
  X,
  Download,
  CloudOff,
  RefreshCw,
  PackageSearch,
  Plus,
  Code2,
  PenTool,
  Palette,
  ChartNoAxesCombined,
  Zap,
  Blocks,
} from 'lucide-vue-next'
import {
  api,
  categories,
  categoryLabel,
  cleanSummary,
  formatDate,
  formatCount,
  skillLibrary as skills,
  type SkillItem,
} from '../lib/api'
import { slugify } from '../lib/skill-file'
const route = useRoute(),
  router = useRouter()
const queryValue = (key: string, fallback: string) =>
  typeof route.query[key] === 'string' ? (route.query[key] as string) : fallback
const loading = ref(true),
  error = ref(''),
  searchQuery = ref(queryValue('q', '')),
  category = ref(queryValue('category', 'all')),
  sort = ref(queryValue('sort', 'popular')),
  view = ref(queryValue('view', 'grid'))
const sortTabs = [
  { id: 'popular', label: '热门推荐', icon: Flame },
  { id: 'new', label: '最新发布', icon: Clock3 },
]
const categoryIcon = (id?: string) =>
  ({ coding: Code2, writing: PenTool, ui: Palette, productivity: Zap, data: ChartNoAxesCombined })[
    id || ''
  ] || Blocks
const shortcutLabel = /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘ K' : 'Ctrl K'
const isMine = (item: SkillItem) => item.ownerHandle === currentUser.value?.username
const inCategory = (item: SkillItem, id: string) =>
  id === 'all' || (id === 'mine' ? isMine(item) : !!item.skill.categories?.includes(id))
const matchesQuery = ({ skill, ownerHandle }: SkillItem, query: string) =>
  [
    skill.displayName,
    skill.slug,
    skill.skillName,
    skill.summary,
    skill.description,
    ownerHandle,
    ...(skill.categories || []),
    ...(skill.tags || []),
    ...(skill.categories || []).map(categoryLabel),
  ].some((text) => text?.toLowerCase().includes(query))
// Only offer choices that lead somewhere.
const suggestions = computed(() =>
  ['编程', '写作', '设计', '数据分析']
    .map((word) => t(word))
    .filter((word) => skills.value.some((item) => matchesQuery(item, word.toLowerCase()))),
)
const filterChips = computed(() => {
  const chips = [
    ...categories,
    ...(currentUser.value ? [{ id: 'mine', label: '我的技能' }] : []),
  ].map((chip) => ({ ...chip, count: skills.value.filter((item) => inCategory(item, chip.id)).length }))
  return chips.filter((chip) => chip.id === 'all' || chip.count || chip.id === category.value)
})
async function fetchSkills() {
  loading.value = true
  error.value = ''
  try {
    const data = await api<{ page: SkillItem[] }>('query', 'skills:listPublicPageV4')
    skills.value = data.page || []
  } catch (e) {
    error.value = e instanceof Error ? e.message : '请检查网络后重试'
  } finally {
    loading.value = false
  }
}
const filteredSkills = computed(() => {
  const query = searchQuery.value.trim().toLowerCase()
  return skills.value
    .filter((item) => inCategory(item, category.value) && (!query || matchesQuery(item, query)))
    .sort((a, b) => {
      if (sort.value === 'popular')
        return (
          (b.skill.downloadCount || 0) +
            (b.skill.starCount || 0) * 5 -
            ((a.skill.downloadCount || 0) + (a.skill.starCount || 0) * 5) ||
          b.skill.updatedAt - a.skill.updatedAt
        )
      return b.skill.updatedAt - a.skill.updatedAt
    })
})
function suggestSearch(word: string) {
  searchQuery.value = word
  browse()
}
function resetFilters() {
  searchQuery.value = ''
  category.value = 'all'
}
function browse() {
  document.getElementById('skill-library')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
function focusSearch(event: KeyboardEvent) {
  if ((event.metaKey || event.ctrlKey) && event.key === 'k') {
    event.preventDefault()
    document.querySelector<HTMLInputElement>('.hero-search input')?.focus()
  }
}
onMounted(() => {
  fetchSkills()
  document.addEventListener('keydown', focusSearch)
})
onBeforeUnmount(() => document.removeEventListener('keydown', focusSearch))
watch(currentUser, fetchSkills)
// The URL holds the filters, so Back and shared links return to the same results.
watch([searchQuery, category, sort, view], () => {
  const query = {
    ...(searchQuery.value ? { q: searchQuery.value } : {}),
    ...(category.value !== 'all' ? { category: category.value } : {}),
    ...(sort.value !== 'popular' ? { sort: sort.value } : {}),
    ...(view.value !== 'grid' ? { view: view.value } : {}),
  }
  void router.replace({ query, hash: route.hash })
})
watch(
  () => route.query,
  () => {
    searchQuery.value = queryValue('q', '')
    category.value = queryValue('category', 'all')
    sort.value = queryValue('sort', 'popular')
    view.value = queryValue('view', 'grid')
  },
)
</script>
