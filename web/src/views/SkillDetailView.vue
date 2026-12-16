<template>
  <div v-if="loading" class="center-state">
    <div class="spinner" />
    <p>{{ t('正在打开这个 Skill…') }}</p>
  </div>
  <div v-else-if="error || !item" class="center-state">
    <PackageSearch :size="38" />
    <h2>{{ t('暂时无法查看这个 Skill') }}</h2>
    <p>{{ t(error) || t('技能不存在或尚未公开') }}</p>
    <router-link to="/" class="button button-outline">{{ t('返回技能广场') }}</router-link>
  </div>
  <section v-else-if="unavailableVersion !== null" class="page-container empty-panel unavailable-version" role="alert">
    <GitBranch :size="32" />
    <h2>{{ t('指定版本不可用') }}</h2>
    <p>{{ t('未找到「{name}」的版本 {version}。', { name: item.skill.displayName, version: unavailableVersion || '—' }) }}</p>
    <div v-if="versions.length" class="version-options">
      <button type="button" class="button button-purple" @click="selectVersion(latestVersionId)">
        {{ t('查看最新版本') }}
      </button>
      <select v-if="versions.length > 1" :aria-label="t('选择版本')" class="field-input" @change="selectVersion(($event.target as HTMLSelectElement).value)">
        <option disabled selected value="">{{ t('选择版本') }}</option>
        <option v-for="version in versions" :key="version._id" :value="version._id">v{{ version.version }}</option>
      </select>
    </div>
    <router-link v-else to="/" class="button button-outline">{{ t('返回技能广场') }}</router-link>
  </section>
  <div v-else class="detail-page page-container">
    <nav class="breadcrumb">
      <button v-if="fromLibrary" type="button" class="back-to-results" @click="router.back()">
        <ArrowLeft :size="14" />{{ t('返回搜索结果') }}
      </button>
      <router-link v-else to="/">{{ t('技能广场') }}</router-link><ChevronRight :size="12" /><router-link
        :to="{ path: '/', query: { q: item.ownerHandle } }"
        >{{ item.ownerHandle }}</router-link
      ><ChevronRight :size="12" /><span>{{ item.skill.slug }}</span>
    </nav>
    <div
      v-if="item.skill.approvalStatus !== 'approved'"
      :class="['notice', item.skill.approvalStatus === 'rejected' ? 'error' : 'warning']"
    >
      <Clock3 :size="16" />
      <div>
        <span>{{
          item.skill.approvalStatus === 'rejected'
            ? t('当前技能未通过审核，请修改后发布新版本。')
            : t('当前技能正在等待审核，通过后将公开展示。')
        }}</span>
        <p v-if="item.skill.approvalStatus === 'rejected' && item.skill.rejectionReason" class="rejection-reason">
          {{ t('拒绝理由：{reason}', { reason: item.skill.rejectionReason }) }}
        </p>
      </div>
    </div>
    <div v-if="viewingOldVersion" class="notice warning old-version-notice">
      <GitBranch :size="16" />
      <span>{{ t('你正在查看历史版本 {version}。', { version: `v${selectedVersion?.version}` }) }}</span>
      <button type="button" @click="selectVersion(latestVersionId)">{{ t('查看最新版本') }}</button>
    </div>
    <div class="detail-hero">
      <div class="detail-heading">
        <SkillIcon class="detail-icon" :category="item.skill.categories?.[0]" :size="27" />
        <div>
          <div class="detail-title">
            <h1>{{ item.skill.displayName }}</h1>
            <span v-if="selectedVersion" class="version-badge">v{{ selectedVersion.version }}</span
            ><button
              v-if="selectedVersion"
              type="button"
              :class="['status-badge', 'safety-badge', safetyBadgeClass(selectedVersion.safetyLevel)]"
              @click="openTab('security')"
            >
              <component :is="safetyIcon(selectedVersion.safetyLevel)" :size="12" />{{ safetyLabel(selectedVersion.safetyLevel) }}
            </button>
          </div>
          <div class="detail-byline">
            <span class="tiny-avatar">{{ item.ownerHandle.slice(0, 1).toUpperCase() }}</span
            >{{ item.ownerHandle }}<span>·</span>{{ categoryLabel(item.skill.categories?.[0]) }}<span>·</span
            >{{ t('{date} 更新', { date: formatDate(item.skill.updatedAt) }) }}
          </div>
        </div>
      </div>
      <router-link
        v-if="canManage"
        :to="{ name: 'publish', query: { skillId: item.skill._id, owner: item.ownerHandle, slug: item.skill.slug } }"
        class="button button-dark"
        ><Plus :size="15" /> {{ t('发布新版本') }}</router-link
      >
    </div>
    <p class="detail-summary">
      {{ cleanSummary(item.skill.summary || item.skill.description) }}
    </p>
    <div class="detail-layout">
      <section class="panel detail-workspace">
        <div class="detail-tabs" role="tablist" :aria-label="t('技能内容')">
          <button
            v-for="tab in tabs"
            :key="tab.id"
            role="tab"
            :aria-selected="activeTab === tab.id"
            :class="{ active: activeTab === tab.id }"
            @click="openTab(tab.id)"
          >
            <component :is="tab.icon" :size="15" />{{ t(tab.label)
            }}<span v-if="tab.id === 'versions'">{{ versions.length }}</span
            ><span v-if="tab.id === 'files'">{{ selectedVersion?.files?.length || 0 }}</span>
          </button>
        </div>
        <div v-if="activeTab === 'readme'" class="detail-content" role="tabpanel">
          <div v-if="readmeLoading" class="empty-panel">
            <div class="spinner" />
            {{ t('正在读取说明文档…') }}
          </div>
          <div v-else-if="readmeError" class="notice error" role="alert">{{ t(readmeError) }}</div>
          <article v-else-if="readme" class="markdown" v-html="renderedMarkdown" @click="openReadmeLink" />
          <div v-else class="empty-panel">
            <FileText :size="30" />
            <h3>{{ t('这个版本暂无说明文档') }}</h3>
          </div>
          <div v-if="skillTags(item.skill).length" class="detail-tags">
            <span v-for="tag in skillTags(item.skill)" :key="tag">{{ tag }}</span>
          </div>
        </div>
        <div v-else-if="activeTab === 'files'" class="detail-content" role="tabpanel">
          <div class="file-section-heading">
            <span>{{ t('{version} 的文件快照', { version: selectedVersion ? `v${selectedVersion.version}` : t('尚未发布') }) }}</span
            ><span>{{ formatBytes(totalSize) }}</span>
          </div>
          <div v-if="!selectedVersion?.files?.length" class="empty-panel">
            <FolderOpen :size="28" />
            <p>{{ t('这个版本暂无文件') }}</p>
          </div>
          <template v-for="file in selectedVersion?.files || []" v-else :key="file.path">
            <button
              class="detail-file"
              :class="{ active: activeFile === file.path }"
              :aria-expanded="activeFile === file.path"
              @click="activeFile === file.path ? closeFile() : openFile(file.path)"
            >
              <FileText :size="16" /><span>{{ file.path }}</span
              ><small>{{ formatBytes(file.size) }}</small
              ><ChevronRight :size="13" />
            </button>
            <div v-if="activeFile === file.path" class="file-preview">
              <div class="file-preview-heading">
                <code>{{ activeFile }}</code
                ><button :aria-label="t('关闭文件预览')" @click="closeFile">
                  <X :size="15" />
                </button>
              </div>
              <p v-if="fileLoading" class="muted">{{ t('正在加载…') }}</p>
              <p v-else-if="fileError" class="notice error" role="alert">{{ t(fileError) }}</p>
              <pre v-else>{{ fileText }}</pre>
            </div>
          </template>
        </div>
        <div v-else-if="activeTab === 'security'" class="detail-content security-content" role="tabpanel">
          <div v-if="scanLoading" class="empty-panel">
            <div class="spinner" />
            {{ t('正在扫描…') }}
          </div>
          <div v-else-if="scanError" class="notice error" role="alert">{{ t(scanError) }}</div>
          <template v-else-if="scanReport">
            <div :class="['scan-summary', scanReport.level]">
              <component :is="safetyIcon(scanReport.level)" :size="26" />
              <div>
                <h2>{{ safetyLabel(scanReport.level) }} · {{ t('{score} 分', { score: scanReport.score }) }}</h2>
                <p>
                  {{
                    t('{version} 共扫描 {files} 个文件，发现 {count} 个问题。', {
                      version: `v${selectedVersion?.version}`,
                      files: scanReport.fileCount,
                      count: scanReport.findings.length,
                    })
                  }}
                </p>
                <small>{{ t('扫描时间：{date}', { date: formatDate(scanReport.scannedAt) }) }}</small>
              </div>
              <button v-if="canManage" class="button button-outline" :disabled="scanLoading" @click="loadScan(true)">
                <RefreshCw :size="13" />{{ t('重新扫描') }}
              </button>
            </div>
            <div class="scan-counts">
              <span v-for="severity in severities" :key="severity" :class="['severity-pill', severity]"
                >{{ severityLabel(severity) }} {{ scanReport.counts[severity] || 0 }}</span
              >
            </div>
            <div v-if="!scanReport.findings.length" class="empty-panel">
              <ShieldCheck :size="28" />
              <p>{{ t('未发现已知的安全风险。') }}</p>
            </div>
            <ul v-else class="scan-findings">
              <li v-for="(finding, index) in scanReport.findings" :key="index" class="scan-finding">
                <div class="scan-finding-heading">
                  <span :class="['severity-pill', finding.severity]">{{ severityLabel(finding.severity) }}</span
                  ><strong>{{ t(finding.title) }}</strong
                  ><button type="button" class="scan-location" @click="openFinding(finding)">
                    <code>{{ finding.path }}:{{ finding.line }}</code>
                  </button>
                </div>
                <pre v-if="finding.snippet">{{ finding.snippet }}</pre>
                <small class="muted">{{ finding.ruleId }}</small>
              </li>
            </ul>
            <p v-if="scanReport.truncated" class="muted">{{ t('问题过多，仅显示前 200 条。') }}</p>
            <p class="scan-disclaimer">
              <Info :size="13" /> {{ t('自动扫描基于规则匹配，可能存在误报或漏报，使用前请自行审阅脚本内容。') }}
            </p>
          </template>
        </div>
        <div v-else class="detail-content versions-content" role="tabpanel">
          <div class="versions-intro">
            <div>
              <h2>{{ t('每一次进化，都有迹可循。') }}</h2>
              <p>{{ t('查看更新记录，或选择任一历史版本浏览和下载。') }}</p>
            </div>
            <GitBranch :size="28" />
          </div>
          <div v-if="!versions.length" class="empty-panel">
            <GitBranch :size="28" />
            <p>{{ t('还没有发布版本') }}</p>
          </div>
          <article
            v-for="version in versions"
            :key="version._id"
            class="release-item"
            :class="{ selected: selectedVersionId === version._id }"
          >
            <div class="release-dot" />
            <div class="release-heading">
              <h3>v{{ version.version }}</h3>
              <span v-if="version._id === latestVersionId" class="status-badge approved">{{ t('最新版本') }}</span
              ><span v-if="version._id === selectedVersionId" class="status-badge">{{ t('当前查看') }}</span
              ><span v-if="version.safetyLevel" :class="['status-badge', safetyBadgeClass(version.safetyLevel)]">{{
                safetyLabel(version.safetyLevel)
              }}</span
              ><time>{{ formatDate(version.createdAt) }}</time>
            </div>
            <p class="release-changelog">{{ version.changelog || t('此版本暂无更新说明。') }}</p>
            <div class="release-footer">
              <span><Files :size="13" /> {{ t('{count} 个文件', { count: version.files?.length || 0 }) }}</span
              ><button
                class="button button-outline"
                :disabled="version._id === selectedVersionId"
                @click="selectVersion(version._id)"
              >
                {{ t('查看此版本') }}</button
              ><button v-if="version._id !== latestVersionId" class="button button-outline" @click="toggleDiff(version)">
                <GitCompare :size="12" />{{ diffFor === version._id ? t('收起对比') : t('与当前版本对比') }}</button
              ><button class="button button-outline" :disabled="!!downloadingId" @click="download(version)">
                <Download :size="12" />{{ downloadingId === version._id ? t('打包中…') : t('下载') }}
              </button>
            </div>
            <div v-if="canManage" class="release-manage">
              <button
                v-if="version._id !== latestVersionId"
                class="button button-outline"
                :disabled="!!versionBusy"
                @click="setCurrent(version)"
              >
                <RotateCcw :size="12" />{{ versionBusy === version._id ? t('切换中…') : t('设为当前版本') }}</button
              ><button
                v-if="versions.length > 1"
                class="button button-outline withdraw-button"
                :disabled="!!versionBusy"
                @click="withdrawTarget = version"
              >
                <Undo2 :size="12" />{{ t('撤回此版本') }}
              </button>
            </div>
            <div v-if="diffFor === version._id" class="version-diff">
              <p v-if="diffLoading" class="muted">{{ t('正在对比…') }}</p>
              <p v-else-if="diffError" class="notice error" role="alert">{{ t(diffError) }}</p>
              <template v-else-if="diff">
                <p class="version-diff-title">
                  {{
                    t('v{from} → v{to}：新增 {added}，删除 {removed}，修改 {modified}，未变 {unchanged}', {
                      from: diff.from.version,
                      to: diff.to.version,
                      added: diff.added.length,
                      removed: diff.removed.length,
                      modified: diff.modified.length,
                      unchanged: diff.unchangedCount,
                    })
                  }}
                </p>
                <ul>
                  <li v-for="file in diff.added" :key="'a' + file.path" class="diff-added">+ <code>{{ file.path }}</code></li>
                  <li v-for="file in diff.removed" :key="'r' + file.path" class="diff-removed">− <code>{{ file.path }}</code></li>
                  <li v-for="file in diff.modified" :key="'m' + file.path" class="diff-modified">
                    ~ <code>{{ file.path }}</code> <small>{{ formatBytes(file.fromSize) }} → {{ formatBytes(file.toSize) }}</small>
                  </li>
                </ul>
                <p v-if="!diff.added.length && !diff.removed.length && !diff.modified.length" class="muted">
                  {{ t('两个版本的文件完全相同。') }}
                </p>
              </template>
            </div>
          </article>
        </div>
      </section>
      <aside class="detail-sidebar">
        <section class="panel">
          <div class="panel-heading"><PackageOpen :size="16" /> {{ t('下载技能') }}</div>
          <div class="panel-body download-panel">
            <template v-if="versions.length > 1">
              <label for="version-select">{{ t('选择版本') }}</label
              ><select id="version-select" v-model="selectedVersionId" @change="changeVersion">
                <option v-for="version in versions" :key="version._id" :value="version._id">
                  v{{ version.version }}{{ version._id === latestVersionId ? t(' · 最新版本') : '' }}
                </option>
              </select>
            </template>
            <div class="download-facts">
              <span>{{ t('发布时间') }}</span><strong>{{ formatDate(selectedVersion?.createdAt || 0) }}</strong
              ><span>{{ t('文件数量') }}</span><strong>{{ t('{count} 个文件', { count: selectedVersion?.files?.length || 0 }) }}</strong
              ><span>{{ t('文件大小') }}</span><strong>{{ formatBytes(totalSize) }}</strong>
            </div>
            <button
              class="button button-purple"
              :disabled="!selectedVersion || !!downloadingId"
              @click="selectedVersion && download(selectedVersion)"
            >
              <Download :size="15" />{{
                downloadingId
                  ? t('正在打包…')
                  : selectedVersion ? t('下载 ZIP · v{version}', { version: selectedVersion.version }) : t('尚未发布')
              }}
            </button>
            <details v-if="selectedVersion" class="install-help">
              <summary>{{ t('如何安装到 TP Cowork？') }} <ChevronDown :size="15" /></summary>
              <ol>
                <li>{{ t('在桌面端打开「工具箱」中的「技能」。') }}</li>
                <li>{{ t('点击「导入技能」，选择「从 ZIP 技能包导入」。') }}</li>
                <li>{{ t('选择刚下载的 ZIP，核对并确认导入后，在「我的技能」中查看。') }}</li>
              </ol>
            </details>
          </div>
        </section>
        <div v-if="operationError" class="notice error" role="alert">{{ t(operationError) }}</div>
        <section v-if="selectedVersion && !readmeLoading" class="trial-prompt">
          <div>
            <strong>{{ t('试用示例') }}</strong>
            <button type="button" @click="copyPrompt">
              <component :is="copyStatus === 'copied' ? Check : Copy" :size="14" />
              <span aria-live="polite">{{ copyStatus === 'copied' ? t('已复制') : t('复制指令') }}</span>
            </button>
          </div>
          <p>{{ trialPrompt }}</p>
          <small role="status">{{ copyStatus === 'failed' ? t('复制失败，请手动复制') : t('安装后，将指令粘贴到新对话中试用。') }}</small>
        </section>
        <button v-if="canManage" class="delete-skill" @click="showDelete = true">
          <Trash2 :size="13" /> {{ t('删除技能') }}
        </button>
      </aside>
    </div>
    <div
      v-if="showDelete"
      class="dialog-mask"
      @click.self="showDelete = false"
      @keydown.esc="showDelete = false"
    >
      <section class="dialog-panel" role="dialog" aria-modal="true" aria-labelledby="delete-title">
        <span class="dialog-icon"><Trash2 :size="24" /></span>
        <h2 id="delete-title">{{ t('删除这个 Skill？') }}</h2>
        <p>{{ t('「{name}」及其历史版本将从技能广场下架，其他用户将无法查看或下载。', { name: item.skill.displayName }) }}</p>
        <div class="dialog-actions">
          <button ref="deleteCancel" class="button button-outline" :disabled="deleting" @click="showDelete = false">{{ t('取消') }}</button
          ><button class="button button-danger" :disabled="deleting" @click="deleteSkill">
            {{ deleting ? t('删除中…') : t('确认删除') }}
          </button>
        </div>
      </section>
    </div>
    <div
      v-if="withdrawTarget"
      class="dialog-mask"
      @click.self="withdrawTarget = null"
      @keydown.esc="withdrawTarget = null"
    >
      <section class="dialog-panel" role="dialog" aria-modal="true" aria-labelledby="withdraw-title">
        <span class="dialog-icon"><Undo2 :size="24" /></span>
        <h2 id="withdraw-title">{{ t('撤回 {version}？', { version: `v${withdrawTarget.version}` }) }}</h2>
        <p>{{ t('撤回后该版本将无法查看和下载，版本号也不能再次使用。') }}</p>
        <p v-if="withdrawTarget._id === latestVersionId">
          {{ t('这是当前版本，撤回后将自动切换到剩余的最高版本。') }}
        </p>
        <p v-if="withdrawTarget._id === latestVersionId && !isAdmin">
          {{ t('当前版本变更后，技能需要重新审核。') }}
        </p>
        <div class="dialog-actions">
          <button ref="withdrawCancel" class="button button-outline" :disabled="!!versionBusy" @click="withdrawTarget = null">
            {{ t('取消') }}</button
          ><button class="button button-danger" :disabled="!!versionBusy" @click="withdraw">
            {{ versionBusy ? t('撤回中…') : t('确认撤回') }}
          </button>
        </div>
      </section>
    </div>
  </div>
</template>
<script setup lang="ts">
import { t } from '../lib/i18n'
import { ref, computed, nextTick, onMounted, onBeforeUnmount, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import MarkdownIt from 'markdown-it'
import {
  ArrowLeft,
  Check,
  ChevronDown,
  Copy,
  ChevronRight,
  Clock3,
  Download,
  FileText,
  Files,
  FolderOpen,
  GitBranch,
  Info,
  PackageOpen,
  PackageSearch,
  Plus,
  Trash2,
  X,
  GitCompare,
  RefreshCw,
  RotateCcw,
  ShieldAlert,
  ShieldCheck,
  ShieldQuestion,
  Undo2,
} from 'lucide-vue-next'
import { currentUser } from '../lib/auth'
import SkillIcon from '../components/SkillIcon.vue'
import { copyText } from '../lib/clipboard'
import { examplePrompt, resolveVersion } from '../lib/skill-detail'
import { apiUrl } from '../lib/api-url'
import {
  api,
  categoryLabel,
  cleanSummary,
  formatBytes,
  formatDate,
  safetyBadgeClass,
  safetyLabel,
  severities,
  severityLabel,
  skillTags,
  type ScanFinding,
  type ScanReport,
  type SkillItem,
  type SkillVersion,
  type VersionChange,
  type VersionDiff,
} from '../lib/api'
import { resolveSkillLink } from '../lib/skill-file'
const route = useRoute(),
  router = useRouter()
const detailPath = route.path
const requestedVersion = computed(() => {
  const value = route.query.version
  return value === undefined || typeof value === 'string' ? value : ''
})
const fromLibrary = computed(() => {
  const previousPage = router.options.history.state.back
  return route.path === detailPath && typeof previousPage === 'string' && /^\/(?:[?#]|$)/.test(previousPage)
})
const md = new MarkdownIt({ html: false, linkify: true, typographer: true })
const renderLink = md.renderer.rules.link_open ?? ((tokens, index, options, _env, self) => self.renderToken(tokens, index, options))
md.renderer.rules.link_open = (tokens, index, options, env, self) => {
  if (/^https?:/i.test(tokens[index]!.attrGet('href') || '')) {
    tokens[index]!.attrSet('target', '_blank')
    tokens[index]!.attrSet('rel', 'noopener noreferrer')
  }
  return renderLink(tokens, index, options, env, self)
}
const item = ref<SkillItem | null>(null),
  unavailableVersion = ref<string | null>(null),
  versions = ref<SkillVersion[]>([]),
  selectedVersionId = ref(''),
  latestVersionId = ref('')
const loading = ref(true),
  error = ref(''),
  operationError = ref(''),
  readme = ref(''),
  readmeError = ref(''),
  readmeLoading = ref(false)
const activeTab = ref(route.query.tab === 'security' ? 'security' : 'readme'),
  activeFile = ref(''),
  fileText = ref(''),
  fileError = ref(''),
  fileLoading = ref(false)
const showDelete = ref(false),
  deleting = ref(false),
  downloadingId = ref('')
const scanReport = ref<ScanReport | null>(null),
  scanReportFor = ref(''),
  scanLoading = ref(false),
  scanError = ref('')
const diffFor = ref(''),
  diff = ref<VersionDiff | null>(null),
  diffLoading = ref(false),
  diffError = ref('')
const withdrawTarget = ref<SkillVersion | null>(null),
  versionBusy = ref('')
let readmeRequest = 0,
  fileRequest = 0,
  scanRequest = 0,
  diffRequest = 0
const tabs = [
  { id: 'readme', label: '技能说明', icon: FileText },
  { id: 'files', label: '文件', icon: Files },
  { id: 'versions', label: '版本历史', icon: GitBranch },
  { id: 'security', label: '安全扫描', icon: ShieldCheck },
]
const safetyIcon = (level?: string | null) =>
  level === 'safe' ? ShieldCheck : level === 'warning' || level === 'danger' ? ShieldAlert : ShieldQuestion
const selectedVersion = computed(() => versions.value.find((v) => v._id === selectedVersionId.value))
const viewingOldVersion = computed(() => !!selectedVersion.value && selectedVersionId.value !== latestVersionId.value)
const deleteCancel = ref<HTMLButtonElement | null>(null)
watch(showDelete, (open) => {
  if (open) void nextTick(() => deleteCancel.value?.focus())
})
const isOwner = computed(() => currentUser.value?.username === item.value?.ownerHandle)
const isAdmin = computed(() => currentUser.value?.role === 'admin')
/** Owner or admin: may delete the skill and manage its versions. */
const canManage = computed(() => isOwner.value || isAdmin.value)
const withdrawCancel = ref<HTMLButtonElement | null>(null)
watch(withdrawTarget, (target) => {
  if (target) void nextTick(() => withdrawCancel.value?.focus())
})
// Keep a review deep link shareable while the report is open.
watch(() => route.query.tab, (tab) => {
  if (route.path !== detailPath) return
  if (tab === 'security') activeTab.value = 'security'
  else if (activeTab.value === 'security') activeTab.value = 'readme'
})
function openTab(tab: string) {
  activeTab.value = tab
  if ((route.query.tab === 'security') !== (tab === 'security')) {
    void router.replace({ query: { ...route.query, tab: tab === 'security' ? 'security' : undefined } })
  }
}
watch(activeTab, (tab) => {
  if (tab === 'security') void loadScan()
})
const totalSize = computed(() => selectedVersion.value?.files?.reduce((sum, file) => sum + file.size, 0) || 0)
const documentTokens = computed(() => md.parse(readme.value.replace(/^---\r?\n[\s\S]*?\r?\n---(?:\r?\n|$)/, ''), {}))
const renderedMarkdown = computed(() => md.renderer.render(documentTokens.value, md.options, {}))
const trialPrompt = computed(() => examplePrompt(documentTokens.value)
  || t('请介绍「{name}」能帮我完成哪些任务，并列出需要我提供的材料。', { name: item.value?.skill.displayName || '' }))
const copyStatus = ref<'idle' | 'copied' | 'failed'>('idle')
let copyTimer: number | undefined
function clearCopyStatus() {
  window.clearTimeout(copyTimer)
  copyStatus.value = 'idle'
}
watch([trialPrompt, selectedVersionId], clearCopyStatus)
onBeforeUnmount(clearCopyStatus)
async function copyPrompt() {
  clearCopyStatus()
  const text = trialPrompt.value
  const copied = await copyText(text)
  if (text !== trialPrompt.value) return
  copyStatus.value = copied ? 'copied' : 'failed'
  copyTimer = window.setTimeout(clearCopyStatus, 2500)
}
async function loadSkill(withdrawnVersion?: string) {
  const result = await api<SkillItem | null>('query', 'skills:getBySlug', {
    ownerHandle: route.params.owner,
    slug: route.params.slug,
  })
  if (!result) throw new Error('技能不存在，或当前账号没有查看权限。')
  const releases = await api<SkillVersion[]>('query', 'skills:listVersions', { skillId: result.skill._id })
  if (route.path !== detailPath) return
  item.value = result
  versions.value = releases
  // Only an explicit withdrawal of the viewed release can fall back to the current one.
  await applyVersion(requestedVersion.value === withdrawnVersion ? undefined : requestedVersion.value)
}
async function applyVersion(requested?: string) {
  const selection = resolveVersion(versions.value, item.value?.latestVersion?._id || item.value?.skill.latestVersionId, requested)
  latestVersionId.value = selection.latestId
  selectedVersionId.value = selection.selectedId
  unavailableVersion.value = selection.unavailable
  await changeVersion()
}
watch(requestedVersion, (requested) => {
  if (route.path !== detailPath || !item.value || (selectedVersion.value && selectedVersion.value.version === requested)) return
  activeTab.value = route.query.tab === 'security' ? 'security' : 'readme'
  void applyVersion(requested)
})
onMounted(async () => {
  try {
    await loadSkill()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
})
async function loadScan(force = false) {
  const version = selectedVersion.value
  if (!version || (!force && scanReportFor.value === version._id && scanReport.value)) return
  const requestId = ++scanRequest
  scanLoading.value = true
  scanError.value = ''
  try {
    const report = force
      ? await api<ScanReport>('mutation', 'skills:rescanVersion', { versionId: version._id })
      : await api<ScanReport>('query', 'skills:getScanReport', { versionId: version._id })
    if (requestId !== scanRequest) return
    scanReport.value = report
    scanReportFor.value = version._id
    // Legacy versions are scanned on first view; reflect the result in badges right away.
    version.safetyLevel = report.level
    version.safetyScore = report.score
  } catch (e) {
    if (requestId === scanRequest) scanError.value = e instanceof Error ? e.message : '安全扫描失败，请稍后重试'
  } finally {
    if (requestId === scanRequest) scanLoading.value = false
  }
}
function openFinding(finding: ScanFinding) {
  openTab('files')
  void openFile(finding.path)
  void nextTick(() => document.querySelector('.file-preview')?.scrollIntoView({ block: 'center' }))
}
async function toggleDiff(version: SkillVersion) {
  if (diffFor.value === version._id) {
    diffFor.value = ''
    diffRequest++
    return
  }
  const requestId = ++diffRequest
  diffFor.value = version._id
  diff.value = null
  diffError.value = ''
  diffLoading.value = true
  try {
    const result = await api<VersionDiff>('query', 'skills:diffVersions', {
      fromVersionId: version._id,
      toVersionId: latestVersionId.value,
    })
    if (requestId === diffRequest) diff.value = result
  } catch (e) {
    if (requestId === diffRequest) diffError.value = e instanceof Error ? e.message : '版本对比失败'
  } finally {
    if (requestId === diffRequest) diffLoading.value = false
  }
}
async function changeCurrentVersion(version: SkillVersion, path: string) {
  versionBusy.value = version._id
  operationError.value = ''
  try {
    await api<VersionChange>('mutation', path, { versionId: version._id })
    diffFor.value = ''
    withdrawTarget.value = null
    await loadSkill(path === 'skills:withdrawVersion' ? version.version : undefined)
  } catch (e) {
    withdrawTarget.value = null
    operationError.value = e instanceof Error ? e.message : '操作失败，请稍后重试'
  } finally {
    versionBusy.value = ''
  }
}
function setCurrent(version: SkillVersion) {
  if (!isAdmin.value && !window.confirm(t('设为当前版本后，技能需要重新审核才会公开展示。确定继续？'))) return
  void changeCurrentVersion(version, 'skills:setCurrentVersion')
}
function withdraw() {
  if (withdrawTarget.value) void changeCurrentVersion(withdrawTarget.value, 'skills:withdrawVersion')
}
async function changeVersion() {
  const requestId = ++readmeRequest
  fileRequest++
  scanRequest++
  scanReport.value = null
  scanReportFor.value = ''
  scanError.value = ''
  scanLoading.value = false
  if (activeTab.value === 'security') void loadScan()
  activeFile.value = ''
  fileText.value = ''
  fileError.value = ''
  readme.value = ''
  readmeError.value = ''
  readmeLoading.value = false
  const version = selectedVersion.value
  if (!version) return
  if (route.query.version !== version.version) {
    void router.replace({ query: { ...route.query, version: version.version } })
  }
  const path =
    version.readmePath || version.files?.find((f) => /^(skill|skills|readme)\.md$/i.test(f.path))?.path
  if (!path) return
  readmeLoading.value = true
  try {
    const body = await api<{ text: string }>('action', 'skills:getFileText', { versionId: version._id, path })
    if (requestId === readmeRequest) readme.value = body.text
  } catch (e) {
    if (requestId === readmeRequest) readmeError.value = e instanceof Error ? e.message : '说明文档加载失败'
  } finally {
    if (requestId === readmeRequest) readmeLoading.value = false
  }
}
function selectVersion(id: string) {
  unavailableVersion.value = null
  selectedVersionId.value = id
  activeTab.value = route.query.tab === 'security' ? 'security' : 'readme'
  void changeVersion()
}
// README links point at files in the skill, which have no page of their own.
function openReadmeLink(event: MouseEvent) {
  const href = (event.target as HTMLElement).closest('a')?.getAttribute('href')
  const version = selectedVersion.value
  if (!href || !version) return
  const link = resolveSkillLink(href, version.readmePath || 'SKILL.md', version.files?.map((file) => file.path) || [])
  if (!link) return
  event.preventDefault()
  operationError.value = ''
  if (!link.exists) {
    operationError.value = `这个版本中没有找到文件：${link.path}`
    return
  }
  openTab('files')
  void openFile(link.path)
  void nextTick(() => document.querySelector('.file-preview')?.scrollIntoView({ block: 'center' }))
}
function closeFile() {
  activeFile.value = ''
  fileRequest++
}
async function openFile(path: string) {
  const requestId = ++fileRequest
  activeFile.value = path
  fileText.value = ''
  fileError.value = ''
  fileLoading.value = true
  try {
    const body = await api<{ text: string }>('action', 'skills:getFileText', {
      versionId: selectedVersionId.value,
      path,
    })
    if (requestId === fileRequest) fileText.value = body.text
  } catch (e) {
    if (requestId === fileRequest) fileError.value = e instanceof Error ? e.message : '文件读取失败'
  } finally {
    if (requestId === fileRequest) fileLoading.value = false
  }
}
async function download(version: SkillVersion) {
  if (downloadingId.value) return
  downloadingId.value = version._id
  operationError.value = ''
  try {
    const token = localStorage.getItem('tpcoworkhub.token')
    const params = new URLSearchParams({ versionId: version._id, name: item.value?.skill.slug || 'skill' })
    const response = await fetch(apiUrl(`/tpcoworkapi/convex/skill-version-download?${params}`), {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
    })
    if (!response.ok) throw new Error('下载失败，请稍后重试。')
    const url = URL.createObjectURL(await response.blob()),
      link = document.createElement('a')
    link.href = url
    link.download = `${item.value?.skill.slug}-v${version.version}.zip`
    document.body.appendChild(link)
    link.click()
    link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 10000)
  } catch (e) {
    operationError.value = e instanceof Error ? e.message : '下载失败'
  } finally {
    downloadingId.value = ''
  }
}
async function deleteSkill() {
  deleting.value = true
  operationError.value = ''
  try {
    await api('mutation', 'skills:setOwnedSkillSoftDeleted', { skillId: item.value?.skill._id })
    await router.push('/')
  } catch (e) {
    showDelete.value = false
    operationError.value = e instanceof Error ? e.message : '删除失败'
  } finally {
    deleting.value = false
  }
}
</script>
<style scoped>
.rejection-reason {
  margin: 8px 0 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.detail-page {
  padding-bottom: 65px;
}
.back-to-results,
.version-options {
  display: flex;
  align-items: center;
  gap: 8px;
}
.back-to-results {
  color: var(--accent-deep);
}
.unavailable-version {
  margin-top: 48px;
  max-width: 720px;
  overflow-wrap: anywhere;
}
.unavailable-version h2 {
  font-size: 22px;
  color: var(--ink);
}
.unavailable-version p {
  font-size: 15px;
}
.version-options {
  justify-content: center;
  flex-wrap: wrap;
}
.version-options select {
  width: auto;
  max-width: 100%;
  padding: 9px;
}
.detail-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  margin: 18px 0 13px;
}
.detail-heading {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
}
.detail-heading > div {
  min-width: 0;
  overflow-wrap: anywhere;
}
.detail-title .version-badge {
  max-width: 100%;
  overflow-wrap: anywhere;
  white-space: normal;
}
.detail-icon {
  width: 56px;
  height: 56px;
  border-radius: 14px;
}
.detail-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}
.detail-title h1 {
  font-size: 22px;
  font-weight: 650;
  letter-spacing: -1px;
  line-height: 1.4;
  margin: 0 0 2px;
  overflow-wrap: anywhere;
}
.detail-byline {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  font-size: 13px;
  color: var(--ink-soft);
}
.detail-byline > span:not(.tiny-avatar) {
  color: var(--ink-soft);
}
.detail-summary {
  max-width: 850px;
  color: #424e62;
  overflow-wrap: anywhere;
  font-size: 15px;
  line-height: 1.8;
  margin-bottom: 18px;
}
.detail-tags {
  display: flex;
  gap: 7px;
  margin-top: 24px;
  flex-wrap: wrap;
  overflow-wrap: anywhere;
}
.detail-tags span {
  font-size: 12px;
  background: #f7f3fa;
  color: var(--ink-soft);
  padding: 3px 8px;
  border-radius: 5px;
}
.detail-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 322px;
  gap: 24px;
  margin-top: 21px;
}
.detail-workspace {
  align-self: start;
  min-width: 0;
}
.detail-tabs {
  display: flex;
  overflow-x: auto;
  gap: 27px;
  padding: 0 24px;
  border-bottom: 1px solid var(--line);
}
.detail-tabs button {
  display: flex;
  align-items: center;
  gap: 6px;
  border: 0;
  border-bottom: 2px solid transparent;
  padding: 14px 0;
  background: none;
  white-space: nowrap;
  color: var(--ink-soft);
  font-size: 14px;
}
.detail-tabs button.active {
  color: var(--accent-deep);
  border-bottom-color: var(--accent);
  font-weight: 600;
}
.detail-tabs button span {
  padding: 0 5px;
  font: 12px/1.6 var(--font-mono);
  background: #f7f3fa;
  border-radius: 4px;
}
.detail-content {
  padding: 24px 30px;
  min-height: 350px;
}
.detail-sidebar {
  display: flex;
  flex-direction: column;
  gap: 15px;
  position: sticky;
  top: 80px;
  align-self: start;
}
.download-panel > .download-facts:first-child {
  margin-top: 0;
}
.old-version-notice button {
  margin-left: auto;
  padding: 0;
  border: 0;
  background: none;
  color: inherit;
  font-weight: 600;
  text-decoration: underline;
  white-space: nowrap;
}
.download-panel {
  display: flex;
  flex-direction: column;
  padding: 18px 20px 14px;
}
.download-panel label {
  font-size: 13px;
  color: var(--ink-soft);
  margin-bottom: 7px;
}
.download-panel select {
  width: 100%;
  border: 1px solid #eae3f0;
  border-radius: 7px;
  background: white;
  color: var(--ink);
  padding: 8px;
  font: 13px var(--font-mono);
}
.download-facts {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 7px;
  font-size: 13px;
  color: var(--ink-soft);
  margin: 15px 0;
}
.download-facts strong {
  font-weight: 530;
  color: var(--ink);
  text-align: right;
}
.detail-sidebar .panel-heading {
  padding: 13px 20px;
  font-size: 15px;
}
.download-panel .button {
  min-height: 42px;
  white-space: normal;
  overflow-wrap: anywhere;
}
.install-help {
  margin-top: 12px;
  font-size: 13px;
}
.install-help summary,
.trial-prompt button {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: var(--accent-deep);
  font-size: 13px;
  cursor: pointer;
}
.install-help[open] summary svg {
  transform: rotate(180deg);
}
.install-help ol {
  list-style: decimal;
  padding-left: 20px;
  margin: 12px 0 2px;
  color: #424e62;
}
.install-help li + li {
  margin-top: 6px;
}
.trial-prompt {
  padding: 16px 20px;
  background: #f8f8ff;
  border: 1px solid #e9e6fc;
  border-radius: 12px;
}
.trial-prompt > div {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}
.trial-prompt p {
  margin: 10px 0;
  color: #41485e;
  line-height: 1.75;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  user-select: text;
}
.trial-prompt small {
  color: var(--ink-soft);
  font-size: 12px;
}
@media (min-width: 851px) {
  .detail-summary {
    margin-left: 70px;
  }
}
.delete-skill {
  display: flex;
  justify-content: center;
  gap: 6px;
  align-items: center;
  color: var(--ink-soft);
  background: none;
  border: 0;
  font-size: 12px;
  padding: 10px;
}
.delete-skill:hover {
  color: var(--ink-soft);
}
.versions-intro {
  display: flex;
  justify-content: space-between;
  color: var(--ink-soft);
  border-bottom: 1px solid var(--line);
  padding-bottom: 22px;
  margin-bottom: 25px;
  gap: 15px;
}
.versions-intro h2 {
  font-size: 16px;
  color: var(--ink-soft);
  margin-bottom: 5px;
  font-weight: 550;
}
.versions-intro p {
  font-size: 12px;
  color: var(--ink-soft);
  margin: 0;
}
.release-item {
  position: relative;
  margin-left: 7px;
  padding: 0 0 28px 25px;
  border-left: 1px solid #e9e0f1;
}
.release-item:last-child {
  padding-bottom: 8px;
}
.release-dot {
  position: absolute;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #dfd3e9;
  outline: 5px solid white;
  left: -4.5px;
  top: 6px;
}
.release-item.selected .release-dot {
  background: #ad90c3;
}
.release-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.release-heading h3 {
  font: 600 14px var(--font-mono);
  color: var(--ink-soft);
  margin: 0;
}
.release-heading time {
  margin-left: auto;
  font-size: 12px;
  color: var(--ink-soft);
}
.release-changelog {
  white-space: pre-wrap;
  font-size: 12px;
  color: var(--ink-soft);
  margin: 14px 0;
}
.release-footer {
  display: flex;
  align-items: center;
  gap: 8px;
}
.release-footer > span {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--ink-soft);
  margin-right: auto;
}
.release-footer .button {
  font-size: 12px;
  min-height: 29px;
  padding: 5px 9px;
}
.file-section-heading {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--ink-soft);
  margin-bottom: 15px;
}
.detail-file {
  display: flex;
  align-items: center;
  gap: 10px;
  background: white;
  padding: 13px 10px;
  width: 100%;
  text-align: left;
  border: 0;
  border-bottom: 1px solid #f1eaf6;
  color: var(--ink-soft);
  font-size: 12px;
}
.detail-file:hover,
.detail-file.active {
  background: #fcf9fe;
}
.detail-file > span {
  flex: 1;
  overflow-wrap: anywhere;
}
.detail-file small {
  color: var(--ink-soft);
  white-space: nowrap;
}
.file-preview {
  margin-top: 20px;
  border: 1px solid #eadff2;
  border-radius: 8px;
  overflow: hidden;
}
.file-preview-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 11px 15px;
  background: #fbf6fe;
  color: var(--ink-soft);
  font-size: 12px;
}
.file-preview-heading button {
  border: 0;
  background: none;
  color: var(--ink-soft);
}
.file-preview pre {
  padding: 18px;
  max-height: 550px;
  overflow: auto;
  font: 12px/1.8 var(--font-mono);
  color: var(--ink-soft);
  margin: 0;
}
.file-preview > p {
  padding: 15px;
}
.dialog-mask {
  position: fixed;
  inset: 0;
  background: #30213e55;
  backdrop-filter: blur(5px);
  z-index: 100;
  padding: 25px;
  display: grid;
  place-items: center;
}
.dialog-panel {
  background: white;
  border-radius: 18px;
  padding: 30px;
  max-width: 430px;
  box-shadow: 0 20px 90px #35214822;
}
.dialog-icon {
  display: inline-flex;
  padding: 13px;
  border-radius: 12px;
  background: #fff0f1;
  color: var(--ink-soft);
}
.dialog-panel h2 {
  font-size: 21px;
  margin: 20px 0 12px;
  color: var(--ink-soft);
}
.dialog-panel p {
  font-size: 12px;
  color: var(--ink-soft);
  line-height: 1.9;
}
.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 9px;
  margin-top: 25px;
}
@media (max-width: 850px) {
  .detail-layout {
    grid-template-columns: minmax(0, 1fr) 240px;
    gap: 16px;
  }
  .detail-title h1 {
    font-size: 24px;
  }
  .detail-icon {
    width: 50px;
    height: 50px;
  }
  .detail-content {
    padding: 23px;
  }
}
@media (max-width: 640px) {
  .detail-hero {
    align-items: flex-start;
    flex-direction: column;
    margin-top: 24px;
  }
  .detail-title h1 {
    font-size: 23px;
  }
  .detail-layout {
    grid-template-columns: 1fr;
  }
  .detail-sidebar {
    position: static;
    grid-row: 1;
  }
  .download-facts {
    margin: 15px 0;
  }
  .detail-content {
    padding: 20px;
  }
  .detail-tabs {
    gap: 20px;
    padding: 0 20px;
  }
  .detail-tabs button {
    font-size: 12px;
  }
  .detail-heading {
    gap: 12px;
  }
  .release-heading time {
    width: 100%;
    margin-left: 0;
  }
  .detail-page {
    padding-bottom: 35px;
  }
}
.versions-intro h2,
.release-heading h3,
.dialog-panel h2 {
  color: var(--ink);
}
.dialog-icon,
.delete-skill:hover {
  color: #c47777;
}
/* ---- security scan ---- */
.safety-badge {
  gap: 4px;
  border: 0;
  cursor: pointer;
  font: inherit;
  font-size: 12px;
}
.scan-summary {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 16px 18px;
  border-radius: 10px;
  border: 1px solid var(--line);
  background: var(--surface-muted);
  color: var(--ink-soft);
}
.scan-summary.safe {
  background: var(--status-success-bg);
  color: var(--status-success-fg);
}
.scan-summary.warning {
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
}
.scan-summary.danger {
  background: var(--status-error-bg);
  color: var(--status-error-fg);
}
.scan-summary > div {
  flex: 1;
  min-width: 0;
}
.scan-summary h2 {
  margin: 0 0 4px;
  font-size: 15px;
  font-weight: 650;
}
.scan-summary p {
  margin: 0 0 4px;
  font-size: 12px;
  color: var(--ink-soft);
}
.scan-summary small {
  font-size: 11px;
  color: var(--ink-soft);
}
.scan-summary .button {
  font-size: 12px;
  min-height: 29px;
  padding: 5px 9px;
  gap: 5px;
}
.scan-counts {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 14px 0;
}
.severity-pill {
  display: inline-flex;
  align-items: center;
  font-size: 11px;
  font-weight: 600;
  border-radius: 4px;
  padding: 2px 7px;
  white-space: nowrap;
  background: var(--surface-muted);
  color: var(--ink-soft);
}
.severity-pill.critical {
  background: #c44747;
  color: #fff;
}
.severity-pill.high {
  background: var(--status-error-bg);
  color: var(--status-error-fg);
}
.severity-pill.medium {
  background: var(--status-warning-bg);
  color: var(--status-warning-fg);
}
.scan-findings {
  list-style: none;
  margin: 0;
  padding: 0;
}
.scan-finding {
  padding: 12px 0;
  border-top: 1px solid var(--line);
}
.scan-finding-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
  color: var(--ink);
}
.scan-location {
  margin-left: auto;
  border: 0;
  background: none;
  padding: 0;
  cursor: pointer;
  color: var(--accent);
  font-size: 12px;
  overflow-wrap: anywhere;
}
.scan-finding pre {
  margin: 8px 0 4px;
  padding: 8px 10px;
  background: var(--surface-muted);
  border-radius: 6px;
  font: 12px/1.5 var(--font-mono);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  color: var(--ink);
}
.scan-disclaimer {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 16px 0 0;
  font-size: 12px;
  color: var(--ink-soft);
}
/* ---- version management ---- */
.release-manage {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}
.release-manage .button,
.release-footer .button {
  gap: 5px;
}
.release-manage .button {
  font-size: 12px;
  min-height: 29px;
  padding: 5px 9px;
}
.withdraw-button {
  color: #985757;
}
.version-diff {
  margin-top: 12px;
  padding: 12px 14px;
  border: 1px solid var(--line);
  border-radius: 8px;
  font-size: 12px;
}
.version-diff-title {
  margin: 0 0 8px;
  color: var(--ink);
  font-weight: 600;
}
.version-diff ul {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 4px;
}
.version-diff li {
  overflow-wrap: anywhere;
}
.version-diff small {
  color: var(--ink-soft);
}
.diff-added {
  color: var(--status-success-fg);
}
.diff-removed {
  color: var(--status-error-fg);
}
.diff-modified {
  color: var(--status-warning-fg);
}
@media (max-width: 640px) {
  .scan-summary {
    flex-wrap: wrap;
  }
  .release-footer {
    flex-wrap: wrap;
  }
}
</style>
