# shop-plugin-ai-claude — Claude API（AI 模型）

| 项 | 值 |
|---|---|
| 包 code | `ai-claude` |
| 提供方 | `claude` |
| 契约 | `shop-spi-ai` `[1.1,2.0)` |
| 关键包 | 否 |

## 作用
用 Claude 官方 Java SDK（包的私有依赖）调用 Messages API 与 Message Batches API，支持结构化输出、提示缓存、网页搜索 / 抓取工具。平台只经 agent 模块的 AI 网关 `AiModelGateway` 调用，使用方包括零售站的自动化与智能体（选品、引流文案、运营巡检等）和 B2B 站的 AI 接待、翻译。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站 `vsmall.2c` 与 B2B 根身份 `2b` 的 `ai.providers`，连接 `anthropic-main`。中国站不绑定 AI |
| 提供方选择 | 美国站 `AI_PROVIDER_2C`、B2B `AI_PROVIDER_2B`，缺省都是 `claude`（用本包）；设成 `octopus` 时改经 Octopus（channel-ai 走 Pandora RPC，**不经本包**）。dev / staging 的 2B 已切到 Octopus |
| 功能开关 | **`agent.ai`**（AI 网关总开关，缺省关）：关闭时所有 AI 调用返回 `AGT_AI_DISABLED`、不发请求。各功能另有自己的开关，如 B2B 的 `chat.ai`、`chat.translate`，选品的 `selection.ai-report`，引流的 `growth.ai-creative` |
| 凭证 | `apiKey` → `SHOP_SECRET_<环境>_ANTHROPIC_API_KEY`（缺省引用 `secret:<环境>/anthropic/api-key`，可用 `ANTHROPIC_API_KEY_REF` 改；生产为 `secret:prod/anthropic/api-key`） |
| 参数 | `ANTHROPIC_BASE_URL`（缺省 `https://api.anthropic.com`，dev / staging 指 claude-mock）、`ANTHROPIC_TIMEOUT_MS`（240000）、`ANTHROPIC_ENVIRONMENT`（缺省 `SANDBOX`） |
| 运行参数 | 模型名、月预算、单价在 sys_config：`agent.ai.model.standard` / `agent.ai.model.light`、`agent.ai.monthly-budget-usd` 等 |

## 未启用或不可用时
- 没有 key 或包加载失败：应用照常启动，AI 类调用返回 `AGT_AI_UNAVAILABLE`；规则类自动化、买家下单、手工编辑不受影响。
- health 只看 key 是否配置，不访问 Claude API。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
- 运维：[`docs/runbook/claude-api.md`](../../docs/runbook/claude-api.md)
