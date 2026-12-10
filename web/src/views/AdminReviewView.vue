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
                <router-link
                  :to="{ name: 'skill-detail', params: { owner: item.ownerHandle, slug: item.skill.slug } }"
                  target="_blank"
                  :class="['status-badge', safetyBadgeClass(item.skill.safetyLevel)]"
                  :title="t('查看安全扫描报告')"
                >{{ safetyLabel(item.skill.safetyLevel) }}<template v-if="item.skill.safetyScore != null"> · {{ item.skill.safetyScore }}</template></router-link>
              </div>

              <p class="review-summary">{{ cleanSummary(item.skill.summary) }}</p>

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
                :title="t('通过后将立即对外公开')"
                :disabled="loading || processingId !== null"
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
  RefreshCw,
  User,
  X,
  XCircle,
} from 'lucide-vue-next'
import { formatRelativeTime, t } from '../lib/i18n'
import { ref, computed, nextTick, watch } from 'vue'
import { currentUser } from '../lib/auth'
import { api, cleanSummary, safetyBadgeClass, safetyLabel, skillTags, type SafetyLevel } from '../lib/api'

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
  ownerHandle: string
  owner?: { _id: string; username: string }
}

const pendingList = ref<SkillItem[]>([])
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

const loadList = async () => {
  if (!isAdmin.value) return
  const request = ++listRequest
  loading.value = true
  error.value = ''
  try {
    const items = await api<SkillItem[]>('query', 'skills:listPendingReview')
    if (request === listRequest) pendingList.value = items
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
  // The server refuses to approve high-risk skills unless the reviewer explicitly accepts the risk.
  const acknowledgeRisk = approved && item.skill.safetyLevel === 'danger'
  if (acknowledgeRisk && !window.confirm(t('该技能当前版本的安全扫描结果为高风险。确认已查看扫描报告，仍要通过审核？'))) return
  const reviewer = currentUser.value?._id
  processingId.value = item.skill._id
  error.value = ''
  try {
    await api('mutation', approved ? 'skills:approve' : 'skills:reject', {
      skillId: item.skill._id,
      ...(approved ? { acknowledgeRisk } : { reason }),
    })
    if (!isAdmin.value || reviewer !== currentUser.value?._id) return
    pendingList.value = pendingList.value.filter(i => i.skill._id !== item.skill._id)
    if (approved) approvedCount.value++
    else {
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
