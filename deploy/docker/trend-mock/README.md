# trend-mock — 热度来源本地模拟服务

平台 SPI 计划 X1。YouTube Data API 项目 key 到位前，热度来源接入包 `trend-youtube`（`plugins/shop-plugin-trend-youtube`）在 dev / staging 对接它；app 的集成测试 `SelectionSignalIntegrationTest` 用 Testcontainers 从本目录构建（`SharedContainers.trendMock()`）。Node 22 标准库，无依赖，数据按查询词确定性生成。

## 接口
| 接口 | 说明 |
| --- | --- |
| `GET /youtube/v3/search` | `q`（必填）、`maxResults`（≤ 50）、`regionCode`、`publishedAfter` / `publishedBefore`（接受不校验）、`key`。每个词 5–9 条视频（id、标题、频道、发布时间按词生成），`pageInfo.totalResults` 为条数 × 37 |
| `GET /youtube/v3/videos` | `id`（逗号分隔，≤ 50）、`key`；返回 `statistics.viewCount`（search 出现过的 id） |
| `GET /_mock/health` | 健康检查 |
| `GET /_mock/requests` | 收到的 YouTube 请求（方法、路径、q，不含 key） |
| `POST /_mock/fault` | 故障注入：`{"status": 503, "count": 2}` 之后 2 次返回 503；不给 count 为一直返回；`{"status": 403, "reason": "quotaExceeded"}` 模拟配额用完；429 带 `retry-after: 2`；`{"status": 0}` 清除 |
| `POST /_mock/reset` | 清空请求记录与故障 |

鉴权：`key` 缺失 403（`forbidden`），`key=bad-key` 400（`keyInvalid`），其他值都接受。日志只打印方法、路径、状态码。

## 运行与测试
- compose 服务 `trend-mock`（profile `dev-mocks`，本机端口 dev 12117、staging 22117，只绑回环）；后端连接 `youtube-main` 的 `base-url` 经 `YOUTUBE_BASE_URL`（compose 缺省 `http://trend-mock:12117/youtube/v3`）。
- `node --test deploy/docker/trend-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实 YouTube：`YOUTUBE_BASE_URL` 留空（包缺省 `https://www.googleapis.com/youtube/v3`），secrets 文件加 `SHOP_SECRET_<环境>_YOUTUBE_API_KEY`；待账号到位后复演（核对配额消耗与数据）。
