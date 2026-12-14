# 桌面浏览器登录

TP Cowork 使用系统默认浏览器打开 `/tp-cowork/desktop/authorize`。浏览器已有 tpcoworkhub 登录态时，用户直接点击“确认登录”；未登录时在测试与生产域名自动跳转内网统一登录门户，在本地开发或显式关闭外部 SSO 时进入 `/tp-cowork/login`，登录完成后返回账号确认。可选择其他账号或取消。认证成功后显示“登录成功，请返回 TP Cowork。”，桌面同步账号名称和技能商店登录态。

桌面 local、test、production 环境均在各自 Hub 域名后拼接 `/tp-cowork/desktop/authorize`。环境配置只填写协议、域名和端口，不加入网页前缀；桌面 Host 的 API 地址仍为域名下的 `/tpcoworkapi/**`；网站开发调试使用相同路径，生产 Web 构建通过 `/tpcoworkapi/tpcoworkapi/**` 经网关转发。本机回调仍为 `http://127.0.0.1:<临时端口>/callback`。

授权链接包含 `redirect_uri` 和随机 `state`，不包含账号 token。网站只允许回传至 `http://127.0.0.1:<临时端口>/callback`，拒绝外部地址、URL 凭证、额外路径、查询和 fragment。用户确认后通过 JSON POST 发送 `action: confirm`、`state` 与当前网站 token；取消发送 `action: cancel` 和 `state`。网站仅在桌面回复 `status: signed_in` 后显示登录成功。桌面验证网站 Origin、Host、路径和 state，并由 Host 验证 `users:me` 后保存凭证。

桌面退出登录保留浏览器的网站登录态；再次登录仍可直接确认。关闭标签页不自动取消桌面的等待，可以从桌面取消或等待超时。请求已过期、桌面关闭或浏览器拒绝连接本机时，页面提示回到 TP Cowork 重新发起登录。

Vue Router 和 Spring `SpaController` 都提供 `/tp-cowork/desktop/authorize`，Spring 同时将 `/tp-cowork/**` 静态资源映射到打包后的 `static/`。部署需包含新的 Web 构建和 SPA 转发配置。网站用户名密码请求仍为 JSON `username/passwordHash`，使用固定 Basic 请求头和 AES-CFB/NoPadding 密文；后端按该请求头解密，旧桌面客户端不带 Basic 的登录方式继续兼容。登录响应采用内网接口的 `accessToken/refreshToken/userInfo` 结构，网站将 `accessToken` 存入 `tpcoworkhub.token`，回调 JSON 的字段仍叫 `token`。网站和 tp-coworkdsh 同时兼容旧服务的 `token/user` 响应。浏览器授权不回传刷新凭证，桌面收到访问凭证后继续通过 `users:me` 验证并保存账号。

## 内网统一登录门户自动跳转与回跳恢复

### 外部 SSO 地址解析规则

桌面授权页在未登录或用户点击「使用其他账号」时，先通过公开只读接口 `GET /tpcoworkapi/users/desktop-auth-config`（`Cache-Control: no-store`，无需登录，前端 1.5 秒短超时，失败时无缝降级不阻塞跳转）读取后端可选配置 `tpcoworkhub.auth.desktop-sso-url`（环境变量 `TPCOWORKHUB_AUTH_DESKTOP_SSO_URL`，默认空字符串），再按以下优先级解析跳转地址：

- 后端配置为 `off` 或 `local`（大小写不敏感）：强制禁用外部 SSO，跳转到站内 `/tp-cowork/login`。
- 后端配置为合法的 `https://`（或本地调试用的 `http://`）URL（拒绝 `javascript:` 等非 HTTP(S) 协议及 URL 内嵌凭证）：优先跳转到该配置地址。
- 后端未配置、配置为空字符串或 `auto`（大小写不敏感），或配置接口超时/请求失败：按当前页面 `window.location.hostname` 自动匹配：
  - `isptest.tpasset.com` -> `https://login.test.cntaiping.com`
  - `isp.tpasset.com` -> `https://login.cntaiping.com`
  - 其他域名（如 `localhost`、`127.0.0.1`、私有 IP 等本地开发/调试场景）-> 返回 `null`，继续跳转站内 `/tp-cowork/login?redirect=...`，保留账密登录流程完整可用。

### 同域 `localStorage` 暂存与恢复约定

因为统一门户应用列表点击 TP Cowork 图标通常会新开标签页，桌面待授权请求必须保存在同域 `localStorage`（不可使用 `sessionStorage`）：

| `localStorage` Key | 用途 | 格式与约束 |
| --- | --- | --- |
| `tpcoworkhub.desktop_auth_pending` | 暂存桌面待授权请求 | JSON：`{"redirect_uri":"http://127.0.0.1:<port>/callback","state":"<43位base64url>","createdAt":<epoch_ms>}`；有效期 5 分钟（`300000` ms，与桌面端 `browserAuthTimeoutMs` 一致），超时或格式非法时视为无效并自动清除 |
| `tpcoworkhub.token` | SkillHub 登录访问凭证 | 纯字符串 `accessToken`（不带 `Bearer ` 前缀），由 `/sso/cowork-redirect` 在换取令牌后写入 |

`/tp-cowork/desktop/authorize` 解析授权请求时优先校验 URL 查询参数中的 `redirect_uri` 与 `state`；当 URL 未携带这两个参数时（例如从统一门户回跳），自动从 `localStorage['tpcoworkhub.desktop_auth_pending']` 恢复未过期且通过同样严格校验的请求。用户确认登录成功、取消登录或检测到暂存已过期/无效时，页面会立即清理 `tpcoworkhub.desktop_auth_pending`。

### 防重定向死循环与兜底入口

从 `/sso/cowork-redirect` 跳回时应携带 `?from=sso`。若回跳后经 `users:me` 校验仍未取得有效登录态，授权页不会再次自动跳转统一门户，而是展示错误提示，并提供「重新前往统一登录」与「使用账号密码登录」两个手动入口，避免死循环。

### 门户 `/sso/cowork-redirect` 对接示例

同域前端项目在 `/sso/cowork-redirect` 完成 SSO 令牌换取后，将 `accessToken` 写入 `localStorage['tpcoworkhub.token']`；若检测到存在未过期的 `localStorage['tpcoworkhub.desktop_auth_pending']`，使用 `window.location.replace('/tp-cowork/desktop/authorize?from=sso')`（或在自有参数场景显式携带 `redirect_uri`、`state` 与 `from=sso`）跳回桌面授权页，否则按正常入口进入 `/tp-cowork/`：

```ts
const TOKEN_KEY = 'tpcoworkhub.token'
const PENDING_KEY = 'tpcoworkhub.desktop_auth_pending'
const PENDING_TTL_MS = 5 * 60 * 1000

function hasFreshDesktopAuthPending(): boolean {
  try {
    const raw = localStorage.getItem(PENDING_KEY)
    if (!raw) return false
    const parsed = JSON.parse(raw)
    if (typeof parsed?.createdAt !== 'number' || Date.now() - parsed.createdAt > PENDING_TTL_MS) {
      localStorage.removeItem(PENDING_KEY)
      return false
    }
    return typeof parsed.redirect_uri === 'string' && typeof parsed.state === 'string'
  } catch {
    localStorage.removeItem(PENDING_KEY)
    return false
  }
}

export function finishCoworkSsoRedirect(accessToken: string) {
  localStorage.setItem(TOKEN_KEY, accessToken)
  if (hasFreshDesktopAuthPending()) {
    window.location.replace('/tp-cowork/desktop/authorize?from=sso')
    return
  }
  window.location.replace('/tp-cowork/')
}
```
