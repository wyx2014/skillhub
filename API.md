# tpcoworkhub API

**Base URL**: `http://localhost:8080`

## 统一响应

```json
{
  "code": 200,
  "message": "success",
  "data": {}
}
```

## TP Cowork 反馈与诊断日志

所有反馈与管理接口（含历史接口 `POST /tpcoworkapi/feedback`）均需携带 `Authorization: Bearer <accessToken>`（服务端实时查库校验账号存在性与角色），并统一返回 `Cache-Control: no-store` 与请求链路单号 `X-Request-Id`。同一账号重试提交时复用同一个 `requestId` 实现幂等。服务端仅负责诊断包安全存储、读取 `manifest.json`（上限 1 MiB）生成轻量摘要并自动关联近 30 分钟内的脱敏服务端异常记录（`server_diagnostic_events`，默认保留 `TPCOWORKHUB_DIAGNOSTIC_RETENTION_DAYS=14` 天）；完整日志由管理员下载后本地查看。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/tpcoworkapi/feedback` | 兼容旧版快速反馈接口（已接入鉴权并绑定当前登录账号，不再允许匿名提交）：`content`（最多 300 字），选填 `images`（最多 4 张 PNG/JPEG/WebP）、`includeLogs`、`appVersion`、`platform` |
| GET | `/tpcoworkapi/feedback/issues` | 分页查询当前用户的历史问题上报（`page`，默认 1，每页 20） |
| POST | `/tpcoworkapi/feedback/issues` | 提交问题上报：`requestId`（UUID）、`content`（最多 4000 字），选填 `contact`（最多 250 字）、`appVersion`、`platform`、`arch`、`osVersion`、`deviceId`、`includeLogs`、`includeSession`、`images`（最多 5 张，每张 <= 2 MiB）、`logArchive`。自动读取 `X-Cowork-Version` / `X-Cowork-Platform` / `X-Cowork-Arch` / `X-Cowork-Device-Id` / `User-Agent` 及客户端 IP，并快照 `cowork_client_sessions`、`model_fallback` 状态及提交前 30 分钟内最近 20 条脱敏服务端诊断事件。响应 `data` 为工单 UUID |
| POST | `/tpcoworkapi/feedback/issues/{id}/attachments/upload` | `multipart/form-data` 二进制直传诊断包与截图（开启懒解析 `resolve-lazily: true`，未鉴权请求不落临时盘）：`logArchive`（选填 ZIP，硬上限 10 MiB / `10,485,760` B，流式落盘校验，支持 ZIP Comment/ZIP64 并拦截路径穿越、超过 200 条目、解压超 64 MiB 或 `manifest.json` 超 1 MiB）、`images`（选填 0–5 张 PNG/JPEG/WebP，单张 <= 2 MiB，魔数校验）、`includeLogs`、`includeSession`、`logStatus`（`uploaded`/`failed`/`not_requested`/`pending`）、`logError`（<= 500 字）。压缩包/单图/条目数/解压总量/`manifest.json` 或 Spring multipart（单文件 12 MB / 请求 25 MB）超限统一由全局 `@RestControllerAdvice` 与控制器返回 **HTTP 413**。单边上传互不清空已有另一类附件，替换在事务提交后清理旧文件。成功返回 `{ id, logStatus, logSizeBytes, imageCount, hasSessionLog, errorCount }` |
| PUT | `/tpcoworkapi/feedback/issues/{id}/attachments` | 向后兼容的 JSON 附件补传接口（仅更新显式传入的 `images` 或 `logArchive` 字段，不清空未传项） |
| POST | `/tpcoworkapi/feedback/feature-requests` | 提交产品需求：`requestId`（UUID）、`content` 和 `solution`（各最多 2000 字）、`contact`（选填） |
| GET | `/tpcoworkapi/admin/feedback` | 管理员列表：`type`（`issue` 或 `feature`）、`page`、`status`、`search`（匹配描述/提交人/工单 ID）、`version`、`platform`、`hasLogs`、`hasErrors`。返回含版本、平台、日志状态与体积、ERROR/WARN 计数、含会话与截图数的摘要 |
| GET | `/tpcoworkapi/admin/feedback/{id}` | 管理员详情：返回基础与设备信息、截图受保护 URL（兼容老数据 Data URL）、日志状态与裁剪标记（`truncated`、`omittedLines`、`omittedTimeRange`）、由 `manifest.json` 和服务端快照生成的轻量 `environmentSummary`、`errorSummary` 与 `manifestMeta`，以及按时间窗（提交前 30 分钟至提交后 2 分钟）与客户端 `topErrors[].requestId` 合并去重后的 `serverEvents`（最多 50 条） |
| GET | `/tpcoworkapi/admin/feedback/{id}/attachments/{attachmentId}` | 管理员读取落盘截图附件流 |
| GET | `/tpcoworkapi/admin/feedback/{id}/logs` | 管理员下载诊断压缩包（同步流式写出并带 `Content-Length`，不修改磁盘原始上传文件）：自动在下载包内追加 `server/skillhub-context.json`（含工单号、时间窗与脱敏 `serverContext`），并在存在关联服务端事件时追加 `server/skillhub-events.jsonl`（每行 1 条 JSON 事件） |
| PUT | `/tpcoworkapi/admin/feedback/{id}/status` | 管理员更新工单状态：`status`（`new`、`in_progress` 或 `closed`） |

管理接口仅管理员可访问。截图仅支持 PNG、JPEG 或 WebP（校验文件魔数）。附件目录总磁盘配额可通过 `TPCOWORKHUB_FEEDBACK_MAX_STORAGE_BYTES` 配置（默认 2 GiB）。

## TP Cowork 在线状态（在线用户）

所有接口均需 `Authorization: Bearer <accessToken>`，响应带 `Cache-Control: no-store`。同时兼容新版本桌面端心跳与未升级老版本的 `GET /tpcoworkapi/client-config`（每 5 分钟刷新）兜底感知；同一账号存在活跃心跳设备时自动抑制 `legacy` 兜底记录。

- **客户端请求头约定**：新版桌面端请求 `GET /tpcoworkapi/client-config`（及其他 Hub 接口）时建议携带 `X-Cowork-Device-Id`（与心跳 `deviceId` 一致，非空且不为 `legacy`）、`X-Cowork-Version`（兼容 `X-App-Version`）、`X-Cowork-Platform`（兼容 `Sec-CH-UA-Platform`）、`X-Cowork-Arch` 与 `User-Agent`（推荐 `TPCowork/<version> (<platform>; <arch>)`）。
- **防僵尸 `legacy` 回退**：当 `GET /tpcoworkapi/client-config` 携带有效 `X-Cowork-Device-Id` 时，服务端直接跳过写入/刷新 `legacy` 兜底记录（未携带该头的纯老客户端仍正常写 `legacy`，兼容同一账号新旧双端混用）；同时 `heartbeat` 与最后一个设备 `offline` 会联动将残留 `legacy` 置为离线，避免退出或心跳超时后在 7 分钟窗口内退化复活为 `legacy`。
- **版本号规整与 UA 兜底**：服务端会自动剥离 `appVersion` 可选前导 `v`/`V`（如 `v0.2.2` → `0.2.2`），并在 `client-config` 缺省自定义头时尝试从 `User-Agent` / `Sec-CH-UA-Platform` 兜底提取版本、系统与架构。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/tpcoworkapi/client/heartbeat` | 桌面端心跳上报：`deviceId`（必填，1–128 字符，不可为 `legacy`）、`appVersion`（自动剥离可选前导 `v`）、`platform`（`macos`/`windows`/`linux`）、`arch`（`arm64`/`x64`）。返回 `{ serverTime, nextIntervalSec, updateSignal }`（始终包含 `updateSignal` 键；有更新且允许放行时返回 `{ hasUpdate, version, forceUpdate, isGray }`，无更新或处于正式版分批等待窗口时返回 `{ hasUpdate: false, version: null, forceUpdate: false, isGray: false }`，缺少合法 `platform`/`arch`/`appVersion` 或计算异常降级时返回 `null`） |
| POST | `/tpcoworkapi/client/offline` | 桌面端退出/关闭/切换账号时上报下线：`deviceId`（必填），立即标记离线并在无其他活跃心跳设备时联动下线残留 `legacy` |
| GET | `/tpcoworkapi/admin/online-users` | 仅管理员可访问。参数 `search`（用户名/设备 ID/IP）、`platform`、`version`。返回 `serverTime`、`summary`（`onlineUsers`、`onlineDevices`、`todayActiveUsers`、`todayPeakOnlineUsers`、`todayPeakOnlineAt`、平台与版本分布）及按上线时间稳定排序的在线用户座位列表 `items` |
| GET | `/tpcoworkapi/admin/online-users/history` | 仅管理员可访问。参数 `startDate`、`endDate`（默认近 30 天含今日，格式 `YYYY-MM-DD`，最大跨度 366 天）。返回区间 KPI（`avgDau`、`dauChangePct` 对比上一等长周期、`maxDau`、`maxDauDate`、`peakOnlineUsers`、`peakOnlineDate`、`peakOnlineAt`、区间独立最大 `peakOnlineDevices`、`totalUniqueUsers` 与 `totalUniqueUsersComplete`，当查询起点早于明细保留期时 `totalUniqueUsers` 返回 `null`）与按天连续零值补齐的 `days[]`（今日实时合并并原子持久化新高） |
| GET | `/tpcoworkapi/admin/online-users/daily-users` | 仅管理员可访问。参数 `date`（默认今日）、`search`（账号/姓名/部门）、`department`、`platform`、`page`（默认 1）、`pageSize`（1–100，默认 20）。关联 `users` 补充 `displayName`、`department`、`role`，返回当日 `summary`、可选 `departments[]`、`recent7dDates[]` 及含 `recent7dActive` 打卡标记的分页列表 `items` |
| GET | `/tpcoworkapi/admin/online-users/export` | 仅管理员可访问。参数 `type`（`summary` / `daily-users` / `range-users`，其中 `range-users` 最大跨度 90 天，超限返回 400）、`startDate`、`endDate`、`date`、`search`、`department`、`platform`。输出 UTF-8 带 BOM CSV（防公式注入转义，`Content-Type: text/csv; charset=UTF-8`，`Content-Disposition` 同时携带 ASCII `filename` 与 UTF-8 `filename*`） |

在线窗口判定：实时心跳（`heartbeat`）为 3 分钟内活跃；老版本配置刷新兜底（`client_config`）为 7 分钟内活跃。每日活跃归档（`cowork_daily_active_users`）按北京时间 00:00 切日，默认保留 `TPCOWORKHUB_DAILY_ACTIVE_RETENTION_DAYS=365` 天（`<= 0` 表示永久保留），每日汇总表（`cowork_daily_online_stats`）永久保留并在每 60 秒采样实时并发峰值、次日 00:01 后自动终态封账。详见[桌面端在线状态接入指南](doc/desktop-presence-integration.md)。

## 登录

```text
POST /tpcoworkapi/users/login
Content-Type: application/json
Authorization: Basic cGlnOlRwYW0xMjM0NTYh
```

```json
{
  "username": "admin",
  "passwordHash": "<AES-CFB Base64 ciphertext>"
}
```

网站继续使用 JSON 登录，不切换 OAuth 表单。用户名先 `trim()`；`passwordHash` 使用 AES-128-CFB、NoPadding 加密后以 Base64 传输，key 为 `thanks,pig4cloud` 的 Latin1 字节，IV 与 key 相同。服务器只在收到上述 Basic 请求头时解密，然后按原有账号密码逻辑校验；无效 Basic 或密文返回通用登录失败，不回退为明文。未携带 Basic 的旧桌面客户端保留原有请求方式，后续业务请求仍使用 Bearer。数据库存储方式不变；固定 key 的前端加密用于协议兼容，不能替代 HTTPS。生产网站仍按网关配置使用双层接口前缀。

成功响应与内网登录接口采用同一结构，使用 `data.accessToken` 和 `data.userInfo`：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "sub": "admin",
    "clientId": "skillhub",
    "iss": "skillhub",
    "tokenType": "Bearer",
    "accessToken": "<access-token>",
    "refreshToken": "<refresh-token>",
    "aud": ["skillhub"],
    "license": "skillhub",
    "nbf": 1793758198,
    "userInfo": {
      "password": null,
      "username": "admin",
      "authorities": [],
      "accountNonExpired": null,
      "accountNonLocked": null,
      "credentialsNonExpired": null,
      "enabled": true,
      "id": "<user-id>",
      "deptId": null,
      "phone": null,
      "name": "admin",
      "attributes": {},
      "role": "admin"
    },
    "scope": ["server"],
    "exp": 1794362998,
    "expiresIn": 604800,
    "iat": 1793758198,
    "jti": "<unique-token-id>"
  }
}
```

`sub` 为用户名，`userInfo.id` 保留 SkillHub 的字符串用户 ID，`role` 保留原有权限。响应不包含密码或密码哈希。`iat`、`nbf`、`exp` 和 `expiresIn` 均以秒为单位；访问凭证默认有效 7 天，延续已有配置。设置 `TPCOWORKHUB_AUTH_TTL_MS=36000000` 可与示例中的 36000 秒有效期一致。`clientId`、`iss` 和 `license` 分别通过 `TPCOWORKHUB_AUTH_CLIENT_ID`、`TPCOWORKHUB_AUTH_ISSUER`、`TPCOWORKHUB_AUTH_LICENSE` 配置，默认使用 SkillHub 自身标识。

后续请求使用：

```text
Authorization: Bearer <accessToken>
```

### 刷新凭证

```text
POST /tpcoworkapi/users/refresh
Content-Type: application/json
```

```json
{ "refreshToken": "<refresh-token>" }
```

成功返回与登录相同的完整结构，重新读取当前用户资料并签发新的访问和刷新凭证。刷新凭证默认有效 30 天，可通过 `TPCOWORKHUB_AUTH_REFRESH_TTL_MS` 配置；它不能作为 Bearer 访问业务接口，访问凭证也不能用于刷新。无效、过期凭证或账号已删除时返回 `code: 401`。刷新凭证采用无状态签名校验，有效期内可重复使用；本次未增加服务端撤销机制。

网站和 tp-coworkdsh 均读取 `accessToken`，客户端同时兼容旧服务的 `token/user` 返回。已有访问凭证继续有效，桌面浏览器授权回传的 `token` 字段装载当前访问凭证。

### 桌面协议登录一次性短码（签发、兑换与状态查询）

测试与生产环境桌面端统一采用「30 秒一次性短码 + `dsh://auth?code=...`」协议登录，短码仅存服务端内存（不建数据库表），默认有效期 30 秒（`TPCOWORKHUB_AUTH_DESKTOP_HANDOFF_TTL_MS`，允许范围 `5000`–`120000` ms），兑换成功后立刻擦除内存中的 `accessToken` 并将 `completed` 状态保留 60 秒供门户轮询感知，所有响应均携带 `Cache-Control: no-store`。

#### 1. 签发短码（门户 `/sso/cowork-redirect` 调用）

```text
POST /tpcoworkapi/users/desktop-handoff-code
Authorization: Bearer <accessToken>
```

需携带有效访问凭证（与 `AuthInterceptor`、`users:me` 校验方式完全一致，拒绝 `refreshToken`，并实时查库校验账号存在）。测试与生产内网网关下，同域前端页面（`/sso/cowork-redirect`）须按 `web/src/lib/api-url.ts` 与 `deploy/nginx-tpcoworkapi.conf` 的双层前缀规则调用 `POST /tpcoworkapi/tpcoworkapi/users/desktop-handoff-code`。服务端将签发者 `userId` 与原始 `accessToken` 原样绑定至 43 位 Base64URL 随机短码并返回：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "code": "<43位base64url>",
    "expiresIn": 30
  }
}
```

未登录或凭证无效返回 HTTP `401`（`{ "code": 401, "message": "未登录或登录已过期", "data": null }`）；并发活跃短码达到内存上限（默认 `10,000`）时先清理已过期与超过 60 秒留存期的条目，若仍满则返回 HTTP `503`。

#### 2. 兑换凭证（TP Cowork 桌面 Host 调用）

```text
POST /tpcoworkapi/users/desktop-handoff-exchange
Content-Type: application/json
```

```json
{ "code": "<43位base64url>" }
```

该接口在 `AuthInterceptor` 中显式放行，无需 `Authorization` 请求头。服务端校验 `code` 匹配 `^[A-Za-z0-9_-]{32,128}$` 并原子单次消费：仅当处于 `pending` 且未过期时返回 HTTP `200` 及 `{ "code": 200, "message": "success", "data": { "accessToken": "<原始access_token>" } }`，同时立刻将内存中的 `accessToken` 擦除为 `null` 并将状态转为 `completed`（留存 60 秒）；格式非法、不存在、已消费或已过期均返回 HTTP `401` 及 `{ "code": 401, "message": "授权码无效或已过期", "data": null }`。

#### 3. 查询短码兑换状态（门户 `/sso/cowork-redirect` 轮询调用）

```text
GET /tpcoworkapi/users/desktop-handoff-status?code=<43位base64url>
Authorization: Bearer <accessToken>
```

受 `AuthInterceptor` 保护并实时查库校验当前登录账号存在（未登录、无效 Token、`refreshToken` 或账号不存在均返回 HTTP `401` + `Cache-Control: no-store`）。测试与生产内网网关下，同域前端页面（`/sso/cowork-redirect`）须按双层前缀规则调用 `GET /tpcoworkapi/tpcoworkapi/users/desktop-handoff-status?code=...`（本地直连 Spring Boot 使用单层 `GET /tpcoworkapi/users/desktop-handoff-status?code=...`）。已登录请求统一返回 HTTP `200` + `Cache-Control: no-store`：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "status": "pending"
  }
}
```

`data.status` 仅取三个小写值：`pending`（本人签发、尚未兑换且在 30 秒 TTL 内）、`completed`（桌面端已完成兑换且在 60 秒状态留存期内）、`expired`（超时未兑换、超过 60 秒留存期、格式非法、不存在或归属其他用户的短码；统一返回 HTTP `200` 以避免泄露他人短码状态及触发前端全局错误提示）。详见[桌面登录说明](doc/desktop-auth.md)。

## 热门 Skills 排行

```text
GET /tpcoworkapi/skills/popular?limit=10
```

公开只读接口，无需登录（已在 `WebConfig` 放行，未登录、无效 Token 或携带普通员工/管理员 Token 均返回同一份公开已过审榜单，绝不混入 `private`、`pending`、`rejected`、软删除或无版本技能）。Query 参数 `limit` 可选，默认 `10`，合法范围钳制为 `[1, 50]`，非法或非正整数回退 `10`。服务端按 `COALESCE(download_count, 0) DESC, updated_at DESC, id ASC` 排序，复用全员共享的 Top 50 内存短缓存（默认 `60` 秒，可通过 `TPCOWORKHUB_SKILLS_POPULAR_CACHE_TTL_SECONDS` 配置），并在技能审核、发版/回滚、元数据更新或删除时主动失效缓存（下载量 `+1` 走短缓存最终一致）。返回标准 `Result<T>` 包装，`data.items` 每条包含 `_id`、`id`、`slug`、`skillName`、`displayName`、`summary`、`description`、`categories`、`tags`、`version`、`latestVersionId`、`downloadCount`、`safetyLevel`、`visibility`、`approvalStatus`、`updatedAt` 与 `ownerHandle`（不查询 `skill_version_files`）。

## 我的 Skills

```text
GET /tpcoworkapi/skills?pageNum=1&pageSize=20
Authorization: Bearer <token>
```

返回当前登录用户的 skill 列表。Skill 是文件集合，不再以 `content` 字段作为主模型。

## Skill 详情

```text
GET /tpcoworkapi/skills/{id}
Authorization: Bearer <token>
```

返回：

- `skill`
- `latestVersion`
- `files`：最新版本的文件元数据，不包含正文

## 发布 / 更新 Skill

```text
POST /tpcoworkapi/skills/publish
Authorization: Bearer <token>
Content-Type: multipart/form-data
```

字段：

- `skillId`：可选；更新已有技能时指定目标技能 ID（作者本人或管理员均可在原 `skillId` 下发布新版本并保留原归属）
- `ownerHandle`：可选；更新已有技能时可指定原技能作者用户名（仅原作者本人或管理员允许）
- `slug`（未传 `skillId` 时必填；传 `skillId` 时须与原技能一致）
- `displayName`
- `summary`：可选，最多 512 字符；留空时从 SKILL.md 提取
- `version`
- `changelog`
- `visibility`：可选；新建技能留空时默认为 `private`，更新已有技能留空时沿用原技能的 `visibility`（不会将已有 `public` 技能覆盖为 `private`）
- `category`
- `tags`
- `preserveExistingFiles`：可选布尔值（默认 `false`）；更新已有技能时设为 `true` 可保留上一版本中未重新上传的其余文件，仅覆盖本次上传的同名文件，并在合并后的完整文件集合上执行全部校验与安全扫描（Convex `skills:publishVersion` 同样支持同名布尔参数）
- `files`

规则：

- 根目录必须包含精确大写命名的 `SKILL.md`（不再接受仅上传小写 `skill.md` 或 `skills.md`；历史已入库记录的只读读取仍保留兼容）。
- 根目录 `SKILL.md` 与 `toolbox.json` 若带有前导 UTF-8 BOM（`EF BB BF`），服务端会在入库前自动剥离并按剥离后的字节重新计算 `size`、`sha256` 与 `content`，保证库内内容、大小、哈希一致且直接兼容桌面端加载。
- 服务端严格校验 `SKILL.md` 的 YAML frontmatter（与 TP Cowork / deepseek-harness 口径一致）：首行与结束分隔行均须精确为 `---`（不允许尾随空格或 `...`），正文为合法 YAML 键值对对象；必须包含匹配 `/^[a-z0-9]+(?:-[a-z0-9]+)*$/` 且长度不超过 64 的 `name` 以及非空 `description`；拒绝旧驼峰键 `disableModelInvocation`、`modelInvocable`、`userInvocable`，并校验 `disable-model-invocation`、`user-invocable` 为布尔值以及 `metadata` 为对象（若存在；包含历史 `metadata.auth` 的技能包直接作为普通元数据放行）。解析出的规范 `name` 作为 `skillName` 在列表与详情 DTO 中返回（历史无 `skillName` 记录在读取时仍回退到 `slug`）。
- 服务端从 `SKILL.md` 正文剥离围栏代码块（```` ``` ```` / `~~~`）与行内代码（`` `...` ``）后，校验所有 `]((scripts|references|assets)/[^)\s]+)` 相对资源引用经安全 URL 解码后均存在于本次最终版本文件集合中。
- 若最终版本文件集合包含 `toolbox.json`，服务端会校验其为合法 JSON 对象、`requiredFiles` 声明的路径全部存在，且 `checksums` 中每个路径的声明值与实际文件 SHA-256 完全一致。
- 创建新的公开技能或审核通过公开上线时，服务端会校验公开库中是否已存在不同 `skillId` 的同 `slug` 或同 `skillName`（忽略大小写）技能；存在冲突时拒绝并返回明确提示，引导原作者或管理员在原技能下发布新版本。同一 `skillId` 下的版本迭代不受此拦截。
- 版本号为稳定语义版本 `主版本.次版本.修订号`，例如 `1.0.0`，不支持前导零或预发布后缀。
- 同一技能的版本号不可重复或覆盖，新版本号必须高于所有已发布的稳定版本。
- 文件内容不变时，使用新版本号仍会创建独立版本，可更新发布说明。
- 每个版本保存独立文件快照；详情页中的文件、文档和下载均与所选版本一致。
- 新版本重新进入审核流程，未通过审核的技能仅作者和管理员可查看。
- 当前审核以整个技能为单位：新版本待审期间，整个技能暂不公开；审核通过后，所有历史版本一并公开。
- 审核拒绝理由保存在 `skill.rejectionReason`，作者和管理员可在详情页查看；重新提交或审核通过时清空旧理由。

- 必须上传至少一个文件。
- 只支持 UTF-8 文本文件（不含 NUL 字节）。
- 单文件 <= 1MB，总大小 <= 10MB，文件数 <= 200（启用 `preserveExistingFiles` 时按合并后的完整文件集合计算）。
- 路径安全对齐 TP Cowork `safeResource()`：拒绝绝对路径、空段、`.`、`..`、反斜杠 `\`、冒号 `:`、NUL 字符、`.git`、`.toolbox-install.json`、其他隐藏路径段，以及大小写/NFC 冲突与文件/目录前缀冲突。
- 自动忽略 `node_modules/`、`__pycache__/`、`.clawhub/`、`.clawdhub/`、`.DS_Store`、`Thumbs.db`、`desktop.ini`、`skill-card.md`。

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
    "fileCount": 2,
    "safetyLevel": "safe",
    "safetyScore": 100,
    "skillName": "my-skill"
  }
}
```

发布前会对全部文件做安全扫描（见下文「安全扫描」）。出现 `critical` 级问题（如私钥、云服务令牌、`rm -rf /`、反弹 Shell）时拒绝发布并返回 400，错误信息列出问题所在的文件和行号。阈值可通过 `TPCOWORKHUB_SCAN_BLOCK_SEVERITY`（`critical` / `high` / `medium` / `low` / `none`）调整。

文件内容未变化但版本号更高时，同样返回 `status: published` 并创建独立版本。重复版本号返回错误。新版本号必须高于该技能**发布过的所有版本**（包括已撤回的版本）。

## 版本列表

```text
GET /tpcoworkapi/skills/{id}/versions
Authorization: Bearer <token>
```

版本对象包含 `safetyLevel`（`safe` / `warning` / `danger`，未扫描时为 `null`）、`safetyScore`（0–100）和 `scannedAt`。

## 版本管理

以下写操作仅作者本人和管理员可执行。

### 撤回版本

```text
DELETE /tpcoworkapi/skill-versions/{versionId}
Authorization: Bearer <token>
```

- 撤回后该版本不可查看、下载；版本号永久占用，不能再次发布。
- 不能撤回技能仅剩的版本（请删除整个技能）。
- 若撤回的是当前版本，自动切换到剩余版本中版本号最高的一个。

### 设为当前版本（回滚）

```text
POST /tpcoworkapi/skill-versions/{versionId}/current
Authorization: Bearer <token>
```

两个接口都返回：

```json
{ "skillId": "...", "currentVersionId": "...", "currentVersion": "1.1.0", "approvalStatus": "pending" }
```

当前版本发生变化时，作者操作会使技能重新进入待审核；管理员操作保留原审核状态。

### 版本对比

```text
GET /tpcoworkapi/skill-versions/diff?from={versionId}&to={versionId}
Authorization: Bearer <token>
```

按文件 sha256 对比，返回 `added`、`removed`（文件元数据）、`modified`（`path`、`fromSize`、`toSize`）和 `unchangedCount`。

## 安全扫描

每个版本发布时自动扫描，结果按版本保存；规则升级（`scannerVersion` 变化）或历史版本首次查看时会自动重新扫描。扫描为基于规则的静态分析，覆盖：

| 类别 | 示例 |
| --- | --- |
| `secret` | 私钥、AWS / GitHub / Slack / AI 服务密钥、硬编码密码（自动忽略 `EXAMPLE`、`your_` 等示例占位值；报告中密钥会打码） |
| `destructive` / `execution` | `rm -rf /`、格式化磁盘、Fork 炸弹、反弹 Shell、`curl … \| sh`、`eval`、`chmod 777`、`sudo` |
| `persistence` | 写入 `~/.bashrc`、`authorized_keys`、crontab、LaunchAgents |
| `sensitive-data` / `network` | 读取 `~/.ssh`、`~/.aws/credentials`、钥匙串；将环境变量外传；webhook.site / ngrok 等外传地址；直连公网 IP |
| `prompt-injection` | “忽略之前的指令”、“不要告诉用户”、绕过安全确认、Markdown 注释中隐藏的指令 |
| `obfuscation` | 双向文本控制字符、零宽字符、超长 Base64、大量转义 |

等级：存在 `critical` / `high` → `danger`；存在 `medium` → `warning`；否则 `safe`。分数从 100 起按问题扣分（critical 40、high 20、medium 8、low 2）。管理员通过 `danger` 技能的审核时需显式确认风险（Convex `skills:approve` 传 `acknowledgeRisk: true`）。

### 读取扫描报告

```text
GET /tpcoworkapi/skill-versions/{versionId}/scan
Authorization: Bearer <token>
```

```json
{
  "scannerVersion": "1",
  "level": "danger",
  "score": 72,
  "scannedAt": 1762761600000,
  "fileCount": 3,
  "counts": { "critical": 0, "high": 1, "medium": 1, "low": 0 },
  "findings": [
    {
      "ruleId": "exec.pipe-to-shell",
      "severity": "high",
      "category": "execution",
      "title": "下载远程脚本并直接执行",
      "path": "install.sh",
      "line": 4,
      "snippet": "curl -fsSL https://example.com/i.sh | bash"
    }
  ],
  "truncated": false
}
```

### 重新扫描

```text
POST /tpcoworkapi/skill-versions/{versionId}/scan
Authorization: Bearer <token>
```

仅作者和管理员。管理员可通过 Convex mutation `admin:rescanAllVersions` 批量重扫全部版本。

### Convex 接口对照

| 类型 | path | 参数 |
| --- | --- | --- |
| mutation | `skills:withdrawVersion` | `versionId` |
| mutation | `skills:setCurrentVersion` | `versionId` |
| query | `skills:diffVersions` | `fromVersionId`, `toVersionId` |
| query | `skills:getScanReport` | `versionId` |
| mutation | `skills:rescanVersion` | `versionId` |
| mutation | `admin:rescanAllVersions` | — |
| mutation | `skills:approve` | `skillId`, `acknowledgeRisk?` |

## Skill 企业内网白名单

`GET /tpcoworkapi/client-config`（正常 New API 模式与模型兜底模式均适用）透出 `skillAuth`，向桌面端下发当前启用的企业内网白名单（`Cache-Control: no-store`）；为兼容旧版客户端，每条规则均归一化为全量 `inject` 与 `tokenForms`，且 `revokedVersionIds` 固定返回空数组 `[]`：

```json
{
  "skillAuth": {
    "version": 1,
    "revision": "1733550000000",
    "targets": [
      {
        "id": "isp-tpasset-com",
        "label": "企业 ISP 网关",
        "schemes": ["https"],
        "hostPattern": "isp.tpasset.com",
        "ports": [],
        "pathPrefixes": ["/"],
        "inject": ["header", "query", "jsonBody"],
        "tokenForms": ["bearer", "raw"],
        "enabled": true
      }
    ],
    "revokedVersionIds": []
  }
}
```

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/tpcoworkapi/admin/skill-auth/policy` | 仅管理员（回库校验角色，`Cache-Control: no-store`）。返回 `{ code: 200, data: { version: 1, revision, targets, updatedBy, updatedAt } }` |
| PUT | `/tpcoworkapi/admin/skill-auth/policy` | 仅管理员。请求体 `{ targets: [...] }`；严格校验主机匹配（禁止 `*` 与单级通配符；`http` 禁止通配符且仅允许回环、RFC1918 私网 IP 或 `TPCOWORKHUB_SKILL_AUTH_INSECURE_HOSTS` 显式主机）、端口与路径前缀（禁止 `..`/`%2e`/`%2f`/`\`/`?`/`#`）；缺省 `id`/`schemes`/`pathPrefixes` 自动补齐，并统一归一化 `inject` 为 `["header","query","jsonBody"]`、`tokenForms` 为 `["bearer","raw"]`，保存后推进 `revision` |

旧版元数据接口 `POST /tpcoworkapi/skills` 与 `PUT /tpcoworkapi/skills` 仅接受受控白名单元数据字段（`displayName` / `name`、`summary` / `description`、`category`、`tags`、`visibility`），忽略并禁止改写 `approvalStatus`、`featured`、`isBuiltin`、`safetyLevel`、`latestVersionId` 等受保护字段。

## 文件内容

```text
GET /tpcoworkapi/skill-versions/files?versionId={versionId}&path=SKILL.md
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
DELETE /tpcoworkapi/skills/{id}
Authorization: Bearer <token>
```

基础版为软删除。

## Plugin 广场

公开只读接口，无需登录。由后端访问可配置的 SkillHub 兼容目录服务，不转发用户凭证。成功响应使用上游目录结构，不包裹 `data`；错误使用 HTTP 状态码和 `{code, message, data}`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/tpcoworkapi/plugins` | 列表，参数 `page`（默认 1）、`pageSize`（默认 24，最大 100）、`q`（最多 200 字符）、`category`、`sort`（`stars` / `updated`） |
| GET | `/tpcoworkapi/plugins/categories` | 分类 `{items: [{key, displayName}]}` |
| GET | `/tpcoworkapi/plugins/{owner}/{name}` | 详情，含 `manifest`、`headSha`、仓库统计等 |
| GET | `/tpcoworkapi/plugins/{owner}/{name}/readme` | UTF-8 纯文本 README |
| GET | `/tpcoworkapi/plugins/{owner}/{name}/install-plan` | 最新安装计划，含固定 commit 的 `source`、`command`、`steps`，不缓存 |

列表响应为 `{items: [...], total, page, pageSize}`。无效筛选返回 400，资源不存在返回 404，安装计划被拒绝返回 409，上游故障返回 502。目录地址通过 `TPCOWORKHUB_PLUGIN_CATALOG_URL` 配置，默认 `https://api.skillhub.cn`。

## MCP 服务管理与客户端下发

所有 MCP 接口均需携带有效的 `Authorization: Bearer <token>` 并返回 `Cache-Control: no-store`；管理端接口均实时校验数据库中的管理员角色。`GET /tpcoworkapi/client-config` 同步返回可选字段 `mcpManaged` 与 `mcpRevision`（在正常模式与模型兜底模式下均有效）。

### 客户端获取已授权 MCP 服务

```text
GET /tpcoworkapi/mcp/my-servers
Authorization: Bearer <token>
```

返回 `{ "managed": true, "revision": "...", "servers": [...] }`：管理员返回所有已启用的 MCP 服务，普通员工返回所属已启用角色关联的已启用 MCP 服务并集（`hub-token` 模式仅下发静态参数与 `hubTokenBindings`，由客户端动态注入登录 Token）。每条服务对象的 `roles` 为去重且按字典序升序排列的小写角色标识数组（`mcp_roles.name`，永不为 `null`）：普通员工仅包含该服务所绑定且已分配给当前账号的已启用角色（绝不透出停用角色或未分配给该用户的角色）；管理员包含该服务在 `mcp_role_servers` 中绑定的所有已启用角色（未绑定任何已启用角色时返回 `[]`）。

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "managed": true,
    "revision": "1765900000000",
    "servers": [
      {
        "name": "juyuan-ds-mcp",
        "displayName": "聚源综合数据",
        "description": "金融数据检索服务",
        "protocolType": "streamableHttp",
        "endpoint": "https://mcp.example.com/mcp",
        "authMode": "fixed",
        "headers": { "X-Api-Key": "..." },
        "query": {},
        "hubTokenBindings": [],
        "timeoutSeconds": 60,
        "roles": ["all_staff", "finance_suite"]
      }
    ]
  }
}
```

### 管理员 MCP 管理接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/tpcoworkapi/admin/mcp/settings` | 读取 MCP 配置摘要（`revision`、`updatedBy`、`updatedAt`、`serverCount`、`enabledServerCount`、`roleCount`）；任何服务或角色变更均单调递增 `revision` |
| GET / POST | `/tpcoworkapi/admin/mcp/servers` | 列表（密钥仅展示 `headerKeys`/`queryKeys`/`hasSecrets`，不回显明文）或新增 MCP 服务 |
| PUT / DELETE | `/tpcoworkapi/admin/mcp/servers/{id}` | 更新（`headers`/`query` 中已有键传 `null` 保留原加密值，省略则移除）或删除服务并级联清理角色绑定 |
| POST | `/tpcoworkapi/admin/mcp/servers/{id}/test` | 服务端发起 Streamable-HTTP MCP 握手与 `tools/list` 探测（支持 JSON/SSE，响应脱敏且不跟随重定向） |
| GET / POST | `/tpcoworkapi/admin/mcp/roles` | 查询（返回准确 SQL `COUNT(*)` 的 `memberCount` / `userCount`）或创建 MCP 角色 |
| PUT / DELETE | `/tpcoworkapi/admin/mcp/roles/{id}` | 更新或删除角色（级联清理服务与员工绑定） |
| PUT | `/tpcoworkapi/admin/mcp/roles/{id}/servers` | 原子替换角色关联的 `serverIds` |
| GET | `/tpcoworkapi/admin/mcp/roles/{id}/candidates` | 服务端分页查询角色候选用户（参数 `q`、`page`、`pageSize`、`membership`/`filter`=`unassigned`/`assigned`/`all`，返回 `items`、`total`、`page`、`pageSize`、`totalPages`、`memberCount`） |
| GET | `/tpcoworkapi/admin/mcp/roles/{id}/members` | 服务端分页查询角色已加入成员（支持 `q`、`page`、`pageSize`，含预授权账号） |
| POST | `/tpcoworkapi/admin/mcp/roles/{id}/members/batch-add` | 批量幂等加入成员（支持 `userIds` 校验存在性及可选 `usernames`，返回 `addedCount`、`skippedCount`、`memberCount`） |
| POST | `/tpcoworkapi/admin/mcp/roles/{id}/members/batch-remove` | 批量移除角色成员（支持 `userIds` / `usernames`，返回 `removedCount`、`skippedCount`、`memberCount`） |
| DELETE | `/tpcoworkapi/admin/mcp/roles/{id}/members/{userId}` | 移除单个角色成员并返回最新 `memberCount` |
| GET / PUT | `/tpcoworkapi/admin/mcp/roles/{id}/users` | 兼容接口：读取或原子替换角色关联的员工 `usernames` |
| GET | `/tpcoworkapi/admin/mcp/users?q=&limit=100` | 兼容接口：按 `username` / `display_name` / `department` 检索员工目录与当前 MCP 角色 |

## 客户端在线更新（Client Releases）

所有客户端在线更新接口均需携带有效 `Authorization: Bearer <token>` 并返回 `Cache-Control: no-store`；管理端接口回库实时校验管理员角色。安装包按 `(platform, arch)` 维度自动保留最近 `TPCOWORKHUB_RELEASE_MAX_RETAINED_PER_TARGET`（默认 5）个仍有安装包的版本（`status <> 'purged'`），自动清理时永不删除处于 `published` 或 `gray` 状态的生效版本，非活跃版本优先彻底删除最旧的 `draft`/`withdrawn`（删磁盘文件、灰度名单与数据库记录），再清理更老的 `archived` 正式版本（删除其磁盘安装包与灰度名单，并将记录 `status` 置为 `purged` 不再占用 5 个安装包名额，同时保留版本号与 `published_at` 历史元数据供强制更新精准计数）。当客户端落后正式版本数超过 `TPCOWORKHUB_RELEASE_FORCE_UPDATE_MAX_LAG`（默认 3，即落后 ≥ 4 个正式版本）时，服务端自动返回 `forceUpdate: true`（管理后台不设手动开关）。详细内网部署说明见 [客户端在线更新与部署指南](doc/client-releases-update.md)。

### 客户端检查更新

```text
GET /tpcoworkapi/client-releases/check?platform=windows&arch=x64&currentVersion=0.1.0-rc.83
Authorization: Bearer <token>
```

按标准 SemVer 2.0.0（支持 `-rc.N` 预发布号，例如 `0.1.0-rc.100 > 0.1.0-rc.99`、`0.1.0 > 0.1.0-rc.99`）在当前 `(platform, arch)` 下汇总两类候选版本：当前登录用户命中的 `gray` 版本与全员 `published` 版本；在所有高于 `currentVersion` 的候选中取语义版本最高的一条返回。`arch` 缺省默认为 `x64`。

响应同时返回自动判定的 `versionsBehind`（落后正式版本数）与 `forceUpdate`（是否强制更新）：服务端仅统计同 `(platform, arch)` 下曾经在 SkillHub 全员正式发布过（`status IN ('published', 'archived', 'purged')` 且 `published_at IS NOT NULL`）的去重版本中 SemVer 严格高于 `currentVersion` 的数量（绝不计入 `draft`、`withdrawn`、`gray` 或未上传的测试跳号，不做版本号差值估算）；当且仅当命中的不是灰度包（`release.isGray == false`）且 `versionsBehind > forceUpdateMaxLag`（默认 `> 3`，由 `TPCOWORKHUB_RELEASE_FORCE_UPDATE_MAX_LAG` 配置）时返回 `forceUpdate: true`，灰度测试包永远返回 `forceUpdate: false`。

有可用更新时返回：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "hasUpdate": true,
    "forceUpdate": false,
    "versionsBehind": 2,
    "release": {
      "id": "...",
      "version": "0.1.0-rc.85",
      "platform": "windows",
      "arch": "x64",
      "fileName": "TP-Cowork-Setup-0.1.0-rc.85.exe",
      "fileSize": 134217728,
      "sha256": "...",
      "releaseNotes": "...",
      "publishedAt": 1765900000000,
      "isGray": false
    }
  }
}
```

无可用更新时返回 `{ "code": 200, "message": "success", "data": { "hasUpdate": false, "release": null, "forceUpdate": false, "versionsBehind": 0 } }`。

### 心跳顺风车更新信号（`POST /tpcoworkapi/client/heartbeat`）

桌面端每 60 秒上报心跳时，服务端在写入在线状态后顺便计算 `updateSignal` 字段返回（JSON 中始终保留 `"updateSignal"` 键，以便客户端区分旧版服务端与新版服务端降级 `null`）。`updateSignal` 结构为 `{ "hasUpdate": boolean, "version": string | null, "forceUpdate": boolean, "isGray": boolean }`：

- **放行与分批规则**：命中当前用户灰度版（`isGray: true`）时 1 分钟内立即放行且 `forceUpdate` 固定为 `false`；命中全员正式版（`published`）时按 `TPCOWORKHUB_RELEASE_ROLLOUT_WINDOW_MINUTES`（默认 `10` 分钟，`0` 表示关闭分批）与 `TPCOWORKHUB_RELEASE_ROLLOUT_BATCHES`（默认 `5` 批）对 `releaseId + ":" + userId` 做 SHA-256 确定性分桶平滑放行（每 2 分钟放行 20%，10 分钟内 100% 覆盖），处于等待窗口内的用户返回 `{ "hasUpdate": false, "version": null, "forceUpdate": false, "isGray": false }`。手动调用 `GET /tpcoworkapi/client-releases/check` 永远不分批。
- **强制更新与异常隔离**：心跳中 `forceUpdate` 沿用与 `/check` 完全一致的「仅统计 SkillHub 正式发布版本（`published`/`archived`/`purged` 且 `published_at` 非空）」口径。服务端按 `(platform, arch)` 维护轻量内存快照缓存（TTL 由 `TPCOWORKHUB_RELEASE_HEARTBEAT_CACHE_TTL_SECONDS` 控制，默认 `30` 秒，设为 `0` 关闭），并在本实例发版/改灰度/撤回/增删版本时主动失效缓存。当客户端未上报合法 `platform`/`arch`/`appVersion` 或更新计算抛出异常时，心跳接口仍正常返回 HTTP 200 且 `updateSignal` 为 `null`，绝不拖挂在线状态上报。

### 客户端流式下载（支持 Range 断点续传）

```text
GET /tpcoworkapi/client-releases/{id}/download
Authorization: Bearer <token>
Range: bytes=0-5242879
```

仅当目标版本处于 `published`，或处于 `gray` 且当前用户在灰度名单内时允许下载；已清理历史包（`purged`）或版本不存在返回 404，草稿、已撤回、历史归档版本或未命中灰度的请求返回 403。支持标准单段 HTTP `Range` 断点续传（返回 `206 Partial Content`、`Accept-Ranges: bytes`、`Content-Range`、`Content-Length`、`Content-Disposition`；非法或越界范围返回 `416` 及 `Content-Range: bytes */<size>`）。

### 管理员客户端版本接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/tpcoworkapi/admin/client-releases/uploads/init` | 初始化 5MB 分片上传；校验 `platform`（`windows`/`linux`/`macos`）、`arch`（`x64`/`arm64`）、文件名与平台扩展名（windows 仅 `.exe`、linux 仅 `.deb`、macos 仅 `.dmg`/`.zip`）及大小上限（默认 1GB），惰性清理超过 24 小时未完成分片目录，返回 `{ uploadId, chunkSize, totalChunks }` |
| PUT | `/tpcoworkapi/admin/client-releases/uploads/{uploadId}/chunks/{index}` | `application/octet-stream` 流式写入第 `index` 片（单片严格不超过 `chunkSize`），支持单片重试覆盖 |
| POST | `/tpcoworkapi/admin/client-releases/uploads/{uploadId}/complete` | 请求体 `{ version, releaseNotes?, totalChunks }`；校验 SemVer、拒绝预发布段含平台/架构/`unsigned` 等打包后缀及同 `(platform, arch)` 版本唯一性（历史已落库脏版本号仍可查询与撤回），按序流式合并并计算 `sha256` 与精确 `fileSize`，清理临时分片目录并创建 `draft` 记录，立即触发按 `(platform, arch)` 保留最近 5 个版本裁剪 |
| GET | `/tpcoworkapi/admin/client-releases?platform=&arch=&page=&size=` | 分页查询客户端版本列表及每条的 `grayUserCount`（默认排除安装包已清理的 `purged` 历史记录，仅展示最近保留的安装包版本） |
| GET | `/tpcoworkapi/admin/client-releases/users?q=&page=&pageSize=` | 服务端分页检索用户目录（按姓名/账号/部门搜索，无 100 人上限），供灰度选人弹窗使用 |
| GET | `/tpcoworkapi/admin/client-releases/{id}` | 查询版本详情与当前灰度用户列表（`purged` 历史记录返回 404） |
| PUT | `/tpcoworkapi/admin/client-releases/{id}` | 更新 `releaseNotes` 和/或 `grayUserIds`（处于 `gray` 状态时允许动态增减灰度人员，且至少保留 1 人；`purged` 历史记录返回 400） |
| POST | `/tpcoworkapi/admin/client-releases/{id}/publish` | 请求体 `{ "mode": "gray" \| "all", "grayUserIds"?: string[] }`；`gray` 模式至少选 1 人；`all` 模式自动将同 `(platform, arch)` 旧 `published` 版本置为 `archived` 并触发 5 版本裁剪；`purged` 历史记录返回 400 |
| POST | `/tpcoworkapi/admin/client-releases/{id}/withdraw` | 撤回当前 `published` 或 `gray` 版本为 `withdrawn`，客户端立即停止收到推送；`purged` 历史记录返回 400 |
| DELETE | `/tpcoworkapi/admin/client-releases/{id}` | 删除非生效版本（`draft`/`archived`/`withdrawn`）及其磁盘安装包文件；生效中的 `published`/`gray` 须先撤回才允许删除（否则返回 409）；`purged` 历史计数记录不可删除（返回 404） |

## 网页搜索配置下发

SkillHub 在服务端统一维护博查（Bocha）与百度千帆（Qianfan）的接口地址和加密 API Key（单行表 `web_search_settings`，使用由 `TPCOWORKHUB_AUTH_SECRET` 派生的 AES-128-GCM 密钥加密，管理员保存后即时生效）。员工登录 TP Cowork 后，客户端拉取配置到内存并由本机直接向服务商发起搜索与主备兜底（客户端隐藏搜索设置且不落盘存储密钥）；SkillHub 服务端不再代理搜索请求。

### 客户端获取搜索配置

```text
GET /tpcoworkapi/web-search/config
Authorization: Bearer <accessToken>
```

仅接受有效访问凭证并实时查库校验账号存在，拒绝 `refreshToken`（未登录、Token 失效或账号不存在返回 HTTP `401` 与 `{ "code": "UNAUTHORIZED", "message": "登录状态已失效，请重新登录后再试。" }`）。所有响应均强制携带 `Cache-Control: no-store, no-cache, must-revalidate` 与 `Pragma: no-cache`。

成功响应（HTTP `200`，平铺 JSON）：

```json
{
  "enabled": true,
  "primary": "bocha",
  "providers": [
    {
      "id": "bocha",
      "baseUrl": "https://api.bocha.cn/v1/web-search",
      "apiKey": "sk-..."
    },
    {
      "id": "qianfan",
      "baseUrl": "https://qianfan.baidubce.com/v2/ai_search/web_search",
      "apiKey": "bce-v3/..."
    }
  ]
}
```

规则说明：

- `providers` 按主备优先级（`[primary, backup]`）排序，仅包含已配置且解密成功的非空 `apiKey` 服务商；`baseUrl` 返回归一化后的有效地址（库内未填时分别使用默认地址 `https://api.bocha.cn/v1/web-search` 与 `https://qianfan.baidubce.com/v2/ai_search/web_search`）。
- 当 `enabled` 为 `false` 时，`providers` 恒返回空数组 `[]`，服务端不解密也不下发任何 `apiKey`。
- 若单个服务商密钥解密失败，服务端记录脱敏 `WARN` 日志并跳过该服务商，不导致接口返回 `500`。

### 管理端配置接口

所有接口均需管理员 `Bearer <accessToken>` 并实时查库校验 `admin` 角色，响应携带 `Cache-Control: no-store`：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/tpcoworkapi/admin/web-search` | 返回 `{ enabled, primaryProvider, bocha: { baseUrl, hasApiKey }, qianfan: { baseUrl, hasApiKey } }`（永不返回明文/密文 Key 或内部版本号） |
| PUT | `/tpcoworkapi/admin/web-search` | 更新 `{ enabled, primaryProvider, bocha: { baseUrl, apiKey?, clearApiKey? }, qianfan: { baseUrl, apiKey?, clearApiKey? } }`；允许公司内网 RFC1918 反向代理地址；`apiKey` 留空且 `clearApiKey` 不为 `true` 时保留原有加密密钥，`clearApiKey: true` 时清空密钥，保存后立刻生效 |

## Web

启动服务后访问：

```text
http://localhost:8080/
```

默认测试账号：

```text
admin / 123456
```
