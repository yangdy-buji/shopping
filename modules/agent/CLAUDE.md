# agent — AI 智能体底座

> 规格：AI 自动化页（`docs/design/01-总纲/21-AI 驱动的全链路自动化.md`）「智能体架构 → 组成」「护栏」「成本」；评审页 A9 与模块命名表（预算、审计留平台侧）；计划 `docs/plans/platform-spi-wave3.md` N1（N2、N3 在本模块继续）；设计变更 `docs/design-changes/platform-spi.md` #504–#512。

## 职责
N1：平台唯一的 AI 调用入口 `AiModelGateway`（开关、提示词版本、个人信息守卫、月预算与角色子预算、审计、结构化输出校验、批量）。N2 起加动作网关、收件箱，N3 加读工具与日报。AI 模型经 SPI（契约 `shop-spi-ai`）调用，接入包 `plugins/shop-plugin-ai-claude` 不在平台 classpath。

## 对外（`com.yuanyuan.agent.api`）
- `AiCompletionApi`：`complete(AiCallCommand) → AiCallResult`；`submitBatch(AiBatchCommand) → 平台批次 id`；`batchResults(批次 id) → List<AiBatchItemResult>`（按 customId 对应）。不要在事务里调用。
- `AiCallCommand(biz, role, skill, promptCode, promptVersion, variables, schema, modelTier[, maxOutputTokens, effort])`；`AiBatchCommand(…, purpose, …, items)`；`AiOutcome { OK, REFUSED, INVALID_OUTPUT, BUDGET_EXHAUSTED, PII_BLOCKED, FAILED, PENDING }`：只有 OK 的正文可用。
- 服务端工具（X1-1，platform-spi #603）：`AiCallCommand.serverTools`（`AiServerTool(WEB_SEARCH / WEB_FETCH, maxUses, allowedDomains)`），`AiCallResult.citations`（`AiCitation`）与 `webSearchRequests`；N1 的构造器保留。提供方没声明 SERVER_TOOLS 时 `AGT_AI_UNAVAILABLE`。预检加「次数上限 × 单价」，花费加「搜索次数 × `agent.ai.price.web-search`（美元 / 千次，缺省 10）」，并入 `cost_usd`。
- 错误 `AgentError`（前缀 AGT_，资源 key 中英文）：`AGT_AI_DISABLED`、`AGT_AI_BUDGET_EXHAUSTED`（「AI 本月额度已用完」）、`AGT_PII_IN_PROMPT`（details：variable、kind）、`AGT_PROMPT_NOT_FOUND`、`AGT_PROMPT_VARIABLE_MISSING`、`AGT_AI_UNAVAILABLE`、`AGT_AI_BATCH_NOT_FOUND`、`AGT_AI_BATCH_NOT_ENDED`。调用方据此降级。
- 事件 `events.agent.AiBatchCompleted`（bizNo = 批次 id，带 purpose、skill、成功 / 失败条数、bizCode；不带提示词与输出）。

## 流程（`application.AiModelGateway`）
开关 `agent.ai`（关即 AGT_AI_DISABLED，不记审计）→ 提示词（`PromptRegistry`：classpath `prompts/<code>/v<n>.md` + `agt_prompt` 登记的 SHA-256，不一致拒绝）→ 个人信息守卫（`domain.PiiGuard`：变量名为姓名 / 邮箱 / 电话 / 地址 / 完整邮编，或值里有邮箱、美国电话、卡号、街道地址；键名以 id / no / number 结尾的纯数字不查电话与卡号；**姓名只能按变量名拦**）→ 渲染（`{{变量}}`，`=== user ===` 分隔系统提示与用户消息）→ 预算预检（`AiBudget`：本月累计 + 输入预估 > 上限即拒绝，TOTAL 与 `ROLE:<角色>`）→ 事务外 `SpiInvoker.provider(AiModelProvider.class, biz).execute(...)`（模型名取 sys_config 档位，系统提示要缓存）→ 按实际作答模型计价（`AiPricing`，单价缺失按已知最高价 + WARN）→ 累加预算（条件更新 + 重试）→ 判定（拒答 REFUSED；max_tokens 或 schema 不符 INVALID_OUTPUT；`domain.JsonSubsetSchema` 是结构化输出常用子集的校验器，平台不加第三方 JSON Schema 库）→ 审计。被拦、超预算、提供方失败也各记一行审计。
批量：提交时同样守卫与预检（预估 × `agent.ai.batch-discount`），写 `agt_ai_batch` 与每条一行 PENDING 审计；任务 `agent.ai-batch-poll`（worker，每 5 分钟，ShedLock，每轮 ≤ 20 个）查状态，结束后取结果、逐条写审计与花费、与批次状态同一事务发 `AiBatchCompleted`（条件更新防重复）；不看开关（已提交的批次已计费）。

## 数据（V202612229310，table-owners `agent:`）
`agt_prompt`、`agt_ai_call`（只存模型、提示词版本、输入 / 输出 SHA-256、用量、花费、结果；保留 13 个月，任务 `agent.ai-call-purge` 每月 1 日洛杉矶 04:53）、`agt_ai_budget_month`（`month` 洛杉矶业务月、`scope`）、`agt_ai_batch`。

## 配置
开关 `agent.ai`（默认 0，V202612229311）；sys_config `agent.ai.model.standard` / `.light`、`agent.ai.monthly-budget-usd`（200）、`agent.ai.role-budget.<角色>`（不配不限）、`agent.ai.batch-discount`（0.5）、`agent.ai.price.<模型>.{input,output,cache_read,cache_write}`、`agent.ai.price.web-search` / `.web-fetch`（X1-1）；`agent.ai.role-budget.selector` 120（X1，用户决定）。AI 提供方绑定在 application.yml 根身份 `2c`（`capabilities.ai.providers: [claude]`，连接 `anthropic-main`）。

## 依赖
shop-common、shop-events、shop-spi-runtime、shop-spi-ai、spring-boot-starter-jackson、shedlock；Modulith `allowedDependencies = {"config :: api"}`（N2 用）。

## 测试
单测 `PiiGuardTest`、`PromptTemplateTest`、`JsonSubsetSchemaTest`、`AiPricingTest`；app `AiModelGatewayIntegrationTest`（开关、审计、四类个人信息、超预算、拒答与输出不合法、提供方故障、轻任务档、批量）、`AiPackageIntegrationTest`（包从 zip 加载）。测试提示词在 app `src/test/resources/prompts/n1-test/v1.md`，`agt_prompt` 行由测试插入。

## 规则
- 其他模块只经 `AiCompletionApi` 使用 AI（ArchUnit「AI 模型只经 agent 模块调用」）；变量只放内部 id、状态、金额、州、邮编前 3 位。
- 新提示词：文件放调用模块的 `src/main/resources/prompts/<code>/v<n>.md`（`PromptRegistry` 按 classpath 读，selection 的 `trend-discover`、`trend-verify` 在 selection 模块，X1），用 `__agent__` 迁移登记版本与 SHA-256；改正文必须升版本。
- 日志不打印提示词、变量值与输出。
