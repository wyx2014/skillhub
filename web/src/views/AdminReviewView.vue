<template>
  <div class="admin-review-page">
    <div class="admin-review-inner">

      <!-- 页头 -->
      <div class="admin-review-header">
        <div class="admin-review-header-left">

          <h1 class="admin-review-title">技能审核</h1>
          <p class="admin-review-subtitle">审核用户提交的技能，通过后将对外公开展示</p>
        </div>
        <button class="admin-refresh-btn" @click="loadList" :disabled="loading">
          <svg v-if="!loading" xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="23 4 23 10 17 10"/><path d="M20.49 15a9 9 0 1 1-2.12-9.36L23 10"/></svg>
          <svg v-else xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" class="spin"><line x1="12" y1="2" x2="12" y2="6"/><line x1="12" y1="18" x2="12" y2="22"/><line x1="4.93" y1="4.93" x2="7.76" y2="7.76"/><line x1="16.24" y1="16.24" x2="19.07" y2="19.07"/><line x1="2" y1="12" x2="6" y2="12"/><line x1="18" y1="12" x2="22" y2="12"/><line x1="4.93" y1="19.07" x2="7.76" y2="16.24"/><line x1="16.24" y1="7.76" x2="19.07" y2="4.93"/></svg>
          刷新
        </button>
      </div>

      <!-- 统计栏 -->
      <div class="admin-stats-row">
        <div class="admin-stat-card">
          <span class="admin-stat-num">{{ pendingList.length }}</span>
          <span class="admin-stat-label">待审核</span>
        </div>
        <div class="admin-stat-card approved">
          <span class="admin-stat-num">{{ approvedCount }}</span>
          <span class="admin-stat-label">本次已通过</span>
        </div>
        <div class="admin-stat-card rejected">
          <span class="admin-stat-num">{{ rejectedCount }}</span>
          <span class="admin-stat-label">本次已拒绝</span>
        </div>
      </div>

      <!-- 无权限提示 -->
      <div v-if="!isAdmin" class="admin-no-permission">
        <svg xmlns="http://www.w3.org/2000/svg" width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><line x1="12" y1="8" x2="12" y2="12"/><line x1="12" y1="16" x2="12.01" y2="16"/></svg>
        <p>您没有访问此页面的权限</p>
        <span>仅管理员可进行技能审核操作</span>
      </div>

      <template v-else>
        <!-- 加载中 -->
        <div v-if="loading && pendingList.length === 0" class="admin-loading">
          <div class="admin-loading-spinner"></div>
          <span>加载待审核技能...</span>
        </div>

        <!-- 空状态 -->
        <div v-else-if="!loading && pendingList.length === 0" class="admin-empty">
          <svg xmlns="http://www.w3.org/2000/svg" width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"><path d="M22 11.08V12a10 10 0 1 1-5.93-9.14"/><polyline points="22 4 12 14.01 9 11.01"/></svg>
          <p>暂无待审核技能</p>
          <span>所有技能都已审核完毕</span>
        </div>

        <!-- 技能列表 -->
        <div v-else class="admin-skill-list">
          <transition-group name="skill-item">
            <div
              v-for="item in pendingList"
              :key="item.skill._id"
              class="admin-skill-card"
              :class="{ 'is-processing': processingId === item.skill._id }"
            >
              <!-- 左侧信息 -->
              <div class="admin-skill-info">
                <div class="admin-skill-meta-row">
                  <span class="admin-skill-status-dot pending"></span>
                  <span class="admin-skill-status-text">待审核</span>
                  <span class="admin-skill-sep">·</span>
                  <span class="admin-skill-owner">
                    <svg xmlns="http://www.w3.org/2000/svg" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2"/><circle cx="12" cy="7" r="4"/></svg>
                    {{ item.ownerHandle || '未知用户' }}
                  </span>
                  <span class="admin-skill-sep">·</span>
                  <span class="admin-skill-time">{{ timeAgo(item.skill.updatedAt) }}</span>
                </div>

                <div class="admin-skill-title-row">
                  <h3 class="admin-skill-name">{{ item.skill.displayName || item.skill.slug }}</h3>
                  <code class="admin-skill-slug">{{ item.ownerHandle }}/{{ item.skill.slug }}</code>
                </div>

                <p class="admin-skill-summary">{{ item.skill.summary || '暂无描述' }}</p>

                <div class="admin-skill-tags" v-if="item.skill.tags && item.skill.tags.length">
                  <span v-for="tag in item.skill.tags" :key="tag" class="admin-skill-tag">{{ tag }}</span>
                </div>
              </div>

              <!-- 右侧操作 -->
              <div class="admin-skill-actions">
                <a
                  :href="`/${item.ownerHandle}/skills/${item.skill.slug}`"
                  target="_blank"
                  class="admin-action-btn view"
                  title="查看详情"
                >
                  <svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 0 1-2h6"/><polyline points="15 3 21 3 21 9"/><line x1="10" y1="14" x2="21" y2="3"/></svg>
                  查看
                </a>
                <button
                  class="admin-action-btn approve"
                  @click="approve(item)"
                  :disabled="processingId === item.skill._id"
                >
                  <svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>
                  通过
                </button>
                <button
                  class="admin-action-btn reject"
                  @click="openRejectDialog(item)"
                  :disabled="processingId === item.skill._id"
                >
                  <svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
                  拒绝
                </button>
              </div>
            </div>
          </transition-group>
        </div>
      </template>
    </div>

    <!-- 拒绝弹窗 -->
    <div v-if="rejectDialog.visible" class="admin-dialog-mask" @click.self="closeRejectDialog">
      <div class="admin-dialog">
        <div class="admin-dialog-header">
          <h3>拒绝技能</h3>
          <button class="admin-dialog-close" @click="closeRejectDialog">
            <svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
          </button>
        </div>
        <div class="admin-dialog-body">
          <p class="admin-dialog-skill-name">{{ rejectDialog.item?.skill.displayName }}</p>
          <label class="admin-dialog-label">拒绝理由（可选）</label>
          <textarea
            v-model="rejectDialog.reason"
            class="admin-dialog-textarea"
            placeholder="请填写拒绝原因，帮助作者改进..."
            rows="4"
          ></textarea>
        </div>
        <div class="admin-dialog-footer">
          <button class="admin-dialog-cancel" @click="closeRejectDialog">取消</button>
          <button class="admin-dialog-confirm" @click="confirmReject" :disabled="processingId !== null">
            确认拒绝
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { currentUser, token } from '../lib/auth'

interface SkillItem {
  skill: {
    _id: string
    slug: string
    displayName: string
    summary: string
    visibility: string
    approvalStatus?: string
    tags?: string[]
    updatedAt: number
  }
  ownerHandle: string
  owner?: { _id: string; username: string }
}

const pendingList = ref<SkillItem[]>([])
const loading = ref(false)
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
  loading.value = true
  try {
    const res = await fetch('/api/convex/query', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${token.value || ''}`
      },
      body: JSON.stringify({ path: 'skills:listPendingReview', args: {} })
    })
    if (res.ok) {
      pendingList.value = await res.json()
    }
  } catch (err) {
    console.error('Load review list error:', err)
  } finally {
    loading.value = false
  }
}

const approve = async (item: SkillItem) => {
  processingId.value = item.skill._id
  try {
    const res = await fetch('/api/convex/mutation', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${token.value || ''}`
      },
      body: JSON.stringify({ path: 'skills:approve', args: { skillId: item.skill._id } })
    })
    if (res.ok) {
      pendingList.value = pendingList.value.filter(i => i.skill._id !== item.skill._id)
      approvedCount.value++
    }
  } catch (err) {
    console.error('Approve error:', err)
  } finally {
    processingId.value = null
  }
}

const openRejectDialog = (item: SkillItem) => {
  rejectDialog.value = { visible: true, item, reason: '' }
}

const closeRejectDialog = () => {
  rejectDialog.value = { visible: false, item: null, reason: '' }
}

const confirmReject = async () => {
  if (!rejectDialog.value.item) return
  const item = rejectDialog.value.item
  processingId.value = item.skill._id
  try {
    const res = await fetch('/api/convex/mutation', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${token.value || ''}`
      },
      body: JSON.stringify({
        path: 'skills:reject',
        args: { skillId: item.skill._id, reason: rejectDialog.value.reason }
      })
    })
    if (res.ok) {
      pendingList.value = pendingList.value.filter(i => i.skill._id !== item.skill._id)
      rejectedCount.value++
      closeRejectDialog()
    }
  } catch (err) {
    console.error('Reject error:', err)
  } finally {
    processingId.value = null
  }
}

const timeAgo = (ts?: number) => {
  if (!ts) return ''
  const s = Math.floor((Date.now() - ts) / 1000)
  if (s < 60) return '刚刚'
  const m = Math.floor(s / 60)
  if (m < 60) return `${m} 分钟前`
  const h = Math.floor(m / 60)
  if (h < 24) return `${h} 小时前`
  const d = Math.floor(h / 24)
  return `${d} 天前`
}

onMounted(() => {
  loadList()
})
</script>

<style scoped>
.admin-review-page {
  min-height: calc(100vh - 56px);
  background: var(--surface-muted, #f7f7f7);
  padding: 32px 24px 64px;
}

.admin-review-inner {
  max-width: 900px;
  margin: 0 auto;
}

/* Header */
.admin-review-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.admin-review-header-left {
  display: flex;
  flex-direction: column;
  gap: 4px;
}



.admin-review-title {
  font-size: 24px;
  font-weight: 800;
  color: var(--ink, #111);
  letter-spacing: -0.02em;
  margin: 0;
}

.admin-review-subtitle {
  font-size: 14px;
  color: var(--ink-soft, #666);
  margin: 0;
}

.admin-refresh-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 14px;
  border: 1px solid var(--border-ui, rgba(0,0,0,0.1));
  border-radius: 8px;
  background: var(--surface, #fff);
  color: var(--ink-soft, #555);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
  flex-shrink: 0;
}

.admin-refresh-btn:hover:not(:disabled) {
  background: var(--surface-muted, #f3f3f3);
  border-color: var(--border-ui-hover, rgba(0,0,0,0.18));
  color: var(--ink, #111);
}

.admin-refresh-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

/* Stats */
.admin-stats-row {
  display: flex;
  gap: 12px;
  margin-bottom: 24px;
}

.admin-stat-card {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 16px;
  border-radius: 12px;
  background: var(--surface, #fff);
  border: 1px solid var(--border-ui, rgba(0,0,0,0.07));
  gap: 4px;
}

.admin-stat-card.approved .admin-stat-num { color: #16a34a; }
.admin-stat-card.rejected .admin-stat-num { color: #dc2626; }

.admin-stat-num {
  font-size: 28px;
  font-weight: 800;
  color: var(--ink, #111);
  line-height: 1;
}

.admin-stat-label {
  font-size: 12px;
  color: var(--ink-soft, #666);
}

/* No permission */
.admin-no-permission,
.admin-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 80px 24px;
  color: var(--ink-soft, #888);
  text-align: center;
}

.admin-no-permission svg,
.admin-empty svg {
  opacity: 0.3;
}

.admin-no-permission p,
.admin-empty p {
  font-size: 16px;
  font-weight: 600;
  color: var(--ink, #333);
  margin: 0;
}

.admin-no-permission span,
.admin-empty span {
  font-size: 13px;
}

/* Loading */
.admin-loading {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-content: center;
  padding: 60px;
  color: var(--ink-soft, #888);
  font-size: 14px;
}

.admin-loading-spinner {
  width: 20px;
  height: 20px;
  border: 2px solid var(--border-ui, rgba(0,0,0,0.1));
  border-top-color: var(--ink, #333);
  border-radius: 50%;
  animation: spin 0.7s linear infinite;
}

/* Skill list */
.admin-skill-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.admin-skill-card {
  display: flex;
  align-items: flex-start;
  gap: 20px;
  padding: 20px 24px;
  background: var(--surface, #fff);
  border: 1px solid var(--border-ui, rgba(0,0,0,0.07));
  border-radius: 14px;
  transition: border-color 0.15s, box-shadow 0.15s, opacity 0.2s;
}

.admin-skill-card:hover {
  border-color: rgba(0,0,0,0.13);
  box-shadow: 0 2px 8px rgba(0,0,0,0.05);
}

.admin-skill-card.is-processing {
  opacity: 0.5;
  pointer-events: none;
}

.admin-skill-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.admin-skill-meta-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--ink-soft, #888);
}

.admin-skill-status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.admin-skill-status-dot.pending {
  background: #f59e0b;
  box-shadow: 0 0 0 2px rgba(245,158,11,0.2);
}

.admin-skill-status-text {
  color: #b45309;
  font-weight: 600;
}

.admin-skill-sep {
  color: var(--border-ui, rgba(0,0,0,0.2));
}

.admin-skill-owner {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.admin-skill-title-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}

.admin-skill-name {
  font-size: 16px;
  font-weight: 700;
  color: var(--ink, #111);
  margin: 0;
}

.admin-skill-slug {
  font-size: 11px;
  font-family: var(--font-mono, monospace);
  color: var(--ink-soft, #888);
  background: var(--surface-muted, #f3f3f3);
  padding: 2px 7px;
  border-radius: 5px;
}

.admin-skill-summary {
  font-size: 13px;
  color: var(--ink-soft, #666);
  margin: 0;
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.admin-skill-tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.admin-skill-tag {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 99px;
  background: color-mix(in srgb, var(--accent, #6366f1) 10%, transparent);
  color: var(--accent, #6366f1);
  font-weight: 500;
}

/* Actions */
.admin-skill-actions {
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex-shrink: 0;
  align-items: stretch;
  min-width: 84px;
}

.admin-action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 32px;
  padding: 0 14px;
  border-radius: 8px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  text-decoration: none;
  border: 1px solid transparent;
  transition: background 0.15s, border-color 0.15s, transform 0.1s;
  white-space: nowrap;
}

.admin-action-btn:active { transform: scale(0.97); }

.admin-action-btn.view {
  background: var(--surface-muted, #f3f3f3);
  border-color: var(--border-ui, rgba(0,0,0,0.1));
  color: var(--ink-soft, #555);
}
.admin-action-btn.view:hover {
  background: #e8e8e8;
  color: var(--ink, #111);
}

.admin-action-btn.approve {
  background: #dcfce7;
  border-color: #bbf7d0;
  color: #15803d;
}
.admin-action-btn.approve:hover:not(:disabled) {
  background: #bbf7d0;
  border-color: #86efac;
}

.admin-action-btn.reject {
  background: #fee2e2;
  border-color: #fecaca;
  color: #b91c1c;
}
.admin-action-btn.reject:hover:not(:disabled) {
  background: #fecaca;
  border-color: #fca5a5;
}

.admin-action-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

/* Reject dialog */
.admin-dialog-mask {
  position: fixed;
  inset: 0;
  z-index: 1000;
  background: rgba(0,0,0,0.45);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  backdrop-filter: blur(4px);
}

.admin-dialog {
  width: 100%;
  max-width: 480px;
  background: var(--surface, #fff);
  border-radius: 16px;
  box-shadow: 0 20px 60px rgba(0,0,0,0.2);
  overflow: hidden;
  animation: dialog-in 0.18s ease;
}

.admin-dialog-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20px 24px 16px;
  border-bottom: 1px solid var(--border-ui, rgba(0,0,0,0.07));
}

.admin-dialog-header h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--ink, #111);
}

.admin-dialog-close {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: none;
  background: transparent;
  color: var(--ink-soft, #888);
  cursor: pointer;
  border-radius: 6px;
  transition: background 0.15s;
}

.admin-dialog-close:hover {
  background: var(--surface-muted, #f3f3f3);
  color: var(--ink, #111);
}

.admin-dialog-body {
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.admin-dialog-skill-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink, #111);
  margin: 0;
  padding: 10px 14px;
  background: var(--surface-muted, #f5f5f5);
  border-radius: 8px;
}

.admin-dialog-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-soft, #555);
}

.admin-dialog-textarea {
  width: 100%;
  padding: 10px 14px;
  border: 1px solid var(--border-ui, rgba(0,0,0,0.1));
  border-radius: 8px;
  font-size: 13px;
  color: var(--ink, #111);
  background: var(--surface, #fff);
  resize: vertical;
  font-family: inherit;
  line-height: 1.5;
  box-sizing: border-box;
  outline: none;
  transition: border-color 0.15s;
}

.admin-dialog-textarea:focus {
  border-color: var(--accent, #6366f1);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent, #6366f1) 12%, transparent);
}

.admin-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding: 16px 24px 20px;
  border-top: 1px solid var(--border-ui, rgba(0,0,0,0.07));
}

.admin-dialog-cancel {
  height: 34px;
  padding: 0 16px;
  border: 1px solid var(--border-ui, rgba(0,0,0,0.1));
  border-radius: 8px;
  background: transparent;
  color: var(--ink-soft, #555);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.15s;
}

.admin-dialog-cancel:hover {
  background: var(--surface-muted, #f3f3f3);
}

.admin-dialog-confirm {
  height: 34px;
  padding: 0 16px;
  border: 1px solid #fca5a5;
  border-radius: 8px;
  background: #dc2626;
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.15s;
}

.admin-dialog-confirm:hover:not(:disabled) {
  background: #b91c1c;
}

.admin-dialog-confirm:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

/* Transitions */
.skill-item-enter-active,
.skill-item-leave-active {
  transition: all 0.25s ease;
}

.skill-item-enter-from {
  opacity: 0;
  transform: translateY(-8px);
}

.skill-item-leave-to {
  opacity: 0;
  transform: translateX(20px);
  max-height: 0;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

@keyframes dialog-in {
  from { opacity: 0; transform: scale(0.95) translateY(8px); }
  to { opacity: 1; transform: scale(1) translateY(0); }
}

.spin {
  animation: spin 0.8s linear infinite;
}
</style>
