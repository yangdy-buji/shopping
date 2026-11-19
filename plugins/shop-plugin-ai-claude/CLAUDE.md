# shop-plugin-ai-claude — Claude API 接入包（包 code `ai-claude`，提供方 `claude`）

> 规格：AI 自动化页「组成」「成本」；计划 `docs/plans/platform-spi-wave3.md` N1；设计变更 `docs/design-changes/platform-spi.md` #502、#503；包的工程约定见 `plugins/CLAUDE.md`。

## 职责
实现 `shop-spi-ai` 的 `AiModelProvider`：用 Claude 官方 Java SDK（`com.anthropic:anthropic-java` 3.3.0）调用 Messages API（beta 端点）与 Message Batches API。SDK 及其传递依赖（Jackson 2、Kotlin、OkHttp、OpenTelemetry API 等 28 个坐标，以本模块 `dependency:tree` 为准）全部列在 `privateArtifacts`，只在包的 `lib/`；平台 classpath 没有任何 `com.anthropic` 类（app `AiPackageIntegrationTest`、ArchUnit「Claude SDK 不在平台」）。非关键包（加载失败或没有 key 时应用照常启动，AI 类调用返回 `AGT_AI_UNAVAILABLE`）。

## 行为
- 客户端：`AnthropicOkHttpClient.builder()`，显式 `apiKey`（凭证 `apiKey`）与 `baseUrl`（参数 `base-url`，缺省 `https://api.anthropic.com`），`maxRetries(0)`（重试由平台按分类决定），`timeout`（参数 `timeout-ms`，缺省 240 秒）；按「key 摘要 + base-url + 超时」缓存。SDK 3.x 以 `Authorization: Bearer <key>` 发送 key。不读 `ANTHROPIC_*` 环境变量。
- 模型：请求的 `model` 优先；否则按档位取参数 `model.standard`（缺省 `claude-opus-5-5`）/ `model.light`（缺省 `claude-haiku-5-5`）。
- 请求：系统提示放 `system` 块，`cacheSystemPrompt` 时加 `cache_control: ephemeral`；结构化输出 `output_config.format`（json_schema，schema 必须是 JSON 对象，否则 INVALID_REQUEST 且不发请求）；`effort` → `output_config.effort`；不发 `thinking`（Opus 5.5 只接受自适应，缺省即是）与 `temperature`。服务端拒答回落：非 Haiku 模型默认加 beta `server-side-fallback-2026-07-01` 与 `fallbacks: "default"`（Haiku 没有服务端回落；参数 `fallbacks=false` 可关）；批量请求不带回落。
- 结果：正文为各 text 块拼接；`model` 取响应里的（回落后的实际模型）；`stop_reason = refusal` 作为结果返回。
- 错误分类（`ClaudeAiModelProvider.classify`）：429 → RATE_LIMITED（retry-after 秒）、401 / 403 → AUTH_FAILED、402 → QUOTA_EXHAUSTED、408 / 409 / 5xx / 529 → RETRYABLE、其余 4xx → INVALID_REQUEST、读超时（cause 链上的 `SocketTimeoutException` 或 OkHttp 的 `timeout`）→ UNKNOWN_OUTCOME、其余 IO → RETRYABLE、响应无法解析等 → UNKNOWN_OUTCOME。消息只有操作、状态码、错误类型与 request-id。
- health 只看 `apiKey` 是否配置，不访问 Claude API。

## 测试
- `ClaudeAiModelProviderTckTest extends AiModelProviderTck`（17 例，录制服务器按 Claude 样例应答的 `ClaudeStub`，不调用真实接口、不需要 key）。
- `ClaudeAiModelProviderTest`：档位与模型、回落只对非 Haiku、缓存标记、schema、不发 thinking / temperature、缺 key 不发请求、402 → QUOTA_EXHAUSTED。
- app：`AiPackageIntegrationTest`（从 zip 加载、平台类加载器上没有 SDK、经运行时发补全与批量）、`AiModelGatewayIntegrationTest`。

## 规则
- 升级 SDK 版本时重跑 `dependency:tree` 同步 `privateArtifacts`（漏列 → 运行时 `NoClassDefFoundError`，TCK 看不出来，zip 加载的 app 用例才能发现）。
- 不在包里写用户可见文案、不记提示词与输出。
- 契约 1.1（X1-1，platform-spi #602）：描述版本 1.1、`spiRequires shop-spi-ai:[1.1,2.0)`；服务端工具映射官方工具——Opus / Sonnet 用 `web_search_20260209` / `web_fetch_20260209`（动态过滤），Haiku 用基础版 `web_search_20250305` / `web_fetch_20250910`（批量同样）；`web_search_result_location` 引用 → `Citation`，`usage.server_tool_use` → `ServerToolUsage`。
