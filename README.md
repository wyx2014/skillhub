# tpcoworkhub

发现、分享与复用 AI Skills。Vue 3 / TypeScript 前端，Spring Boot / MyBatis Plus / MySQL 后端。

网站支持中文与 English，可从导航栏切换并记住选择；界面文案、日期和数量格式同步切换，技能内容保留作者原文。

## 开发

```sh
docker compose up -d mysql
mvn spring-boot:run
```

另开终端启动前端：

```sh
cd web
npm install
npm run dev
```

前端默认地址 `http://localhost:3001`，API 代理到 `http://localhost:8080`。构建前端使用 `npm run build`；后端测试使用 `mvn test`，完整打包使用 `mvn clean package`。

前后端接口前缀统一为 `/tpcoworkapi`，例如 `/tpcoworkapi/users/login`。独立部署前端时只需代理这个前缀；Nginx 配置见 [Web 部署说明](web/README.md) 和 [接口配置片段](deploy/nginx-tpcoworkapi.conf)。

## Plugin 广场

从导航栏进入 `/plugins`，支持名称与描述搜索、分类筛选、Stars / 最近更新排序、列表 / 网格切换及分页加载。筛选条件保存在 URL，视图偏好保存在浏览器；返回详情前的列表时恢复已加载结果。

详情页 `/plugins/{owner}/{name}` 提供 README、插件配置、GitHub 仓库统计、固定 commit 的源码下载与安装提示词。复制提示词前检查最新安装计划，发送给 DeepSeek Harness 后由助手完成安装。

插件目录通过后端 `/tpcoworkapi/plugins` 读取 SkillHub 公开接口，需后端可访问 `https://api.skillhub.cn`；可用 `TPCOWORKHUB_PLUGIN_CATALOG_URL` 设置兼容目录服务地址。列表和详情缓存 1 分钟，分类与 README 缓存 5 分钟，安装计划每次实时读取。服务不可用时显示错误并支持重试。

## Skill 版本管理

- 新技能默认从 `1.0.0` 开始，支持 `主版本.次版本.修订号` 格式的稳定版本。
- 作者从详情页点击「发布新版本」，自动带入当前技能信息并建议下一个修订号。
- 版本号不能重复，必须高于历史稳定版本；文件相同也可以使用新版本号发布。
- 每次发布保存独立的文件快照、更新日志、时间与文件指纹，已有版本不会被覆盖。
- 详情页可切换版本，阅读对应说明、预览文件并下载对应 ZIP。分享链接中的 `?version=1.0.0` 指定版本，版本不可用时需手动选择其他版本才能下载。
- 在 TP Cowork 桌面端进入「技能商店」搜索对应技能名称，即可直接下载安装。
- 管理员可从「审核管理」表格打开指定版本的详情及安全扫描报告，逐条通过或填写拒绝理由。
- 新版本需要重新审核，通过后对外公开。审核期间作者和管理员可查看；访客无法下载待审内容。
- 当前上传支持 UTF-8 文本文件，根目录必须包含精确大写命名的 `SKILL.md` 并具备符合 TP Cowork 规范的 YAML Frontmatter（自动剥离 `SKILL.md` 与 `toolbox.json` 的 UTF-8 BOM）；同时校验 Markdown 相对资源链接（跳过代码块）与 `toolbox.json` `requiredFiles`/`checksums`，升级发布时支持保留上一版本未重新上传的其余文件（增量更新）；最多 200 个文件，单文件 1 MB，合计 10 MB。

## 本地容器部署

```sh
docker compose up -d --build
docker compose logs --tail=100 app
```

应用地址为 `http://localhost:8080`，多阶段 Docker 构建会同时构建前端并打包到 Java 服务。全新本地数据库默认初始化 `admin / 123456`。

## 已有环境升级

项目名、Java 包名、JAR、环境变量与浏览器存储键已统一为 `tpcoworkhub`。

- 认证配置使用 `TPCOWORKHUB_AUTH_SECRET`、`TPCOWORKHUB_AUTH_TTL_MS`，已有环境应沿用原认证密钥的值。
- 新数据库默认名为 `tpcoworkhub`。**已有数据卷不会自动改库名**；升级时把 `DB_DATABASE` 设置为原数据库名，继续使用现有技能、账号和版本数据：

  ```sh
  DB_DATABASE=你的现有数据库名 docker compose up -d --build
  ```

- 浏览器登录存储改为 `tpcoworkhub.token`，升级后需要重新登录一次。
- 启动时自动补齐版本表、企业白名单配置表（`skill_auth_policy`）、反馈诊断表（`feedback` 扩展列与 `feedback_attachments`）并扩展简介字段；不会清空技能或历史版本。
- 企业 Skill 内网白名单可通过管理后台「Skill 白名单」（`/admin/skill-auth`）维护，也可通过 `TPCOWORKHUB_SKILL_AUTH_TARGETS_JSON` 在首次建库时初始化默认规则，并通过 `TPCOWORKHUB_SKILL_AUTH_INSECURE_HOSTS` 配置允许 `http` 协议的内网测试主机（默认 `isptest.tpasset.com`）。
- 反馈诊断包与截图默认落盘到 `TPCOWORKHUB_FEEDBACK_STORAGE_DIR`（本地默认 `./data/feedback-uploads`，Docker Compose 持久化挂载 `/data/feedback-uploads`），总磁盘配额由 `TPCOWORKHUB_FEEDBACK_MAX_STORAGE_BYTES` 控制（默认 2 GiB）；Nginx 需将 `client_max_body_size` 配置为 `25m` 以支持最大 10 MiB 诊断包与最多 5 张截图上传。服务端自动在 `server_diagnostic_events` 表留存 4xx/5xx、上游失败、慢请求与异常配置事件（默认保留 `TPCOWORKHUB_DIAGNOSTIC_RETENTION_DAYS=14` 天，不记录正常 2xx 心跳/轮询），通过 `X-Request-Id` 贯穿日志与响应头，并在反馈详情与下载包中自动关联展示；`deploy/nginx-tpcoworkapi.conf` 已为高频心跳与轮询路径提供 `access_log off;` 降噪配置。
- 客户端在线更新安装包默认落盘到 `TPCOWORKHUB_RELEASE_STORAGE_DIR`（本地默认 `./data/release-packages`，Docker Compose 持久化挂载独立卷 `release-packages:/data/release-packages`），后台按 5 MB 分片上传并在每个 `(platform, arch)` 下自动保留最近 5 个版本（生效版本受保护）；详细接口与内网 Nginx 流式下载配置见 [API.md](API.md) 和 [客户端在线更新说明](doc/client-releases-update.md)。
- 已有技能如有版本记录可直接查看。只有旧式单条记录、没有文件快照的技能需由作者发布一次文件版本；页面不会虚构历史版本。

## 生产部署

复制 `.env.production.example` 为 `.env.production`，设置域名、独立的数据库密码、认证密钥和管理员密码；已有数据库同时设置 `DB_DATABASE`。域名 DNS 应指向当前服务器。

```sh
docker compose --env-file .env.production -f docker-compose.prod.yml up -d --build
docker compose --env-file .env.production -f docker-compose.prod.yml logs --tail=100 app
```

Caddy 提供 HTTPS 及前端路由回退，数据库只在容器网络中开放。

API 说明见 [API.md](API.md)。TP Cowork 系统浏览器授权流程见 [桌面浏览器登录](doc/desktop-auth.md)。

## 登录后下发 New API 模型配置

桌面端携带 SkillHub 登录凭证请求 `GET /tpcoworkapi/client-config`（兼容 `/api/v1/client-config`）。服务端先读取当前账号的显式绑定。没有显式绑定时，使用已认证的 SkillHub 用户名在默认 New API 集成账号下查找唯一同名令牌。服务端验证令牌归属及状态后读取个人密钥，再查询模型列表。响应包含 `userId`、`baseURL`、`apiKey`、`models`、`defaultModel` 和 `quotaStatus`，并禁止缓存。桌面对话直连 New API。

部署参数见 `.env.production.example`。`NEWAPI_API_URL` 是服务端可达的网关根地址（包括 `/modelgw`，不含 `/v1`），`NEWAPI_PUBLIC_BASE_URL` 是桌面可达的模型地址（包括 `/modelgw/v1`）。管理 PAT 仅需 `api_key:read` 和 `api_key:reveal`，保存在服务端，不能填模型 `sk-` 密钥。生产使用 HTTPS。

共用集成账号时，统一设置 `NEWAPI_MANAGEMENT_USER_ID` 和 `NEWAPI_MANAGEMENT_TOKEN`，`NEWAPI_BINDINGS_JSON` 可保留为 `{}`。开通用户时，在该 New API 账号下新建令牌，把表单的「名称」填成 SkillHub 用户名。使用独立 New API 账号时，可按 SkillHub 用户 ID 指定显式绑定，例如 `{"hub-user-id":{"userId":7,"tokenId":21,"managementToken":"<该账号的管理 PAT>"}}`。同一集成账号下已有的 `{"hub-user-id":21}` 也可继续使用。

令牌未找到、重名或显式绑定无效时，接口返回 `not_assigned`，并通过 `assignmentReason` 区分原因。令牌禁用、过期、余额耗尽或模型列表为空时，接口也不会下发密钥。上游访问失败返回 502。New API 的搜索和取 Key 请求受网关限流配置约束。网关继续对每次模型请求检查权限、有效期与额度。退出桌面会移除本机托管模型。账号离职、停用或密钥泄露时，在 New API 撤销对应令牌。

认证与授权参考 [OWASP ASVS 5.0.0](https://asvs.owasp.org/)、[Authentication Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html)、[Session Management Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html)。回归覆盖登录凭证验签/过期/类型、用户归属、冒名参数、失败时不发卡和退出后的延迟响应。2026-11-17 本地验证：65 项 Java 测试通过；真实 wangyb 登录取得 4 个 Step 模型，桌面 Host 直接请求 New API 完成流式回复，退出后移除个人模型；未登录和伪造身份请求被拒绝。

现有 SkillHub 登录仍沿用 `passwordHash` 等值比对，本次未改造密码存储或加入服务端令牌撤销；这次接入验证不代表整个认证系统通过 ASVS 审计。当前本地已按部署者选择开启 New API 自用模式，使未单独定价的模型可用；正式收费部署需另行配置价格。

## 模型兜底

管理员登录 SkillHub 后，在导航栏打开「模型兜底」。填写备用供应商的 HTTPS API 地址和密钥，点击「获取可用模型」，勾选要提供给桌面的聊天模型并选择默认模型后保存。SkillHub 使用供应商的 OpenAI 兼容模型列表接口，已保存的地址可以使用原密钥刷新。平时保持开关关闭。New API 不可用时开启并保存，SkillHub 会向已登录的桌面下发备用配置，并通过自身转发聊天请求，无需访问 New API。关闭后，桌面恢复正常的个人模型配置。

新版桌面每 30 秒查询开关变化，登录时也会读取当前配置。备用供应商的密钥加密保存在 SkillHub，桌面收到的是仅用于兜底聊天的 15 分钟凭证。修改配置或切换开关时，之前签发的凭证立即停止受理新请求。更换供应商地址时需重新填写密钥。
