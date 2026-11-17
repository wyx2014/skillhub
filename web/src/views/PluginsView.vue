<template>
  <div class="plugins-page page-container">
    <header class="plugins-heading">
      <div class="plugins-eyebrow"><Puzzle :size="14" /> {{ t('发现新的可能') }}</div>
      <h1>{{ t('Plugin 广场') }}<span class="plugins-title-dot">.</span></h1>
      <p>{{ t('精选开源 Plugins，为你的 AI 工作流扩展更多能力。') }}
        <span v-if="total !== null" class="plugins-total">{{ t('共 {count} 个 Plugins', { count: formatCount(total) }) }}</span>
      </p>
    </header>

    <section class="plugin-guide" aria-labelledby="plugin-guide-title">
      <div class="plugin-guide-mark"><PackagePlus :size="25" :stroke-width="1.6" /></div>
      <div class="plugin-guide-copy">
        <h2 id="plugin-guide-title">{{ t('把 Plugin 加入你的 AI 工作流') }}</h2>
        <p>{{ t('发现插件、了解能力，复制提示词交给 DeepSeek Harness 完成安装。') }}</p>
      </div>
      <button type="button" class="button button-dark" :aria-expanded="guideOpen" aria-controls="plugin-guide-steps" @click="guideOpen = !guideOpen">
        <BookOpen :size="15" />{{ t('安装指南') }}<ChevronDown :size="14" :class="{ 'plugin-rotated': guideOpen }" />
      </button>
      <ol v-if="guideOpen" id="plugin-guide-steps" class="plugin-guide-steps">
        <li><span>01</span>{{ t('选择 Plugin，查看说明文档和插件配置。') }}</li>
        <li><span>02</span>{{ t('在详情页复制安装提示词，发送给 DeepSeek Harness。') }}</li>
        <li><span>03</span>{{ t('由助手检查最新安装计划，确认后安装并验证。') }}</li>
      </ol>
    </section>

    <div class="plugin-categories" :aria-label="t('Plugin 分类')">
      <button type="button" :class="{ active: !filters.category }" :aria-pressed="!filters.category" @click="updateFilters({ category: '' })">{{ t('全部分类') }}</button>
      <button v-for="category in categories" :key="category.key" type="button" :class="{ active: filters.category === category.key }" :aria-pressed="filters.category === category.key" @click="updateFilters({ category: category.key })">
        {{ t(category.displayName) }}
      </button>
      <button v-if="categoryError" type="button" class="plugin-category-retry" @click="fetchCategories"><RefreshCw :size="13" />{{ t('分类加载失败，重试') }}</button>
    </div>

    <div class="plugin-toolbar">
      <form class="plugin-search" role="search" @submit.prevent="updateFilters({ q: keyword })">
        <Search :size="18" aria-hidden="true" />
        <input ref="searchInput" v-model="keyword" type="search" maxlength="200" :aria-label="t('搜索 Plugin')" :placeholder="t('搜索 Plugin 名称、描述…')" @input="scheduleSearch" />
        <button v-if="keyword" type="button" :aria-label="t('清空搜索')" @click="keyword = ''; updateFilters({ q: '' })"><X :size="16" /></button>
        <kbd v-else aria-hidden="true">⌘ K</kbd>
      </form>
      <label class="plugin-sort"><ArrowDownWideNarrow :size="16" /><select :value="filters.sort" :aria-label="t('Plugin 排序')" @change="updateFilters({ sort: ($event.target as HTMLSelectElement).value === 'updated' ? 'updated' : 'stars' })">
        <option value="stars">{{ t('Stars 排序') }}</option><option value="updated">{{ t('最近更新') }}</option>
      </select></label>
      <div class="view-switch plugin-view-switch" :aria-label="t('切换视图')">
        <button type="button" :class="{ active: view === 'list' }" :aria-pressed="view === 'list'" :aria-label="t('列表视图')" @click="setView('list')"><List :size="18" /></button>
        <button type="button" :class="{ active: view === 'grid' }" :aria-pressed="view === 'grid'" :aria-label="t('网格视图')" @click="setView('grid')"><LayoutGrid :size="17" /></button>
      </div>
    </div>

    <div v-if="loading && !items.length" :class="['plugin-results', `plugin-results-${view}`]" aria-busy="true" :aria-label="t('正在加载 Plugins')">
      <div v-for="n in 6" :key="n" class="plugin-skeleton"><div class="skeleton skeleton-icon" /><div><div class="skeleton" /><div class="skeleton skeleton-short" /></div></div>
    </div>
    <div v-else-if="error && !items.length" class="empty-panel plugin-empty" role="alert">
      <CloudOff :size="38" :stroke-width="1.4" /><h2>{{ t('Plugin 广场暂时没有连接上') }}</h2><p>{{ t(error) }}</p>
      <button type="button" class="button button-outline" @click="fetchPlugins()"><RefreshCw :size="15" />{{ t('重新加载') }}</button>
    </div>
    <div v-else-if="!items.length" class="empty-panel plugin-empty">
      <PackageSearch :size="42" :stroke-width="1.3" /><h2>{{ t('没有找到匹配的 Plugin') }}</h2><p>{{ t('换个关键词，或试试其他分类。') }}</p>
      <button type="button" class="button button-outline" @click="resetFilters">{{ t('清除所有筛选') }}</button>
    </div>
    <template v-else>
      <div class="plugin-results-summary" role="status" aria-live="polite">
        <span>{{ filters.q ? t('搜索「{query}」', { query: filters.q }) : t('发现值得一试的 Plugins') }}<span v-if="loading"> · {{ t('加载中…') }}</span></span>
        <button v-if="filters.q || filters.category" type="button" @click="resetFilters">{{ t('清除筛选') }}<X :size="12" /></button>
      </div>
      <div :class="['plugin-results', `plugin-results-${view}`]" :aria-busy="loading">
        <router-link v-for="plugin in items" :key="pluginCoordinate(plugin)" :to="{ name: 'plugin-detail', params: { owner: plugin.owner, name: plugin.name }, query: { from: route.fullPath } }" class="plugin-card">
          <PluginIcon :name="pluginCoordinate(plugin)" :url="plugin.avatarUrl" />
          <div class="plugin-card-content">
            <div class="plugin-card-title"><h2>{{ pluginCoordinate(plugin) }}</h2><ArrowUpRight class="plugin-card-arrow" :size="16" /></div>
            <div class="plugin-card-labels"><span v-if="plugin.categoryKey" class="plugin-category-tag">{{ pluginCategoryLabel(plugin.categoryKey, categories) }}</span><span v-if="pluginInstallable(plugin)" class="plugin-verified"><CircleCheck :size="11" />{{ t('可安装') }}</span></div>
            <p>{{ plugin.description || t('暂无简介') }}</p>
          </div>
          <div class="plugin-card-stats">
            <span :title="t('GitHub Stars')"><Star :size="13" />{{ formatCount(plugin.stars || 0) }}</span>
            <span :title="t('GitHub Forks')"><GitFork :size="13" />{{ formatCount(plugin.forks || 0) }}</span>
            <span class="plugin-card-github"><Github :size="13" />GitHub<ArrowUpRight :size="11" /></span>
          </div>
        </router-link>
      </div>
      <div class="plugin-pagination" aria-live="polite">
        <template v-if="error"><p class="plugin-inline-error" role="alert">{{ t(error) }}</p><button type="button" class="button button-outline" @click="fetchPlugins(true)">{{ t('重试加载更多') }}<RefreshCw :size="14" /></button></template>
        <button v-else-if="hasMore" type="button" class="button button-outline" :disabled="loading" @click="fetchPlugins(true)"><LoaderCircle v-if="loading" :size="15" class="plugin-spinning" />{{ loading ? t('加载中…') : t('加载更多 Plugins') }}<ChevronDown v-if="!loading" :size="15" /></button>
        <p v-else>{{ t('已展示全部 {count} 个 Plugins', { count: formatCount(items.length) }) }}</p>
        <span v-if="hasMore">{{ t('已展示 {count} 个 Plugins', { count: formatCount(items.length) }) }}</span>
      </div>
    </template>
    <p class="plugin-source"><Github :size="13" />{{ t('开源，让能力彼此连接。') }}<span>·</span><a href="https://skillhub.cn/plugins" target="_blank" rel="noopener noreferrer">{{ t('目录来源：SkillHub') }}<ArrowUpRight :size="12" /></a></p>
  </div>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowDownWideNarrow, ArrowUpRight, BookOpen, ChevronDown, CircleCheck, CloudOff, Github, GitFork, LayoutGrid, List, LoaderCircle, PackagePlus, PackageSearch, Puzzle, RefreshCw, Search, Star, X } from 'lucide-vue-next'
import PluginIcon from '../components/PluginIcon.vue'
import { formatCount } from '../lib/api'
import { t } from '../lib/i18n'
import { pluginCategoryLabel, pluginCoordinate, pluginInstallable, pluginListCache, pluginListQuery, pluginRequest, type Plugin, type PluginCategory, type PluginFilters, type PluginPage } from '../lib/plugins'

const route = useRoute()
const router = useRouter()
const queryValue = (name: string) => typeof route.query[name] === 'string' ? route.query[name] as string : ''
const filters = computed<PluginFilters>(() => ({ q: queryValue('q').slice(0, 200), category: queryValue('category'), sort: queryValue('sort') === 'updated' ? 'updated' : 'stars' }))
const keyword = ref(filters.value.q)
const view = ref<'list' | 'grid'>('list')
try { if (localStorage.getItem('tpcoworkhub.plugins.view') === 'grid') view.value = 'grid' } catch { /* Browsing works without storage. */ }
const items = ref<Plugin[]>([])
const categories = ref<PluginCategory[]>([])
const total = ref<number | null>(null)
const page = ref(0)
const hasMore = ref(false)
const loading = ref(false)
const error = ref('')
const categoryError = ref(false)
const guideOpen = ref(false)
const searchInput = ref<HTMLInputElement>()
let searchTimer: ReturnType<typeof setTimeout> | undefined
let request: AbortController | undefined
let categoryRequest: AbortController | undefined

function setView(value: 'list' | 'grid') {
  view.value = value
  try { localStorage.setItem('tpcoworkhub.plugins.view', value) } catch { /* Optional preference. */ }
}
function updateFilters(patch: Partial<PluginFilters>) {
  clearTimeout(searchTimer)
  const next = { ...filters.value, q: keyword.value.trim(), ...patch }
  void router.replace({ path: '/plugins', query: { ...(next.q ? { q: next.q } : {}), ...(next.category ? { category: next.category } : {}), ...(next.sort === 'updated' ? { sort: next.sort } : {}) } })
}
function scheduleSearch() { clearTimeout(searchTimer); searchTimer = setTimeout(() => updateFilters({ q: keyword.value }), 300) }
function resetFilters() { keyword.value = ''; updateFilters({ q: '', category: '', sort: 'stars' }) }

async function fetchCategories() {
  categoryRequest?.abort()
  const current = new AbortController()
  categoryRequest = current
  categoryError.value = false
  try { categories.value = (await pluginRequest<{ items: PluginCategory[] }>('/categories', current.signal)).items }
  catch { if (!current.signal.aborted) categoryError.value = true }
}

async function fetchPlugins(append = false) {
  if (append && loading.value) return
  request?.abort()
  const current = new AbortController()
  request = current
  loading.value = true
  error.value = ''
  const nextPage = append ? page.value + 1 : 1
  const cacheKey = pluginListQuery(filters.value)
  if (!append) { items.value = []; total.value = null; hasMore.value = false }
  try {
    const result = await pluginRequest<PluginPage>(pluginListQuery(filters.value, nextPage), current.signal)
    if (current.signal.aborted) return
    const seen = new Set(append ? items.value.map(pluginCoordinate) : [])
    const incoming = result.items.filter(plugin => { const key = pluginCoordinate(plugin); if (seen.has(key)) return false; seen.add(key); return true })
    items.value = append ? [...items.value, ...incoming] : incoming
    total.value = result.total
    page.value = nextPage
    hasMore.value = nextPage * result.pageSize < result.total && result.items.length > 0
    pluginListCache.delete(cacheKey)
    pluginListCache.set(cacheKey, { result: { ...result, items: items.value, page: nextPage }, savedAt: Date.now() })
    if (pluginListCache.size > 8) pluginListCache.delete(pluginListCache.keys().next().value!)
  } catch (cause) {
    if (!current.signal.aborted) error.value = cause instanceof Error ? cause.message : 'Plugin 目录暂时无法连接，请稍后重试'
  } finally { if (!current.signal.aborted) loading.value = false }
}
function focusSearch(event: KeyboardEvent) {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') { event.preventDefault(); searchInput.value?.focus() }
}
watch(() => [filters.value.q, filters.value.category, filters.value.sort], () => {
  keyword.value = filters.value.q
  const cached = pluginListCache.get(pluginListQuery(filters.value))
  if (cached && Date.now() - cached.savedAt < 60000) {
    request?.abort()
    items.value = cached.result.items; total.value = cached.result.total; page.value = cached.result.page
    hasMore.value = page.value * cached.result.pageSize < cached.result.total
    loading.value = false; error.value = ''
  } else { void fetchPlugins() }
}, { immediate: true })
onMounted(() => { void fetchCategories(); window.addEventListener('keydown', focusSearch) })
onBeforeUnmount(() => { clearTimeout(searchTimer); request?.abort(); categoryRequest?.abort(); window.removeEventListener('keydown', focusSearch) })
</script>
