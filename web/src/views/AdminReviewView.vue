<template>
  <section class="adm-page">
    <!-- Unified Page Header -->
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('技能审核') }}</h1>
          <span class="adm-badge" :class="pendingList.length ? 'adm-badge-warn' : 'adm-badge-success'">
            {{ t('待审核') }} {{ pendingList.length }}
          </span>
        </div>
        <p class="adm-page-desc">{{ t('审核用户提交的技能，通过后将对外公开展示') }}</p>
      </div>
      <div class="adm-page-actions">
        <button
          type="button"
          class="adm-btn"
          :disabled="loading || processingId !== null"
          @click="loadList"
        >
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('刷新') }}</span>
        </button>
      </div>
    </header>

    <!-- Unified KPI Row -->
    <div class="adm-kpi-grid adm-kpi-grid-3">
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('待审核') }}</span>
          <span class="adm-kpi-icon warn"><Clock :size="15" /></span>
        </div>
        <div class="adm-kpi-value warn">{{ pendingList.length }}</div>
      </article>
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('本次已通过') }}</span>
          <span class="adm-kpi-icon success"><CheckCircle2 :size="15" /></span>
        </div>
        <div class="adm-kpi-value success">{{ approvedCount }}</div>
      </article>
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('本次已拒绝') }}</span>
          <span class="adm-kpi-icon danger"><XCircle :size="15" /></span>
        </div>
        <div class="adm-kpi-value danger">{{ rejectedCount }}</div>
      </article>
    </div>

    <div v-if="isAdmin && error" class="adm-alert error" role="alert">
      <span>{{ t(error) }}</span>
    </div>

    <!-- No Permission -->
    <div v-if="!isAdmin" class="adm-card">
      <div class="adm-empty">
        <span class="adm-empty-icon"><AlertCircle :size="22" /></span>
        <p>{{ t('您没有访问此页面的权限') }}</p>
        <span>{{ t('仅管理员可进行技能审核操作') }}</span>
      </div>
    </div>

    <template v-else>
      <!-- Loading -->
      <div v-if="loading && pendingList.length === 0" class="adm-card">
        <div class="adm-empty" role="status">
          <RefreshCw :size="20" class="adm-spin" />
          <span>{{ t('加载待审核技能...') }}</span>
        </div>
      </div>

      <!-- Empty -->
      <div v-else-if="!loading && !error && pendingList.length === 0" class="adm-card">
        <div class="adm-empty">
          <span class="adm-empty-icon review-done-icon"><CheckCircle2 :size="22" /></span>
          <p>{{ t('暂无待审核技能') }}</p>
          <span>{{ t('所有技能都已审核完毕') }}</span>
        </div>
      </div>

      <!-- Skill Review Queue -->
      <div v-else class="adm-card">
        <div class="adm-card-head">
          <div>
            <h2 class="adm-card-title">{{ t('待审核队列') }}</h2>
          </div>
          <span class="adm-badge">{{ pendingList.length }}</span>
        </div>

        <transition-group name="skill-item" tag="div" class="review-list">
          <article
            v-for="item in pendingList"
            :key="item.skill._id"
            class="review-row"
            :class="{ 'is-processing': processingId === item.skill._id }"
          >
            <div class="review-info">
              <div class="review-meta-row">
                <span class="adm-badge adm-badge-warn">
                  <span class="adm-dot" aria-hidden="true" />
                  {{ t('待审核') }}
                </span>
                <span class="review-owner">
                  <User :size="13" />
                  {{ item.ownerHandle || t('未知用户') }}
                </span>
                <span class="review-sep" aria-hidden="true">·</span>
                <span>{{ timeAgo(item.skill.updatedAt) }}</span>
              </div>

              <div class="review-title-row">
                <h3 class="review-name">{{ item.skill.displayName || item.skill.slug }}</h3>
                <code class="review-slug">{{ item.ownerHandle }}/{{ item.skill.slug }}</code>
                <span v-if="item.skill.version" class="adm-badge">v{{ item.skill.version }}</span>
                <span v-if="item.latestVersion?.authManifest" class="adm-badge adm-badge-warn">
                  <KeyRound :size="12" />
                  {{ t('请求登录 Token') }}
                </span>
                <span
                  v-if="item.latestVersion?.authManifest && item.authManifestChanged && item.previousApprovedAuthManifest"
                  class="adm-badge adm-badge-danger"
                >
                  {{ t('权限范围已变更') }}
                </span>
                <router-link
                  :to="{ name: 'skill-detail', params: { owner: item.ownerHandle, slug: item.skill.slug } }"
                  target="_blank"
                  :class="['status-badge', safetyBadgeClass(item.skill.safetyLevel)]"
                  :title="t('查看安全扫描报告')"
                >{{ safetyLabel(item.skill.safetyLevel) }}<template v-if="item.skill.safetyScore != null"> · {{ item.skill.safetyScore }}</template></router-link>
              </div>

              <p class="review-summary">{{ cleanSummary(item.skill.summary) }}</p>

              <div v-if="item.latestVersion?.authManifest" class="review-auth-box">
                <div class="review-auth-head">
                  <span class="review-auth-title">
                    <KeyRound :size="13" />
                    {{ t('登录 Token 权限声明') }}
                  </span>
                  <code class="review-auth-mode">{{ item.latestVersion.authManifest.mode }}</code>
                  <span v-if="item.previousApprovedAuthManifest && !item.authManifestChanged" class="adm-badge">
                    {{ t('与上一已批准版本声明一致') }}
                  </span>
                </div>
                <div class="review-auth-row">
                  <span class="review-auth-label">{{ t('目标地址') }}</span>
                  <div class="review-auth-chips">
                    <code v-for="target in item.latestVersion.authManifest.targets" :key="target" class="review-auth-chip">
                      {{ target }}
                    </code>
                  </div>
                </div>
                <div class="review-auth-row">
                  <span class="review-auth-label">{{ t('注入方式') }}</span>
                  <div class="review-auth-chips">
                    <span v-for="mode in item.latestVersion.authManifest.inject" :key="mode" class="review-auth-chip accent">
                      {{ mode }}
                    </span>
                  </div>
                </div>
                <div v-if="item.latestVersion.authManifest.reason" class="review-auth-row">
                  <span class="review-auth-label">{{ t('用途说明') }}</span>
                  <span class="review-auth-reason">{{ item.latestVersion.authManifest.reason }}</span>
                </div>
                <div
                  v-if="item.previousApprovedAuthManifest && item.authManifestChanged"
                  class="review-auth-diff"
                >
                  <span>{{ t('上一已批准版本目标地址') }}</span>
                  <div class="review-auth-chips">
                    <code v-for="target in item.previousApprovedAuthManifest.targets" :key="target" class="review-auth-chip">
                      {{ target }}
                    </code>
                  </div>
                </div>
                <label v-if="requiresAuthGrantApproval(item)" class="review-auth-confirm">
                  <input v-model="authGrantConfirmed[item.skill._id]" type="checkbox" />
                  <span>{{ t('我已核对目标地址与注入方式，确认授予此版本登录 Token 访问权限') }}</span>
                </label>
              </div>

              <div v-if="skillTags(item.skill).length" class="review-tags">
                <span v-for="tag in skillTags(item.skill)" :key="tag" class="review-tag">{{ tag }}</span>
              </div>
            </div>

            <div class="review-actions">
              <router-link
                :to="{ name: 'skill-detail', params: { owner: item.ownerHandle, slug: item.skill.slug } }"
                target="_blank"
                class="adm-btn adm-btn-sm"
                :title="t('查看详情')"
              >
                <ExternalLink :size="13" />
                <span>{{ t('查看') }}</span>
              </router-link>
              <button
                type="button"
                class="adm-btn adm-btn-sm adm-btn-success"
                :title="requiresAuthGrantApproval(item) && !authGrantConfirmed[item.skill._id] ? t('请先勾选确认授予登录 Token 权限') : t('通过后将立即对外公开')"
                :disabled="loading || processingId !== null || (requiresAuthGrantApproval(item) && !authGrantConfirmed[item.skill._id])"
                @click="approve(item)"
              >
                <Check :size="14" />
                <span>{{ t('通过') }}</span>
              </button>
              <button
                type="button"
                class="adm-btn adm-btn-sm adm-btn-danger-soft"
                :disabled="loading || processingId !== null"
                @click="openRejectDialog(item)"
              >
                <X :size="14" />
                <span>{{ t('拒绝') }}</span>
              </button>
            </div>
          </article>
        </transition-group>
      </div>

      <!-- Approved & Revoked Token Auth Grants -->
      <div class="adm-card">
        <div class="adm-card-head">
          <div>
            <h2 class="adm-card-title">{{ t('版本登录 Token 授权记录') }}</h2>
            <p class="adm-card-subtitle">{{ t('已批准或已撤销的版本级 Token 访问授权；撤销后客户端将在下次同步时立即停止自动放行。') }}</p>
          </div>
          <span class="adm-badge">{{ authVersions.length }}</span>
        </div>

        <div v-if="authVersions.length === 0" class="adm-empty">
          <span class="adm-empty-icon"><KeyRound :size="20" /></span>
          <p>{{ t('暂无已授权的 Token 版本') }}</p>
        </div>

        <div v-else class="review-list">
          <article v-for="grant in authVersions" :key="grant.versionId" class="review-row">
            <div class="review-info">
              <div class="review-title-row">
                <h3 class="review-name">{{ grant.displayName || grant.slug }}</h3>
                <code class="review-slug">{{ grant.ownerHandle }}/{{ grant.slug }}</code>
                <span class="adm-badge">v{{ grant.version }}</span>
                <span
                  class="adm-badge"
                  :class="grant.authGrantStatus === 'approved' ? 'adm-badge-success' : 'adm-badge-danger'"
                >
                  {{ t(grant.authGrantStatus === 'approved' ? 'Token 已授权' : 'Token 已撤销') }}
                </span>
              </div>
              <div v-if="grant.authManifest" class="review-auth-chips">
                <code v-for="target in grant.authManifest.targets" :key="target" class="review-auth-chip">
                  {{ target }}
                </code>
                <span v-for="mode in grant.authManifest.inject" :key="mode" class="review-auth-chip accent">
                  {{ mode }}
                </span>
              </div>
              <div class="review-meta-row">
                <span v-if="grant.authApprovedAt">{{ t('授权时间') }} · {{ formatDate(grant.authApprovedAt) }}</span>
              </div>
            </div>
            <div class="review-actions">
              <router-link
                :to="{ name: 'skill-detail', params: { owner: grant.ownerHandle, slug: grant.slug } }"
                target="_blank"
                class="adm-btn adm-btn-sm"
              >
                <ExternalLink :size="13" />
                <span>{{ t('查看') }}</span>
              </router-link>
              <button
                v-if="grant.authGrantStatus === 'approved'"
                type="button"
                class="adm-btn adm-btn-sm adm-btn-danger-soft"
                :disabled="revokingVersionId !== null"
                @click="revokeAuthGrant(grant)"
              >
                <ShieldOff :size="13" />
                <span>{{ t(revokingVersionId === grant.versionId ? '撤销中…' : '撤销 Token 授权') }}</span>
              </button>
            </div>
          </article>
        </div>
      </div>
    </template>

    <!-- Reject Modal -->
    <div
      v-if="rejectDialog.visible"
      class="review-modal-mask"
      @click.self="closeRejectDialog"
      @keydown.esc="closeRejectDialog"
    >
      <div class="review-modal" role="dialog" aria-modal="true" aria-labelledby="reject-title">
        <div class="review-modal-head">
          <h3 id="reject-title">{{ t('拒绝技能') }}</h3>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeRejectDialog">
            <X :size="17" />
          </button>
        </div>
        <div class="review-modal-body">
          <p class="review-modal-skill">{{ rejectDialog.item?.skill.displayName }}</p>
          <div v-if="error" class="adm-alert error" role="alert">{{ t(error) }}</div>
          <label class="adm-field" for="reject-reason">
            <span>{{ t('拒绝理由') }}</span>
            <textarea
              id="reject-reason"
              ref="rejectReason"
              v-model="rejectDialog.reason"
              class="adm-textarea"
              :placeholder="t('请填写拒绝原因，帮助作者改进...')"
              rows="4"
              maxlength="512"
            />
          </label>
        </div>
        <div class="review-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" @click="closeRejectDialog">{{ t('取消') }}</button>
          <button
            type="button"
            class="adm-btn adm-btn-sm adm-btn-danger"
            :disabled="processingId !== null || !rejectDialog.reason.trim()"
            @click="confirmReject"
          >
            {{ t('确认拒绝') }}
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import {
  AlertCircle,
  Check,
  CheckCircle2,
  Clock,
  ExternalLink,
  KeyRound,
  RefreshCw,
  ShieldOff,
  User,
  X,
  XCircle,
} from 'lucide-vue-next'
import { formatRelativeTime, t } from '../lib/i18n'
import { ref, computed, nextTick, watch } from 'vue'
import { currentUser } from '../lib/auth'
import {
  api,
  cleanSummary,
  formatDate,
  safetyBadgeClass,
  safetyLabel,
  skillTags,
  type AuthGrantVersionSummary,
  type SafetyLevel,
  type SkillVersion,
} from '../lib/api'
import type { SkillAuthManifest } from '../lib/skill-auth'

interface SkillItem {
  skill: {
    _id: string
    slug: string
    displayName: string
    summary: string
    visibility: string
    approvalStatus?: string
    version?: string
    tags?: string[]
    updatedAt: number
    safetyLevel?: SafetyLevel | null
    safetyScore?: number | null
  }
  latestVersion?: SkillVersion
  previousApprovedAuthManifest?: SkillAuthManifest | null
  authManifestChanged?: boolean
  ownerHandle: string
  owner?: { _id: string; username: string }
}

const pendingList = ref<SkillItem[]>([])
const authVersions = ref<AuthGrantVersionSummary[]>([])
const authGrantConfirmed = ref<Record<string, boolean>>({})
const revokingVersionId = ref<string | null>(null)
const rejectReason = ref<HTMLTextAreaElement | null>(null)
const loading = ref(false)
const error = ref('')
let listRequest = 0
const processingId = ref<string | null>(null)
const approvedCount = ref(0)
const rejectedCount = ref(0)

const rejectDialog = ref<{
  visible: boolean
  item: SkillItem | null
  reason: string
}>({ visible: false, item: null, reason: '' })

const isAdmin = computed(() => currentUser.value?.role === 'admin')

const requiresAuthGrantApproval = (item: SkillItem) =>
  item.latestVersion?.authGrantStatus === 'pending' || !!item.latestVersion?.authManifest

const loadList = async () => {
  if (!isAdmin.value) return
  const request = ++listRequest
  loading.value = true
  error.value = ''
  try {
    const [items, grants] = await Promise.all([
      api<SkillItem[]>('query', 'skills:listPendingReview'),
      api<AuthGrantVersionSummary[]>('query', 'skills:listAuthVersions').catch(() => [] as AuthGrantVersionSummary[]),
    ])
    if (request === listRequest) {
      pendingList.value = items
      authVersions.value = grants
      authGrantConfirmed.value = {}
    }
  } catch (err) {
    if (request === listRequest) {
      error.value = err instanceof Error ? err.message : '加载审核列表失败，请重试。'
    }
  } finally {
    if (request === listRequest) loading.value = false
  }
}

const review = async (item: SkillItem, approved: boolean, reason = '') => {
  if (!isAdmin.value || processingId.value !== null) return
  const needsAuthGrant = approved && requiresAuthGrantApproval(item)
  if (needsAuthGrant && !authGrantConfirmed.value[item.skill._id]) {
    error.value = '该技能当前版本请求访问用户登录 Token，请核对目标地址并确认授予权限后再通过审核'
    return
  }
  // The server refuses to approve high-risk skills unless the reviewer explicitly accepts the risk.
  const acknowledgeRisk = approved && item.skill.safetyLevel === 'danger'
  if (acknowledgeRisk && !window.confirm(t('该技能当前版本的安全扫描结果为高风险。确认已查看扫描报告，仍要通过审核？'))) return
  const reviewer = currentUser.value?._id
  processingId.value = item.skill._id
  error.value = ''
  try {
    await api('mutation', approved ? 'skills:approve' : 'skills:reject', {
      skillId: item.skill._id,
      ...(approved ? { acknowledgeRisk, approveAuthGrant: needsAuthGrant } : { reason }),
    })
    if (!isAdmin.value || reviewer !== currentUser.value?._id) return
    pendingList.value = pendingList.value.filter(i => i.skill._id !== item.skill._id)
    delete authGrantConfirmed.value[item.skill._id]
    if (approved) {
      approvedCount.value++
      if (needsAuthGrant) {
        authVersions.value = await api<AuthGrantVersionSummary[]>('query', 'skills:listAuthVersions').catch(
          () => authVersions.value,
        )
      }
    } else {
      rejectedCount.value++
      closeRejectDialog()
    }
  } catch (err) {
    if (isAdmin.value && reviewer === currentUser.value?._id) {
      error.value = err instanceof Error ? err.message : '审核操作失败，请重试。'
    }
  } finally {
    if (reviewer === currentUser.value?._id) processingId.value = null
  }
}

const revokeAuthGrant = async (grant: AuthGrantVersionSummary) => {
  if (!isAdmin.value || revokingVersionId.value !== null) return
  if (!window.confirm(t('撤销后，该版本的 Token 自动放行背书将失效。确定撤销？'))) return
  revokingVersionId.value = grant.versionId
  error.value = ''
  try {
    await api('mutation', 'skills:revokeAuthGrant', { versionId: grant.versionId })
    grant.authGrantStatus = 'revoked'
  } catch (err) {
    error.value = err instanceof Error ? err.message : '撤销 Token 授权失败，请重试。'
  } finally {
    revokingVersionId.value = null
  }
}

const approve = (item: SkillItem) => review(item, true)

const openRejectDialog = (item: SkillItem) => {
  rejectDialog.value = { visible: true, item, reason: '' }
  void nextTick(() => rejectReason.value?.focus())
}

const closeRejectDialog = () => {
  rejectDialog.value = { visible: false, item: null, reason: '' }
}

const confirmReject = async () => {
  if (!rejectDialog.value.item) return
  await review(rejectDialog.value.item, false, rejectDialog.value.reason)
}

const timeAgo = formatRelativeTime

watch(() => `${currentUser.value?._id || ''}:${currentUser.value?.role || ''}`, () => {
  ++listRequest
  pendingList.value = []
  authVersions.value = []
  authGrantConfirmed.value = {}
  revokingVersionId.value = null
  loading.value = false
  processingId.value = null
  approvedCount.value = 0
  rejectedCount.value = 0
  error.value = ''
  closeRejectDialog()
  if (isAdmin.value) loadList()
}, { immediate: true })
</script>

<style scoped>
.review-done-icon {
  background: var(--adm-success-bg);
  color: var(--adm-success-fg);
}

.review-list {
  display: flex;
  flex-direction: column;
}

.review-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 20px;
  border-bottom: 1px solid var(--adm-border-subtle);
  transition: background 0.15s ease, opacity 0.2s ease;
}

.review-row:last-child {
  border-bottom: 0;
}

.review-row:hover {
  background: #fafcff;
}

.review-row.is-processing {
  opacity: 0.5;
  pointer-events: none;
}

.review-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.review-meta-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.review-owner {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--adm-ink-2);
  font-weight: 520;
}

.review-sep {
  color: #cbd5e1;
}

.review-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.review-name {
  margin: 0;
  font-size: 15.5px;
  font-weight: 680;
  color: var(--adm-ink);
}

.review-slug {
  font-family: var(--font-mono);
  font-size: 12px;
  color: var(--adm-ink-3);
  background: var(--adm-surface-subtle);
  padding: 2px 7px;
  border-radius: 6px;
}

.review-summary {
  margin: 0;
  font-size: 13.5px;
  color: var(--adm-ink-2);
  line-height: 1.55;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.review-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.review-tag {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
  font-weight: 540;
}

.review-auth-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--adm-warn-border);
  background: var(--adm-warn-bg);
}

.review-auth-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.review-auth-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  font-weight: 660;
  color: var(--adm-warn-fg);
}

.review-auth-mode {
  font-family: var(--font-mono);
  font-size: 11.5px;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.72);
  color: var(--adm-ink);
}

.review-auth-row {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 6px 10px;
  font-size: 12.5px;
}

.review-auth-label {
  color: var(--adm-ink-3);
  min-width: 56px;
}

.review-auth-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.review-auth-chip {
  font-family: var(--font-mono);
  font-size: 11.5px;
  padding: 2px 7px;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.85);
  border: 1px solid var(--adm-border);
  color: var(--adm-ink);
}

.review-auth-chip.accent {
  background: var(--adm-primary-soft);
  border-color: var(--adm-primary-border);
  color: var(--adm-primary-hover);
}

.review-auth-reason {
  color: var(--adm-ink);
  line-height: 1.45;
}

.review-auth-diff {
  padding-top: 6px;
  border-top: 1px dashed var(--adm-warn-border);
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: var(--adm-ink-2);
}

.review-auth-confirm {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding-top: 6px;
  border-top: 1px solid var(--adm-warn-border);
  font-size: 12.5px;
  font-weight: 600;
  color: var(--adm-ink);
  cursor: pointer;
}

.review-actions {
  display: flex;
  flex-direction: column;
  gap: 7px;
  min-width: 92px;
  flex-shrink: 0;
}

/* Modal */
.review-modal-mask {
  position: fixed;
  inset: 0;
  z-index: 1000;
  background: rgba(15, 23, 42, 0.42);
  backdrop-filter: blur(2px);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
}

.review-modal {
  width: 100%;
  max-width: 480px;
  background: var(--adm-surface);
  border: 1px solid var(--adm-border);
  border-radius: 14px;
  box-shadow: 0 20px 50px rgba(15, 23, 42, 0.22);
  overflow: hidden;
}

.review-modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 20px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.review-modal-head h3 {
  margin: 0;
  font-size: 15.5px;
  font-weight: 680;
}

.review-modal-body {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.review-modal-skill {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
  font-size: 13.5px;
  font-weight: 620;
}

.review-modal-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 14px 20px;
  border-top: 1px solid var(--adm-border-subtle);
  background: #fcfdff;
}

.skill-item-enter-active,
.skill-item-leave-active {
  transition: all 0.22s ease;
}

.skill-item-enter-from {
  opacity: 0;
  transform: translateY(-6px);
}

.skill-item-leave-to {
  opacity: 0;
  transform: translateX(16px);
}

@media (max-width: 720px) {
  .review-row {
    flex-direction: column;
  }
  .review-actions {
    flex-direction: row;
    width: 100%;
  }
}
</style>
