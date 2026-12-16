<template>
  <div class="publish-page page-container">
    <nav class="breadcrumb">
      <router-link to="/">{{ t('技能广场') }}</router-link><ChevronRight :size="12" /><span>{{
        updating ? t('发布新版本') : t('发布 Skill')
      }}</span>
    </nav>
    <div class="page-heading">
      <h1>{{ updating ? t('发布新版本') : t('发布 Skill') }}</h1>
      <p>
        {{
          updating ? t('上传新的文件快照，历史版本会完整保留。') : t('选择技能文件夹，核对自动填写的信息后提交审核。')
        }}
      </p>
    </div>
    <div v-if="!currentUser" class="notice">
      <LogIn :size="16" /><span>{{ t('登录后，即可发布与管理你的 Skills。') }}</span
      ><router-link :to="{ name: 'login', query: { redirect: route.fullPath } }"
        >{{ t('前往登录') }} <ArrowUpRight :size="12"
      /></router-link>
    </div>
    <div v-if="loadingExisting" class="center-state">
      <div class="spinner" />
      <p>{{ t('正在读取当前版本…') }}</p>
    </div>
    <div v-else-if="initialError" class="empty-panel" role="alert">
      <PackageSearch :size="32" />
      <h3>{{ t(initialError) }}</h3>
      <router-link to="/" class="button button-outline">{{ t('返回技能广场') }}</router-link>
    </div>
    <form v-else @submit.prevent="publish" class="publish-form" @input="markDirty">
      <div v-if="managingOtherSkill" class="notice">
        <Info :size="16" /><span>{{
          t('你正在以管理员身份为 {owner}/{slug} 发布新版本，将保留原技能归属与标识。', {
            owner: targetOwner,
            slug,
          })
        }}</span>
      </div>
      <fieldset class="publish-columns" :disabled="publishing">
        <div class="publish-upload-column">
          <section class="panel">
            <h2 class="panel-heading"><FolderOpen :size="17" /> {{ t('技能文件') }}<span>01</span></h2>
            <div class="panel-body">
              <input ref="fileInput" type="file" webkitdirectory multiple hidden @change="selectFolder" />
              <input ref="singleFileInput" type="file" multiple hidden @change="selectFiles" />
              <div
                class="upload-dropzone"
                :class="{ dragging }"
                @dragover.prevent="dragging = true"
                @dragleave.prevent="dragging = false"
                @drop.prevent="dropFolder"
              >
                <span class="upload-icon"><UploadCloud :size="31" :stroke-width="1.3" /></span
                ><strong>{{
                  collecting
                    ? t('正在读取文件夹…')
                    : files.length
                      ? t('已选择 {value0} 个文件', { value0: files.length })
                      : t('把你的 Skill 文件夹拖到这里')
                }}</strong>
                <p>{{ t('包含 SKILL.md，以及需要的脚本和参考资料。我们会读取其中的名称和简介，帮你填好表单。') }}</p>
                <div class="upload-actions">
                  <button
                    type="button"
                    class="button button-outline"
                    :disabled="collecting || publishing"
                    @click="fileInput?.click()"
                  >
                    <FolderPlus :size="14" />{{ files.length ? t('重新选择文件夹') : t('选择文件夹') }}</button
                  >
                  <button
                    v-if="updating"
                    type="button"
                    class="button button-ghost"
                    :disabled="collecting || publishing"
                    @click="singleFileInput?.click()"
                  >
                    <FileText :size="14" />{{ t('仅选择更新文件') }}
                  </button>
                </div>
                <small>{{ t('最多 200 个文本文件 · 单文件 1 MB · 合计 10 MB') }}</small>
              </div>
              <div v-if="fileError" class="notice error upload-notice" role="alert">{{ t(fileError) }}</div>
              <div
                v-if="updating && files.length && upgradePlan.missingFromUpload.length"
                :class="['notice', 'upload-notice', 'upgrade-preserve-notice', preserveExistingFiles ? '' : 'warning']"
              >
                <Info :size="15" />
                <div class="upgrade-preserve-body">
                  <strong>{{
                    t('本次未包含上一版本的 {count} 个文件', { count: upgradePlan.missingFromUpload.length })
                  }}</strong>
                  <label class="preserve-toggle">
                    <input v-model="preserveExistingFiles" type="checkbox" />
                    <span>{{ t('保留上一版本中未重新上传的其余文件（增量更新）') }}</span>
                  </label>
                  <p v-if="preserveExistingFiles">
                    {{ t('发布时将保留以下上一版本文件，仅覆盖本次重新上传的同名文件：') }}
                  </p>
                  <p v-else class="preserve-remove-warning">
                    {{ t('已取消保留：以下上一版本文件将在新版本中被移除，请确认不会破坏 SKILL.md 中的引用：') }}
                  </p>
                  <div class="missing-file-chips">
                    <code v-for="missing in upgradePlan.missingFromUpload" :key="missing.path">{{ missing.path }}</code>
                  </div>
                </div>
              </div>
              <div v-if="bomNoticePaths.length && !checkingFiles" class="notice upload-notice">
                <Info :size="15" /><span>{{
                  t('检测到 {files} 包含 UTF-8 BOM，发布时将自动移除以兼容 TP Cowork。', {
                    files: bomNoticePaths.join(', '),
                  })
                }}</span>
              </div>
              <div
                v-if="files.length && !checkingFiles && preflightErrors.length"
                class="notice error upload-notice preflight-errors"
                role="alert"
              >
                <Info :size="15" />
                <div class="preflight-errors-body">
                  <strong>{{
                    t('发布前预检发现 {count} 个问题，请修正后再发布：', { count: preflightErrors.length })
                  }}</strong>
                  <ul>
                    <li v-for="issue in preflightErrors" :key="issue">{{ t(issue) }}</li>
                  </ul>
                </div>
              </div>
              <div v-if="files.length" class="upload-files">
                <div class="upload-files-heading">
                  <span>{{
                    updating && preserveExistingFiles && upgradePlan.missingFromUpload.length
                      ? t('{count} 个待上传文件 · 另外保留 {kept} 个旧版文件', {
                          count: files.length,
                          kept: upgradePlan.missingFromUpload.length,
                        })
                      : t('{count} 个文件', { count: files.length })
                  }} · {{ formatBytes(effectiveTotalSize) }}</span
                  ><button type="button" @click="clearFiles">{{ t('清空') }}</button>
                </div>
                <div class="upload-file-list">
                  <div v-for="(entry, index) in files" :key="entry.path" class="upload-file">
                    <FileText :size="14" /><span>{{ entry.path }}</span
                    ><small>{{ formatBytes(entry.file.size) }}</small
                    ><button type="button" :aria-label="t('移除 {value0}', { value0: entry.path })" @click="removeFile(index)">
                      <X :size="12" />
                    </button>
                  </div>
                </div>
              </div>
            </div>
          </section>
          <div class="publish-guide">
            <GitBranch :size="19" />
            <div>
              <strong>{{ t('发布一次，留下一次进化。') }}</strong>
              <p>{{ t('每个版本独立保存说明文档和文件。发布后需要经过审核，通过后大家就能发现和下载你的 Skill。') }}</p>
              <p v-if="hidesLiveSkill" class="publish-guide-warning">
                {{ t('注意：发布新版本后，这个 Skill 会在审核期间暂时从技能广场下架，通过后恢复公开。') }}
              </p>
            </div>
          </div>
        </div>
        <section class="panel">
          <h2 class="panel-heading">
            <Blocks :size="17" />{{ updating ? t('版本信息') : t('基本信息') }}<span>02</span>
          </h2>
          <div class="panel-body publish-fields">
            <label class="field"
              ><span>{{ t('技能名称') }} <b>*</b></span
              ><input
                v-model="displayName"
                maxlength="128"
                :placeholder="t('例如：让代码审查更高效的助手')"
                required /></label
            ><label class="field"
              ><span>{{ t('技能标识符') }} <b>*</b></span
              ><input
                v-model="slug"
                :readonly="updating"
                maxlength="128"
                pattern="[a-z0-9]+(-[a-z0-9]+)*"
                :placeholder="t('例如：code-review-assistant')"
                required
              /><small>{{
                updating ? t('新版本沿用当前技能标识符。') : t('使用小写字母、数字和连字符，作为技能的唯一地址。')
              }}</small></label
            >
            <div class="field-row">
              <label class="field"
                ><span>{{ t('版本号') }} <b>*</b></span
                ><input
                  v-model="version"
                  maxlength="64"
                  pattern="(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)"
                  placeholder="1.0.0"
                  required
                /><small>{{
                  latestVersion
                    ? t('当前最新版本 v{value0}，请使用更高的版本号。', { value0: latestVersion })
                    : t('使用 主版本.次版本.修订号，如 1.0.0。')
                }}</small></label
              ><label class="field"
                ><span>{{ t('技能分类') }} <b>*</b></span
                ><select v-model="category" required>
                  <option value="" disabled>{{ t('请选择分类') }}</option>
                  <option
                    v-for="cat in categories.filter((c) => c.id !== 'all')"
                    :key="cat.id"
                    :value="cat.id"
                  >
                    {{ t(cat.label) }}
                  </option>
                </select></label
              >
            </div>
            <label class="field"
              ><span>{{ t('技能简介') }}</span
              ><textarea
                v-model="summary"
                rows="3"
                maxlength="512"
                :placeholder="t('这个 Skill 可以做什么？适合在什么场景使用？')"
              /><small>{{ summary.length }}/512 · {{ t('留空时从 SKILL.md 提取') }}</small></label
            ><label class="field"
              ><span>{{ t('更新日志') }} <b v-if="updating">*</b></span
              ><textarea
                v-model="changelog"
                rows="3"
                maxlength="512"
                :placeholder="updating ? t('这次更新带来了什么改进？') : t('介绍你的第一个版本…')"
                :required="updating"
              /><small>{{ t('告诉使用者这个版本新增或改进了什么。') }}</small></label
            ><label class="field"
              ><span>{{ t('标签') }}</span
              ><input v-model="tags" maxlength="128" :placeholder="t('例如：代码审查, 效率, 自动化')" /><small
                >{{ t('使用逗号分隔，方便其他人发现你的 Skill。') }}</small
              ></label
            >
          </div>
        </section>
      </fieldset>
      <div v-if="publishError" class="notice error" role="alert">{{ t(publishError) }}</div>
      <div class="publish-bottom">
        <label class="publish-license"
          ><input v-model="acceptLicense" type="checkbox" :disabled="publishing" required /><span
            >{{ t('我同意以 MIT-0 协议分享此技能，并确认拥有发布权限。') }}</span
          ></label
        >
        <div>
          <span v-if="publishHint" class="publish-hint" role="status">{{ t(publishHint) }}</span>
          <router-link to="/" class="button button-ghost">{{ t('取消') }}</router-link
          ><button
            type="submit"
            class="button button-purple"
            :disabled="publishing || collecting || !!publishHint"
          >
            <span v-if="publishing" class="mini-spinner" /><Upload :size="14" v-else />{{
              publishing ? t(progress) : updating ? t('发布新版本') : t('发布 Skill')
            }}<ArrowUpRight v-if="!publishing" :size="14" />
          </button>
        </div>
      </div>
    </form>
  </div>
</template>
<script setup lang="ts">
import { t } from '../lib/i18n'
import { apiUrl } from '../lib/api-url'
import { ref, computed, onMounted, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import {
  ArrowUpRight,
  Blocks,
  ChevronRight,
  FileText,
  FolderOpen,
  FolderPlus,
  GitBranch,
  Info,
  LogIn,
  PackageSearch,
  Upload,
  UploadCloud,
  X,
} from 'lucide-vue-next'
import { currentUser, checkAuth } from '../lib/auth'
import { api, categories, formatBytes, nextVersion, semverPattern, type SkillItem } from '../lib/api'
import {
  computeUpgradeFilePlan,
  isIgnoredUploadSegment,
  parseSkillMeta,
  slugify,
  validatePublishBundle,
  type PreflightUploadFile,
  type PreviousSkillFile,
} from '../lib/skill-file'
const route = useRoute(),
  router = useRouter()
const updating = computed(
  () =>
    (typeof route.query.skillId === 'string' && route.query.skillId.trim().length > 0) ||
    (typeof route.query.slug === 'string' && typeof route.query.owner === 'string'),
)
const targetSkillId = ref(''),
  targetOwner = ref('')
const managingOtherSkill = computed(
  () => updating.value && !!targetOwner.value && targetOwner.value !== currentUser.value?.username,
)
const slug = ref(''),
  displayName = ref(''),
  summary = ref(''),
  version = ref('1.0.0'),
  latestVersion = ref(''),
  changelog = ref(''),
  category = ref(''),
  tags = ref(''),
  hidesLiveSkill = ref(false)
const loadingExisting = ref(false),
  initialError = ref(''),
  publishError = ref(''),
  fileError = ref(''),
  acceptLicense = ref(false),
  publishing = ref(false),
  progress = ref(''),
  dragging = ref(false),
  collecting = ref(false),
  checkingFiles = ref(false),
  preserveExistingFiles = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)
const singleFileInput = ref<HTMLInputElement | null>(null)
interface UploadEntry {
  file: File
  path: string
}
interface DirectoryEntry {
  name: string
  isFile: boolean
  isDirectory: boolean
  file: (success: (file: File) => void, error: (error: Error) => void) => void
  createReader: () => {
    readEntries: (success: (entries: DirectoryEntry[]) => void, error: (error: Error) => void) => void
  }
}
const files = ref<UploadEntry[]>([])
const dirty = ref(false)
function markDirty() {
  dirty.value = true
  publishError.value = ''
}
function confirmDiscard() {
  if (publishing.value && dirty.value) return false
  return !dirty.value || window.confirm(t('离开后会丢失未提交的修改和所选文件。确定离开吗？'))
}
onBeforeRouteLeave(confirmDiscard)
onBeforeRouteUpdate(confirmDiscard)
function warnOnClose(event: BeforeUnloadEvent) {
  event.preventDefault()
  event.returnValue = true
}
watch(dirty, (changed, _previous, onCleanup) => {
  if (!changed) return
  window.addEventListener('beforeunload', warnOnClose)
  onCleanup(() => window.removeEventListener('beforeunload', warnOnClose))
})
const uploadedPayloads = ref<PreflightUploadFile[]>([])
const previousFiles = ref<PreviousSkillFile[]>([])
let preflightSeq = 0

const upgradePlan = computed(() =>
  updating.value
    ? computeUpgradeFilePlan(
        files.value.map((entry) => entry.path),
        previousFiles.value,
      )
    : { missingFromUpload: [], replacedFiles: [], hasOnlySubset: false },
)
const effectivePreserve = computed(
  () => updating.value && preserveExistingFiles.value && upgradePlan.value.missingFromUpload.length > 0,
)
const preflight = computed(() =>
  validatePublishBundle({
    uploaded: uploadedPayloads.value,
    previousFiles: previousFiles.value,
    preserveExistingFiles: effectivePreserve.value,
  }),
)
const preflightErrors = computed(() => preflight.value.errors)
const bomNoticePaths = computed(() => preflight.value.bomNoticePaths)
const exactSkillMd = computed(() => files.value.find((entry) => entry.path === 'SKILL.md'))
const hasSkillMd = computed(() => preflight.value.hasSkillMd)
const totalSize = computed(() => files.value.reduce((sum, entry) => sum + entry.file.size, 0))
const effectiveTotalSize = computed(() =>
  files.value.length && !checkingFiles.value ? preflight.value.effectiveTotalBytes : totalSize.value,
)
const publishHint = computed(() => {
  if (publishing.value) return ''
  if (!currentUser.value) return '登录后才能发布'
  if (!files.value.length) return '请先选择技能文件夹'
  if (checkingFiles.value) return '正在校验文件…'
  if (fileError.value) return '请先解决文件问题'
  if (!hasSkillMd.value) return '根目录需要包含 SKILL.md'
  if (preflightErrors.value.length) return '请先解决预检发现的问题'
  if (!displayName.value.trim()) return '请填写技能名称'
  if (!/^[a-z0-9]+(-[a-z0-9]+)*$/.test(slug.value)) return '请检查技能标识符'
  if (!semverPattern.test(version.value)) return '版本号格式应为 1.0.0，不允许前导零。'
  if (!category.value) return '请选择分类'
  if (updating.value && !changelog.value.trim()) return '请填写更新日志'
  if (!acceptLicense.value) return '勾选协议后即可发布'
  return ''
})
onMounted(async () => {
  if (!updating.value) return
  loadingExisting.value = true
  try {
    if (!currentUser.value) await checkAuth()
    if (!currentUser.value) return
    const querySkillId = typeof route.query.skillId === 'string' ? route.query.skillId.trim() : ''
    const queryOwner = typeof route.query.owner === 'string' ? route.query.owner.trim() : ''
    const querySlug = typeof route.query.slug === 'string' ? route.query.slug.trim() : ''
    const isAdmin = currentUser.value.role === 'admin'
    if (queryOwner && currentUser.value.username !== queryOwner && !isAdmin) {
      throw new Error('仅作者本人和管理员可以发布新版本。')
    }
    const item = await api<SkillItem | null>('query', 'skills:getBySlug', {
      ...(querySkillId ? { skillId: querySkillId } : {}),
      ...(querySlug ? { slug: querySlug } : {}),
      ...(queryOwner ? { ownerHandle: queryOwner } : {}),
    })
    if (!item) throw new Error('没有找到这个技能。')
    if (currentUser.value.username !== item.ownerHandle && !isAdmin) {
      throw new Error('仅作者本人和管理员可以发布新版本。')
    }
    targetSkillId.value = item.skill._id
    targetOwner.value = item.ownerHandle
    slug.value = item.skill.slug
    displayName.value = item.skill.displayName
    summary.value = item.skill.summary || ''
    category.value = item.skill.categories?.[0] || 'general'
    tags.value = item.skill.tags?.join(', ') || ''
    latestVersion.value = item.latestVersion?.version || item.skill.version || ''
    version.value = nextVersion(latestVersion.value)
    hidesLiveSkill.value = item.skill.approvalStatus === 'approved'

    const prevList: PreviousSkillFile[] = (item.latestVersion?.files || []).map((file) => ({
      path: file.path,
      size: file.size,
      sha256: file.sha256,
    }))
    previousFiles.value = prevList
    const latestId = item.latestVersion?._id
    if (latestId) {
      const preloadTargets = prevList.filter((file) => file.path === 'SKILL.md' || file.path === 'toolbox.json')
      if (preloadTargets.length) {
        await Promise.all(
          preloadTargets.map(async (target) => {
            const loaded = await api<{ text: string }>('action', 'skills:getFileText', {
              versionId: latestId,
              path: target.path,
            }).catch(() => null)
            if (loaded && typeof loaded.text === 'string') {
              target.content = loaded.text
            }
          }),
        )
        previousFiles.value = [...prevList]
      }
    }
  } catch (e) {
    initialError.value = e instanceof Error ? e.message : '读取当前版本失败'
  } finally {
    loadingExisting.value = false
  }
})
function clearFiles() {
  preflightSeq++
  files.value = []
  uploadedPayloads.value = []
  fileError.value = ''
  checkingFiles.value = false
  preserveExistingFiles.value = false
}
async function refreshPreflightPayloads(entries: UploadEntry[]) {
  const seq = ++preflightSeq
  checkingFiles.value = true
  try {
    const payloads = await Promise.all(
      entries.map(async (entry) => ({
        path: entry.path,
        bytes: new Uint8Array(await entry.file.arrayBuffer()),
      })),
    )
    if (seq !== preflightSeq) return
    uploadedPayloads.value = payloads
    await fillFromSkillMd()
  } catch {
    if (seq !== preflightSeq) return
    fileError.value = '无法读取文件内容，请重新选择文件。'
  } finally {
    if (seq === preflightSeq) checkingFiles.value = false
  }
}
function setFiles(entries: UploadEntry[]) {
  markDirty()
  fileError.value = ''
  const unique = new Map(
    entries
      .filter((entry) => !entry.path.split('/').some((part) => isIgnoredUploadSegment(part)))
      .map((entry) => [entry.path, entry]),
  )
  const next = [...unique.values()].sort((a, b) => a.path.localeCompare(b.path))
  files.value = next
  if (updating.value) {
    const plan = computeUpgradeFilePlan(
      next.map((entry) => entry.path),
      previousFiles.value,
    )
    preserveExistingFiles.value = plan.hasOnlySubset
  } else {
    preserveExistingFiles.value = false
  }
  void refreshPreflightPayloads(next)
}
function removeFile(index: number) {
  files.value.splice(index, 1)
  uploadedPayloads.value.splice(index, 1)
  if (!files.value.length) {
    preserveExistingFiles.value = false
  }
}
// Values we filled in stay replaceable; anything the author typed is left alone.
let filledName = '',
  filledSlug = ''
function fillIdentity(name?: string) {
  if (updating.value || !name) return
  const nextSlug = slugify(name)
  if (nextSlug && (!slug.value || slug.value === filledSlug)) slug.value = filledSlug = nextSlug
  if (!displayName.value || displayName.value === filledName) displayName.value = filledName = name
}
function inferName(folder?: string) {
  fillIdentity(folder?.replace(/[-_]+/g, ' '))
}
async function fillFromSkillMd() {
  const entry = exactSkillMd.value
  if (!entry) return
  const meta = parseSkillMeta(await entry.file.text().catch(() => ''))
  fillIdentity(meta.name)
  if (!summary.value && meta.description) summary.value = meta.description.slice(0, 512)
}
function selectFolder(event: Event) {
  const selected = Array.from((event.target as HTMLInputElement).files || [])
  inferName(selected[0]?.webkitRelativePath.split('/')[0])
  setFiles(
    selected.map((file) => ({
      file,
      path: file.webkitRelativePath.split('/').slice(1).join('/') || file.name,
    })),
  )
  ;(event.target as HTMLInputElement).value = ''
}
function selectFiles(event: Event) {
  const selected = Array.from((event.target as HTMLInputElement).files || [])
  if (selected.length) {
    setFiles(selected.map((file) => ({ file, path: file.name })))
  }
  ;(event.target as HTMLInputElement).value = ''
}
async function readEntry(entry: DirectoryEntry, prefix = ''): Promise<UploadEntry[]> {
  if (isIgnoredUploadSegment(entry.name)) return []
  const path = prefix + entry.name
  if (entry.isFile)
    return [{ file: await new Promise<File>((resolve, reject) => entry.file(resolve, reject)), path }]
  const reader = entry.createReader(),
    children: DirectoryEntry[] = []
  while (true) {
    const batch = await new Promise<DirectoryEntry[]>((resolve, reject) =>
      reader.readEntries(resolve, reject),
    )
    if (!batch.length) break
    children.push(...batch)
  }
  const results: UploadEntry[] = []
  for (const child of children) results.push(...(await readEntry(child, `${path}/`)))
  return results
}
async function dropFolder(event: DragEvent) {
  dragging.value = false
  if (!event.dataTransfer || publishing.value) return
  const entries = Array.from(event.dataTransfer.items)
    .map((item) => item.webkitGetAsEntry() as unknown as DirectoryEntry | null)
    .filter((entry): entry is DirectoryEntry => !!entry)
  const fallbackFiles = Array.from(event.dataTransfer.files)
  collecting.value = true
  try {
    if (!entries.length) {
      setFiles(fallbackFiles.map((file) => ({ file, path: file.name })))
      return
    }
    const result: UploadEntry[] = []
    for (const entry of entries) {
      const nested = await readEntry(entry)
      if (entries.length === 1 && entry.isDirectory) {
        inferName(entry.name)
        result.push(...nested.map((file) => ({ ...file, path: file.path.slice(entry.name.length + 1) })))
      } else result.push(...nested)
    }
    setFiles(result)
  } catch {
    fileError.value = '无法读取文件夹，请点击选择文件夹重试。'
  } finally {
    collecting.value = false
  }
}
async function publish() {
  if (!currentUser.value || publishing.value || collecting.value || publishHint.value) return
  publishError.value = ''
  publishing.value = true
  progress.value = '正在检查技能信息…'
  try {
    if (!updating.value) {
      // The publish API also accepts an existing owner/slug as an update.
      const existing = await api<SkillItem | null>('query', 'skills:getBySlug', {
        ownerHandle: currentUser.value.username, slug: slug.value,
      })
      if (existing) {
        publishError.value = '你已有相同标识符的技能。请修改标识符，或从原技能详情页发布新版本。'
        return
      }
    }
    const uploaded: { path: string; storageId: string; contentType: string }[] = []
    const { url } = await api<{ url: string }>('mutation', 'uploads:generateUploadUrl')
    for (const [index, entry] of files.value.entries()) {
      progress.value = `上传文件 ${index + 1}/${files.value.length}`
      const response = await fetch(apiUrl(url), {
        method: 'POST',
        headers: { 'Content-Type': entry.file.type || 'text/plain' },
        body: entry.file,
      })
      const body = await response.json()
      if (!response.ok) throw new Error(body.error || `上传失败：${entry.path}`)
      uploaded.push({
        path: entry.path,
        storageId: body.storageId,
        contentType: entry.file.type || 'text/plain',
      })
    }
    progress.value = '保存版本…'
    const publishOwner = updating.value && targetOwner.value ? targetOwner.value : currentUser.value.username
    await api('action', 'skills:publishVersion', {
      ...(updating.value && targetSkillId.value ? { skillId: targetSkillId.value } : {}),
      ownerHandle: publishOwner,
      slug: slug.value,
      displayName: displayName.value,
      summary: summary.value,
      category: category.value,
      version: version.value,
      changelog: changelog.value,
      tags: tags.value
        .split(/[,，]/)
        .map((tag) => tag.trim())
        .filter(Boolean),
      acceptLicenseTerms: true,
      ...(effectivePreserve.value ? { preserveExistingFiles: true } : {}),
      files: uploaded,
    })
    dirty.value = false
    await router.push({
      name: 'skill-detail',
      params: { owner: publishOwner, slug: slug.value },
      query: { version: version.value },
    })
  } catch (e) {
    publishError.value = e instanceof Error ? e.message : '发布失败，请稍后重试。'
  } finally {
    publishing.value = false
  }
}
</script>
<style scoped>
.publish-page {
  max-width: 1110px;
  padding-bottom: 65px;
}
.page-heading {
  padding: 0 0 22px;
}
.publish-columns {
  display: grid;
  min-width: 0;
  grid-template-columns: 1fr 1.1fr;
  gap: 24px;
}
.panel-heading {
  margin: 0;
  padding: 14px 22px;
  font-size: 15px;
}
.panel-heading > span {
  margin-left: auto;
  font: 12px var(--font-mono);
  color: var(--ink-soft);
}
.publish-fields {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.field b {
  color: var(--ink-soft);
  font-size: 12px;
}
.field input[readonly] {
  background: #f8f5fa;
  color: var(--ink-soft);
}
.publish-upload-column {
  min-width: 0;
}
.upload-dropzone {
  border: 1px dashed #dcd1e9;
  border-radius: 10px;
  background: #fcfafe;
  min-height: 275px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 25px 13px;
  transition: background 0.2s;
}
.upload-dropzone.dragging {
  background: #f3e9fc;
  border-color: #ad89ca;
}
.upload-icon {
  display: grid;
  place-items: center;
  width: 65px;
  height: 65px;
  background: #f2ebf9;
  color: var(--ink-soft);
  border-radius: 17px;
  margin-bottom: 17px;
}
.upload-dropzone strong {
  font-size: 16px;
  color: var(--ink-soft);
  font-weight: 550;
}
.upload-dropzone p {
  font-size: 14px;
  color: var(--ink-soft);
  margin: 9px 0 18px;
}
.upload-dropzone small {
  font-size: 12px;
  color: var(--ink-soft);
  margin-top: 18px;
}
.upload-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
}
.upload-dropzone .button {
  font-size: 14px;
  color: var(--ink-soft);
}
.upload-files {
  margin-top: 22px;
}
.upload-files-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  font-size: 12px;
  color: var(--ink-soft);
}
.upload-files-heading button {
  border: 0;
  background: none;
  color: var(--ink-soft);
  font-size: 12px;
}
.upload-file-list {
  max-height: 360px;
  overflow-y: auto;
}
.upload-file {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 11px 0;
  color: var(--ink-soft);
  border-bottom: 1px solid #f1eaf7;
}
.upload-file > span {
  flex: 1;
  overflow-wrap: anywhere;
  font-size: 12px;
}
.upload-file small {
  font: 12px var(--font-mono);
  color: var(--ink-soft);
  white-space: nowrap;
}
.upload-file button {
  border: 0;
  background: none;
  color: var(--ink-soft);
  padding: 3px;
}
.upload-notice {
  margin-top: 15px;
  margin-bottom: 0;
  font-size: 12px;
  align-items: flex-start;
}
.upload-notice > svg {
  flex-shrink: 0;
  margin-top: 2px;
}
.upgrade-preserve-body,
.preflight-errors-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.upgrade-preserve-body p {
  margin: 0;
  line-height: 1.5;
}
.preserve-toggle {
  display: flex;
  align-items: center;
  gap: 7px;
  cursor: pointer;
  font-weight: 500;
}
.preserve-toggle input {
  accent-color: var(--accent);
  width: 13px;
  height: 13px;
  flex-shrink: 0;
}
.preserve-remove-warning {
  font-weight: 500;
}
.missing-file-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 120px;
  overflow-y: auto;
}
.missing-file-chips code {
  font: 11px var(--font-mono);
  padding: 2px 7px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(116, 93, 147, 0.22);
  overflow-wrap: anywhere;
}
.preflight-errors ul {
  margin: 0;
  padding-left: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  line-height: 1.5;
}
.publish-guide {
  display: flex;
  gap: 12px;
  padding: 23px 10px;
  color: var(--ink-soft);
}
.publish-guide > svg {
  flex-shrink: 0;
  margin-top: 1px;
}
.publish-guide strong {
  font-size: 14px;
  font-weight: 500;
}
.publish-guide p {
  font-size: 13px;
  color: var(--ink-soft);
  line-height: 2;
  margin: 8px 0 0;
}
.publish-bottom {
  margin-top: 26px;
  border-top: 1px solid var(--line);
  padding-top: 24px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 20px;
}
.publish-license {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--ink-soft);
  font-size: 12px;
  cursor: pointer;
}
.publish-license input {
  accent-color: var(--accent);
  width: 13px;
  height: 13px;
  flex-shrink: 0;
}
.publish-hint {
  align-self: center;
  margin-right: 6px;
  color: var(--ink-soft);
  font-size: 12px;
}
.publish-guide-warning {
  margin-top: 8px;
  color: var(--status-warning-fg);
}
.publish-bottom > div {
  display: flex;
  gap: 14px;
}
.publish-bottom .button {
  font-size: 14px;
}
@media (min-width: 901px) {
  .publish-bottom {
    position: sticky;
    bottom: 0;
    z-index: 2;
    padding: 16px 0;
    background: white;
    box-shadow: 0 -8px 14px #25204405;
  }
  .publish-license,
  .publish-hint {
    font-size: 13px;
  }
  .publish-fields :is(input, select, textarea) {
    scroll-margin-bottom: 100px;
  }
  .publish-form > .notice.error {
    position: sticky;
    bottom: 80px;
    z-index: 1;
  }
}
.mini-spinner {
  width: 13px;
  height: 13px;
  border: 1px solid #ffffff66;
  border-top-color: white;
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}
.publish-form > .notice {
  margin-top: 20px;
}
@media (max-width: 800px) {
  .publish-columns {
    grid-template-columns: 1fr;
    gap: 20px;
  }
  .publish-bottom {
    flex-direction: column;
    align-items: flex-start;
  }
  .publish-bottom > div {
    align-self: flex-end;
  }
  .page-heading h1 {
    font-size: 26px;
  }
}
.upload-dropzone strong {
  color: var(--ink);
}
.upload-icon,
.field b {
  color: var(--accent);
}
</style>
