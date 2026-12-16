<template>
  <section class="adm-page">
    <!-- Unified Page Header -->
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('技能审核') }}</h1>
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

    <div v-if="isAdmin && error && !rejectDialog.visible" class="adm-alert error" role="alert">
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

      <div v-else-if="pendingList.length || !error" class="adm-card">
        <div class="adm-table-wrap">
          <table class="adm-table review-table" :aria-label="t('待审核队列')">
            <thead>
              <tr>
                <th scope="col">{{ t('技能名称与简介') }}</th>
                <th scope="col">{{ t('提交人') }}</th>
                <th scope="col">{{ t('版本') }}</th>
                <th scope="col">{{ t('安全扫描') }}</th>
                <th scope="col">{{ t('更新时间') }}</th>
                <th scope="col" class="adm-action-cell">{{ t('操作') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="!pendingList.length">
                <td colspan="6">
                  <div class="adm-empty">
                    <span class="adm-empty-icon review-done-icon"><CheckCircle2 :size="22" /></span>
                    <p>{{ t('暂无待审核技能') }}</p>
                    <span>{{ t('所有技能都已审核完毕') }}</span>
                  </div>
                </td>
              </tr>
              <tr v-for="item in visibleItems" :key="item.skill._id" :aria-busy="processingId === item.skill._id">
                <td class="review-main">
                  <strong class="adm-cell-title" :title="item.skill.displayName + ' · ' + item.skill.slug">
                    {{ item.skill.displayName || item.skill.slug }}
                  </strong>
                  <span class="adm-cell-sub" :title="cleanSummary(item.skill.summary)">{{ cleanSummary(item.skill.summary) }}</span>
                </td>
                <td><span class="review-owner" :title="item.ownerHandle">{{ item.ownerHandle || t('未知用户') }}</span></td>
                <td class="adm-mono adm-nowrap">{{ item.skill.version ? 'v' + item.skill.version : '—' }}</td>
                <td>
                  <component
                    :is="item.ownerHandle ? RouterLink : 'span'"
                    :to="item.ownerHandle ? detailLink(item, true) : undefined"
                    target="_blank" rel="noopener"
                    class="adm-badge"
                    :class="item.skill.safetyLevel && scanClass[item.skill.safetyLevel]"
                    :title="item.ownerHandle ? t('查看安全扫描报告') : undefined"
                  >
                    <span class="adm-dot" aria-hidden="true" />
                    {{ safetyLabel(item.skill.safetyLevel) }}<template v-if="item.skill.safetyScore != null"> · {{ item.skill.safetyScore }}</template>
                  </component>
                </td>
                <td class="adm-nowrap review-date" :title="item.skill.updatedAt ? new Date(item.skill.updatedAt).toLocaleString(locale) : ''">
                  {{ formatDate(item.skill.updatedAt) }}
                </td>
                <td class="adm-action-cell">
                  <div class="adm-row-actions">
                    <RouterLink v-if="item.ownerHandle" :to="detailLink(item)" target="_blank" rel="noopener" class="adm-link-btn">
                      {{ t('查看') }}
                    </RouterLink>
                    <button
                      type="button" class="adm-btn adm-btn-sm adm-btn-success"
                      :title="t('通过后将立即对外公开')" :disabled="loading || processingId !== null"
                      @click="approve(item)"
                    >
                      <Check :size="14" />{{ t('通过') }}
                    </button>
                    <button
                      type="button" class="adm-btn adm-btn-sm adm-btn-danger-soft"
                      :disabled="loading || processingId !== null" @click="openRejectDialog(item)"
                    >
                      <X :size="14" />{{ t('拒绝') }}
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <AdminPager v-if="totalPages > 1" :page="page" :total="pendingList.length" :total-pages="totalPages"
          :busy="loading || processingId !== null" @page="page = $event" />
      </div>
    </template>

    <!-- Reject Modal -->
    <div
      v-if="rejectDialog.visible"
      class="adm-modal-mask"
      @click.self="!processingId && closeRejectDialog()"
      @keydown.esc="!processingId && closeRejectDialog()"
    >
      <div class="adm-modal adm-modal-sm" role="dialog" aria-modal="true" aria-labelledby="reject-title">
        <div class="adm-modal-head">
          <h3 id="reject-title">{{ t('拒绝技能') }}</h3>
          <button type="button" class="adm-drawer-close" :disabled="processingId !== null" :aria-label="t('关闭')" @click="closeRejectDialog">
            <X :size="17" />
          </button>
        </div>
        <div class="adm-modal-body">
          <p class="review-skill">{{ rejectDialog.item?.skill.displayName }}</p>
          <div v-if="error" class="adm-alert error" role="alert">{{ t(error) }}</div>
          <label class="adm-field" for="reject-reason">
            <span>{{ t('拒绝理由') }}</span>
            <textarea
              id="reject-reason"
              ref="rejectReason"
              :disabled="processingId !== null"
              v-model="rejectDialog.reason"
              class="adm-textarea"
              :placeholder="t('请填写拒绝原因，帮助作者改进...')"
              rows="4"
              maxlength="512"
            />
          </label>
        </div>
        <div class="adm-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" :disabled="processingId !== null" @click="closeRejectDialog">{{ t('取消') }}</button>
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
  RefreshCw,
  X,
  XCircle,
} from 'lucide-vue-next'
import { RouterLink } from 'vue-router'
import AdminPager from '../components/AdminPager.vue'
import { locale, t } from '../lib/i18n'
import { ref, computed, nextTick, watch } from 'vue'
import { currentUser } from '../lib/auth'
import { api, cleanSummary, formatDate, safetyLabel, type SafetyLevel, type SkillItem } from '../lib/api'

const scanClass: Record<SafetyLevel, string> = {
  safe: 'adm-badge-success', warning: 'adm-badge-warn', danger: 'adm-badge-danger',
}

function detailLink(item: SkillItem, security = false) {
  return {
    name: 'skill-detail',
    params: { owner: item.ownerHandle, slug: item.skill.slug },
    query: { version: item.skill.version || undefined, tab: security ? 'security' : undefined },
  }
}

const pendingList = ref<SkillItem[]>([])
const pageSize = 20
const page = ref(1)
const totalPages = computed(() => Math.max(1, Math.ceil(pendingList.value.length / pageSize)))
const visibleItems = computed(() => pendingList.value.slice((page.value - 1) * pageSize, page.value * pageSize))
watch(totalPages, (last) => { page.value = Math.min(page.value, last) })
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
  error.value = ''
  rejectDialog.value = { visible: true, item, reason: '' }
  void nextTick(() => rejectReason.value?.focus())
}

const closeRejectDialog = () => {
  if (rejectDialog.value.visible) error.value = ''
  rejectDialog.value = { visible: false, item: null, reason: '' }
}

const confirmReject = async () => {
  if (!rejectDialog.value.item) return
  await review(rejectDialog.value.item, false, rejectDialog.value.reason)
}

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

.review-main {
  min-width: 210px;
  max-width: 0;
  width: 100%;
}

.review-owner {
  display: block;
  max-width: 130px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.review-table .review-date {
  color: var(--adm-ink-2);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.review-table a.adm-badge:hover { text-decoration: underline; }

.review-skill {
  margin: 0;
  padding: 10px 12px;
  overflow-wrap: anywhere;
  border-radius: 8px;
  background: var(--adm-canvas);
  border: 1px solid var(--adm-border-subtle);
  font-size: 13.5px;
  font-weight: 620;
}

</style>
