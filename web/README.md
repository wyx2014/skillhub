# tpcoworkhub Web

Vue 3 + TypeScript + Vite。首页支持关键词、分类、热门推荐、最近更新与网格或列表视图。分类数字跟随搜索词变化，推荐词从全部分类中搜索。从广场进入详情后，点击「返回搜索结果」恢复筛选和滚动位置。

详情页支持版本历史、文件预览、ZIP 下载与 TP Cowork 安装说明。指定版本不可用时保留原链接，用户选择其他版本后才显示下载入口。试用指令优先读取说明文档中「示例指令」「示例提示词」「试用示例」「Example prompt」或「Sample prompt」标题后的短纯文本引用，否则提供包含技能名称的通用提问。

新建技能和更新已有技能分别初始化表单。离开未提交的表单时提示确认，确认离开会丢弃所选文件和修改。新建时检查当前账号下的标识符是否已存在。已有技能从详情页点击「发布新版本」进行更新。

## PC 管理后台

后台复用 `src/styles/admin.css` 和 `src/components/Admin*.vue` 中的表格操作、筛选、分页和即时保存控件。工单的日志与报错条件在「更多筛选」中，白名单和 MCP 列表的次要操作在「更多」中。列表开关以服务器确认值为准，失败时在对应行显示错误。模型兜底的修改需要点击「保存配置」才会生效。

「审核管理」按每页 20 条展示待审核技能。「查看」打开待审版本的说明，点击安全扫描结果打开该版本的报告（`?version=1.0.0&tab=security`）。审核通过和拒绝仍需管理员权限，高风险技能保留原有确认流程。

## 语言和构建

导航栏的语言选择器支持中文和 English，默认中文，选择保存在 `tpcoworkhub.locale`。切换立即更新各页面、错误提示、日期、数量和页面元信息，保留当前路由、登录态和未提交的表单。技能名称、简介、更新日志及上传文件保留作者原文。

文案集中在 `src/lib/messages.ts`，由 `src/lib/i18n.ts` 提供翻译与格式化。新增界面文案使用 `t('中文原文', { 参数名: 参数值 })`，并补充英文词条；`npm test` 检查词条覆盖、插值、存储受限及语言切换行为。

```sh
npm install
npm run dev
npm test
npm run build
```

开发服务默认使用 `http://localhost:3001/tp-cowork/`，API 请求代理到 `http://localhost:8080`。生产环境通过项目根目录 Dockerfile 构建并由 Spring Boot 提供静态资源。

本地 Docker Compose 使用 `http://localhost:8080/tp-cowork`，构建参数 `VITE_API_GATEWAY_PREFIX` 设为空，页面直接请求 Spring Boot 的单层接口路径。本机手动构建可运行 `VITE_API_GATEWAY_PREFIX='' bun run build`；内网构建不设置该变量，继续使用下面的网关规则。

本地 `npm run dev` 使用 `/tpcoworkapi/users/login` 等单层接口路径，Vite 代理配置保持不变。`npm run build` 生成的生产 `dist` 为接口增加一层网关前缀，例如 `/tpcoworkapi/tpcoworkapi/users/login`；后端返回的文件上传路径也会转换。后端本身仍使用 `/tpcoworkapi/**`，生产网关转发时需要去掉外层 `/tpcoworkapi`。独立部署 `dist` 时可按以下配置转发：

```nginx
root /srv/www;

location ^~ /tpcoworkapi/tpcoworkapi/ {
    proxy_pass http://127.0.0.1:8080/tpcoworkapi/;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    client_max_body_size 25m;
}

location ^~ /tpcoworkapi/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    client_max_body_size 25m;
}

location = /tp-cowork {
    return 301 /tp-cowork/$is_args$args;
}

location /tp-cowork/ {
    try_files $uri $uri/ /tp-cowork/index.html;
}
```

将 `dist/` 内的文件部署到 `/srv/www/tp-cowork/`（可按实际目录调整 `root`）；访问 `/tp-cowork/`，登录页为 `/tp-cowork/login`，授权页为 `/tp-cowork/desktop/authorize`。Spring Boot 打包部署也支持这些前缀路径。双层路径的 `proxy_pass` 带 `/tpcoworkapi/` 后缀，去掉最外层前缀后转发给后端；保留的单层路径继续支持桌面客户端直接访问。若外部网关已经去掉一层前缀，后续代理直接保留后端路径即可。已有其他系统的 `/api/` 配置可以继续保留。可直接使用 [Nginx 接口配置片段](../deploy/nginx-tpcoworkapi.conf)。

网站登录保留 JSON 接口，请求头使用 `Basic cGlnOlRwYW0xMjM0NTYh`，密码按 `thanks,pig4cloud`（Latin1 key 与 IV）、AES-CFB、NoPadding 加密并以 Base64 提交。实现位于 `src/lib/login-encryption.ts`；需配套部署支持解密的新后端。登录成功后的业务请求继续使用 Bearer token，详见[登录接口](../API.md#登录)。

TP Cowork 的系统浏览器登录通过 `/tp-cowork/desktop/authorize` 复用网站登录态，流程和回调协议见[桌面浏览器登录](../doc/desktop-auth.md)。
