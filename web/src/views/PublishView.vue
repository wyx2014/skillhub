<template>
  <div class="publish-page">
    <!-- 页面头部 -->
    <div class="publish-hero">
      <div class="publish-hero-inner">
        <div class="publish-hero-icon">📦</div>
        <div>
          <h1 class="publish-hero-title">发布技能包</h1>
          <p class="publish-hero-desc">上传包含技能资源的本地文件夹，至少需包含 <code>SKILL.md</code> 文件。</p>
        </div>
      </div>
    </div>

    <!-- 未登录提示 -->
    <div v-if="!currentUser" class="publish-auth-notice">
      <span>请先登录才能发布技能包。</span>
      <router-link to="/login">去登录</router-link>
    </div>

    <form @submit.prevent="publishSkill" class="publish-form">
      <div class="publish-layout">

        <!-- 左侧：基本信息 -->
        <div class="publish-card">
          <h2 class="publish-section-title">基本信息</h2>

          <div class="field">
            <label class="field-label">技能标识符 <span class="required">*</span></label>
            <input
              v-model="slug"
              type="text"
              class="field-input"
              placeholder="例：text-summarizer"
              required
              pattern="^[a-z0-9]+(?:-[a-z0-9]+)*$"
            />
            <span class="field-hint">仅支持小写字母、数字和连字符，不含空格。</span>
          </div>

          <div class="field">
            <label class="field-label">显示名称 <span class="required">*</span></label>
            <input
              v-model="displayName"
              type="text"
              class="field-input"
              placeholder="例：文本摘要器"
              required
            />
          </div>

          <div class="field">
            <label class="field-label">版本号 <span class="required">*</span></label>
            <input
              v-model="version"
              type="text"
              class="field-input"
              placeholder="例：1.0.0"
              required
            />
          </div>

          <div class="field">
            <label class="field-label">简介</label>
            <textarea
              v-model="summary"
              class="field-input field-textarea"
              placeholder="简要描述此技能包的功能..."
              rows="3"
            />
          </div>

          <div class="field">
            <label class="field-label">更新日志</label>
            <textarea
              v-model="changelog"
              class="field-input field-textarea"
              placeholder="本版本的变更内容..."
              rows="2"
            />
          </div>

          <label class="field-checkbox">
            <input v-model="acceptLicense" type="checkbox" id="license-accept" required />
            <span>我同意以 MIT-0 协议发布此技能包。</span>
          </label>
        </div>

        <!-- 右侧：文件上传 -->
        <div class="publish-card">
          <h2 class="publish-section-title">上传文件夹</h2>

          <div
            class="dropzone"
            :class="{ 'dropzone--active': isDragging, 'dropzone--has-files': filesList.length > 0 }"
            @dragover.prevent="isDragging = true"
            @dragleave.prevent="isDragging = false"
            @drop.prevent="handleDrop"
            @click="triggerFileInput"
          >
            <input
              ref="fileInput"
              type="file"
              style="display:none"
              webkitdirectory
              directory
              multiple
              @change="handleFileSelect"
            />
            <div class="dropzone-icon">{{ filesList.length > 0 ? '✅' : '📁' }}</div>
            <div class="dropzone-text">
              <strong>{{ filesList.length > 0 ? `已选择 ${filesList.length} 个文件` : '拖拽文件夹到此处' }}</strong>
              <span>{{ filesList.length > 0 ? '点击重新选择' : '或点击此处从磁盘选择文件夹' }}</span>
            </div>
          </div>

          <!-- 缺少 SKILL.md 警告 -->
          <div v-if="filesList.length > 0 && !hasSkillMd" class="warn-banner">
            ⚠️ 未检测到 <strong>SKILL.md</strong> 文件，该文件为必需项。
          </div>

          <!-- 文件列表 -->
          <div v-if="filesList.length > 0" class="files-section">
            <div class="files-header">
              <span class="files-count">共 {{ filesList.length }} 个文件</span>
              <button type="button" class="btn-clear" @click="clearFiles">清空</button>
            </div>
            <ul class="files-list">
              <li v-for="(f, idx) in filesList" :key="f.name + idx" class="file-row">
                <span class="file-icon">📄</span>
                <span class="file-name">{{ f.webkitRelativePath || f.name }}</span>
                <span class="file-size">{{ formatBytes(f.size) }}</span>
                <button type="button" class="file-remove" @click="removeFile(idx)">✕</button>
              </li>
            </ul>
          </div>
        </div>

      </div>

      <!-- 底部操作栏 -->
      <div class="publish-footer">
        <router-link to="/" class="btn-cancel">取消</router-link>
        <button
          type="submit"
          class="btn-publish"
          :disabled="publishing || filesList.length === 0 || !hasSkillMd || !acceptLicense || !currentUser"
        >
          <span v-if="publishing">
            <span class="publish-spinner"></span>
            发布中，请稍候...
          </span>
          <span v-else>🚀 发布技能包</span>
        </button>
      </div>
    </form>
  </div>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue'
import { useRouter } from 'vue-router'
import { currentUser } from '../lib/auth'

const router = useRouter()

const slug = ref('')
const displayName = ref('')
const version = ref('1.0.0')
const summary = ref('')
const changelog = ref('初始版本')
const acceptLicense = ref(false)
const isDragging = ref(false)
const publishing = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)
const filesList = ref<File[]>([])

const hasSkillMd = computed(() =>
  filesList.value.some(f => {
    const name = f.name.toLowerCase()
    return name === 'skill.md' || name === 'skills.md'
  })
)

const triggerFileInput = () => fileInput.value?.click()

const handleFileSelect = (e: Event) => {
  const target = e.target as HTMLInputElement
  if (target.files) addFiles(Array.from(target.files))
}

const handleDrop = (e: DragEvent) => {
  isDragging.value = false
  if (e.dataTransfer?.files) addFiles(Array.from(e.dataTransfer.files))
}

const addFiles = (files: File[]) => {
  const valid = files.filter(f => !f.name.startsWith('.'))
  filesList.value = [...filesList.value, ...valid]
  if (valid.length > 0 && !slug.value) {
    const relativePath = valid[0].webkitRelativePath
    if (relativePath && relativePath.includes('/')) {
      const folderName = relativePath.split('/')[0]
      slug.value = folderName.toLowerCase().replace(/[^a-z0-9]+/g, '-')
      displayName.value = folderName.replace(/[-_]+/g, ' ').replace(/\b\w/g, c => c.toUpperCase())
    }
  }
}

const removeFile = (idx: number) => filesList.value.splice(idx, 1)
const clearFiles = () => { filesList.value = [] }

const hashFile = async (file: File): Promise<string> => {
  const buffer = await file.arrayBuffer()
  const hash = await crypto.subtle.digest('SHA-256', new Uint8Array(buffer))
  return Array.from(new Uint8Array(hash)).map(b => b.toString(16).padStart(2, '0')).join('')
}

const publishSkill = async () => {
  if (filesList.value.length === 0 || !hasSkillMd.value) return
  if (!currentUser.value) { alert('请先登录！'); return }

  publishing.value = true
  try {
    const uploadUrlRes = await fetch('/api/convex/mutation', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ path: 'uploads:generateUploadUrl', args: {} })
    })
    if (!uploadUrlRes.ok) throw new Error('获取上传地址失败')
    const uploadUrlBody = await uploadUrlRes.json()
    const uploadUrl = uploadUrlBody.url || uploadUrlBody

    const uploadedFilesMeta = []
    for (const file of filesList.value) {
      let path = file.webkitRelativePath || file.name
      const parts = path.split('/')
      if (parts.length > 1) path = parts.slice(1).join('/')

      const res = await fetch(uploadUrl, {
        method: 'POST',
        headers: { 'Content-Type': file.type || 'application/octet-stream' },
        body: file
      })
      if (!res.ok) throw new Error(`上传失败：${file.name}`)
      const uploadBody = await res.json()
      uploadedFilesMeta.push({
        path,
        size: file.size,
        storageId: uploadBody.storageId,
        sha256: await hashFile(file),
        contentType: file.type || 'text/plain'
      })
    }

    const publishRes = await fetch('/api/convex/action', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${localStorage.getItem('prompthub.token') || ''}`
      },
      body: JSON.stringify({
        path: 'skills:publishVersion',
        args: {
          ownerHandle: currentUser.value.username,
          slug: slug.value,
          displayName: displayName.value,
          version: version.value,
          changelog: changelog.value,
          acceptLicenseTerms: true,
          tags: ['latest'],
          files: uploadedFilesMeta
        }
      })
    })

    if (publishRes.ok) {
      await publishRes.json()
      router.push({ name: 'skill-detail', params: { owner: currentUser.value.username, slug: slug.value } })
    } else {
      throw new Error(await publishRes.text() || '发布失败')
    }
  } catch (err: any) {
    console.error(err)
    alert(err.message || '发布过程中出现错误，请重试。')
  } finally {
    publishing.value = false
  }
}

const formatBytes = (bytes: number) => {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return parseFloat((bytes / Math.pow(k, i)).toFixed(1)) + ' ' + sizes[i]
}
</script>

<style scoped>
.publish-page {
  max-width: 1060px;
  margin: 0 auto;
  padding: 32px 24px 80px;
  display: flex;
  flex-direction: column;
  gap: 28px;
}

/* Hero */
.publish-hero {
  padding-bottom: 20px;
  border-bottom: 1px solid var(--line);
}
.publish-hero-inner {
  display: flex;
  align-items: center;
  gap: 16px;
}
.publish-hero-icon {
  font-size: 2.4rem;
  line-height: 1;
  flex-shrink: 0;
}
.publish-hero-title {
  margin: 0 0 4px;
  font-size: 1.75rem;
  font-weight: 800;
  color: var(--ink);
  letter-spacing: -0.02em;
}
.publish-hero-desc {
  margin: 0;
  font-size: 14px;
  color: var(--ink-soft);
  line-height: 1.6;
}
.publish-hero-desc code {
  font-family: var(--font-mono);
  background: color-mix(in srgb, var(--ink) 6%, transparent);
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 13px;
}

/* Auth notice */
.publish-auth-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  background: var(--surface);
  border: 1px solid var(--line);
  color: var(--ink);
  padding: 12px 16px;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 500;
}
.publish-auth-notice a {
  color: var(--ink);
  font-weight: 800;
}

/* Layout */
.publish-layout {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 20px;
}
@media (max-width: 860px) {
  .publish-layout { grid-template-columns: 1fr; }
}

/* Card */
.publish-card {
  background: var(--surface, #fff);
  border: 1px solid var(--line);
  border-radius: 14px;
  padding: 24px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.publish-section-title {
  margin: 0 0 4px;
  font-size: 15px;
  font-weight: 700;
  color: var(--ink);
}

/* Fields */
.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.field-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink);
}
.required { color: var(--accent); }
.field-input {
  width: 100%;
  padding: 9px 12px;
  font-size: 14px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--bg-soft, #f9f9f9);
  color: var(--ink);
  outline: none;
  transition: border-color 0.15s, box-shadow 0.15s;
  box-sizing: border-box;
  font-family: inherit;
}
.field-input:focus {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px rgba(220, 38, 38, 0.1);
}
.field-textarea {
  resize: vertical;
  line-height: 1.5;
}
.field-hint {
  font-size: 12px;
  color: var(--ink-soft);
}
.field-checkbox {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  font-size: 13px;
  color: var(--ink-soft);
  cursor: pointer;
  line-height: 1.5;
}
.field-checkbox input { margin-top: 2px; flex-shrink: 0; accent-color: var(--accent); }

/* Dropzone */
.dropzone {
  border: 2px dashed var(--line);
  border-radius: 12px;
  padding: 36px 24px;
  text-align: center;
  cursor: pointer;
  transition: border-color 0.2s, background 0.2s;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  background: var(--bg-soft, #f9f9f9);
}
.dropzone:hover, .dropzone--active {
  border-color: var(--accent);
  background: rgba(220, 38, 38, 0.04);
}
.dropzone--has-files {
  border-style: solid;
  border-color: color-mix(in srgb, var(--ink) 20%, transparent);
}
.dropzone-icon { font-size: 2.2rem; line-height: 1; }
.dropzone-text {
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.dropzone-text strong { font-size: 14px; color: var(--ink); font-weight: 600; }
.dropzone-text span { font-size: 13px; color: var(--ink-soft); }

/* Warning */
.warn-banner {
  background: rgba(220, 38, 38, 0.06);
  border: 1px solid rgba(220, 38, 38, 0.25);
  color: var(--accent);
  padding: 10px 14px;
  border-radius: 8px;
  font-size: 13px;
}

/* Files list */
.files-section { display: flex; flex-direction: column; gap: 8px; }
.files-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.files-count { font-size: 13px; font-weight: 600; color: var(--ink-soft); }
.btn-clear {
  background: none;
  border: none;
  color: var(--accent);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  padding: 0;
}
.files-list {
  list-style: none;
  margin: 0;
  padding: 6px;
  max-height: 220px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 2px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--bg-soft, #f9f9f9);
}
.file-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: 6px;
  font-size: 12.5px;
}
.file-row:hover { background: color-mix(in srgb, var(--ink) 4%, transparent); }
.file-icon { font-size: 13px; flex-shrink: 0; }
.file-name { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--ink); font-family: var(--font-mono); }
.file-size { color: var(--ink-soft); flex-shrink: 0; }
.file-remove {
  background: none;
  border: none;
  color: var(--ink-soft);
  cursor: pointer;
  font-size: 11px;
  padding: 2px 4px;
  border-radius: 4px;
  flex-shrink: 0;
}
.file-remove:hover { color: var(--accent); background: rgba(220, 38, 38, 0.08); }

/* Footer */
.publish-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding-top: 4px;
}
.btn-cancel {
  display: inline-flex;
  align-items: center;
  height: 40px;
  padding: 0 20px;
  font-size: 14px;
  font-weight: 500;
  color: var(--ink-soft);
  border: 1px solid var(--line);
  border-radius: 8px;
  text-decoration: none;
  background: transparent;
  transition: background 0.15s, color 0.15s;
}
.btn-cancel:hover { background: color-mix(in srgb, var(--ink) 5%, transparent); color: var(--ink); }
.btn-publish {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 40px;
  padding: 0 24px;
  font-size: 14px;
  font-weight: 600;
  color: #fff;
  background: var(--accent);
  border: none;
  border-radius: 8px;
  cursor: pointer;
  transition: opacity 0.15s, transform 0.1s;
}
.btn-publish:hover:not(:disabled) { opacity: 0.88; transform: translateY(-1px); }
.btn-publish:disabled { opacity: 0.45; cursor: not-allowed; transform: none; }
.publish-spinner {
  display: inline-block;
  width: 14px;
  height: 14px;
  border: 2px solid rgba(255,255,255,0.35);
  border-top-color: #fff;
  border-radius: 50%;
  animation: spin 0.7s linear infinite;
}
@keyframes spin { to { transform: rotate(360deg); } }
</style>
