# claude-mock — Claude API 本地模拟服务

平台 SPI 计划 N1（设计变更 platform-spi #510）。Claude API 的 key 与月预算到位前，AI 接入包 `ai-claude`（`plugins/shop-plugin-ai-claude`）在 dev / staging 对接它；Java 测试不依赖它（包的 TCK 与 app 的集成测试用进程内的录制服务器，样例同形）。Node 22 标准库，无依赖，状态在内存。

## 接口
| 接口 | 说明 |
| --- | --- |
| `POST /v1/messages` | 同步补全。带 `output_config.format.schema` 时按 schema 生成确定的合法 JSON（`enum` 取第一个、字符串 `mock`、整数 1、布尔 true、数组 1 个元素）；否则固定文本。系统提示带 `cache_control` 时第一次记缓存写入、之后记缓存读取。`temperature` 或 `thinking: disabled` 返回 400（与 Opus 5.5 一致） |
| `POST /v1/messages/batches` | 提交批量，`custom_id` 须唯一且符合 `^[a-zA-Z0-9_-]{1,64}$` |
| `GET /v1/messages/batches/{id}` | 第一次 `in_progress`，之后 `ended`（`MOCK_BATCH_POLLS` 调整处理中的查询次数，缺省 1） |
| `GET /v1/messages/batches/{id}/results` | JSONL，**按提交的倒序**（验证调用方按 `custom_id` 对应） |
| `GET /_mock/health`、`GET /_mock/requests`、`POST /_mock/reset` | 控制接口：健康、收到的请求摘要（方法、路径、模型、是否结构化 / 缓存 / 回落、beta 头；不含正文与 key）、清空 |

可预测的失败：模型名 `mock-refusal` → `stop_reason: refusal`；`mock-error-<状态码>` → 该状态码的官方错误体（429 带 `retry-after: 1`）。鉴权：`x-api-key` 或 `Authorization: Bearer` 非空即可。

## 运行与测试
- compose 服务 `claude-mock`（本机端口 dev 12114、staging 22114，只绑回环），后端经 `http://claude-mock:12114`（compose 缺省 `ANTHROPIC_BASE_URL`）。
- `node --test deploy/docker/claude-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实 Claude API：`docs/runbook/claude-api.md`。

服务端工具（平台 SPI 计划 X1-1，platform-spi #602）：请求 `tools` 里有 `web_search_*`（任意版本）时，应答先给 `server_tool_use` + `web_search_tool_result`，正文块带 `web_search_result_location` 引用（`https://news.example.com/gift-guide-2026`），`usage.server_tool_use.web_search_requests = 1`；结构化输出时数组给 3 条、名为 `subject` 的字段依次为几个礼品词、名字以 `url` 结尾的字段给 https 链接。`/_mock/requests` 摘要多 `webSearch`。
