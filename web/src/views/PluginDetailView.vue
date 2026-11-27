<template>
  <div class="plugin-detail-page page-container">
    <nav class="breadcrumb"><router-link :to="backHref"><ArrowLeft :size="13" />{{ t('Plugin 广场') }}</router-link><ChevronRight :size="12" /><span>{{ route.params.name }}</span></nav>
    <div v-if="loading" class="empty-panel plugin-empty" aria-busy="true"><LoaderCircle :size="28" class="plugin-spinning" /><p>{{ t('正在打开这个 Plugin…') }}</p></div>
    <div v-else-if="error || !plugin" class="empty-panel plugin-empty" role="alert"><PackageSearch :size="38" /><h1>{{ t('暂时无法查看这个 Plugin') }}</h1><p>{{ t(error) }}</p><button type="button" class="button button-outline" @click="fetchDetail"><RefreshCw :size="14" />{{ t('重新加载') }}</button></div>
    <template v-else>
      <header class="plugin-detail-header">
        <PluginIcon :name="pluginCoordinate(plugin)" :url="plugin.avatarUrl" />
        <div><div class="plugin-detail-title"><h1>{{ displayName }}</h1><span v-if="version" class="version-badge">v{{ version }}</span></div>
          <p class="plugin-coordinate">{{ pluginCoordinate(plugin) }}</p>
          <div class="plugin-detail-byline"><a :href="pluginRepository(plugin)" target="_blank" rel="noopener noreferrer"><Github :size="14" />{{ t('来源 GitHub') }}<ArrowUpRight :size="12" /></a><span>·</span><a :href="`https://github.com/${encodeURIComponent(plugin.owner)}`" target="_blank" rel="noopener noreferrer">{{ plugin.owner }}</a></div>
        </div>
      </header>
      <p class="plugin-detail-description">{{ plugin.description || t('暂无简介') }}</p>
      <div class="plugin-detail-badges"><span :class="['plugin-availability', { available: pluginInstallable(plugin) }]"><CircleCheck v-if="pluginInstallable(plugin)" :size="13" />{{ pluginInstallable(plugin) ? t('可安装') : t('仓库项目') }}</span><span v-if="plugin.categoryKey" class="plugin-category-tag">{{ pluginCategoryLabel(plugin.categoryKey) }}</span><span v-if="updatedAt">{{ t('{date} 更新', { date: formatDate(updatedAt) }) }}</span><span v-if="plugin.license">{{ plugin.license }}</span></div>

      <div class="plugin-detail-layout">
        <section class="plugin-document-panel">
          <div class="plugin-document-tabs" :aria-label="t('Plugin 内容')">
            <button type="button" :class="{ active: tab === 'readme' }" :aria-pressed="tab === 'readme'" @click="tab = 'readme'"><BookOpen :size="15" />README</button>
            <button type="button" :class="{ active: tab === 'manifest' }" :aria-pressed="tab === 'manifest'" @click="tab = 'manifest'"><Braces :size="15" />{{ t('插件配置') }}</button>
            <a :href="pluginRepository(plugin)" target="_blank" rel="noopener noreferrer" :aria-label="t('在 GitHub 查看')"><ExternalLink :size="14" /></a>
          </div>
          <div v-if="tab === 'readme'" class="plugin-document-body">
            <div v-if="readmeLoading" class="empty-panel"><LoaderCircle :size="24" class="plugin-spinning" /><p>{{ t('正在读取说明文档…') }}</p></div>
            <div v-else-if="readmeError" class="empty-panel"><FileText :size="30" /><h3>{{ t('说明文档暂时无法加载') }}</h3><p>{{ t(readmeError) }}</p><button type="button" class="button button-outline" @click="fetchReadme">{{ t('重新加载') }}</button><a :href="`${pluginRepository(plugin)}#readme`" target="_blank" rel="noopener noreferrer" class="plugin-text-link">{{ t('前往 GitHub 阅读') }}<ArrowUpRight :size="13" /></a></div>
            <article v-else-if="readme" class="markdown plugin-markdown" v-html="renderedReadme" />
            <div v-else class="empty-panel"><FileText :size="30" /><p>{{ t('这个 Plugin 暂无说明文档') }}</p></div>
          </div>
          <div v-else class="plugin-document-body"><p class="plugin-manifest-caption">{{ t('来自仓库的插件配置，安装前可查看依赖和生命周期脚本。') }}</p><pre v-if="plugin.manifest" class="plugin-manifest"><code>{{ JSON.stringify(plugin.manifest, null, 2) }}</code></pre><div v-else class="empty-panel"><Braces :size="30" /><p>{{ t('这个 Plugin 暂无公开配置') }}</p></div></div>
        </section>

        <aside class="plugin-detail-sidebar">
          <section class="plugin-install-panel">
            <span class="plugin-install-icon"><PackagePlus :size="23" /></span>
            <h2>{{ t('给 AI 加一项新能力') }}</h2><p>{{ t('复制提示词，发送给 DeepSeek Harness，由助手检查安装计划并完成安装。') }}</p>
            <button type="button" class="button button-dark" :disabled="!pluginInstallable(plugin) || copying" @click="copyInstall"><LoaderCircle v-if="copying" :size="15" class="plugin-spinning" /><Check v-else-if="copied" :size="15" /><Copy v-else :size="15" />{{ copying ? t('正在检查安装计划…') : copied ? t('提示词已复制') : t('复制安装提示词') }}</button>
            <p v-if="!pluginInstallable(plugin)" class="plugin-install-unavailable">{{ t('这个项目尚未通过可安装性验证。') }}</p>
            <div v-if="installError" class="plugin-inline-error" role="alert">{{ t(installError) }}</div>
            <div v-if="copyFailed" class="plugin-copy-fallback"><label for="plugin-install-prompt">{{ t('复制失败，请手动复制') }}</label><textarea id="plugin-install-prompt" readonly :value="installPrompt" rows="5" @focus="($event.target as HTMLTextAreaElement).select()" /></div>
            <span class="plugin-install-footnote"><GitCommitHorizontal :size="13" />{{ t('安装计划固定到精确 commit') }}</span>
            <span class="plugin-copy-status" role="status" aria-live="polite">{{ copied ? t('提示词已复制') : '' }}</span>
          </section>
          <a class="button button-outline plugin-download" :href="pluginArchive(plugin)" target="_blank" rel="noopener noreferrer"><Download :size="16" />{{ t('下载源码 ZIP') }}<ArrowUpRight :size="13" /></a>
          <section class="plugin-repository-panel"><h2>{{ t('仓库信息') }}</h2><dl><div><dt><Star :size="15" />Stars</dt><dd>{{ formatCount(plugin.stars) }}</dd></div><div><dt><GitFork :size="15" />Forks</dt><dd>{{ formatCount(plugin.forks) }}</dd></div><div><dt><CircleDot :size="15" />{{ t('开放议题') }}</dt><dd>{{ formatCount(plugin.openIssues || 0) }}</dd></div><div><dt><Scale :size="15" />{{ t('许可证') }}</dt><dd>{{ plugin.license || t('未声明') }}</dd></div><div v-if="plugin.headSha"><dt><GitCommitHorizontal :size="15" />Commit</dt><dd :title="plugin.headSha" class="plugin-commit">{{ plugin.headSha.slice(0, 7) }}</dd></div></dl><a :href="pluginRepository(plugin)" target="_blank" rel="noopener noreferrer" class="plugin-text-link">{{ t('在 GitHub 查看') }}<ArrowUpRight :size="13" /></a></section>
          <div v-if="plugin.topics?.length" class="plugin-topics"><span v-for="topic in plugin.topics" :key="topic">{{ topic }}</span></div>
        </aside>
      </div>
    </template>
  </div>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ArrowLeft, ArrowUpRight, BookOpen, Braces, Check, ChevronRight, CircleCheck, CircleDot, Copy, Download, ExternalLink, FileText, Github, GitCommitHorizontal, GitFork, LoaderCircle, PackagePlus, PackageSearch, RefreshCw, Scale, Star } from 'lucide-vue-next'
import PluginIcon from '../components/PluginIcon.vue'
import { formatCount, formatDate } from '../lib/api'
import { t } from '../lib/i18n'
import { copyPluginText, pluginApiBase, pluginArchive, pluginCategoryLabel, pluginCoordinate, pluginInstallable, pluginInstallPrompt, pluginPath, pluginRepository, pluginRequest, renderPluginReadme, type Plugin } from '../lib/plugins'

const route = useRoute()
const plugin = ref<Plugin | null>(null)
const loading = ref(true)
const error = ref('')
const readme = ref('')
const readmeLoading = ref(false)
const readmeError = ref('')
const tab = ref<'readme' | 'manifest'>('readme')
const copied = ref(false)
const copying = ref(false)
const copyFailed = ref(false)
const installError = ref('')
const request = new AbortController()
let readmeRequest: AbortController | undefined
let copyTimer: ReturnType<typeof setTimeout> | undefined
const endpoint = pluginPath(String(route.params.owner), String(route.params.name)).slice(pluginApiBase.length)
const backHref = computed(() => typeof route.query.from === 'string' && (route.query.from === '/plugins' || route.query.from.startsWith('/plugins?')) ? route.query.from : '/plugins')
const displayName = computed(() => typeof plugin.value?.manifest?.displayName === 'string' ? plugin.value.manifest.displayName : plugin.value?.name)
const version = computed(() => typeof plugin.value?.manifest?.version === 'string' ? plugin.value.manifest.version.replace(/^v/, '') : '')
const updatedAt = computed(() => plugin.value?.pushedAt || plugin.value?.githubUpdatedAt)
const renderedReadme = computed(() => plugin.value ? renderPluginReadme(readme.value, plugin.value) : '')
const installPrompt = computed(() => plugin.value ? pluginInstallPrompt(plugin.value, window.location.origin) : '')

async function fetchDetail() {
  loading.value = true; error.value = ''
  try { plugin.value = await pluginRequest<Plugin>(endpoint, request.signal); void fetchReadme() }
  catch (cause) { if (!request.signal.aborted) error.value = cause instanceof Error ? cause.message : 'Plugin 目录暂时无法连接，请稍后重试' }
  finally { if (!request.signal.aborted) loading.value = false }
}
async function fetchReadme() {
  readmeRequest?.abort()
  const current = new AbortController()
  readmeRequest = current
  readmeLoading.value = true; readmeError.value = ''
  try { const text = await pluginRequest<string>(`${endpoint}/readme`, current.signal); if (!current.signal.aborted) readme.value = text }
  catch (cause) { if (!current.signal.aborted) readmeError.value = cause instanceof Error ? cause.message : '说明文档暂时无法加载' }
  finally { if (!current.signal.aborted) readmeLoading.value = false }
}
async function copyInstall() {
  if (!plugin.value || !pluginInstallable(plugin.value) || copying.value) return
  copying.value = true; installError.value = ''; copyFailed.value = false; copied.value = false
  try {
    const plan = await pluginRequest<{ command?: string; source?: string }>(`${endpoint}/install-plan`, request.signal)
    if (!plan.command || !plan.source) throw new Error('这个 Plugin 暂时无法安装')
    copied.value = await copyPluginText(installPrompt.value)
    copyFailed.value = !copied.value
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 2500)
  } catch (cause) { if (!request.signal.aborted) installError.value = cause instanceof Error ? cause.message : '这个 Plugin 暂时无法安装' }
  finally { copying.value = false }
}
onMounted(fetchDetail)
onBeforeUnmount(() => { request.abort(); readmeRequest?.abort(); clearTimeout(copyTimer) })
</script>
