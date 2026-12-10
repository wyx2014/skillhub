<template>
  <section class="adm-page">
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('Skill 内网白名单') }}</h1>
        </div>
        <p class="adm-page-desc">
          {{ t('配置允许 Skill 自动携带员工登录 Token 访问的内网地址。') }}
        </p>
      </div>
      <div class="adm-page-actions">
        <button type="button" class="adm-btn adm-btn-primary" :disabled="loading || saving" @click="openCreateDialog">
          <Plus :size="14" />
          <span>{{ t('新增白名单') }}</span>
        </button>
      </div>
    </header>

    <div v-if="error" class="adm-alert error" role="alert">
      <span>{{ t(error) }}</span>
    </div>
    <div v-else-if="notice" class="adm-alert success" role="status">
      <span>{{ t(notice) }}</span>
    </div>

    <div v-if="loading && !loaded" class="adm-card">
      <div class="adm-empty" role="status">
        <RefreshCw :size="20" class="adm-spin" />
        <span>{{ t('正在读取白名单配置…') }}</span>
      </div>
    </div>

    <div v-else-if="targets.length === 0" class="adm-card">
      <div class="adm-empty">
        <span class="adm-empty-icon"><ShieldCheck :size="22" /></span>
        <p>{{ t('暂未配置内网白名单') }}</p>
        <span>{{ t('添加允许访问的企业内网地址后，客户端会自动生效。') }}</span>
        <button type="button" class="adm-btn adm-btn-primary policy-empty-btn" @click="openCreateDialog">
          <Plus :size="14" />
          <span>{{ t('新增白名单') }}</span>
        </button>
      </div>
    </div>

    <div v-else class="adm-card">
      <div class="adm-table-wrap">
        <table class="adm-table">
          <thead>
            <tr>
              <th>{{ t('服务名称') }}</th>
              <th>{{ t('允许的地址') }}</th>
              <th>{{ t('状态') }}</th>
              <th>{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(rule, index) in targets" :key="rule.id" :class="{ 'policy-row-disabled': !rule.enabled }">
              <td class="policy-name-cell">
                <strong>{{ rule.label }}</strong>
              </td>
              <td>
                <div class="policy-addr-list">
                  <code v-for="addr in formatSkillAuthRuleAddresses(rule)" :key="addr" class="policy-addr">
                    {{ addr }}
                  </code>
                </div>
              </td>
              <td>
                <label class="policy-inline-switch">
                  <input
                    type="checkbox"
                    role="switch"
                    :checked="rule.enabled"
                    :disabled="saving"
                    @change="toggleRuleEnabled(index, ($event.target as HTMLInputElement).checked)"
                  />
                  <span>{{ t(rule.enabled ? '已启用' : '已停用') }}</span>
                </label>
              </td>
              <td>
                <div class="policy-row-actions">
                  <button type="button" class="adm-btn adm-btn-sm" :disabled="saving" @click="openEditDialog(index)">
                    <Pencil :size="13" />
                    <span>{{ t('编辑') }}</span>
                  </button>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm adm-btn-danger-soft"
                    :disabled="saving"
                    @click="removeRule(index)"
                  >
                    <Trash2 :size="13" />
                    <span>{{ t('删除') }}</span>
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Create / Edit Modal -->
    <div
      v-if="editor.visible"
      class="policy-modal-mask"
      @click.self="closeEditor"
      @keydown.esc="closeEditor"
    >
      <form class="policy-modal" role="dialog" aria-modal="true" aria-labelledby="policy-modal-title" @submit.prevent="submitEditor">
        <div class="policy-modal-head">
          <h3 id="policy-modal-title">{{ t(editor.editIndex >= 0 ? '编辑白名单' : '新增白名单') }}</h3>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeEditor">
            <X :size="17" />
          </button>
        </div>

        <div class="policy-modal-body">
          <div v-if="editor.error" class="adm-alert error" role="alert">{{ t(editor.error) }}</div>

          <label class="adm-field">
            <span>{{ t('服务名称') }}</span>
            <input
              v-model.trim="editor.label"
              class="adm-input"
              maxlength="80"
              :placeholder="t('例如：企业数据服务')"
              required
            />
          </label>

          <label class="adm-field">
            <span>{{ t('允许的内网地址') }}</span>
            <textarea
              v-if="editor.multiLine"
              v-model="editor.address"
              class="adm-textarea adm-mono"
              rows="3"
              placeholder="https://isp.tpasset.com/"
              required
            />
            <input
              v-else
              v-model.trim="editor.address"
              class="adm-input adm-mono"
              maxlength="512"
              :placeholder="t('例如：https://isp.tpasset.com/')"
              required
            />
            <small class="policy-hint">
              {{ t('支持完整地址前缀、域名或子域通配（如 https://*.example.com）；公网地址不支持 http，不能填 *。') }}
            </small>
          </label>

          <div v-if="showHttpHostNotice" class="adm-alert warn">
            <span>{{ t('该 http 地址不是内网私网 IP，仅当服务端已放行该主机时才可保存。') }}</span>
          </div>

          <label class="policy-check">
            <input v-model="editor.enabled" type="checkbox" />
            <span>{{ t('启用该规则') }}</span>
          </label>
        </div>

        <div class="policy-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" :disabled="saving" @click="closeEditor">{{ t('取消') }}</button>
          <button type="submit" class="adm-btn adm-btn-sm adm-btn-primary" :disabled="saving">
            <span>{{ t(saving ? '正在保存…' : '保存') }}</span>
          </button>
        </div>
      </form>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Pencil, Plus, RefreshCw, ShieldCheck, Trash2, X } from 'lucide-vue-next'
import { apiUrl } from '../lib/api-url'
import { t } from '../lib/i18n'
import {
  formatSkillAuthRuleAddresses,
  isAllowedInsecureHttpHost,
  parseAllowedAddressToRule,
  type SkillAuthAdminPolicy,
  type SkillAuthTargetRule,
} from '../lib/skill-auth'

interface ApiEnvelope<T> {
  code?: number
  message?: string
  data?: T
}

const targets = ref<SkillAuthTargetRule[]>([])
const loaded = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')

const editor = ref({
  visible: false,
  editIndex: -1,
  id: '',
  label: '',
  address: '',
  multiLine: false,
  enabled: true,
  error: '',
})

const showHttpHostNotice = computed(() => {
  const first = editor.value.address.split(/[\r\n,，]+/).map((s) => s.trim()).find(Boolean) ?? ''
  if (!/^http:\/\//i.test(first)) return false
  const host = first.replace(/^http:\/\//i, '').split(/[/:?#]/)[0]?.toLowerCase() ?? ''
  return host.length > 0 && !host.startsWith('*.') && !isAllowedInsecureHttpHost(host)
})

function authHeaders(): Record<string, string> {
  const token = localStorage.getItem('tpcoworkhub.token')
  return token ? { Authorization: `Bearer ${token}` } : {}
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/skill-auth/policy'), {
      headers: authHeaders(),
    })
    const body = (await response.json().catch(() => null)) as ApiEnvelope<SkillAuthAdminPolicy> | null
    if (!response.ok || !body?.data) {
      throw new Error(body?.message || '读取白名单配置失败，请重试。')
    }
    targets.value = body.data.targets || []
    loaded.value = true
  } catch (err) {
    error.value = err instanceof Error ? err.message : '读取白名单配置失败，请重试。'
  } finally {
    loading.value = false
  }
}

async function persistTargets(nextTargets: SkillAuthTargetRule[], successMessage: string): Promise<boolean> {
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/skill-auth/policy'), {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', ...authHeaders() },
      body: JSON.stringify({ targets: nextTargets }),
    })
    const body = (await response.json().catch(() => null)) as ApiEnvelope<SkillAuthAdminPolicy> | null
    if (!response.ok || !body?.data) {
      throw new Error(body?.message || '保存白名单失败，请检查地址后重试。')
    }
    targets.value = body.data.targets || []
    loaded.value = true
    notice.value = successMessage
    return true
  } catch (err) {
    const msg = err instanceof Error ? err.message : '保存白名单失败，请检查地址后重试。'
    if (editor.value.visible) editor.value.error = msg
    else error.value = msg
    return false
  } finally {
    saving.value = false
  }
}

function openCreateDialog() {
  editor.value = {
    visible: true,
    editIndex: -1,
    id: '',
    label: '',
    address: '',
    multiLine: false,
    enabled: true,
    error: '',
  }
}

function openEditDialog(index: number) {
  const rule = targets.value[index]
  if (!rule) return
  const addresses = formatSkillAuthRuleAddresses(rule)
  editor.value = {
    visible: true,
    editIndex: index,
    id: rule.id,
    label: rule.label,
    address: addresses.join('\n'),
    multiLine: addresses.length > 1,
    enabled: rule.enabled !== false,
    error: '',
  }
}

function closeEditor() {
  if (saving.value) return
  editor.value.visible = false
  editor.value.error = ''
}

async function submitEditor() {
  editor.value.error = ''
  const otherIds = targets.value.filter((_, idx) => idx !== editor.value.editIndex).map((item) => item.id)
  const parsed = parseAllowedAddressToRule(
    {
      id: editor.value.id,
      label: editor.value.label,
      address: editor.value.address,
      enabled: editor.value.enabled,
    },
    otherIds,
    { strictHttpHost: false },
  )
  if (!parsed.ok) {
    editor.value.error = parsed.error
    return
  }
  const nextTargets = targets.value.slice()
  if (editor.value.editIndex >= 0) {
    nextTargets.splice(editor.value.editIndex, 1, parsed.rule)
  } else {
    nextTargets.push(parsed.rule)
  }
  const ok = await persistTargets(nextTargets, editor.value.editIndex >= 0 ? '白名单规则已更新。' : '白名单规则已新增。')
  if (ok) {
    editor.value.visible = false
  }
}

async function toggleRuleEnabled(index: number, enabled: boolean) {
  const current = targets.value[index]
  if (!current || saving.value) return
  const nextTargets = targets.value.map((item, idx) => (idx === index ? { ...item, enabled } : item))
  await persistTargets(nextTargets, enabled ? '已启用该白名单规则。' : '已停用该白名单规则。')
}

async function removeRule(index: number) {
  const target = targets.value[index]
  if (!target || saving.value) return
  if (!window.confirm(t('确定删除白名单「{name}」？', { name: target.label }))) return
  const nextTargets = targets.value.filter((_, idx) => idx !== index)
  await persistTargets(nextTargets, '已删除白名单规则。')
}

onMounted(() => {
  void load()
})
</script>

<style scoped>
.policy-empty-btn {
  margin-top: 8px;
}

.policy-row-disabled td {
  opacity: 0.6;
}

.policy-name-cell {
  min-width: 140px;
  font-weight: 620;
  color: var(--adm-ink);
}

.policy-addr-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.policy-addr {
  display: inline-block;
  width: fit-content;
  font-family: var(--font-mono);
  font-size: 12.5px;
  color: var(--adm-ink-2);
  background: var(--adm-surface-subtle);
  padding: 2px 8px;
  border-radius: 6px;
  word-break: break-all;
}

.policy-inline-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--adm-ink-2);
  white-space: nowrap;
  cursor: pointer;
}

.policy-row-actions {
  display: flex;
  flex-wrap: nowrap;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.policy-modal-mask {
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

.policy-modal {
  width: 100%;
  max-width: 500px;
  max-height: 90vh;
  overflow-y: auto;
  background: var(--adm-surface);
  border: 1px solid var(--adm-border);
  border-radius: 14px;
  box-shadow: 0 20px 50px rgba(15, 23, 42, 0.22);
}

.policy-modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 20px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.policy-modal-head h3 {
  margin: 0;
  font-size: 15.5px;
  font-weight: 680;
}

.policy-modal-body {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.policy-hint {
  font-size: 12px;
  line-height: 1.5;
  color: var(--adm-ink-3);
}

.policy-check {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--adm-ink);
  cursor: pointer;
}

.policy-modal-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 14px 20px;
  border-top: 1px solid var(--adm-border-subtle);
  background: #fcfdff;
}
</style>
