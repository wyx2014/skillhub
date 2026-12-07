<template>
  <section class="adm-page">
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('Skill 内网白名单') }}</h1>
          <span class="adm-badge" :class="enabledCount ? 'adm-badge-success' : ''">
            <span class="adm-dot" aria-hidden="true" />
            {{ t('已启用 {count} 条', { count: enabledCount }) }}
          </span>
          <span v-if="saved?.revision" class="adm-badge adm-mono">
            rev {{ saved.revision }}
          </span>
        </div>
        <p class="adm-page-desc">
          {{ t('配置允许携带用户登录 Token 的企业内网服务白名单；客户端每次同步配置时自动生效。') }}
        </p>
      </div>
      <div class="adm-page-actions">
        <button type="button" class="adm-btn" :disabled="loading || saving" @click="load">
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('重新读取') }}</span>
        </button>
        <button type="button" class="adm-btn adm-btn-primary" :disabled="loading || saving" @click="openCreateDialog">
          <Plus :size="14" />
          <span>{{ t('新增规则') }}</span>
        </button>
      </div>
    </header>

    <div class="adm-kpi-grid adm-kpi-grid-3">
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('白名单规则总数') }}</span>
          <span class="adm-kpi-icon primary"><ShieldCheck :size="15" /></span>
        </div>
        <div class="adm-kpi-value">{{ draftTargets.length }}</div>
      </article>
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('当前已启用') }}</span>
          <span class="adm-kpi-icon success"><CheckCircle2 :size="15" /></span>
        </div>
        <div class="adm-kpi-value success">{{ enabledCount }}</div>
      </article>
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('最近更新时间') }}</span>
          <span class="adm-kpi-icon"><Clock :size="15" /></span>
        </div>
        <div class="policy-kpi-time">{{ saved?.updatedAt ? formatDate(saved.updatedAt) : '—' }}</div>
      </article>
    </div>

    <div v-if="error" class="adm-alert error" role="alert">
      <span>{{ t(error) }}</span>
    </div>
    <div v-else-if="notice" class="adm-alert success" role="status">
      <span>{{ t(notice) }}</span>
    </div>

    <div v-if="dirty" class="policy-dirty-bar">
      <span>{{ t('您有未保存的白名单修改，保存后将更新修订号并同步到所有客户端。') }}</span>
      <div class="policy-dirty-actions">
        <button type="button" class="adm-btn adm-btn-sm" :disabled="saving" @click="discardChanges">
          {{ t('放弃修改') }}
        </button>
        <button type="button" class="adm-btn adm-btn-sm adm-btn-primary" :disabled="saving" @click="savePolicy">
          <Save :size="13" />
          <span>{{ t(saving ? '正在保存…' : '保存白名单') }}</span>
        </button>
      </div>
    </div>

    <div v-if="loading && !saved" class="adm-card">
      <div class="adm-empty" role="status">
        <RefreshCw :size="20" class="adm-spin" />
        <span>{{ t('正在读取白名单配置…') }}</span>
      </div>
    </div>

    <div v-else-if="draftTargets.length === 0" class="adm-card">
      <div class="adm-empty">
        <span class="adm-empty-icon"><ShieldCheck :size="22" /></span>
        <p>{{ t('暂未配置内网白名单规则') }}</p>
        <span>{{ t('未配置白名单时，仅保留 SkillHub 自身兼容访问，其他内网目标将被客户端拒绝。') }}</span>
        <button type="button" class="adm-btn adm-btn-primary policy-empty-btn" @click="openCreateDialog">
          <Plus :size="14" />
          <span>{{ t('新增第一条规则') }}</span>
        </button>
      </div>
    </div>

    <div v-else class="adm-card">
      <div class="adm-card-head">
        <div>
          <h2 class="adm-card-title">{{ t('目标服务规则列表') }}</h2>
          <p class="adm-card-subtitle">
            {{ t('HTTP 仅允许回环地址、RFC1918 私网 IP 或服务端已配置的内网测试主机，严禁通配符域名。') }}
          </p>
        </div>
        <button type="button" class="adm-btn adm-btn-sm adm-btn-primary" :disabled="saving || !dirty" @click="savePolicy">
          <Save :size="13" />
          <span>{{ t(saving ? '正在保存…' : '保存白名单') }}</span>
        </button>
      </div>

      <div class="policy-rule-list">
        <article
          v-for="(rule, index) in draftTargets"
          :key="rule.id"
          class="policy-rule-row"
          :class="{ disabled: !rule.enabled }"
        >
          <div class="policy-rule-main">
            <div class="policy-rule-head">
              <strong class="policy-rule-label">{{ rule.label }}</strong>
              <code class="policy-rule-id">{{ rule.id }}</code>
              <span class="adm-badge" :class="rule.enabled ? 'adm-badge-success' : ''">
                {{ t(rule.enabled ? '已启用' : '已停用') }}
              </span>
            </div>

            <div class="policy-rule-endpoint">
              <span v-for="scheme in rule.schemes" :key="scheme" class="policy-chip scheme">{{ scheme }}</span>
              <code class="policy-host">{{ rule.hostPattern }}</code>
              <span v-if="rule.ports.length" class="policy-ports">
                :{{ rule.ports.join(', ') }}
              </span>
              <span v-else class="policy-ports muted">{{ t('默认端口') }}</span>
            </div>

            <div class="policy-rule-meta">
              <div class="policy-meta-group">
                <span class="policy-meta-label">{{ t('路径前缀') }}</span>
                <code v-for="prefix in rule.pathPrefixes" :key="prefix" class="policy-chip">{{ prefix }}</code>
              </div>
              <div class="policy-meta-group">
                <span class="policy-meta-label">{{ t('注入方式') }}</span>
                <span v-for="mode in rule.inject" :key="mode" class="policy-chip accent">{{ mode }}</span>
              </div>
              <div class="policy-meta-group">
                <span class="policy-meta-label">{{ t('令牌形态') }}</span>
                <span v-for="form in rule.tokenForms" :key="form" class="policy-chip">{{ form }}</span>
              </div>
            </div>
          </div>

          <div class="policy-rule-actions">
            <label class="policy-switch" :title="t(rule.enabled ? '停用此规则' : '启用此规则')">
              <input v-model="rule.enabled" type="checkbox" role="switch" />
              <span>{{ t(rule.enabled ? '启用' : '停用') }}</span>
            </label>
            <button type="button" class="adm-btn adm-btn-sm" :disabled="saving" @click="openEditDialog(index)">
              <Pencil :size="13" />
              <span>{{ t('编辑') }}</span>
            </button>
            <button type="button" class="adm-btn adm-btn-sm adm-btn-danger-soft" :disabled="saving" @click="removeRule(index)">
              <Trash2 :size="13" />
              <span>{{ t('删除') }}</span>
            </button>
          </div>
        </article>
      </div>
    </div>

    <!-- Create / Edit Rule Modal -->
    <div
      v-if="editor.visible"
      class="policy-modal-mask"
      @click.self="closeEditor"
      @keydown.esc="closeEditor"
    >
      <form class="policy-modal" role="dialog" aria-modal="true" aria-labelledby="policy-modal-title" @submit.prevent="applyEditor">
        <div class="policy-modal-head">
          <h3 id="policy-modal-title">{{ t(editor.editIndex >= 0 ? '编辑白名单规则' : '新增白名单规则') }}</h3>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeEditor">
            <X :size="17" />
          </button>
        </div>

        <div class="policy-modal-body">
          <div v-if="editor.error" class="adm-alert error" role="alert">{{ t(editor.error) }}</div>

          <div class="adm-field-row">
            <label class="adm-field">
              <span>{{ t('规则 ID') }}</span>
              <input
                v-model.trim="editor.id"
                class="adm-input adm-mono"
                maxlength="64"
                placeholder="isp-main"
                required
              />
              <small class="policy-hint">{{ t('小写字母、数字、短横线或下划线，须唯一') }}</small>
            </label>
            <label class="adm-field">
              <span>{{ t('规则名称') }}</span>
              <input
                v-model.trim="editor.label"
                class="adm-input"
                maxlength="80"
                :placeholder="t('例如：企业 OA 网关')"
                required
              />
            </label>
          </div>

          <div class="adm-field-row">
            <label class="adm-field">
              <span>{{ t('主机匹配规则') }}</span>
              <input
                v-model.trim="editor.hostPattern"
                class="adm-input adm-mono"
                maxlength="253"
                placeholder="isp.tpasset.com"
                required
              />
              <small class="policy-hint">{{ t('支持精确主机/IP 或受限子域如 *.example.com（至少两级后缀）') }}</small>
            </label>
            <label class="adm-field">
              <span>{{ t('允许端口（选填）') }}</span>
              <input
                v-model.trim="editor.portsText"
                class="adm-input adm-mono"
                placeholder="443"
              />
              <small class="policy-hint">{{ t('逗号分隔 1-65535，留空使用协议默认端口') }}</small>
            </label>
          </div>

          <div class="policy-check-grid">
            <fieldset class="policy-fieldset">
              <legend>{{ t('允许协议') }}</legend>
              <label v-for="scheme in SKILL_AUTH_SCHEMES" :key="scheme" class="policy-check">
                <input v-model="editor.schemes" type="checkbox" :value="scheme" />
                <span>{{ scheme }}</span>
              </label>
            </fieldset>

            <fieldset class="policy-fieldset">
              <legend>{{ t('允许注入位置') }}</legend>
              <label v-for="mode in SKILL_AUTH_INJECT_MODES" :key="mode" class="policy-check">
                <input v-model="editor.inject" type="checkbox" :value="mode" />
                <span>{{ mode }}</span>
              </label>
            </fieldset>

            <fieldset class="policy-fieldset">
              <legend>{{ t('允许令牌形态') }}</legend>
              <label v-for="form in SKILL_AUTH_TOKEN_FORMS" :key="form" class="policy-check">
                <input v-model="editor.tokenForms" type="checkbox" :value="form" />
                <span>{{ form }}</span>
              </label>
            </fieldset>
          </div>

          <div v-if="showHttpHostNotice" class="adm-alert warn">
            <span>{{ t('当前选择了 http 协议且主机不是回环或私网 IP，仅当该主机已配置在服务端允许清单中时方可保存。') }}</span>
          </div>

          <label class="adm-field">
            <span>{{ t('允许路径前缀（每行一条，均以 / 开头）') }}</span>
            <textarea
              v-model="editor.pathPrefixesText"
              class="adm-textarea adm-mono"
              rows="3"
              placeholder="/api/"
              required
            />
          </label>

          <label class="policy-check">
            <input v-model="editor.enabled" type="checkbox" />
            <span>{{ t('启用该规则') }}</span>
          </label>
        </div>

        <div class="policy-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" @click="closeEditor">{{ t('取消') }}</button>
          <button type="submit" class="adm-btn adm-btn-sm adm-btn-primary">
            {{ t(editor.editIndex >= 0 ? '应用修改' : '添加到列表') }}
          </button>
        </div>
      </form>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { CheckCircle2, Clock, Pencil, Plus, RefreshCw, Save, ShieldCheck, Trash2, X } from 'lucide-vue-next'
import { apiUrl } from '../lib/api-url'
import { formatDate } from '../lib/api'
import { t } from '../lib/i18n'
import {
  SKILL_AUTH_INJECT_MODES,
  SKILL_AUTH_SCHEMES,
  SKILL_AUTH_TOKEN_FORMS,
  isAllowedInsecureHttpHost,
  parsePortsInput,
  validateSkillAuthPolicyTargets,
  validateSkillAuthTargetRule,
  type SkillAuthAdminPolicy,
  type SkillAuthInjectMode,
  type SkillAuthScheme,
  type SkillAuthTargetRule,
  type SkillAuthTokenForm,
} from '../lib/skill-auth'

interface ApiEnvelope<T> {
  code?: number
  message?: string
  data?: T
}

const saved = ref<SkillAuthAdminPolicy | null>(null)
const draftTargets = ref<SkillAuthTargetRule[]>([])
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')

const editor = ref<{
  visible: boolean
  editIndex: number
  id: string
  label: string
  schemes: SkillAuthScheme[]
  hostPattern: string
  portsText: string
  pathPrefixesText: string
  inject: SkillAuthInjectMode[]
  tokenForms: SkillAuthTokenForm[]
  enabled: boolean
  error: string
}>({
  visible: false,
  editIndex: -1,
  id: '',
  label: '',
  schemes: ['https'],
  hostPattern: '',
  portsText: '',
  pathPrefixesText: '/',
  inject: ['header'],
  tokenForms: ['bearer'],
  enabled: true,
  error: '',
})

const enabledCount = computed(() => draftTargets.value.filter((rule) => rule.enabled).length)
const dirty = computed(() => {
  if (!saved.value) return false
  return JSON.stringify(draftTargets.value) !== JSON.stringify(saved.value.targets)
})

const showHttpHostNotice = computed(() => {
  const host = editor.value.hostPattern.trim().toLowerCase()
  return editor.value.schemes.includes('http') && host.length > 0 && !host.startsWith('*.') && !isAllowedInsecureHttpHost(host)
})

function cloneTargets(list: readonly SkillAuthTargetRule[]): SkillAuthTargetRule[] {
  return list.map((item) => ({
    id: item.id,
    label: item.label,
    schemes: [...item.schemes],
    hostPattern: item.hostPattern,
    ports: [...(item.ports || [])],
    pathPrefixes: [...item.pathPrefixes],
    inject: [...item.inject],
    tokenForms: [...item.tokenForms],
    enabled: item.enabled !== false,
  }))
}

function authHeaders(): Record<string, string> {
  const token = localStorage.getItem('tpcoworkhub.token')
  return token ? { Authorization: `Bearer ${token}` } : {}
}

async function load() {
  loading.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/skill-auth/policy'), {
      headers: authHeaders(),
    })
    const body = (await response.json().catch(() => null)) as ApiEnvelope<SkillAuthAdminPolicy> | null
    if (!response.ok || !body?.data) {
      throw new Error(body?.message || '读取白名单配置失败，请重试。')
    }
    saved.value = body.data
    draftTargets.value = cloneTargets(body.data.targets || [])
  } catch (err) {
    error.value = err instanceof Error ? err.message : '读取白名单配置失败，请重试。'
  } finally {
    loading.value = false
  }
}

function openCreateDialog() {
  editor.value = {
    visible: true,
    editIndex: -1,
    id: '',
    label: '',
    schemes: ['https'],
    hostPattern: '',
    portsText: '',
    pathPrefixesText: '/',
    inject: ['header'],
    tokenForms: ['bearer'],
    enabled: true,
    error: '',
  }
}

function openEditDialog(index: number) {
  const target = draftTargets.value[index]
  if (!target) return
  editor.value = {
    visible: true,
    editIndex: index,
    id: target.id,
    label: target.label,
    schemes: [...target.schemes],
    hostPattern: target.hostPattern,
    portsText: (target.ports || []).join(', '),
    pathPrefixesText: target.pathPrefixes.join('\n'),
    inject: [...target.inject],
    tokenForms: [...target.tokenForms],
    enabled: target.enabled !== false,
    error: '',
  }
}

function closeEditor() {
  editor.value.visible = false
  editor.value.error = ''
}

function applyEditor() {
  editor.value.error = ''
  const portsParsed = parsePortsInput(editor.value.portsText)
  if (!portsParsed.ok) {
    editor.value.error = portsParsed.error
    return
  }
  const pathPrefixes = editor.value.pathPrefixesText
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean)

  const candidate: SkillAuthTargetRule = {
    id: editor.value.id,
    label: editor.value.label,
    schemes: [...editor.value.schemes],
    hostPattern: editor.value.hostPattern,
    ports: portsParsed.ports,
    pathPrefixes,
    inject: [...editor.value.inject],
    tokenForms: [...editor.value.tokenForms],
    enabled: editor.value.enabled,
  }
  const check = validateSkillAuthTargetRule(candidate, { strictHttpHost: false })
  if (!check.ok) {
    editor.value.error = check.error
    return
  }
  const duplicateIndex = draftTargets.value.findIndex(
    (item, idx) => item.id === check.rule.id && idx !== editor.value.editIndex,
  )
  if (duplicateIndex >= 0) {
    editor.value.error = `白名单规则 ID 重复：${check.rule.id}`
    return
  }
  if (editor.value.editIndex >= 0) {
    draftTargets.value.splice(editor.value.editIndex, 1, check.rule)
  } else {
    draftTargets.value.push(check.rule)
  }
  notice.value = ''
  closeEditor()
}

function removeRule(index: number) {
  draftTargets.value.splice(index, 1)
  notice.value = ''
}

function discardChanges() {
  if (!saved.value) return
  draftTargets.value = cloneTargets(saved.value.targets || [])
  error.value = ''
  notice.value = ''
}

async function savePolicy() {
  error.value = ''
  notice.value = ''
  const validated = validateSkillAuthPolicyTargets(draftTargets.value, { strictHttpHost: false })
  if (!validated.ok) {
    error.value = validated.error
    return
  }
  saving.value = true
  try {
    const response = await fetch(apiUrl('/tpcoworkapi/admin/skill-auth/policy'), {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', ...authHeaders() },
      body: JSON.stringify({ targets: validated.targets }),
    })
    const body = (await response.json().catch(() => null)) as ApiEnvelope<SkillAuthAdminPolicy> | null
    if (!response.ok || !body?.data) {
      throw new Error(body?.message || '保存白名单配置失败，请检查规则后重试。')
    }
    saved.value = body.data
    draftTargets.value = cloneTargets(body.data.targets || [])
    notice.value = '白名单配置已保存并更新修订号。'
  } catch (err) {
    error.value = err instanceof Error ? err.message : '保存白名单配置失败，请检查规则后重试。'
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  void load()
})
</script>

<style scoped>
.policy-kpi-time {
  font-size: 16px;
  font-weight: 650;
  color: var(--adm-ink);
  margin-top: 6px;
}

.policy-dirty-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-radius: var(--adm-radius);
  border: 1px solid var(--adm-warn-border);
  background: var(--adm-warn-bg);
  color: var(--adm-warn-fg);
  font-size: 13px;
  font-weight: 540;
}

.policy-dirty-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.policy-empty-btn {
  margin-top: 10px;
}

.policy-rule-list {
  display: flex;
  flex-direction: column;
}

.policy-rule-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.policy-rule-row:last-child {
  border-bottom: 0;
}

.policy-rule-row.disabled {
  opacity: 0.65;
  background: #fafafa;
}

.policy-rule-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.policy-rule-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.policy-rule-label {
  font-size: 15px;
  font-weight: 660;
  color: var(--adm-ink);
}

.policy-rule-id {
  font-family: var(--font-mono);
  font-size: 12px;
  color: var(--adm-ink-3);
  background: var(--adm-surface-subtle);
  padding: 2px 7px;
  border-radius: 6px;
}

.policy-rule-endpoint {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 13px;
}

.policy-host {
  font-family: var(--font-mono);
  font-weight: 600;
  color: var(--adm-ink);
}

.policy-ports {
  font-family: var(--font-mono);
  font-size: 12px;
  color: var(--adm-ink-2);
}

.policy-ports.muted {
  font-family: inherit;
  color: var(--adm-ink-3);
}

.policy-rule-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 18px;
}

.policy-meta-group {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.policy-meta-label {
  font-size: 12px;
  color: var(--adm-ink-3);
}

.policy-chip {
  font-family: var(--font-mono);
  font-size: 11.5px;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--adm-surface-subtle);
  color: var(--adm-ink-2);
}

.policy-chip.scheme {
  background: var(--adm-success-bg);
  color: var(--adm-success-fg);
}

.policy-chip.accent {
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
}

.policy-rule-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.policy-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--adm-ink-2);
  cursor: pointer;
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
  max-width: 640px;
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
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.policy-check-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.policy-fieldset {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--adm-border);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.policy-fieldset legend {
  font-size: 12px;
  font-weight: 600;
  color: var(--adm-ink-2);
  padding: 0 4px;
}

.policy-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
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

@media (max-width: 720px) {
  .policy-rule-row {
    flex-direction: column;
  }
  .policy-check-grid {
    grid-template-columns: 1fr;
  }
}
</style>
