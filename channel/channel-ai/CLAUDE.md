# channel-ai — AI 模型渠道（经 Octopus）

> 规格：AI 自动化页（`docs/design/01-总纲/21-AI 驱动的全链路自动化.md`）「智能体架构 → 组成 → 经 Octopus」；方案 `docs/plans/ai-octopus-centralization.md`；设计变更 `docs/design-changes/ai-octopus.md` ao-#1–#6。

## 职责
agent 模块的 AI 网关经 Octopus 调模型的出口：业务身份的 AI 绑定（`capabilities.ai.providers`）第一个为 `octopus` 时，`AiModelGateway` 调本模块，否则照旧经 SPI 调 `ai-claude` 接入包。本模块只做协议映射与连接参数，**不做治理**（开关、提示词登记、个人信息守卫、预算、审计、结构化输出判定都在 agent 网关）。

## 对外 api（`com.yuanyuan.channel.ai.api`，只给 agent 用）
- `AiChannelApi`：`boundConnection(身份)`（走 Octopus 时返回连接 id）、`complete(连接, CompletionRequest, CallMeta)`、`submitBatch(连接, List<BatchItem>, CallMeta)` → Octopus 批次 id、`pollBatch`、`batchResults`（结束后可重复取）。入参与结果复用 AI 契约（`shop-spi-ai`）的类型；失败一律抛 `SpiException`（分类见 ao-#4）。不要在事务里调用。
- `CallMeta(bizCode, role, skill, promptRef)`：只给 Octopus 统计用，不含提示词与变量。

## 实现
- `application/OctopusAiChannel`：绑定判定（身份链合并后的第一个提供方）；连接取 `capabilities.ai.settings.octopus.connection`，没有则 `shop.biz.default-connections.ai.octopus`；连接 provider 必须是 `octopus`；凭证 `secret` 经 `CredentialRefs`（env: / secret:）解析，空即 AUTH_FAILED；`app-name` 缺省 `shopping`；`timeout-ms` 缺省 240000、上限 290000。
- `infrastructure/OctopusCompletionClient`：`@RpcReference(version = "1.0", timeoutMs = 310000) CompletionPort`（字段注入，Pandora 关闭时为空 → RETRYABLE）；每次调用带 HMAC 签名的调用方（`CompletionCaller.signed`）。`OctopusMapping`：DTO 映射、Octopus 错误码与 RPC 异常 → `SpiException`。日志只有操作、错误码、异常类型。
- 测试替换：app 集成测试以 `@Primary` 注册 `new OctopusCompletionClient(假 CompletionPort, Clock)`（`AiOctopusRoutingIntegrationTest`），不经 Pandora。

## 配置（application.yml）
- 连接 `octopus-main`：`provider: octopus`，凭证 `secret: ${OCTOPUS_SECRET_REF:secret:${shop.env}/octopus/completion-secret}`，`app-name: ${OCTOPUS_APP_NAME:shopping}`，`timeout-ms: ${OCTOPUS_TIMEOUT_MS:240000}`。
- 绑定：根身份 2c `providers: ["${AI_PROVIDER_2C:claude}"]`、2b `providers: ["${AI_PROVIDER_2B:claude}"]`，两者都带 `settings.octopus.connection: octopus-main`。回退只需改回 claude；切换前提交的批次按记录的 provider_code 由原提供方收尾，所以 `ai-claude` 包在旧批次结束前不能下线。
- Pandora：与 channel-messaging 共用（`PANDORA_ENABLED`、`PANDORA_SAR_PATH`、`.credentials` 的 `[nacos]` 组；启动守卫 `PandoraSarGuard` 在 channel-messaging）。Octopus 侧要登记同名调用方与同一共享密钥（`llm.completion.callers.<app-name>.secret`，环境变量 `OCTOPUS_COMPLETION_SHOPPING_SECRET`）。

## 依赖
shop-common、shop-spi-ai、shop-spi-runtime、octopus-api（vendor 副本 `third_party/maven-repo`，依赖全部排除）、mw-pandora-springboot-starter（排除同 channel-messaging）。Modulith `allowedDependencies = {}`。ArchUnit：只有本模块（与 channel-messaging）能用 `com.yuanyuan.mw..`；Octopus 契约只在本模块；本模块只被 agent 调用。

## 测试
单测 `OctopusCompletionClientTest`（映射、签名、错误分类、RPC 超时、未注入）、`OctopusAiChannelTest`（绑定、缺省连接、凭证与超时上限、错误连接）；app `AiOctopusRoutingIntegrationTest`（2b 经 Octopus 的审计与计价、错误码、2c 仍走接入包、批量）、`ArchitectureRulesTest#rpcContractsAndPandoraAreOnlyUsedInTheirChannels`。
