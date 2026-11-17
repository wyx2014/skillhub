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
- 详情页可切换版本，阅读对应说明、预览文件并下载对应 ZIP，URL 中的 `?version=1.0.0` 可分享指定版本。
- 新版本需要重新审核，通过后对外公开。审核期间作者和管理员可查看；访客无法下载待审内容。
- 当前上传支持 UTF-8 文本文件，根目录需包含 `SKILL.md` 或 `skills.md`；最多 200 个文件，单文件 1 MB，合计 10 MB。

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
- 启动时自动补齐版本表并扩展简介字段；不会清空技能或历史版本。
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

桌面端携带现有 SkillHub Bearer 登录凭证请求 `GET /tpcoworkapi/client-config`（兼容 `/api/v1/client-config`）。服务端按当前账号的固定用户 ID 查绑定，通过 New API 的受限管理接口取得专用密钥，再用该密钥查询可用模型；返回 `userId`、`baseURL`、`apiKey`、`models`、`defaultModel`、`quotaStatus`。响应禁止缓存。对话由桌面直接请求 New API，SkillHub 不代理模型流量。

部署参数见 `.env.production.example`。`NEWAPI_API_URL` 是服务端可达的网关根地址（包括 `/modelgw`，不含 `/v1`），`NEWAPI_PUBLIC_BASE_URL` 是桌面可达的模型地址（包括 `/modelgw/v1`）。管理 PAT 仅需 `api_key:read` 和 `api_key:reveal`，保存在服务端，不能填模型 `sk-` 密钥。生产使用 HTTPS。

`NEWAPI_BINDINGS_JSON` 以不可变 SkillHub 用户 ID 为键，值为预分配的 New API 令牌 ID。共用集成账户时用 `{"hub-user-id":21}`，并设置该账户的 `NEWAPI_MANAGEMENT_TOKEN`、`NEWAPI_MANAGEMENT_USER_ID`；每个用户使用独立 New API 账户时用 `{"hub-user-id":{"userId":7,"tokenId":21,"managementToken":"<该账户受限 PAT>"}}`。每张令牌的名称还须与当前 SkillHub 用户名一致，改名后需要管理员同步更新；不会按客户端传入的用户名搜索或自动取第一张卡。

没有绑定、令牌禁用/过期、余额耗尽或没有可用对话模型时不下发密钥；上游访问失败返回 502，不返回共享密钥。网关仍负责每次模型请求的权限、有效期与额度检查。退出桌面会移除本机托管模型，但已分发的 New API Key 是独立凭证；账号离职、停用或密钥泄露时，管理员还须在 New API 撤销对应令牌。

认证与授权参考 [OWASP ASVS 5.0.0](https://asvs.owasp.org/)、[Authentication Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html)、[Session Management Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html)。回归覆盖登录凭证验签/过期/类型、用户归属、冒名参数、失败时不发卡和退出后的延迟响应。2026-11-17 本地验证：65 项 Java 测试通过；真实 wangyb 登录取得 4 个 Step 模型，桌面 Host 直接请求 New API 完成流式回复，退出后移除个人模型；未登录和伪造身份请求被拒绝。

现有 SkillHub 登录仍沿用 `passwordHash` 等值比对，本次未改造密码存储或加入服务端令牌撤销；这次接入验证不代表整个认证系统通过 ASVS 审计。当前本地已按部署者选择开启 New API 自用模式，使未单独定价的模型可用；正式收费部署需另行配置价格。
