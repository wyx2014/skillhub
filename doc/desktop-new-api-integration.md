# TP Cowork 登录后加载 New API 模型｜内网开发接入指南

本文供 SkillHub 后端、内网网关、New API 运维及 TP Cowork 桌面开发使用。模型下发契约以 SkillHub 提交 `acb6b33` 为基准，客户端行为以 TP Cowork 提交 `08129fd` 为基准。网页登录细节以各环境实际部署版本为准。

## 1. 用户登录后会发生什么

用户在 TP Cowork 点击「开始登录」，通过系统浏览器确认 SkillHub 账号。桌面 Host 验证该账号后，自动向 SkillHub 请求个人模型配置。SkillHub 用服务端的绑定关系找到该用户对应的 New API 令牌，再用这张令牌查询有权使用的模型。用户可以直接从模型列表开始对话，无需手填 API Key。

浏览器授权只交付 **SkillHub 登录凭证**。模型配置由桌面 Host 在授权完成后单独请求，**New API 模型 Key 由 Host 持有**。对话请求由桌面直接发往 New API，SkillHub 只负责身份验证和配置下发。

```mermaid
sequenceDiagram
    participant B as 系统浏览器
    participant D as TP Cowork 桌面 Host
    participant S as SkillHub
    participant N as New API
    D->>B: 打开 /tp-cowork/desktop/authorize
    B->>S: 登录或复用网页登录态
    B->>D: 确认后回传 SkillHub access token
    D->>S: 验证 users:me 并保存桌面登录
    D->>S: GET /tpcoworkapi/client-config
    S->>S: 按 SkillHub 用户 ID 读取绑定
    S->>N: GET /api/token/{id}
    S->>N: POST /api/token/{id}/key
    S->>N: GET /v1/models（个人模型 Key）
    S-->>D: 网关地址、个人 Key、模型列表和默认模型
    D->>N: POST /v1/chat/completions（个人模型 Key）
```

## 2. 网页入口和 API 路径

| 环境 | SkillHub Origin | 浏览器授权页 | 桌面模型配置接口 |
| --- | --- | --- | --- |
| 本地 | `http://localhost:8080` | `/tp-cowork/desktop/authorize` | `/tpcoworkapi/client-config` |
| 测试 | `http://isptest.tpasset.com:54905` | `/tp-cowork/desktop/authorize` | `/tpcoworkapi/client-config` |
| 生产 | `https://isp.tpasset.com` | `/tp-cowork/desktop/authorize` | `/tpcoworkapi/client-config` |

桌面环境表只填写 Origin。桌面分别拼接网页路径和 API 路径，内网网关应把 `/tpcoworkapi/client-config` 转发到 SkillHub Java 服务。网页直达和刷新需要 SPA 路由回退。即使某套 Web 部署对浏览器请求另有网关前缀，也应保留桌面使用的上述 API 路径，并保留 `Authorization` 请求头。

构建 Windows 或 Linux 安装包时，工作流的 `hub_environment=test` 用测试地址，`hub_environment=production` 用生产地址。这个参数只选择 SkillHub。New API 地址由该 SkillHub 实例的配置决定。测试 SkillHub 也应连接预定的测试 New API，并配置测试账号绑定。

## 3. SkillHub 接口契约

`GET /tpcoworkapi/client-config`，后端也提供 `GET /api/v1/client-config` 兼容路径。桌面使用前者。

- 请求头传 `Authorization: Bearer <SkillHub accessToken>`，无请求体，也无需提供用户名或用户 ID。SkillHub 从验签通过的登录凭证识别用户，再根据账号 ID 读取当前用户。
- 成功响应为 HTTP 200，正文是**直接 JSON 对象**，没有 `code/data` 包装。响应带 `Cache-Control: no-store`。联调时只查看脱敏后的字段。
- 用户登录成功与模型可用是两件事。只有 `quotaStatus=active` 时，才应使用下发的个人 Key 和模型列表。

下面是使用占位值的成功响应示例。

```json
{
  "version": 1,
  "userId": "hub-user-a",
  "baseURL": "https://model.intranet.example/modelgw/v1",
  "apiKey": "<个人模型 Key，示例已脱敏>",
  "models": [
    { "id": "step-chat-a", "name": "step-chat-a" },
    { "id": "step-chat-b", "name": "step-chat-b" }
  ],
  "defaultModel": "step-chat-a",
  "quotaStatus": "active"
}
```

`userId` 是 **SkillHub 用户 ID**，类型是字符串。桌面会将它与刚登录的账号 ID 比对。模型 `id` 用于对话请求，`name` 用于显示。服务端按模型 ID 去重，并按现有规则过滤名称包含 embedding、rerank、语音等关键词的模型。若 `NEWAPI_DEFAULT_MODEL` 在返回列表内，使用该模型作为推荐默认值，否则使用第一个可用模型。

| HTTP | `quotaStatus` | 含义与排查方向 |
| --- | --- | --- |
| 200 | `active` | 可加载个人网关、密钥和模型 |
| 200 | `not_configured` | 核对 SkillHub 的网关地址、该绑定使用的管理 PAT 和 New API 账号 ID |
| 200 | `not_assigned` | 核对固定用户 ID 绑定、令牌 ID、所属账号和令牌名称 |
| 200 | `disabled` / `expired` / `exhausted` | 在 New API 查看令牌启用状态、到期时间和额度 |
| 200 | `no_models` | 个人令牌当前没有可下发的对话模型。检查令牌模型限制、可用渠道、分组、模型计费配置以及过滤规则 |
| 401 | — | 缺少凭证、凭证失效、凭证类型错误，或 SkillHub 账号已删除。重新从桌面发起登录 |
| 502 | — | New API 调用或响应验证失败。检查访问路径、PAT 权限、账号归属、重定向、超时和网络 |

200 的非 `active` 响应中，`apiKey`、`baseURL`、`defaultModel` 为空字符串，`models` 为空数组。客户端应按状态停止加载个人模型。

## 4. New API 账户、令牌和部署配置

### 4.1 先准备账号绑定

1. 在 SkillHub 确认测试用户的**不可变用户 ID**和**当前用户名**。以登录后 `users:me` 的 ID 为准。
2. 在 New API 准备一张专用模型令牌。令牌的**名称与 SkillHub 当前用户名完全一致**。记下令牌 ID 和它所属的 New API 用户 ID，配置启用状态、期限、额度及允许的模型。
3. 为这张令牌的 New API 所属账号准备管理 PAT，授予 `api_key:read`、`api_key:reveal`。管理 PAT 必须能读取并揭示所属账号下的令牌。
4. 在 SkillHub 写入固定绑定。多个 SkillHub 用户可以映射到同一个 New API 集成账户，但每人应有独立的模型令牌 ID。也可为每名用户分别使用 New API 账号与管理 PAT。

SkillHub 使用用户 ID 查绑定，令牌同名是额外校验。**只有令牌同名而没有绑定，接口会返回 `not_assigned`。** 用户改名后需同步更新令牌名称。现有实现通过 New API HTTP 接口读取授权，技能服务无需直连 New API 数据库。此功能提供模型配置下发，MCP 配置和配额接入另行开发。

### 4.2 SkillHub 部署变量

| 变量 | 用途 |
| --- | --- |
| `NEWAPI_API_URL` | SkillHub 服务进程或容器可达的 New API 根地址。若网关挂载在 `/modelgw`，保留该前缀。地址结尾不带 `/v1` |
| `NEWAPI_PUBLIC_BASE_URL` | TP Cowork 所在电脑可达的模型地址，结尾必须是 `/v1`，例如 `https://model.intranet.example/modelgw/v1` |
| `NEWAPI_MANAGEMENT_TOKEN` | 默认集成账户的 New API 管理 PAT，仅部署到 SkillHub 后端 |
| `NEWAPI_MANAGEMENT_USER_ID` | 上述 PAT 所属的 New API 用户 ID |
| `NEWAPI_BINDINGS_JSON` | SkillHub 用户 ID 到 New API 令牌的 JSON 映射 |
| `NEWAPI_DEFAULT_MODEL` | 可选，推荐默认模型 ID |
| `NEWAPI_TIMEOUT_MS` | New API 请求的连接及读取超时，默认 `4000` 毫秒 |

以下配置演示两名 SkillHub 用户如何使用同一个 New API 集成账户。

```dotenv
NEWAPI_API_URL=https://model.intranet.example/modelgw
NEWAPI_PUBLIC_BASE_URL=https://model.intranet.example/modelgw/v1
NEWAPI_MANAGEMENT_USER_ID=7
NEWAPI_MANAGEMENT_TOKEN=<通过部署密钥配置注入>
NEWAPI_BINDINGS_JSON='{"hub-user-a":21,"hub-user-b":22}'
NEWAPI_DEFAULT_MODEL=step-chat-a
NEWAPI_TIMEOUT_MS=4000
```

独立 New API 账号可以在绑定对象中提供该账号自己的 `userId`、`tokenId` 和 `managementToken`。下面使用占位值，实际 PAT 通过部署密钥配置注入。

```json
{
  "hub-user-a": {
    "userId": 7,
    "tokenId": 21,
    "managementToken": "<该账号的受限 PAT>"
  }
}
```

从 SkillHub 所在容器确认 `NEWAPI_API_URL` 可达，从实际安装桌面的内网机器确认 `NEWAPI_PUBLIC_BASE_URL` 可达。以容器部署时，`localhost` 指容器本身。生产使用 HTTPS。测试环境现有的 HTTP SkillHub 地址是桌面针对该 Origin 的兼容配置，New API 地址仍要满足其自身的 HTTPS 或私网地址校验。

### 4.3 凭证的使用位置

| 凭证 | 调用 | 保存位置 |
| --- | --- | --- |
| SkillHub access token | 桌面请求 SkillHub 的 `users:me`、`client-config` | 桌面凭证服务 |
| New API 管理 PAT | SkillHub 调用 `GET /api/token/{id}`、`POST /api/token/{id}/key`。同时发送 `New-Api-User: <所属账号 ID>` | SkillHub 服务端 |
| New API 个人模型 Key | SkillHub 查询 `GET /v1/models`，桌面调用 OpenAI 兼容模型 API | New API 管理令牌，桌面仅在 Host 内存保留 |

服务端在取完整 Key 前校验令牌 ID、所有者、名称、状态、期限和额度。请在代理保留原始请求路径，避免把上游请求重定向到登录页，或记录认证头和配置响应正文。真实 PAT、登录凭证和个人 Key 都不要放进代码、文档、日志或截图。

## 5. 桌面行为与退出

- 登录和同日重启恢复都会触发配置请求，运行期间每 5 分钟刷新一次。桌面校验账号匹配后注册 SkillHub 模型来源。当前选择仍有效时保留，旧的默认资产 DeepSeek 来源或失效的个人模型选择会切到推荐模型。
- 桌面按机器本地时区的下一个午夜结束本次登录。退出、过期、换账号或配置拉取失败会清理原来注册的个人模型和内存中的 Key。默认打包模式不回退到共享 DeepSeek Key。
- 退出桌面只清除本机授权及模型配置。New API 个人 Key 由网关独立校验。停用账号、离职或泄露时，应同步到 New API 禁用或撤销相应令牌。

## 6. 联调步骤

1. **SkillHub API 路由**。访问 `GET /tpcoworkapi/client-config`。不带凭证时预期 HTTP 401。若返回 404、HTML 或 30x，检查当前部署版本、网关转发和 SPA 回退范围。
2. **绑定与查询**。给测试用户绑定一张可用令牌。带该用户的 SkillHub access token 请求配置接口，预期 HTTP 200、`active`、正确的 `userId`、可访问的 `baseURL` 和非空模型列表。下面的命令只输出 Key 是否存在。
3. **桌面实测**。安装与环境匹配的 Windows 或 Linux 测试包。从桌面发起浏览器授权并确认账号。回到应用检查模型列表和默认选择，选一个模型发起对话，确认能收到流式回复。
4. **校验隔离和失败恢复**。用两名测试用户分别登录，确认模型按各自令牌权限返回。再检查未绑定用户、禁用或过期令牌、零额度、空模型列表、New API 不可达。退出或过期后，确认旧模型被移除，下一次登录按当前账号重新获取。
5. **取证**。记录环境、产品和底座版本、SkillHub 用户 ID、New API 令牌 ID、HTTP 状态、`quotaStatus`、模型 ID 和测试时间。不要附原始认证头或完整配置正文。

在 Bash 中运行以下命令，需要 `curl` 和 `jq`。将示例 Origin 改为实际环境，并输入测试用户自己的 SkillHub access token。

```bash
HUB_ORIGIN='https://skillhub.intranet.example'
read -r -s -p 'SkillHub access token: ' SKILLHUB_ACCESS_TOKEN
printf '\n'
printf 'header = "Authorization: Bearer %s"\n' "$SKILLHUB_ACCESS_TOKEN" |
  curl --silent --show-error --config - --write-out '%{stderr}HTTP %{http_code}\n' \
    "$HUB_ORIGIN/tpcoworkapi/client-config" |
  jq 'if has("quotaStatus") then
        {version, userId, baseURL, models, defaultModel, quotaStatus,
         hasApiKey: ((.apiKey // "") | length > 0)}
      else
        {code, message}
      end'
unset SKILLHUB_ACCESS_TOKEN
```

如果联调结果与预期不同，可以按下表定位。

| 现象 | 优先排查 |
| --- | --- |
| 浏览器显示授权成功，桌面没有模型 | 检查桌面实际请求的 Hub Origin，按第 3 节查看状态。授权成功表示账号校验通过，模型配置有单独的请求结果 |
| `not_assigned` | 检查是否把用户名或 New API 用户 ID 写成了绑定 JSON 的键。键是 SkillHub 用户 ID |
| `no_models` | 用同一张个人令牌检查 New API 的 `GET /v1/models`，核对模型授权、渠道及计费。此前本地联调用自用模式使未单独定价的模型可用，收费环境请配置相应价格 |
| 有模型，但发消息失败 | 在桌面机器检查返回的 `baseURL`、证书、网关路由和模型调用权限。模型列表可读时，对话仍受渠道、额度和上游状态影响 |
| 切换环境后还是旧配置 | 核对安装包内的 `build-info.json` 或 Actions 日志，确认 `hub_environment`、产品提交和底座提交，检查本地是否有 Hub 地址覆盖 |

## 7. 代码与验证入口

| 仓库 | 入口 |
| --- | --- |
| SkillHub | [接口控制器](../src/main/java/com/tpcoworkhub/controller/ClientConfigController.java)、[New API 查询及绑定](../src/main/java/com/tpcoworkhub/service/NewApiClientConfigService.java)、[后端配置](../src/main/resources/application.yml)、[部署变量示例](../.env.production.example) |
| SkillHub | [浏览器授权流程](desktop-auth.md)、[接口契约测试](../src/test/java/com/tpcoworkhub/auth/ClientConfigContractTest.java)。在仓库根目录运行 `mvn -Dtest=ClientConfigContractTest test` |
| `tp-coworkdsh` | `plugins/tpcowork-toolbox/src/host/tpcoworkhub/index.ts` 负责授权后的配置请求和刷新，`plugins/tpcowork-core/src/hub-model.ts` 负责模型注册和请求凭证 |
| `tp-coworkdsh` | `plugins/tpcowork-toolbox/hub-environments.json` 定义环境地址，`scripts/installed-ui-checks.mjs` 检查安装后的登录与工作台隔离 |
| New API | `router/api-router.go` 定义令牌管理路由，`middleware/access_token_routes.go` 定义 PAT 权限，`router/relay-router.go` 定义模型列表及对话路由 |

此前本地曾用实际 SkillHub 账号取得 4 个 Step 模型，并完成流式回复。Windows 和 Linux 测试安装包已构建通过，内网开发仍需用自己的测试账号按第 6 节核对实际部署。 [Windows 测试包](https://github.com/wyx2014/tp-cowork/actions/runs/44308516293/artifacts/14429827918) · [Linux 测试 Release](https://github.com/wyx2014/tp-cowork/releases/tag/linux-standard-packages-0.2.1-rc.3.20261118.22.1)
