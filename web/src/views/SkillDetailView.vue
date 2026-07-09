<template>
  <div v-if="loading" style="display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 100px 0; color: var(--ink-soft); font-size: 1.1rem; gap: var(--space-3);">
    <div class="spinner"></div>
    <p>正在加载技能详情...</p>
  </div>

  <div v-else-if="error" style="display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 100px 0; color: var(--ink-soft); text-align: center;">
    <h2 style="font-size: var(--fs-lg); font-weight: 600; color: var(--ink); margin-bottom: var(--space-2);">加载技能失败</h2>
    <p>{{ error }}</p>
    <router-link to="/" class="github-sign-in-button mt-4" style="text-decoration: none; height: 36px; display: inline-flex; align-items: center;">返回首页</router-link>
  </div>

  <main v-else class="section detail-page-section skill-detail-page">
    <div class="skill-detail-stack">

      <!-- 审核状态提示条 -->
      <div v-if="skill?.approvalStatus === 'pending'" class="approval-banner pending">
        <svg xmlns="http://www.w3.org/2000/svg" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/></svg>
        <span><strong>审核中</strong> — 该技能正在等待管理员审核，审核通过后将对所有用户公开展示。</span>
      </div>
      <div v-else-if="skill?.approvalStatus === 'rejected'" class="approval-banner rejected">
        <svg xmlns="http://www.w3.org/2000/svg" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><line x1="15" y1="9" x2="9" y2="15"/><line x1="9" y1="9" x2="15" y2="15"/></svg>
        <span><strong>已拒绝</strong> — 该技能未通过审核，请修改后重新发布。</span>
      </div>

      <!-- Skill Hero Section -->
      <div class="skill-hero">
        <div class="skill-hero-top">
          <div class="skill-hero-layout has-sidebar">
            
            <!-- Left Side: Main Info Header -->
            <div class="skill-hero-main">
              <div class="skill-hero-title">
                
                <!-- Breadcrumbs -->
                <nav class="skill-hero-breadcrumbs" aria-label="Skill breadcrumbs">
                  <router-link to="/">skills</router-link>
                  <span aria-hidden="true">/</span>
                  <a href="#">{{ owner }}</a>
                  <span aria-hidden="true">/</span>
                  <a href="#" aria-current="page">{{ skill?.slug }}</a>
                </nav>

                <div class="skill-hero-heading-stack">
                  
                  <!-- Display Title -->
                  <div class="skill-hero-title-row">
                    <h1 class="skill-page-title">{{ skill?.displayName }}</h1>
                    <span class="skill-title-badges">
                      <span class="badge compact" style="font-family: var(--font-mono); margin-left: 8px;">
                        v{{ selectedVersion?.version || '1.0.0' }}
                      </span>
                    </span>
                  </div>

                  <!-- Tags -->
                  <div v-if="skill?.tags?.length" class="skill-hero-topic-list" aria-label="标签" style="margin-top: 6px; display: flex; flex-wrap: wrap; gap: 6px;">
                    <span v-for="tag in skill.tags" :key="tag" class="skill-hero-topic">{{ tag }}</span>
                  </div>

                </div><!-- /skill-hero-heading-stack -->
              </div><!-- /skill-hero-title -->
            </div><!-- /skill-hero-main -->

            <!-- Lower Layout Main + Sidebar -->
            <div class="skill-hero-lower has-sidebar">
              
              <!-- Left Content Workspace (Documentation, Skill Card, Files, Versions) -->
              <div class="skill-hero-main-extra">
                <div class="tab-card detail-mobile-tabs skill-detail-tabs-card">
                  
                  <div class="tab-header" role="tablist">
                    <!-- Tab 1: SKILL.md -->
                    <button 
                      type="button"
                      :class="['tab-button', activeTab === 'readme' ? 'is-active' : '']"
                      @click="selectTab('readme')"
                    >
                      SKILL.md
                    </button>


                    <!-- Tab 3: Files -->
                    <button 
                      type="button"
                      :class="['tab-button', activeTab === 'files' ? 'is-active' : '']"
                      @click="selectTab('files')"
                    >
                      Files
                    </button>

                    <!-- Tab 4: Versions -->
                    <button 
                      type="button"
                      :class="['tab-button', activeTab === 'versions' ? 'is-active' : '']"
                      @click="selectTab('versions')"
                    >
                      Versions
                    </button>
                  </div>

                  <div class="tab-body-container" style="margin-top: 10px;">
                    
                    <!-- Tab Body 1: SKILL.md (Documentation) -->
                    <div v-if="activeTab === 'readme'" class="tab-body skill-readme-body" role="tabpanel">
                      <div v-if="readmeLoading" style="display: flex; align-items: center; justify-content: center; padding: 40px; color: var(--ink-soft);">
                        正在加载 SKILL.md...
                      </div>
                      <div v-else-if="readmeContent" class="markdown" v-html="renderedMarkdown"></div>
                      <div v-else class="empty-state" style="padding: var(--space-6) var(--space-4); text-align: center; color: var(--ink-soft);">
                        <p class="empty-state-title" style="font-weight: 600; color: var(--ink); margin-bottom: 4px;">暂无 SKILL.md</p>
                        <p class="empty-state-body">该技能尚未包含说明文档。</p>
                      </div>
                    </div>


                    <!-- Tab Body 3: Files Browser -->
                    <div v-if="activeTab === 'files'" class="tab-body skill-files-panel" role="tabpanel">
                      <div :class="['file-browser', activeFilePath ? 'is-viewing-file' : '']">
                        
                        <!-- File Viewer -->
                        <div v-if="activeFilePath" class="file-viewer" style="min-height: 380px;">
                          <div class="file-viewer-header">
                            <button class="file-viewer-back" type="button" @click="activeFilePath = ''">
                              ← 返回
                            </button>
                            <div class="file-viewer-title">
                              <span class="file-viewer-filename">{{ activeFilePath.split('/').pop() }}</span>
                              <span class="file-viewer-title-sep">·</span>
                              <span class="file-viewer-size">{{ formatBytes(activeFileMeta?.size || 0) }}</span>
                            </div>
                          </div>
                          
                          <div class="file-viewer-body" style="max-height: 520px; overflow-y: auto;">
                            <div v-if="fileLoading" style="display: flex; align-items: center; justify-content: center; padding: 40px; color: var(--ink-soft);">
                              正在加载文件内容...
                            </div>
                            <pre v-else class="file-viewer-code" style="margin: 0; padding: 16px; font-family: var(--font-mono); font-size: 13px; line-height: 1.5; overflow-x: auto; color: var(--ink);">{{ fileContent }}</pre>
                          </div>
                          
                          <div v-if="activeFileMeta" class="file-viewer-meta">
                            <span class="file-viewer-hash">SHA-256: {{ activeFileMeta.sha256 }}</span>
                          </div>
                        </div>

                        <!-- Files list tree -->
                        <div v-else class="file-list">
                          <div class="file-list-header">
                            <h3 class="section-title" style="margin: 0; font-size: 15px; font-weight: 700;">文件列表</h3>
                            <span class="file-list-count">共 {{ selectedVersion?.files?.length || 0 }} 个文件</span>
                          </div>
                          <div class="file-list-body" style="margin-top: 12px; display: grid; gap: 1px;">
                            <div v-for="node in flattenedFileTree" :key="node.path">
                              <!-- Directory Node -->
                              <div 
                                v-if="node.isDir" 
                                class="file-tree-directory"
                                :style="{ '--file-tree-level': node.level }"
                              >
                                <svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" class="lucide lucide-folder" style="margin-top: 2px;"><path d="M4 20h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.93a2 2 0 0 1-1.66-.9l-.82-1.2A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2z"/></svg>
                                <span class="file-tree-name">{{ node.name }}</span>
                              </div>

                              <!-- File Node -->
                              <button
                                v-else
                                type="button"
                                :class="['file-tree-file', node.path.toLowerCase() === 'skill.md' ? 'is-primary' : '']"
                                :style="{ '--file-tree-level': node.level }"
                                @click="loadFileContent(node.path)"
                              >
                                <svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" class="lucide lucide-file-text" style="margin-top: 2px;"><path d="M14.5 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7.5L14.5 2z"/><polyline points="14 2 14 8 20 8"/><line x1="16" y1="13" x2="8" y2="13"/><line x1="16" y1="17" x2="8" y2="17"/><polyline points="10 9 9 9 8 9"/></svg>
                                <span class="file-tree-name-wrap">
                                  <span class="file-tree-name">{{ node.name }}</span>
                                  <span v-if="node.path.toLowerCase() === 'skill.md'" class="file-tree-main-badge" style="margin-left: 6px;">main</span>
                                </span>
                                <span class="file-meta" style="font-family: var(--font-mono); font-size: 12px; color: var(--ink-soft);">
                                  {{ formatBytes(node.size) }}
                                </span>
                              </button>
                            </div>
                          </div>
                        </div>

                      </div>
                    </div>

                    <!-- Tab Body 4: Versions list -->
                    <div v-if="activeTab === 'versions'" class="tab-body skill-versions-panel" role="tabpanel">
                      <div class="skill-versions-header">
                        <h2>版本历史</h2>
                      </div>
                      <div class="skill-versions-scroll">
                        <div class="skill-versions-list skill-versions-list-without-checks">
                          <div class="skill-versions-column-header" aria-hidden="true">
                            <span>版本号</span>
                            <span>发布时间</span>
                            <span class="skill-versions-column-header-download">下载</span>
                          </div>
                          
                          <div v-for="v in versions" :key="v._id" class="skill-version-release">
                            <div class="skill-version-release-summary" style="display: grid; grid-template-columns: 100px 1fr auto; align-items: center; padding: 12px 16px; border-bottom: 1px solid var(--line);">
                              <span class="skill-version-release-version" style="font-family: var(--font-mono); font-weight: 700; color: var(--ink);">v{{ v.version }}</span>
                              <span class="skill-version-release-meta" style="font-size: 12px; color: var(--ink-soft);">发布于 {{ formatDate(v.createdAt) }}</span>
                              <div class="skill-version-release-cell" style="display:flex;align-items:center;gap:8px;">
                                <span v-if="v._id === selectedVersionId" class="version-release-channel-badge" style="background: var(--accent); color: white; padding: 2px 8px; border-radius: 99px; font-size: 11px;">当前版本</span>
                                <button class="version-download-link" type="button" @click="downloadVersion(v)">下载</button>
                              </div>
                            </div>
                          </div>

                        </div>
                      </div>
                    </div>

                  </div>

                </div>
              </div>

              <!-- Right Content Sidebar -->
              <aside class="skill-hero-sidebar">
                <div class="skill-hero-sidebar-stack" style="display: grid; gap: 16px;">
                  
                  <!-- Star band action -->
                  <div class="skill-sidebar-star-band detail-hero-summary-row">
                    <button type="button" class="skill-sidebar-action-link skill-sidebar-star-action" disabled style="cursor: default;">
                      ⭐ 收藏 <span class="skill-action-count">1</span>
                    </button>
                  </div>

                  <!-- Sidebar stats grid -->
                  <div class="detail-sidebar-stats">
                    <dl class="sidebar-metadata sidebar-metadata-compact skill-sidebar-deferred-metadata" aria-label="Skill metadata">
                      
                      <!-- Downloads -->
                      <div class="sidebar-metadata-row sidebar-metadata-row-large">
                        <dt class="sidebar-metadata-label">下载量</dt>
                        <dd class="sidebar-metadata-value">0</dd>
                      </div>

                      <!-- Repository -->
                      <div class="sidebar-metadata-row">
                        <dt class="sidebar-metadata-label">代码仓库</dt>
                        <dd class="sidebar-metadata-value">暂无</dd>
                      </div>

                      <!-- Creator -->
                      <div class="sidebar-metadata-row">
                        <dt class="sidebar-metadata-label">发布者</dt>
                        <dd class="sidebar-metadata-value">
                          <div class="user-badge" style="display: flex; align-items: center; gap: 8px;">
                            <span class="user-badge-avatar" style="width: 20px; height: 20px; border-radius: 50%; background: var(--accent); color: white; display: flex; align-items: center; justify-content: center; font-size: 10px; font-weight: 700;">
                              {{ owner.slice(0, 2).toUpperCase() }}
                            </span>
                            <span class="user-badge-name">@{{ owner }}</span>
                          </div>
                        </dd>
                      </div>

                      <!-- Grid: Last updated / current version -->
                      <div class="sidebar-metadata-grid">
                        <div class="sidebar-metadata-row">
                          <dt class="sidebar-metadata-label">最近更新</dt>
                          <dd class="sidebar-metadata-value">{{ timeAgo(skill?.updatedAt) }}</dd>
                        </div>
                        <div class="sidebar-metadata-row">
                          <dt class="sidebar-metadata-label">当前版本</dt>
                          <dd class="sidebar-metadata-value">
                            v{{ selectedVersion?.version || '1.0.0' }}
                          </dd>
                        </div>
                      </div>

                      <!-- License -->
                      <div class="sidebar-metadata-row">
                        <dt class="sidebar-metadata-label">开源协议</dt>
                        <dd class="sidebar-metadata-value">MIT-0</dd>
                      </div>

                    </dl>

                    <!-- Version Select Dropdown & Actions -->
                    <div style="margin-top: 16px; border-top: 1px solid var(--line); padding-top: 16px;">
                      <label style="display: block; font-size: 11px; font-weight: 700; text-transform: uppercase; color: var(--ink-soft); margin-bottom: 6px;">
                        切换版本
                      </label>
                      <select 
                        v-model="selectedVersionId" 
                        class="select" 
                        @change="onVersionChange"
                        style="width: 100%; padding: 8px 12px; font-size: 14px; border-radius: 8px; border: 1px solid var(--line); background: var(--surface-muted); color: var(--ink); outline: none; cursor: pointer;"
                      >
                        <option v-for="v in versions" :key="v._id" :value="v._id">
                          v{{ v.version }}
                        </option>
                      </select>

                      <div v-if="isOwner" style="margin-top: 16px;">
                        <button 
                          type="button" 
                          class="btn btn-danger"
                          style="width: 100%; height: 36px; border: 1px solid #d4453a; color: #ff6b6b; background: rgba(212,69,58,0.1); border-radius: 8px; font-weight: 600; cursor: pointer;"
                          @click="showDeleteConfirm = true"
                          :disabled="deleting"
                        >
                          {{ deleting ? '删除中...' : '删除技能包' }}
                        </button>
                      </div>
                    </div>

                  </div>

                </div>
              </aside>

            </div>

          </div>
        </div>
      </div>

    </div>
  </main>

  <!-- 确认删除弹窗 -->
  <div v-if="showDeleteConfirm" class="confirm-dialog-mask" @click.self="showDeleteConfirm = false">
    <div class="confirm-dialog">
      <div class="confirm-dialog-header">
        <div class="confirm-dialog-title-wrapper">
          <div class="confirm-dialog-warning-icon">
            <svg xmlns="http://www.w3.org/2000/svg" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z"/>
              <line x1="12" y1="9" x2="12" y2="13"/>
              <line x1="12" y1="17" x2="12.01" y2="17"/>
            </svg>
          </div>
          <h3>删除技能包</h3>
        </div>
        <button class="confirm-dialog-close" @click="showDeleteConfirm = false">
          <svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
        </button>
      </div>
      <div class="confirm-dialog-body">
        <p class="confirm-dialog-alert-text">
          您确定要永久删除技能包 <strong>{{ skill?.displayName }}</strong> 吗？
        </p>
        <div class="confirm-dialog-warning-box">
          <p class="warning-title">此操作不可逆，删除后将产生以下影响：</p>
          <ul>
            <li>该技能包及其关联的所有版本文件都将被永久清除</li>
            <li>其他用户将无法在平台中搜索、查看或下载该技能包</li>
            <li>已下载/安装此技能包的本地客户端将无法获取后续版本更新</li>
          </ul>
        </div>
      </div>
      <div class="confirm-dialog-footer">
        <button class="confirm-dialog-cancel" @click="showDeleteConfirm = false">取消</button>
        <button class="confirm-dialog-confirm" @click="confirmDelete" :disabled="deleting">
          {{ deleting ? '正在删除...' : '确定删除' }}
        </button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { currentUser } from '../lib/auth'
import MarkdownIt from 'markdown-it'

const md = new MarkdownIt({
  html: true,
  linkify: true,
  typographer: true
})

interface FileMeta {
  path: string;
  size: number;
  sha256: string;
  contentType?: string;
}

interface Version {
  _id: string;
  skillId: string;
  version: string;
  readmePath: string;
  changelog: string;
  createdAt: number;
  files: FileMeta[];
}

interface Skill {
  _id: string;
  slug: string;
  displayName: string;
  summary: string;
  updatedAt: number;
  tags: string[];
  approvalStatus?: string;
}

interface TreeNode {
  name: string;
  path: string;
  isDir: boolean;
  size: number;
  children: TreeNode[];
}

interface FlattenedNode {
  name: string;
  path: string;
  isDir: boolean;
  size: number;
  level: number;
}

const route = useRoute()
const router = useRouter()

const owner = ref(route.params.owner as string)
const slug = ref(route.params.slug as string)

const loading = ref(true)
const error = ref<string | null>(null)
const skill = ref<Skill | null>(null)
const versions = ref<Version[]>([])
const selectedVersionId = ref<string>('')
const activeTab = ref<'readme' | 'files' | 'versions'>('readme')
const deleting = ref(false)

const activeFilePath = ref<string>('')
const fileContent = ref<string | null>(null)
const fileLoading = ref(false)

const readmeContent = ref<string | null>(null)
const readmeLoading = ref(false)


const isOwner = computed(() => {
  return currentUser.value && (currentUser.value.username === owner.value || currentUser.value.role === 'admin')
})

const selectedVersion = computed(() => {
  return versions.value.find(v => v._id === selectedVersionId.value) || null
})

const activeFileMeta = computed(() => {
  if (!selectedVersion.value || !activeFilePath.value) return null
  return selectedVersion.value.files.find(f => f.path === activeFilePath.value) || null
})


const selectTab = (tab: 'readme' | 'files' | 'versions') => {
  activeTab.value = tab
}


// Build hierarchical file tree from flat paths
const buildFileTree = (files: FileMeta[]): TreeNode[] => {
  const root: TreeNode[] = []
  
  for (const file of files) {
    const parts = file.path.split('/')
    let currentLevel = root
    let accumulatedPath = ''
    
    for (let i = 0; i < parts.length; i++) {
      const part = parts[i]
      accumulatedPath = accumulatedPath ? `${accumulatedPath}/${part}` : part
      const isLast = i === parts.length - 1
      
      let existingNode = currentLevel.find(n => n.name === part)
      if (!existingNode) {
        existingNode = {
          name: part,
          path: accumulatedPath,
          isDir: !isLast,
          size: isLast ? file.size : 0,
          children: []
        }
        currentLevel.push(existingNode)
      }
      
      if (!isLast) {
        currentLevel = existingNode.children
      }
    }
  }
  
  // Sort: directories first, then files alphabetically
  const sortTree = (nodes: TreeNode[]) => {
    nodes.sort((a, b) => {
      if (a.isDir && !b.isDir) return -1
      if (!a.isDir && b.isDir) return 1
      return a.name.localeCompare(b.name)
    })
    for (const node of nodes) {
      if (node.isDir) {
        sortTree(node.children)
      }
    }
  }
  
  sortTree(root)
  return root
}

// Flatten file tree to linear representation with level markers
const flattenFileTree = (nodes: TreeNode[], level = 0): FlattenedNode[] => {
  const result: FlattenedNode[] = []
  for (const node of nodes) {
    result.push({
      name: node.name,
      path: node.path,
      isDir: node.isDir,
      size: node.size,
      level
    })
    if (node.isDir && node.children.length > 0) {
      result.push(...flattenFileTree(node.children, level + 1))
    }
  }
  return result
}

const flattenedFileTree = computed(() => {
  if (!selectedVersion.value || !selectedVersion.value.files) return []
  const tree = buildFileTree(selectedVersion.value.files)
  return flattenFileTree(tree)
})

const renderedMarkdown = computed(() => {
  if (!readmeContent.value) return ''
  return md.render(readmeContent.value)
})


const fetchSkillData = async () => {
  loading.value = true
  error.value = null
  try {
    const t = localStorage.getItem('prompthub.token')
    const authHeaders: Record<string, string> = { 'Content-Type': 'application/json' }
    if (t) authHeaders['Authorization'] = `Bearer ${t}`

    // 1. Fetch skill details
    const detailRes = await fetch('/api/convex/query', {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({
        path: 'skills:getBySlug',
        args: { slug: slug.value, ownerHandle: owner.value }
      })
    })
    if (!detailRes.ok) throw new Error('Skill not found')
    const detailData = await detailRes.json()
    if (!detailData || !detailData.skill) {
      throw new Error('Skill not found')
    }
    skill.value = detailData.skill

    // 2. Fetch versions list
    const versionsRes = await fetch('/api/convex/query', {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({
        path: 'skills:listVersions',
        args: { skillId: detailData.skill._id }
      })
    })
    if (versionsRes.ok) {
      versions.value = await versionsRes.json()
      // Default to latest version
      if (versions.value.length > 0) {
        // Sort descending by creation date
        versions.value.sort((a, b) => b.createdAt - a.createdAt)
        selectedVersionId.value = versions.value[0]._id
        // 不默认打开任何文件，让用户自行点击选择
        activeFilePath.value = ''
        fileContent.value = null
        // 独立加载 readme tab 的内容
        await loadReadmeContent(versions.value[0]._id, versions.value[0].files || [])
      }
    }
  } catch (err: any) {
    console.error('Fetch skill details error:', err)
    error.value = err.message || 'Failed to load skill details.'
  } finally {
    loading.value = false
  }
}

const onVersionChange = async () => {
  // 切换版本时清空已选文件，不默认打开任何文件
  activeFilePath.value = ''
  fileContent.value = null
  // 刷新 readme
  if (selectedVersion.value) {
    await loadReadmeContent(selectedVersion.value._id, selectedVersion.value.files || [])
  }
}

const loadReadmeContent = async (versionId: string, files: { path: string }[]) => {
  readmeLoading.value = true
  readmeContent.value = null
  // 找 SKILL.md / skills.md / README.md
  const readmeFile = files.find(f => {
    const name = f.path.toLowerCase()
    return name === 'skill.md' || name === 'skills.md' || name === 'readme.md'
  })
  if (!readmeFile) {
    readmeLoading.value = false
    return
  }
  try {
    const t = localStorage.getItem('prompthub.token')
    const headers: Record<string, string> = { 'Content-Type': 'application/json' }
    if (t) headers['Authorization'] = `Bearer ${t}`

    const res = await fetch('/api/convex/action', {
      method: 'POST',
      headers,
      body: JSON.stringify({
        path: 'skills:getFileText',
        args: { versionId, path: readmeFile.path }
      })
    })
    if (res.ok) {
      const body = await res.json()
      readmeContent.value = body.text
    }
  } catch (err) {
    console.error('Load readme error:', err)
  } finally {
    readmeLoading.value = false
  }
}

const loadFileContent = async (filePath: string) => {
  activeFilePath.value = filePath
  fileLoading.value = true
  fileContent.value = null
  try {
    const t = localStorage.getItem('prompthub.token')
    const headers: Record<string, string> = { 'Content-Type': 'application/json' }
    if (t) headers['Authorization'] = `Bearer ${t}`

    const res = await fetch('/api/convex/action', {
      method: 'POST',
      headers,
      body: JSON.stringify({
        path: 'skills:getFileText',
        args: { versionId: selectedVersionId.value, path: filePath }
      })
    })
    if (res.ok) {
      const body = await res.json()
      fileContent.value = body.text
    } else {
      throw new Error('Failed to load file content')
    }
  } catch (err) {
    console.error('Load file error:', err)
    fileContent.value = 'Failed to load content for this file.'
  } finally {
    fileLoading.value = false
  }
}

const showDeleteConfirm = ref(false)

const confirmDelete = async () => {
  deleting.value = true
  try {
    const res = await fetch('/api/convex/mutation', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${localStorage.getItem('prompthub.token') || ''}`
      },
      body: JSON.stringify({
        path: 'skills:setOwnedSkillSoftDeleted',
        args: { skillId: skill.value?._id }
      })
    })
    if (res.ok) {
      showDeleteConfirm.value = false
      router.push('/')
    } else {
      alert('删除失败，请稍后重试。')
    }
  } catch (err) {
    console.error(err)
    alert('删除过程中发生错误，请稍后重试。')
  } finally {
    deleting.value = false
  }
}

const timeAgo = (timestamp?: number) => {
  if (!timestamp) return ''
  const seconds = Math.floor((Date.now() - timestamp) / 1000)
  if (seconds < 60) return 'just now'
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) return `${minutes}m ago`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours}h ago`
  const days = Math.floor(hours / 24)
  if (days < 30) return `${days}d ago`
  const months = Math.floor(days / 30)
  return `${months}mo ago`
}

const formatDate = (timestamp: number) => {
  if (!timestamp) return ''
  const date = new Date(timestamp)
  return date.toLocaleDateString('zh-CN', { month: 'long', day: 'numeric', year: 'numeric' })
}

const downloadVersion = async (version: Version) => {
  const encoder = new TextEncoder()
  const chunks: BlobPart[] = []
  const t = localStorage.getItem('prompthub.token')
  const headers: Record<string, string> = { 'Content-Type': 'application/json' }
  if (t) headers['Authorization'] = `Bearer ${t}`

  for (const file of version.files || []) {
    const res = await fetch('/api/convex/action', {
      method: 'POST',
      headers,
      body: JSON.stringify({
        path: 'skills:getFileText',
        args: { versionId: version._id, path: file.path }
      })
    })
    if (!res.ok) throw new Error('下载失败')
    const body = await res.json()
    addTarFile(chunks, file.path, encoder.encode(body.text || ''))
  }
  chunks.push(new Uint8Array(1024))
  const blob = new Blob(chunks, { type: 'application/x-tar' })
  const link = document.createElement('a')
  link.href = URL.createObjectURL(blob)
  link.download = `${skill.value?.slug || 'skill'}-v${version.version}.tar`
  link.click()
  URL.revokeObjectURL(link.href)
}

const addTarFile = (chunks: BlobPart[], path: string, content: Uint8Array) => {
  const header = new Uint8Array(512)
  writeTarText(header, 0, 100, path)
  writeTarText(header, 100, 8, '0000644')
  writeTarText(header, 108, 8, '0000000')
  writeTarText(header, 116, 8, '0000000')
  writeTarText(header, 124, 12, content.length.toString(8).padStart(11, '0'))
  writeTarText(header, 136, 12, Math.floor(Date.now() / 1000).toString(8).padStart(11, '0'))
  header.fill(32, 148, 156)
  header[156] = '0'.charCodeAt(0)
  writeTarText(header, 257, 6, 'ustar')
  writeTarText(header, 263, 2, '00')
  const checksum = header.reduce((sum, byte) => sum + byte, 0)
  writeTarText(header, 148, 8, checksum.toString(8).padStart(6, '0') + '\0 ')
  chunks.push(toArrayBuffer(header), toArrayBuffer(content))
  const padding = (512 - (content.length % 512)) % 512
  if (padding) chunks.push(toArrayBuffer(new Uint8Array(padding)))
}

const writeTarText = (target: Uint8Array, offset: number, length: number, value: string) => {
  const bytes = new TextEncoder().encode(value)
  target.set(bytes.slice(0, length), offset)
}

const toArrayBuffer = (bytes: Uint8Array) => {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer
}


onMounted(() => {
  fetchSkillData()
})

const formatBytes = (bytes: number) => {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return parseFloat((bytes / Math.pow(k, i)).toFixed(1)) + ' ' + sizes[i]
}
</script>

<style scoped>
.spinner {
  width: 32px;
  height: 32px;
  border: 2px solid var(--line);
  border-top-color: var(--ink);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

.version-download-link {
  height: 28px;
  padding: 0 10px;
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--surface);
  color: var(--ink);
  text-decoration: none;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}

.version-download-link:hover {
  background: var(--hover-bg);
}

.approval-banner {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  border-radius: 10px;
  font-size: 13px;
  line-height: 1.5;
  margin-bottom: 20px;
}
.approval-banner svg {
  flex-shrink: 0;
}
.approval-banner.pending {
  background: #fef3c7;
  color: #92400e;
  border: 1px solid #fde68a;
}
.approval-banner.rejected {
  background: #fee2e2;
  color: #991b1b;
  border: 1px solid #fecaca;
}

/* Custom Confirmation Dialog */
.confirm-dialog-mask {
  position: fixed;
  inset: 0;
  z-index: 1000;
  background: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  backdrop-filter: blur(4px);
  animation: fade-in 0.2s ease-out;
}

.confirm-dialog {
  width: 100%;
  max-width: 480px;
  background: var(--surface, #fff);
  border: 1px solid var(--line, rgba(0, 0, 0, 0.08));
  border-radius: 16px;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.25);
  overflow: hidden;
  animation: dialog-in 0.2s cubic-bezier(0.16, 1, 0.3, 1);
}

.confirm-dialog-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20px 24px 16px;
  border-bottom: 1px solid var(--line, rgba(0, 0, 0, 0.08));
}

.confirm-dialog-title-wrapper {
  display: flex;
  align-items: center;
  gap: 10px;
}

.confirm-dialog-warning-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: rgba(239, 68, 68, 0.12);
  color: #ef4444;
}

.confirm-dialog-header h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--ink, #111);
}

.confirm-dialog-close {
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
  transition: background 0.15s, color 0.15s;
}

.confirm-dialog-close:hover {
  background: var(--hover-bg, #f3f3f3);
  color: var(--ink, #111);
}

.confirm-dialog-body {
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.confirm-dialog-alert-text {
  font-size: 14px;
  line-height: 1.5;
  color: var(--ink, #333);
  margin: 0;
}

.confirm-dialog-alert-text strong {
  color: #ef4444;
  font-weight: 600;
}

.confirm-dialog-warning-box {
  background: var(--surface-muted, #f8f9fa);
  border-radius: 12px;
  padding: 14px 18px;
  border: 1px solid var(--line, rgba(0, 0, 0, 0.04));
}

.confirm-dialog-warning-box .warning-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink, #444);
  margin: 0 0 8px 0;
}

.confirm-dialog-warning-box ul {
  margin: 0;
  padding-left: 20px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.confirm-dialog-warning-box li {
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--ink-soft, #666);
}

.confirm-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding: 16px 24px 20px;
  border-top: 1px solid var(--line, rgba(0, 0, 0, 0.08));
}

.confirm-dialog-cancel {
  height: 36px;
  padding: 0 16px;
  border: 1px solid var(--line, rgba(0, 0, 0, 0.12));
  border-radius: 8px;
  background: transparent;
  color: var(--ink-soft, #555);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}

.confirm-dialog-cancel:hover {
  background: var(--hover-bg, #f3f3f3);
  border-color: var(--line-active, rgba(0, 0, 0, 0.2));
}

.confirm-dialog-confirm {
  height: 36px;
  padding: 0 16px;
  border: none;
  border-radius: 8px;
  background: #ef4444;
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.15s;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 2px 4px rgba(239, 68, 68, 0.2);
}

.confirm-dialog-confirm:hover:not(:disabled) {
  background: #dc2626;
}

.confirm-dialog-confirm:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

@keyframes fade-in {
  from { opacity: 0; }
  to { opacity: 1; }
}

@keyframes dialog-in {
  from { opacity: 0; transform: scale(0.96) translateY(8px); }
  to { opacity: 1; transform: scale(1) translateY(0); }
}
</style>
