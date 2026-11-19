# shop-spi-ai — AI 模型能力契约

> 规格：AI 自动化页「智能体架构 → 组成」「护栏」「成本」（`docs/design/01-总纲/21-AI 驱动的全链路自动化.md`）；评审页模块命名表（`channel-ai` → `shop-spi-ai` + `shop-plugin-ai-claude`）；工程与规范“商业能力 SPI 与业务身份规范”“能力提供方的统一外形”；计划 `docs/plans/platform-spi-wave3.md` N1；设计变更 `docs/design-changes/platform-spi.md` #500–#503。

## 职责
AI 模型提供方（当前 Claude API）与平台之间的契约：接口、标准模型、能力枚举、结束原因与超时常量，不含实现。包（`plugins/shop-plugin-ai-*`）以 provided 依赖它，平台只有 agent 模块（`AiModelGateway`）以 compile 依赖它并经 `SpiInvoker` 调用（ArchUnit「AI 模型只经 agent 模块调用」）。

## 对外
- `AiModelProvider extends CapabilityProvider`（`@SpiContract(capability = "ai", version = "1.1")`）：`complete(ctx, CompletionRequest) → CompletionResult`（`@SpiOperation(breaker = true, timeoutMs = AiTimeouts.COMPLETE_MS)`，300 秒兜底）；可选端口 `batches()` → `BatchPort`：`submit(ctx, List<BatchItem>) → 批次 id`（经熔断）、`poll(ctx, id) → BatchStatus`、`results(ctx, id) → List<BatchItemResult>`（不经熔断；结果按 customId 对应，不按顺序）。
- 模型：`CompletionRequest(modelTier, model, systemPrompt, cacheSystemPrompt, messages, outputJsonSchema, maxOutputTokens, effort)`（`model` 为平台从 sys_config 解析出的模型名，空时包按档位取连接参数缺省；`effort` 取 `low / medium / high / xhigh / max` 或空）；`Message(role, text)`；`CompletionResult(model, text, usage, stopReason)`（`model` 为实际作答的模型，回落时可能与请求不同；`refused()`）；`Usage(input, output, cacheRead, cacheWrite)`；`BatchItem(customId, request)`（customId `^[a-zA-Z0-9_-]{1,64}$`）、`BatchStatus`、`BatchItemResult(customId, outcome, result, errorType)`。`toString` 不输出提示词、消息与输出正文。
- `ModelTier { LIGHT, STANDARD }`；`AiCapability { STRUCTURED_OUTPUT, PROMPT_CACHE, BATCH }`（BATCH ↔ 批量端口，其余不对应端口，TCK `com.yuanyuan.spi.tck.ai.AiModelProviderTck`）；`StopReasons`（end_turn、max_tokens、refusal、stop_sequence）。
- 错误：拒答不是异常；429 → RATE_LIMITED（带 retry-after）、5xx / 529 / 连接失败 → RETRYABLE、401 / 403 → AUTH_FAILED、402 → QUOTA_EXHAUSTED、其余 4xx → INVALID_REQUEST、读超时 → UNKNOWN_OUTCOME。
- 花费不在契约里：包只回报用量，单价、预算、审计在平台侧。
- **1.1**（X1-1，platform-spi #602）：`CompletionRequest.serverTools`（`ServerTool(WEB_SEARCH / WEB_FETCH, maxUses 1–20, allowedDomains)`，`withServerTools`）、`CompletionResult.citations`（`Citation`）与 `serverToolUsage`（`ServerToolUsage(webSearchRequests, webFetchRequests)`）；1.0 的构造器保留；`AiCapability.SERVER_TOOLS`（不对应端口；没声明的提供方平台不发服务端工具）。按次费用由平台计。

## 依赖
只依赖 shop-spi-base（Enforcer `spi-contract-pure`）。

## 测试
`AiModelTest`（契约注解、请求校验与归一、toString 不泄露、拒答是结果、批量模型校验）。契约行为由 shop-spi-tck 的 `AiModelProviderTck` 校验。

## 规则
- 小版本只加不改；改签名升主版本并同步包的 `spiRequires`。
- 模型、包的日志与异常消息不得包含提示词与输出正文。
