# zernio-mock — Zernio（原 Late）本地模拟服务

平台 SPI 计划 G3（用户决定 G3-2：Zernio 备用）。Zernio 账号开通前，备用发布接入包 `publish-zernio`（`plugins/shop-plugin-publish-zernio`）在 dev / staging 对接它；app 的集成测试 `GrowthPublishIntegrationTest` 用 Testcontainers 从本目录构建（`SharedContainers.zernioMock()`）。Node 22 标准库，无依赖，状态在内存。

## 接口（与官方同形，只实现接入包用到的部分）
| 接口 | 说明 |
| --- | --- |
| `POST /api/v1/posts` | `content`、`platforms: [{platform, accountId, platformSpecificData}]`、`mediaItems`、`publishNow`；头 `Idempotency-Key`：同键再发 200 与原帖。成功 201（published；TikTok 为 publishing）；账号不存在 404 `account_not_found`；内容被拒 207（post.status failed、errorCategory content_policy） |
| `GET /api/v1/posts/:id` | `{post}`；publishing 查一次后变 published；不存在 404 `post_not_found` |
| `GET /api/v1/analytics?postId=` | `{posts: [{analytics: {impressions: 800, likes, comments, shares, saves, clicks: 21, views}}]}` |
| `GET /api/v1/connect/:platform?profileId=&redirect_url=` | `{authUrl}`（指向本服务的假授权页，地址前缀 `ZERNIO_MOCK_PUBLIC_URL`） |
| `GET /api/v1/accounts` | `{accounts: [{_id, platform, username, displayName}]}`（缺省四个平台各一个 `acc_<平台>_vsmallshop`） |
| `GET /oauth/:platform?redirect_url=` | 假授权页：新建（或复用）该平台账号，302 回 `redirect_url?connected=&accountId=&username=` |
| `GET /_mock/health`、`/_mock/posts`、`/_mock/requests` | 健康检查、帖子（含幂等键、平台、账号）、请求记录（不含请求头） |
| `POST /_mock/faults` | `{"kind": "content" | "ratelimit" | "server" | "auth" | "timeout", "count": 1, "ms": 3000}`（429 带 `Retry-After: 7`，503，401，延迟应答） |
| `POST /_mock/accounts` | `{"accounts": [{platform, username}]}` 替换账号列表 |
| `POST /_mock/reset` | 清空帖子、请求、故障，恢复缺省账号 |

鉴权：缺 `Authorization` 或 `Bearer bad-key` 返回 401 `invalid_credentials`。日志只打印方法、路径、状态码。

## 运行与测试
- compose 服务 `zernio-mock`（生产叠加文件挂到 profile `dev-mocks`，本机端口 dev 12119、staging 22119，只绑回环）；后端连接 `zernio-main` 的 `base-url` 经 `ZERNIO_BASE_URL`（compose 缺省 `http://zernio-mock:12119/api/v1`）；`ZERNIO_MOCK_PUBLIC_URL`（缺省 `http://localhost:<端口>`）是浏览器打开假授权页的地址。
- `node --test deploy/docker/zernio-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实 Zernio：`ZERNIO_BASE_URL` 留空（包缺省 `https://zernio.com/api/v1`），`ZERNIO_API_KEY_REF=secret:<环境>/publish/zernio/api-key`、`ZERNIO_PROFILE_ID`，secrets 文件加 `SHOP_SECRET_<环境>_PUBLISH_ZERNIO_API_KEY`；**待账号到位后复演**。
