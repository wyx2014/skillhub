# 桌面浏览器登录

TP Cowork 使用系统默认浏览器打开 `/desktop/authorize`。浏览器已有tpcoworkhub登录态时，用户直接点击“确认登录”；未登录时进入网站原有的用户名、密码页面，成功后返回账号确认。可选择其他账号或取消。认证成功后显示“登录成功，请返回 TP Cowork”，桌面同步账号名称和技能商店登录态。

授权链接包含 `redirect_uri` 和随机 `state`，不包含账号 token。网站只允许回传至 `http://127.0.0.1:<临时端口>/callback`，拒绝外部地址、URL 凭证、额外路径、查询和 fragment。用户确认后通过 JSON POST 发送 `action: confirm`、`state` 与当前网站 token；取消发送 `action: cancel` 和 `state`。网站仅在桌面回复 `status: signed_in` 后显示登录成功。桌面验证网站 Origin、Host、路径和 state，并由 Host 验证 `users:me` 后保存凭证。

桌面退出登录保留浏览器的网站登录态；再次登录仍可直接确认。关闭标签页不自动取消桌面的等待，可以从桌面取消或等待超时。请求已过期、桌面关闭或浏览器拒绝连接本机时，页面提示回到 TP Cowork 重新发起登录。

Vue Router 和 Spring `SpaController` 都提供 `/desktop/authorize`，部署需包含新的 Web 构建和 SPA 转发配置。用户名密码请求仍为 `username/passwordHash`；登录响应采用内网接口的 `accessToken/refreshToken/userInfo` 结构，网站将 `accessToken` 存入 `tpcoworkhub.token`，回调 JSON 的字段仍叫 `token`。网站和 tp-coworkdsh 同时兼容旧服务的 `token/user` 响应。浏览器授权不回传刷新凭证，桌面收到访问凭证后继续通过 `users:me` 验证并保存账号。
