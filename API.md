# PromptHub API

**Base URL**: `http://localhost:8080`

## 统一响应

```json
{
  "code": 200,
  "message": "success",
  "data": {}
}
```

## 登录

```text
POST /api/users/login
Content-Type: application/json
```

```json
{
  "username": "admin",
  "passwordHash": "123456"
}
```

成功返回 `data.token` 和 `data.user`。后续请求使用：

```text
Authorization: Bearer <token>
```

## 我的 Skills

```text
GET /api/skills?pageNum=1&pageSize=20
Authorization: Bearer <token>
```

返回当前登录用户的 skill 列表。Skill 是文件集合，不再以 `content` 字段作为主模型。

## Skill 详情

```text
GET /api/skills/{id}
Authorization: Bearer <token>
```

返回：

- `skill`
- `latestVersion`
- `files`：最新版本的文件元数据，不包含正文

## 发布 / 更新 Skill

```text
POST /api/skills/publish
Authorization: Bearer <token>
Content-Type: multipart/form-data
```

字段：

- `slug`
- `displayName`
- `version`
- `changelog`
- `visibility`
- `category`
- `tags`
- `files`

规则：

- 必须上传至少一个文件。
- 根目录必须包含 `SKILL.md` 或 `skills.md`。
- 只支持 UTF-8 文本文件。
- 单文件 <= 1MB，总大小 <= 10MB，文件数 <= 200。
- 路径不能是绝对路径，不能包含 `.`、`..`、隐藏路径段或反斜杠。
- 自动忽略 `.git/`、`node_modules/`、`.clawhub/`、`.clawdhub/`、`skill-card.md`。

成功：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "status": "published",
    "skillId": "skill id",
    "versionId": "version id",
    "fingerprint": "bundle sha256",
    "fileCount": 2
  }
}
```

如果最新版本内容未变化：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "status": "unchanged",
    "skillId": "skill id",
    "versionId": "version id",
    "fingerprint": "bundle sha256",
    "fileCount": 2
  }
}
```

## 版本列表

```text
GET /api/skills/{id}/versions
Authorization: Bearer <token>
```

## 文件内容

```text
GET /api/skill-versions/files?versionId={versionId}&path=SKILL.md
Authorization: Bearer <token>
```

返回单个文件正文：

```json
{
  "path": "SKILL.md",
  "size": 123,
  "sha256": "...",
  "contentType": "text/markdown",
  "content": "# Skill"
}
```

## 删除 Skill

```text
DELETE /api/skills/{id}
Authorization: Bearer <token>
```

基础版为软删除。

## Web

启动服务后访问：

```text
http://localhost:8080/
```

默认测试账号：

```text
admin / 123456
```
