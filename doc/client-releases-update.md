# TP Cowork 客户端在线更新服务端与内网部署说明

SkillHub 提供 TP Cowork 桌面端安装包托管、灰度验证、全员发布与断点续传下载能力。管理员在管理后台「客户端版本」（`/tp-cowork/admin/client-releases`）上传 `.exe`（Windows）或 `.deb`（麒麟 Linux）安装包后，可先选定内部测试员工做灰度验证，验证通过后再一键全员发布；若发现异常可随时撤回，客户端会立即停止收到推送。

## 存储卷与磁盘容量管理

客户端安装包属于大体积二进制文件（单个最大支持 1 GB），独立落盘在 `TPCOWORKHUB_RELEASE_STORAGE_DIR` 指定的目录中，不写入数据库 BLOB 字段。在生产容器部署中（`docker-compose.prod.yml`），已新增独立持久化卷 `release-packages` 挂载到容器内 `/data/release-packages`，与反馈附件目录（`/data/feedback-uploads`）和数据库卷隔离，避免容器重建时安装包丢失。

为防止长期发版把内网服务器磁盘撑爆，服务端按 `(platform, arch)` 维度（例如 `windows / x64`、`linux / x64`、`linux / arm64`）自动只保留最近 `TPCOWORKHUB_RELEASE_MAX_RETAINED_PER_TARGET`（默认 5）个仍有安装包的版本（`status <> 'purged'`）。每次上传完成或执行「全员发布」将旧版本归档后，系统会自动裁剪超出的非活跃记录与磁盘文件：当前正在生效的 `published` 与 `gray` 版本受保护绝不会被误删；非活跃版本中优先彻底删除最旧的 `draft` 和 `withdrawn`（清理磁盘文件、灰度名单与数据库行）；若仍超出名额需要清理更老的 `archived` 正式版本，则删除其磁盘安装包与灰度名单，并将记录 `status` 更新为 `purged`（不再占 5 个安装包名额且管理后台列表默认隐藏、禁止下载与发布/撤回/编辑/删除），仅保留版本号与 `published_at` 历史元数据供强制更新计数。超过 24 小时未完成合并的临时分片目录（`.uploads/`）会在下次上传初始化时自动惰性清理。

## 强制更新自动判定（落后超过 3 个正式版本）

客户端检查更新接口 `GET /tpcoworkapi/client-releases/check` 会根据版本差距自动返回 `versionsBehind`（落后正式版本数）与 `forceUpdate`（是否强制更新），管理后台保持极简、无需手工维护强制更新开关。

判定规则采用单一精准的正式发布历史计数：仅统计同 `(platform, arch)` 下曾经在 SkillHub 全员正式发布过（`status IN ('published', 'archived', 'purged')` 且 `published_at IS NOT NULL`）的去重版本中 SemVer 严格高于客户端 `currentVersion` 的数量（绝不计入 `draft`、`withdrawn`、`gray`，也不再按 SemVer 版本号差值估算跨度，从而避免内网测试废包跳号导致误判强制更新）。由于被自动清理磁盘的旧正式版本会保留 `purged` 历史元数据，无论清理过多少次老安装包，正式版本差距计数始终保持 100% 精准。当最终命中的是灰度测试包（`release.isGray == true`）或无可用更新时，`forceUpdate` 固定为 `false`；命中正式版且 `versionsBehind > TPCOWORKHUB_RELEASE_FORCE_UPDATE_MAX_LAG`（默认 `3`，即落后 4 个及以上正式版本）时自动返回 `forceUpdate: true`。

## 心跳顺风车 `updateSignal` 与 10 分钟平滑分批放行

桌面端无需单独轮询检查更新接口，通过现有 `POST /tpcoworkapi/client/heartbeat` 即可在 1 分钟内感知版本推送。服务端会在心跳响应 `data` 中始终包含 `"updateSignal"` 字段：`{ "hasUpdate": boolean, "version": string | null, "forceUpdate": boolean, "isGray": boolean }`；当客户端未上报合法 `platform`/`arch`/`appVersion`，或更新计算发生任意异常时，服务端记录告警并降级返回 `"updateSignal": null`，保证在线心跳永远返回 HTTP 200。

为避免全员正式版发布瞬间数百台客户端同时触发下载拉垮内网带宽，心跳顺风车对全员正式版（`published`）启用默认 **10 分钟 5 批平滑放行**（每 2 分钟放行 20%，第 0/2/4/6/8 分钟依次覆盖 100% 用户）：服务端使用 SHA-256 对 `releaseId + ":" + userId` 前 4 字节做无符号取模分桶（不同发版重新打散首批评测用户），仅当 `now - publishedAt >= bucket * stepMs` 时在心跳中返回 `hasUpdate: true`，尚未轮到的用户返回 `{ hasUpdate: false, version: null, forceUpdate: false, isGray: false }`。命中灰度名单（`isGray: true`）的用户以及客户端主动调用 `GET /tpcoworkapi/client-releases/check` 接口永远不分批。

为防止高并发心跳压垮数据库，服务端按 `(platform, arch)` 在内存中缓存轻量只读发布快照（包含当前生效 `published` 版本、当前 `gray` 版本及灰度 `userId` 集合、历史正式发布版本号集合），默认缓存 `TPCOWORKHUB_RELEASE_HEARTBEAT_CACHE_TTL_SECONDS=30` 秒（设为 `0` 关闭）；本实例执行创建、修改灰度/说明、发布、撤回、删除操作时会立即失效对应 `(platform, arch)` 缓存，多实例部署下最多 30 秒内最终一致。

## 为什么不用放大 Nginx 的 25m 上传限制

现网 Nginx 默认配置了 `client_max_body_size 25m`，且 Java 后端容器默认堆内存仅 512 MB（`-Xms256m -Xmx512m`）。后台管理页上传大安装包时采用 **5 MB 固定分片上传**（`TPCOWORKHUB_RELEASE_CHUNK_SIZE_BYTES=5242880`），每一片请求体只有 5 MB，远低于 Nginx 25m 与 Spring Boot 12MB/25MB 限制，同时支持单分片失败重试。所有分片到达后，后端使用 64 KB 固定缓冲区顺序流式合并到目标文件并同步计算 `SHA-256`，整个过程堆内存占用保持在几 MB 以内，不会触发 OOM。

## 内网生产 Nginx 配置要点

安装包上传无需修改全局 `client_max_body_size 25m`。但客户端下载上百 MB 安装包时，如果 Nginx 开启了默认代理缓冲（`proxy_buffering on`）或读超时过短（默认 60 秒），容易导致下载被代理中断或占满 Nginx 临时磁盘。请在承载 Web 与接口转发的 Nginx `server` 块中，将 `deploy/nginx-tpcoworkapi.conf` 中新增的两个 `/client-releases/` 前缀规则放在原有 `/tpcoworkapi/` 规则同级（Nginx 会优先匹配更长的前缀 `^~`）：

```nginx
location ^~ /tpcoworkapi/tpcoworkapi/client-releases/ {
    proxy_pass http://127.0.0.1:8080/tpcoworkapi/client-releases/;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_buffering off;
    proxy_read_timeout 300s;
    proxy_send_timeout 300s;
    client_max_body_size 25m;
}

location ^~ /tpcoworkapi/client-releases/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_buffering off;
    proxy_read_timeout 300s;
    proxy_send_timeout 300s;
    client_max_body_size 25m;
}
```

大白话解释这两项参数：`proxy_buffering off;` 让 Nginx 边从 Java 服务端读数据边直接发给员工电脑，支持断点续传（`Range` 206）且不占代理临时磁盘；`proxy_read_timeout 300s;` 和 `proxy_send_timeout 300s;` 防止内网带宽较慢时下载超过 60 秒被 Nginx 误断连。改完配置后执行 `nginx -t && nginx -s reload` 即可生效。

## 环境变量一览

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `TPCOWORKHUB_RELEASE_STORAGE_DIR` | `./data/release-packages`（容器内 `/data/release-packages`） | 安装包与临时分片根目录 |
| `TPCOWORKHUB_RELEASE_MAX_FILE_BYTES` | `1073741824`（1 GiB） | 单个安装包允许的最大字节数 |
| `TPCOWORKHUB_RELEASE_CHUNK_SIZE_BYTES` | `5242880`（5 MiB） | 分片上传每片最大字节数 |
| `TPCOWORKHUB_RELEASE_MAX_RETAINED_PER_TARGET` | `5` | 每个 `(platform, arch)` 自动保留的最近版本数量 |
| `TPCOWORKHUB_RELEASE_FORCE_UPDATE_MAX_LAG` | `3` | 允许落后的最大正式版本数（正整数；落后数大于该值，即默认 `>= 4` 时自动触发 `forceUpdate: true`） |
| `TPCOWORKHUB_RELEASE_ROLLOUT_WINDOW_MINUTES` | `10` | 心跳顺风车全员正式版平滑放行总窗口（分钟；设为 `0` 表示关闭分批并立即 100% 放行） |
| `TPCOWORKHUB_RELEASE_ROLLOUT_BATCHES` | `5` | 心跳顺风车平滑放行批次数（小于 `1` 时按 `1` 处理） |
| `TPCOWORKHUB_RELEASE_HEARTBEAT_CACHE_TTL_SECONDS` | `30` | 心跳更新信号按 `(platform, arch)` 内存只读快照缓存 TTL（秒；设为 `0` 关闭缓存） |

## 常用发版操作流程

1. 进入管理后台「客户端版本」，点击右上角「发布新版本」，将打包好的 `.exe`、`.deb`、`.dmg` 或 `.zip` 文件拖入弹窗，页面会自动识别平台、架构和干净的 SemVer 版本号（自动剥离 `unsigned`、`signed`、`portable`、`win`、`win32`、`x64`、`arm64`、`mac` 等尾部打包修饰词，并在新建上传时于前后端拦截预发布段误含上述后缀的脏版本号；历史已落库记录仍可正常列表查看与撤回），填写发行说明后开始分片上传。
2. 上传完成后版本默认为「草稿」状态，不会推送给任何员工。点击该行「灰度发布」，通过姓名、账号或部门搜索并分页勾选测试员工，确认开启灰度。
3. 灰度员工在 TP Cowork 中检查更新时会优先看到更高的灰度版本，其余员工继续看到原全员发布版本。灰度验证期间可随时点击「灰度名单」增减测试人员。
4. 验证通过后点击「全员发布」，同平台架构下原有的已发布版本会自动转为「历史版本」，新版本立即面向全员推送。若发现线上问题，点击「撤回」即可瞬间停止推送。
