# tpcoworkhub Web

Vue 3 + TypeScript + Vite。首页支持搜索、分类、热度/趋势/更新时间排序与网格/列表视图；详情页支持版本历史、文件预览及下载；作者可发布技能与新版本。

导航栏的语言选择器支持中文和 English，默认中文，选择保存在 `tpcoworkhub.locale`。切换立即更新各页面、错误提示、日期、数量和页面元信息，保留当前路由、登录态和未提交的表单。技能名称、简介、更新日志及上传文件保留作者原文。

文案集中在 `src/lib/messages.ts`，由 `src/lib/i18n.ts` 提供翻译与格式化。新增界面文案使用 `t('中文原文', { 参数名: 参数值 })`，并补充英文词条；`npm test` 检查词条覆盖、插值、存储受限及语言切换行为。

```sh
npm install
npm run dev
npm test
npm run build
```

开发服务默认使用 `http://localhost:3001`，API 请求代理到 `http://localhost:8080`。生产环境通过项目根目录 Dockerfile 构建并由 Spring Boot 提供静态资源。

所有接口统一使用 `/tpcoworkapi` 前缀，例如 `/tpcoworkapi/users/login`。独立部署 `dist` 时，前端静态资源由 Nginx 提供，接口按以下配置转发至配套新版后端：

```nginx
location ^~ /tpcoworkapi/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    client_max_body_size 12m;
}

location / {
    try_files $uri $uri/ /index.html;
}
```

将站点 `root` 指向 `dist` 的实际目录。这里的 `proxy_pass` 不带路径后缀，会保留 `/tpcoworkapi/`；后端也已使用相同前缀，部署时需配套更新。已有其他系统的 `/api/` 配置可以继续保留。可直接使用 [Nginx 接口配置片段](../deploy/nginx-tpcoworkapi.conf)。

TP Cowork 的系统浏览器登录通过 `/desktop/authorize` 复用网站登录态，流程和回调协议见[桌面浏览器登录](../doc/desktop-auth.md)。
