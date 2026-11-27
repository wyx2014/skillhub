# TP Cowork 桌面端在线状态接入指南

本文档说明 TP Cowork 桌面端如何接入 SkillHub 的在线状态上报，以便管理员在管理后台「在线用户」（`/tp-cowork/admin/online-users`）实时查看当前在线用户与设备分布。

## 1. 混合兼容机制（老版本零改造可用）

- **老版本兜底**：现有桌面端登录后每 5 分钟刷新一次 `GET /tpcoworkapi/client-config`。SkillHub 后端已在该接口内静默记录在线状态（`source = client_config`，离线判定窗口 7 分钟）。未升级的客户端也能立即出现在在线用户视图中（标记为「兼容 / 老版本」）。
- **新版本精准上报**：升级接入下述心跳与下线接口后（`source = heartbeat`，离线判定窗口 3 分钟），可获得：
  - 分钟级在线/离线感知，主动退出秒级下线；
  - 同账号多台设备独立区分与汇总；
  - 准确的客户端版本号（`appVersion`）与操作系统/架构（`platform` / `arch`）；
  - 同一用户存在活跃心跳设备时，服务端自动抑制其 `legacy` 兜底记录，不会重复计数。

## 2. 接口契约

所有请求直接发往 SkillHub Origin 下的 `/tpcoworkapi/**`（与 `client-config` 路径规范一致），请求头携带：

```http
Authorization: Bearer <SkillHub accessToken>
Content-Type: application/json
```

### 2.1 心跳上报

```http
POST /tpcoworkapi/client/heartbeat
```

请求体：

```json
{
  "deviceId": "8f2a9c40-3e1d-4a5b-9f12-7c8d9e0f1a2b",
  "appVersion": "0.2.2",
  "platform": "macos",
  "arch": "arm64"
}
```

字段约束：

- `deviceId`：**必填**，1–128 位字符，仅允许 `[A-Za-z0-9._:@-]`，不可使用保留值 `legacy`。建议客户端首次启动时随机生成一个匿名 UUID 并持久化保存在本机应用数据目录，不要包含机器名或个人隐私信息。
- `appVersion`：选填，最多 64 字符，客户端版本号（不带 `v` 前缀，例如 `0.2.2`）。
- `platform`：选填，建议传 `macos` / `windows` / `linux`（服务端也会自动兼容 `darwin`、`win32` 等值）。
- `arch`：选填，建议传 `arm64` / `x64`（服务端自动将 `aarch64` 规整为 `arm64`、`x86_64`/`amd64` 规整为 `x64`）。

成功响应：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "serverTime": 1795596000000,
    "nextIntervalSec": 60
  }
}
```

### 2.2 主动下线

```http
POST /tpcoworkapi/client/offline
```

请求体：

```json
{
  "deviceId": "8f2a9c40-3e1d-4a5b-9f12-7c8d9e0f1a2b"
}
```

成功响应：`{ "code": 200, "message": "success", "data": null }`（幂等）。

## 3. 桌面端建议实现节拍

1. **启动与登录**：用户完成登录授权或启动恢复有效登录态后，立即调用一次 `/tpcoworkapi/client/heartbeat`。
2. **周期保活**：按响应中的 `nextIntervalSec`（默认 60 秒）叠加 `±5 秒` 随机抖动定时上报，避免整点惊群。
3. **休眠与弱网恢复**：监听系统唤醒或网络重连事件，立即补发一次心跳；单次心跳失败静默忽略，等待下一轮重试，不向用户弹窗报错。
4. **退出与切号**：在退出登录、切换账号或应用正常关闭前，以 2 秒短超时 best-effort 调用 `/tpcoworkapi/client/offline`，不阻塞退出流程；若进程异常崩溃或直接断网，服务端会在 3 分钟后自动判为离线。
5. **凭证失效**：若心跳收到 HTTP `401`，停止定时心跳（与现有账号失效处理保持一致）。

## 4. 快速联调命令

```bash
HUB_ORIGIN='http://localhost:8080'
TOKEN='<SkillHub accessToken>'

# 1. 上报心跳
curl -sS -X POST "$HUB_ORIGIN/tpcoworkapi/client/heartbeat" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"deviceId":"dev-demo-001","appVersion":"0.2.2","platform":"macos","arch":"arm64"}'

# 2. 管理员查询在线用户（需管理员 token）
curl -sS "$HUB_ORIGIN/tpcoworkapi/admin/online-users" \
  -H "Authorization: Bearer <Admin accessToken>"

# 3. 主动下线
curl -sS -X POST "$HUB_ORIGIN/tpcoworkapi/client/offline" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"deviceId":"dev-demo-001"}'
```
