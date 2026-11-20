# ayrshare-mock — Ayrshare 本地模拟服务

平台 SPI 计划 G3（用户决定 G3-2：Ayrshare 主用）。Ayrshare 账号开通前，发布接入包 `publish-ayrshare`（`plugins/shop-plugin-publish-ayrshare`）在 dev / staging 对接它；app 的集成测试 `GrowthPublishIntegrationTest` 用 Testcontainers 从本目录构建（`SharedContainers.ayrshareMock()`）。Node 22 标准库，无依赖，状态在内存。

## 接口（与官方同形，只实现接入包用到的部分）
| 接口 | 说明 |
| --- | --- |
| `POST /api/post` | `post`、`platforms`（一个）、`mediaUrls`、`idempotencyKey`、`notes`、`pinterestOptions.link`。成功 `{status: "success", id, postIds: [{platform, id, postUrl}]}`；TikTok 首次 `id: "pending"`。平台未连接 400 code 156；重复 idempotencyKey 400 code 186（真实返回码未核实） |
| `GET /api/post/:id` | 状态 success / pending / deleted；不存在 400 code 221。TikTok 第一次查询仍 pending，之后 success |
| `DELETE /api/post` | `{id}`；已删除 400 code 383 |
| `GET /api/history` | 最近 100 条（含 notes），接入包「先查后发」用 |
| `POST /api/analytics/post` | `{id}` → `{<平台>: {analytics: {...}}}`（Pinterest impression 1200、outboundClick 18 等固定值） |
| `GET /api/user` | `activeSocialAccounts`、`displayNames`（username `vsmallshop`） |
| `GET /connect?platform=&redirect=` | 假授权页（不是官方接口；Premium 档在 Ayrshare 后台连接账号）：把平台标为已连接，302 回 redirect |
| `GET /_mock/health`、`/_mock/posts`、`/_mock/requests` | 健康检查、帖子（含幂等键、平台、链接、notes）、请求记录（方法、路径，不含请求头） |
| `POST /_mock/faults` | `{"kind": "content" | "ratelimit" | "server" | "auth" | "timeout", "count": 1, "ms": 3000}`：之后 count 次发帖返回内容被拒（400 code 230）/ 429 / 500 / 401 / 延迟 ms 再应答（帖子照建，模拟「已受理但客户端超时」） |
| `POST /_mock/accounts` | `{"platforms": ["instagram"]}` 替换已连接的平台（缺省 pinterest、instagram、facebook、tiktok） |
| `POST /_mock/reset` | 清空帖子、请求、故障，恢复缺省已连接平台 |

鉴权：缺 `Authorization` 或 `Bearer bad-key` 返回 401 code 102。日志只打印方法、路径、状态码。

## 运行与测试
- compose 服务 `ayrshare-mock`（生产叠加文件挂到 profile `dev-mocks`，本机端口 dev 12118、staging 22118，只绑回环）；后端连接 `ayrshare-main` 的 `base-url` 经 `AYRSHARE_BASE_URL`（compose 缺省 `http://ayrshare-mock:12118/api`），假授权页经 `AYRSHARE_CONNECT_URL`（缺省 `http://localhost:<端口>/connect`）。
- `node --test deploy/docker/ayrshare-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实 Ayrshare：`AYRSHARE_BASE_URL`、`AYRSHARE_CONNECT_URL` 留空（包缺省官方地址与后台页面），`AYRSHARE_API_KEY_REF=secret:<环境>/publish/ayrshare/api-key`，secrets 文件加 `SHOP_SECRET_<环境>_PUBLISH_AYRSHARE_API_KEY`；**待账号到位后复演**（首先核对重复 idempotencyKey 的返回、history 是否带回 notes）。
