<template>
  <section class="adm-page">
    <header class="adm-page-head">
      <div class="adm-page-head-copy">
        <div class="adm-page-title-row">
          <h1 class="adm-page-title">{{ t('客户端版本') }}</h1>
        </div>
        <p class="adm-page-desc">
          {{ t('管理 TP Cowork 客户端安装包，支持灰度验证与全员发布。') }}
        </p>
      </div>
      <div class="adm-page-actions">
        <button type="button" class="adm-btn" :disabled="loading || busy" @click="loadReleases">
          <RefreshCw :size="14" :class="{ 'adm-spin': loading }" />
          <span>{{ t('重新读取') }}</span>
        </button>
        <button type="button" class="adm-btn adm-btn-primary" :disabled="busy" @click="openUploadModal">
          <Upload :size="14" />
          <span>{{ t('发布新版本') }}</span>
        </button>
      </div>
    </header>

    <div v-if="error" class="adm-alert error" role="alert">
      <span>{{ t(error) }}</span>
    </div>
    <div v-else-if="notice" class="adm-alert success" role="status">
      <span>{{ notice }}</span>
    </div>

    <div class="adm-card">
      <div class="adm-toolbar rel-toolbar">
        <div class="adm-segmented" role="tablist" :aria-label="t('按平台筛选')">
          <button
            v-for="tab in platformTabs"
            :key="tab.value"
            type="button"
            role="tab"
            :aria-selected="platformFilter === tab.value"
            :class="{ active: platformFilter === tab.value }"
            @click="selectPlatform(tab.value)"
          >
            {{ tab.value === 'windows' ? 'Windows' : t(tab.label) }}
          </button>
        </div>
        <span class="rel-retention-note">
          {{ t('每个平台架构自动保留最近 5 个版本') }}
        </span>
      </div>

      <div v-if="loading && releases.length === 0" class="adm-empty" role="status">
        <RefreshCw :size="20" class="adm-spin" />
        <span>{{ t('正在加载版本列表…') }}</span>
      </div>

      <div v-else-if="releases.length === 0" class="adm-empty">
        <span class="adm-empty-icon"><Package :size="22" /></span>
        <p>{{ t('暂无客户端版本') }}</p>
        <span>{{ t('上传 Windows (.exe) 或麒麟 Linux (.deb) 安装包即可开始灰度或全员发布。') }}</span>
        <button type="button" class="adm-btn adm-btn-primary rel-empty-btn" @click="openUploadModal">
          <Upload :size="14" />
          <span>{{ t('发布新版本') }}</span>
        </button>
      </div>

      <div v-else class="adm-table-wrap">
        <table class="adm-table">
          <thead>
            <tr>
              <th>{{ t('版本号') }}</th>
              <th>{{ t('平台 / 架构') }}</th>
              <th>{{ t('安装包大小') }}</th>
              <th>{{ t('状态') }}</th>
              <th>{{ t('发布时间') }}</th>
              <th class="adm-action-cell">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in releases" :key="item.id">
              <td class="rel-version-cell">
                <div class="adm-cell-title adm-mono">{{ item.version }}</div>
                <div class="adm-cell-sub rel-file-sub" :title="item.fileName">{{ item.fileName }}</div>
              </td>
              <td class="adm-nowrap">
                <span class="rel-target-label">{{ formatTarget(item.platform, item.arch) }}</span>
              </td>
              <td class="adm-nowrap rel-size-cell">
                {{ formatInstallerSize(item.fileSize) }}
              </td>
              <td class="adm-nowrap">
                <span class="adm-badge" :class="statusBadgeClass(item.status)">
                  <span v-if="item.status === 'published' || item.status === 'gray'" class="adm-dot" aria-hidden="true" />
                  <span>{{ formatStatusLabel(item) }}</span>
                </span>
              </td>
              <td class="adm-nowrap rel-time-cell">
                {{ item.publishedAt ? formatDateTime(item.publishedAt) : '—' }}
              </td>
              <td class="adm-action-cell">
                <div class="adm-row-actions">
                  <template v-if="item.status === 'draft'">
                    <button type="button" class="adm-btn adm-btn-sm" :disabled="busy" @click="openGrayModal(item)">
                      {{ t('灰度发布') }}
                    </button>
                    <button
                      type="button"
                      class="adm-btn adm-btn-sm adm-btn-success"
                      :disabled="busy"
                      @click="openConfirm('publishAll', item)"
                    >
                      {{ t('全员发布') }}
                    </button>
                    <AdminPopover :name="item.version" :disabled="busy">
                      <button type="button" :disabled="busy" @click="openEditModal(item)">
                        <Pencil :size="14" />{{ t('编辑') }}
                      </button>
                      <button type="button" class="adm-danger-action" :disabled="busy" @click="openConfirm('delete', item)">
                        <Trash2 :size="14" />{{ t('删除') }}
                      </button>
                    </AdminPopover>
                  </template>

                  <template v-else-if="item.status === 'gray'">
                    <button type="button" class="adm-btn adm-btn-sm" :disabled="busy" @click="openGrayModal(item)">
                      {{ t('灰度名单') }}
                    </button>
                    <button
                      type="button"
                      class="adm-btn adm-btn-sm adm-btn-success"
                      :disabled="busy"
                      @click="openConfirm('publishAll', item)"
                    >
                      {{ t('全员发布') }}
                    </button>
                    <AdminPopover :name="item.version" :disabled="busy">
                      <button type="button" :disabled="busy" @click="openEditModal(item)">
                        <Pencil :size="14" />{{ t('编辑') }}
                      </button>
                      <button type="button" class="adm-danger-action" :disabled="busy" @click="openConfirm('withdraw', item)">
                        <RotateCcw :size="14" />{{ t('撤回') }}
                      </button>
                    </AdminPopover>
                  </template>

                  <template v-else-if="item.status === 'published'">
                    <button type="button" class="adm-btn adm-btn-sm" :disabled="busy" @click="openEditModal(item)">
                      {{ t('编辑') }}
                    </button>
                    <button
                      type="button"
                      class="adm-btn adm-btn-sm adm-btn-danger-soft"
                      :disabled="busy"
                      @click="openConfirm('withdraw', item)"
                    >
                      {{ t('撤回') }}
                    </button>
                  </template>

                  <template v-else>
                    <button type="button" class="adm-btn adm-btn-sm" :disabled="busy" @click="openGrayModal(item)">
                      {{ t('灰度发布') }}
                    </button>
                    <button
                      type="button"
                      class="adm-btn adm-btn-sm adm-btn-success"
                      :disabled="busy"
                      @click="openConfirm('publishAll', item)"
                    >
                      {{ t('全员发布') }}
                    </button>
                    <AdminPopover :name="item.version" :disabled="busy">
                      <button type="button" :disabled="busy" @click="openEditModal(item)">
                        <Pencil :size="14" />{{ t('编辑') }}
                      </button>
                      <button type="button" class="adm-danger-action" :disabled="busy" @click="openConfirm('delete', item)">
                        <Trash2 :size="14" />{{ t('删除') }}
                      </button>
                    </AdminPopover>
                  </template>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <AdminPager
        v-if="total > 0"
        :page="page"
        :total="total"
        :total-pages="totalPages"
        :page-size="pageSize"
        :busy="loading"
        @page="goPage"
        @size="changePageSize"
      />
    </div>

    <!-- Modal 1: Drag-and-drop Chunked Upload -->
    <div
      v-if="uploadModal.visible"
      class="adm-modal-mask"
      @click.self="closeUploadModal"
      @keydown.esc="closeUploadModal"
    >
      <form class="adm-modal adm-modal-lg" role="dialog" aria-modal="true" @submit.prevent="handleUploadSubmit">
        <div class="adm-modal-head">
          <h3>{{ t('发布新版本') }}</h3>
          <button
            type="button"
            class="adm-drawer-close"
            :aria-label="t('关闭')"
            :disabled="uploadModal.uploading"
            @click="closeUploadModal"
          >
            <X :size="17" />
          </button>
        </div>

        <div class="adm-modal-body">
          <div v-if="uploadModal.error" class="adm-alert error" role="alert">
            <span>{{ t(uploadModal.error) }}</span>
          </div>

          <input
            ref="fileInputRef"
            type="file"
            class="rel-hidden-input"
            accept=".exe,.deb,.dmg,.zip"
            :disabled="uploadModal.uploading"
            @change="handleFileInputChange"
          />

          <div
            class="rel-dropzone"
            :class="{ dragging: uploadModal.dragging, 'has-file': Boolean(uploadModal.file), disabled: uploadModal.uploading }"
            @dragenter.prevent="onDragEnter"
            @dragover.prevent="onDragOver"
            @dragleave.prevent="onDragLeave"
            @drop.prevent="onDropFile"
            @click="!uploadModal.uploading && triggerFilePicker()"
          >
            <template v-if="!uploadModal.file">
              <span class="rel-dropzone-icon"><FileUp :size="22" /></span>
              <strong>{{ t('拖拽 .exe / .deb 安装包到此处，或点击选择文件') }}</strong>
              <span>{{ t('支持 Windows (.exe)、麒麟 Linux (.deb)，按 5 MB 分片上传，单个不超过 1 GB') }}</span>
            </template>
            <template v-else>
              <div class="rel-selected-file" @click.stop>
                <div class="rel-selected-file-info">
                  <span class="rel-file-icon"><Package :size="18" /></span>
                  <div class="rel-selected-file-copy">
                    <strong class="rel-selected-file-name" :title="uploadModal.file.name">{{ uploadModal.file.name }}</strong>
                    <small>{{ formatInstallerSize(uploadModal.file.size) }}</small>
                  </div>
                </div>
                <button
                  type="button"
                  class="adm-btn adm-btn-sm"
                  :disabled="uploadModal.uploading"
                  @click="triggerFilePicker"
                >
                  {{ t('重新选择') }}
                </button>
              </div>
            </template>
          </div>

          <div class="adm-field-row">
            <label class="adm-field">
              <span>{{ t('目标平台') }}</span>
              <select
                v-model="uploadModal.platform"
                class="adm-select"
                :disabled="uploadModal.uploading || Boolean(uploadModal.uploadId)"
              >
                <option value="windows">Windows (.exe)</option>
                <option value="linux">{{ t('麒麟 Linux (.deb)') }}</option>
                <option value="macos">macOS (.dmg / .zip)</option>
              </select>
            </label>
            <label class="adm-field">
              <span>{{ t('系统架构') }}</span>
              <select
                v-model="uploadModal.arch"
                class="adm-select"
                :disabled="uploadModal.uploading || Boolean(uploadModal.uploadId)"
              >
                <option value="x64">x64</option>
                <option value="arm64">arm64</option>
              </select>
            </label>
          </div>

          <label class="adm-field">
            <span>{{ t('版本号') }}</span>
            <input
              v-model.trim="uploadModal.version"
              class="adm-input adm-mono"
              maxlength="64"
              placeholder="0.1.0-rc.85"
              :disabled="uploadModal.uploading"
              required
            />
            <small class="adm-hint">{{ t('遵循 SemVer 规范（如 0.1.0-rc.85 或 1.0.0），上传后默认创建为草稿状态') }}</small>
          </label>

          <label class="adm-field">
            <span>{{ t('发行说明') }}</span>
            <textarea
              v-model="uploadModal.releaseNotes"
              class="adm-textarea"
              rows="4"
              maxlength="20000"
              :disabled="uploadModal.uploading"
              :placeholder="t('简要描述本版本的新增功能或问题修复（选填）')"
            />
          </label>

          <div v-if="uploadModal.progressVisible" class="rel-progress-box" role="status">
            <div class="rel-progress-head">
              <strong>{{ t(uploadModal.stageLabel) }}</strong>
              <span class="adm-mono">{{ uploadModal.percent }}%</span>
            </div>
            <div class="rel-progress-track">
              <div class="rel-progress-fill" :style="{ width: `${uploadModal.percent}%` }" />
            </div>
            <div class="rel-progress-meta">
              <span>
                {{
                  t('已完成 {done} / {total} 片', {
                    done: uploadModal.uploadedChunks,
                    total: uploadModal.totalChunks,
                  })
                }}
              </span>
              <span>
                {{ formatInstallerSize(uploadModal.uploadedBytes) }} / {{ formatInstallerSize(uploadModal.totalBytes) }}
              </span>
            </div>
          </div>
        </div>

        <div class="adm-modal-foot">
          <button
            type="button"
            class="adm-btn adm-btn-sm"
            :disabled="uploadModal.uploading"
            @click="closeUploadModal"
          >
            {{ t('取消') }}
          </button>
          <button
            v-if="uploadModal.canRetryChunks && !uploadModal.uploading"
            type="button"
            class="adm-btn adm-btn-sm adm-btn-primary"
            @click="handleUploadSubmit"
          >
            <RefreshCw :size="13" />
            <span>{{ t('重试失败分片') }}</span>
          </button>
          <button
            v-else
            type="submit"
            class="adm-btn adm-btn-sm adm-btn-primary"
            :disabled="uploadModal.uploading || !uploadModal.file"
          >
            <RefreshCw v-if="uploadModal.uploading" :size="13" class="adm-spin" />
            <Upload v-else :size="13" />
            <span>{{ t(uploadSubmitLabel) }}</span>
          </button>
        </div>
      </form>
    </div>

    <!-- Modal 2: Gray Release User Picker (Server-side Paginated & Searchable) -->
    <div
      v-if="grayModal.visible"
      class="adm-modal-mask"
      @click.self="closeGrayModal"
      @keydown.esc="closeGrayModal"
    >
      <div class="adm-modal rel-modal-users" role="dialog" aria-modal="true" :aria-label="t('灰度发布')">
        <div class="adm-modal-head">
          <div>
            <h3>{{ t(grayModal.release?.status === 'gray' ? '管理灰度名单' : '灰度发布') }}</h3>
            <p v-if="grayModal.release" class="rel-modal-sub">
              <code class="adm-mono">{{ grayModal.release.version }}</code> · {{ formatTarget(grayModal.release.platform, grayModal.release.arch) }}
            </p>
          </div>
          <button
            type="button"
            class="adm-drawer-close"
            :aria-label="t('关闭')"
            :disabled="grayModal.saving"
            @click="closeGrayModal"
          >
            <X :size="17" />
          </button>
        </div>

        <div v-if="grayModal.error" class="rel-modal-alert-wrap">
          <div class="adm-alert error" role="alert">
            <span>{{ t(grayModal.error) }}</span>
          </div>
        </div>

        <div class="rel-users-toolbar">
          <label class="adm-search rel-users-search">
            <Search :size="14" />
            <input
              v-model="grayModal.query"
              type="text"
              maxlength="200"
              :placeholder="t('按姓名、账号或部门搜索')"
              :aria-label="t('按姓名、账号或部门搜索')"
              @input="scheduleUserSearch"
              @keydown.enter.prevent="triggerUserSearchNow"
            />
            <button
              v-if="grayModal.query"
              type="button"
              class="rel-search-clear"
              :aria-label="t('清空')"
              @click="clearUserSearch"
            >
              <X :size="13" />
            </button>
          </label>
          <div class="rel-selected-counter">
            <strong>{{ t('已选 {count} 人', { count: grayModal.selectedIds.length }) }}</strong>
            <button
              v-if="grayModal.selectedIds.length > 0"
              type="button"
              class="adm-link-btn"
              :disabled="grayModal.saving"
              @click="clearGraySelection"
            >
              {{ t('清空已选') }}
            </button>
          </div>
        </div>

        <div v-if="selectedGrayUserList.length > 0" class="rel-selected-chips">
          <span v-for="user in selectedGrayUserList" :key="user.id" class="rel-user-chip">
            <span>{{ user.displayName || user.username }}</span>
            <code class="adm-mono">{{ user.username }}</code>
            <button
              type="button"
              class="rel-chip-remove"
              :aria-label="t('移除')"
              :disabled="grayModal.saving"
              @click="removeSelectedGrayUser(user.id)"
            >
              <X :size="12" />
            </button>
          </span>
        </div>

        <div class="rel-users-table-wrap">
          <div v-if="grayModal.loading && grayModal.items.length === 0" class="rel-users-empty" role="status">
            <RefreshCw :size="18" class="adm-spin" />
            <span>{{ t('正在加载用户列表…') }}</span>
          </div>
          <div v-else-if="grayModal.items.length === 0" class="rel-users-empty">
            <Users :size="20" />
            <span>{{ grayModal.query.trim() ? t('未找到匹配的用户') : t('暂无用户记录') }}</span>
          </div>
          <table v-else class="adm-table adm-table-compact rel-users-table">
            <thead>
              <tr>
                <th class="rel-col-check">
                  <input
                    type="checkbox"
                    :checked="grayPageSelection.allSelected"
                    :indeterminate.prop="grayPageSelection.someSelected"
                    :disabled="grayPageSelection.selectableCount === 0 || grayModal.saving"
                    :aria-label="t('全选本页')"
                    @change="toggleGrayPageAll(($event.target as HTMLInputElement).checked)"
                  />
                </th>
                <th>{{ t('用户姓名') }}</th>
                <th>{{ t('账号') }}</th>
                <th>{{ t('部门') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="user in grayModal.items"
                :key="user.id"
                class="rel-user-row"
                :class="{ selected: selectedGrayIdSet.has(user.id) }"
                @click="toggleGrayUser(user, !selectedGrayIdSet.has(user.id))"
              >
                <td class="rel-col-check" @click.stop>
                  <input
                    type="checkbox"
                    :checked="selectedGrayIdSet.has(user.id)"
                    :disabled="grayModal.saving"
                    :aria-label="user.displayName || user.username"
                    @change="toggleGrayUser(user, ($event.target as HTMLInputElement).checked)"
                  />
                </td>
                <td>
                  <div class="rel-user-name-cell">
                    <span>{{ user.displayName || user.username }}</span>
                    <span v-if="user.role === 'admin'" class="adm-badge adm-badge-info rel-role-tag">
                      {{ t('管理员') }}
                    </span>
                  </div>
                </td>
                <td><code class="adm-mono">{{ user.username }}</code></td>
                <td class="rel-user-dept">{{ user.department || '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <AdminPager
          users
          :page="grayModal.page"
          :total="grayModal.total"
          :total-pages="grayModal.totalPages"
          :page-size="grayModal.pageSize"
          :busy="grayModal.loading"
          @page="goGrayUserPage"
          @size="changeGrayUserPageSize"
        />

        <div class="adm-modal-foot rel-gray-foot">
          <span v-if="grayModal.selectedIds.length === 0" class="rel-foot-hint">
            {{ t('请至少选择 1 位测试用户') }}
          </span>
          <div class="rel-foot-actions">
            <button
              type="button"
              class="adm-btn adm-btn-sm"
              :disabled="grayModal.saving"
              @click="closeGrayModal"
            >
              {{ t('取消') }}
            </button>
            <button
              type="button"
              class="adm-btn adm-btn-sm adm-btn-primary"
              :disabled="grayModal.saving || grayModal.selectedIds.length === 0"
              @click="submitGrayModal"
            >
              {{
                t(
                  grayModal.saving
                    ? '正在保存…'
                    : grayModal.release?.status === 'gray'
                      ? '保存灰度名单'
                      : '确认灰度发布',
                )
              }}
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- Modal 3: Edit Release Notes & Inspect Checksum -->
    <div
      v-if="editModal.visible"
      class="adm-modal-mask"
      @click.self="closeEditModal"
      @keydown.esc="closeEditModal"
    >
      <form class="adm-modal" role="dialog" aria-modal="true" @submit.prevent="submitEditModal">
        <div class="adm-modal-head">
          <div>
            <h3>{{ t('编辑版本信息') }}</h3>
            <p v-if="editModal.release" class="rel-modal-sub">
              <code class="adm-mono">{{ editModal.release.version }}</code> · {{ formatTarget(editModal.release.platform, editModal.release.arch) }}
            </p>
          </div>
          <button
            type="button"
            class="adm-drawer-close"
            :aria-label="t('关闭')"
            :disabled="editModal.saving"
            @click="closeEditModal"
          >
            <X :size="17" />
          </button>
        </div>

        <div class="adm-modal-body">
          <div v-if="editModal.error" class="adm-alert error" role="alert">
            <span>{{ t(editModal.error) }}</span>
          </div>

          <div v-if="editModal.release" class="rel-meta-box">
            <div class="rel-meta-row">
              <span>{{ t('安装包文件') }}</span>
              <code class="adm-mono">{{ editModal.release.fileName }}</code>
            </div>
            <div class="rel-meta-row">
              <span>SHA-256</span>
              <div class="rel-sha-row">
                <code class="adm-mono rel-sha-text">{{ editModal.release.sha256 }}</code>
                <button type="button" class="adm-btn adm-btn-sm" @click="copySha256(editModal.release.sha256)">
                  <Check v-if="copiedSha" :size="13" />
                  <Copy v-else :size="13" />
                  <span>{{ t(copiedSha ? '已复制' : '复制') }}</span>
                </button>
              </div>
            </div>
          </div>

          <label class="adm-field">
            <span>{{ t('发行说明') }}</span>
            <textarea
              v-model="editModal.releaseNotes"
              class="adm-textarea"
              rows="5"
              maxlength="20000"
              :disabled="editModal.saving"
              :placeholder="t('简要描述本版本的新增功能或问题修复（选填）')"
            />
          </label>
        </div>

        <div class="adm-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" :disabled="editModal.saving" @click="closeEditModal">
            {{ t('取消') }}
          </button>
          <button type="submit" class="adm-btn adm-btn-sm adm-btn-primary" :disabled="editModal.saving">
            {{ t(editModal.saving ? '正在保存…' : '保存') }}
          </button>
        </div>
      </form>
    </div>

    <!-- Modal 4: Action Confirmation -->
    <div
      v-if="confirmModal.visible && confirmModal.release"
      class="adm-modal-mask"
      @click.self="closeConfirm"
      @keydown.esc="closeConfirm"
    >
      <div class="adm-modal adm-modal-sm" role="dialog" aria-modal="true">
        <div class="adm-modal-head">
          <h3>{{ t(confirmTitle) }}</h3>
          <button
            type="button"
            class="adm-drawer-close"
            :aria-label="t('关闭')"
            :disabled="confirmModal.submitting"
            @click="closeConfirm"
          >
            <X :size="17" />
          </button>
        </div>
        <div class="adm-modal-body">
          <p class="rel-confirm-copy">{{ confirmMessage }}</p>
        </div>
        <div class="adm-modal-foot">
          <button type="button" class="adm-btn adm-btn-sm" :disabled="confirmModal.submitting" @click="closeConfirm">
            {{ t('取消') }}
          </button>
          <button
            type="button"
            class="adm-btn adm-btn-sm"
            :class="confirmModal.action === 'publishAll' ? 'adm-btn-primary' : 'adm-btn-danger'"
            :disabled="confirmModal.submitting"
            @click="executeConfirm"
          >
            {{ t(confirmButtonText) }}
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  Check,
  Copy,
  FileUp,
  Package,
  Pencil,
  RefreshCw,
  RotateCcw,
  Search,
  Trash2,
  Upload,
  Users,
  X,
} from 'lucide-vue-next'
import AdminPager from '../../components/AdminPager.vue'
import AdminPopover from '../../components/AdminPopover.vue'
import { locale, t } from '../../lib/i18n'
import { getPageSelectionState, togglePageSelection } from '../../lib/mcp-admin'
import {
  completeClientReleaseUpload,
  deleteClientRelease,
  fetchClientReleaseDetail,
  fetchClientReleases,
  fetchClientReleaseUsers,
  formatInstallerSize,
  initClientReleaseUpload,
  isSupportedExtensionForPlatform,
  isValidClientReleaseSemver,
  parseInstallerFileMeta,
  platformDisplayName,
  publishClientRelease,
  updateClientRelease,
  uploadMissingChunks,
  withdrawClientRelease,
  type ClientArch,
  type ClientPlatform,
  type ClientReleaseGrayUser,
  type ClientReleaseItem,
  type ClientReleaseStatus,
} from '../../lib/client-releases'

const platformTabs = [
  { value: 'all', label: '全部' },
  { value: 'windows', label: 'Windows' },
  { value: 'linux', label: '麒麟 Linux' },
] as const

const platformFilter = ref<'all' | 'windows' | 'linux'>('all')
const releases = ref<ClientReleaseItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const totalPages = ref(1)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const copiedSha = ref(false)

let listAbort: AbortController | undefined
let userSearchAbort: AbortController | undefined
let userSearchTimer: ReturnType<typeof setTimeout> | undefined
let uploadAbort: AbortController | undefined
let copyTimer: ReturnType<typeof setTimeout> | undefined

const fileInputRef = ref<HTMLInputElement>()

const uploadModal = ref<{
  visible: boolean
  dragging: boolean
  file: File | null
  platform: ClientPlatform
  arch: ClientArch
  version: string
  releaseNotes: string
  uploadId: string | null
  chunkSize: number
  totalChunks: number
  completedChunks: Set<number>
  uploadedChunks: number
  uploadedBytes: number
  totalBytes: number
  percent: number
  progressVisible: boolean
  uploading: boolean
  canRetryChunks: boolean
  stageLabel: string
  error: string
}>({
  visible: false,
  dragging: false,
  file: null,
  platform: 'windows',
  arch: 'x64',
  version: '',
  releaseNotes: '',
  uploadId: null,
  chunkSize: 5242880,
  totalChunks: 0,
  completedChunks: new Set<number>(),
  uploadedChunks: 0,
  uploadedBytes: 0,
  totalBytes: 0,
  percent: 0,
  progressVisible: false,
  uploading: false,
  canRetryChunks: false,
  stageLabel: '正在上传分片…',
  error: '',
})

const grayModal = ref<{
  visible: boolean
  release: ClientReleaseItem | null
  query: string
  page: number
  pageSize: number
  total: number
  totalPages: number
  items: ClientReleaseGrayUser[]
  loading: boolean
  saving: boolean
  error: string
  selectedIds: string[]
  userCache: Record<string, ClientReleaseGrayUser>
}>({
  visible: false,
  release: null,
  query: '',
  page: 1,
  pageSize: 20,
  total: 0,
  totalPages: 1,
  items: [],
  loading: false,
  saving: false,
  error: '',
  selectedIds: [],
  userCache: {},
})

const editModal = ref<{
  visible: boolean
  release: ClientReleaseItem | null
  releaseNotes: string
  saving: boolean
  error: string
}>({
  visible: false,
  release: null,
  releaseNotes: '',
  saving: false,
  error: '',
})

const confirmModal = ref<{
  visible: boolean
  action: 'publishAll' | 'withdraw' | 'delete'
  release: ClientReleaseItem | null
  submitting: boolean
}>({
  visible: false,
  action: 'publishAll',
  release: null,
  submitting: false,
})

const selectedGrayIdSet = computed(() => new Set(grayModal.value.selectedIds))

const selectedGrayUserList = computed(() =>
  grayModal.value.selectedIds.map((id) => {
    const cached = grayModal.value.userCache[id]
    return cached ?? { id, username: id, displayName: '', department: '', role: 'user' }
  }),
)

const grayPageSelection = computed(() =>
  getPageSelectionState(
    grayModal.value.selectedIds,
    grayModal.value.items.map((u) => u.id),
  ),
)

const uploadSubmitLabel = computed(() => {
  if (uploadModal.value.uploading) return '正在上传…'
  if (uploadModal.value.uploadId && uploadModal.value.completedChunks.size === uploadModal.value.totalChunks && uploadModal.value.totalChunks > 0) {
    return '完成创建'
  }
  return '开始上传'
})

const confirmTitle = computed(() => {
  if (confirmModal.value.action === 'publishAll') return '确认全员发布'
  if (confirmModal.value.action === 'withdraw') return '确认撤回版本'
  return '确认删除版本'
})

const confirmButtonText = computed(() => {
  if (confirmModal.value.submitting) return '处理中…'
  if (confirmModal.value.action === 'publishAll') return '确认全员发布'
  if (confirmModal.value.action === 'withdraw') return '确认撤回'
  return '确认删除'
})

const confirmMessage = computed(() => {
  const item = confirmModal.value.release
  if (!item) return ''
  const target = formatTarget(item.platform, item.arch)
  if (confirmModal.value.action === 'publishAll') {
    return t('确定向所有 {target} 用户全员发布 {version}？同目标下原已发布版本将自动归档为历史版本。', {
      target,
      version: item.version,
    })
  }
  if (confirmModal.value.action === 'withdraw') {
    return t('确定撤回 {target} 版本 {version}？撤回后客户端将立即停止收到该版本更新推送。', {
      target,
      version: item.version,
    })
  }
  return t('确定删除 {target} 版本 {version}？关联的磁盘安装包文件也将一并删除且无法恢复。', {
    target,
    version: item.version,
  })
})

function formatTarget(platform: ClientPlatform, arch: ClientArch): string {
  const label = platform === 'linux' ? t('麒麟 Linux') : platformDisplayName(platform)
  return `${label} · ${arch}`
}

function statusBadgeClass(status: ClientReleaseStatus): string {
  if (status === 'published') return 'adm-badge-success'
  if (status === 'gray') return 'adm-badge-warn'
  if (status === 'withdrawn') return 'adm-badge-danger'
  return ''
}

function formatStatusLabel(item: ClientReleaseItem): string {
  if (item.status === 'draft') return t('草稿')
  if (item.status === 'gray') return t('灰度中（{count}人）', { count: item.grayUserCount })
  if (item.status === 'published') return t('已发布')
  if (item.status === 'archived') return t('历史版本')
  return t('已撤回')
}

function formatDateTime(ts: number): string {
  return new Date(ts).toLocaleString(locale.value, {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  })
}

async function loadReleases() {
  listAbort?.abort()
  const active = (listAbort = new AbortController())
  loading.value = true
  error.value = ''
  try {
    const res = await fetchClientReleases(
      {
        platform: platformFilter.value === 'all' ? undefined : platformFilter.value,
        page: page.value,
        size: pageSize.value,
      },
      active.signal,
    )
    if (active.signal.aborted) return
    releases.value = res.items
    total.value = res.total
    page.value = res.page
    totalPages.value = Math.max(1, res.totalPages)
  } catch (err) {
    if (!active.signal.aborted) {
      error.value = err instanceof Error ? err.message : '加载版本列表失败，请重试。'
    }
  } finally {
    if (!active.signal.aborted) loading.value = false
  }
}

function selectPlatform(next: 'all' | 'windows' | 'linux') {
  if (platformFilter.value === next) return
  platformFilter.value = next
  page.value = 1
  void loadReleases()
}

function goPage(nextPage: number) {
  page.value = nextPage
  void loadReleases()
}

function changePageSize(nextSize: number) {
  pageSize.value = nextSize
  page.value = 1
  void loadReleases()
}

function resetUploadSession() {
  uploadModal.value.uploadId = null
  uploadModal.value.totalChunks = 0
  uploadModal.value.completedChunks = new Set<number>()
  uploadModal.value.uploadedChunks = 0
  uploadModal.value.uploadedBytes = 0
  uploadModal.value.totalBytes = 0
  uploadModal.value.percent = 0
  uploadModal.value.progressVisible = false
  uploadModal.value.canRetryChunks = false
  uploadModal.value.error = ''
}

function openUploadModal() {
  notice.value = ''
  error.value = ''
  uploadModal.value = {
    visible: true,
    dragging: false,
    file: null,
    platform: platformFilter.value === 'linux' ? 'linux' : 'windows',
    arch: 'x64',
    version: '',
    releaseNotes: '',
    uploadId: null,
    chunkSize: 5242880,
    totalChunks: 0,
    completedChunks: new Set<number>(),
    uploadedChunks: 0,
    uploadedBytes: 0,
    totalBytes: 0,
    percent: 0,
    progressVisible: false,
    uploading: false,
    canRetryChunks: false,
    stageLabel: '正在上传分片…',
    error: '',
  }
}

function closeUploadModal() {
  if (uploadModal.value.uploading) return
  uploadModal.value.visible = false
}

function triggerFilePicker() {
  if (!fileInputRef.value) return
  fileInputRef.value.value = ''
  fileInputRef.value.click()
}

function applyPickedFile(file: File | null) {
  if (!file) return
  resetUploadSession()
  const meta = parseInstallerFileMeta(file.name)
  if (!meta.platform) {
    uploadModal.value.file = null
    uploadModal.value.error = '仅支持上传 .exe、.deb、.dmg 或 .zip 格式的安装包'
    return
  }
  uploadModal.value.file = file
  uploadModal.value.platform = meta.platform
  uploadModal.value.arch = meta.arch
  if (meta.version) {
    uploadModal.value.version = meta.version
  }
}

function handleFileInputChange(event: Event) {
  const input = event.target as HTMLInputElement
  applyPickedFile(input.files?.[0] ?? null)
}

function onDragEnter() {
  if (!uploadModal.value.uploading) uploadModal.value.dragging = true
}

function onDragOver() {
  if (!uploadModal.value.uploading) uploadModal.value.dragging = true
}

function onDragLeave() {
  uploadModal.value.dragging = false
}

function onDropFile(event: DragEvent) {
  uploadModal.value.dragging = false
  if (uploadModal.value.uploading) return
  applyPickedFile(event.dataTransfer?.files?.[0] ?? null)
}

async function handleUploadSubmit() {
  const modal = uploadModal.value
  if (modal.uploading) return
  if (!modal.file) {
    modal.error = '请先选择需要上传的安装包文件'
    return
  }
  if (!isSupportedExtensionForPlatform(modal.file.name, modal.platform)) {
    modal.error = '安装包扩展名与所选平台不匹配'
    return
  }
  if (!isValidClientReleaseSemver(modal.version)) {
    modal.error = '版本号格式必须符合 SemVer 规范，例如 0.1.0-rc.85 或 1.0.0'
    return
  }

  modal.error = ''
  modal.uploading = true
  modal.canRetryChunks = false
  modal.progressVisible = true
  uploadAbort?.abort()
  const activeAbort = (uploadAbort = new AbortController())

  try {
    if (!modal.uploadId) {
      modal.stageLabel = '正在初始化上传…'
      const init = await initClientReleaseUpload({
        platform: modal.platform,
        arch: modal.arch,
        fileName: modal.file.name,
        fileSize: modal.file.size,
      })
      modal.uploadId = init.uploadId
      modal.chunkSize = init.chunkSize
      modal.totalChunks = init.totalChunks
      modal.totalBytes = init.fileSize
      modal.completedChunks = new Set<number>()
    }

    if (modal.completedChunks.size < modal.totalChunks) {
      modal.stageLabel = '正在上传分片…'
      try {
        await uploadMissingChunks({
          file: modal.file,
          uploadId: modal.uploadId,
          chunkSize: modal.chunkSize,
          totalChunks: modal.totalChunks,
          completedIndices: modal.completedChunks,
          signal: activeAbort.signal,
          onProgress: (p) => {
            modal.uploadedChunks = p.uploadedChunks
            modal.totalChunks = p.totalChunks
            modal.uploadedBytes = p.uploadedBytes
            modal.totalBytes = p.totalBytes
            modal.percent = p.percent
          },
        })
      } catch (chunkErr) {
        modal.canRetryChunks = true
        throw chunkErr
      }
    }

    modal.stageLabel = '正在校验并合并安装包…'
    const created = await completeClientReleaseUpload(modal.uploadId, {
      version: modal.version.trim(),
      releaseNotes: modal.releaseNotes.trim(),
      totalChunks: modal.totalChunks,
    })

    modal.visible = false
    notice.value = t('版本 {version} 已上传并保存为草稿。', { version: created.version })
    page.value = 1
    await loadReleases()
  } catch (err) {
    if (!activeAbort.signal.aborted) {
      modal.error = err instanceof Error ? err.message : '上传安装包失败，请重试。'
    }
  } finally {
    modal.uploading = false
  }
}

async function openGrayModal(item: ClientReleaseItem) {
  notice.value = ''
  error.value = ''
  grayModal.value = {
    visible: true,
    release: item,
    query: '',
    page: 1,
    pageSize: 20,
    total: 0,
    totalPages: 1,
    items: [],
    loading: true,
    saving: false,
    error: '',
    selectedIds: [],
    userCache: {},
  }
  try {
    const [detail] = await Promise.all([
      fetchClientReleaseDetail(item.id),
      loadGrayUsersPage(1),
    ])
    const cache: Record<string, ClientReleaseGrayUser> = { ...grayModal.value.userCache }
    for (const u of detail.grayUsers) {
      cache[u.id] = u
    }
    grayModal.value.userCache = cache
    grayModal.value.selectedIds = [...detail.grayUserIds]
  } catch (err) {
    grayModal.value.error = err instanceof Error ? err.message : '加载灰度名单失败，请重试。'
  }
}

function closeGrayModal() {
  if (grayModal.value.saving) return
  userSearchAbort?.abort()
  if (userSearchTimer) clearTimeout(userSearchTimer)
  grayModal.value.visible = false
}

async function loadGrayUsersPage(targetPage = grayModal.value.page) {
  userSearchAbort?.abort()
  const active = (userSearchAbort = new AbortController())
  grayModal.value.loading = true
  grayModal.value.error = ''
  try {
    const res = await fetchClientReleaseUsers(
      {
        q: grayModal.value.query,
        page: targetPage,
        pageSize: grayModal.value.pageSize,
      },
      active.signal,
    )
    if (active.signal.aborted) return
    grayModal.value.items = res.items
    grayModal.value.total = res.total
    grayModal.value.page = res.page
    grayModal.value.totalPages = Math.max(1, res.totalPages)
    const nextCache = { ...grayModal.value.userCache }
    for (const u of res.items) {
      nextCache[u.id] = u
    }
    grayModal.value.userCache = nextCache
  } catch (err) {
    if (!active.signal.aborted) {
      grayModal.value.error = err instanceof Error ? err.message : '加载用户列表失败，请重试。'
    }
  } finally {
    if (!active.signal.aborted) grayModal.value.loading = false
  }
}

function scheduleUserSearch() {
  if (userSearchTimer) clearTimeout(userSearchTimer)
  userSearchTimer = setTimeout(() => {
    void loadGrayUsersPage(1)
  }, 240)
}

function triggerUserSearchNow() {
  if (userSearchTimer) clearTimeout(userSearchTimer)
  void loadGrayUsersPage(1)
}

function clearUserSearch() {
  grayModal.value.query = ''
  triggerUserSearchNow()
}

function goGrayUserPage(nextPage: number) {
  void loadGrayUsersPage(nextPage)
}

function changeGrayUserPageSize(nextSize: number) {
  grayModal.value.pageSize = nextSize
  void loadGrayUsersPage(1)
}

function toggleGrayUser(user: ClientReleaseGrayUser, checked: boolean) {
  grayModal.value.userCache = { ...grayModal.value.userCache, [user.id]: user }
  const next = new Set(grayModal.value.selectedIds)
  if (checked) next.add(user.id)
  else next.delete(user.id)
  grayModal.value.selectedIds = Array.from(next)
}

function toggleGrayPageAll(selectAll: boolean) {
  const cache = { ...grayModal.value.userCache }
  for (const u of grayModal.value.items) cache[u.id] = u
  grayModal.value.userCache = cache
  grayModal.value.selectedIds = togglePageSelection(
    grayModal.value.selectedIds,
    grayModal.value.items.map((u) => u.id),
    selectAll,
  )
}

function removeSelectedGrayUser(userId: string) {
  grayModal.value.selectedIds = grayModal.value.selectedIds.filter((id) => id !== userId)
}

function clearGraySelection() {
  grayModal.value.selectedIds = []
}

async function submitGrayModal() {
  const release = grayModal.value.release
  if (!release || grayModal.value.saving) return
  if (grayModal.value.selectedIds.length === 0) {
    grayModal.value.error = '请至少选择 1 位测试用户'
    return
  }
  grayModal.value.saving = true
  grayModal.value.error = ''
  try {
    if (release.status === 'gray') {
      await updateClientRelease(release.id, { grayUserIds: grayModal.value.selectedIds })
      notice.value = t('已更新 {version} 的灰度名单（共 {count} 人）。', {
        version: release.version,
        count: grayModal.value.selectedIds.length,
      })
    } else {
      await publishClientRelease(release.id, {
        mode: 'gray',
        grayUserIds: grayModal.value.selectedIds,
      })
      notice.value = t('版本 {version} 已开启灰度发布（共 {count} 人）。', {
        version: release.version,
        count: grayModal.value.selectedIds.length,
      })
    }
    grayModal.value.visible = false
    await loadReleases()
  } catch (err) {
    grayModal.value.error = err instanceof Error ? err.message : '灰度发布失败，请重试。'
  } finally {
    grayModal.value.saving = false
  }
}

function openEditModal(item: ClientReleaseItem) {
  notice.value = ''
  error.value = ''
  copiedSha.value = false
  editModal.value = {
    visible: true,
    release: item,
    releaseNotes: item.releaseNotes || '',
    saving: false,
    error: '',
  }
}

function closeEditModal() {
  if (editModal.value.saving) return
  editModal.value.visible = false
}

async function submitEditModal() {
  const release = editModal.value.release
  if (!release || editModal.value.saving) return
  editModal.value.saving = true
  editModal.value.error = ''
  try {
    await updateClientRelease(release.id, { releaseNotes: editModal.value.releaseNotes.trim() })
    editModal.value.visible = false
    notice.value = t('已更新 {version} 的发行说明。', { version: release.version })
    await loadReleases()
  } catch (err) {
    editModal.value.error = err instanceof Error ? err.message : '保存发行说明失败，请重试。'
  } finally {
    editModal.value.saving = false
  }
}

async function copySha256(sha: string) {
  try {
    await navigator.clipboard.writeText(sha)
    copiedSha.value = true
    if (copyTimer) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => {
      copiedSha.value = false
    }, 1800)
  } catch {
    // clipboard may be blocked in non-HTTPS contexts
  }
}

function openConfirm(action: 'publishAll' | 'withdraw' | 'delete', item: ClientReleaseItem) {
  notice.value = ''
  error.value = ''
  confirmModal.value = {
    visible: true,
    action,
    release: item,
    submitting: false,
  }
}

function closeConfirm() {
  if (confirmModal.value.submitting) return
  confirmModal.value.visible = false
}

async function executeConfirm() {
  const item = confirmModal.value.release
  if (!item || confirmModal.value.submitting) return
  confirmModal.value.submitting = true
  busy.value = true
  error.value = ''
  try {
    if (confirmModal.value.action === 'publishAll') {
      await publishClientRelease(item.id, { mode: 'all' })
      notice.value = t('版本 {version} 已全员发布。', { version: item.version })
    } else if (confirmModal.value.action === 'withdraw') {
      await withdrawClientRelease(item.id)
      notice.value = t('版本 {version} 已撤回。', { version: item.version })
    } else {
      await deleteClientRelease(item.id)
      notice.value = t('版本 {version} 已删除。', { version: item.version })
    }
    confirmModal.value.visible = false
    await loadReleases()
  } catch (err) {
    confirmModal.value.visible = false
    error.value = err instanceof Error ? err.message : '操作失败，请重试。'
  } finally {
    confirmModal.value.submitting = false
    busy.value = false
  }
}

onMounted(() => {
  void loadReleases()
})

onBeforeUnmount(() => {
  listAbort?.abort()
  userSearchAbort?.abort()
  uploadAbort?.abort()
  if (userSearchTimer) clearTimeout(userSearchTimer)
  if (copyTimer) clearTimeout(copyTimer)
})
</script>

<style scoped>
.rel-toolbar {
  justify-content: space-between;
}

.rel-retention-note {
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.rel-empty-btn {
  margin-top: 4px;
}

.rel-version-cell {
  max-width: 300px;
}

.rel-file-sub {
  max-width: 280px;
}

.rel-target-label {
  font-weight: 540;
  color: var(--adm-ink);
}

.rel-size-cell,
.rel-time-cell {
  color: var(--adm-ink-2);
  font-variant-numeric: tabular-nums;
}

.rel-hidden-input {
  display: none;
}

.rel-dropzone {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 26px 20px;
  border: 1.5px dashed #cbd5e1;
  border-radius: 12px;
  background: #f8fafc;
  color: var(--adm-ink-3);
  text-align: center;
  cursor: pointer;
  transition: border-color 0.16s ease, background 0.16s ease;
}

.rel-dropzone:hover:not(.disabled),
.rel-dropzone.dragging {
  border-color: var(--adm-primary);
  background: var(--adm-primary-soft);
}

.rel-dropzone.has-file {
  padding: 14px 16px;
  border-style: solid;
  border-color: var(--adm-border);
  background: var(--adm-surface);
  cursor: default;
}

.rel-dropzone.disabled {
  opacity: 0.72;
  cursor: not-allowed;
}

.rel-dropzone-icon {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: var(--adm-surface);
  border: 1px solid var(--adm-border);
  color: var(--adm-primary);
}

.rel-dropzone strong {
  font-size: 13.5px;
  font-weight: 620;
  color: var(--adm-ink);
}

.rel-dropzone > span:not(.rel-dropzone-icon) {
  font-size: 12px;
  color: var(--adm-ink-3);
}

.rel-selected-file {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  text-align: left;
}

.rel-selected-file-info {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 10px;
}

.rel-file-icon {
  width: 36px;
  height: 36px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  background: var(--adm-primary-soft);
  color: var(--adm-primary);
}

.rel-selected-file-copy {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.rel-selected-file-name {
  font-size: 13.5px;
  font-weight: 620;
  color: var(--adm-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rel-selected-file-copy small {
  font-size: 12px;
  color: var(--adm-ink-3);
}

.rel-progress-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--adm-primary-border);
  background: #f8fbff;
}

.rel-progress-head,
.rel-progress-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
}

.rel-progress-head strong {
  color: var(--adm-ink);
  font-weight: 620;
}

.rel-progress-meta {
  color: var(--adm-ink-3);
  font-variant-numeric: tabular-nums;
}

.rel-progress-track {
  height: 7px;
  border-radius: 999px;
  background: #e2e8f0;
  overflow: hidden;
}

.rel-progress-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--adm-primary);
  transition: width 0.2s ease;
}

.rel-modal-users {
  max-width: 740px;
  height: min(82vh, 660px);
}

.rel-modal-sub {
  margin: 3px 0 0;
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.rel-modal-alert-wrap {
  padding: 12px 20px 0;
}

.rel-users-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 12px 20px;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.rel-users-search {
  flex: 1 1 260px;
  max-width: 380px;
}

.rel-search-clear {
  border: 0;
  background: transparent;
  color: var(--adm-ink-3);
  display: grid;
  place-items: center;
  cursor: pointer;
  padding: 2px;
}

.rel-selected-counter {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  color: var(--adm-ink-2);
}

.rel-selected-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 76px;
  overflow-y: auto;
  padding: 10px 20px;
  background: #f8fafc;
  border-bottom: 1px solid var(--adm-border-subtle);
}

.rel-user-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border-radius: 999px;
  border: 1px solid var(--adm-primary-border);
  background: var(--adm-primary-soft);
  color: var(--adm-primary-hover);
  font-size: 12px;
}

.rel-user-chip code {
  font-size: 11px;
  opacity: 0.78;
}

.rel-chip-remove {
  border: 0;
  background: transparent;
  color: inherit;
  display: grid;
  place-items: center;
  cursor: pointer;
  padding: 0;
}

.rel-users-table-wrap {
  flex: 1 1 auto;
  min-height: 180px;
  overflow-y: auto;
}

.rel-users-table thead th {
  position: sticky;
  top: 0;
  z-index: 1;
}

.rel-modal-users :deep(.adm-pager) {
  border-radius: 0;
}

.rel-users-empty {
  height: 100%;
  min-height: 180px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--adm-ink-3);
  font-size: 13px;
}

.rel-col-check {
  width: 40px;
  text-align: center;
}

.rel-user-row {
  cursor: pointer;
}

.rel-user-row.selected td {
  background: #f5f9ff;
}

.rel-user-name-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.rel-role-tag {
  font-size: 11px;
  padding: 1px 7px;
}

.rel-user-dept {
  color: var(--adm-ink-3);
}

.rel-gray-foot {
  justify-content: space-between;
}

.rel-foot-hint {
  font-size: 12.5px;
  color: var(--adm-ink-3);
}

.rel-foot-actions {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.rel-meta-box {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--adm-border);
  background: #f8fafc;
}

.rel-meta-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.rel-meta-row > span {
  font-size: 12px;
  font-weight: 560;
  color: var(--adm-ink-3);
}

.rel-sha-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.rel-sha-text {
  min-width: 0;
  overflow-wrap: anywhere;
  color: var(--adm-ink);
}

.rel-confirm-copy {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--adm-ink-2);
}
</style>
