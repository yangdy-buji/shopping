# posthog-mock — PostHog 本地模拟服务

平台 SPI 计划 K2。PostHog 项目到位前，分析接入包 `analytics-posthog`（`plugins/shop-plugin-analytics-posthog`，服务端发件箱转发与漏斗查询）与买家站浏览事件在 dev / staging 对接它；Java 测试不依赖它（包的 TCK 与 app 的集成测试用进程内的录制服务器）。Node 22 标准库，无依赖，状态在内存（最多 20000 条）。

## 接口
| 接口 | 说明 |
| --- | --- |
| `POST /batch/`、`/capture/`、`/e/`、`/i/v0/e/` | 采集。`{api_key, batch: [{event, distinct_id, timestamp, uuid, properties}]}` 或单条 `{api_key, event, distinct_id, ...}`；任意 Content-Type 按 JSON 解析（买家站用 `text/plain` 免预检）；按 `uuid` 去重；`api_key` 不等于 `POSTHOG_MOCK_PROJECT_KEY`（缺省 `phc_mock_project_key`）返回 401，body 非法 400 |
| `POST /api/projects/{id}/query/` | 漏斗（`FunnelsQuery`，series 为 `EventsNode`）。`Authorization: Bearer <POSTHOG_MOCK_PERSONAL_KEY>`（缺省 `phx_mock_personal_key`）。先用 `$identify` 的 `$anon_distinct_id` 把匿名 id 并到用户 id，每人按时间顺序依次匹配各步，`dateRange` 按 UTC 日含两端；返回 `{results: [{action_id, name, order, count}]}` |
| `GET /_received[?event=名]`、`DELETE /_received` | 控制接口：收到的事件（event、distinct_id、timestamp、uuid、properties、lib、receivedAt）与清空 |
| `GET /_mock/fault`、`POST /_mock/fault` | 故障注入：`{"status": 503, "count": 3}` 之后 3 次采集返回 503（429 带 `Retry-After: 2`）；`{"count": 0}` 清除 |
| `GET /healthz` | 健康检查 |

CORS：`Access-Control-Allow-Origin: *`，OPTIONS 返回 204。日志只打印方法、路径、状态码与条数，不打印 key 与事件属性值。

## 运行与测试
- compose 服务 `posthog-mock`（本机端口 dev 12115、staging 22115，只绑回环）；后端经 `http://posthog-mock:12115`（compose 缺省 `POSTHOG_HOST`），本机浏览器经 `POSTHOG_BROWSER_HOST`（dev `http://localhost:12115`）。
- 看收到的事件：`curl -s localhost:12115/_received | jq '.events[] | {event, distinct_id}'`。
- `node --test deploy/docker/posthog-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实 PostHog：生产走 `prod.env` 的 `POSTHOG_HOST` 与 secrets 文件里的项目 key、个人 key（`SHOP_SECRET_<环境>_POSTHOG_PROJECT_KEY`、`..._PERSONAL_KEY`），待账号到位后复演。
