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
素材库另有 `agt_asset`、`agt_asset_usage`（V202612229344）、`agt_asset_rehost`（V202612229358，G1b）。`agt_prompt`、`agt_ai_call`（只存模型、提示词版本、输入 / 输出 SHA-256、用量、花费、结果；保留 13 个月，任务 `agent.ai-call-purge` 每月 1 日洛杉矶 04:53）、`agt_ai_budget_month`（`month` 洛杉矶业务月、`scope`）、`agt_ai_batch`。

## 配置
开关 `agent.ai`（默认 0，V202612229311）；sys_config `agent.ai.model.standard`（缺省 `claude-sonnet-5-5`，总控决定 X2-3，V202612229349；复杂分析可显式指定 Opus）/ `.light`（`claude-haiku-5-5`）、`agent.ai.monthly-budget-usd`（200）、`agent.ai.role-budget.<角色>`（不配不限）、`agent.ai.batch-discount`（0.5）、`agent.ai.price.<模型>.{input,output,cache_read,cache_write}`、`agent.ai.price.web-search` / `.web-fetch`（X1-1）；`agent.ai.role-budget.selector` 120（X1，用户决定）。selection 的提示词：`trend-discover`、`trend-verify`（X1）、`selection-cluster`、`selection-rerank`、`selection-brand-screen`、`selection-analysis`（X2，V202612229350）。growth 的提示词：`growth-creative`（G2，V202612229361，正文在 `modules/growth/src/main/resources/prompts/`）。AI 提供方绑定在 application.yml 根身份 `2c`（`capabilities.ai.providers: [claude]`，连接 `anthropic-main`）。

## 依赖
shop-common、shop-events、shop-spi-runtime、shop-spi-ai、product（G1）、spring-boot-starter-jackson、shedlock；Modulith `allowedDependencies = {"config :: api", "product :: api"}`（config 给 N2；product 给 G1 的内容红线检查，N2 的示例动作也用，写法与 N2 分支相同）。

## 测试
单测 `PiiGuardTest`、`PromptTemplateTest`、`JsonSubsetSchemaTest`、`AiPricingTest`；app `AiModelGatewayIntegrationTest`（开关、审计、四类个人信息、超预算、拒答与输出不合法、提供方故障、轻任务档、批量）、`AiPackageIntegrationTest`（包从 zip 加载）。测试提示词在 app `src/test/resources/prompts/n1-test/v1.md`，`agt_prompt` 行由测试插入。

## 规则
- 其他模块只经 `AiCompletionApi` 使用 AI（ArchUnit「AI 模型只经 agent 模块调用」）；变量只放内部 id、状态、金额、州、邮编前 3 位。
- 新提示词：文件放调用模块的 `src/main/resources/prompts/<code>/v<n>.md`（`PromptRegistry` 按 classpath 读，selection 的 `trend-discover`、`trend-verify` 在 selection 模块，X1），用 `__agent__` 迁移登记版本与 SHA-256；改正文必须升版本。
- 日志不打印提示词、变量值与输出。

## 素材库与内容红线（平台 SPI 计划 G1，变更 platform-spi #700–#709）
规格：引流页「AI 内容生成、人工编辑与审核」「模块与数据表」；评审页 A8；计划 `docs/plans/platform-spi-wave4.md` G1（总控决定：律师待办 G1-2，货源图片默认只许站内）。
- **素材库** `api.AssetApi`（实现 `application.AssetService`，表 `agt_asset`、`agt_asset_usage`，V202612229344）：`register`（按内容 sha256，否则外部地址 / 对象 key 的 SHA-256 幂等；重复登记返回原行、不改授权）、`get`、`list`、`usable(ids, LicenseScope)`、`bindUsage`（全部可用才登记引用）、`releaseUsage`、`usagesOf`、`setLicense`（条件更新 version；返回不再被授权覆盖的引用）。授权范围 / 用途 `api.LicenseScope`：SITE、SOCIAL_ORGANIC、SOCIAL_PAID、FEED。判定 `domain.AssetLicense`（撤销 → 过期 → 范围），原因 key `AGT_ASSET_UNUSABLE.<原因>`。
- **货源图片**：`application.SupplierAssetListener` 订阅 `events.supply.SourceProductImported`，来源 `SUPPLIER:<id>`，授权取 sys_config `agent.asset.supplier-license.<供应商 id>`，没有则 `agent.asset.supplier-default-license`（缺省 `["SITE"]`）。
- **内容红线检查器** `api.ContentGuardApi`（实现 `application.ContentGuardService`）：原文经 `domain.ContentRedLines.normalize`（逐字符、长度不变）后交 product `ContentRuleScanApi`：PROHIBITED、HEALTH_PHRASE、HEALTH_VERB（同句 + 疾病词），开关打开时加 CONTENT_REDLINE（规则库没有这一类时用 `ContentRedLines.builtin()` 兜底）；不用 PRICE 与全大写规则；同一位置只报一条，红线类优先。违规码与 key 见 `ContentRedLines`（`AGT_CONTENT.<码>`）。
- **开关**（V202612229345，默认 0）：`agent.assets`（关：登记照收、usable 一律 LIBRARY_DISABLED）、`agent.content-guard`（关：只查违禁词与功效宣称）。
- **提示词**：沿用 N1；`PromptRegistry` 读整个 classpath 的 `prompts/<code>/v<n>.md`，选品、引流的提示词放各自模块；系统提示写入红线清单，输出后再过 `ContentGuardApi`。
- **外部图片转存**（G1b，platform-spi #730–#736，迁移 V202612229358）：`register` 以外部地址登记、没有对象 key 的图片时同一事务入队 `agt_asset_rehost`；worker 任务 `application.AssetRehostJob`（`agent.asset-rehost`，每分钟、每轮 ≤ 20 张，ShedLock，可手动执行）调 `AssetRehostService`：认领（条件更新 version、推后 5 分钟作租约）→ 事务外 product `ImageIngestApi.ingest(url, "assets/")` → 成功回填 `agt_asset` 的 s3_key（`assets/<sha256>.<ext>`）、sha256、宽高（**不动 agt_asset.version**，不与运营改授权冲突），同内容已有更早素材则记 `duplicate_of`（两行各自保留来源与授权、共用同一对象）；REJECTED（内网地址、不是图片、超限、4xx）直接 FAILED，FAILED（网络、5xx、存储）退避 1m / 5m / 30m / 2h / 6h，第 6 次仍失败记 FAILED。开关 `agent.assets` 关闭时不处理（登记照样入队）。`AssetView` 加 `rehostStatus`（PENDING / DONE / FAILED / 空）与 `duplicateOf`；带 sha256 登记时也与已转存素材的内容哈希比对。日志只记素材 id 与原因码。
- **未做**：授权变更不发事件（G2 选择由后台改授权后调 growth 的 `PostAdminApi.revertForUnlicensedAssets`，platform-spi #717）；后台素材列表不显示转存状态（接口已有 s3Key）。
- **G2 的用法**：帖子变体引用素材 `bindUsage(POST_VARIANT, 变体 id, SOCIAL_ORGANIC)`；模板出图存公开前缀 `assets/<sha256>.png` 并登记为 OWN 素材。
- 后台：web-admin `agent/AssetAdminController`（`/api/admin/v1/agent/assets`、`/content-check`，权限 `agent:asset`）；admin-web `pages/agent/AssetsPage.tsx`。
- 测试：单测 `domain/ContentRedLinesTest`；app `AssetLibraryIntegrationTest`（种子与内置一致、禁用词拦截与原因、入库登记与幂等、社媒不可用与授权后可用、撤销与收窄的受影响引用、规则库无红线时兜底）、`AssetRehostIntegrationTest`（转存成功与宽高 sha256 落库、公开地址可读、重复图片共用对象、临时故障重试成功、开关关闭不处理）、`AssetRehostPrivateAddressIntegrationTest`（内网地址直接 FAILED、不发请求）；测试入口 `AgentTestAccess.rehostDueAssets`。
