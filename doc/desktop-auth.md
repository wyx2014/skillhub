# 桌面登录（一次性短码协议登录与本地开发回调）

TP Cowork 在测试与生产环境统一采用「30 秒一次性短码 + `dsh://auth?code=...`」自定义协议登录，不再使用 `/tp-cowork/desktop/authorize` 自动跳转或 `localStorage` 待授权暂存；本地开发（`localhost`）继续保留 `/tp-cowork/desktop/authorize` + `/tp-cowork/login` 本机回调流程以便单机调试。

## 环境与登录方式对照

| 环境 | 登录入口 | 桌面接收方式 | 说明 |
| --- | --- | --- | --- |
| 测试环境 | `https://login.test.cntaiping.com` | `dsh://auth?code=<43位base64url>` | 统一门户登录后在同域 `/sso/cowork-redirect` 签发一次性短码并拉起桌面协议 |
| 生产环境 | `https://login.cntaiping.com` | `dsh://auth?code=<43位base64url>` | 统一门户登录后在同域 `/sso/cowork-redirect` 签发一次性短码并拉起桌面协议 |
| 本地开发 | `http://localhost:8080/tp-cowork/desktop/authorize` | `http://127.0.0.1:<临时端口>/callback` | 保留站内 `/tp-cowork/login` 账密登录与本机回调确认，仅用于本地调试 |

## 方案：30 秒一次性短码协议登录（测试与生产）

```mermaid
sequenceDiagram
    participant D as TP Cowork 桌面 Host
    participant B as 系统浏览器 / 门户 /sso/cowork-redirect
    participant S as SkillHub 后端
    D->>B: 打开统一登录门户（测试 / 生产）
    B->>B: 完成 SSO 登录并拿到 SkillHub accessToken
    B->>S: POST /tpcoworkapi/tpcoworkapi/users/desktop-handoff-code (Bearer accessToken)
    S-->>B: 200 { code: 200, message: "success", data: { code, expiresIn: 30 } }
    B->>D: 唤起 dsh://auth?code=<43位base64url>
    B->>S: 轮询 GET /tpcoworkapi/tpcoworkapi/users/desktop-handoff-status?code=... (Bearer accessToken)
    S-->>B: 200 { code: 200, message: "success", data: { status: "pending" } }
    D->>S: POST /tpcoworkapi/users/desktop-handoff-exchange { code }（匿名，无 Authorization）
    S-->>D: 200 { code: 200, message: "success", data: { accessToken } }
    B->>S: 轮询 GET /tpcoworkapi/tpcoworkapi/users/desktop-handoff-status?code=... (Bearer accessToken)
    S-->>B: 200 { code: 200, message: "success", data: { status: "completed" } }
    D->>S: POST /tpcoworkapi/convex/query (users:me) 验证账号并保存凭证
```

### 安全与内存存储约定

短码映射仅保存在 SkillHub 进程内存（`ConcurrentHashMap`，不建数据库表），由 `DesktopHandoffCodeService` 管理：使用 `SecureRandom` 生成 32 字节随机熵并编码为无填充 43 位 Base64URL 字符串；签发时记录签发者 `userId`、`accessToken`、过期时间（默认 30 秒，可通过 `tpcoworkhub.auth.desktop-handoff-ttl-ms` / 环境变量 `TPCOWORKHUB_AUTH_DESKTOP_HANDOFF_TTL_MS` 配置，启动时严格校验范围为 `5000`–`120000` ms）及初始状态 `PENDING`。

兑换时通过 `entries.computeIfPresent(code, ...)` 严格原子单次消费：仅当处于 `PENDING` 且未过期时返回原始 `accessToken`，并立刻将内存中的 `accessToken` 擦除为 `null`、将状态转为 `COMPLETED` 保留 `60,000` ms（60 秒）供门户轮询感知；任何重复兑换、过期、不存在或格式不匹配 `^[A-Za-z0-9_-]{32,128}$` 的短码均立即拒绝。状态查询严格校验当前登录用户与签发者 `userId` 一致，非本人、格式非法、不存在或已超时的短码一律返回 `expired` 不泄露他人状态。写入与查询时惰性清理过期 `PENDING` 条目及超过 60 秒留存期的 `COMPLETED` 条目，并限制最大并发活跃容量为 `10,000` 条（达到上限时先执行清理，仍满则返回 HTTP `503`）。服务端日志及对象 `toString()` 严禁输出 `code` 或 `accessToken` 明文；所有成功与错误响应均强制携带 `Cache-Control: no-store`。

### 接口 1：签发一次性短码（门户 `/sso/cowork-redirect` 调用）

- **后端真实路径**：`POST /tpcoworkapi/users/desktop-handoff-code`
- **测试 / 生产内网网关前端调用路径**：`POST /tpcoworkapi/tpcoworkapi/users/desktop-handoff-code`（与 `web/src/lib/api-url.ts` 生产构建规则一致；内网 Nginx 按 [deploy/nginx-tpcoworkapi.conf](../deploy/nginx-tpcoworkapi.conf) 剥离外层 `/tpcoworkapi` 前缀后转发至后端 `POST /tpcoworkapi/users/desktop-handoff-code`。本地直连 Spring Boot 或 `VITE_API_GATEWAY_PREFIX=""` 场景则直接调用单层 `POST /tpcoworkapi/users/desktop-handoff-code`。）
- **鉴权方式**：请求头携带 `Authorization: Bearer <accessToken>`，由 `AuthInterceptor` 使用 `TokenService.verify` 校验（与 `users:me`、`GET /tpcoworkapi/client-config` 完全一致，拒绝 `refreshToken`），并实时查库确认当前账号存在。校验通过后，服务端将请求头中的原始 `accessToken` 原样存入短码映射，不做任何二次签发或改写。

成功响应（HTTP `200`，`Cache-Control: no-store`）：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "code": "<43位base64url随机短码>",
    "expiresIn": 30
  }
}
```

未登录、Token 无效/过期、传入 `refreshToken` 或账号不存在时返回 HTTP `401`（`Cache-Control: no-store`）：

```json
{
  "code": 401,
  "message": "未登录或登录已过期",
  "data": null
}
```

### 接口 2：兑换访问凭证（TP Cowork 桌面 Host 调用）

- **桌面调用路径**：`POST <HubOrigin>/tpcoworkapi/users/desktop-handoff-exchange`（沿用与 `GET /tpcoworkapi/client-config` 相同的桌面端单层 API 路径规则；后端在 `AuthInterceptor` 中显式放行，调用时无需 `Authorization` 请求头。）
- **请求体**：

```json
{
  "code": "<43位base64url随机短码>"
}
```

校验通过并原子消费成功（HTTP `200`，`Cache-Control: no-store`）：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "accessToken": "<原始access_token>"
  }
}
```

格式非法、短码不存在、已被消费或已过期统一返回 HTTP `401`（`Cache-Control: no-store`）：

```json
{
  "code": 401,
  "message": "授权码无效或已过期",
  "data": null
}
```

桌面 Host 拿到 `data.accessToken` 后，继续调用 `POST /tpcoworkapi/convex/query`（`users:me`）校验账号信息并保存桌面登录凭证，再按既有流程拉取 `GET /tpcoworkapi/client-config`。

### 接口 3：查询短码兑换状态（门户 `/sso/cowork-redirect` 轮询调用）

- **后端真实路径**：`GET /tpcoworkapi/users/desktop-handoff-status?code=<43位base64url>`
- **测试 / 生产内网网关前端调用路径**：`GET /tpcoworkapi/tpcoworkapi/users/desktop-handoff-status?code=...`（与 `web/src/lib/api-url.ts` 生产构建规则一致；内网 Nginx 按 [deploy/nginx-tpcoworkapi.conf](../deploy/nginx-tpcoworkapi.conf) 剥离外层 `/tpcoworkapi` 前缀后转发至后端 `GET /tpcoworkapi/users/desktop-handoff-status?code=...`。本地直连 Spring Boot 或 `VITE_API_GATEWAY_PREFIX=""` 场景则直接调用单层 `GET /tpcoworkapi/users/desktop-handoff-status?code=...`。）
- **鉴权方式**：与 `POST /tpcoworkapi/users/desktop-handoff-code` 完全一致，受 `AuthInterceptor` 保护，要求携带有效 `Authorization: Bearer <accessToken>`（拒绝 `refreshToken`）并实时查库确认当前账号存在；未登录、Token 无效或账号不存在时返回 HTTP `401`（`Cache-Control: no-store`）。

已登录请求统一返回 HTTP `200`（`Cache-Control: no-store`），即使短码已过期、不存在、格式非法或归属其他用户也返回 HTTP `200` + `status: "expired"`，既防止探测他人短码状态，也避免门户前端 axios 拦截器误弹全局错误提示：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "status": "pending"
  }
}
```

| `data.status` | 含义 | 门户页面建议行为 |
| --- | --- | --- |
| `"pending"` | 当前用户签发的短码尚未兑换且在 30 秒 TTL 内 | 保持加载态并继续短暂轮询 |
| `"completed"` | 桌面端已成功兑换该短码（在兑换后 60 秒留存期内可查询，原 `accessToken` 已从内存擦除） | 立即结束加载态，展示「已完成桌面登录」 |
| `"expired"` | 超过 30 秒 TTL 未兑换、超过 60 秒状态留存期、缺少/格式非法、不存在或归属其他用户 | 停止轮询，提示用户点击「重新打开 TP Cowork」重新签发短码 |

### 门户 `/sso/cowork-redirect` 对接示例

同域门户页面 `/sso/cowork-redirect` 在完成内网 SSO 换取 SkillHub `accessToken` 后，按需保存网页登录态到 `localStorage['tpcoworkhub.token']`；当需要登录 TP Cowork 桌面端时，调用双层网关路径 `POST /tpcoworkapi/tpcoworkapi/users/desktop-handoff-code` 申请一次性短码，跳转 `dsh://auth?code=...`，并轮询 `GET /tpcoworkapi/tpcoworkapi/users/desktop-handoff-status?code=...` 感知桌面端完成登录：

```ts
const TOKEN_KEY = 'tpcoworkhub.token'
// 测试 / 生产内网网关下走双层前缀（见 web/src/lib/api-url.ts 与 deploy/nginx-tpcoworkapi.conf）；
// 本地直连 Spring Boot 时改为 '/tpcoworkapi/users/desktop-handoff-code' 与 '/tpcoworkapi/users/desktop-handoff-status'。
const HANDOFF_CODE_URL = '/tpcoworkapi/tpcoworkapi/users/desktop-handoff-code'
const HANDOFF_STATUS_URL = '/tpcoworkapi/tpcoworkapi/users/desktop-handoff-status'

interface HandoffCodeResult {
  code: number
  message: string
  data: { code: string; expiresIn: number } | null
}

interface HandoffStatusResult {
  code: number
  message: string
  data: { status: 'pending' | 'completed' | 'expired' } | null
}

export async function launchDesktopWithHandoffCode(accessToken: string): Promise<{ code: string; deepLink: string }> {
  localStorage.setItem(TOKEN_KEY, accessToken)

  const response = await fetch(HANDOFF_CODE_URL, {
    method: 'POST',
    cache: 'no-store',
    headers: {
      Authorization: `Bearer ${accessToken}`,
      Accept: 'application/json',
    },
  })
  const payload = (await response.json()) as HandoffCodeResult
  if (!response.ok || payload.code !== 200 || !payload.data?.code) {
    throw new Error(payload.message || '签发桌面登录授权码失败')
  }

  const deepLink = `dsh://auth?code=${encodeURIComponent(payload.data.code)}`
  window.location.href = deepLink
  return { code: payload.data.code, deepLink }
}

export async function queryDesktopHandoffStatus(
  accessToken: string,
  code: string,
): Promise<'pending' | 'completed' | 'expired'> {
  const response = await fetch(`${HANDOFF_STATUS_URL}?code=${encodeURIComponent(code)}`, {
    method: 'GET',
    cache: 'no-store',
    headers: {
      Authorization: `Bearer ${accessToken}`,
      Accept: 'application/json',
    },
  })
  const payload = (await response.json()) as HandoffStatusResult
  if (!response.ok || payload.code !== 200 || !payload.data?.status) {
    throw new Error(payload.message || '查询桌面登录状态失败')
  }
  return payload.data.status
}
```

建议 `/sso/cowork-redirect` 在自动触发 `dsh://auth?code=...` 的同时，在页面上提供「重新打开 TP Cowork」（点击后重新申请新短码，因为短码 30 秒有效且单次消费）以及「进入网页版 SkillHub（`/tp-cowork/`）」入口，兼容浏览器弹窗拦截或未安装桌面端的场景。

## 本地开发回调登录（`localhost`）

本地开发时，TP Cowork 可打开 `http://localhost:8080/tp-cowork/desktop/authorize?redirect_uri=http%3A%2F%2F127.0.0.1%3A<port>%2Fcallback&state=<43位base64url>`。浏览器已有 SkillHub 登录态时直接点击「确认登录」；未登录时跳转站内 `/tp-cowork/login`，账密登录成功后回到授权页确认。

授权链接不包含账号 token。网站仅允许回传至 `http://127.0.0.1:<临时端口>/callback`，拒绝外部地址、URL 凭证、控制字符、额外路径、查询和 fragment。用户确认后通过 JSON POST 发送 `action: confirm`、`state` 与当前 `localStorage['tpcoworkhub.token']`；取消发送 `action: cancel` 和 `state`。网站仅在桌面回复 `status: signed_in` 后显示「登录成功，请返回 TP Cowork。」。浏览器授权不回传刷新凭证，桌面收到访问凭证后继续通过 `users:me` 验证并保存账号。

Vue Router 和 Spring `SpaController` 都提供 `/tp-cowork/desktop/authorize`，Spring 同时将 `/tp-cowork/**` 静态资源映射到打包后的 `static/`。网站用户名密码请求仍为 JSON `username/passwordHash`，使用固定 Basic 请求头和 AES-CFB/NoPadding 密文；后端按该请求头解密，旧桌面客户端不带 Basic 的登录方式继续兼容。登录响应采用内网接口的 `accessToken/refreshToken/userInfo` 结构，网站将 `accessToken` 存入 `tpcoworkhub.token`。
