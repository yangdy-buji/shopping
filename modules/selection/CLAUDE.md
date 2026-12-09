# selection — 智能选品

> 规格：选品页（`docs/design/01-总纲/18-智能选品.md`）「热度信号来源」「热度来源 SPI」「模块、SPI 与数据表」「成本、合规与风险」；评审页 A5；计划 `docs/plans/platform-spi-wave4.md` X1（X2–X4 在本模块继续）；设计变更 `docs/design-changes/platform-spi.md` #600–#615（X1）、#616–#634（X2）、#640–#655（X3）、#660–#673（X4）。

## 职责
X1：热度来源配置、每日信号采集、人工导入线索。X2 起：归一聚类、货源匹配、测算打分、AI 报告；X3 推荐页与一键上架；X4 复盘。

## 对外（`com.yuanyuan.selection.api`）
- `TrendSourceAdminApi`：`listSources`（已装配的提供方 + 配置 + 最近一次结果；没装配但有配置的也列出）、`updateSource`（启停须确认合规等级，LICENSED_VENDOR 须合同编号与未过期到期日；总开关关闭 `SEL_DISABLED`；条件更新）、`recentRuns`、`recentSignals`、`enabled`。
- `SignalImportApi`：`importSignals(operatorId, rows)` / `importCsv(operatorId, csv)`（最多 500 行，按去重键跨天幂等）。
- `SelectionError`（SEL_，资源 key 中英文）。
- `SelectionQueryApi`（X2）：`today()` / `list(bizDate)`（通过硬过滤、按名次、最多 `selection.recommend.daily-limit` 个）、`detail(candidateId)`（含被淘汰候选与原因、测算明细、报告与校验）、`run(bizDate)`。文案只给资源 key：`SELECTION_REPORT_STATUS.*`、`SELECTION_FILTER.*`、`SELECTION_NOTE.*`、`SELECTION_BASIS.*`。

- `SelectionReviewApi`（X4）：`reviews(status, limit)`、`review(id)`、`act(ActCommand)`（采纳 / 不采纳；采纳后执行失败卡片保持未处理，`SEL_REVIEW_ACTION_FAILED` + details.reasonKey）、`aiStats(months)`、`generateDue()`、`refreshHitRates()`、`enabled()`。
- `SelectionDecisionApi`（X3）：`workspace`（详情、证据、同主题货源、上架预览、最近决定与上架进度）、`generateDraft`（AI 上架文案）、`priceCheck`（`LandedCost.at`）、`decide`（LIST / WATCH / REJECT）、`listings`、`listing`、`retry`。

## 决策与一键上架（X3）
- 决定只记在 `sel_decision`（流水线会重写 `sel_candidate.status`）；`today()/list()` 排除上架中或已上架、观察期内、驳回抑制期内的候选（`DecisionRepository.blockedCandidates`）。驳回调 `PipelineRepository.suppressTopic`。
- `ListingGuards`：LIST 的护栏（候选 PASSED、毛利 ≥ 底线、类目开放、内容齐全且只用货源图、合规申报确认、库存上限 ≤ 策略 `maxStockCap`、当日 < 策略 `perDay`；AGW 起两项取动作 `listing.publish` 在 `self.vsmall.2c` 上的生效 limits，缺省 50 / 3）。决策接口提交前、动作 validate（提交与批准时）各查一次。
- `ListingFlow`：七步（SOURCE_APPROVE、ASSET_REGISTER、LISTING_SUBMIT、REVIEW、BIND、PRICE、ON_SHELF），外部调用只经 `ListingGateways`（逐个转调 supply / agent / product 的 api），每步结果写 `sel_listing_flow`，从第一个没成功的步骤继续；执行租约 + version；可重试错误由 `ListingFlowRetryJob`（`selection.listing-flow`，每 5 分钟）自动重试。发品提交的 revision 在调用前落盘；externalRef = `SEL-<决策 id>`。
- `ListingDraftWriter`：AI 上架文案（`selection-listing-draft/v1`，存 `sel_ai_run` purpose `selection.listing-draft`）与 listing-md/v1 拼装（单变体、`publish: false`）。
- 动作网关（AGW，platform-spi #536–#544）：「通过并上架」= 提交 `listing.publish`（`application/actions/ListingPublishAction`，L1，对象 `candidate:<id>`）→ 收件箱批准后 `ListingPublisher.publish` 写决定、实例与步骤，事务提交后挂起事务启动流程。网关关闭时工作台 `gatewayEnabled = false`、按钮置灰；有待批准条目时 `pendingInboxItemId`、不可再决定。辅助类 `GatewayLink`（提交、待批准条目、生效限额）、`DecisionTargets`。

## 上架后复盘（X4，开关 `selection.review`）
- `domain.ReviewPeriods`（D7 / D14 / D30 累计窗口，之后 Mn 最近 30 天）、`domain.ReviewRules`（对比预期按窗口折算；DELIST 三个条件，否则降 WATCH；曝光 0 / 数据不足强制 WATCH，长期缺货例外）、`domain.HitRules`（采纳与命中口径）。
- `ReviewMetricsAssembler`：指标**只经 api**——trade `ProductSalesQueryApi`、aftersale `AftersaleStatsApi`、supply `SourceHealthApi`、analytics `ProductTrafficApi`（`channelsByOffers`、`shortLinkClicksForFamilies`）、product `CustomerReviewApi.summaries`（按款）与 `CatalogAdminApi.getProduct`；某个来源失败只标 `unavailable`。实际毛利 = 销售额 − 优惠分摊 − 采购实付。
- `ReviewCardService`（任务 `selection.review-cards`，洛杉矶 06:15）：维护 `sel_listing.oos_since`，生成到期卡片；AI 经 `SelectionAi`（`selection-review/v1`，STANDARD；变量不放雪花 id 与图片地址）。
- `ReviewActionExecutor`：BOOST → growth `PostDraftApi.createDraft`（`review:<卡片 id>` 幂等，平台 `selection.review.boost-platforms`）；ADJUST → `ProductSubmissionApi.suggestEdit`（走商品审核，标题过 `ContentGuardApi`，主图只能选商品现有图片，每周策略 `listing.retitle.perProductPerWeek` 次，缺省 1）；DELIST → `OfferSellerApi.offShelf` 并把实例置 DELISTED；KEEP / WATCH 只记录。检查与执行在 `ReviewAdoption`（后台直接采纳与动作共用）。AGW：采纳 DELIST = 提交 `listing.delist`（`actions/ListingDelistAction`，L1，对象 `review:<卡片 id>`，批准后下架，可撤销 = 重新上架）；采纳 ADJUST = 先 `ReviewAdoption.preflightAdjust` 检查，再提交 `listing.retitle`（`actions/ListingRetitleAction`，L1，对象 `product:<id>`，批准后提修改建议；用户 2026-11-21 决定，#538）。
- `HitRateService`（任务 `selection.hit-rate`，06:45）：回填 `sel_listing.outcome_label`、`sel_review.outcome_label`，整体重算 13 个月 `sel_ai_stats` 与 `sel_source_config.reliability`。
- 综合分供应维 v2（`ScoreModel.SupplierRecord`，`CandidateScorer.supplierRecords` 经 `SourceHealthApi.bySupplier`），`ScoreWeights.MODEL_VERSION = v2`。

## 来源（`application.sources` 与 `TrendSourceCatalog`）
- 平台默认提供方（Spring bean，进程内直接调用，`PlatformContexts` 造上下文）：`internal`（站内搜索词、按商品归因订单、商品短链点击、问卷自报来源；只经 search / analytics 的 api）、`manual`（CSV 导入，OPERATOR_IMPORT，不调度）、`websearch`（经 `AiCompletionApi` 调 Claude 服务端网页搜索；角色 `selector`，提示词 `prompts/trend-discover/v1.md`、`trend-verify/v1.md`）。行为 TCK：`*TrendSourceTckTest` 实现 `TrendSourceBehaviorTck`。
- 接入包来源（`plugins/shop-plugin-trend-*`，如 `youtube`）：运行时加载，经 `SpiInvoker.provider(TrendSourceProvider.class, …).byCode(code)` 调用；按包里登记的提供方 code 探测，缓存 1 分钟。
- 新来源 = 新接入包（或平台默认提供方）+ 通过 TCK；采集、配置页不改。

## 采集（`SignalCollector`，任务 `selection.signal-collect`）
worker 每天洛杉矶 03:10（ShedLock，心跳，可手动执行）。总开关 `selection.enabled` 关闭即结束。发现：启用 + 合规允许调度（LICENSED_VENDOR 合同过期即自动停用、记 SKIPPED）的 DISCOVER 来源分页到游标为空或声明的页数上限；验证：只能验证的来源（YouTube）对当天出现最多的前 N 个主题（`selection.verify.max-keywords`）分批验证。**每个来源独立 try / catch、外部调用在事务外、结果一个短事务落库**；失败记 `sel_collect_run` FAILED + `SpiException.Kind`。网页搜索另受开关 `selection.source.websearch`。末尾按 90 天与来源条款期限清理。

## 流水线（X2，`PipelineRunner`，任务 `selection.pipeline`）
worker 洛杉矶 04:30 起每小时一次（ShedLock、心跳、可手动执行）；开关 `selection.enabled` + `selection.pipeline`。每业务日一行 `sel_pipeline_run`，步骤断点 NORMALIZE → CLUSTER → MATCH → SCORE → REPORT → DONE，失败从该步续跑；`rerun(bizDate)` 清当天运行与分数后重跑（同一输入结果可重复：所有排序都有次级键，AI 产出按输入哈希当天复用）。
1. **归一**（`domain.SignalNormalizer`）：同来源同指标近 30 天分位数 → `sel_signal.strength`；问卷自报来源不参与。
2. **聚类**（`TopicClusterer`）：每 60 条信号一次 Haiku（`selection-cluster/v1`），缺省批量（`purpose = selection.cluster`，`BatchResultListener` 收 `AiBatchCompleted` 后继续；6 小时未完成改同步）；AI 没结果的组按关键词规则兜底（RULE）。同名主题合并，`SUPPRESSED` 到期恢复。
3. **匹配**（`SourceMatcher`）：前 30 个主题，搜索词调 `SourceCatalogApi.search` 攒 20 个 → Haiku 重排（`selection-rerank/v1`）→ 前 3 个写 `sel_candidate`；目录不可用的主题标 CATALOG_UNAVAILABLE。
4. **测算、过滤、打分**（`CandidateScorer`）：货源详情、库存、运费只经 `SourceQuoteApi`；`domain.LandedCost`（建议价底线与上限）、品牌表 + Haiku 初筛（`selection-brand-screen/v1`）、`domain.HardFilters`、`domain.ScoreModel` × `domain.Confidence`，权重 `domain.ScoreWeights`（`score_version`）。
5. **报告**（`AnalysisReporter`）：前 30 名 Sonnet + 网页搜索（`selection-analysis/v1`，结构化输出 ProductAnalysis），7 天内复用；只认带引用的竞品价格重算竞争维，代码按 AI 价格重算毛利；失败或开关 `selection.ai-report` 关闭标 NOT_GENERATED。
AI 调用只经 `SelectionAi`（→ `AiCompletionApi`，角色 selector）：网关错误换成结果码降级，不抛出。

## 数据（table-owners `selection:`）
`sel_source_config`、`sel_signal`（唯一键 `(source_code, biz_date, dedup_key)`，`strength` 由 X2 回填）、`sel_collect_run`（业务日 × 来源一行）；V202612229334。X2（V202612229348）：`sel_pipeline_run`、`sel_topic`、`sel_topic_signal`、`sel_candidate`（主题 × 供应商 × 外部商品唯一）、`sel_score`（候选 × 业务日唯一）、`sel_ai_run`；参数 V202612229349（config），提示词 V202612229350（agent）。X3（V202612229363）：`sel_decision`、`sel_listing`、`sel_listing_flow`；开关与参数 V202612229364（config），提示词 V202612229365（agent）。开关与参数 V202612229335（config）、权限 V202612229336（user）、提示词登记 V202612229337（agent）。X4（V202612229375）：`sel_review`、`sel_ai_stats`，`sel_listing` 加 `outcome_label / outcome_at / oos_since`（状态加 DELISTED）；开关与参数 V202612229376（config），提示词 V202612229377（agent）。

## 配置
上限（AGW 起在动作策略 limits，不再是 sys_config）：`listing.publish` 的 `perDay`（3）、`maxStockCap`（50），`listing.retitle` 的 `perProductPerWeek`（1）。
开关（默认 0）：`selection.enabled`、`selection.source.websearch`、`selection.pipeline`、`selection.ai-report`（X2）、`selection.listing`（X3）、`selection.review`（X4）。X4 参数：`selection.review.return-rate-max`（0.15）、`.dispute-rate-max`（0.05）、`.rate-min-orders`（5）、`.oos-days-max`（14）、`.boost-platforms`（PINTEREST）、`.`selection.supplier-history.days`（90）、`.min-orders`（10）。X3 参数：`selection.watch-days`（7）、`.max-auto-retries`（6）。X2 参数见设计变更 #616（毛利底线、获客成本、手续费、退货预留、加价倍数、库存下限、承诺时效、包邮上限、禁选 / 重点类目、供应商、权重、主题数、批量、报告前 N 名等）。sys_config：`selection.websearch.queries`（每行一条，≤ 10）、`.max-searches`（3）、`.model-tier`（LIGHT）、`selection.signal.retention-days`（90）、`selection.verify.max-keywords`（10）；AI 子预算 `agent.ai.role-budget.selector`（120 美元 / 月）。

## 依赖
shop-common、shop-events、shop-spi-runtime、shop-spi-trend、agent、analytics、search、supply、product、trade、aftersale、growth（都只用 api）、Jackson、shedlock；测试范围 shop-spi-tck。Modulith `allowedDependencies = {"config :: api", "agent :: api", "analytics :: api", "search :: api", "supply :: api", "product :: api", "trade :: api", "aftersale :: api", "growth :: api"}`（X4 加后三个；growth 不依赖 selection）。ArchUnit「热度来源只经 selection 模块调用」。

## 权限与后台
`selection:read`（查看）、`selection:manage`（来源配置、导入；X3 起含决策），自营运营预置两项。web-admin `selection/TrendSourceAdminController`、`selection/SelectionAdminController`（X3：today、candidates、price-check、draft、decision、listings、flow、retry）、`selection/SelectionReviewAdminController`（X4：reviews、reviews/{id}、reviews/{id}/act、ai-stats），admin-web `pages/selection/TrendSourcesPage.tsx`、`TodayPage.tsx`、`CandidateDetailPage.tsx`、`ReviewsPage.tsx`、`AiStatsPage.tsx`（X4 两页暂由今日推荐页头进入，未进菜单，#672）。工作台待办 `SELECTION_CONTRACT_EXPIRING`。

## 测试
X4：单测 `domain/ReviewRulesTest`、`ReviewPeriodsTest`、`HitRulesTest`、`ScoreModelSupplierHistoryTest`；app `SelectionReviewIntegrationTest`（指标只经 api 的替身断言 + 源码不出现别的模块表名、四个只读 api 的真实 SQL、加推草稿与幂等、采纳下架与 OfferChanged、改标题修改建议、护栏与不采纳与 AI 不可用、30 天后命中率、开关关闭）。
X3：单测 `application/ListingFlowTest`（替身按外部接口幂等语义；每步调用前 / 后注入失败后重进只一个提交与绑定、红线、审核驳回、价格审批与库存等待、租约）；app `SelectionListingIntegrationTest`（真实模块：逐步注入失败、双人复核、低毛利、每日上限、红线改文案、观察与驳回）。
单测 `domain/LandedCostTest`、`HardFiltersTest`、`ScoreModelTest`、`SignalNormalizerTest`（X2）、`domain/SourceRulesTest`、`application/SignalCollectorTest`、`application/sources/{Internal,Manual,WebSearch}TrendSourceTckTest`；app `SelectionSignalIntegrationTest`（trend-mock 容器 + Claude 录制桩：一个来源挂了其余照常、同日重跑幂等、合同过期跳过并停用、人工导入去重且不被调度、AI 超预算 websearch 失败、包从 zip 加载、开关关闭）；app `SelectionPipelineIntegrationTest`（X2：货源用测试替身，AI 用录制桩：过滤的候选不进推荐、目录挂了只影响该主题、报告校验与竞争维重算、同一输入重跑可重复、AI 故障列表照常、驳回 30 天、批量聚类续跑、200 条信号 2 分钟内）。

## 规则
- 发给 AI 的变量只放检索式、地区、日期（个人信息守卫在网关）；提示词改正文必须升版本并新增 `__agent__` 迁移登记 SHA-256。
- 信号与日志不得含个人信息：摘录、标题有邮箱 / 电话形态即丢弃（`TextGuards`）；接入包的 key 不进日志。
- 不访问其他模块的表与内部包；站内数据只经 analytics、search 的 api。

## 全局 review 中优先级（变更 iteration-5 #857）
- 流水线认领 `PipelineRepository.claim` 带状态：RUNNING 的行只有刚插入它的调用或超过 `selection.pipeline.stale-minutes`（缺省 180 分钟）没写断点时才能认领，否则 BUSY；测试 app `SelectionPipelineIntegrationTest#runningPipelineCannotBeClaimedByAnotherInstanceUntilStale`
