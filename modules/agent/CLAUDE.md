# agent — AI 智能体底座

> 规格：AI 自动化页（`docs/design/01-总纲/21-AI 驱动的全链路自动化.md`）「智能体架构 → 组成」「护栏」「成本」；评审页 A9 与模块命名表（预算、审计留平台侧）；计划 `docs/plans/platform-spi-wave3.md` N1（N2、N3 在本模块继续）；设计变更 `docs/design-changes/platform-spi.md` #504–#512（N1）、#520–#534（N2）、#550–#559（N3）、#560 起（AI1）。

## 职责
N1：平台唯一的 AI 调用入口 `AiModelGateway`（开关、提示词版本、个人信息守卫、月预算与角色子预算、审计、结构化输出校验、批量）。N2：AI 写操作的唯一入口动作网关 `ActionGateway`（动作 × 业务身份的级别与限额、幂等、试运行、回滚句柄、影子模式、总开关）与收件箱 `AgentInboxService`；N3：只读工具目录 `ReadToolRegistry` 与每日经营摘要邮件。AI 模型经 SPI（契约 `shop-spi-ai`）调用，接入包 `plugins/shop-plugin-ai-claude` 不在平台 classpath。

## 对外（`com.yuanyuan.agent.api`）
- `AiCompletionApi`：`complete(AiCallCommand) → AiCallResult`；`submitBatch(AiBatchCommand) → 平台批次 id`；`batchResults(批次 id) → List<AiBatchItemResult>`（按 customId 对应）。不要在事务里调用。
- `AiCallCommand(biz, role, skill, promptCode, promptVersion, variables, schema, modelTier[, maxOutputTokens, effort])`；`AiBatchCommand(…, purpose, …, items)`；`AiOutcome { OK, REFUSED, INVALID_OUTPUT, BUDGET_EXHAUSTED, PII_BLOCKED, FAILED, PENDING }`：只有 OK 的正文可用。
- `AiAvailabilityApi.available(role)`（b2b-#34）：开关开着且总预算、角色预算没用完，只读不调模型，给路由与展示用；真正调用仍以 `complete` 为准。
- `AiUsageApi.month(role)`（b2b-#36）：角色本业务月花费、子预算、是否用完（同预检判定），只读，给报表与看护。
- 服务端工具（X1-1，platform-spi #603）：`AiCallCommand.serverTools`（`AiServerTool(WEB_SEARCH / WEB_FETCH, maxUses, allowedDomains)`），`AiCallResult.citations`（`AiCitation`）与 `webSearchRequests`；N1 的构造器保留。提供方没声明 SERVER_TOOLS 时 `AGT_AI_UNAVAILABLE`。预检加「次数上限 × 单价」，花费加「搜索次数 × `agent.ai.price.web-search`（美元 / 千次，缺省 10）」，并入 `cost_usd`。
- 错误 `AgentError`（前缀 AGT_，资源 key 中英文）：`AGT_AI_DISABLED`、`AGT_AI_BUDGET_EXHAUSTED`（「AI 本月额度已用完」）、`AGT_PII_IN_PROMPT`（details：variable、kind）、`AGT_PROMPT_NOT_FOUND`、`AGT_PROMPT_VARIABLE_MISSING`、`AGT_AI_UNAVAILABLE`、`AGT_AI_BATCH_NOT_FOUND`、`AGT_AI_BATCH_NOT_ENDED`。调用方据此降级。
- 事件 `events.agent.AiBatchCompleted`（bizNo = 批次 id，带 purpose、skill、成功 / 失败条数、bizCode；不带提示词与输出）。
- N2 `ActionGatewayApi.submit(ActionRequest)`（actionCode、BizContext、inputJson、source `ROLE:<角色>` / `USER:<员工 id>`、evidence、aiCallId、idempotencyKey、taintedInput）→ `ActionSubmitResult`（runId、status、inboxItemId、level、policyLevel、levelSource、flags、errors、duplicate）。
- N2 `InboxApi`：list / get / approve / approveWithEdit / reject（`RejectReason`）/ batchApprove / rollback(runId)；审计由调用方（web-admin）同事务记。
- N2 `ActionPolicyAdminApi`：tree(actionCode)（身份树上本身配置与生效策略、来源）/ set / remove；`ActionRegistry`：get / list。
- N2 动作契约 `AgentAction<I, O>`（validate、dryRun、execute(幂等键, operatorId)、rollbackHandle、rollback）与 `LimitSpec` / `LimitKind` / `RiskProfile` / `DryRunResult` / `RollbackHandle` / `ValidationResult` / `ActionLevel`。
- N2 错误：`AGT_GATEWAY_DISABLED`、`AGT_ACTION_NOT_FOUND`、`AGT_ACTION_INVALID_INPUT`、`AGT_ACTION_RUN_NOT_FOUND`、`AGT_INBOX_ITEM_NOT_FOUND`、`AGT_INBOX_NOT_EXECUTABLE`、`AGT_INBOX_ALREADY_DECIDED`、`AGT_ROLLBACK_NOT_AVAILABLE`、`AGT_ROLLBACK_CONFLICT`、`AGT_POLICY_INVALID`、`AGT_POLICY_VERSION_CONFLICT`。
- N2 事件 `events.agent.ActionExecuted`、`ActionRolledBack`、`InboxItemCreated`（不带输入与依据原文）；AI1 加 `InboxItemDecided`（条目被人批准 / 驳回，带 target、decision、rejectReason，与处理同一事务；业务模块据此收尾中间状态，growth 驳回 post.publish 退回草稿，platform-spi #565）。
- AI1 `InboxApi.InboxFilter.source`（`ROLE:<角色>`，只给角色名自动补前缀）、`BatchItemResult.errors`（再校验不通过的原因码），旧构造保留。

## 动作网关（N2，`application.ActionGateway` / `AgentInboxService` / `ActionPolicyService` / `ShadowRecorder`）
开关 `agent.gateway`（关即 AGT_GATEWAY_DISABLED）→ 幂等（`agt_action_run.idempotency_key` 唯一，重复返回首次结果）→ 解析输入、`validate`（不过记 REJECTED，不进收件箱）→ `dryRun` → 策略（`domain.ActionPolicyResolver`：沿身份链取第一条，级别、限额、影子整条继承，不按键合并；都没有为 L0）→ 总开关 `agent.suggest-only`（一律 L0，标 KILL_SWITCH）→ `taintedInput` 不高于 L1（TAINTED）→ L0 收件箱 SUGGESTION；L1 收件箱 PREPARED；L2 / L3 限额（`domain.LimitCheck` + `agt_action_counter` 条件累加；业务日、业务周按洛杉矶，周从周一起）超了降 L1（OVER_LIMIT），影子模式记 SHADOWED 并按 L1 进收件箱（SHADOW），否则同一事务执行、记回滚句柄、收件箱写 EXECUTED 通知、发 ActionExecuted；执行抛错整体回滚后另起事务按 L1 进收件箱（EXECUTION_FAILED）。
收件箱：批准以条件更新（PENDING + version）占住条目，再校验、执行（幂等键 `agent:<runId>:exec`）、记 EXECUTED 同一事务；撤销对任何有句柄的 EXECUTED 记录（自动的与人批准的）条件更新 ROLLED_BACK 后调 `rollback`（键 `agent:<runId>:rollback`）。影子记录被人处理时 `ShadowRecorder` 记 AGREE / DISAGREE。
示例动作 `application.actions.ProductTitleAction`（`product.title.update`）：经 `CatalogAdminApi.getProduct` → `saveProduct`（只换标题、带版本、媒体与详情不传），等同运营在编辑页改标题；限额键 perDay、perProductPerWeek；撤销时当前标题已不是本动作写入的即 AGT_ROLLBACK_CONFLICT。

## 接入动作网关（给 G2 #714、X3 #644、X4 #668、G3 post.publish、AI1 等后续任务）
**动作放在哪（W4-2，计划 `docs/plans/platform-spi-wave4.md` 总结论 4）**：已依赖 `agent :: api` 的业务模块（selection、growth 及以后同类）在**本模块**的 `application/actions/` 实现 `com.yuanyuan.agent.api.AgentAction`（Spring bean，包内可见即可），agent 的 `ActionCatalog` 按接口收集全部 bean，agent 不依赖这些模块（否则 agent → selection → agent 成环）；其余动作（改价、客服、售后、评价、供应链工单）放 agent 的 `application/actions/`，agent 单向依赖对方 api（新依赖要加进 `package-info` 的 `allowedDependencies` 与 pom）。动作编码全局唯一（重复启动失败）。
**写一个动作**：
- `code()` 用 `<领域>.<对象>.<动作>`（如 `listing.publish`、`listing.delist`、`listing.retitle`、`post.publish`）；`inputType()` 是可 JSON 往返的 record，只放内部 id 与业务字段（不放个人信息、不放大段外部原文）。
- `limits()`：`new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY, "perProductPerWeek", LimitKind.COUNT_PER_TARGET_PER_WEEK, …))`；只有这里列出的键能写进策略。按对象计数的键以 `dryRun().target()`（如 `product:123`、`account:7`）为对象；金额 / 幅度键取 `dryRun().amount()` / `magnitude()`。「每账号每天 N 次」这类按对象按天的限额目前没有对应 `LimitKind`，先用 `COUNT_PER_DAY` + 在 `validate` 里自查，或在本模块加 `LimitKind` 时同步改 `domain.LimitCheck` 与 `LimitCheckTest`。
- `risk()`：风险四问 `new RiskProfile(irreversible, money, buyerVisible, legal)`；有一项为高起始级别不超过 L1。`irreversible = false` 才算可回滚，须让 `rollbackHandle(output)` 返回句柄。
- `validate(input, biz)`：业务护栏（代码重算数字、对象存在、状态允许），返回原因码；提交时与人批准时各跑一次（批准时不过 → 条目不执行，返回 `AGT_ACTION_INVALID_INPUT`）。X3 的 `ListingGuards`、X4 的 `ReviewActionExecutor` 护栏、G2 的 `PostChecks` 就放这里复用。
- `dryRun(input)`：不改数据，给出 target、一句话 summary（收件箱「预期影响」，不含个人信息）与 details。
- `execute(input, idempotencyKey, operatorId)`：在网关 / 收件箱的事务里调用（与 `agt_action_run` 状态同一事务），须按 `idempotencyKey` 幂等（批准用 `agent:<runId>:exec`）；`operatorId` 为批准人员工 id，自动执行为 0。委托本模块现有的应用服务（如 `PostReviewService.approve`、`OfferSellerApi.offShelf`），不要另写一套写逻辑。抛异常：L2 / L3 自动执行时整体回滚并转 L1 进收件箱（EXECUTION_FAILED）；人批准时异常原样抛给后台。
- `rollback(handle, idempotencyKey, operatorId)`：对象在执行后又被改过时抛 `AGT_ROLLBACK_CONFLICT`（`AgentError`），不覆盖别人的修改。
**起始级别迁移**：表 `agt_action_policy` 归 agent，所以由接入任务在自己的 PR 里加 `db/migration/V{领号}__agent__<动作>_policy.sql`（模块段写 `agent`，table-owners 才通过），写法：
```sql
INSERT IGNORE INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(<id>, 'listing.publish', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 3, 'maxStockCap', 50), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));
```
`id` 用小整数（雪花 id 远大于它，不会撞），已用 / 预留：1 `product.title.update`、2 `listing.publish`、3 `listing.delist`、4 `listing.retitle`、5 `post.publish`（以上 AGW 已登记，V202612229396）、6 `post.resume`、7 `post.variant.retry`（L0），新动作从 8 往后取并在此登记：8 `cs.classify`、9 `cs.reply.order-status`、10 `cs.reply.general`、11 `review.moderate`、12 `review.reply`（AI1 第一批，V202612229398）；13 `pricing.follow-cost`、14 `supply.exception.retry`、15 `supply.exception.switch-source`、16 `recon.explain`、17 `patrol.finding`（AI1 第二批，V202612229410）、18 `aftersale.logistics-remedy`、19 `dispute.evidence.prepare`、20 `promotion.plan`（AI1 第三批，V202612229412）、21 `supply.claim.submit`（AI1 动作 21，V202612229419）。`INSERT IGNORE` 让管理员在后台先配过的策略不被覆盖（AGW 改：`ON DUPLICATE KEY UPDATE id = id` 会被表归属检查当成写表 `id` 而失败）。limits 的键必须在该动作 `limits()` 里；原来放 sys_config 的上限（如 `selection.listing.per-day`）迁到 limits 后删掉 sys_config 读法。`agt_action_def` 不用迁移，启动时自动登记。
**提交**：`actionGatewayApi.submit(new ActionRequest(code, biz, inputJson, "ROLE:<角色>" 或 "USER:<员工 id>", evidence, aiCallId, idempotencyKey, taintedInput))`；`idempotencyKey` 用业务键（如 `listing.publish:<candidateId>`），重复提交返回首次结果（`duplicate = true`）；读过外部文本（网页、买家留言、供应商返回）的任务 `taintedInput = true`（最高 L1；风险四问全低的内部动作例外，只标 TAINTED，#564）：AI 触发器取本次读到的任一读工具输出 `tainted` 或直接读了外部文本（评价正文）；人点按钮（`USER:`）与只带内部 id 的规则触发（`ROLE:system`）为 false（AI1 核对过 selection、growth 的现有提交，platform-spi #566）。看 `status`：REJECTED（`errors` 为原因码，提示给人）/ SUGGESTED / PENDING（进了收件箱，`inboxItemId`）/ SHADOWED / EXECUTED。开关 `agent.gateway` 关闭时抛 `AGT_GATEWAY_DISABLED`：调用方按钮置灰或提示，**不得绕过网关直接执行**。人在后台点按钮也走网关（来源 `USER:<id>`），按策略级别处理（L1 即进「待我处理」，由有 agent:inbox 的人批准后生效）。业务页面的辅助接口（AGW，platform-spi #536）：`ActionGatewayApi.enabled()`（按钮置灰）、`InboxApi.pending(动作, 对象)`（显示「已提交、待批准」，或业务页面按钮直接批准该条目，如帖子页「审核通过」）、`ActionPolicyAdminApi.effectiveLimits(动作, 身份)`（L1 时网关不计数，护栏在 `validate` 里按它自查）。已接入的业务动作见 selection、growth 的 CLAUDE.md。
**测试**：app 集成测试里打开开关 `agent.gateway`，提交后断言 `status` 与收件箱条目，再经 `InboxApi.approve(itemId, operatorId)` 断言生效（参照 `ActionGatewayIntegrationTest#l1GoesToInboxThenApplies`）；Redis 用 `SharedContainers.redis()`。

## 第一批 AI 动作（平台 SPI 计划 AI1，变更 platform-spi #560–#573）
规格：AI 自动化页「全链路自动化地图 → 售后与客服」「护栏」「AI1 实现细化」；计划 `docs/plans/platform-spi-wave4.md` AI1（分三批，第一批 = 本节；巡检在第二批）。
- **技能**（`domain.AgentSkill`）：cs-classify（LIGHT）、cs-reply-order-status、cs-reply-general、review-moderate（LIGHT）、review-reply，角色均 cs；提示词在 `src/main/resources/prompts/<技能>/v1.md`（V202612229398 登记哈希）。每个技能产出一个动作（`actionCode()`）。**新技能**：在枚举登记 → 写提示词并用迁移登记 → `SkillOutputCheck` 加校验分支 → `src/test/resources/evals/<技能>/` 至少 8 条正反例（`EvalSuiteTest` 缺样例即失败）。
- **校验**（`domain.SkillOutputCheck`、`ReplyRules`）：输出契约 → 代码核对（提到的订单号 / 包裹号必须在已查到的订单里、无个人信息与链接、无承诺性措辞、评价回复不诱导改评与奖励、评价审核只能建议通过且系统规则命中即转人）。动作的 `validate` 用同一套 `ReplyRules`，人「修改后批准」也过一遍。给模型的事实经 `domain.PromptFacts.compact`（去内部数字 id、空值，6000 字截断）。
- **触发**（`application.triggers`，开关 `agent.triggers` + `agent.trigger.<技能>`，另需 `agent.ai`、`agent.gateway`，均默认 0）：`CaseTrigger`（订阅 `CaseCreated`，INQUIRY / COMPLAINT 且请求方 BUYER / GUEST：`cases.get` + `orders.get` → 分类 → INQUIRY 且没要求人工时按意图起草回复）、`ReviewTriggers`（`scanModeration` 由 worker 任务 `agent.review-moderate-scan` 每 15 分钟扫待审队列；订阅 `ReviewPublished` 起草星级 ≤ `agent.review-reply.max-rating`（3）的回复）。监听器 `NOT_SUPPORTED`（AI 在事务外）、异常只记日志与指标 `shop.agent.trigger{skill, outcome}`；幂等键 `cs.classify:<工单号>`、`cs.reply:<工单号>:first`、`review.moderate:<评价 id>`、`review.reply:<评价 id>`，提交过的不再调 AI（`skills.TriggerSubmitter`）。扫描型触发器（评价审核、工单分诊、对账解释、索赔起草）另经 `triggers.ScanMemo`（表 `agt_scan_memo`）：模型判定不提交的记 NO_ACTION 不再调，失败 3 次后冷却 24 小时；一轮最多调 50 次模型，评价队列最多翻 10 页（变更 iteration-5 #819）。
- **动作**（`application.actions`）：`CsClassifyAction`（内部备注 `[AI] category=…`，L2；回滚 = 更正备注；不调 linkOrder）、`CsReplyActions.OrderStatus` / `.General`（`addNote(REQUESTER)`，不可回滚，L1）、`ReviewActions.Moderate`（`decide(pass)`，只通过，不可回滚，L1）/ `.Reply`（`reply(1, …)`，不可回滚，L1）。读过买家留言的提交原则上被网关压到 L1，但风险四问全低的内部动作例外（`ActionLevels.apply(…, internalLowRisk)`，只标 TAINTED；platform-spi #564，用户 2026-11-22 批准），所以分类仍在 L2 限额内自动生效。
- 评价上下文不是读工具（N3 断言工具目录 containsExactly），触发器直接读 product api 并同样掩码（#571）。
- 测试：单测 `eval.EvalSuiteTest`；app `AgentActionsIntegrationTest`（见 #573）、`GrowthPostIntegrationTest#inboxRejectReturnsPostToDraft`。

### 第二批（变更 platform-spi #580–#589）
- **跟价** `actions.PricingFollowCostAction`（`pricing.follow-cost`，L1）：触发器 `triggers.CostChangeTrigger` 订阅 `SupplierCostChanged`，新价由代码按加价倍数算、截到 `maxPctPerChange`，**不调 AI**（开关 `agent.trigger.pricing-follow`）；`validate` 自查现价未变、幅度、降价不破 `selection.margin.floor`、每 offer 每天次数（`ActionRepository.countExecutedSince`）；执行经 `PriceSellerApi.changePrices(AGENT)`（NEED_CONFIRM 即确认、PENDING_APPROVAL 照常审批、REJECTED 抛错）；回滚改回原价。
- **供应链分诊** `actions.SupplyExceptionActions.Retry / SwitchSource`（L1，不可回滚）：`triggers.OpsScanTriggers.triageSupplyExceptions`（worker `agent.supply-triage-scan` 每 30 分钟），只分诊 `domain.SupplyTriageRules` 的类型，技能 `supply-triage`。
- **对账差异说明** `actions.ReconExplainAction`（`recon.explain`，L2，只出说明、存在动作记录里，不写支付模块）：`OpsScanTriggers.explainReconDiffs`（worker `agent.recon-explain-scan` 洛杉矶 05:30），技能 `recon-explain`，说明只能用给定数字。
- **主动巡检** `application.patrol`：`PatrolService`（`api.PatrolApi`）、`PatrolJob`（`agent.patrol` 洛杉矶 06:40，开关 `agent.patrol`）、`PatrolRules` 八条规则（阈值 sys_config `agent.patrol.*`）；发现 = L0 动作 `actions.PatrolFindingAction`（`patrol.finding`），去重表 `agt_patrol_finding`（7 天），规则开关 `agt_patrol_rule`；AI 摘要技能 `patrol-summarize`（可选）；`PatrolApi.convert` 把带建议动作的发现转为对应动作。新规则：实现 `PatrolRule` bean、写清数据来源与阈值。
- 新 LimitKind：`COUNT_PER_TARGET_PER_DAY`、`COUNT_PER_TARGET_PER_MONTH`。新依赖 `payment :: api`、`aftersale :: api`、`analytics :: api`。迁移 V202612229410、V202612229411。后台 web-admin `agent/PatrolAdminController`；admin-web「待我处理 → 巡检发现」页签。
- 测试：app `AgentPatrolIntegrationTest`，`AgentActionsIntegrationTest` 第二批四例。

### 第三批（变更 platform-spi #590–#594）
- `actions.LogisticsRemedyAction`（`aftersale.logistics-remedy`，L1，不可回滚）：`triggers.MoneyTriggers` 订阅 `PackageLost` 规则提交（不调 AI，开关 `agent.trigger.logistics-remedy`），执行 `AftersaleAdminApi.createOnBehalf(NOT_RECEIVED, force = false)`；对象 `buyer:<id>`；单笔 / 每买家每月 / 每日金额在 `validate` 按生效限额自查（`ActionRepository.sumExecutedAmountSince`）。
- `actions.DisputeEvidenceAction`（`dispute.evidence.prepare`，L1）：`MoneyTriggers` 订阅 `DisputeOpened`，技能 `dispute-evidence`；只存草稿（`saveDisputeEvidence`），只填空字段，回滚恢复原草稿；提交永远人工。
- `actions.PromotionPlanAction`（`promotion.plan`，L0）：worker `agent.promotion-plan`（每周一 07:30），技能 `promotion-plan`。
- 迁移 V202612229412、V202612229413；策略 id 18–20。

### 动作 21 `supply.claim.submit`（S9 之后，变更 platform-spi #915–#917）
- `actions.SupplyClaimSubmitAction`（L1，动钱；受理前可撤回）：执行 `SupplyClaimApi.submit`（在网关事务之外，`PROPAGATION_NOT_SUPPORTED`）；校验草稿、有索赔端口、金额 ≤ 草稿 maxAmount、说明无个人信息与链接、证据 https（可空，批准人补）；回滚只在本地仍为 SUBMITTED 时 `cancel`，PROCESSING 及之后 `AGT_ROLLBACK_CONFLICT`。
- 触发 `triggers.SupplyClaimTriggers.draftClaimSubmissions`（worker `agent.supply-claim-scan` 每小时）：DRAFT 草稿 → 技能 `supply-claim`（order-steward）→ 提交，金额取 maxAmount（补发为空），幂等键 `supply.claim:<索赔号>`，`taintedInput = false`；开关 `agent.trigger.supply-claim`。
- `domain.AgentSkill.actionCodes()`：技能产出的全部动作（`SUPPLY_TRIAGE` = 重试 + 换源，#918），`forAction` 按它查；守护 `AgentActionsIntegrationTest#everyActionHasCodeLimitsRollbackAndSkill` 覆盖三批与动作 21（豁免见 #918）。
- 迁移 V202612229419（提示词 5600011、策略 21 perDay 50）、V202612229420（开关）；评测 `evals/supply-claim` 10 条；测试 app `CjSupplierFlowIntegrationTest#claimSubmitActionDraftedApprovedAndUndoneOnlyBeforeAcceptance`。

## 流程（`application.AiModelGateway`）
代码结构（iteration-5 #887）：`AiModelGateway` 是 `AiCompletionApi` 实现与同步调用；批量（提交、轮询、取结果、`FIRST_POLL` / `POLL_INTERVAL`）在 `AiBatches`，审计行与指标在 `AiCallAudit`（原内部类 Audit），请求组装与个人信息守卫在静态工具 `AiRequests`，拒答 / 截断 / schema 判定在 `AiOutputJudge`。

开关 `agent.ai`（关即 AGT_AI_DISABLED，不记审计）→ 提示词（`PromptRegistry`：classpath `prompts/<code>/v<n>.md` + `agt_prompt` 登记的 SHA-256，不一致拒绝）→ 个人信息守卫（`domain.PiiGuard`：变量名为姓名 / 邮箱 / 电话 / 地址 / 完整邮编，或值里有邮箱、美国电话、卡号、街道地址；键名以 id / no / number 结尾的纯数字不查电话与卡号；**姓名只能按变量名拦**）→ 渲染（`{{变量}}`，`=== user ===` 分隔系统提示与用户消息）→ 预算预检（`AiBudget`：本月累计 + 输入预估 > 上限即拒绝，TOTAL 与 `ROLE:<角色>`）→ 事务外调模型：身份的 AI 绑定为 `octopus` 时经 `channel-ai :: api` 的 `AiChannelApi`（Pandora RPC 调 Octopus，provider_code 记 `octopus`，变更 ao-#1），否则 `SpiInvoker.provider(AiModelProvider.class, biz).execute(...)`（模型名取 sys_config 档位，系统提示要缓存）→ 按实际作答模型计价（`AiPricing`，单价缺失按已知最高价 + WARN）→ 累加预算（条件更新 + 重试）→ 判定（拒答 REFUSED；max_tokens 或 schema 不符 INVALID_OUTPUT；`domain.JsonSubsetSchema` 是结构化输出常用子集的校验器，平台不加第三方 JSON Schema 库）→ 审计。被拦、超预算、提供方失败也各记一行审计。
批量：提交时同样守卫与预检（预估 × `agent.ai.batch-discount`），调提供方前先落 `agt_ai_batch`（SUBMITTING，不轮询；提交失败置 FAILED），成功后同一事务转 IN_PROGRESS 并写每条一行 PENDING 审计（iteration-5 #1005）；任务 `agent.ai-batch-poll`（worker，每 5 分钟，ShedLock，每轮 ≤ 20 个）查状态，结束后取结果、逐条写审计与花费、与批次状态同一事务发 `AiBatchCompleted`（条件更新防重复）；不看开关（已提交的批次已计费）。

## 数据（V202612229310，table-owners `agent:`）
N2（V202612229387）：`agt_action_def`（启动时登记）、`agt_action_policy`（预置 product.title.update 在 self.vsmall.2c 上 L1、perDay 20、perProductPerWeek 1）、`agt_action_run`、`agt_inbox_item`、`agt_action_counter`。素材库另有 `agt_asset`、`agt_asset_usage`（V202612229344）、`agt_asset_rehost`（V202612229358，G1b）。`agt_prompt`、`agt_ai_call`（只存模型、提示词版本、输入 / 输出 SHA-256、用量、花费、结果；保留 13 个月，任务 `agent.ai-call-purge` 每月 1 日洛杉矶 04:53）、`agt_ai_budget_month`（`month` 洛杉矶业务月、`scope`）、`agt_ai_batch`。

## 配置
开关 `agent.gateway`、`agent.suggest-only`（N2，均默认 0，V202612229388）；开关 `agent.ai`（默认 0，V202612229311）；sys_config `agent.ai.model.standard`（缺省 `claude-sonnet-5-5`，总控决定 X2-3，V202612229349；复杂分析可显式指定 Opus）/ `.light`（`claude-haiku-5-5`）、`agent.ai.monthly-budget-usd`（200）、`agent.ai.role-budget.<角色>`（不配不限）、`agent.ai.batch-discount`（0.5）、`agent.ai.price.<模型>.{input,output,cache_read,cache_write}`、`agent.ai.price.web-search` / `.web-fetch`（X1-1）；`agent.ai.role-budget.selector` 120（X1，用户决定）。selection 的提示词：`trend-discover`、`trend-verify`（X1）、`selection-cluster`、`selection-rerank`、`selection-brand-screen`、`selection-analysis`（X2，V202612229350）。growth 的提示词：`growth-creative`（G2，V202612229361，正文在 `modules/growth/src/main/resources/prompts/`）。AI 提供方绑定在 application.yml 根身份 `2c` 与 `2b`（`capabilities.ai.providers: ["${AI_PROVIDER_2C|2B:claude}"]`，连接 `anthropic-main`；设为 `octopus` 时经 channel-ai 调 Octopus，连接 `octopus-main`，ao-#1）。

## 依赖
shop-common、shop-events、shop-spi-runtime、shop-spi-ai、platform-config（N2：BizIdentityApi）、product（G1 内容红线、N2 示例动作）、spring-boot-starter-jackson、shedlock；Modulith `allowedDependencies = {"config :: api", "product :: api", "trade :: api", "inventory :: api", "cs :: api", "report :: api", "supply :: api", "notification :: api", "user :: api", "payment :: api", "aftersale :: api", "analytics :: api", "channel-ai :: api"}`（N3 加中间七个，AI1 加后三个，ao-#1 加 channel-ai，pom 同步）。web-admin 经 `agent :: api` 提供「待我处理」与「自动化级别」（权限 agent:inbox、agent:policy）以及素材库（agent:asset）。收件箱范围（变更 5-#795）：只有 agent:inbox、没有 agent:inbox-all 的员工（客服、客服主管）只看到并只能处理客服类条目（`InboxScope`：`cs.*` 与 `review.reply`），列表、计数、动作下拉、详情、批准、驳回、撤销同一判定；巡检规则与转为动作要 agent:inbox-all。新增客服类动作在 `InboxScope` 登记。业务模块自己实现的动作（W4-2）不让 agent 依赖它们：`ActionCatalog` 只按 `AgentAction` 接口收集 bean。

## 测试
N2：单测 `ActionPolicyResolverTest`、`LimitCheckTest`；app `ActionGatewayIntegrationTest`（L1 批准生效、L2 限额内生效与撤销、超限额、总开关、子身份继承、幂等、影子模式、校验与外部文本、修改后批准 / 驳回 / 撤销冲突 / 批量、自动执行失败、HTTP 权限与审计）。
N1：单测 `PiiGuardTest`、`PromptTemplateTest`、`JsonSubsetSchemaTest`、`AiPricingTest`；app `AiModelGatewayIntegrationTest`（开关、审计、四类个人信息、超预算、拒答与输出不合法、提供方故障、轻任务档、批量）、`AiPackageIntegrationTest`（包从 zip 加载）、`AiOctopusRoutingIntegrationTest`（ao-#1：2b 经 Octopus 的审计与计价、错误码、2c 仍走接入包、批量）。测试提示词在 app `src/test/resources/prompts/n1-test/v1.md`，`agt_prompt` 行由测试插入。

## 规则
- 其他模块只经 `AiCompletionApi` 使用 AI（ArchUnit「AI 模型只经 agent 模块调用」）；变量只放内部 id、状态、金额、州、邮编前 3 位。
- 新提示词：文件放调用模块的 `src/main/resources/prompts/<code>/v<n>.md`（`PromptRegistry` 按 classpath 读，selection 的 `trend-discover`、`trend-verify` 在 selection 模块，X1），用 `__agent__` 迁移登记版本与 SHA-256；改正文必须升版本。
- 日志不打印提示词、变量值与输出。
- AI 写操作一律做成 `AgentAction` 经 `ActionGatewayApi` 提交，不直接调其他模块的写接口；动作输入只放内部 id 与业务字段；新动作须定风险四问与限额键，起始级别用 `__agent__` 迁移预置（风险有一项高的不超过 L1）。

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

## 读工具与经营日报（平台 SPI 计划 N3，变更 platform-spi #550–#559）
规格：AI 自动化页「组成 → 读工具」「护栏」「财务与运维 → 经营日报」；计划 `docs/plans/platform-spi-wave3.md` N3。
- **读工具** `api.ReadTool<Q, R>`（name、description、inputSchema、queryType、run、tainted）与 `api.ReadToolRegistry`（all、forRole、`run(role, tool, inputJson, biz)` → `ToolOutput(tool, json, redactions, tainted)`，**唯一出口**）；实现 `application.ReadToolService`（角色 → 工具写在 `ROLE_TOOLS`：finance、cs、order-steward、selector、pricing、editor、marketer、ops）。错误 `AGT_TOOL_NOT_FOUND`、`AGT_TOOL_NOT_ALLOWED`、`AGT_TOOL_INVALID_INPUT`（入参严格解析，未知字段也拒）。
- 工具（`application/tools/`，只经各模块 api，ArchUnit `AgentReadToolArchitectureTest` 守护）：`orders.get`、`orders.search`（OpsOrderApi）、`products.get`（ProductBuyerApi + PriceQueryApi）、`inventory.get`（StockQueryApi）、`cases.get`、`cases.search`（OpsCaseApi，tainted）、`reports.dashboard`（OpsDashboardApi）。**新工具**：输出 record 只放白名单字段（内部编号、状态、金额 `ToolViews.Amount`、州、邮编前 3 位、时间），不放姓名、联系方式、街道、城市、支付方式摘要、买家标识（掩码后的 `j***@x.com` 出口拦不住）；读到外部文本的工具 `tainted() = true`；在 `ROLE_TOOLS` 登记给哪些角色。
- **出口脱敏** `domain.ToolOutputRedactor`：字段名删除（与 `PiiGuard` 同一套键）+ 字符串掩码（`PiiMasker.scrub` + 街道 / PO Box）+ 已知值替换（工单工具用关联订单收件人原文，`tools.KnownBuyerPii`）；id / no / number 结尾键的纯数字不查电话与卡号。删改了内容计 `shop.agent.tool_redacted{tool}` 并 WARN（应为 0）。
- **经营日报** `application.DailyDigestService` + `DailyDigestJob`（`agent.daily-digest`，worker，洛杉矶 07:00，ShedLock，可手动）：数字来自 report `OpsDashboardApi`、inventory `StockManageApi.listStock(lowStockOnly)`、supply `SupplyExceptionApi`、本模块 `infrastructure.DigestRepository`（agt_inbox_item / agt_action_run 计数），`domain.DigestNumbers` 格式化；开关 `agent.daily-digest.ai` 打开时 AI（finance / `daily-digest` v1）写解读，数字不在输入里即作废；否则注明 `AGT_DIGEST.NO_INTERPRETATION`。经 notification `sendNow` 发模板 `AGENT_DAILY_DIGEST`，requestId `digest:<业务日>:<员工 id>`。
- **收件人**：sys_config `agent.daily-digest.recipients`（员工 id，逗号分隔）优先；为空时取本地角色权限含 `agent:inbox-all` 或 `*` 的 ACTIVE 员工（变更 5-#795：只有 agent:inbox 的客服不收）（应急账号除外，经 user `AdminAccountApi`）。**PASSPORT 模式下本地角色表冻结，必须配置名单。**
- 迁移：V202612229393（`agt_prompt` 登记 daily-digest v1）、V202612229394（notification 模板 8920）、V202612229395（开关与参数，均默认关）。
- 测试：单测 `ToolOutputRedactorTest`、`DigestNumbersTest`；app `AgentReadToolsIntegrationTest`、`DailyDigestIntegrationTest`（Mailpit）、`AgentReadToolArchitectureTest`；测试入口 `AgentTestAccess.runDailyDigest`。

## 对话历史与个人信息模式（B2B 贸易站，b2b-#21）
规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md`；计划 `docs/plans/b2b-steps2-4.md` Task 3。
- `AiCallCommand` 增加 `history: List<AiTurn>`（`AiTurn(Role USER|ASSISTANT, text)`，缺省空，首条必须 USER，构造即校验）、`piiMode: PiiMode`（缺省 `STRICT`）、`publicVariables: Set<String>`（缺省空）；旧构造器全部保留，旧调用行为不变。
- 历史放在变量渲染出的末条 user 消息**之前**，不回放 thinking。输入哈希与预算预检都算进历史：无历史时哈希与原来逐字相同；有历史时哈希文本 = 原全文 + `\n=== history ===` + 每轮一行 `USER:<字数>:<正文>` / `ASSISTANT:<字数>:<正文>`（长度前缀防轮次边界混淆）。`submitBatch` 的 `AiBatchCommand` 没有这三个入参，批量一律 STRICT、不带历史（结构上拒绝，不做忽略）。
- `PiiMode.CONVERSATION`：只查邮箱、电话、卡号（变量名与值两条路都只认这三类）；电话只认带国际区号（+ 开头，8–15 位数字）或带分隔格式的美国号码，连续纯数字（HS 编码 4202921500、数量）不算，不查街道 / PO Box 与变量名姓名、地址规则（「500 totes to place an order」会被街道规则误拦）。历史每轮按同一模式查，命中报 `AGT_PII_IN_PROMPT`，details.variable 为 `history.<序号>`。`publicVariables` 里的变量不查。
- 登记名单 `domain.ConversationSkill`：`B2B_CHAT_REPLY(b2b-chat-reply, 角色 b2b-chat, STANDARD, 公开变量 catalog / kb)`、`B2B_CHAT_REVIEW(b2b-chat-review, LIGHT, 公开变量 catalog / kb；发出前的复核，b2b-#35)`、`B2B_CHAT_SUMMARY`、`CHAT_TRANSLATE(LIGHT)`（后两者无公开变量）。网关 `complete` 运行时核对：`piiMode != STRICT` 或 `publicVariables` 非空而技能 + 角色不在名单、或声明了名单外的公开变量 → `AGT_PII_MODE_NOT_ALLOWED`（不调模型、不记审计，是编码错误）。登记的聊天技能 `modelTier` 必须等于枚举的 tier，不符抛 IllegalArgumentException（编码错误，不借用 PII 错误码）。`AiTurn` 拒空白文本。不进 `AgentSkill`（那个枚举每个技能要对应动作；偏离设计写法，护栏等价）。
- 新技能的提示词、输出校验与评测样例在站点任务里加（`b2b-chat-reply` 等的提示词文件不在本任务）。claude-mock（`deploy/docker/claude-mock`）按系统提示标记 `B2B chat assistant for VoyageSeek` / `B2B chat reviewer` / `B2B chat summarizer` / `B2B chat translator` 给可预测的合法输出（提示词须含对应标记）。
