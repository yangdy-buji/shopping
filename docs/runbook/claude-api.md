# Claude API（AI 模型接入）runbook

平台 SPI 计划 N1（设计变更 `docs/design-changes/platform-spi.md` #500–#512）。AI 模型经接入包 `ai-claude`（`plugins/shop-plugin-ai-claude`，官方 Java SDK）调用，平台唯一入口是 agent 模块的 `AiModelGateway`。开关 `agent.ai` 默认关闭。

## 现状（key 与预算到位前）
- dev / staging：compose 的 `claude-mock`（`deploy/docker/claude-mock`，本机端口 dev 12114、staging 22114），后端经 `ANTHROPIC_BASE_URL=http://claude-mock:12114`，key 引用 `ANTHROPIC_API_KEY_REF=env:ANTHROPIC_MOCK_API_KEY`（占位值，不是密钥）。
- 生产：`deploy/env/prod.env` 已设 `ANTHROPIC_BASE_URL=https://api.anthropic.com`、`ANTHROPIC_API_KEY_REF=secret:prod/anthropic/api-key`；没有 key 时包照常 ACTIVE（非关键，不影响启动与下单），AI 调用得到 AUTH_FAILED → `AGT_AI_UNAVAILABLE`。

## 接入真实 Claude API
1. 在 Anthropic Console 建 workspace 与 API key，**在 Console 设置 workspace 的月度花费上限**（平台的月预算是第二道闸，不替代 Console 的上限）。
2. key 写进仓库外的 secrets 文件（dev：`~/.config/yuanyuan/dev.secrets`；生产：`prod.secrets`）：`SHOP_SECRET_<环境>_ANTHROPIC_API_KEY=<key>`，并在该环境的 env / secrets 里设 `ANTHROPIC_API_KEY_REF=secret:<环境>/anthropic/api-key`、`ANTHROPIC_BASE_URL=https://api.anthropic.com`。不要把 key 写进仓库。
3. 部署后核对：`/actuator/health` 的 `spiPlugins` 里 `ai-claude` 为 ACTIVE；web / worker 启动日志有 `SPI package ai-claude … active`。
4. 管理后台「参数与功能开关」：确认 `agent.ai.monthly-budget-usd`（缺省 200）、角色子预算 `agent.ai.role-budget.<角色>`（可选）、模型名 `agent.ai.model.standard` / `.light`、单价 `agent.ai.price.<模型>.*`（与官网价核对）；最后打开开关 `agent.ai`。

## 复演（N1 卡「待 key 与预算到位后复演」）
dev 配真实 key、`agent.ai.monthly-budget-usd` 设 5：跑一次结构化输出同步调用与一次批量（两条），核对 `agt_ai_call` 的 `cost_usd` 合计与 Console 用量一致（批量按半价），`agt_ai_budget_month` 的 TOTAL 行与之相等；再把预算调到小于已花费，下一次调用返回 `AGT_AI_BUDGET_EXHAUSTED`、Console 无新请求。复演前 N1 只记「对桩通过」。

## 排查
- 调用返回 `AGT_AI_UNAVAILABLE`：看 `agt_ai_call` 最近的 `error_kind`（RATE_LIMITED / RETRYABLE / AUTH_FAILED / QUOTA_EXHAUSTED / UNKNOWN_OUTCOME / UNSUPPORTED）与日志 `claude messages failed: status=… type=… request-id=…`（request-id 可在 Console 查）。UNSUPPORTED 多为包未加载或被「扩展与接入」停用。
- `AGT_AI_BUDGET_EXHAUSTED`：`SELECT * FROM agt_ai_budget_month WHERE month = '<洛杉矶 yyyy-MM>'`，`error_kind` 为超出的范围（TOTAL 或 ROLE:<角色>）。调预算后立即生效（每次现读）。
- 花费异常：`SELECT model, role, skill, SUM(cost_usd) FROM agt_ai_call WHERE created_at >= … GROUP BY 1,2,3`；单价缺失的模型按已知最高价计并有 WARN `agent.ai price for model … is not configured`。
- 指标：`shop_agent_ai_calls_total{outcome, role}`、`shop_agent_ai_cost_usd_total{role}`，以及运行时的 `shop_spi_calls_total{spi="AiModelProvider"}`、熔断 `shop_channel_breaker_state{channel="claude"}`。
- 紧急停止：关开关 `agent.ai`（立即生效，已提交的批量照常收尾），或在「平台配置 → 扩展与接入」停用 `ai-claude`。
