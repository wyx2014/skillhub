<template>
  <section class="adm-page">
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('MCP 管理') }}</h1>
          <span
            v-if="settings"
            class="adm-badge"
            :class="settings.managedEnabled ? 'adm-badge-success' : ''"
          >
            <span class="adm-dot" aria-hidden="true" />
            {{ t(settings.managedEnabled ? 'SkillHub 托管中' : '未接管（回退 New API）') }}
          </span>
          <span v-if="settings?.revision" class="adm-badge adm-mono">
            rev {{ settings.revision }}
          </span>
        </div>
        <p class="adm-page-desc">
          {{ t('集中管理企业 MCP 服务、加密凭据与角色访问权限，并控制新版 TP Cowork 客户端的 MCP 统一下发开关。') }}
        </p>
      </div>
      <div class="adm-page-actions">
        <button type="button" class="adm-btn" :disabled="loading || busy" @click="loadAll">
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('重新读取') }}</span>
        </button>
        <button
          v-if="activeTab === 'servers'"
          type="button"
          class="adm-btn adm-btn-primary"
          :disabled="loading || busy"
          @click="openCreateServer"
        >
          <Plus :size="14" />
          <span>{{ t('新增 MCP 服务') }}</span>
        </button>
        <button
          v-else
          type="button"
          class="adm-btn adm-btn-primary"
          :disabled="loading || busy"
          @click="openCreateRole"
        >
          <Plus :size="14" />
          <span>{{ t('新增 MCP 角色') }}</span>
        </button>
      </div>
    </header>

    <!-- Cutover Switch Card + KPIs -->
    <div class="adm-card mcp-cutover-card" :class="{ active: settings?.managedEnabled }">
      <div class="mcp-cutover-row">
        <div class="mcp-cutover-copy">
          <div class="mcp-cutover-title-row">
            <strong>{{ t('由 SkillHub 接管新版客户端 MCP 下发') }}</strong>
            <span class="adm-badge" :class="settings?.managedEnabled ? 'adm-badge-success' : 'adm-badge-warn'">
              {{ t(settings?.managedEnabled ? '已开启' : '已关闭') }}
            </span>
          </div>
          <p class="mcp-cutover-hint">
            {{
              t(
                settings?.managedEnabled
                  ? '当前已开启：新版客户端将从 SkillHub 按角色权限拉取 MCP 服务，且在模型兜底切换期间保持 MCP 不断连；旧版客户端不受影响。'
                  : '当前已关闭：新版客户端将安全回退从 New API 获取 MCP 服务，旧版客户端始终不受影响。完成服务与角色配置并测试通过后再开启。',
              )
            }}
          </p>
        </div>
        <label class="mcp-switch-wrap">
          <input
            type="checkbox"
            role="switch"
            :checked="Boolean(settings?.managedEnabled)"
            :disabled="loading || togglingCutover || !settings"
            @change="handleToggleCutover(($event.target as HTMLInputElement).checked)"
          />
          <span class="mcp-switch-track" aria-hidden="true" />
        </label>
      </div>
    </div>

    <div class="adm-kpi-grid adm-kpi-grid-3">
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('已配置服务数') }}</span>
          <span class="adm-kpi-icon primary"><Plug :size="15" /></span>
        </div>
        <div class="adm-kpi-value">{{ settings?.serverCount ?? servers.length }}</div>
      </article>
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('已启用服务') }}</span>
          <span class="adm-kpi-icon success"><CheckCircle2 :size="15" /></span>
        </div>
        <div class="adm-kpi-value success">{{ settings?.enabledServerCount ?? enabledServerCount }}</div>
      </article>
      <article class="adm-kpi-card">
        <div class="adm-kpi-head">
          <span>{{ t('角色数') }}</span>
          <span class="adm-kpi-icon"><Shield :size="15" /></span>
        </div>
        <div class="adm-kpi-value">{{ settings?.roleCount ?? roles.length }}</div>
      </article>
    </div>

    <div v-if="error" class="adm-alert error" role="alert">
      <span>{{ t(error) }}</span>
    </div>
    <div v-else-if="notice" class="adm-alert success" role="status">
      <span>{{ t(notice) }}</span>
    </div>

    <!-- Tab Switcher -->
    <div class="mcp-tabs-bar">
      <div class="adm-segmented" role="tablist">
        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'servers'"
          :class="{ active: activeTab === 'servers' }"
          @click="activeTab = 'servers'"
        >
          <Plug :size="14" />
          <span>{{ t('MCP 服务管理') }}</span>
          <span class="mcp-tab-count">{{ servers.length }}</span>
        </button>
        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'roles'"
          :class="{ active: activeTab === 'roles' }"
          @click="activeTab = 'roles'"
        >
          <Users :size="14" />
          <span>{{ t('MCP 角色权限') }}</span>
          <span class="mcp-tab-count">{{ roles.length }}</span>
        </button>
      </div>
    </div>

    <div v-if="loading && !settings" class="adm-card">
      <div class="adm-empty" role="status">
        <RefreshCw :size="20" class="adm-spin" />
        <span>{{ t('正在加载 MCP 管理配置…') }}</span>
      </div>
    </div>

    <!-- Tab 1: MCP Servers -->
    <div v-else-if="activeTab === 'servers'" class="adm-card">
      <div class="adm-card-head">
        <div>
          <h2 class="adm-card-title">{{ t('MCP 服务列表') }}</h2>
          <p class="adm-card-subtitle">
            {{ t('上游鉴权密钥与 Query 参数采用 AES-GCM 加密存储，列表仅展示键名，永不回显明文。') }}
          </p>
        </div>
      </div>

      <div v-if="servers.length === 0" class="adm-empty">
        <span class="adm-empty-icon"><Plug :size="22" /></span>
        <p>{{ t('暂未配置 MCP 服务') }}</p>
        <span>{{ t('先添加企业 MCP 服务并通过连接测试，再将其分配给对应角色。') }}</span>
        <button type="button" class="adm-btn adm-btn-primary mcp-empty-btn" @click="openCreateServer">
          <Plus :size="14" />
          <span>{{ t('新增第一个 MCP 服务') }}</span>
        </button>
      </div>

      <div v-else class="adm-table-wrap">
        <table class="adm-table">
          <thead>
            <tr>
              <th>{{ t('标识') }}</th>
              <th>{{ t('显示名') }}</th>
              <th>{{ t('上游地址') }}</th>
              <th>{{ t('鉴权方式') }}</th>
              <th>{{ t('状态') }}</th>
              <th>{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="server in servers" :key="server.id" :class="{ 'mcp-row-disabled': !server.enabled }">
              <td>
                <code class="mcp-code-pill">{{ server.name }}</code>
              </td>
              <td>
                <div class="mcp-cell-title">{{ server.displayName }}</div>
                <div v-if="server.description" class="mcp-cell-sub">{{ server.description }}</div>
              </td>
              <td>
                <code class="mcp-endpoint-text" :title="server.endpoint">{{ server.endpoint }}</code>
                <div v-if="server.headerKeys.length || server.queryKeys.length" class="mcp-key-chips">
                  <span v-for="k in server.headerKeys" :key="`h-${k}`" class="mcp-mini-chip">H: {{ k }}</span>
                  <span v-for="k in server.queryKeys" :key="`q-${k}`" class="mcp-mini-chip">Q: {{ k }}</span>
                </div>
              </td>
              <td>
                <span class="adm-badge" :class="authModeBadgeClass(server.authMode)">
                  {{ t(authModeLabel(server.authMode)) }}
                </span>
              </td>
              <td>
                <label class="mcp-inline-switch">
                  <input
                    type="checkbox"
                    role="switch"
                    :checked="server.enabled"
                    :disabled="busy"
                    @change="handleToggleServerEnabled(server, ($event.target as HTMLInputElement).checked)"
                  />
                  <span>{{ t(server.enabled ? '已启用' : '已停用') }}</span>
                </label>
              </td>
              <td>
                <div class="mcp-row-actions">
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm"
                    :disabled="busy"
                    @click="openProbeModal(server)"
                  >
                    <Activity :size="13" />
                    <span>{{ t('测试连接') }}</span>
                  </button>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm"
                    :disabled="busy"
                    @click="openEditServer(server)"
                  >
                    <Pencil :size="13" />
                    <span>{{ t('编辑') }}</span>
                  </button>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm adm-btn-danger-soft"
                    :disabled="busy"
                    @click="handleDeleteServer(server)"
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

    <!-- Tab 2: MCP Roles -->
    <div v-else class="adm-card">
      <div class="adm-card-head">
        <div>
          <h2 class="adm-card-title">{{ t('MCP 角色与权限分配') }}</h2>
          <p class="adm-card-subtitle">
            {{ t('管理员默认可见全部已启用 MCP；普通员工按所属已启用角色的 MCP 合集授权下发。') }}
          </p>
        </div>
      </div>

      <div v-if="roles.length === 0" class="adm-empty">
        <span class="adm-empty-icon"><Shield :size="22" /></span>
        <p>{{ t('暂未创建 MCP 角色') }}</p>
        <span>{{ t('创建业务角色并关联 MCP 服务与员工账号，实现精细化权限控制。') }}</span>
        <button type="button" class="adm-btn adm-btn-primary mcp-empty-btn" @click="openCreateRole">
          <Plus :size="14" />
          <span>{{ t('新增第一个角色') }}</span>
        </button>
      </div>

      <div v-else class="adm-table-wrap">
        <table class="adm-table">
          <thead>
            <tr>
              <th>{{ t('角色名称') }}</th>
              <th>{{ t('描述') }}</th>
              <th>{{ t('状态') }}</th>
              <th>{{ t('已分配 MCP') }}</th>
              <th>{{ t('已分配员工数') }}</th>
              <th>{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="role in roles" :key="role.id" :class="{ 'mcp-row-disabled': !role.enabled }">
              <td>
                <div class="mcp-cell-title">{{ role.displayName }}</div>
                <code class="mcp-code-pill">{{ role.name }}</code>
              </td>
              <td>
                <span class="mcp-cell-sub">{{ role.description || '—' }}</span>
              </td>
              <td>
                <span class="adm-badge" :class="role.enabled ? 'adm-badge-success' : ''">
                  {{ t(role.enabled ? '已启用' : '已停用') }}
                </span>
              </td>
              <td>
                <div v-if="role.serverNames.length" class="mcp-key-chips">
                  <span v-for="name in role.serverNames" :key="name" class="adm-badge adm-badge-info">
                    {{ name }}
                  </span>
                </div>
                <span v-else class="mcp-cell-sub">{{ t('未分配') }}</span>
              </td>
              <td>
                <span class="adm-badge">{{ role.userCount }}</span>
              </td>
              <td>
                <div class="mcp-row-actions">
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm"
                    :disabled="busy"
                    @click="openRoleServersModal(role)"
                  >
                    <Plug :size="13" />
                    <span>{{ t('分配 MCP') }}</span>
                  </button>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm"
                    :disabled="busy"
                    @click="openRoleUsersModal(role)"
                  >
                    <Users :size="13" />
                    <span>{{ t('分配员工') }}</span>
                  </button>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm"
                    :disabled="busy"
                    @click="openEditRole(role)"
                  >
                    <Pencil :size="13" />
                    <span>{{ t('编辑') }}</span>
                  </button>
                  <button
                    type="button"
                    class="adm-btn adm-btn-sm adm-btn-danger-soft"
                    :disabled="busy"
                    @click="handleDeleteRole(role)"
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

    <!-- Modal: Create / Edit MCP Server -->
    <div
      v-if="serverModal.visible"
      class="mcp-modal-mask"
      @click.self="closeServerModal"
      @keydown.esc="closeServerModal"
    >
      <form class="mcp-modal mcp-modal-lg" role="dialog" aria-modal="true" @submit.prevent="submitServerModal">
        <div class="mcp-modal-head">
          <h3>{{ t(serverModal.editingId ? '编辑 MCP 服务' : '新增 MCP 服务') }}</h3>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeServerModal">
            <X :size="17" />
          </button>
        </div>

        <div class="mcp-modal-body">
          <div v-if="serverModal.error" class="adm-alert error" role="alert">{{ t(serverModal.error) }}</div>

          <div class="adm-field-row">
            <label class="adm-field">
              <span>{{ t('服务标识') }}</span>
              <input
                v-model.trim="serverModal.name"
                class="adm-input adm-mono"
                maxlength="32"
                :disabled="Boolean(serverModal.editingId)"
                placeholder="juyuan-ds-mcp"
                required
              />
              <small class="mcp-hint">{{ t('小写字母、数字、短横线或下划线，最多 32 字符，创建后不可修改') }}</small>
            </label>
            <label class="adm-field">
              <span>{{ t('显示名称') }}</span>
              <input
                v-model.trim="serverModal.displayName"
                class="adm-input"
                maxlength="120"
                :placeholder="t('例如：聚源综合数据')"
                required
              />
            </label>
          </div>

          <label class="adm-field">
            <span>{{ t('服务描述（选填）') }}</span>
            <input
              v-model.trim="serverModal.description"
              class="adm-input"
              maxlength="500"
              :placeholder="t('简要说明该 MCP 提供的工具与使用场景')"
            />
          </label>

          <label class="adm-field">
            <span>{{ t('上游地址（Streamable HTTP）') }}</span>
            <input
              v-model.trim="serverModal.endpoint"
              class="adm-input adm-mono"
              maxlength="512"
              placeholder="https://mcp.example.com/mcp"
              required
            />
            <small class="mcp-hint">{{ t('仅填写纯 http(s) 地址，不要包含 ? 查询参数或账号密码') }}</small>
          </label>

          <div v-if="detectedEndpointQuery.hadQuery" class="adm-alert mcp-split-alert">
            <span>{{ t('检测到上游地址包含 Query 参数，建议拆分到下方加密 Query 参数中保存。') }}</span>
            <button type="button" class="adm-btn adm-btn-sm adm-btn-primary" @click="applySplitEndpointQuery">
              {{ t('一键拆分到加密 Query') }}
            </button>
          </div>

          <div class="adm-field-row">
            <label class="adm-field">
              <span>{{ t('鉴权方式') }}</span>
              <select v-model="serverModal.authMode" class="adm-select" @change="handleAuthModeChange">
                <option value="none">{{ t('无鉴权') }}</option>
                <option value="fixed">{{ t('固定密钥') }}</option>
                <option value="hub-token">{{ t('自动带员工登录 Token') }}</option>
              </select>
            </label>
            <label class="adm-field">
              <span>{{ t('请求超时（秒）') }}</span>
              <input
                v-model.number="serverModal.timeoutSeconds"
                class="adm-input adm-mono"
                type="number"
                min="5"
                max="600"
                required
              />
            </label>
          </div>

          <!-- Hub Token Bindings -->
          <div v-if="serverModal.authMode === 'hub-token'" class="mcp-subbox">
            <div class="mcp-subbox-head">
              <div>
                <strong>{{ t('员工登录 Token 注入规则') }}</strong>
                <p>{{ t('客户端连接上游时自动将当前员工的 SkillHub Token 注入到指定 Header 或 Query。') }}</p>
              </div>
              <button type="button" class="adm-btn adm-btn-sm" @click="addTokenBindingRow">
                <Plus :size="13" />
                <span>{{ t('添加规则') }}</span>
              </button>
            </div>
            <div v-for="(binding, idx) in serverModal.hubTokenBindings" :key="idx" class="mcp-kv-row mcp-binding-row">
              <select v-model="binding.target" class="adm-select">
                <option value="header">Header</option>
                <option value="query">Query</option>
              </select>
              <input v-model.trim="binding.key" class="adm-input adm-mono" placeholder="Authorization" />
              <select v-model="binding.format" class="adm-select">
                <option value="bearer">Bearer Token</option>
                <option value="raw">{{ t('原始 Token') }}</option>
              </select>
              <button
                type="button"
                class="adm-btn adm-btn-sm adm-btn-danger-soft"
                :disabled="serverModal.hubTokenBindings.length <= 1"
                @click="serverModal.hubTokenBindings.splice(idx, 1)"
              >
                <Trash2 :size="13" />
              </button>
            </div>
          </div>

          <!-- Encrypted Headers -->
          <div class="mcp-subbox">
            <div class="mcp-subbox-head">
              <div>
                <strong>{{ t('自定义 Header（加密存储）') }}</strong>
                <p>{{ t('已保存的密钥不会明文回显，留空即可保留原值，点击删除可移除。') }}</p>
              </div>
              <button type="button" class="adm-btn adm-btn-sm" @click="addSecretRow(serverModal.headers)">
                <Plus :size="13" />
                <span>{{ t('添加 Header') }}</span>
              </button>
            </div>
            <div v-if="serverModal.headers.length === 0" class="mcp-subbox-empty">
              {{ t('暂无自定义 Header') }}
            </div>
            <div v-for="(row, idx) in serverModal.headers" :key="`h-${idx}`" class="mcp-kv-row">
              <input
                v-model.trim="row.key"
                class="adm-input adm-mono"
                :readonly="row.saved"
                placeholder="X-Api-Key"
              />
              <input
                v-model="row.value"
                class="adm-input adm-mono"
                type="password"
                autocomplete="new-password"
                :placeholder="row.saved ? t('已保存，留空保留') : t('请输入 Header 值')"
              />
              <button
                type="button"
                class="adm-btn adm-btn-sm adm-btn-danger-soft"
                @click="serverModal.headers.splice(idx, 1)"
              >
                <Trash2 :size="13" />
              </button>
            </div>
          </div>

          <!-- Encrypted Query Params -->
          <div class="mcp-subbox">
            <div class="mcp-subbox-head">
              <div>
                <strong>{{ t('自定义 Query 参数（加密存储）') }}</strong>
                <p>{{ t('请求时自动追加到上游 URL 的查询参数中。') }}</p>
              </div>
              <button type="button" class="adm-btn adm-btn-sm" @click="addSecretRow(serverModal.query)">
                <Plus :size="13" />
                <span>{{ t('添加 Query') }}</span>
              </button>
            </div>
            <div v-if="serverModal.query.length === 0" class="mcp-subbox-empty">
              {{ t('暂无自定义 Query 参数') }}
            </div>
            <div v-for="(row, idx) in serverModal.query" :key="`q-${idx}`" class="mcp-kv-row">
              <input
                v-model.trim="row.key"
                class="adm-input adm-mono"
                :readonly="row.saved"
                placeholder="token"
              />
              <input
                v-model="row.value"
                class="adm-input adm-mono"
                type="password"
                autocomplete="new-password"
                :placeholder="row.saved ? t('已保存，留空保留') : t('请输入 Query 值')"
              />
              <button
                type="button"
                class="adm-btn adm-btn-sm adm-btn-danger-soft"
                @click="serverModal.query.splice(idx, 1)"
              >
                <Trash2 :size="13" />
              </button>
            </div>
          </div>

          <label class="mcp-check-row">
            <input v-model="serverModal.enabled" type="checkbox" />
            <span>{{ t('启用该 MCP 服务') }}</span>
          </label>
        </div>

        <div class="mcp-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" :disabled="serverModal.saving" @click="closeServerModal">
            {{ t('取消') }}
          </button>
          <button type="submit" class="adm-btn adm-btn-sm adm-btn-primary" :disabled="serverModal.saving">
            {{ t(serverModal.saving ? '正在保存…' : '保存') }}
          </button>
        </div>
      </form>
    </div>

    <!-- Modal: Connectivity Probe / Inspect Tools -->
    <div
      v-if="probeModal.visible"
      class="mcp-modal-mask"
      @click.self="closeProbeModal"
      @keydown.esc="closeProbeModal"
    >
      <div class="mcp-modal mcp-modal-lg" role="dialog" aria-modal="true">
        <div class="mcp-modal-head">
          <div>
            <h3>{{ t('连接测试与工具清单') }}</h3>
            <p v-if="probeModal.server" class="mcp-modal-sub">
              {{ probeModal.server.displayName }} · <code class="adm-mono">{{ probeModal.server.name }}</code>
            </p>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeProbeModal">
            <X :size="17" />
          </button>
        </div>

        <div class="mcp-modal-body">
          <div v-if="probeModal.loading" class="adm-empty" role="status">
            <RefreshCw :size="20" class="adm-spin" />
            <span>{{ t('正在执行 MCP 握手与 tools/list 探测…') }}</span>
          </div>

          <template v-else-if="probeModal.result">
            <div class="adm-alert" :class="probeModal.result.ok ? 'success' : 'error'">
              <span>
                {{
                  probeModal.result.ok
                    ? t('连接测试成功，共发现 {count} 个工具。', { count: probeModal.result.toolCount })
                    : t('连接测试失败：{reason}', { reason: probeModal.result.error || probeModal.result.stage })
                }}
              </span>
            </div>

            <div class="mcp-probe-meta">
              <span class="adm-badge">
                {{ t('耗时 {ms} ms', { ms: probeModal.result.durationMs }) }}
              </span>
              <span v-if="probeModal.result.protocolVersion" class="adm-badge adm-mono">
                protocol {{ probeModal.result.protocolVersion }}
              </span>
              <span class="adm-badge adm-badge-info">
                {{ t('工具数 {count}', { count: probeModal.result.toolCount }) }}
              </span>
            </div>

            <div v-if="probeModal.result.tools.length" class="mcp-tools-list">
              <div v-for="tool in probeModal.result.tools" :key="tool.name" class="mcp-tool-item">
                <code class="mcp-tool-name">{{ tool.name }}</code>
                <p v-if="tool.description" class="mcp-tool-desc">{{ tool.description }}</p>
              </div>
            </div>
            <div v-else-if="probeModal.result.ok" class="mcp-subbox-empty">
              {{ t('上游未返回任何工具定义') }}
            </div>
          </template>
        </div>

        <div class="mcp-modal-foot">
          <button
            v-if="probeModal.server"
            type="button"
            class="adm-btn adm-btn-sm"
            :disabled="probeModal.loading"
            @click="runProbe(probeModal.server)"
          >
            <RefreshCw :size="13" :class="{ 'adm-spin': probeModal.loading }" />
            <span>{{ t('重新测试') }}</span>
          </button>
          <button type="button" class="adm-btn adm-btn-sm adm-btn-primary" @click="closeProbeModal">
            {{ t('关闭') }}
          </button>
        </div>
      </div>
    </div>

    <!-- Modal: Create / Edit MCP Role -->
    <div
      v-if="roleModal.visible"
      class="mcp-modal-mask"
      @click.self="closeRoleModal"
      @keydown.esc="closeRoleModal"
    >
      <form class="mcp-modal" role="dialog" aria-modal="true" @submit.prevent="submitRoleModal">
        <div class="mcp-modal-head">
          <h3>{{ t(roleModal.editingId ? '编辑 MCP 角色' : '新增 MCP 角色') }}</h3>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeRoleModal">
            <X :size="17" />
          </button>
        </div>

        <div class="mcp-modal-body">
          <div v-if="roleModal.error" class="adm-alert error" role="alert">{{ t(roleModal.error) }}</div>

          <label class="adm-field">
            <span>{{ t('角色标识') }}</span>
            <input
              v-model.trim="roleModal.name"
              class="adm-input adm-mono"
              maxlength="64"
              :disabled="Boolean(roleModal.editingId)"
              placeholder="research-team"
              required
            />
            <small class="mcp-hint">{{ t('小写字母、数字、短横线或下划线，创建后不可修改') }}</small>
          </label>

          <label class="adm-field">
            <span>{{ t('角色显示名') }}</span>
            <input
              v-model.trim="roleModal.displayName"
              class="adm-input"
              maxlength="120"
              :placeholder="t('例如：投研部门')"
              required
            />
          </label>

          <label class="adm-field">
            <span>{{ t('角色描述（选填）') }}</span>
            <textarea
              v-model.trim="roleModal.description"
              class="adm-textarea"
              rows="3"
              maxlength="500"
              :placeholder="t('说明该角色的适用部门或权限范围')"
            />
          </label>

          <label class="mcp-check-row">
            <input v-model="roleModal.enabled" type="checkbox" />
            <span>{{ t('启用该角色') }}</span>
          </label>
        </div>

        <div class="mcp-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" :disabled="roleModal.saving" @click="closeRoleModal">
            {{ t('取消') }}
          </button>
          <button type="submit" class="adm-btn adm-btn-sm adm-btn-primary" :disabled="roleModal.saving">
            {{ t(roleModal.saving ? '正在保存…' : '保存') }}
          </button>
        </div>
      </form>
    </div>

    <!-- Modal: Assign MCP Servers to Role -->
    <div
      v-if="roleServersModal.visible"
      class="mcp-modal-mask"
      @click.self="closeRoleServersModal"
      @keydown.esc="closeRoleServersModal"
    >
      <div class="mcp-modal" role="dialog" aria-modal="true">
        <div class="mcp-modal-head">
          <div>
            <h3>{{ t('为角色分配 MCP 服务') }}</h3>
            <p v-if="roleServersModal.role" class="mcp-modal-sub">{{ roleServersModal.role.displayName }}</p>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeRoleServersModal">
            <X :size="17" />
          </button>
        </div>

        <div class="mcp-modal-body">
          <div v-if="roleServersModal.error" class="adm-alert error" role="alert">
            {{ t(roleServersModal.error) }}
          </div>
          <div v-if="servers.length === 0" class="mcp-subbox-empty">
            {{ t('当前暂无可分配的 MCP 服务，请先创建服务。') }}
          </div>
          <div v-else class="mcp-checklist">
            <label v-for="server in servers" :key="server.id" class="mcp-checklist-item">
              <input v-model="roleServersModal.selectedIds" type="checkbox" :value="server.id" />
              <div class="mcp-checklist-copy">
                <div class="mcp-checklist-title">
                  <strong>{{ server.displayName }}</strong>
                  <code class="mcp-code-pill">{{ server.name }}</code>
                  <span v-if="!server.enabled" class="adm-badge">{{ t('已停用') }}</span>
                </div>
                <small>{{ server.endpoint }}</small>
              </div>
            </label>
          </div>
        </div>

        <div class="mcp-modal-foot">
          <button
            type="button"
            class="adm-btn adm-btn-sm"
            :disabled="roleServersModal.saving"
            @click="closeRoleServersModal"
          >
            {{ t('取消') }}
          </button>
          <button
            type="button"
            class="adm-btn adm-btn-sm adm-btn-primary"
            :disabled="roleServersModal.saving"
            @click="submitRoleServers"
          >
            {{ t(roleServersModal.saving ? '正在保存…' : '保存分配') }}
          </button>
        </div>
      </div>
    </div>

    <!-- Modal: Assign Users to Role -->
    <div
      v-if="roleUsersModal.visible"
      class="mcp-modal-mask"
      @click.self="closeRoleUsersModal"
      @keydown.esc="closeRoleUsersModal"
    >
      <div class="mcp-modal mcp-modal-lg" role="dialog" aria-modal="true">
        <div class="mcp-modal-head">
          <div>
            <h3>{{ t('为角色分配员工') }}</h3>
            <p v-if="roleUsersModal.role" class="mcp-modal-sub">
              {{ roleUsersModal.role.displayName }} · {{ t('已选 {count} 人', { count: roleUsersModal.selectedUsernames.length }) }}
            </p>
          </div>
          <button type="button" class="adm-drawer-close" :aria-label="t('关闭')" @click="closeRoleUsersModal">
            <X :size="17" />
          </button>
        </div>

        <div class="mcp-modal-body">
          <div v-if="roleUsersModal.error" class="adm-alert error" role="alert">
            {{ t(roleUsersModal.error) }}
          </div>

          <div class="mcp-user-toolbar">
            <label class="adm-search mcp-user-search">
              <Search :size="14" />
              <input
                v-model="roleUsersModal.query"
                :placeholder="t('按账号、姓名或部门搜索员工')"
                @keydown.enter.prevent="loadDirectoryUsers"
              />
            </label>
            <button
              type="button"
              class="adm-btn adm-btn-sm"
              :disabled="roleUsersModal.loading"
              @click="loadDirectoryUsers"
            >
              {{ t('搜索') }}
            </button>
            <button
              type="button"
              class="adm-btn adm-btn-sm"
              :disabled="roleUsersModal.users.length === 0"
              @click="selectAllFilteredUsers(true)"
            >
              {{ t('全选当前结果') }}
            </button>
            <button
              type="button"
              class="adm-btn adm-btn-sm"
              :disabled="roleUsersModal.users.length === 0"
              @click="selectAllFilteredUsers(false)"
            >
              {{ t('取消全选') }}
            </button>
          </div>

          <div class="mcp-user-list">
            <div v-if="roleUsersModal.loading" class="mcp-subbox-empty">
              {{ t('正在查询员工列表…') }}
            </div>
            <div v-else-if="roleUsersModal.users.length === 0" class="mcp-subbox-empty">
              {{ t('未找到匹配的员工记录') }}
            </div>
            <label
              v-for="user in roleUsersModal.users"
              v-else
              :key="user.id"
              class="mcp-checklist-item"
            >
              <input
                v-model="roleUsersModal.selectedUsernames"
                type="checkbox"
                :value="user.username"
              />
              <div class="mcp-checklist-copy">
                <div class="mcp-checklist-title">
                  <strong class="adm-mono">{{ user.username }}</strong>
                  <span v-if="user.displayName">{{ user.displayName }}</span>
                  <span v-if="user.department" class="adm-badge">{{ user.department }}</span>
                  <span v-if="user.role === 'admin'" class="adm-badge adm-badge-info">{{ t('管理员') }}</span>
                </div>
              </div>
            </label>
          </div>

          <!-- Manual Pre-provisioning Input -->
          <div class="mcp-subbox">
            <div class="mcp-subbox-head">
              <div>
                <strong>{{ t('手动添加员工账号（支持未首次登录的预授权账号）') }}</strong>
                <p>{{ t('可输入多个账号，用逗号、空格或换行分隔。') }}</p>
              </div>
            </div>
            <div class="mcp-manual-row">
              <input
                v-model="roleUsersModal.manualInput"
                class="adm-input adm-mono"
                :placeholder="t('例如：zhangsan, lisi')"
                @keydown.enter.prevent="addManualUsernames"
              />
              <button type="button" class="adm-btn adm-btn-sm" @click="addManualUsernames">
                <Plus :size="13" />
                <span>{{ t('添加账号') }}</span>
              </button>
            </div>
            <div v-if="roleUsersModal.selectedUsernames.length" class="mcp-selected-chips">
              <span v-for="uname in roleUsersModal.selectedUsernames" :key="uname" class="mcp-user-chip">
                <code class="adm-mono">{{ uname }}</code>
                <button type="button" :aria-label="t('移除')" @click="removeSelectedUsername(uname)">
                  <X :size="12" />
                </button>
              </span>
            </div>
          </div>
        </div>

        <div class="mcp-modal-foot">
          <button
            type="button"
            class="adm-btn adm-btn-sm"
            :disabled="roleUsersModal.saving"
            @click="closeRoleUsersModal"
          >
            {{ t('取消') }}
          </button>
          <button
            type="button"
            class="adm-btn adm-btn-sm adm-btn-primary"
            :disabled="roleUsersModal.saving"
            @click="submitRoleUsers"
          >
            {{ t(roleUsersModal.saving ? '正在保存…' : '保存分配') }}
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Activity,
  CheckCircle2,
  Pencil,
  Plug,
  Plus,
  RefreshCw,
  Search,
  Shield,
  Trash2,
  Users,
  X,
} from 'lucide-vue-next'
import { t } from '../lib/i18n'
import {
  buildSecretMapPayload,
  createMcpRole,
  createMcpServer,
  defaultHubTokenBinding,
  deleteMcpRole,
  deleteMcpServer,
  fetchMcpRoles,
  fetchMcpRoleUsers,
  fetchMcpServers,
  fetchMcpSettings,
  isValidMcpRoleName,
  isValidMcpServerName,
  mergeFilteredUserSelection,
  parseManualUsernames,
  replaceMcpRoleServers,
  replaceMcpRoleUsers,
  searchMcpUsers,
  splitEndpointQuery,
  testMcpServer,
  updateMcpRole,
  updateMcpServer,
  updateMcpSettings,
  type McpAuthMode,
  type McpHubTokenBinding,
  type McpProbeResult,
  type McpRoleAdmin,
  type McpServerAdmin,
  type McpSettings,
  type McpUserDirectoryItem,
  type SecretEntryDraft,
} from '../lib/mcp-admin'

const activeTab = ref<'servers' | 'roles'>('servers')
const settings = ref<McpSettings | null>(null)
const servers = ref<McpServerAdmin[]>([])
const roles = ref<McpRoleAdmin[]>([])
const loading = ref(false)
const busy = ref(false)
const togglingCutover = ref(false)
const error = ref('')
const notice = ref('')

const enabledServerCount = computed(() => servers.value.filter((item) => item.enabled).length)

const serverModal = ref<{
  visible: boolean
  editingId: string | null
  name: string
  displayName: string
  description: string
  endpoint: string
  authMode: McpAuthMode
  headers: SecretEntryDraft[]
  query: SecretEntryDraft[]
  hubTokenBindings: McpHubTokenBinding[]
  timeoutSeconds: number
  enabled: boolean
  saving: boolean
  error: string
}>({
  visible: false,
  editingId: null,
  name: '',
  displayName: '',
  description: '',
  endpoint: '',
  authMode: 'none',
  headers: [],
  query: [],
  hubTokenBindings: [],
  timeoutSeconds: 60,
  enabled: true,
  saving: false,
  error: '',
})

const detectedEndpointQuery = computed(() => splitEndpointQuery(serverModal.value.endpoint))

const probeModal = ref<{
  visible: boolean
  server: McpServerAdmin | null
  loading: boolean
  result: McpProbeResult | null
}>({
  visible: false,
  server: null,
  loading: false,
  result: null,
})

const roleModal = ref<{
  visible: boolean
  editingId: string | null
  name: string
  displayName: string
  description: string
  enabled: boolean
  saving: boolean
  error: string
}>({
  visible: false,
  editingId: null,
  name: '',
  displayName: '',
  description: '',
  enabled: true,
  saving: false,
  error: '',
})

const roleServersModal = ref<{
  visible: boolean
  role: McpRoleAdmin | null
  selectedIds: string[]
  saving: boolean
  error: string
}>({
  visible: false,
  role: null,
  selectedIds: [],
  saving: false,
  error: '',
})

const roleUsersModal = ref<{
  visible: boolean
  role: McpRoleAdmin | null
  query: string
  manualInput: string
  users: McpUserDirectoryItem[]
  selectedUsernames: string[]
  loading: boolean
  saving: boolean
  error: string
}>({
  visible: false,
  role: null,
  query: '',
  manualInput: '',
  users: [],
  selectedUsernames: [],
  loading: false,
  saving: false,
  error: '',
})

function authModeLabel(mode: McpAuthMode): string {
  if (mode === 'fixed') return '固定密钥'
  if (mode === 'hub-token') return '自动带员工登录 Token'
  return '无鉴权'
}

function authModeBadgeClass(mode: McpAuthMode): string {
  if (mode === 'fixed') return 'adm-badge-warn'
  if (mode === 'hub-token') return 'adm-badge-info'
  return ''
}

async function loadAll() {
  loading.value = true
  error.value = ''
  try {
    const [s, srv, rl] = await Promise.all([fetchMcpSettings(), fetchMcpServers(), fetchMcpRoles()])
    settings.value = s
    servers.value = srv || []
    roles.value = rl || []
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载 MCP 管理数据失败，请重试。'
  } finally {
    loading.value = false
  }
}

async function handleToggleCutover(nextValue: boolean) {
  togglingCutover.value = true
  error.value = ''
  notice.value = ''
  try {
    settings.value = await updateMcpSettings(nextValue)
    notice.value = nextValue
      ? '已开启 SkillHub 接管新版客户端 MCP 下发。'
      : '已关闭 SkillHub 接管，新版客户端将回退从 New API 获取 MCP。'
  } catch (err) {
    error.value = err instanceof Error ? err.message : '更新 MCP 下发开关失败，请重试。'
  } finally {
    togglingCutover.value = false
  }
}

// ---- Servers ----

function openCreateServer() {
  serverModal.value = {
    visible: true,
    editingId: null,
    name: '',
    displayName: '',
    description: '',
    endpoint: '',
    authMode: 'none',
    headers: [],
    query: [],
    hubTokenBindings: [],
    timeoutSeconds: 60,
    enabled: true,
    saving: false,
    error: '',
  }
}

function openEditServer(server: McpServerAdmin) {
  serverModal.value = {
    visible: true,
    editingId: server.id,
    name: server.name,
    displayName: server.displayName,
    description: server.description || '',
    endpoint: server.endpoint,
    authMode: server.authMode,
    headers: server.headerKeys.map((key) => ({ key, value: '', saved: true })),
    query: server.queryKeys.map((key) => ({ key, value: '', saved: true })),
    hubTokenBindings:
      server.authMode === 'hub-token'
        ? server.hubTokenBindings.length
          ? server.hubTokenBindings.map((b) => ({ ...b }))
          : [defaultHubTokenBinding()]
        : [],
    timeoutSeconds: server.timeoutSeconds || 60,
    enabled: server.enabled,
    saving: false,
    error: '',
  }
}

function closeServerModal() {
  serverModal.value.visible = false
  serverModal.value.error = ''
}

function handleAuthModeChange() {
  if (serverModal.value.authMode === 'hub-token' && serverModal.value.hubTokenBindings.length === 0) {
    serverModal.value.hubTokenBindings.push(defaultHubTokenBinding())
  }
}

function addTokenBindingRow() {
  serverModal.value.hubTokenBindings.push(defaultHubTokenBinding())
}

function addSecretRow(target: SecretEntryDraft[]) {
  target.push({ key: '', value: '', saved: false })
}

function applySplitEndpointQuery() {
  const split = splitEndpointQuery(serverModal.value.endpoint)
  if (!split.hadQuery) return
  serverModal.value.endpoint = split.cleanEndpoint
  for (const param of split.params) {
    const existing = serverModal.value.query.find((row) => row.key === param.key)
    if (existing) {
      existing.value = param.value
    } else {
      serverModal.value.query.push({ key: param.key, value: param.value, saved: false })
    }
  }
}

async function submitServerModal() {
  serverModal.value.error = ''
  const isEdit = Boolean(serverModal.value.editingId)
  if (!isEdit && !isValidMcpServerName(serverModal.value.name)) {
    serverModal.value.error = 'MCP 服务标识必须为小写字母、数字、下划线或短横线，以字母或数字开头且不超过 32 字符'
    return
  }
  if (!serverModal.value.displayName.trim()) {
    serverModal.value.error = '请输入显示名称'
    return
  }
  if (detectedEndpointQuery.value.hadQuery) {
    serverModal.value.error = '上游地址不能包含 Query 参数，请先点击一键拆分到加密 Query'
    return
  }
  const headersPayload = buildSecretMapPayload(serverModal.value.headers, isEdit)
  if (!headersPayload.ok) {
    serverModal.value.error = headersPayload.error
    return
  }
  const queryPayload = buildSecretMapPayload(serverModal.value.query, isEdit)
  if (!queryPayload.ok) {
    serverModal.value.error = queryPayload.error
    return
  }
  const payload = {
    name: serverModal.value.name.trim(),
    displayName: serverModal.value.displayName.trim(),
    description: serverModal.value.description.trim(),
    protocolType: 'streamableHttp',
    endpoint: serverModal.value.endpoint.trim(),
    authMode: serverModal.value.authMode,
    headers: headersPayload.map,
    clearHeaders: headersPayload.clear,
    query: queryPayload.map,
    clearQuery: queryPayload.clear,
    hubTokenBindings: serverModal.value.authMode === 'hub-token' ? serverModal.value.hubTokenBindings : [],
    timeoutSeconds: Number(serverModal.value.timeoutSeconds) || 60,
    enabled: serverModal.value.enabled,
  }
  serverModal.value.saving = true
  error.value = ''
  notice.value = ''
  try {
    if (isEdit && serverModal.value.editingId) {
      await updateMcpServer(serverModal.value.editingId, payload)
      notice.value = 'MCP 服务已更新。'
    } else {
      await createMcpServer(payload)
      notice.value = 'MCP 服务已创建。'
    }
    closeServerModal()
    await loadAll()
  } catch (err) {
    serverModal.value.error = err instanceof Error ? err.message : '保存 MCP 服务失败，请检查配置。'
  } finally {
    serverModal.value.saving = false
  }
}

async function handleToggleServerEnabled(server: McpServerAdmin, enabled: boolean) {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await updateMcpServer(server.id, {
      name: server.name,
      displayName: server.displayName,
      description: server.description,
      protocolType: server.protocolType,
      endpoint: server.endpoint,
      authMode: server.authMode,
      hubTokenBindings: server.hubTokenBindings,
      timeoutSeconds: server.timeoutSeconds,
      enabled,
    })
    await loadAll()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '更新 MCP 服务状态失败，请重试。'
  } finally {
    busy.value = false
  }
}

async function handleDeleteServer(server: McpServerAdmin) {
  if (!window.confirm(t('删除 MCP 服务「{name}」将同时解除其所有角色关联，确认删除？', { name: server.displayName }))) {
    return
  }
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await deleteMcpServer(server.id)
    notice.value = 'MCP 服务已删除。'
    await loadAll()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '删除 MCP 服务失败，请重试。'
  } finally {
    busy.value = false
  }
}

// ---- Probe Modal ----

function openProbeModal(server: McpServerAdmin) {
  probeModal.value = {
    visible: true,
    server,
    loading: false,
    result: null,
  }
  void runProbe(server)
}

function closeProbeModal() {
  probeModal.value.visible = false
}

async function runProbe(server: McpServerAdmin) {
  probeModal.value.loading = true
  probeModal.value.result = null
  try {
    probeModal.value.result = await testMcpServer(server.id)
  } catch (err) {
    probeModal.value.result = {
      ok: false,
      stage: 'request',
      durationMs: 0,
      toolCount: 0,
      tools: [],
      error: err instanceof Error ? err.message : '连接测试请求失败',
    }
  } finally {
    probeModal.value.loading = false
  }
}

// ---- Roles ----

function openCreateRole() {
  roleModal.value = {
    visible: true,
    editingId: null,
    name: '',
    displayName: '',
    description: '',
    enabled: true,
    saving: false,
    error: '',
  }
}

function openEditRole(role: McpRoleAdmin) {
  roleModal.value = {
    visible: true,
    editingId: role.id,
    name: role.name,
    displayName: role.displayName,
    description: role.description || '',
    enabled: role.enabled,
    saving: false,
    error: '',
  }
}

function closeRoleModal() {
  roleModal.value.visible = false
  roleModal.value.error = ''
}

async function submitRoleModal() {
  roleModal.value.error = ''
  const isEdit = Boolean(roleModal.value.editingId)
  if (!isEdit && !isValidMcpRoleName(roleModal.value.name)) {
    roleModal.value.error = '角色标识必须为小写字母、数字、下划线或短横线，以字母或数字开头且不超过 64 字符'
    return
  }
  if (!roleModal.value.displayName.trim()) {
    roleModal.value.error = '请输入角色显示名'
    return
  }
  roleModal.value.saving = true
  error.value = ''
  notice.value = ''
  try {
    const payload = {
      name: roleModal.value.name.trim(),
      displayName: roleModal.value.displayName.trim(),
      description: roleModal.value.description.trim(),
      enabled: roleModal.value.enabled,
    }
    if (isEdit && roleModal.value.editingId) {
      await updateMcpRole(roleModal.value.editingId, payload)
      notice.value = 'MCP 角色已更新。'
    } else {
      await createMcpRole(payload)
      notice.value = 'MCP 角色已创建。'
    }
    closeRoleModal()
    await loadAll()
  } catch (err) {
    roleModal.value.error = err instanceof Error ? err.message : '保存 MCP 角色失败，请重试。'
  } finally {
    roleModal.value.saving = false
  }
}

async function handleDeleteRole(role: McpRoleAdmin) {
  if (!window.confirm(t('删除角色「{name}」将同时移除该角色与服务及员工的绑定关系，确认删除？', { name: role.displayName }))) {
    return
  }
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await deleteMcpRole(role.id)
    notice.value = 'MCP 角色已删除。'
    await loadAll()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '删除 MCP 角色失败，请重试。'
  } finally {
    busy.value = false
  }
}

// ---- Assign Servers to Role ----

function openRoleServersModal(role: McpRoleAdmin) {
  roleServersModal.value = {
    visible: true,
    role,
    selectedIds: [...role.serverIds],
    saving: false,
    error: '',
  }
}

function closeRoleServersModal() {
  roleServersModal.value.visible = false
  roleServersModal.value.error = ''
}

async function submitRoleServers() {
  if (!roleServersModal.value.role) return
  roleServersModal.value.saving = true
  roleServersModal.value.error = ''
  notice.value = ''
  try {
    await replaceMcpRoleServers(roleServersModal.value.role.id, roleServersModal.value.selectedIds)
    notice.value = '角色 MCP 服务分配已保存。'
    closeRoleServersModal()
    await loadAll()
  } catch (err) {
    roleServersModal.value.error = err instanceof Error ? err.message : '保存角色服务分配失败，请重试。'
  } finally {
    roleServersModal.value.saving = false
  }
}

// ---- Assign Users to Role ----

async function openRoleUsersModal(role: McpRoleAdmin) {
  roleUsersModal.value = {
    visible: true,
    role,
    query: '',
    manualInput: '',
    users: [],
    selectedUsernames: [...role.usernames],
    loading: true,
    saving: false,
    error: '',
  }
  try {
    const [assigned, directory] = await Promise.all([fetchMcpRoleUsers(role.id), searchMcpUsers('', 100)])
    roleUsersModal.value.selectedUsernames = [...(assigned.usernames || [])]
    roleUsersModal.value.users = directory || []
  } catch (err) {
    roleUsersModal.value.error = err instanceof Error ? err.message : '加载员工列表失败，请重试。'
  } finally {
    roleUsersModal.value.loading = false
  }
}

function closeRoleUsersModal() {
  roleUsersModal.value.visible = false
  roleUsersModal.value.error = ''
}

async function loadDirectoryUsers() {
  roleUsersModal.value.loading = true
  roleUsersModal.value.error = ''
  try {
    roleUsersModal.value.users = await searchMcpUsers(roleUsersModal.value.query, 100)
  } catch (err) {
    roleUsersModal.value.error = err instanceof Error ? err.message : '查询员工失败，请重试。'
  } finally {
    roleUsersModal.value.loading = false
  }
}

function selectAllFilteredUsers(selectAll: boolean) {
  roleUsersModal.value.selectedUsernames = mergeFilteredUserSelection(
    roleUsersModal.value.selectedUsernames,
    roleUsersModal.value.users.map((u) => u.username),
    selectAll,
  )
}

function addManualUsernames() {
  const parsed = parseManualUsernames(roleUsersModal.value.manualInput)
  if (!parsed.length) return
  const merged = new Set(roleUsersModal.value.selectedUsernames)
  for (const name of parsed) {
    merged.add(name)
  }
  roleUsersModal.value.selectedUsernames = Array.from(merged).sort()
  roleUsersModal.value.manualInput = ''
}

function removeSelectedUsername(username: string) {
  roleUsersModal.value.selectedUsernames = roleUsersModal.value.selectedUsernames.filter((u) => u !== username)
}

async function submitRoleUsers() {
  if (!roleUsersModal.value.role) return
  roleUsersModal.value.saving = true
  roleUsersModal.value.error = ''
  notice.value = ''
  try {
    await replaceMcpRoleUsers(roleUsersModal.value.role.id, roleUsersModal.value.selectedUsernames)
    notice.value = '角色员工分配已保存。'
    closeRoleUsersModal()
    await loadAll()
  } catch (err) {
    roleUsersModal.value.error = err instanceof Error ? err.message : '保存角色员工分配失败，请重试。'
  } finally {
    roleUsersModal.value.saving = false
  }
}

onMounted(() => {
  void loadAll()
})
</script>

<style scoped>
.mcp-cutover-card {
  padding: 18px 20px;
  border-color: var(--adm-border);
  transition: border-color 0.15s ease, background 0.15s ease;
}

.mcp-cutover-card.active {
  border-color: var(--adm-success-border);
  background: linear-gradient(135deg, #ffffff 0%, #f0fdf4 100%);
}

.mcp-cutover-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
}

.mcp-cutover-copy {
  min-width: 0;
}

.mcp-cutover-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.mcp-cutover-title-row strong {
  font-size: 15px;
  font-weight: 680;
  color: var(--adm-ink);
}

.mcp-cutover-hint {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.55;
  color: var(--adm-ink-2);
}

.mcp-switch-wrap {
  position: relative;
  display: inline-flex;
  align-items: center;
  flex-shrink: 0;
  cursor: pointer;
}

.mcp-switch-wrap input {
  position: absolute;
  opacity: 0;
  width: 0;
  height: 0;
}

.mcp-switch-track {
  width: 46px;
  height: 26px;
  border-radius: 999px;
  background: #cbd5e1;
  position: relative;
  transition: background 0.16s ease;
}

.mcp-switch-track::after {
  content: '';
  position: absolute;
  top: 3px;
  left: 3px;
  width: 20px;
  height: 20px;
  border-radius: 999px;
  background: #ffffff;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.2);
  transition: transform 0.16s ease;
}

.mcp-switch-wrap input:checked + .mcp-switch-track {
  background: #059669;
}

.mcp-switch-wrap input:checked + .mcp-switch-track::after {
  transform: translateX(20px);
}

.mcp-switch-wrap input:disabled + .mcp-switch-track {
  opacity: 0.5;
  cursor: not-allowed;
}

.mcp-tabs-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.mcp-tab-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--adm-surface-subtle);
  font-size: 11px;
  color: var(--adm-ink-3);
}

.mcp-empty-btn {
  margin-top: 8px;
}

.mcp-row-disabled td {
  opacity: 0.65;
}

.mcp-code-pill {
  font-family: var(--font-mono);
  font-size: 12px;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--adm-surface-subtle);
  color: var(--adm-ink-2);
}

.mcp-cell-title {
  font-weight: 620;
  color: var(--adm-ink);
}

.mcp-cell-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--adm-ink-3);
}

.mcp-endpoint-text {
  display: inline-block;
  max-width: 300px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: var(--font-mono);
  font-size: 12px;
  color: var(--adm-ink-2);
}

.mcp-key-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 4px;
}

.mcp-mini-chip {
  font-family: var(--font-mono);
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--adm-surface-subtle);
  color: var(--adm-ink-3);
}

.mcp-inline-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--adm-ink-2);
  cursor: pointer;
}

.mcp-row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.mcp-modal-mask {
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

.mcp-modal {
  width: 100%;
  max-width: 580px;
  max-height: 90vh;
  display: flex;
  flex-direction: column;
  background: var(--adm-surface);
  border: 1px solid var(--adm-border);
  border-radius: 14px;
  box-shadow: 0 20px 50px rgba(15, 23, 42, 0.22);
  overflow: hidden;
}

.mcp-modal-lg {
  max-width: 720px;
}

.mcp-modal-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.mcp-modal-head h3 {
  margin: 0;
  font-size: 15.5px;
  font-weight: 680;
}

.mcp-modal-sub {
  margin: 3px 0 0;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.mcp-modal-body {
  padding: 18px 20px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.mcp-modal-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 14px 20px;
  border-top: 1px solid var(--adm-border-subtle);
  background: #fcfdff;
}

.mcp-hint {
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.mcp-split-alert {
  padding: 10px 12px;
}

.mcp-subbox {
  border: 1px solid var(--adm-border);
  border-radius: 10px;
  padding: 12px 14px;
  background: #fafcff;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.mcp-subbox-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.mcp-subbox-head strong {
  font-size: 13px;
  font-weight: 640;
  color: var(--adm-ink);
}

.mcp-subbox-head p {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--adm-ink-3);
}

.mcp-subbox-empty {
  font-size: 12.5px;
  color: var(--adm-ink-3);
  padding: 6px 0;
}

.mcp-kv-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.4fr) auto;
  gap: 8px;
  align-items: center;
}

.mcp-binding-row {
  grid-template-columns: 110px minmax(0, 1fr) 130px auto;
}

.mcp-check-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--adm-ink);
  cursor: pointer;
}

.mcp-probe-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.mcp-tools-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 360px;
  overflow-y: auto;
  border: 1px solid var(--adm-border-subtle);
  border-radius: 10px;
  padding: 10px 12px;
  background: #fcfdff;
}

.mcp-tool-item {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.mcp-tool-item:last-child {
  padding-bottom: 0;
  border-bottom: 0;
}

.mcp-tool-name {
  font-family: var(--font-mono);
  font-size: 12.5px;
  font-weight: 650;
  color: var(--adm-ink);
}

.mcp-tool-desc {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--adm-ink-2);
  line-height: 1.45;
}

.mcp-checklist {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 380px;
  overflow-y: auto;
}

.mcp-checklist-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--adm-border-subtle);
  border-radius: 8px;
  background: var(--adm-surface);
  cursor: pointer;
}

.mcp-checklist-item:hover {
  background: var(--adm-surface-hover);
}

.mcp-checklist-copy {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.mcp-checklist-copy small {
  font-family: var(--font-mono);
  font-size: 11.5px;
  color: var(--adm-ink-3);
}

.mcp-checklist-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
}

.mcp-user-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.mcp-user-search {
  max-width: none;
  flex: 1 1 220px;
}

.mcp-user-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 260px;
  overflow-y: auto;
  padding: 2px;
}

.mcp-manual-row {
  display: flex;
  gap: 8px;
}

.mcp-manual-row input {
  flex: 1;
}

.mcp-selected-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 110px;
  overflow-y: auto;
}

.mcp-user-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid var(--adm-primary-border);
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
  font-size: 12px;
}

.mcp-user-chip button {
  border: 0;
  background: transparent;
  color: inherit;
  display: inline-flex;
  align-items: center;
  padding: 0;
  cursor: pointer;
}

@media (max-width: 720px) {
  .mcp-cutover-row {
    flex-direction: column;
    align-items: flex-start;
  }
  .mcp-kv-row,
  .mcp-binding-row {
    grid-template-columns: 1fr;
  }
}
</style>
