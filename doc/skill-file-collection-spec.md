# Skill 文件集合管理 Spec

## 目标

把 tpcoworkhub 的 skill 从单条 `content` 记录升级为“文件集合 + 版本”的模型，基础能力模仿 ClawHub：

- 用户登录后管理自己的 skills。
- 一个 skill 是一个目录/文件集合，根目录必须包含精确大写命名的 `SKILL.md`（历史读取兼容旧 `skills.md`）。
- 每次发布/更新生成一个 skill version。
- 每个 version 保存完整文件列表、文件内容、文件 hash 和 bundle fingerprint。
- Web 支持上传目录/多文件、查看文件树、预览 `SKILL.md`、查看版本。

不做：组织发布者、GitHub 同步、搜索排序、下载统计、AI 审核、安装遥测。这些等基础模型稳定后再加。

已补充：版本撤回 / 回滚 / 对比，以及基于规则的版本级安全扫描，接口见 `API.md`「版本管理」「安全扫描」。

## 概念

### Skill

稳定实体，表示一个可管理的技能包。

字段：

- `id`
- `owner_user_id`
- `slug`：URL 标识，建议小写短横线；公开技能在广场内校验 `slug` 与 `skill_name` 不与其他公开技能冲突。
- `skill_name`：从根目录 `SKILL.md` YAML frontmatter 顶层 `name` 解析的规范名称（缺失时回退到 `slug`），供客户端匹配落盘目录名。
- `display_name`
- `summary`
- `visibility`：`private` / `public`
- `category`
- `tags`
- `latest_version_id`
- `created_at`
- `updated_at`
- `deleted_at`

### Skill Version

一次发布结果，指向一个 skill。

字段：

- `id`
- `skill_id`
- `version`：semver，基础版允许前端手填，默认 `1.0.0`。
- `changelog`
- `fingerprint`：整个文件集合的 hash。
- `readme_path`：`SKILL.md` 或 `skills.md`
- `created_by`
- `created_at`
- `deleted_at`

### Skill Version File

version 内的单个文件。

字段：

- `id`
- `version_id`
- `path`：相对 skill 根目录路径，使用 `/`。
- `size`
- `sha256`
- `content_type`
- `content`：基础版直接存文本；文件变大或要下载 archive 时再改对象存储。
- `created_at`

## 文件规则

上传时服务端必须校验（与桌面端 TP Cowork 校验口径一致）：

- 至少 1 个文件。
- 根目录必须有精确大写命名的 `SKILL.md`（拒绝仅上传小写 `skill.md` 或 `skills.md`）。
- 根目录 `SKILL.md` 与 `toolbox.json` 若含前导 UTF-8 BOM，服务端入库前自动剥离并按剥离后的字节重新计算 `size`、`sha256` 与 `content`。
- `SKILL.md` 必须包含合法 YAML Frontmatter（首尾分隔行精确为 `---`，必填 kebab-case `name` <= 64 与非空 `description`，禁止旧驼峰键 `disableModelInvocation` / `modelInvocable` / `userInvocable`）。
- 剥离围栏代码块和行内代码后的 `SKILL.md` 正文中，所有 `]((scripts|references|assets)/...)` 相对引用必须存在于本次最终版本文件集合中；若存在 `toolbox.json`，校验 `requiredFiles` 全部存在且 `checksums` 与实际文件 SHA-256 一致。
- 更新已有技能时支持传入 `preserveExistingFiles=true` 继承上一版本未重新上传的其余文件，并对合并后的完整文件集合执行全部校验与安全扫描。
- 只接收 UTF-8 文本文件（不含 NUL 字节）。
- 路径不能包含：
  - 空段
  - `.` / `..`
  - 反斜杠 `\`、冒号 `:`、NUL 字符
  - 绝对路径
  - `.git`、`.toolbox-install.json` 或其他以 `.` 开头的隐藏路径段
  - 大小写/NFC 冲突或文件/目录名冲突
- 自动忽略良性本地元数据：
  - `node_modules/`
  - `__pycache__/`
  - `.clawhub/`
  - `.clawdhub/`
  - `.DS_Store` / `Thumbs.db` / `desktop.ini`
  - `skill-card.md`
- 基础版限制：
  - 单文件 <= 1MB
  - 总大小 <= 10MB
  - 文件数 <= 200

## Fingerprint

单文件 hash：

```text
sha256(file bytes)
```

bundle fingerprint：

```text
sha256(join(sort(path + ":" + sha256), "\n"))
```

如果同一个 skill 的最新 version fingerprint 相同，发布接口返回 `unchanged`，不创建新版本。

## 数据库

保留现有 `users`。

新增表：

```sql
CREATE TABLE skill_versions (
  id VARCHAR(64) PRIMARY KEY,
  skill_id VARCHAR(64) NOT NULL,
  version VARCHAR(64) NOT NULL,
  changelog VARCHAR(512),
  fingerprint VARCHAR(64) NOT NULL,
  readme_path VARCHAR(255) NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at BIGINT NOT NULL,
  deleted_at BIGINT,
  UNIQUE KEY uk_skill_versions_skill_version (skill_id, version),
  KEY idx_skill_versions_skill_created (skill_id, created_at)
);

CREATE TABLE skill_version_files (
  id VARCHAR(64) PRIMARY KEY,
  version_id VARCHAR(64) NOT NULL,
  path VARCHAR(512) NOT NULL,
  size BIGINT NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  content_type VARCHAR(128),
  content MEDIUMTEXT NOT NULL,
  created_at BIGINT NOT NULL,
  UNIQUE KEY uk_skill_version_files_path (version_id, path),
  KEY idx_skill_version_files_version (version_id)
);
```

调整 `skills`：

- 新增 `slug`
- 新增 `display_name`
- 新增 `summary`
- 新增 `latest_version_id`
- 新增 `deleted_at`
- 保留老字段但不再以 `content` 作为主模型。

基础版可先不做复杂外键，避免迁移卡住；用服务层校验 owner 和存在性。

## API

### 登录

沿用：

```text
POST /tpcoworkapi/users/login
```

### 我的 skills

```text
GET /tpcoworkapi/skills?pageNum=1&pageSize=20
Authorization: Bearer <token>
```

返回当前用户自己的 skills，默认按 `updated_at DESC`。

### skill 详情

```text
GET /tpcoworkapi/skills/{id}
Authorization: Bearer <token>
```

返回：

- skill 基本信息
- latestVersion
- latestVersion.files 元数据列表，不返回全部 content

### 发布/更新 skill

基础版用 multipart：

```text
POST /tpcoworkapi/skills/publish
Authorization: Bearer <token>
Content-Type: multipart/form-data
```

字段：

- `slug`
- `displayName`
- `version`
- `visibility`
- `category`
- `tags`
- `changelog`
- `files[]`

返回：

```json
{
  "status": "published",
  "skillId": "...",
  "versionId": "...",
  "fingerprint": "...",
  "fileCount": 3
}
```

如果 fingerprint 未变化：

```json
{
  "status": "unchanged",
  "skillId": "...",
  "versionId": "...",
  "fingerprint": "..."
}
```

### 版本列表

```text
GET /tpcoworkapi/skills/{id}/versions
Authorization: Bearer <token>
```

### 文件内容

```text
GET /tpcoworkapi/skill-versions/{versionId}/files?path=SKILL.md
Authorization: Bearer <token>
```

只允许 owner 读取 private skill；public 后续再开放匿名读取。

### 删除 skill

```text
DELETE /tpcoworkapi/skills/{id}
Authorization: Bearer <token>
```

基础版软删除 `skills.deleted_at`。

## Web 页面

基础页面：

- 登录页
- 我的 Skills 列表
- Skill 详情页/右侧面板
- 上传目录/多文件发布表单
- 文件树
- `SKILL.md` Markdown 原文预览
- 版本列表

浏览器上传目录：

- 使用 `<input type="file" webkitdirectory multiple>`
- 如果浏览器不支持目录上传，允许多文件上传。
- 前端传文件原始相对路径；服务端仍必须做路径安全校验。

## 迁移策略

当前已有 `skills.content` 数据时：

- 如果 `content` 不为空，迁移为一个 version。
- 文件路径固定为 `SKILL.md`。
- `display_name` 使用 `name`。
- `slug` 从 `name` 生成，不合法时用 `skill-{id前8位}`。
- `version` 默认 `1.0.0`。

## 实现顺序

1. 数据库表和实体：`SkillVersion`、`SkillVersionFile`。
2. 服务层：路径校验、文本校验、sha256、fingerprint。
3. API：publish、detail、versions、file content。
4. Web：把当前简单表单替换为上传目录 + 文件树预览。
5. 迁移老 `content` 数据。

跳过安全扫描和 GitHub 同步；基础模型先做对。
