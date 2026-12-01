# AI 调用统一收口到 Octopus：现状与方案

> 2026-11-30。依据：shopping `main` 026c16f、octopus `master` 810cbfe、Roo 知识库 `rpc/readme`（kb_lb88）与 `middleware/atlas-knowledge-base`（kb_us25）。
> **2026-11-30 用户批准「按推荐推进」**：§7 的 Q1–Q5 均按推荐（一期只搬模型通道；Pandora 放开到 channel-ai；计价由 shopping 按单价表；调用方用共享密钥 HMAC；Q3 网络先在 dev / staging 的 Tailscale 内网验证，生产上云时再定，期间保留 claude 接入包作回退）。设计变更记 `docs/design-changes/ai-octopus.md`（ao-#N）。实施进度见 §9。

## 1. 现状

### 1.1 shopping：AI 已经有统一入口，只是模型直连 Anthropic

shopping 里的 AI 调用并不是散落在各处，平台 SPI 计划 N1 已经收成一个入口：

```text
业务模块 ──AiCompletionApi──▶ agent.AiModelGateway ──SpiInvoker──▶ 接入包 shop-plugin-ai-claude ──HTTPS──▶ api.anthropic.com
 (selection/chat/b2b/          开关、提示词版本与哈希、个人信息守卫、         (ClaudeAiModelProvider，543 行)
  growth/agent 自身)           预算预检、审计 agt_ai_call、schema 判定、批量
```

- **调用方**：直接调用模型的有 5 个模块，另有 web-admin 只读用量。
  - agent：12 个技能，`SkillRunner` 加经营日报。
  - selection：`SelectionAi`、`TopicClusterer` 批量、`WebSearchTrendSource` 用 web_search。
  - chat：B2B 在线回答、复核、总结、翻译，由 `ChatAiCalls` 调用，带虚拟线程和并发名额。
  - b2b：`ListingTranslator`。
  - growth：`CreativeGenerator`。
  - web-admin：`AiUsageAdminController`、`B2bReportController`，只读用量。
- **提示词**：27 个文件，26 个编码。按调用模块的 classpath `prompts/<code>/v<n>.md` 存放，用 `__agent__` 迁移把 SHA-256 登记到 `agt_prompt`；改正文必须升版本。每个技能都有评测样例（`EvalSuiteTest`）和输出校验（`SkillOutputCheck` / `ReplyRules`）。
- **守护**：
  - ArchUnit 规定「AI 模型只经 agent 模块调用」：除 agent 外不得依赖 `com.yuanyuan.spi.ai`。
  - AI 写操作一律经 `ActionGateway`，带级别、限额、收件箱和回滚。
- **用到的模型能力**（契约 `CompletionRequest` / `CompletionResult`）：
  - 多轮消息、系统提示缓存。
  - 结构化输出，带 JSON schema。
  - `effort`、`maxOutputTokens`。
  - 服务端工具 web_search / web_fetch，返回 citations 和次数。
  - 用量：输入、输出、缓存读、缓存写四类 token，按实际作答模型计价。
  - `stopReason` 与拒答。
  - 批量：submit / poll / results，results 可在结束后重复取。
- **Pandora RPC 已有先例**：B2B 发信经 xs 的邮件 RPC（变更 b2b-#40）。
  - `channel-messaging` 的 `XsEmailClient` 用 `@RpcReference(version="1.0")`。
  - `MessagingSpiAdapter` 看连接的 provider：是 `xs-email` 就不走接入包，改走 RPC。
  - 配套已有：`PandoraSarGuard`（SAR 不可用时关掉 Pandora、记临时失败）、xs-api 的 vendor 副本 `third_party/maven-repo`、application.yml 的 `pandora.*`（只做 Consumer）。
  - ArchUnit 把 `com.yuanyuan.mw..` / `xs..` / `pandora..` 限定在 channel-messaging。

### 1.2 octopus：已是多模型 RPC 服务，但没有适合 shopping 的通用端口

- **基本情况**：`com.yuanyuan:octopus:0.0.1`，JDK 21，Spring Boot 4.0.3，跑在 pre 机器上。HTTP 端口 8867，Light-RPC 端口 18867。经 Pandora Starter 发布 `@RpcProvider`，用 Nacos 做注册发现，支持跨集群路由（中国节点的 Claude 请求转到 us）。
- **模型**：
  - Claude，有 API 和 CLI 两条通道。
  - Codex、Qwen、Gemini、DeepSeek、智谱。
  - 浏览器插件：经豆包 / ChatGPT 网页对话。
  - 模型链兜底与冷却。
  - 按模型的 5 小时、日、月配额。
  - 对接各家官方 Batch API。
- **现有端口**（`octopus-api`，包 `com.yuanyuan.mw.llm`）：
  - 通用的 `LlmChatPort`：只有 systemPrompt、userMessage、model、timeout，返回 content 和 modelUsed。
  - 若干 zc 交易系统的领域端口。
  - 集群内部转发口 `ClusterExecutionPort`：带 apiKey、baseUrl、cliCommand，**不能给外部应用用**。
- **对 shopping 的缺口**（已核对 `ClaudeApiAdapter`：只拼 system 加一条 user 消息）：
  - 没有 JSON schema 结构化输出。
  - 没有 cache_control 和缓存 token 用量。
  - 没有 web_search / web_fetch 与 citations。
  - 没有 effort、stopReason 和拒答标识。
  - 没有多轮消息（集群口有，通用口没有）。
- **治理缺口**：
  - RPC 层不鉴权，调用方身份只靠自报的 `appName`。
  - 没有按调用方划分的配额。
  - 兜底链可能落到非 Claude 模型或浏览器通道。
  - 只用 H2 存储，单实例。
- **日志**：只记长度，不记原文（`LlmChatPortImpl`），这一点符合 shopping 的要求。

## 2. 关键判断：哪一层搬到 Octopus

| 层 | 内容 | 放哪里 | 理由 |
|---|---|---|---|
| L0 模型通道 | 选模型、上游 API、密钥、兜底与冷却、上游配额、Batch API、模型升级 | **Octopus** | 这一层正是要独立迭代的部分；shopping 以后不再持有 Anthropic key |
| L1 治理 | 开关、个人信息守卫（出站前拦截）、月预算与角色预算、审计 `agt_ai_call`、schema 判定、`AiBatchCompleted` | **shopping（agent）** | 绑定 shopping 的表、事务、事件和合规要求（个人信息不得出站） |
| L2 技能 | 提示词正文、输出校验、评测样例 | 一期留 shopping；二期可选托管到 Octopus（见 §6） | 校验要查 shopping 的数据（订单号必须在已查到的订单里等），评测已进门禁 |
| L3 动作 | `ActionGateway`：级别、限额、收件箱、回滚 | **shopping** | 写的是 shopping 自己的数据 |

**推荐**：把 Octopus 作为 shopping 的「AI 模型提供方」，替换的是 `shop-plugin-ai-claude` 这一层，`AiModelGateway` 及以上不动。

- 这样做的好处：
  - 5 个模块的业务代码一行不改。
  - 提示词、守卫、预算、审计、评测和 ArchUnit 规则保持现状。
  - 换模型、加兜底、升级 SDK、调上游配额都只需要发 Octopus。
- 代价：提示词与技能仍跟 shopping 发版。若要做到「改提示词不发 shopping」，走 §6 的二期。

> 备选：仿照 zc 的做法，把技能整体做成 Octopus 的领域端口，例如 `B2bChatPort.reply(...)`。不推荐作为一期方案，原因有三：
> 1. 个人信息守卫与审计须在出站前、在 shopping 侧完成。
> 2. 输出校验依赖 shopping 的数据。
> 3. 26 个提示词的哈希登记与评测门禁都得重建。
>
> Octopus 也会因此和电商领域耦合。

## 3. 目标架构

```text
业务模块 ─AiCompletionApi─▶ agent.AiModelGateway（治理不变）
                                 │ 连接的 provider = octopus ?
                                 ├─ 否 ─▶ SpiInvoker ─▶ shop-plugin-ai-claude（过渡期保留，作回退）
                                 └─ 是 ─▶ channel-ai.OctopusAiClient ──Pandora Light-RPC（Nacos）──▶ octopus
                                            @RpcReference CompletionPort:1.0              CompletionPortImpl
                                                                                          ├ 调用方白名单与按 app 配额
                                                                                          ├ 档位 → 模型（shopping 只允许 Claude 链）
                                                                                          ├ ClaudeApiAdapter（补齐能力）
                                                                                          └ Batch（Anthropic Batch API）
```

- **分支方式**：照搬 b2b-#40 的先例（`MessagingSpiAdapter` 按连接 provider 分流）。
  - application.yml 新增连接 `octopus-main`（provider `octopus`）。
  - 业务身份的 `capabilities.ai` 指向这个连接。
  - `AiModelGateway` 发现绑定的是 octopus 连接，就调 `AiChannelApi`，否则照旧走 `SpiInvoker`。
  - 接入包不能用 Pandora：包内禁线程，`@RpcReference` 只能注入 Spring Bean，所以 RPC 客户端必须放在平台内。
- **新模块 `channel/channel-ai`**（推荐。备选是放在 agent 的 `infrastructure/octopus`）：
  - 唯一依赖 `octopus-api` 和 `mw-pandora-springboot-starter` 的模块。
  - 对外 `AiChannelApi`，入参和出参复用 `shop-spi-ai` 的 `CompletionRequest` / `CompletionResult` / `BatchItem` 等，网关的计价和判定逻辑不用改。
  - 负责 DTO 映射、超时、错误码映射（映射成 `SpiException` 的同类 kind，网关统一记 FAILED 并抛 `AGT_AI_UNAVAILABLE`）。
  - Pandora 关闭或 SAR 不可用时直接返回不可用。
- **审计**：`providerCode` 记 `octopus`，`model` 记 Octopus 返回的实际模型（`AiPricing` 按它计价）。（原拟在 `agt_ai_call` 加一列存 Octopus 调用 id；AI 契约的结果类型不带调用 id，为此改契约不值得，对账改按调用方、时间与用量，见 ao-#5。）

## 4. Octopus 侧新增（用户已同意「按需新增」）

在 `octopus-api` 新增一个面向业务应用的通用补全端口（暂名 `CompletionPort`，RPC 版本 `1.0`）。按 Roo 规范，DTO 用 `Serializable` POJO 放在 API 包里，provider 和 consumer 共用同一个 JAR：

| 方法 | 用途 |
|---|---|
| `R<CompletionResponse> complete(CompletionCall)` | 同步补全；B2B 聊天、改写、审核等 ≤ 60–120 秒的调用 |
| `R<TaskTicket> start(CompletionCall)` / `R<TaskPoll> poll(taskId, afterSeq)` / `cancel` | 长任务；选品分析报告这类带 web_search、可能几分钟的调用，避免 RPC 同步超时 |
| `R<String> submitBatch(BatchCall)` / `R<BatchState> pollBatch(id)` / `R<List<BatchItemOut>> batchResults(id)` | 批量；`batchResults` 要能在结束后重复取（shopping 的 `batchResults(batchId)` 依赖这一点） |

**请求 `CompletionCall`**：

- 身份与追踪：`caller`（`appName` + 调用方凭证，见下）、`bizCode`、`role`、`skill`、`promptCode@version`，后几项只用于 Octopus 侧的统计与配额。
- 模型选择：`modelTier`（STANDARD / LIGHT）或显式 `model`。
- 提示与消息：`systemPrompt` 加 `cacheSystemPrompt`；`messages`，多轮，首条必须是 user。
- 输出控制：`outputJsonSchema`、`maxOutputTokens`、`effort`。
- 服务端工具：`serverTools`（类型、次数上限、域名白名单）。
- 调用约束：`timeoutSeconds`、`idempotencyKey`、`allowFallback`（shopping 传 false 或只允许 Claude 链）。

**响应 `CompletionResponse`**：

- 结果：`text`、`actualModel`、`stopReason`、`refused`。
- 用量：`usage`（in / out / cacheRead / cacheWrite）、`serverToolUsage`、`citations`。
- 其他：`octopusCallId`、`latencyMs`。
- 失败时返回 `R.errorCode`，取值如 `QUOTA_EXHAUSTED`、`RATE_LIMITED`、`UPSTREAM_FAILED`、`TIMEOUT`、`INVALID_REQUEST`、`CALLER_FORBIDDEN`。

**Octopus 需要补的能力与治理**：

1. `ClaudeApiAdapter` 补齐以下能力，并纳入 Octopus 的 Batch 路径：多轮消息、cache_control、结构化输出（output schema）、effort、web_search / web_fetch 与 citations、四类用量、stop_reason / 拒答。**这是 octopus 侧最大的一块工作。**
2. 调用方治理：
   - `appName` 白名单（`shopping`、`shopping-b2b`）。
   - 每个调用方一组允许的模型链。shopping 只允许 Anthropic 官方 Claude，不落浏览器通道和其他厂商，因为 B2B 对话内容不出到消费级网页账号。
   - 按调用方配额：日 / 月花费上限，超了返回 `QUOTA_EXHAUSTED`。
   - RPC 不鉴权，所以调用方凭证先用共享密钥做 HMAC，可复用 Roo 推荐的 `kit-api-security`；或在 Octopus 侧校验来源 IP。
3. 不落原文：Octopus 对 shopping 的调用只记长度、用量、模型、耗时，不把提示词和输出写进日志或 H2（与 shopping「日志不得出现明文个人信息」一致；B2B 的 CONVERSATION 模式会放行部分对话原文）。
4. 档位映射放在 Octopus：`STANDARD` → `claude-sonnet-5-5`，`LIGHT` → `claude-haiku-5-5`；复杂分析显式指定 Opus。之后 shopping 的 `agent.ai.model.*` 不再生效（审计记实际模型；计价单价仍在 shopping 的 sys_config，或改为 Octopus 返回花费，见 §7 的 Q4）。

## 5. 分步实施

| 步 | 仓库 | 内容 | 退出标准 |
|---|---|---|---|
| O1 | octopus | 新增 `CompletionPort` 及 DTO；补齐 Claude 适配器能力；调用方白名单、按调用方模型链与配额；不落原文 | Octopus 单测加真实 Anthropic 冒烟：schema、web_search、缓存、多轮、批量各至少一次 |
| S1 | shopping | `channel-ai` 模块、`OctopusAiClient`、`AiChannelApi`；vendor `octopus-api` 到 `third_party/maven-repo`；网关按连接 provider 分流；`agt_ai_call` 加 `upstream_call_id`；ArchUnit 与 CLAUDE.md 调整（§7 的 Q1） | 单测、Modulith、ArchUnit 通过；集成测试用 octopus 桩（相当于 `ClaudeApiStub`），覆盖同步、长任务、批量、各类错误码的映射 |
| S2 | shopping 加环境 | dev 上 2b（B2B 聊天、翻译）先切到 `octopus-main`，2c 仍走 claude 接入包 | `ChatLiveEvalTest`、B2B 演示与评测在 Octopus 上通过；审计里的模型与花费和 Octopus 对得上 |
| S3 | shopping | 2c 全量切换（selection、growth、agent 技能）；staging 跑全场景 | staging 全场景通过（见记忆「预发先跑通全部场景」） |
| S4 | shopping | 旧批次轮询完后下线 `shop-plugin-ai-claude`，Anthropic key 从 shopping 的 secrets 移除；claude-mock 改为 octopus-mock 或保留给单测 | `agt_ai_batch` 里 provider=claude 的 IN_PROGRESS 批次为 0 |

注意事项：

- **在途批次**：`agt_ai_batch` 记了 providerCode，轮询走 `byCode`。所以 S2、S3 期间 claude 接入包必须保留加载，直到旧批次结束（S4 才下线）。
- **回退**：把业务身份的连接改回 `anthropic-main` 即可，配置级别，不需要发版。
- **超时**：shopping 的 `AiTimeouts.COMPLETE_MS` 是 300 秒，Light-RPC 同步调用默认 3 秒，必须显式设置。聊天走 `complete`，超时取 120 秒；带 web_search 的长分析走 `start` / `poll`。`ChatAiCalls` 原有的外层限时与并发名额不变。
- **门禁**：门禁与 E2E 环境不连 Octopus（`PANDORA_ENABLED=false`），集成测试用桩，现有测试不受影响。

## 6. 二期（可选）：提示词托管到 Octopus

目标是改提示词不发 shopping。做法：

- Octopus 增加提示词库，按 `promptCode@version` 存正文与 SHA-256。
- shopping 只传 `promptCode`、`version`、变量；Octopus 渲染后返回 `promptSha256`，shopping 照旧核对登记的哈希并审计。
- 个人信息守卫仍在 shopping 对**变量**做，出站前拦截，不受影响。
- 输出校验与评测仍在 shopping。

这一步会改变「提示词正文随代码评审、改正文必须升版本」的现行约定，评测门禁也要能拉 Octopus 上的正文，所以单列，等一期稳定后再定。

## 7. 请用户确认

- **Q1 约束变更**：允许 Pandora / `com.yuanyuan.mw..` 出现在新模块 `channel-ai`。现在 CLAUDE.md 和 ArchUnit 只允许 channel-messaging，b2b-#40 时用户同意的范围是「只在 channel-messaging」。批准后要登记设计变更，并更新 CLAUDE.md 架构约束里 Nacos / Pandora 那一条。
- **Q2 切分层次**：一期只把模型通道（L0）搬到 Octopus，技能与治理留在 shopping（推荐）；还是直接做技能托管或领域端口。
- **Q3 网络与环境**：
  - shopping 的 dev / staging（vs）与 Octopus（pre）同在 Tailscale 内网，Nacos namespace 要对齐。
  - 生产 shopping 将来在 AWS，届时 Octopus 是否随之上云、用什么网络打通，需要决定。
  - B2B 聊天是实时链路，Octopus 现在是单实例加 H2，可用性要求要先明确；在那之前保留 claude 接入包作回退。
- **Q4 计价权威**：花费继续由 shopping 按单价表算（推荐，预算判定不依赖远端）；还是以 Octopus 返回的花费为准。
- **Q5 调用方鉴权**：先用共享密钥 HMAC（推荐），还是只靠内网和白名单。

## 8. 风险

- Octopus 能力补齐的工作量（schema、web_search、缓存、批量）是关键路径。补齐之前，不能切换用到这些能力的技能。selection 的 `trend-discover` / `analysis` 用 web_search，几乎所有技能都用 schema。
- 多了一跳 RPC，延迟和故障面都会增加：Nacos、Octopus、跨集群路由。网关已能把这类失败降级为 `AGT_AI_UNAVAILABLE`，调用方已有降级路径（聊天转人工、选品跳过）。
- JDK：Octopus 是 21，shopping 是 25。`octopus-api` 须保持 `--release 21`、纯 JDK 类型，避免 Pandora 的 `LinkageError`。

## 9. 实施进度

| 步 | 状态 |
|---|---|
| O1 | **已部署（2026-12-01，用户许可）**：Octopus master `ac263d8`（含两处部署中发现的修复：Spring 构造器、本机集群取 cluster-routing 的解析结果）。us 节点 = vs（`~/apps/octopus`，CLUSTER=us，读 `~/.env` 的 ANTHROPIC_API_KEY），cn 节点 = m2（即 pre，转发到 us）。两节点 `config/secrets.sh` 已加 `OCTOPUS_COMPLETION_SHOPPING_SECRET`（同一值，原文件备份 `secrets.sh.bak-ao1`）。真实冒烟 `octopus-test` 的 `CompletionPortIT`：直连 vs 与经 m2 转发都在 us 执行，haiku 结构化输出正确；签名错误被拒。部署注意：`init-layered` 会停掉应用且不自动启动，须接着 `start`（m2 上传慢，停机约 20 分钟）；quick 模式的模块白名单对 browser 插件模块报错，用 backend |
| S1 | 已实现：channel-ai 模块、网关分流、配置开关、ArchUnit 与夹具、集成测试 `AiOctopusRoutingIntegrationTest`；绑定缺省仍为 claude，合并后行为不变 |
| S2 | **完成（2026-12-01，ao-#8，PR #235）**：dev 与 staging 的 2b 经 `octopus-main`，Pandora 首次在部署环境打开，启动正常。dev 上 B2B 步 4 演示 20 通过、1 跳过、0 失败，审计 59 条全部 `provider=octopus`，与 Octopus 日志条数一致，花费 $0.139。staging 补译 8 次全部经 Octopus。真实模型评测经 Octopus 跑，第 2 次**达标**（漏判 0、误判 2.8%）；第 1 次有 3 条复核因 vs 到 Anthropic 的连接卡顿超时。记录在 `docs/demos/b2b-step4-octopus/`。回退：secrets 里写 `AI_PROVIDER_2B=claude` 再部署 |
| S2 观察 | staging 观察一周（到 2026-12-08）：看复核超时次数和 `AGT_AI_UNAVAILABLE`。正常就进 S3 |
| S3、S4 | S2 观察期过后再做（S3 是 2c 切换，要先确认 2c 的 dev 环境是否改用真实模型：dev 的 2c 现在是 claude-mock） |

