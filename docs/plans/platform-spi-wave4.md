# 波次 4 任务卡：业务子系统（CJ 接入包、索赔与资金对账、智能选品、引流发布、第一批 AI 动作）

> 2026-11-19 总控展开入库。展开自主计划 `docs/plans/platform-spi-master.md`「波次 4：业务子系统」表格的 11 行：S5、S9、X1–X4、G1–G4、AI1（AI2、AI3 属上线后，不在本文范围）。
> 格式同 `docs/plans/platform-spi-wave3.md` 与 `platform-spi-wave5.md`：每张卡有目标、前置、规格、改动范围、步骤、验收、不做、并行与冲突，卡末「待定」列出与代码冲突或规格未写到的点，并给推荐（参考 Amazon / Shopify / 淘宝的通行做法）。文末「待定清单（汇总）」标明每条由用户还是总控决定；总控拍板后在文件开头补「总控决定」一节，优先于卡内写法（同 wave3、wave5）。
> 现有代码核对基线：`github/main` 的 `63053223`（2026-11-19 fetch）。已合并：A1–A7、R1–R6、K1、K3、K4、S1–S4、N1、M1–M5。**未合并**：N2（PR #92，分支 `feat/n2-action-gateway`）、S6（本地分支 `feat/s6-dropship-integration`，未推到 github）、K2（本地分支 `feat/k2-funnel-posthog`）、N3、S7、S8。卡里引用这些任务产出的类、表、开关，一律写「由 N2 / S6 / … 新增」，分支上的名字只作参考，开工前以合并后的实际代码为准，名字不一致即停工上报。
> 规格分页简称同主计划：供应链页（`17-供应链（货源与供应商对接）.md`）、选品页（`18-智能选品.md`）、引流页（`19-引流与流量分析.md`）、评审页（`20-子系统联通性评审与优化建议.md`）、AI 自动化页（`21-AI 驱动的全链路自动化.md`）、SPI 规范页（`16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）。

## 总控决定（2026-11-19，优先于下文）

**用户决定（2026-11-19）**

| 待定 | 决定 |
|---|---|
| G3-2 聚合发布服务 | Ayrshare Premium 主用、Zernio 备用；上线前两周对比试用后定。账号未开通前 G3 对 publish-mock 开发验收，标「待账号到位后复演」。 |
| X2-3 模型档位 | 标准档（STANDARD）改为 Sonnet 5.5（`claude-sonnet-5-5`），轻任务 Haiku 5.5，复杂分析可显式指定 Opus；模型名在 sys_config。选品子预算按 120 美元/月起步。由 X1 或 X2 执行者改 N1 的 sys_config 缺省值并记设计变更。 |
| X3-2 第二审核人开关 | `product.review.require-different-reviewer` 同样作用于发品协议（含 Agent 发品与一键上架）。由 X3 执行，改动现有发品审核流程，按「改断言须先报告」规则执行。 |
| AI1-1 / X2-4 限额与参数 | 按卡内推荐起步值：跟价 ±5%；物流异常补发或退款单笔 $30、每个买家每月 1 次、每日 $300；选品毛利底线 30%、获客成本 $3、每日推荐 30 个。均后台可配；一期动作均 L1。 |

**总控决定**

| 待定 | 决定 |
|---|---|
| W4-1 冻结期 | 波次 4 都是新功能、开关默认关；改动现有模块的部分（X3 的发品审核、S5-1 的 supply 核心、G4 的商品状态订阅等）须在 12/11 前合并，赶不上的整项推到上线稳定两周后；12/18 冻结后不合并任何波次 4 PR。 |
| W4-2 动作所在模块 | 采纳推荐：已依赖 `agent :: api` 的业务模块（selection、growth）在本模块实现 `AgentAction`，其余动作放 agent；由第一个用到的任务同步改 `modules/agent/CLAUDE.md` 的约定。 |
| W4-3 运行时限流与预算 | 新开「统一计量」卡（编号 R7，波次 4 末尾，前置 N2），在运行时接 Redis 预算与 qps；波次 4 各卡先在包内或网关里兜底。 |
| X1-1 AI 服务端工具 | 采纳：`shop-spi-ai` 升 1.1 加 web_search 等服务端工具，claude-mock 同步；由 X1 执行。 |
| G3-1 OAuth 令牌持久化 | 采纳：`shop-spi-base` 与运行时加可写凭证来源，growth 加密存储；由 G3 执行。 |
| S5-1 CJ 换单去重 | 采纳：旧行置 REPLACED，放在 S5 做。 |
| 其余总控项 | 按卡内推荐执行，执行者开工时复核。 |

**记入 handoff 的用户与外部待办**：律师（G1-2 货源图片社媒使用、AI1-2 客服回复是否标明 AI 生成）；会计（S9-2 CJ 预充值按预付账款——用户 2026-11-21 决定先按此落地，会计改为上线前复核）；CJ 沙箱与正式账号（S5-5）；S9-3 CJ 索赔时限（需登录 CJ 政策页确认）；G3-3 申请 Meta 与 TikTok 开发者应用；AI1-3 订单风控放行入口（推荐 AI 只接「取消建议」）。

## 波次 4 总览

### 先说结论：与主计划写法不一致、影响卡写法的九处

1. **「四个热度来源包」只有两个能做成接入包。** R5 的门禁规定接入包只能依赖 `shop-spi-*`、`shop-common-core`、bmf（platform-spi #230），拿不到 analytics、search 的 api。所以站内来源（`-internal`）与人工导入（`-manual`）做成 selection 模块里的**平台默认提供方**（先例：M4 的 `FallbackTaxEngineProvider`、S6-4 的直发处理器），实现同一个 `TrendSourceProvider` 契约、同样跑 TCK；YouTube 与网页搜索是真正的接入包。选品页「模块、SPI 与数据表」的模块表相应改写（X1）。
2. **网页搜索来源与 AI 分析都要调 Claude 的服务端工具，现在的 AI 契约没有。** 包如果自己调 Claude，就绕过了 `AiModelGateway` 的预算、审计与个人信息守卫（N1 #504）；而 `shop-spi-ai` 的 `CompletionRequest` 没有 web_search / web_fetch 这类服务端工具。推荐给 `CompletionRequest` 加可选的服务端工具声明（契约小版本兼容扩展，1.0 → 1.1，TCK 补用例，claude-mock 补模拟），网页搜索来源由 selection 的平台默认提供方经 `AiCompletionApi` 调用，不做成接入包。列为待定 X1-1。
3. **前置要改**（理由在各卡）：X1 建 `modules/selection` 骨架（主计划写在 X2）；X2 加前置 S5（内存与人工供应商都没有目录端口，货源匹配跑不起来，#346）；X3 加前置 N2、G1；X4 加前置 G2（「加推」生成帖子草稿）；G1 加前置 N2（同改 `modules/agent`）；G2 加前置 N2；S9 加前置 S6（索赔草稿由 S6 写）；AI1 前置 N3（未开工）。
4. **动作放在哪个模块与 N2 的约定冲突。** N2 分支的 `modules/agent/CLAUDE.md` 规定动作实现放 `agent/application/actions`，agent 依赖对方模块的 api。但 selection、growth 要经 `agent :: api` 调 AI，若 `listing.publish`、`post.publish` 放在 agent 里，就成了 agent → selection → agent 的环。推荐：**业务模块已依赖 `agent :: api` 的（selection、growth、以后的同类），动作在本模块实现 `com.yuanyuan.agent.api.AgentAction`，由 agent 的 `ActionCatalog` 按 bean 收集**（N2 分支上 `ActionCatalog` 注入全部 `AgentAction` bean，技术上可行）；其余（改价、客服、售后、评价、供应链工单）仍放 agent，agent 单向依赖对方 api。列为待定 W4-2。
5. **运行时没有限流与调用预算。** `SpiInvoker` 固定传 `CallBudget.unlimited()`，`supply_connection.qps_limit / daily_budget` 只存不执行（N1 #506 ①）；接入包不能用 Redis、不能自建线程（semgrep）。CJ 的 QPS 与积分预算、发布服务的按次费用都卡在这里。推荐：S5、G3 的包按 `CallBudget.tryAcquire(操作, 单位)` 申请（今天放行），包内另有按连接的进程内保守限速兜底；统一计量卡（评审页 A9、N1-2）给运行时接 Redis 预算后包不用改。列为待定 W4-3。
6. **`TokenCache` 只在进程内，刷新后的令牌不能回写。** CJ 无妨（24 小时内重复换取返回同一个 token）。Pinterest 的 OAuth refresh token 会轮换，需要可写的凭证存储与后台授权回调（参照 `web-buyer` 的 `SocialLoginController`、`web-admin` 的 `PassportLoginController`），涉及 `shop-spi-base` 与运行时，列为待定 G3-1。
7. **评审页 B13 已核实：现有券能力够用，promotion 不用改。** `promo_code` 有 PUBLIC / ONE_TIME 两种、`max_redemptions`、`batch_no`；模板 `coupon_template` 有 `perUserLimit`（缺省 1）与有效期；`PromotionAdminApi.generateCodes(GenerateCodesCommand)` 可按批生成。表里没有渠道字段，渠道 / 帖子与码的对应由 growth 自存（G4）。评审页 B13 的「开发前需要确认」改为已确认。
8. **后端没有 HTML 转图片的能力。** 模板出图（G2）若在平台加 Playwright / Chromium，属于给平台 classpath 加第三方依赖（停工条件）。推荐在 buyer-web 用 Next.js 自带的 `next/og`（`ImageResponse`）渲染，growth 经内部接口取图（G2-1）。
9. **按商品的读接口大多不存在。** analytics 触点不带商品 id、没有按商品的查询；评价按款（family）汇总（`CustomerReviewApi.summaries`）；售后没有按商品的退货率；交易没有按 offer 的销量查询；供应链没有对外的运费试算入口。X1、X2、X4 要在别人的模块里**只读追加** api，冲突文件在各卡写明；这些属于「改现有模块」，按待定 W4-1 的冻结规则安排。

### 泳道与依赖

```text
泳道 S（供应链）  S5 CJ 接入包 (S4 ✓；S6 用于 dev 端到端；CJ 沙箱用于复演)
                     └─▶ S9 索赔与资金对账 (S5、S6；入账部分等 S7 / 会计答复)
泳道 X（选品）    X1 热度来源 + selection 骨架 (N1 ✓、K1 ✓)
                     └─▶ X2 流水线与综合分 (X1、S5)
                            └─▶ X3 推荐页与一键上架 (X2、N2、G1)
                                   └─▶ X4 上架后复盘 (X3、K3 ✓、G2)
泳道 G（引流）    G1 素材库与内容检查 (N1 ✓、N2)
                     └─▶ G2 帖子生成、编辑、审核、排期 (G1、K1 ✓、N2)
                            └─▶ G3 发布 SPI 与接入包 (G2；聚合服务选定)
                                   └─▶ G4 联动与效果 (G3)
泳道 AI          AI1 第一批动作（L1）与巡检 (N3；按动作再依赖 S9、X3、G2 等)
跨泳道           X3 ──用──▶ G1（素材登记、红线检查）     X4 ──调──▶ G2（加推草稿）
                 G4 ──订阅 OfferChanged──▶ X4 的「建议下架」经现有下架自然联动
```

依赖方向（Modulith `allowedDependencies`，全部单向、无环）：`selection → {config, supply, product, analytics, search, agent, growth, trade, aftersale} :: api`；`growth → {config, analytics, agent, product, inventory, promotion} :: api`；`agent → {config, product, trade, cs, aftersale, payment, supply, report, notification, user, inventory} :: api`（N2、N3、AI1 逐步加）；**agent 不依赖 selection、growth；growth 不依赖 selection；supply 不依赖 agent**（素材登记走事件，见 G1）。

### 工作量与派工

| 任务 | 粗估 | 主要改动 | 可与谁并行 | 与谁改同一文件 |
|---|---|---|---|---|
| S5 | 大（8–10 人日） | `plugins/shop-plugin-supply-cj`、`deploy/docker/cj-mock`、supply 核心两处小改 | X1、G1、K2、N2 | `plugins/pom.xml`、`compose.yaml`、`application.yml`、`deploy-dev-local.sh`（与 X1、G3） |
| S9 | 中（5–6 人日） | supply（索赔、余额流水、对账、水位）、`shop-spi-supply` 契约 1.1、web-admin、admin-web | X2、G2 | `spi/shop-spi-supply`（与 S5 先后）、`Permissions.java`、`menu.tsx`、Grafana 规则文件 |
| X1 | 中（5–6 人日） | `spi/shop-spi-trend`、TCK、`plugins/shop-plugin-trend-youtube`、新模块 selection 骨架、`trend-mock`、analytics / search 只读 api | S5、G1 | 根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`、`compose.yaml`；`spi/shop-spi-ai`（X1-1） |
| X2 | 大（8–10 人日） | selection（聚类、匹配、测算、打分、AI 报告）、supply 只读运费试算 api | S9、G2 | `modules/supply/.../api`（与 S9 只追加） |
| X3 | 大（7–9 人日） | selection 一键上架、web-admin、admin-web、product 调用方类型 | G2、AI1 | `Permissions.java`、`menu.tsx`、`router.tsx`；product `ClientType`（X3-1） |
| X4 | 中（5–6 人日） | selection 复盘；trade / aftersale / supply 只读 api | G3、AI1 | 各模块 api 只追加 |
| G1 | 中（4–5 人日） | agent（素材库、红线检查）、supply 发事件、product 规则集一类 | S5、X1 | `modules/agent/package-info.java`（与 N3、AI1）、`events/.../supply` |
| G2 | 大（8–10 人日） | 新模块 growth、buyer-web 出图路由、admin-web 编辑器 | X2、S9 | 根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`、`menu.tsx` |
| G3 | 大（7–9 人日） | `spi/shop-spi-publish`、TCK、两个接入包、`publish-mock`、growth 发布任务 | X4、AI1 | `plugins/pom.xml`、`compose.yaml`、`application.yml` |
| G4 | 中（4–5 人日） | growth 联动与报表、buyer-web `/bio`、promotion 调用 | X4、AI1 | `frontend/buyer-web/src/app`（新路由） |
| AI1 | 大（10–12 人日，拆 3 个 PR） | agent 动作、评测、巡检；admin-web 收件箱 | X4、G3、G4 | `modules/agent/package-info.java`、`Permissions.java` |

建议派工顺序（同时不超过 4 个；**波次 3 剩余的 S6、K2、N2、N3、S7、S8、A8 与 MC 也占这 4 个名额**，波次 4 只在空出的名额里派）：

1. 第 1 批（现在）：S5、X1（不碰 agent，不等 N2）。
2. 第 2 批：G1（N2 合并后）、X2（X1、S5 合并后）、S9（S5、S6 合并后）。
3. 第 3 批：X3、G2、AI1 第一个 PR（N3 合并后）。
4. 第 4 批：G3（聚合服务选定后；未选定时先做契约、TCK 与 Pinterest 包）、X4、AI1 其余 PR。
5. 第 5 批：G4。

冲突规则：根 `pom.xml`、`app/pom.xml`、`plugins/pom.xml`、`db/table-owners.yml`、`app/src/test/java/com/yuanyuan/ArchitectureRules.java`、`Permissions.java`、`PresetRoles.java`、`frontend/admin-web/src/menu.tsx`、`router.tsx`、`compose.yaml`、`app/src/main/resources/application.yml`、`app/src/main/java/com/yuanyuan/app/ops/JobCatalog.java`、`events/CLAUDE.md`、`common-core/src/main/resources/i18n/messages*.properties`、`scripts/deploy-dev-local.sh`、`.github/workflows/e2e-nightly.yml` 都只追加行，先合并先得，后合并者变基。

### 全波次共同约定

- **编号段**：设计变更 S5 #370–#384、S9 #385–#399、AI1 #560–#589（N2 分支已用 #520–#534，N3 接其后到 #559）、X1 #600–#619、X2 #620–#639、X3 #640–#659、X4 #660–#679、G1 #700–#719、G2 #720–#739、G3 #740–#759、G4 #760–#779。**迁移版本号一律领号**（`bash ~/.cache/shop-spi/claim-migration.sh [个数]`，platform-spi #91），卡内迁移文件名写作 `V<领号>__<模块>__<描述>.sql`；一个脚本只动一个模块的表，`feature_flag` / `sys_config` 种子单独成 `__config__` 脚本，权限进预置角色单独成 `__user__` 脚本。
- **功能开关**：每个新功能一个 `feature_flag`，**默认 0** 上线（`FeatureFlags.isOn`，不存在视为关）；可热调参数放 `sys_config`。上线前需要打开的写进 `docs/handoff.md`「上线前配置」。
- **新模块**：`modules/<名>`，artifactId 用模块名，包 `com.yuanyuan.<名>`，下分 `api` / `domain` / `application` / `infrastructure`；`package-info.java` 用 `@ApplicationModule(id, displayName, allowedDependencies)`；在 `ArchitectureRules.MODULE_PACKAGES` 与 `ModularityTest` 登记；自己的 `CLAUDE.md`；数据访问用 `JdbcClient`（同 analytics、supply）；主键用 `IdGenerator` 雪花 id。
- **新契约与接入包**：契约 `spi/shop-spi-<能力>`（只依赖 `shop-spi-base`，Enforcer `spi-contract-pure`，加进 `ContractDependencyRulesTest` 参数表）；TCK 放 `spi/shop-spi-tck` 的 `com.yuanyuan.spi.tck.<能力>`，继承 `PackageTck`、覆盖 `contractSpecs()`；接入包 `plugins/shop-plugin-<能力>-<code>`，父 POM `shop-plugins-parent`，包名 `com.yuanyuan.plugin.<code 去连字符>`，`pluginType=connector`、`critical=false`、`spiRequires=shop-spi-<能力>:[1.0,2.0)`，私有依赖列进 `privateArtifacts`（Jackson 3 先例见 `shop-plugin-payment-paypal`），契约、bmf、spring-context、slf4j 一律 provided；HTTP 用 JDK `HttpClient`（固定 HTTP/1.1，按连接缓存）；令牌用 `ctx.tokens().get(key, loader)`，401 时 `invalidate`；必须有一个 `*TckTest`，TCK 的故障与外部进展用进程内桩（先例 `tck.payment.RecordingHttpServer`、`tck.tax.TaxStubServer`），**0 跳过**为目标。新包在 SPI 规范页能力清单与「扩展与接入」页可见。
- **本地模拟服务**：`deploy/docker/<名>-mock/`，Node 22 标准库单文件（`server.mjs`、`test.mjs`、`Dockerfile`、`README.md`，HEALTHCHECK `/_mock/health`），控制端点 `/_mock/*`；`compose.yaml` 服务只绑 `127.0.0.1`，放 profile `dev-mocks`；`deploy-dev-local.sh`、`e2e-nightly.yml` 一并构建；门禁 mocks 一道加 `node --test`；app 集成测试用 Testcontainers `ImageFromDockerfile` 从 `../deploy/docker/<名>` 构建（先例 easypost-mock、paypal-mock），共享容器放 `SharedContainers`。端口：cj-mock 12116、trend-mock 12117、publish-mock 12118（12115 已由 K2 的 posthog-mock 占用；staging 加 10000；以合并时实际空闲为准）。**外部账号一律先对模拟服务验收，卡内写「待账号到位后复演」的项，复演前只记「对模拟服务通过」。**
- **AI 调用**：只经 `AiCompletionApi`（N1）：提示词正文 `modules/<调用模块>/src/main/resources/prompts/<code>/v<n>.md`（选品、引流各放自己模块的 classpath，agent 的 `PromptRegistry` 按 classpath 读取；以 N1 实现为准，若只读 agent 自己的资源目录则放 agent 并在待定说明），`agt_prompt` 登记用 `__agent__` 迁移；角色名用 AI 自动化页的角色（选品员 `selector`、商品编辑 `editor`、营销员 `marketer`、订单管家 `order-keeper`、客服 `cs`、财务助理 `finance`）；变量只放内部 id、金额、州、邮编前 3 位（个人信息守卫 #509 会拒绝）；`AGT_AI_BUDGET_EXHAUSTED`、`AGT_AI_UNAVAILABLE` 时降级（只显示代码算出的数字，标「AI 报告未生成」）。测试一律对 claude-mock 或进程内录制服务器，不调真实接口。
- **动作**：写动作经 `ActionGatewayApi.submit`（由 N2 新增），动作编码、`LimitSpec`、`RiskProfile`、回滚方式、评测样例四件齐全；起始级别用 `__agent__` 迁移写 `agt_action_policy`（`self.vsmall.2c` 一行，子身份继承），不得高于 AI 自动化页地图的「起始」列。
- **事件**：放 `events/src/main/java/com/yuanyuan/events/<发布模块>/`，实现 `DomainEvent`，带 `bizCode`（只保留规范构造器，A7 守护 `BizCodeConstructorGuardTest`），不含明文个人信息；登记 `events/CLAUDE.md` 与专题「系统交互」§5。消费方用 `ConsumedEventGuard` 幂等。
- **权限与后台**：权限加在 `Permissions`（常量 + `ALL`）与 `PresetRoles` + `__user__` 迁移；接口 `@RequirePermission`；后台控制器放 `web/web-admin/.../web/admin/<领域>/`，页面放 `frontend/admin-web/src/pages/<领域>/`；写操作带 `Idempotency-Key`（`trade/AdminIdempotency`）并写审计；接口变更后 `npm run api:generate`。
- **定时任务**：worker（`@Profile("worker")`）+ `@Scheduled(zone = "America/Los_Angeles")` + `@SchedulerLock`，任务名 `<模块>.<动作>`，心跳 `JobHeartbeat`，登记 `JobCatalog.MANUAL_ALLOWED / MANUAL_DENIED` 与专题「超时与定时任务」；逻辑放常驻服务，集成测试在 web 角色直接调用。
- **文案与个人信息**：用户可见提示一律资源 key（中英文，后台中文 `messages_zh_CN`）；日志用 `PiiMasker`。
- **门禁前必跑**：简报「排全量门禁前必跑的守护测试」一组 + 本卡集成测试；app 集成测试的 MySQL 用 `SharedMySql.database()`。
- **完成定义**：同主计划「任务卡格式」六条，外加 dev 部署后按卡内「dev 核对」跑一遍（有页面的按「部署后验页面」用 Playwright 点一遍）。

---

## 泳道 S：供应链

### S5 CJ 接入包（已完成，PR #109）

- **目标**：CJdropshipping 作为一个接入包接入供应链核心，对本地模拟服务 `cj-mock` 跑通搜索入库、下单四步与付款、发货、拆单、运单号替换、缺货拒单、Webhook 验签；拿到沙箱账号后在沙箱复演。
- **前置**：S4（已合并，核心与人工供应商）。dev 端到端（订单 → 采购单）还要 S6；CJ 沙箱账号只阻塞复演，不阻塞编码与合并。
- **规格**：供应链页「CJdropshipping 开放 API 调研」「CJ 适配器实现要点」（方法 → 接口、submit 的 checkpoint、状态映射、Webhook 处理）、「错误分类驱动重试」、「非功能要求」（限流与配额、安全、测试）、「核心实现」「人工供应商」两节的实现细化（platform-spi #320–#361）；SPI 规范页「能力提供方的统一外形」「业务包」。
- **改动范围**：
  - 新接入包 `plugins/shop-plugin-supply-cj`（`plugin.code = supply-cj`，提供方 code `cj`，包 `com.yuanyuan.plugin.supplycj`，`critical=false`，`spiRequires=shop-spi-supply:[1.0,2.0)`，私有依赖 Jackson 3 三个坐标同 paypal 包）；`plugins/pom.xml` `<modules>`；`plugins/shop-plugin-supply-cj/CLAUDE.md`。类：`CjSupplierProvider`（入口与 `profile()`）、`CjPlugin`（BusinessPlugin）、`CjHttp`（JDK HttpClient、按连接缓存、`CJ-Access-Token` 头）、`CjAuth`（`getAccessToken` / `refreshAccessToken`，经 `ctx.tokens()`）、`CjErrors`（HTTP 与 CJ 码 → `SpiException.Kind`）、`CjState`（续传状态 JSON）、`CjOrderPort`（含 `CjSubmitFlow` 四步 checkpoint）、`CjPaymentPort`、`CjCatalogPort`、`CjInventoryPort`、`CjQuotePort`、`CjTrackingPort`、`CjClaimPort`、`CjWebhookPort`（`CjSignature`）、`CjStatusMapping`、`CjCodec`。
  - 本地模拟服务 `deploy/docker/cj-mock/`（端口 12116）；`compose.yaml` 服务 `cj-mock`（profile `dev-mocks`）；`scripts/deploy-dev-local.sh`、`.github/workflows/e2e-nightly.yml` 构建启动；门禁 mocks 一道加 `node --test deploy/docker/cj-mock/test.mjs`。
  - `app/src/main/resources/application.yml`：身份 `dropship.self.vsmall.2c` 的 `capabilities.supply.providers` 改为 `[cj, manual]`（第 270 行注释已预留「CJ 在 S5 加到 manual 之前」）；连接 `cj-main`（provider `cj`；凭证 `apiKey: ${CJ_API_KEY_REF:secret:${shop.env}/cj/api-key}`、`openId: ${CJ_OPEN_ID_REF:secret:${shop.env}/cj/open-id}`；参数 `base-url`（缺省 `https://developers.cjdropshipping.com/api2.0/v1`）、`qps`（缺省 1，Free 等级）、`daily-points`（缺省 50000）、`sandbox`、`logistic-name`（可空，缺省取报价最便宜且满足时效的方式））；dev / staging 经 compose 指向 `http://cj-mock:12116`、`sandbox=true`。
  - `modules/supply` 一处小改（只追加，见待定 S5-1）：供应商订单 id 变更时把旧行标记为被替换。
  - 测试：包内 `CjSupplierProviderTckTest`、`CjSupplierProviderTest`、`CjStatusMappingTest`、`CjSignatureTest`、`CjSubmitFlowTest`（进程内桩 `CjStubServer`，放包的 test 目录，形态同 `RecordingHttpServer`）；app `CjSupplierFlowIntegrationTest`（`ImageFromDockerfile` 构建 cj-mock，放 `SharedContainers`）。
  - 演示脚本 `scripts/demo/platform-spi/supply_cj.py`（形态同 `supply_manual.py`）。
- **步骤**：
  1. **声明**（供应链页「CJ 适配器实现要点」）：能力 `CATALOG_SEARCH`、`STOCK_QUERY`、`FREIGHT_QUOTE`、`ORDER_LOOKUP_BY_EXTERNAL_REF`、`ORDER_BATCH_QUERY`、`ORDER_CANCEL_BEFORE_PAYMENT`、`ORDER_MAY_SPLIT`、`PARTIAL_SHIPMENT`、`CLAIM_REFUND`、`CLAIM_RESHIP`、`WALLET_BALANCE`、`SANDBOX`（连接参数 `sandbox=true` 时）；不声明 `ORDER_CANCEL_AFTER_PAYMENT`、`ADDRESS_UPDATE_AFTER_SUBMIT`、`BRING_YOUR_OWN_LABEL`、`CLAIM_RETURN`。履约模式 `DROPSHIP_TO_CONSUMER`，付款方式 `PREPAID_WALLET`；`pushTopics` = `EventTopic` 全部 7 个（PRODUCT、VARIANT、STOCK、ORDER、LOGISTIC、DISPUTE、WALLET；CJ 的 ORDERSPLIT 消息归在 ORDER 主题下解析，`webhook/set` 时包把 ORDER 展开为 CJ 的 order 与 ordersplit 两个主题）；`webhookAckDeadline` 3 秒。全部端口都提供（与声明一致，`SupplyProfileValidator` 通过）。
  2. **鉴权**：`CjAuth.token(ctx)` = `ctx.tokens().get("access", loader)`，loader 调 `authentication/getAccessToken`（apiKey），过期时间取响应 `accessTokenExpiryDate`，提前 1 天视为过期；收到鉴权类错误码时 `invalidate` 后重试一次，仍失败抛 `AUTH_FAILED`。不调 `logout`（会同时作废两种 token，影响别的副本）。refresh token 不持久化：24 小时内重复换取返回同一 token，进程重启后重新换取即可（总结论 6）。
  3. **限流与积分**（待定 W4-3）：每次外部调用前 `ctx.budget().tryAcquire(操作, 积分)`（积分按供应链页：`listV2` 50、商品 / 库存 / 运费查询 10、`uploadFile` 20、下单与订单查询 0），申请不到抛 `QUOTA_EXHAUSTED`；包内按连接的进程内令牌桶限 `qps`（不睡眠：拿不到令牌直接抛 `RATE_LIMITED` 带 `retryAfter`，由核心退避——包里不能睡眠也不能自建线程）。HTTP 429 / `1600200` → `RATE_LIMITED`（带 retryAfter）；`1600201` → `QUOTA_EXHAUSTED`。
  4. **下单 checkpoint**（供应链页「submit 的 checkpoint」）：`CjState` = `{"cp":"NEW|CREATED|IN_CART|CONFIRMED|PARENT_READY|INTERCEPTED","cjOrderId","shipmentsId","payId","payable","logisticName"}`（≤ 4 KB）。`NEW` → `createOrderV3`（`orderNumber = po_no`、`shopLogisticsType = 2`、`fromCountryCode = US`、`logisticName` 取 `quoteShipping` 选中的方式；收件人取 `PurchaseOrderRequest.shipTo`）；返回 `ORDER_CODE_EXIST` 时采用回显的订单 id 进 `CREATED`（回显订单已删除或取消见待定 S5-3）；`CREATED` → `addCart`，响应含 `interceptOrderReasons` → `NeedsAction`（`Interception` 带 CJ 原因码与 `storeAbnormal/detail` 摘要，进 `INTERCEPTED`）；`IN_CART` → `addCartConfirm`，没有 `shipmentsId` 视为拦截；`CONFIRMED` → `saveGenerateParentOrder` 取 `payId` 与应付 → `AwaitingPayment(state, ref, payable)`。每步结束都返回带新 checkpoint 的状态（一轮内可连做，核心最多 6 步，#326）。读超时 → `UNKNOWN_OUTCOME`（核心先反查，#327）。
  5. **拦截的继续与删除**：不改契约。工单处理选「重试」时核心把采购单送回提交中、带原续传状态（#340 RETRY），包看到 `cp = INTERCEPTED` 调 `storeAbnormal/resolve`（或 `proceedFromCart`，超时 ≥ 60 秒，按连接串行由运行时「包@连接」并发上限保证，见待定 S5-4）后回到 `IN_CART` 继续；选「换源 / 关闭」时核心调 `cancel`（`ORDER_CANCEL_BEFORE_PAYMENT`），包删除 CJ 订单。
  6. **付款**：`pay(ctx, ref, expected, key)`：应付超上限正常由核心在调 `pay` 之前拦下（按 `AwaitingPayment.payable` 与 `supply.po.max-overrun` 比较，开 PRICE_ABOVE_MAX 工单，#326）；包内只做二次校验——先 `getOrderDetail` 取父单应付，`应付 > expected`（受理后 CJ 改价的极少情形）时不付、抛 `INVALID_REQUEST(PRICE_CHANGED)`，核心按现有分类转 NEEDS_ACTION 并开 INVALID_REQUEST 工单（不是 PRICE_ABOVE_MAX），工单说明里带原因码；`payBalanceV2(shipmentOrderId, payId)`；余额不足码 → `PaymentOutcome.INSUFFICIENT_FUNDS`；超时 → 查订单状态（UNSHIPPED 即已付）再决定。同一 `idempotencyKey` 重复调用先查状态、已付直接返回 PAID。付款后续传返回 `Accepted(state, refs, CostBreakdown)`：成本按订单详情的商品、运费、税、其他拆分；CJ 自动追加的包装行（`isPackaging`）的金额计入 `CostBreakdown.other`，不进 `lines`（`LineCost` 必须带平台行号、没有属性字段，待定 S5-2）。
  7. **查询与反查**：`get` → `getOrderDetail`；`getBatch` → `getOrderDetailBatch`（每批 ≤ 100）；`findByExternalRef(poNo)` → `order/list?orderNumber=`（不耗积分）。状态映射按供应链页表（`CjStatusMapping` 纯函数，原始状态放 `rawStatus`）；CANCELLED / CLOSED 出现在付款后时 `rawStatus` 带 `afterPay=true`，核心已开 SUPPLIER_CANCELLED 工单（#342）。
  8. **目录、库存、运费**：`search` → `product/listV2`（固定 `countryCode=US`、`verifiedWarehouse=1`，size ≤ 100；总记录上限 6,000，超出时在结果里标 `truncated`）；`getProduct` → `product/query` + 变体接口（重量 g、尺寸 mm、`entryCode` → hsCode、`productProEnSet` 进 attributes、图片 URL 列表进 attributes 供 G1 登记）；`queryStock` → `product/stock/*`，只取 `cjInventory`；`quoteShipping` → `logistic/freightCalculate`（`startCountryCode=US`，`logisticAging` "2-5" 解析为 min / max 天，包内按 6 小时缓存）。金额一律 USD，响应里不是 USD 的抛 `INVALID_REQUEST(MODEL_INVALID)`（common-core `Money` 一期只认 USD，#315）。
  9. **轨迹、拆单、运单号替换**：`track` → `logistic/trackInfo`；运单号替换用 `getOrderTrackHistory` 找旧号，事件 `ShipmentUpdated` 带 `previousTrackingNo`（核心已支持标 REPLACED，#332）；ORDERSPLIT → `OrderSplit(original, parts)`（核心已登记拆出的供应商订单，`SupplierEventHandler#split`）。
  10. **索赔**：`claimOptions` → `disputes/disputeConfirmInfo`；`createClaim` → 证据先 `uploadFile`（20 分 / 次），再 `disputes/create`（`businessDisputeId = claim_no`、`expectType` 1 退款 / 2 补发、`refundType = 1` 退到余额）；`getClaim` → `getDisputeDetail`；`cancelClaim`、`reply` 对应接口。核心侧的提交与跟踪在 S9。
  11. **Webhook**：`verify`：`sign` 头 = HMAC-SHA256(原始字节, openId) 的标准 Base64，常量时间比较，失败抛 `AUTH_FAILED`；`dedupKey = messageId`；`parse` 按主题映射为 `SupplierEvent`（PRODUCT / VARIANT → ProductChanged / VariantChanged，STOCK → StockChanged，ORDER → OrderStatusChanged（`orderNumber` 定位、带最新 cjOrderId），ORDERSPLIT → OrderSplit，LOGISTIC → ShipmentUpdated，DISPUTE → ClaimUpdated（两种 status 格式都认），WALLET → WalletChanged，注册测试消息与未知主题 → Unrecognized）；`register` → `webhook/set`；`ackBody()` 返回 CJ 要求的 JSON。核心入口已有（`POST /webhooks/supply/cj/{connectionId}`，#334）。
  12. **health**：`setting/get`（qps 等级、剩余积分、是否沙箱）；`1600014` → `ACCOUNT_SUSPENDED`（核心冻结连接并换源，#326）；不访问外部时（凭证缺失）返回 DOWN 与原因。
  13. **cj-mock**：实现上面用到的全部接口（只认 `CJ-Access-Token`，token 24 小时内重复换取返回同一个）；订单状态在内存推进；控制端点：`POST /_mock/orders/{orderNumber}/advance`（UNPAID → UNSHIPPED·PENDING → PROCESSING → SHIPPED → DELIVERED，同沙箱 `updateStatus`，并按配置推 Webhook）、`/_mock/orders/{orderNumber}/split`、`/_mock/orders/{orderNumber}/tracking`（替换运单号）、`/_mock/orders/{orderNumber}/change-id`（模拟订单 id 变化）、`/_mock/stock/{vid}`（设库存，0 时下单返回缺货拦截）、`/_mock/faults`（下一次请求返回 429 / `1600200` / `1600201` / `1600014` / 5xx / 读超时）、`/_mock/wallet`（余额与流水，S9 用）、`/_mock/webhooks`（已推送记录）、`/_mock/requests`（只记摘要，不含收件人）。Webhook 用连接 openId 签名推到 compose 里配置的回调。
- **验收**：
  - `CjSupplierProviderTckTest`：货源 TCK 17 个用例全过、**0 跳过**（`faultSettings(Fault)` 返回指向 `CjStubServer` 的 `base-url` 与故障参数，覆盖 RATE_LIMITED、SERVER_ERROR、AUTH_FAILED、SUBMIT_UNKNOWN_AFTER_CREATE、SUBMIT_UNKNOWN_BEFORE_CREATE；`signedWebhook()` 用桩的 openId 签名）；`./mvnw -B -pl plugins/shop-plugin-supply-cj -am verify` 通过；`./mvnw -B -pl app dependency:tree | grep -i supplycj` 无结果。
  - 包单测：`CjSubmitFlowTest`（每个 checkpoint 中断后续传只调后续步骤；`ORDER_CODE_EXIST` 采用回显；拦截进 `INTERCEPTED`，RETRY 后从拦截继续）、`CjStatusMappingTest`（表格覆盖供应链页状态映射每一行）、`CjSignatureTest`（正确签名、改一个字节、换密钥）、`CjSupplierProviderTest`（错误码分类表格、积分申请失败抛 QUOTA_EXHAUSTED 且不发请求、非 USD 拒绝）。
  - `CjSupplierFlowIntegrationTest`（cj-mock 容器；登记供应商、`cj-main` 连接、虚拟仓、货源、绑定；开 `supply.enabled`、`supply.po.submit`、`supply.sync`）：
    - `catalogSearchAndImport`：`SourceCatalogApi.search` 返回 cj-mock 商品且标注是否已登记；`importFromCatalog` 后货源与变体落库、重量尺寸与成本正确（补上 #346 留给 S5 的目录端口路径）。
    - `submitPayAcceptShip`：`createForDelivery` → 提交循环四步 → 付款 → ACCEPTED，`SupplierCostIncurred` 金额等于 mock 应付；`/_mock/orders/{po}/advance` 到 SHIPPED → Webhook → 采购单 SHIPPED、`SupplierShipmentCreated` 带映射后的承运商；cj-mock 的 `/_mock/requests` 里同一 `orderNumber` 的 `createOrderV3` 只有 1 次。
    - `splitOrderCreatesTwoSupplierOrders`：拆单后 `supply_supplier_order` 两行，两包裹各自发货，全部发出后采购单 SHIPPED。
    - `trackingNumberReplaced`：替换运单号后旧运单 REPLACED、新运单再发一次 `SupplierShipmentCreated`（带 previousTrackingNo）。
    - `outOfStockRejectSwitchesSource`：库存设 0 → 拦截 / 拒单 OUT_OF_STOCK → 换到第二优先级的人工货源（S4），无第二货源时发 `PurchaseOrderFailed(OUT_OF_STOCK)`。
    - `orderIdChangeKeepsOneLiveSupplierOrder`：`change-id` 后 ORDER 消息带新 id → 旧行标记被替换（S5-1），对账只查新 id。
    - `badSignatureRejected`：错签名 401、不落收件箱；同一 `messageId` 重投只处理一次。
    - `unknownOutcomeLooksUpBeforeRetry`：`createOrderV3` 读超时 → 反查 `order/list` 找到 → 续传，不重复创单。
  - dev 核对（S6 合并后）：`python3 -u scripts/demo/platform-spi/supply_cj.py`：后台登记 CJ 供应商与连接 → 目录搜索并入库 → 绑定 → 买家下单支付 → 冷静期后交接 → cj-mock 推进到发货 → 买家订单页看到已发货与运单号；结果写 `docs/demos/platform-spi/`。
  - **待 CJ 沙箱账号到位后复演**：dev 配沙箱 key 与 openId、`sandbox=true`、回调登记到 dev 的 hooks 地址；`createOrderV3` → `sandbox/simulatePay` → `updateStatus` 逐级推进 → `updateTrackNumber`，核对状态机与事件；顺带实测 DISPUTE 的 status 格式与 ORDER 消息的 `orderStatus` 取值（供应链页「待确认 → 技术」），结果写 `docs/handoff.md`。复演前本卡记「对 cj-mock 通过」。
- **不做**：索赔提交与跟踪、余额流水与对账、水位告警（S9）；自带面单 `BRING_YOUR_OWN_LABEL`（二期）；中国仓直发（供应链页：首期只用美国仓）；1688；运行时 Redis 预算（统一计量卡）；后台 CJ 专属的积分展示（S8 的健康页显示运行时指标即可）。
- **并行与冲突**：与 X1、G1、K2、N2 并行。`plugins/pom.xml`、`compose.yaml`、`application.yml`、`deploy-dev-local.sh`、`e2e-nightly.yml` 与 X1、G3 只追加；`modules/supply` 的小改与 S6（`SupplierEventHandler` 不同方法）、S9（索赔与流水）可能同文件，后合并者变基。
- **待定**：
  - **S5-1 供应商订单 id 变化会留下重复的「活」订单。** 供应链页写「创单返回的 CJ 订单 id 不一定是最终 id，用最新 cjOrderId 覆盖」；核心 `SupplierEventHandler#orderStatus` 按 `(po_id, ext_order_id)` upsert（`uk_supply_supplier_order`），新 id 会新插一行、旧行仍是未终态，对账（#342）会继续查旧 id。推荐：包在 `OrderStatusChanged.ref.attributes` 带 `previousSupplierOrderId`；核心收到时把旧行状态置 `REPLACED`（`supply_supplier_order.status` 新取值，字符串列不改结构）、新行继承旧行的付款信息，对账只查非 REPLACED 行。改核心约 20 行，放本卡（属「每接一家新货源对核心的改动」，按供应链页「判断 SPI 是否通用」记一笔）。
  - **S5-2 供应商附加行。** `supply_purchase_order_line.is_supplier_added` 已有列，但契约没有「附加行」的表达：`LineCost(lineNo, sourceVariantId, quantity, unitCost)` 必须带平台行号、没有属性字段。推荐不改契约：包把附加行金额计入 `CostBreakdown.other`，核心受理分摊时已把运费、其他按货款比例摊到各行（#328），合计仍等于实付；`is_supplier_added` 列一期不写（附加行明细到 CJ 订单详情里查）。若以后要逐行对账，再随 S9-1 的 1.1 扩展给 `CostBreakdown` 加附加行列表（保留旧构造器）。
  - **S5-3 `ORDER_CODE_EXIST` 回显的订单已删除或取消。** 采购单从头重提（反查查无、#327）时，CJ 可能仍保留同号的已删除订单。推荐：回显订单为 CANCELLED / CLOSED 时包返回 `Rejected(OTHER, rawCode=ORDER_CODE_EXIST_CANCELLED)`，核心按拒单换源，换源单号 `<首单号>-<序号>` 自然避开（#324）；不在包内改单号。
  - **S5-4 `proceedFromCart` 要求同一账号串行。** 推荐用运行时现有的「包@连接」并发上限（#204）只对该操作分组限 1；若 R1 的并发上限不能按操作分组，就把拦截继续放到核心工单处理（单张工单单线程），包不加锁。开工时按 R1 实际能力二选一。
  - **S5-5 预发与生产必须是不同 CJ 账号**（供应链页：每个 Webhook 主题只能登记一个回调地址）。dev / staging 共用沙箱账号时只有一个环境收得到推送，另一个靠对账与拉取兜底。需要你开通：沙箱账号 1 个（dev）、预发与生产各 1 个正式账号；连续 30 天无交易会被停用（`1600014`），预发账号需要每月一笔小额交易或在告警后手动激活（S9 有 7 天无交易提醒）。

### S3c 采购单运费预询价（已完成，PR #123）

> 2026-11-20 总控派发（卡未入库前以派发消息为准，此处补录）。解决 S5 发现的 #368：核心的预期总额只算货款，CJ 应付含运费，缺省 5% 上限下每张 CJ 采购单都停在 PRICE_ABOVE_MAX；S5 的集成测试与 dev 演示把 `supply.po.max-overrun` 临时调到 5 才跑通。CJ 上线前必须在核心解决。

- **目标**：下采购单前向接入包预询运费，预期总额 = 货款 + 预询运费；付款前按「货款上限 + 运费上限」分开判定；不支持预询价的接入包按现有口径（只比货款）并记日志。
- **规格**：供应链页「采购下单」第 3 步（预检 `quoteShipping`）、第 5 步（付款前校验）；契约已有 `FREIGHT_QUOTE` 与 `QuotePort`，不新增能力。
- **改动范围**：`modules/supply`（提交循环、`domain/FreightCheck`、仓储、参数）、迁移 2 个（采购单加三列、sys_config 三个参数）、契约 javadoc（不升版本）、货源 TCK 一个用例、CJ 包（待付款视图给应付拆分、固定物流方式时报价只返回该方式）、cj-mock（`/_mock/freight`）、CJ 集成测试与 dev 演示。
- **验收**：CJ 采购单在缺省 5% 上限下不再停在 PRICE_ABOVE_MAX（集成测试）；运费超出容差仍拦截（测试）；人工供应商（不支持预询价）行为不变（现有测试全过）；接入包 TCK 通过；合并部署 dev 后 `python3 -u scripts/demo/platform-spi/supply_cj.py --fast-label`（不再临时调上限）通过，结果写进 handoff。
- **细化与差异**：platform-spi #348、#349。

### S9 索赔与资金对账（已完成，PR #153）

> **用户 2026-11-21 决定**：S9-2 不等会计，按预付账款入账（充值借 `SUPPLIER_PREPAID`、贷银行存款，已在 S9 实现；采购付款借 `DROPSHIP_COGS`、贷 `SUPPLIER_PREPAID` 在 S7，PR #153）；S9-3 CJ 索赔时限做成参数 `supply.claim.submit-within`（缺省 30 天，待 CJ 账号到位后确认），外部服务一律对 cj-mock，标「待账号到位后复演」。实现与卡的差异见 `docs/design-changes/platform-spi.md` #904–#913；契约 1.1 与 `WALLET_STATEMENT` 经用户 2026-11-22 批准后补做（#914，本卡原写法），AI1 动作 `supply.claim.submit` 同批接入（#915–#917）。

- **目标**：供应商责任的售后能向供应商提交索赔并跟踪到结果；供应商余额流水每日与采购实付、索赔退款对账，差异生成工单；余额低于水位、长期无交易时告警。
- **前置**：S5（CJ 的索赔与余额端口）、S6（索赔草稿与「待提交索赔」工单，分支上为 `AftersaleClaimListener` + `ClaimRepository.insertDraft`，以合并后为准）。入账部分依赖 S7 与会计答复（见步骤 7）。
- **规格**：供应链页「核心流程 6. 售后索赔」「7. 对账」「非功能要求 → 监控告警」（余额水位、`1600014` 封禁、连续 7 天无交易）、「领域模型」`supply_claim`、`supply_wallet_txn`；评审页 B6（索赔冲减成本）；AI 自动化页地图「向供应商提交索赔」（L1 → L2，护栏：证据齐全、金额不超过采购成本）。
- **改动范围**：
  - `spi/shop-spi-supply` 契约 1.0 → 1.1（兼容扩展，S9-1；2026-11-22 用户批准后完成，#914）：`PaymentPort` 加 `default WalletStatement statement(CallContext ctx, Instant from, Instant to, String cursor)`（缺省抛 UNSUPPORTED）；新 record `WalletStatement(List<WalletTxn> txns, String nextCursor)`、`WalletTxn(extTxnId, type, Money amount, Money balanceAfter, Instant eventTime, String refOrder, String refClaim)`、枚举 `WalletTxnType { RECHARGE, ORDER_PAYMENT, REFUND, CLAIM_REFUND, ADJUSTMENT, OTHER }`；`SupplierCapability` 加 `WALLET_STATEMENT`；`SupplierProviderTck` 加两个用例（声明了就能分页取完、同一 extTxnId 稳定）；`plugin-supply-memory` 与 S5 的 CJ 包实现（CJ：`wallet/billingHistory`）。
  - `modules/supply`：`api/SupplyClaimApi`（`list`、`get`、`submit(claimNo, ClaimSubmitCommand)`、`cancel`、`reply`）、`api/SupplyFinanceApi`（`walletOverview()`、`reconDiffs(filter)`、`resolveDiff`）；`application/ClaimSubmitter`、`application/ClaimTracker`、`application/WalletStatementSync`、`application/WalletReconciler`、`application/WalletWatermark`、`application/SupplyTodoCounts`（实现 `com.yuanyuan.common.todo.TodoCountApi`）；`SupplierEventHandler` 的 ClaimUpdated / WalletChanged 两个分支（现在只记录并返回 `"claim (S9)"` / `"wallet (S9)"`）。
  - 迁移：`V<领号>__supply__claim_wallet_recon.sql`（`supply_claim` 加 `submitted_at`、`deadline_at`、`ext_status`、`last_synced_at`、`evidence JSON`；新表 `supply_recon_diff`；`supply_wallet_snapshot`）；`V<领号>__config__supply_claim_wallet_flags.sql`；`V<领号>__user__supply_finance_permissions.sql`。
  - 事件：`events/.../supply/SupplierClaimSettled`（已有，S9 发布）、新 `SupplierWalletToppedUp`（充值到账，给 S7 入账）。
  - `web/web-admin`：`supply/SupplyClaimAdminController`（`/api/admin/v1/supply/claims`）、`supply/SupplyFinanceAdminController`（`/api/admin/v1/supply/finance`）；admin-web `pages/supply/ClaimsPage.tsx`、`WalletReconPage.tsx`（「供应链」菜单组）；`web/web-admin/.../dashboard/TodoCatalog` 登记 `SUPPLY_CLAIM_PENDING`、`SUPPLY_RECON_DIFF`、`SUPPLY_WALLET_LOW`（分组「供应链」）。
  - 指标与告警：`shop.supply.wallet.available{connection}`、`shop.supply.wallet.days_left{connection}`、`shop.supply.recon.open_diffs`（gauge）；`deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml` 加 `shop-supply-wallet-low`、`shop-supply-recon-diff`（参照 `shop-reconcile-diff`）；`docs/runbook/alerting.md` 补两节。
  - 测试：`app/src/test/java/com/yuanyuan/SupplyClaimIntegrationTest.java`、`SupplyWalletReconcileIntegrationTest.java`；supply 单测 `WalletReconcilerTest`、`ClaimDeadlineTest`。
- **步骤**：
  1. **索赔提交**（供应链页 6 第 3–4 步）：S6 写的 DRAFT 索赔在后台「索赔」页列出（带售后单号、原因、订单行、建议类型 REFUND / RESHIP、可赔上限）。`SupplyClaimApi.submit(claimNo, cmd)`：`cmd` 含类型、行、说明、证据（售后单上的买家图片，经 `AftersaleQueryApi.find` 取对象存储 key，开工时确认字段；转成 `ObjectStorage.presignGet` 的 24 小时链接给包，CJ 包再 `uploadFile`）；先 `claimOptions` 取可赔金额与原因码，请求金额 ≤ min(可赔金额, 该行采购实付)（AI 自动化页护栏「金额不超过采购成本」），超出 `SUP_CLAIM_AMOUNT_EXCEEDS`；事务外经运行时 `createClaim`（`claimNo` 幂等，结果未知时 `getClaim` 反查），写回 `ext_claim_id`、`status = SUBMITTED`、`submitted_at`；没有索赔端口的供应商（人工）`SUP_CLAIM_UNSUPPORTED`，页面改为「线下索赔」登记结果。S9 只提供人工提交；AI 准备的提交（L1）由 AI1 登记动作 `supply.claim.submit` 包装本接口。
  2. **时限提醒**：`deadline_at` = 售后完成时间 + sys_config `supply.claim.submit-within`（缺省 `P30D`，CJ 实际时限待登录确认，待定 S9-3）；worker `supply.claim-deadline`（每天洛杉矶 05:10）对 DRAFT 且距截止不足 5 天的开工单 `CLAIM_DEADLINE`（同一索赔一张）。
  3. **跟踪**：ClaimUpdated（Webhook）与 worker `supply.claim-sync`（每 6 小时，未终态且 `last_synced_at` 超过 6 小时的 `getClaim`）更新 `status`、`ext_status`；终态 APPROVED / COMPLETED → `settled_amount`（退款金额，补发为 0）→ 发 `SupplierClaimSettled`（`settlementType` = REFUND_TO_BALANCE / RESHIP / REJECTED；REJECTED 也发，金额 0，便于账本与报表闭环）；REJECTED 开工单 `CLAIM_REJECTED`（运营决定是否 `reply` 申诉）。状态只能前进（SUBMITTED → PROCESSING → APPROVED / REJECTED → COMPLETED），乱序消息按 `ext` 时间丢弃旧的。
  4. **余额流水同步**（供应链页 7「资金」）：worker `supply.wallet-statement`（每天洛杉矶 04:20，补拉前 3 天）对声明 `WALLET_STATEMENT` 的连接分页拉流水，按 `(connection_id, ext_txn_id)` upsert `supply_wallet_txn`（同一流水后到的覆盖、取更新的 `event_time`）；RECHARGE 新行发 `SupplierWalletToppedUp`。WalletChanged（只带余额，S5 契约）只写 `supply_wallet_snapshot`（连接、可用、冻结、观测时间）并刷新 gauge，不当作流水。
  5. **对账**（`WalletReconciler.reconcile(connection, 业务日)`，在步骤 4 之后同一任务执行）：①每张当日受理的采购单：`actual_total` 应等于 `ref_order` 指向它（po_no 或其供应商订单 id）的 ORDER_PAYMENT 流水合计；②每笔已结的 REFUND 索赔：`settled_amount` 应等于 CLAIM_REFUND 流水；③流水里有、本地没有对应采购单或索赔的（如在 CJ 后台手工下的单）。差异写 `supply_recon_diff`（`diff_type` = PO_UNPAID / AMOUNT_MISMATCH / CLAIM_UNREFUNDED / WALLET_ONLY；`status` 照 payment `reconcile_diff`：跨日时点差先 `PENDING_NEXT_DAY`，次日复核仍不平转 `OPEN` 并开工单 `RECON_DIFF`）；运营在「资金对账」页标记已解决或忽略（必填说明，审计）。
  6. **水位与无交易告警**：worker `supply.wallet-watermark`（每小时第 41 分）：余额取最新快照或 `balance()`；水位 = 近 7 天日均采购实付 × sys_config `supply.wallet.low-days`（缺省 3，供应链页「< 3 天平均采购额」）；低于水位开工单 `WALLET_LOW`（同连接一张，恢复后自动关闭）并置 gauge；近 sys_config `supply.wallet.idle-alert-days`（缺省 7）天无 ORDER_PAYMENT 开工单 `WALLET_IDLE`（提醒 30 天封禁）。
  7. **入账**：本卡只发事件（`SupplierClaimSettled`、`SupplierWalletToppedUp`），不写账本。S7 合并后由 settlement 订阅（S7 卡步骤 3 已写索赔冲减；充值入账「预付账款」加在 S7 的答复后部分，见待定 S9-2）。
  8. **待办**：`SupplyTodoCounts` 统计 DRAFT 索赔、OPEN 差异、WALLET_LOW 工单，进工作台待办「供应链」分组（#773 的分组方式）。
  9. **开关**（均 0）：`supply.claims`（提交、跟踪、时限任务）、`supply.wallet-recon`（流水同步、对账、水位）；sys_config：`supply.claim.submit-within` P30D、`supply.wallet.low-days` 3、`supply.wallet.idle-alert-days` 7。
  10. **权限**：新 `Permissions.SUPPLY_FINANCE = "supply:finance"`（资金对账页、解决差异）；索赔提交用 `supply:operate`；财务预置角色（id 5）给 `supply:finance` 与只读，自营运营（id 2）给 `supply:operate`。
- **验收**：
  - `SupplyClaimIntegrationTest`（内存供应商加索赔端口、或 cj-mock）：
    - `draftSubmittedAndSettled`：S6 写的 DRAFT → `submit` → SUBMITTED（`createClaim` 只调一次，重复 submit 返回同一视图）→ 模拟 ClaimUpdated APPROVED 退款 12.30 → `settled_amount = 12.30`、发一次 `SupplierClaimSettled(REFUND_TO_BALANCE)`；重复消息不重复发事件。
    - `amountCappedByPurchaseCost`：请求金额大于该行采购实付 → `SUP_CLAIM_AMOUNT_EXCEEDS`，不调包。
    - `deadlineTicketOpenedOnce`：推进时钟到截止前 4 天跑两次任务 → 一张 `CLAIM_DEADLINE` 工单。
    - `manualSupplierClaimIsOffline`：人工供应商 `submit` → `SUP_CLAIM_UNSUPPORTED`，线下登记结果后照样发 `SupplierClaimSettled`。
  - `SupplyWalletReconcileIntegrationTest`：
    - `diffCreatesTicket`（主计划验收）：造一笔采购单实付 30.00、流水扣款 29.00 → 当日 `PENDING_NEXT_DAY`，次日复核 → `OPEN` 差异一条（AMOUNT_MISMATCH）+ 工单 `RECON_DIFF`，`SupplyTodoCounts` 计 1。
    - `walletOnlyTxnFlagged`：流水里有本地不存在的订单扣款 → WALLET_ONLY 差异。
    - `lowBalanceAlerts`（主计划验收）：近 7 天日均采购 100、余额 250（< 3 天）→ 工单 `WALLET_LOW` 一张、gauge `days_left = 2.5`；充值流水后余额 500 → 工单自动关闭。
    - `statementIdempotent`：同一天流水拉两次，`supply_wallet_txn` 行数不变；同一 extTxnId 新 `event_time` 覆盖。
  - TCK：`InMemorySupplierProviderTckTest`、`CjSupplierProviderTckTest` 含两个新用例且通过；`SupplySpecTest` 更新。
  - Grafana 规则：`scripts/test_check_alert_rules.py` 通过；前端 `ClaimsPage.test.tsx`、`WalletReconPage.test.tsx`、`menu.test.tsx`（财务可见资金对账、客服不可见）。
  - dev 核对：cj-mock `/_mock/wallet` 造一笔不一致流水 → 手动执行 `supply.wallet-statement` → 后台「资金对账」看到差异、工作台待办 +1；结果写 `docs/handoff.md`。**待 CJ 沙箱账号到位后复演**索赔创建与 `wallet/billingHistory` 字段（字段名以沙箱实际报文为准）。
- **不做**：账本凭证（S7）；索赔自动提交（AI1 动作 `supply.claim.submit`，L1 起步）；转售证书与税务关联（会计）；多币种流水。
- **并行与冲突**：与 X2、G2 并行。`spi/shop-spi-supply` 与 S5 同改（S5 先合并，S9 变基后加 1.1 的扩展；若 S9 先开工，契约扩展单独先合一个小 PR）；`SupplierEventHandler.java` 与 S5（S5-1）、S6 同文件不同分支；`Permissions.java`、`PresetRoles.java`、`menu.tsx`、`TodoCatalog`、Grafana 规则文件只追加。
- **待定**：
  - **S9-1 余额流水需要扩契约。** `WalletChanged` 只带余额（无流水号与金额），`PaymentPort` 只有 `pay` 与 `balance`，按流水对账拿不到数据。推荐契约兼容扩展 1.1（默认方法 + 新能力枚举 + TCK 两个用例），已有包不改也能过 TCK；备选是把流水塞进 `WalletChanged` 的属性，只靠 Webhook（CJ 钱包消息可能乱序且不重发），不推荐。
  - **S9-2 CJ 预充值的入账**（会计答复前不做）。推荐 S7 的答复后部分加「充值：借 `SUPPLIER_PREPAID`、贷银行存款」，由 `SupplierWalletToppedUp` 触发；采购付款「借 `DROPSHIP_COGS`、贷 `SUPPLIER_PREPAID`」已在 S7 卡里。需要会计确认（主计划「需要你处理的事项 → 会计」）。
  - **S9-3 CJ 索赔时限与证据要求**需要登录 CJ 政策页确认（供应链页「待确认」），确认前按 30 天提醒。主流做法参照：Amazon A-to-z 买家 90 天内、淘宝售后 15 天内——推荐运营侧以「售后完成后 7 天内提交」为作业标准，系统 30 天兜底提醒。

---

## 泳道 X：智能选品

### X1 热度来源 SPI、四个来源与 selection 骨架（已完成，PR #106）

- **目标**：热度来源成为一项商业能力：契约 + TCK + 四个来源（YouTube、网页搜索、站内、人工导入），selection 模块按后台配置每天采集信号落库；某个来源不可用时其余来源照常采集。
- **前置**：N1（已合并，AI 网关）、K1（已合并，analytics）。网页搜索来源另依赖待定 X1-1 的 AI 契约扩展（可放在本卡）。
- **规格**：选品页「热度信号来源」「热度来源 SPI」（契约代码、端口用法表、合规等级调度规则、来源权重、注册与契约测试、未来来源表）、「模块、SPI 与数据表」（`sel_source_config`、`sel_signal`）、「成本、合规与风险」（数据来源条款）；评审页 A5（站内来源的三类回流信号）；SPI 规范页能力清单「热度来源 `shop-spi-trend`」。
- **改动范围**：
  - 新契约 `spi/shop-spi-trend`（包 `com.yuanyuan.spi.trend`）：`TrendSourceProvider`、`TrendSourceProfile`、四个端口、`TrendSignal`、`ProductHint`、`Evidence`、`DiscoverQuery`、`VerifyQuery`、`InboundPayload`、`TimeSeries`、`Window`、`QuotaModel`、`Page`，枚举 `SourceCapability`、`SignalKind`、`MetricType`、`ComplianceClass`；`TrendProfileValidator`（同 `SupplyProfileValidator`）；根 pom 模块与 dependencyManagement；`ContractDependencyRulesTest` 参数表加一项。
  - TCK `spi/shop-spi-tck` 的 `com.yuanyuan.spi.tck.trend.TrendSourceProviderTck`；测试包 `spi/test-plugins/plugin-trend-memory`（code `test-trend-memory`，同 `plugin-supply-memory` 的做法）。
  - 新接入包 `plugins/shop-plugin-trend-youtube`（code `trend-youtube`，提供方 `youtube`，包 `com.yuanyuan.plugin.trendyoutube`）。
  - 新模块 `modules/selection`（artifactId `selection`，包 `com.yuanyuan.selection`，Modulith id `selection`，本卡 `allowedDependencies = {"config :: api", "agent :: api", "analytics :: api", "search :: api"}`）；根 `pom.xml`、`app/pom.xml`、`ArchitectureRules.MODULE_PACKAGES`、`ModularityTest`、`modules/selection/CLAUDE.md`。平台默认提供方 `application/sources/InternalTrendSource`（code `internal`）、`ManualTrendSource`（code `manual`）、`WebSearchTrendSource`（code `websearch`，待定 X1-1），实现 `TrendSourceProvider` 并登记为平台默认（R3 / M4 的做法）。
  - 采集：`application/SignalCollector`、`application/SourceConfigService`、`api/TrendSourceAdminApi`、`api/SignalImportApi`；任务 `selection.signal-collect`。
  - 迁移：`V<领号>__selection__sources_signals.sql`（`sel_source_config`、`sel_signal`、`sel_collect_run`）；`V<领号>__config__selection_flags.sql`；`db/table-owners.yml` 新 `selection:` 段。
  - 只读追加：`modules/analytics` 新 `api/ProductTrafficApi`（待定 X1-3）；`modules/search` 的 `SearchApi` 加 `queryStats(from, to, limit)`（复用 `search_query_stat`，现在只有后台的 `SearchOpsAdminApi.queryReport`）。
  - 本地模拟服务 `deploy/docker/trend-mock/`（YouTube Data API v3 的 `search.list`、`videos.list` 子集，端口 12117）；claude-mock 加服务端工具 web_search 的模拟（X1-1）。
  - `web/web-admin`：`selection/TrendSourceAdminController`（`/api/admin/v1/selection/sources`、`/api/admin/v1/selection/signals/import`）；admin-web `pages/selection/TrendSourcesPage.tsx`（菜单组新建「智能选品」，见 X3）。
  - 测试：`TrendSourceProviderTck` 的各实现 `*TckTest`；`modules/selection/src/test/.../SignalCollectorTest`；app `SelectionSignalIntegrationTest`。
- **步骤**：
  1. 契约照选品页代码落地，补齐页面没定义的类型（`Page<T>(items, nextCursor)`、`Window(from, to)`、`QuotaModel(unitsPerCall, dailyUnits)`、`Evidence(url, title, publisher, excerpt)`、`ProductHint(title, imageUrl, observedPrice, url)`）；`Optional` 只用于页面写了的字段；错误用 `SpiException.Kind`。`TrendSignal.dedupKey` 在同一来源内稳定；`toString` 不输出摘录全文。
  2. TCK（选品页「注册与契约测试」）：`dedupKey` 稳定（同输入两次相同）、分页能结束（≤ 声明的上限页数）、每次外部调用前都 `budget().tryAcquire`（用计数型 `CallBudget` 替身断言）、`metricType` 在声明范围内、证据链接可解析为 https URI、不含个人信息（邮箱、电话正则）、`InboundPort.parse` 幂等、429 / 5xx / 401 分类、能力与端口一致（`ContractSpec`：DISCOVER ↔ discover、VERIFY ↔ verify、TIME_SERIES ↔ series、INBOUND ↔ inbound，PRODUCT_HINTS 不对应端口）。
  3. YouTube 包：`verify`（`search.list`，`q` = 关键词、`regionCode=US`、`publishedAfter` = 近 28 天、`type=video`，100 单位 / 次）+ `videos.list`（播放数，1 单位 / 次）→ VIDEO / VIEWS、COUNT；`series`：按周窗口统计视频数与播放增长；`QuotaModel` 按 YouTube 单位声明，每次调用 `tryAcquire`；凭证 `apiKey`（`secret:${shop.env}/youtube/api-key`），连接 `youtube-main`，`base-url` 缺省 `https://www.googleapis.com/youtube/v3`、dev 指 trend-mock；合规 `OFFICIAL_API`，保留期 30 天（YouTube API 条款对存储数据有期限，`attributionRequired = true`）。
  4. 网页搜索来源（X1-1 按推荐）：`discover` 经 `AiCompletionApi.complete`（角色 `selector`、技能 `trend.discover`、提示词 `trend-discover/v1`、模型 LIGHT、服务端工具 web_search，结构化输出 `{items: [{subject, kind, evidence[], productHint?}]}`），按 `selection.websearch.queries`（sys_config，礼品指南、榜单类检索式列表）每天跑；`verify` 对候选关键词搜一次统计提及数（MENTIONS）。AI 不可用或超预算时本来源当天失败，不影响其他来源（步骤 6）。
  5. 站内来源：`discover` = 近 7 天站内搜索词（`SearchApi.queryStats`，无结果词加权）+ 按商品的归因订单与短链点击（`ProductTrafficApi`）+ 问卷自报来源分布（`TrafficReportApi.selfReported`，只作品类层面的弱信号）；`series` = 同一词的日序列。帖子互动（评审页 A5 第一类）在 G4 合并后由本来源追加读取 growth 的帖子效果 api（X4 一并接入，见 X4 步骤 1）。
  6. 人工来源：`InboundPort.parse`（关键词、链接、备注；CSV 每行一条）；后台导入页与 `SignalImportApi.importSignals(operatorId, rows)`（按 `dedupKey = sha256(关键词|链接)` 幂等）；合规 `OPERATOR_IMPORT`，不参与定时调度。开放接口与 MCP 入口放后（待定 X1-4）。
  7. 采集任务 `selection.signal-collect`（worker，每天洛杉矶 03:10；`JobCatalog.MANUAL_ALLOWED`）：对 `sel_source_config.enabled = 1` 且合规允许生产调度的来源（`LICENSED_VENDOR` 须合同未过期）逐个调 `discover` 分页到游标为空或预算用完；**每个来源独立 try / catch 与独立事务**，失败写 `sel_collect_run`（来源、状态、条数、错误分类）并继续下一个；当天结果按 `(source_code, dedup_key)` 唯一落 `sel_signal`（`strength` 留空，归一由 X2 做）；`sel_signal` 保留 90 天（同任务末尾清理），带来源保留期更短的按来源期限清理。
  8. 来源配置：`sel_source_config`（选品页字段 + `last_run_at`、`last_error`）；`TrendSourceAdminApi`：列出已装配提供方（经运行时取 `profile()`）与配置、启停（启用时合规确认；`LICENSED_VENDOR` 必填合同号与到期日，到期前 30 天开待办、到期自动停用）、权重（默认 1.0）。
  9. 开关（0）：`selection.enabled`（总开关，任务跳过、后台只读）、`selection.source.websearch`；sys_config：`selection.websearch.queries`、`selection.signal.retention-days` 90。
  10. 权限：`Permissions.SELECTION_READ = "selection:read"`、`SELECTION_MANAGE = "selection:manage"`（来源配置、导入、决策）；自营运营（id 2）两项都给（迁移 `V<领号>__user__selection_permissions.sql`）。
- **验收**：
  - 各实现通过 TCK：`YoutubeTrendSourceTckTest`、`InMemoryTrendSourceTckTest`、selection 里三个平台默认提供方各一个 `*TckTest`（平台默认提供方没有包产物，只跑 TCK 的行为用例部分；`PackageTck` 的产物检查不适用，开工时给 TCK 加一个不读产物目录的入口）；`./mvnw -B -pl app dependency:tree | grep -i trendyoutube` 无结果。
  - `SelectionSignalIntegrationTest`（trend-mock 容器 + claude-mock 录制）：
    - `oneSourceDownOthersContinue`（主计划验收）：trend-mock 返回 503 → 当天 `sel_collect_run` 里 youtube 为 FAILED（RETRYABLE），websearch、internal 为 SUCCEEDED 且 `sel_signal` 有行。
    - `rerunSameDayIsIdempotent`：同一天跑两次，`sel_signal` 行数不变。
    - `licensedVendorExpiredIsSkipped`：合同到期日已过的 `LICENSED_VENDOR` 来源不调度、自动停用。
    - `manualImportDedup`：同一 CSV 导入两次只入一次；人工来源不被定时任务调用。
    - `budgetExhaustedStopsSource`：AI 网关返回 `AGT_AI_BUDGET_EXHAUSTED` → websearch 失败，其余照常。
  - `SignalCollectorTest`（单测，来源失败分类、分页上限）；前端 `TrendSourcesPage.test.tsx`。
  - **待账号到位后复演**：YouTube Data API 项目 key 到位后 dev 跑一次采集，核对配额消耗与数据；Claude key 到位后 websearch 跑一次。复演前记「对模拟服务通过」。
- **不做**：归一聚类、打分（X2）；Google Trends、Pinterest Trends、TikTok 数据服务商（权限获批后各自一张卡）；Agent-Reach（运营本机工具，不入系统）；来源可信度自动调权（选品页：一期只展示）。
- **并行与冲突**：与 S5、G1 并行。根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`、`ModularityTest`、`compose.yaml`、`Permissions.java` 只追加；`modules/analytics` 与 K2 同模块（K2 改 `application/`，本卡只加 api 与一个查询类，后合并者变基）；`spi/shop-spi-ai` 与 claude-mock 的改动（X1-1）与 N2、N3 无交集。
- **待定**：
  - **X1-1 网页搜索的 AI 调用路径。** 选品页把网页搜索列为一个来源接入包，又要求 AI 调用统一经 `shop-agent` 的预算与审计；接入包拿不到 `AiCompletionApi`，自己调 Claude 就绕开了网关。且 `shop-spi-ai` 现在没有服务端工具。推荐：`shop-spi-ai` 1.1 给 `CompletionRequest` 加可选 `List<ServerTool> serverTools`（`WEB_SEARCH`、`WEB_FETCH`，带最大次数）与 `CompletionResult.citations`，`AiCapability` 加 `SERVER_TOOLS`，Claude 包映射到官方 web_search / web_fetch 工具，网关把搜索次数按 sys_config `agent.ai.price.web-search`（每千次 10 美元）计费；网页搜索来源做成 selection 的平台默认提供方。改动 N 泳道的契约与包，需总控同意由本卡执行（或拆一个小 PR 先合）。
  - **X1-2 站内与人工来源不是接入包。** 见总结论 1；选品页「模块、SPI 与数据表」表与「热度来源 SPI → 未来来源」表的「一期 `-internal` / `-manual` 包」改为「selection 内的平台默认提供方」。
  - **X1-3 analytics 没有按商品的数据。** 触点只记 `landingType`、不带商品 id；归因表按订单。推荐 analytics 新增 `ProductTrafficApi.byProduct(from, to)`：订单维度用 `ana_order_attribution` × 订单行（analytics 在 `OrderPaid` 监听时已经读交易，归因时把子单的 offer 列表快照进新表 `ana_order_offer`，K1 的 9301 不可改，新迁移）；点击维度用短链目标地址里的商品 id（`/p/{slug}-{familyId}`）。详情页访问量要靠 K2（PostHog），K2 未合并时该列为空。改的是 K 泳道模块，需与 K2 错开合并。
  - **X1-4 人工导入的开放接口。** 选品页写「web-open / MCP 接收」。推荐一期只做后台表单与 CSV，开放接口与 MCP 等运营真有自动化导入需求再加（改 web-open 与发品协议的 MCP 清单，属现有模块）。

### X2 流水线与综合分（已完成，PR #111）

- **目标**：每天凌晨自动产出当日推荐列表：信号归一聚类成趋势主题 → 匹配货源 → 代码测算成本与毛利 → 硬过滤 + 六维加权打分 → 前 N 名生成 AI 分析报告；同一输入重复运行结果一致。
- **前置**：X1、S5（目录与运费端口；内存与人工供应商都没有目录端口）。
- **规格**：选品页「架构与流程」第 1–5 步、「综合分模型」（硬过滤、六维权重、置信系数、可解释、可调、`score_version`）、「AI 分析（Claude API）」（三处场景、`ProductAnalysis` 输出契约、利润不让 AI 算、可靠性与安全、省钱、降级）、「热度来源 SPI → 核心如何使用这些端口」第 ④ 步、「模块、SPI 与数据表」（`sel_topic`、`sel_topic_signal`、`sel_candidate`、`sel_score`、`sel_ai_run`）；评审页 A10（时间口径）、A11（feed 必填项校验）。
- **改动范围**：
  - `modules/selection`：`domain/SignalNormalizer`（按来源近 30 天分位数归一）、`domain/LandedCost`、`domain/HardFilters`、`domain/ScoreModel`、`domain/Confidence`、`domain/ScoreWeights`（读 sys_config，生成 `score_version`）；`application/PipelineRunner`（步骤编排与断点）、`application/TopicClusterer`（Haiku 批量）、`application/SourceMatcher`、`application/CandidateScorer`、`application/AnalysisReporter`、`application/BatchResultListener`（订阅 `events.agent.AiBatchCompleted`）；`api/SelectionQueryApi`（当日列表、详情）；`allowedDependencies` 加 `"supply :: api"`、`"product :: api"`（类目树、品牌与合规词库）。
  - 提示词：`prompts/selection-cluster/v1.md`、`selection-rerank/v1.md`、`selection-brand-screen/v1.md`、`selection-analysis/v1.md`（`__agent__` 迁移登记）。
  - 迁移：`V<领号>__selection__pipeline.sql`（`sel_topic`、`sel_topic_signal`、`sel_candidate`、`sel_score`、`sel_ai_run`、`sel_pipeline_run`）；`V<领号>__config__selection_pipeline_params.sql`；`V<领号>__agent__selection_prompts.sql`。
  - 只读追加：`modules/supply` 新 `api/SourceQuoteApi.quote(supplierId, extVariantId, QuoteDestination)`（经运行时 `QuotePort`，包内已缓存 6 小时；待定 X2-1）。
  - 测试：`modules/selection/src/test/.../domain/LandedCostTest`、`HardFiltersTest`、`ScoreModelTest`、`SignalNormalizerTest`；app `SelectionPipelineIntegrationTest`。
- **步骤**：
  1. **编排**：`selection.pipeline`（worker，每天洛杉矶 04:30，在采集之后；`MANUAL_ALLOWED`）按业务日一行 `sel_pipeline_run`（步骤、状态、开始结束、计数），每步完成写断点，重跑从未完成的步骤继续；归一聚类走批量接口（异步），批次完成事件 `AiBatchCompleted(purpose = selection.cluster)` 到达后继续第 3 步（超过 6 小时未完成则同步逐条兜底）。
  2. **归一聚类**（第 2 步）：`SignalNormalizer` 把每条信号按其来源近 30 天同 `metricType` 的分位数映射到 0–1 写回 `sel_signal.strength`（纯函数，表格单测）；Haiku 批量（`modelTier = LIGHT`，`selection-cluster`，输入为信号的 subject、证据标题、类目提示，**不含任何个人信息**）输出主题名、平台类目 id（类目树 `CatalogAdminApi.getCategoryTree()` 的叶子 id 列表作为输入枚举）、3–5 个英文搜索词、样例描述；同名主题合并到已有 `sel_topic`（`last_seen` 更新），被驳回 30 天内的主题（`SUPPRESSED`）不再进候选。
  3. **货源匹配**（第 3 步）：每个主题的搜索词调 `SourceCatalogApi.search`（CJ 美国仓 + 已验证库存，每主题前 20 个）；Haiku 按样例描述重排（`selection-rerank`），留前 3 个为候选写 `sel_candidate`；目录不可用（`SUP_CATALOG_UNAVAILABLE`）时该主题标「货源暂不可用」，不阻塞其他主题。
  4. **测算**（第 4 步，全部由代码完成）：对每个候选的首选变体调 `SourceQuoteApi.quote`（目的地取 sys_config `selection.quote.reference-zip` 缺省加州 90001 的州与邮编前 3 位）；`LandedCost` = 货源价 + 运费 + 支付手续费（`selection.cost.payment-fee-rate` 0.029 + `selection.cost.payment-fee-fixed` 0.30，待定 X2-2）+ 退货损耗预留（`selection.cost.return-reserve-rate` 0.05）+ 获客成本假设（`selection.cost.cac` 3.00）；建议价底线 = 使毛利率达到 `selection.margin.floor`（0.30）的最低价，向上取整到 .99；毛利额与毛利率按建议价计算。所有金额用 `Money`，单测覆盖每个成本项（主计划验收）。
  5. **硬过滤**（选品页五条，命中即淘汰并记原因 `filter_result`）：类目在禁售或需认证范围（`selection.blocked-category-ids` + 发品现有 `RestrictedType`）；第三方品牌或知名 IP（品牌词：`brand` 表 + 合规规则集里 `kind = BRAND_IP` 的词（G1 新增规则类型，G1 未合并时只用 `brand` 表）+ Haiku 初筛 `selection-brand-screen`，宁严勿松：AI 判「可能」即淘汰）；毛利率 < 底线；美国仓已验证库存 < `selection.stock.min`（50）或运费试算没有满足 `selection.delivery.max-days`（平台承诺时效，缺省 8）的方式；重量或尺寸超平台包邮上限（`selection.parcel.max-weight-g`、`.max-dims-mm`）；feed 必填项缺失（评审页 A11：标题、主图、价格，缺品牌时提示按无标识申报，不淘汰）。
  6. **打分**（`ScoreModel` 纯函数）：六维（需求热度 20、增长与持续性 15、利润空间 25、供应可靠性 15、竞争与价格位置 15、契合度与风险 10）各 0–100，加权和 × 置信系数（1 个来源 0.7、2 个 0.85、≥ 3 个 1.0；来源数 = 第 4 步 `verify` 后有佐证的不同来源）；竞争与价格位置在 AI 报告前用「无数据」中性分 50，报告给出竞品价格区间后重算一次（只此一处用 AI 输出，且只用其中带来源的价格数字）；权重来自 sys_config `selection.score.weights`（JSON），内容哈希即 `score_version`，历史分数不重算；`dimensions JSON` 存每维分数与依据文字（「文章提及 12 次，来源 3 个」）。
  7. **AI 分析报告**（第 5 步）：综合分前 `selection.report.top-n`（30）名，同一候选 7 天内有报告则只更新数字不重做；`AnalysisReporter` 调 `AiCompletionApi.complete`（角色 `selector`、技能 `selection.analysis`、模型 STANDARD、服务端工具 web_search（X1-1）、结构化输出 = 选品页 `ProductAnalysis` 的 JSON Schema）；校验（AI 自动化页「双重校验」）：外部事实无 citation 的标「未验证」；报告里的建议价由代码对推荐价与区间上下沿各算一遍毛利放在旁边；输出存 `sel_ai_run`（`output JSON`、`citations JSON`、`ai_call_id` 关联 `agt_ai_call`）。AI 失败、超预算或开关关闭：列表照常，标「AI 报告未生成」（资源 key）。
  8. **可重复**：流水线所有排序都有确定的次级键（分数相同按候选 id）；AI 输出用桩时固定；同一业务日同一输入重跑，`sel_candidate`、`sel_score` 结果一致（主计划验收）。
  9. 开关（0）：`selection.pipeline`、`selection.ai-report`；sys_config 见上文各键（迁移一次写入）。
- **验收**：
  - 单测：`LandedCostTest`（每个成本项单独为 0 / 非 0 的表格，尾数与 .99 取整）、`HardFiltersTest`（五条各一例 + 通过例，原因码稳定）、`ScoreModelTest`（权重和 = 1、置信系数三档、`score_version` 随权重变化）、`SignalNormalizerTest`（分位数边界、来源只有 1 条时）。
  - `SelectionPipelineIntegrationTest`（cj-mock 或内存供应商加目录端口的测试替身 + claude-mock 录制）：
    - `filteredCandidatesNotRecommended`（主计划验收）：造一个命中品牌词、一个毛利不足、一个库存不足的候选 → 都不在 `SelectionQueryApi.today()` 里，`filter_result` 各有原因。
    - `samePipelineInputIsReproducible`（主计划验收）：固定信号与货源、AI 用桩，同一业务日跑两次（第二次先清空当日结果）→ 候选集合、分数、排序完全相同。
    - `aiDownListStillProduced`：claude-mock 返回 503 → 当日列表有综合分与测算，报告字段为空并标「未生成」。
    - `catalogDownSkipsTopicOnly`：目录不可用 → 该主题标记，其他主题照常。
    - `rejectedTopicSuppressed30Days`：主题被驳回后 30 天内不进候选（与 X3 的驳回一起测，本卡先用直接写 SUPPRESSED 的方式）。
  - 运行耗时：200 条信号、30 个主题在测试环境 2 分钟内完成（批量用桩直接完成）。
- **不做**：后台列表与详情页、决策与上架（X3）；复盘（X4）；每周商品组合回顾（选品页「可选 Opus」，以后）；自动调权。
- **并行与冲突**：与 S9、G2 并行。`modules/supply/.../api` 只追加 `SourceQuoteApi`（与 S9 的 api 不同文件）；`modules/selection` 只 X 泳道改。
- **待定**：
  - **X2-1 运费试算没有对外入口。** `QuotePort.quoteShipping` 只在契约里，supply 的 api 没有暴露。推荐 supply 新增只读 `SourceQuoteApi`（经运行时 `byCode(供应商 provider).connection(首个启用连接)`，限流与额度错误转 `SUP_QUOTE_UNAVAILABLE`），属改 supply 现有模块，只追加。
  - **X2-2 支付手续费率不在配置里。** 现在手续费来自支付事件的实际金额，sys_config 没有费率。推荐 selection 自己的参数 `selection.cost.payment-fee-rate` / `-fixed`（Stripe 美国卡标准费率 2.9% + 0.30），不新增平台级费率配置。
  - **X2-3 模型档位。** 选品页成本按 Sonnet 估算，N1 的 STANDARD 档配置为 `claude-opus-5-5`（#511，单价约为 Sonnet 的 2 倍）。推荐不加第三档：单品分析用 STANDARD，批量用 LIGHT，选品角色子预算 `agent.ai.role-budget.selector` 设 120 美元 / 月；是否把 STANDARD 换成 Sonnet 由你结合 AI 月预算决定（主计划「需要你处理的事项」）。
  - **X2-4 一期重点品类、毛利底线、获客成本假设、每日推荐数**（选品页「待确认 → 产品」）。按推荐默认值实现（3–5 个大类由 `selection.focus-category-ids` 配置，空 = 不限），上线前由你定。

### X3 推荐页、详情与一键上架（已完成，PR #116）

- **目标**：运营在后台「智能选品」看今日推荐与详情，改价改文案后「通过并上架」：经动作网关（L1）批准后，按可续传流程依次调用供应链、素材、发品、价格的 api，任一步失败重进最终只生成一个商品与一条绑定。
- **前置**：X2、N2（动作网关）、G1（素材登记与内容红线检查）。
- **规格**：选品页「人工确认与一键上架」（菜单、详情、决策按钮、可续传流程 5 步、动作 `listing.publish` L1、起始级别）、「模块、SPI 与数据表」（`sel_decision`、`sel_listing`、`sel_listing_flow`）；评审页 A3（可续传、只经 api）、B12（复用发品服务、调用方类型「选品」、第二审核人开关）；AI 自动化页「选品与商品」（生成上架草稿 L1、新品上架 L1，护栏）。
- **改动范围**：
  - `modules/selection`：`api/SelectionDecisionApi`（`decide(candidateId, DecisionCommand)`：LIST / WATCH / REJECT、原因码、覆盖项）、`application/ListingFlow`（步骤执行器）、`application/ListingDraftWriter`（listing-md/v1 草稿，AI 写文案、人改过的以人为准）、`application/actions/ListingPublishAction`（实现 `com.yuanyuan.agent.api.AgentAction`，由 N2 新增，待定 W4-2）、`application/ListingFlowRetryJob`；价格、上下架、发品协议都在 product 模块（`com.yuanyuan.product.api.PriceSellerApi`、`OfferSellerApi`、`ListingProtocolApi`），`product :: api` 已在 X2 加入。
  - 迁移：`V<领号>__selection__decision_listing.sql`（`sel_decision`、`sel_listing`、`sel_listing_flow`）；`V<领号>__agent__listing_publish_policy.sql`（`agt_action_policy`：`listing.publish` @ `self.vsmall.2c` = L1，limits `perDay: 3`、`maxStockCap: 50`）；`V<领号>__config__selection_listing_flags.sql`。
  - `modules/product`（只追加，待定 X3-1）：`ListingCaller.ClientType` 加 `SELECTION`；发品协议审核遵守 `product.review.require-different-reviewer`（待定 X3-2）。
  - `web/web-admin`：`selection/SelectionAdminController`（`/api/admin/v1/selection/today`、`/candidates/{id}`、`/candidates/{id}/decision`、`/listings/{id}/flow`）；admin-web `pages/selection/TodayPage.tsx`、`CandidateDetailPage.tsx`；`menu.tsx` 新菜单组「智能选品」（今日推荐、热度来源）；`router.tsx`。
  - 测试：`modules/selection/src/test/.../ListingFlowTest`；app `SelectionListingIntegrationTest`。
- **步骤**：
  1. **今日推荐**：`SelectionQueryApi.today(filter)` 按综合分排序，列出趋势主题、类目、货源图（G1 登记前用货源原图 URL）、到手成本、建议价、毛利率、AI 结论、各维度分；筛选类目、分数、毛利。
  2. **详情**：信号证据（带链接）、货源对比（同主题前 3）、成本拆解、AI 报告、风险；上方可编辑的上架预览：标题、卖点、图片（只能选 G1 判定可用于站内的素材）、类目、售价（改价实时重算毛利，调用 `domain/LandedCost`，前端经接口重算，不在前端复制公式）、库存上限、预计送达（只展示运费试算的天数）。
  3. **决策**：通过并上架 / 观察（7 天后重新评估，`sel_candidate.status = WATCH`，到期回到候选）/ 驳回（必选原因：利润低、风险高、不符合定位、货源质量、其他；同一主题 30 天 `SUPPRESSED`）。`sel_decision` 记 AI 当时的建议、人的修改（`overrides JSON`）、预期指标快照（`expectation JSON` = 报告的 30 天销量区间、转化率区间，供 X4 对比）。
  4. **经动作网关**：「通过并上架」= `ActionGatewayApi.submit(actionCode = listing.publish, biz = dropship.self.vsmall.2c, input = {decisionId}, source = USER:<id>, idempotencyKey = sel:<decisionId>)`。L1：进收件箱（「待我处理」），批准后执行；`validate` 用代码重查：毛利不低于底线、类目在开放范围、品牌初筛通过、库存上限 ≤ limits `maxStockCap`、当日已上架数 < `perDay`（AI 自动化页「新品上架」护栏）。`execute` 启动 `ListingFlow`。回滚句柄 = 下架 offer（`OfferSellerApi.offShelf`）。网关开关关闭或 N2 不可用时，按钮置灰并提示（不绕过网关直接执行）。
  5. **可续传流程**（`sel_listing_flow` 每步一行：`step`、`status`、`attempt`、`last_error`、`output JSON`；幂等键 = `decisionId:step`）：
     - ① `SOURCE_APPROVE`：`SourceCatalogApi.approve(sourceProductId)`（已 APPROVED 视为成功）。
     - ② `ASSET_REGISTER`：货源图片登记进素材库（G1 `AssetApi.register`，`source = SUPPLIER:<supplierId>`，授权范围按供应商默认，幂等键 = 图片 URL 哈希）。
     - ③ `LISTING_SUBMIT`：`ListingDraftWriter` 生成 listing-md/v1（文案先过 G1 `ContentGuardApi.check`，命中红线该步失败并给出原因，人改后重进）→ `ListingProtocolApi.submit(ListingCaller(sellerId = 1, ClientType.SELECTION, clientId = "selection", scopes, operatorId, listingTaskId = decisionId), markdown)`；输出 `submissionNo`；发货仓 = 供应商虚拟仓（listing-md 里 offer 的仓字段，开工时按发品协议规范确认）。重进时先按 `listingTaskId` 查已有提交，不重复提交。
     - ④ `REVIEW`：等待发品审核通过（`ListingProtocolAdminApi.approve` 由审核人在现有审核页操作）；本步轮询提交状态（`ListingFlowRetryJob` 每 5 分钟），APPROVED 后取 `productId` / `offerId` 写 `sel_listing`；REJECTED → 流程失败，决策回到候选并带驳回原因。
     - ⑤ `BIND`：`BindingApi.bind(offerId, productId, supplierId, sourceVariantId, packQty = 1, priority = 10, warehouseId = 供应商虚拟仓, stockCap = 预览里的库存上限, operatorId)`（键为 `offer_id`，已有同 offer + 变体的绑定视为成功）。
     - ⑥ `PRICE`：`PriceSellerApi.changePrices(1, ChangePriceCommand(requestId = decisionId:price, ChangeSource.AGENT, reason, [PriceItem(offerId, 售价)], operatorId))` + `confirmChanges`；命中低于成本护栏（`GuardrailHit.BELOW_COST`）时该步停在「待价格审批」，审批通过后继续。
     - ⑦ `ON_SHELF`：`OfferSellerApi.onShelf`（发品审核通过时若已上架视为成功）；`sel_candidate.status = LISTED`，`SourceCatalogApi` 货源 `curation_status` → LISTED（有接口则调，没有则在 supply 只追加 `markListed`）。
     任一步失败：记 `last_error`，流程停在该步；`ListingFlowRetryJob` 对可重试错误（`RETRYABLE` 类、超时）按 5 分钟 × 2^attempt 自动重试，业务拒绝等人在详情页「重试」；永不回退已完成的步骤。
  6. **第二审核人**：由现有开关 `product.review.require-different-reviewer` 决定（选品不另设开关）；待定 X3-2。
  7. 开关（0）：`selection.listing`（关闭时决策只能「观察 / 驳回」）。
- **验收**：
  - `ListingFlowTest`（单测，各步替身）：每步幂等；重进只执行未完成的步骤。
  - `SelectionListingIntegrationTest`（cj-mock 或内存供应商、claude-mock、网关开关打开）：
    - `failAtEachStepThenResume`（主计划验收）：对 ①–⑦ 每一步各注入一次失败（替身在第一次调用抛 `RETRYABLE`）后重进 → 最终 `product`、`offer` 各 1 行、`supply_sku_binding` 1 行、`listing_submission` 1 行，价格为预览价。
    - `publishGoesThroughGatewayAtL1`（主计划验收）：提交后商品不存在、收件箱一条 `listing.publish` PENDING，`agt_action_run` 的级别为 L1；批准后流程启动。
    - `validateRejectsLowMargin`：人把售价改到毛利低于底线 → `validate` 拒绝，无收件箱条目、流程不启动。
    - `perDayLimitEnforced`：同日第 4 个上架（limits `perDay = 3`）→ 网关按超限进收件箱并标记（L1 本来也进收件箱，断言标记与不执行）。
    - `redLineBlocksDraft`：AI 文案含 "Made in USA" → ③ 失败并给出原因；人改后重进成功。
  - 前端：`TodayPage.test.tsx`（排序、筛选、AI 未生成标记）、`CandidateDetailPage.test.tsx`（改价重算毛利、驳回必填原因）、`menu.test.tsx`（无 `selection:read` 不可见）。
  - dev 核对：cj-mock 数据跑一遍流水线 → 后台今日推荐 → 通过并上架 → 收件箱批准 → 发品审核通过 → 买家站能搜到并下单（直发身份）；Playwright 走查两个页面；结果写 `docs/demos/platform-spi/`。
- **不做**：复盘（X4）；AI 自动上架（L2 测款，AI3）；商品审核的 AI 第二审核人（AI 自动化页，以后）；多货源同时绑定（一键上架只绑首选货源，备用货源在供应链后台加）。
- **并行与冲突**：与 G2、AI1 并行。`Permissions.java`（X1 已加）、`menu.tsx`、`router.tsx` 只追加；`modules/product` 的 `ClientType` 与审核开关两处与 AI1（若接审核动作）同模块，先后合并。
- **待定**：
  - **X3-1 发品调用方类型。** 现有 `ClientType { API, MCP, AGENT_INTERNAL, WORKBENCH }`，评审页 B12 要「调用方类型增加选品」。推荐新增 `SELECTION`（发品统计与审核页可区分来源，主流平台如 Shopify 的 `app_id` / 淘宝的「发布来源」都区分渠道）；改 product 现有模块一个枚举值与展示文案，属冻结规则 W4-1 管的范围。备选复用 `AGENT_INTERNAL` + `clientId = selection`，不改枚举。
  - **X3-2 发品协议提交不受第二审核人开关约束。** 调研结论：`product.review.require-different-reviewer` 只约束表单提交（`SubmissionService`），发品协议的 `ListingProtocolAdminApi.approve` 不检查。选品页、评审页 B12 写「是否需要第二人审核用这个开关」。推荐把该开关同样应用到发品协议审核（审核人 ≠ 提交的 `operatorId`），这同时影响现有 Agent 发品与开放接口，属改现有链路，需你确认；不改的话选品页 B12 写法改为「发品协议审核不要求第二人」。
  - **W4-2 动作放置**见总结论 4。

### X4 上架后复盘（已完成，PR #127）

- **目标**：智能选品上架的商品在第 7、14、30 天（之后每 30 天）自动生成复盘卡片，对比上架时的预期与实际，AI 给出五类建议之一，运营采纳后一键执行；统计 AI 采纳率与命中率。
- **前置**：X3、K3（已合并，报表与毛利口径）、G2（「加推」生成帖子草稿）。
- **规格**：选品页「上架后复盘」（指标表、五种建议、一键执行、采纳率与命中率）、「热度来源 SPI → ⑧ 复盘调 `series`」；评审页 A4（流量指标统一由 analytics 提供，复盘卡片增加渠道与帖子）、A6（加推生成草稿、建议下架暂停排期帖）；AI 自动化页「选品与商品」（复盘后改标题主图 L1、复盘后下架 L1）。
- **改动范围**：
  - `modules/selection`：`application/ReviewCardJob`（任务 `selection.review-cards`）、`application/ReviewMetricsAssembler`、`domain/ReviewRules`（下架条件等确定性判定）、`application/ReviewActionExecutor`、`application/actions/ListingDelistAction`、`ListingRetitleAction`（实现 `AgentAction`）、`api/SelectionReviewApi`、`application/HitRateJob`；`allowedDependencies` 加 `"trade :: api"`、`"aftersale :: api"`、`"growth :: api"`。
  - 只读追加（各模块 api，待定 X4-1）：trade `api/ProductSalesQueryApi.salesByOffer(offerIds, from, to)`（销量、销售额、优惠分摊）；aftersale `api/AftersaleStatsApi.byOffer(offerIds, from, to)`（退货、未收到货、退款金额）；supply `api/SourceHealthApi.byOffer(offerIds, from, to)`（缺货次数、成本变化、索赔数、采购实付）；analytics 用 X1 的 `ProductTrafficApi`；评价用现有 `CustomerReviewApi.summaries(familyIds)`。
  - 迁移：`V<领号>__selection__review.sql`（`sel_review`，`sel_ai_stats` 月度采纳率与命中率）；`V<领号>__agent__selection_review_policies.sql`（`listing.delist`、`listing.retitle` @ `self.vsmall.2c` = L1；limits：retitle `perProductPerWeek: 1`）；`V<领号>__config__selection_review_flags.sql`；提示词 `prompts/selection-review/v1.md` 与 `__agent__` 登记。
  - `web/web-admin`：`selection/SelectionReviewAdminController`（`/api/admin/v1/selection/reviews`、`/reviews/{id}/act`、`/ai-stats`）；admin-web `pages/selection/ReviewsPage.tsx`、`AiStatsPage.tsx`。
  - 测试：`ReviewRulesTest`；app `SelectionReviewIntegrationTest`。
- **步骤**：
  1. **生成**：`selection.review-cards`（worker，每天洛杉矶 06:15）对 `sel_listing` 中未下架、到期（D7 / D14 / D30 / 之后每 30 天 Mxx）且没有该期卡片的商品生成 `sel_review`：`metrics JSON` 由 `ReviewMetricsAssembler` 按选品页指标表汇总——曝光 / 详情页访问 / 加购 / 转化（analytics；K2 未接入时为空并标注）、渠道与帖子（analytics 归因 + G2 的帖子 id）、销量 / 销售额（trade）、实际毛利（销售额 − 采购实付 − 优惠分摊，采购实付来自 supply；不读账本明细，口径与 K3 一致时以账本为准，见待定 X4-2）、退货率 / 未收到货（aftersale）、评分（review，按款）、缺货次数 / 成本变化 / 索赔（supply）、热度走势（selection 自己的 `series`）。**全部经 api，不直接查别的模块的表**（主计划验收）。
  2. **AI 建议**：`AiCompletionApi.complete`（`selector`、`selection.review`、STANDARD，输入 = 预期快照 + 实际指标 + 同类对照（同类目其他选品商品的中位数），结构化输出 `{recommendation: BOOST|KEEP|ADJUST|WATCH|DELIST, reasons[], adjustments?: {title?, mainImageAssetId?, price?}}`）。确定性护栏 `ReviewRules`：建议 DELIST 必须满足选品页条件之一（连续两个周期低于预期下沿且趋势下行 / 退货率或纠纷率超阈值 `selection.review.return-rate-max` 0.15 / 货源连续缺货超过 `selection.review.oos-days-max` 14 天），否则降为 WATCH；曝光为 0 或数据不足强制 WATCH。AI 不可用时只出指标卡片，建议为空。
  3. **采纳与执行**（运营在卡片上选择采纳 / 不采纳，`human_action` 记录）：
     - BOOST：调 `growth :: api` 的 `PostDraftApi.createDraft(CreatePostDraftCommand(productIds, trendTopicId, evidence 摘要, source = SELECTION_REVIEW, requestId = review:<id>))`（G2 新增）→ 生成一条帖子草稿（主计划验收）；可选同时把绑定 `stockCap` 提高（`BindingApi`，经网关动作以后再做，本卡只给链接）。
     - ADJUST：改标题 / 主图经动作 `listing.retitle`（L1，回滚句柄 = 旧标题与旧主图），改价链接到价格页（跟价动作在 AI1）。
     - DELIST：经动作 `listing.delist`（L1，`OfferSellerApi.offShelf`，回滚 = `onShelf`；已付款未发货订单照常履约由现有下架流程保证）；下架触发 `OfferChanged(OFF_SHELF)`，G4 据此暂停该商品的排期帖（评审页 A6，无需本卡调用 growth）。
     - KEEP / WATCH：只记录。
  4. **采纳率与命中率**：采纳率 = 人采纳 AI 建议的比例（按月、按建议类型）；命中率：上架（X3 决策时 AI 建议 LIST / WATCH / SKIP）与下架两类决策，30 天后按 `outcome_label`（达到预期区间下沿 = 命中）判定，与人工决策的命中率并排；`selection.hit-rate`（worker，每天）回填 `outcome_label` 并汇总 `sel_ai_stats`。页面「AI 采纳率与命中率」。
  5. 帖子互动回流（评审页 A5）：本卡顺带在 X1 的站内来源里加读取 growth 帖子效果（G4 的 `PostPerformanceApi`），G4 未合并时跳过。
  6. 开关（0）：`selection.review`；sys_config 见上。
- **验收**：
  - `ReviewRulesTest`：DELIST 三个条件各一例、不满足时降为 WATCH、数据不足强制 WATCH。
  - `SelectionReviewIntegrationTest`：
    - `metricsComeFromApis`（主计划验收）：用 Mockito 替身包住 `ProductSalesQueryApi`、`AftersaleStatsApi`、`SourceHealthApi`、`ProductTrafficApi`、`CustomerReviewApi`，断言卡片指标与替身返回一致；ArchUnit 规则「selection 不访问其他模块的 infrastructure / 表」（`ArchitectureRules` 现有模块边界规则覆盖，补一条 selection 不得出现 `trade_`、`aftersale_`、`supply_`、`ana_` 表名的 SQL 字面量检查）。
    - `boostCreatesPostDraft`（主计划验收）：桩返回 BOOST → 运营采纳 → growth 有一条 DRAFT 帖子，`trend_topic_id` 与商品一致；重复采纳只生成一条（requestId 幂等）。
    - `delistAdoptedGoesThroughGateway`：采纳 DELIST → 收件箱一条 `listing.delist` L1；批准后 offer 下架、发 `OfferChanged(OFF_SHELF)`。
    - `hitRateComputedAfter30Days`：推进时钟 30 天 → `outcome_label` 回填、`sel_ai_stats` 有当月数据。
  - 前端 `ReviewsPage.test.tsx`、`AiStatsPage.test.tsx`。
- **不做**：自动执行建议（L2，AI2 以后）；提高库存上限的写动作（以后的动作）；付费推广（AI3）；周度商品组合回顾。
- **并行与冲突**：与 G3、AI1 并行。trade、aftersale、supply 各只追加一个只读 api 与实现（与 S9 改 supply 不同文件）；`Permissions.java`、`menu.tsx` 只追加。
- **待定**：
  - **X4-1 在四个别人的模块里加只读 api。** 推荐照「只追加只读接口 + 实现类」的方式（与 K1 加 `OrderAttributionQueryApi` 同样处理），每个模块的 `CLAUDE.md` 与总纲调用矩阵补一行；属改现有模块，按 W4-1 安排在冻结前或上线后两周外合并。
  - **X4-2 实际毛利口径。** 选品页写「含实际运费、优惠分摊」，K3 的毛利按账本 COGS 凭证且只对已发货订单。推荐复盘用「销售额 − 优惠分摊 − 采购实付（供应链）」，直发商品的采购实付就是成本，比等 S7 入账更早可用；S7 打开后两者应一致，差异作为对账提示，不另设口径。
  - **X4-3 评价按款汇总。** `CustomerReviewApi.summaries(familyIds)` 是按款（family）；选品上架一般一款一个 offer，推荐直接用款级评分，多规格时在卡片上注明。

---

## 泳道 G：引流

### G1 素材库与内容红线检查（已完成，PR #104）

- **目标**：供应链入库、选品上架、引流帖子共用一个素材库（记录来源与授权范围）与一个内容红线检查器；未授权用于社媒的图片不能被帖子引用，含禁用词的文案被拦下并说明原因。
- **前置**：N1（已合并）、N2（同改 `modules/agent`，避免并行冲突）。
- **规格**：引流页「AI 内容生成、人工编辑与审核」（内容红线、素材授权、公共能力放 `shop-agent`）、「模块与数据表」`agt_asset`；评审页 A8（三处共用 prompt 注册、红线检查、素材库；货源图片入库时记授权）；选品页「成本、合规与风险 → 广告与文案」（禁用清单）。
- **改动范围**：
  - `modules/agent`：`api/AssetApi`（`register(RegisterAssetCommand)`、`get`、`usable(assetIds, Usage)`、`list(filter)`、`setLicense`）、`api/ContentGuardApi`（`check(ContentCheckRequest) → ContentCheckResult`）、`domain/LicenseScope`、`domain/ContentRedLines`、`application/AssetService`、`application/ContentGuardService`、`application/SupplierAssetListener`（订阅供应链新事件）；`allowedDependencies` 保持 N2 的 `product :: api`（读合规规则集），不新增 supply 依赖。
  - 迁移：`V<领号>__agent__asset_library.sql`（`agt_asset`、`agt_asset_usage`）；`V<领号>__config__agent_asset_flags.sql`；`V<领号>__product__content_redline_ruleset.sql`（合规规则集新增一类 `CONTENT_REDLINE` 的预置词，开工时按 `compliance_rule_set` 实际结构确认写法）。
  - `modules/supply`（只追加）：新事件 `events/.../supply/SourceProductImported`（`supplierId`、`sourceProductId`、图片 URL 列表、`bizCode`），在 `SourceCatalogApi.importProduct` / `importFromCatalog` 登记或更新时发布。
  - `web/web-admin`：`agent/AssetAdminController`（`/api/admin/v1/agent/assets`）；admin-web `pages/agent/AssetsPage.tsx`（「营销与导购 → 素材库」）。
  - 测试：`modules/agent/src/test/.../domain/ContentRedLinesTest`；app `AssetLibraryIntegrationTest`。
- **步骤**：
  1. `agt_asset`：`id`、`s3_key`（自有存储）或 `source_url`（外部原图，尚未转存）、`type`（IMAGE / VIDEO）、`width`、`height`、`sha256`（去重）、`source`（`SUPPLIER:<id>`、`OWN`、`UGC:<reviewId>`、`PARTNER`）、`license_scope`（集合：`SITE`（站内商品页）、`SOCIAL_ORGANIC`、`SOCIAL_PAID`、`FEED`）、`license_note`、`license_expires_at`、`product_id`（可空）、`status`（ACTIVE / REVOKED）、审计列。`agt_asset_usage`：素材被谁引用（`ref_type` POST_VARIANT / LISTING、`ref_id`），撤销授权时能找到受影响的帖子。
  2. 登记：`AssetService.register` 按 `sha256`（或外部 URL 哈希）幂等；外部图片异步转存到对象存储（`ObjectStorage.put`，键 `assets/<yyyy>/<id>.<ext>`）后写 `s3_key`。供应链入库：`SupplierAssetListener` 订阅 `SourceProductImported`，按供应商默认授权登记（sys_config `agent.asset.supplier-default-license`，缺省 `["SITE"]`，即只许站内商品页，社媒需运营逐家确认后改供应商默认或逐张改，见待定 G1-2）。
  3. 使用校验：`usable(assetIds, Usage.SOCIAL_ORGANIC)` 返回不可用的素材与原因（未授权、已撤销、已过期）；G2 引用素材时必须调用；撤销授权（`setLicense`）时列出受影响的未发布变体（G2 据此置回草稿）。
  4. 红线检查（`ContentGuardApi.check(text, ContentContext(usage, productIds, locale))`）：
     - 词规则：读 product 的合规规则集（`ComplianceRulesApi` 的 `WordRule`，`kind` 含现有违禁、功效宣称与新增 `CONTENT_REDLINE`），评审页 A8 要的「一套规则」由此实现——**不另建词库**；评价现有的内置词表（`ReviewAutoModerator` + sys_config `review.blocked-words`）是第三套，本卡不迁移，列为待定 G1-1。
     - 引流页红线：无法证实的功效、「Made in USA」及产地声明、认证声明（FDA approved、UL listed 等）、虚假紧迫感（"only today"、"last chance" 等，按正则与词表）、伪造评价或「顾客」人设（"I bought this"、"my customers love" 等第一人称评价口吻）、冒充网红或其他品牌（品牌词表）。
     - 结果：`ContentCheckResult(passed, List<Violation(code, span, message key)>)`，`message key` 为资源 key（中英文），前端高亮。价格与当前售价一致、引用商品在售且有库存的检查需要价格与库存，放在 G2（growth 依赖这两个模块），本卡只做文本与素材。
  5. 提示词注册：沿用 N1 的 `agt_prompt` 与 `PromptRegistry`，本卡不改；文档里写明三处（供应链入库文案、选品上架、帖子）的提示词都要把红线清单写进系统提示（选品页「广告与文案」），并在输出后再过 `ContentGuardApi`。
  6. 开关（0）：`agent.assets`（关闭时登记照收，`usable` 一律返回「素材库未启用」不可用）、`agent.content-guard`（关闭时 `check` 只跑词规则不跑引流红线——保证发品现有行为不变）。
  7. 权限：`Permissions.AGENT_ASSET = "agent:asset"`（改授权范围，敏感：涉及版权）；自营运营（id 2）给。
- **验收**：
  - `ContentRedLinesTest`：每类红线各一正一反例；大小写与全角变形（"MADE IN usa"）也命中；"Made in USA-style" 这类边界写法按「宁严勿松」同样命中，测试固定该行为。
  - `AssetLibraryIntegrationTest`：
    - `bannedWordBlockedWithReason`（主计划验收）：含 "FDA approved" 的文案 → `passed = false`，违规码 `CERT_CLAIM`，消息为资源 key 对应文案。
    - `unlicensedImageNotUsableForSocial`（主计划验收）：供应商默认 `SITE` 的图片 → `usable(SOCIAL_ORGANIC)` 返回不可用及原因；改为含 `SOCIAL_ORGANIC` 后可用。
    - `supplierImportRegistersAssets`：`importProduct` 带 3 张图 → 发 `SourceProductImported` → 素材库 3 行（重复导入不重复）。
    - `revokeListsAffectedUsages`：撤销授权返回引用它的变体。
  - 前端 `AssetsPage.test.tsx`（改授权范围需二次确认）。
- **不做**：AI 生图与视频（引流页一期不做）；图片 OCR 与水印识别；评价词表迁移（G1-1）；律师确认的授权条款文本。
- **并行与冲突**：与 S5、X1 并行。`modules/agent/package-info.java`、`modules/agent/CLAUDE.md` 与 N3、AI1 同文件只追加；`events/.../supply` 新增一个事件类（与 S9 的 `SupplierWalletToppedUp` 不同文件）；`modules/product` 只加一个规则集种子迁移。
- **待定**：
  - **G1-1 评价的词表是第三套规则。** `ReviewAutoModerator` 内置词表 + `review.blocked-words` 与发品的合规规则集各自维护。推荐上线后把评价词表并入合规规则集（新 kind `REVIEW_BLOCKED`），本卡不动现有评价链路（避免冻结前改现有逻辑）。
  - **G1-2 货源图片能否用于社媒。** CJ 等供应商图片的社媒使用授权未知（引流页待确认「律师：供应商商品图在社媒上的使用授权」）。推荐默认只许站内（`SITE`），社媒用自拍图或经运营在后台逐家确认（供应商协议写明可用后改供应商默认）；这是 Amazon、Shopify 商家的通行做法（供应商图默认只用于商品页）。
  - **G1-3 供应链 → 素材库走事件还是直接调用。** 推荐事件 `SourceProductImported`（supply 不依赖 agent，保持供应链只发事件的方向，S3-1）；备选 supply 依赖 `agent :: api` 同步登记，会多一条模块依赖且导入失败会受素材库影响，不推荐。

### G2 帖子生成、编辑、审核、排期（新模块 growth）（已完成，PR #120）

- **目标**：运营选主题（商品、活动或选品趋势主题），AI 生成一篇创意与各平台变体草稿，模板出图，编辑器里修改与预览，经动作网关审核（L1）后排期；未审核的帖子不能进入发布队列，每个变体有自己的短链。
- **前置**：G1、K1（已合并，短链）、N2（动作网关）。
- **规格**：引流页「AI 内容生成、人工编辑与审核」（生成流程 1–5、红线）、「发布 SPI 与排期发布」（排期规则、错峰）、「来源归因 → 链接规范、短链」、「模块与数据表」（`grw_account`、`grw_campaign`、`grw_post`、`grw_post_variant`）、「避坑」（爆款超卖：发布前检查可售库存）；评审页 A6（`trend_topic_id`、加推草稿）、B13（券规则 id，G4 用）；AI 自动化页「定价与营销」（商品 Pin L1、社媒图文帖 L1）。
- **改动范围**：
  - 新模块 `modules/growth`（artifactId `growth`，包 `com.yuanyuan.growth`，Modulith id `growth`，`allowedDependencies = {"config :: api", "analytics :: api", "agent :: api", "product :: api", "inventory :: api"}`；G4 再加 `"promotion :: api"`）；根 `pom.xml`、`app/pom.xml`、`ArchitectureRules.MODULE_PACKAGES`、`ModularityTest`、`modules/growth/CLAUDE.md`。
  - api：`PostDraftApi`（`createDraft(CreatePostDraftCommand)`，供 X4 加推与后台；`requestId` 幂等）、`PostAdminApi`（`get`、`list`、`editVariant`、`submitForReview`、`schedule`、`archive`）、`GrowthAccountApi`（账号增改停）、`CampaignApi`；domain：`PostStatus`、`VariantStatus`、`PlatformRules`（G3 前的各平台限制静态表）、`ScheduleSpreader`（同商品多平台错峰）；application：`CreativeGenerator`、`TemplateRenderer`、`PostReviewService`、`actions/PostPublishAction`（实现 `AgentAction`，W4-2）。
  - 迁移：`V<领号>__growth__posts.sql`（`grw_account`、`grw_campaign`、`grw_post`、`grw_post_variant`、`grw_publish_task`）；`V<领号>__config__growth_flags.sql`；`V<领号>__agent__growth_prompts_policies.sql`（提示词 `growth-creative/v1`；`post.publish` @ `self.vsmall.2c` = L1，limits `perDayPerAccount: 3`）；`V<领号>__user__growth_permissions.sql`；`db/table-owners.yml` 新 `growth:` 段。
  - 买家站出图：`frontend/buyer-web/src/app/_render/post-template/[template]/route.tsx`（`next/og` 的 `ImageResponse`，四个比例；只接受带内部签名的请求，见待定 G2-1）。
  - `web/web-admin`：`growth/PostAdminController`（`/api/admin/v1/growth/posts`）、`growth/GrowthAccountAdminController`、`growth/CampaignAdminController`；admin-web `pages/growth/PostsPage.tsx`、`PostEditorPage.tsx`（各平台预览）、`AccountsPage.tsx`、`CampaignsPage.tsx`（「营销与导购 → 社媒帖子 / 社媒账号 / 活动」）。
  - 测试：`modules/growth/src/test/.../ScheduleSpreaderTest`、`PlatformRulesTest`；app `GrowthPostIntegrationTest`；buyer-web `post-template.test.ts`。
- **步骤**：
  1. 表（引流页字段 + 实现细化）：`grw_post`（`campaign_id`、`topic`、`trend_topic_id`、`product_ids JSON`、`status` DRAFT / IN_REVIEW / APPROVED / SCHEDULED / PUBLISHED / FAILED / ARCHIVED / PAUSED（G4 用）、`ai_run_id`（关联 `agt_ai_call`）、`source`（MANUAL / SELECTION_REVIEW / TREND）、`request_id` 唯一、`approved_by`、`version`）；`grw_post_variant`（`post_id`、`account_id`、`platform`、`text`、`hashtags JSON`、`asset_ids JSON`、`link_url`、`short_link_id`、`scheduled_at`（UTC）、`publish_status`、`external_post_id`、`external_url`、`error`、`version`）；`grw_publish_task`（`variant_id` 唯一、`due_at`、`status`、`attempt`、`next_attempt_at`、`lease_until`，G3 执行）。
  2. **生成**：`CreativeGenerator` 调 `AiCompletionApi.complete`（角色 `marketer`、技能 `post.creative`、STANDARD，变量：商品标题、卖点、当前售价、活动、趋势主题证据摘要——都不含个人信息；结构化输出 `{title, body, sellingPoints[], cta, hashtags[], variants: [{platform, text, hashtags[], suggestedAssetIds[], overlayText}]}`），目标平台由运营勾选；每个变体按 `PlatformRules`（字数、图片数、比例、正文链接是否可点）截断与校验；输出再过 `ContentGuardApi`，违规标在变体上（不自动改写）。AI 不可用时给空白模板让人写。
  3. **图片**：一期不用 AI 生图；`TemplateRenderer` 用商品实拍图 / 素材库图（只取 `usable(SOCIAL_ORGANIC)` 的）+ 品牌模板（两三个固定模板：主图 + 标题、主图 + 价格角标、多图拼接），经买家站 `/_render/post-template/{template}?…&sig=` 渲染 1:1、4:5、2:3、9:16 PNG，存对象存储并登记为 `OWN` 来源素材（授权 `SOCIAL_ORGANIC`）。
  4. **自动检查**（引流页生成流程第 4 步，提交审核前与发布前各跑一次）：红线（G1）；价格与当前售价一致（文案里的 `$` 金额与 `PriceQueryApi` 有效价比较）；引用商品在售且可售库存 ≥ `growth.stock.min-for-post`（20，爆款超卖护栏）；平台字数与图片数限制；素材授权。任一不过不能提交。
  5. **短链与链接**（引流页「链接规范」）：每个变体建一个短链（`ShortLinkAdminApi.create`：`variantId`、`campaignId`、`utm_source` = 平台小写枚举、`utm_medium = social`、`utm_campaign` = 活动编码、`utm_content = pv_<变体 id 的 base36>`）——主计划验收「每个变体有自己的短链」；Pinterest 变体的 `link_url` 用商品页链接 + 同一组 UTM（引流页：Pinterest 对跳转敏感），短链只在 bio 与报表里用；Instagram / TikTok 的正文不放链接，链接走 bio（G4）。
  6. **审核即网关**（引流页「人工审核是发布前的唯一关口」）：「提交审核」= `ActionGatewayApi.submit(post.publish, input = {postId, variantIds, scheduledAt}, idempotencyKey = post:<postId>:<version>)` → L1 进收件箱，帖子 `IN_REVIEW`；收件箱批准 = 审核通过（`approved_by` = 批准人）→ `execute` 把帖子置 `APPROVED`、为每个变体写 `grw_publish_task`（`due_at` = 排期时间，立即发布为现在）→ `SCHEDULED`；驳回 → 回到 DRAFT 并带原因；修改后批准 = 用修改后的文本。**`grw_publish_task` 只能由 `PostPublishAction.execute` 写入**（ArchUnit / 代码审查 + 测试断言），所以未审核的帖子进不了发布队列（主计划验收）。回滚句柄：发布前 = 删除任务；发布后 = 平台删除帖子（G3 的 `delete`，不支持时提示人工）。
  7. **排期**：`ScheduleSpreader` 让同一商品在不同平台的发布时间至少错开 `growth.schedule.min-gap`（PT2H）；时间存 UTC，后台按平台建议时段展示，「当日」按洛杉矶业务日；新账号前 `growth.account.warmup-days`（21）天只允许「发到草稿箱」或人工发（引流页避坑：新账号先人工运营 2–4 周）。
  8. **趋势主题与加推**：`createDraft` 收 `trendTopicId` 与证据摘要（selection 传入，growth 不依赖 selection）；X4 的加推经此生成草稿（`source = SELECTION_REVIEW`）。
  9. 开关（0）：`growth.enabled`（总开关）、`growth.ai-creative`；sys_config 见上。
  10. 权限：`GROWTH_READ = "growth:read"`、`GROWTH_EDIT = "growth:edit"`（建帖、编辑、提交审核）、`GROWTH_ACCOUNT = "growth:account"`（账号与授权，敏感）；审核走 `agent:inbox`。自营运营（id 2）全给。
- **验收**：
  - `GrowthPostIntegrationTest`（claude-mock、网关开关打开）：
    - `unreviewedPostCannotEnterQueue`（主计划验收）：DRAFT / IN_REVIEW 的帖子 `grw_publish_task` 为 0；直接调 `schedule` 返回 `GRW_NOT_APPROVED`；收件箱批准后才有任务行。
    - `eachVariantHasOwnShortLink`（主计划验收）：三平台变体 → `ana_short_link` 三行，`variant_id` 各不相同，`utm_content` 互不相同。
    - `publishGoesThroughGatewayAtL1`（主计划验收）：提交审核 → `agt_action_run` 级别 L1、收件箱 PENDING。
    - `priceMismatchBlocksSubmit`：文案写 $19.99、售价 $24.99 → 提交被拒并标出。
    - `lowStockBlocksSubmit`：可售 5 件 → 提交被拒（`GRW_STOCK_TOO_LOW`）。
    - `unlicensedAssetBlocksSubmit`：变体引用只授权 SITE 的素材 → 被拒。
    - `createDraftIsIdempotent`：同一 `requestId` 两次只一篇。
  - `ScheduleSpreaderTest`（同商品三平台错开 ≥ 2 小时、跨业务日边界）、`PlatformRulesTest`。
  - buyer-web：`post-template.test.ts`（无签名 403、四个比例尺寸正确）；admin-web：`PostEditorPage.test.tsx`（字数超限提示、红线高亮）、`menu.test.tsx`。
- **不做**：实际发布与回执（G3）；bio 页、联动暂停、效果报表、渠道券码（G4）；视频；评论与私信回复（AI 自动化页 L1，以后）；付费推广。
- **并行与冲突**：与 X2、S9 并行。根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`、`ModularityTest`、`Permissions.java`、`PresetRoles.java`、`menu.tsx`、`router.tsx` 只追加；buyer-web 只新增一个路由目录（proxy matcher 排除 `_render`，与 K2 改 `analytics.ts` 不同文件）。
- **待定**：
  - **G2-1 模板出图放哪。** 后端没有 HTML 转图片能力，平台加 Playwright / Chromium 属给平台 classpath 加第三方依赖（停工条件）。推荐 buyer-web 用 Next.js 自带的 `next/og`（Satori，不引入新依赖）渲染，growth 用内部签名（sys_config 外的密钥 `secret:${shop.env}/growth/render-key`）调用，网关不对外暴露 `/_render/`；备选是单独起一个渲染容器，运维多一个服务，不推荐。
  - **G2-2 审核放在收件箱还是 growth 自己的审核页。** 推荐收件箱（N2）即审核关口，growth 页只显示状态与跳转，避免两套审批；运营每周发帖频率与审核人（引流页待确认「运营」）由你定。
  - **G2-3 活动与 `utm_campaign` 编码规则**：推荐活动编码 `<季节或节日><年>_<品类>`（如 `bf2026_kitchen`，引流页示例），由后台建活动时生成并校验 `[a-z0-9_]{3,40}`。

### G3 发布 SPI、聚合服务与 Pinterest 接入包（已完成，PR #125）

- **目标**：发布成为一项商业能力：契约 + TCK + 两个接入包（选定的聚合服务、Pinterest 直连）；growth 按排期经运行时发布，处理配额、幂等、重试、回执与指标拉取；同一变体重复发布只产生一条帖子，到每日上限不再发，被平台拒绝不重试并通知。
- **前置**：G2；**聚合发布服务选定**（待定 G3-2，未选定时先做契约、TCK、Pinterest 包与 growth 发布任务，聚合包随后补一个 PR）。
- **规格**：引流页「各平台发布能力与限制」「聚合发布服务对比与选择」「发布 SPI 与排期发布」（`PublisherProvider` 与 `PlatformProfile` 代码、排期、配额与成本护栏、幂等与重试、令牌、回执与指标）、「避坑」（封号、按次计费、发布前预热）；SPI 规范页能力清单「社媒发布 `shop-spi-publish`」。
- **改动范围**：
  - 新契约 `spi/shop-spi-publish`（包 `com.yuanyuan.spi.publish`）：`PublisherProvider`、`PublisherProfile(List<PlatformProfile>)`、`PlatformProfile`、`PublishRequest`（`idempotencyKey` = 变体 id、`platform`、`accountRef`、`text`、`media`（URL + 比例 + 类型）、`link`、`scheduledAt`、`draftToInbox`）、`PublishOutcome`（密封：`Published(ref, url)`、`Pending(ref, retryAfter)`、`Rejected(reasonCode, message)`）、`ExternalPostRef`、`PublishStatus`、`PostMetrics`、枚举 `Platform`、`PostFormat`、`AspectRatio`、`PublishCapability { NATIVE_SCHEDULING, DRAFT_TO_INBOX, METRICS, DELETE, MULTI_PLATFORM }`、`DailyCap`、`CostModel`；根 pom 与 `ContractDependencyRulesTest`。
  - TCK `com.yuanyuan.spi.tck.publish.PublisherProviderTck`；测试包 `spi/test-plugins/plugin-publish-memory`。
  - 接入包：`plugins/shop-plugin-publish-pinterest`（code `publish-pinterest`，提供方 `pinterest`）；`plugins/shop-plugin-publish-<聚合服务 code>`（推荐 `publish-ayrshare`，提供方 `ayrshare`；主备时再加 `publish-zernio`）。
  - 本地模拟服务 `deploy/docker/publish-mock/`（端口 12118）：Pinterest v5 `POST /v5/pins`、`GET /v5/pins/{id}`、`/v5/pins/{id}/analytics`、OAuth `/v5/oauth/token`；聚合服务的发帖、查状态、删帖、分析接口子集（按选定服务）；控制端点 `/_mock/posts`、`/_mock/faults`（429、5xx、内容被拒、超时）、`/_mock/tokens/expire`。
  - `modules/growth`：`application/PublishScheduler`（任务 `growth.publish-due`）、`application/PublishExecutor`、`application/PublishStatusPoller`、`application/MetricsPuller`（任务 `growth.metrics-pull`）、`application/PrewarmService`（发布前 15 分钟预热商品页缓存）、`application/AccountTokenService`（待定 G3-1）；`grw_post_metrics`、`grw_account_token` 迁移；`allowedDependencies` 不变。
  - `app/src/main/resources/application.yml`：根身份 `"[2c]".capabilities.publish.providers: [<聚合 code>, pinterest]`；连接 `publish-<聚合>-main`（`apiKey: secret:${shop.env}/publish/<聚合>/api-key`）、`pinterest-main`（`clientId`、`clientSecret` 引用；用户令牌见 G3-1）。
  - 测试：各包 `*TckTest`；growth 单测 `DailyCapTest`；app `GrowthPublishIntegrationTest`。
- **步骤**：
  1. **契约与 TCK**：按引流页代码；TCK 覆盖：同一 `idempotencyKey` 重发返回同一 ref（不新建）、内容被拒映射为 `Rejected`（不是异常）、429 → `RATE_LIMITED`（带 retryAfter）、5xx → `RETRYABLE`、401 → `AUTH_FAILED`、读超时 → `UNKNOWN_OUTCOME`、`status` 能查到已发布、`profile()` 与能力一致（`ContractSpec`：METRICS ↔ metrics、DELETE ↔ delete）、请求日志不含令牌。
  2. **Pinterest 包**：`publish` → `POST /v5/pins`（`board_id` 来自账号设置、`link` 带 UTM、`media_source` 用公开 URL，图片由平台抓取，引流页避坑「媒体上传到平台本身」）；Pinterest 没有幂等键：包先按 `alt_text` / `note` 里携带的变体标识查最近的 pins（`GET /v5/boards/{id}/pins`），找到即返回（防超时后重复发，引流页「超时先查状态」）；`metrics` → `/v5/pins/{id}/analytics`（曝光、保存、外链点击）；原生定时（`NATIVE_SCHEDULING`）一期不用，由核心排期。
  3. **聚合包**（以选定的服务为准，推荐 Ayrshare）：`profile()` 覆盖 INSTAGRAM、FACEBOOK、TIKTOK；`publish` 带服务的幂等参数（无则同 Pinterest 先查后发）；TikTok 未审核应用只能私密或发草稿箱时用 `draftToInbox = true`（引流页：由人在手机上最后发出）；`status` 轮询异步视频发布；`metrics` 用服务的分析接口。主备切换：growth 按「平台 → 当前启用的提供方」路由（身份配置的提供方顺序），换提供方不改帖子数据。
  4. **发布任务**（`growth.publish-due`，worker 每分钟，ShedLock）：取到期的 `grw_publish_task`（≤ 20），条件更新认领（`lease_until`）；事务外经 `SpiInvoker.provider(PublisherProvider, biz).byCode(路由到的提供方)` 调 `publish`；结果新事务写回：`Published` → 变体 PUBLISHED、记 `external_post_id` / `external_url`；`Pending` → 由 `PublishStatusPoller` 查；`Rejected` → FAILED、**不重试**、收件箱写一条通知（L0 建议类型，原因 = 平台给的原因）并发事件 `PostPublishFailed`；`RETRYABLE` / `RATE_LIMITED` 退避（1 分钟 × 2^attempt，上限 1 小时，最多 6 次）；`UNKNOWN_OUTCOME` 先 `status` / 先查后发，不盲重试；`AUTH_FAILED` 账号置 `NEEDS_REAUTH` 并通知。
  5. **每日上限**：每账号按洛杉矶业务日计数，上限 = min(账号 `daily_cap`, 平台 `DailyCap` 的一半)（引流页「上限设为平台配额的一半」）；到上限的任务顺延到下一业务日的同一时段（主计划验收「达到每日上限后不再发布」）。
  6. **预热**：任务到期前 15 分钟对帖子引用的商品页发一次 HEAD 到买家站（只预热 CDN / ISR，失败不影响发布）。
  7. **指标**：`growth.metrics-pull`（每天洛杉矶 05:40）对 30 天内发布的变体调 `metrics`，写 `grw_post_metrics(variant_id, date, impressions, engagements, clicks_platform)`；没有该能力的提供方跳过。
  8. **费用**：按次计费与订阅费经 `CallBudget.recordCost`（今天运行时不累计，W4-3）；另在 sys_config `growth.publish.monthly-budget-usd` 与 growth 自己的月度计数做硬上限（超出暂停发布并通知），统一计量卡接上后改为读运行时。
  9. 开关（0）：`growth.publish`（总开关：任务跳过）、`growth.publish.<platform>`（按平台单独开关，便于新账号逐个放开）。
- **验收**：
  - TCK：`PinterestPublisherTckTest`、`<聚合>PublisherTckTest`、`InMemoryPublisherTckTest` 全过、0 跳过；平台依赖树不含两个包。
  - `GrowthPublishIntegrationTest`（publish-mock 容器）：
    - `samePostPublishedOnce`（主计划验收）：同一变体任务被两个线程同时处理、以及首轮超时后重试 → publish-mock `/_mock/posts` 里该变体只有 1 条。
    - `dailyCapStopsPublishing`（主计划验收）：账号上限 2、当天 3 个到期任务 → 发出 2 条，第 3 条顺延到下一业务日。
    - `rejectedContentNotRetriedAndNotified`（主计划验收）：mock 返回内容违规 → 变体 FAILED、`attempt = 1`、收件箱一条通知、`PostPublishFailed` 一次。
    - `retryableBacksOff`：两次 5xx 后成功，间隔符合退避。
    - `metricsPulled`：发布后跑指标任务 → `grw_post_metrics` 一行。
  - **待账号到位后复演**：聚合服务测试账号（Instagram、Facebook、TikTok 测试号）与 Pinterest 开发者应用审核通过后，在 dev 各发一条到测试账号并核对回执与指标；复演前记「对 publish-mock 通过」。上线前按引流页建议做两周主备对比试用。
- **不做**：Meta、TikTok 直连（二期）；X、YouTube（延后）；Google Merchant Center 作为发布渠道（K4 已在 search 生成 feed，growth 以后只调 `SearchApi.merchantFeedFile`）；评论与私信；付费广告。
- **并行与冲突**：与 X4、AI1 并行。`plugins/pom.xml`、`compose.yaml`、`application.yml`、`deploy-dev-local.sh`、`e2e-nightly.yml` 与 S5、X1 只追加。
- **待定**：
  - **G3-1 OAuth 令牌的存储与刷新（Pinterest）。** 运行时的凭证只读（`env:` / `secret:` 引用）、`TokenCache` 在进程内；Pinterest 用户令牌靠 OAuth 授权码换取，refresh token 会轮换，必须持久化。推荐：`shop-spi-base` 加只读接口 `CredentialAccessor` 的可选来源 `store:<key>`，运行时新增平台侧 `DynamicCredentialStore`（growth 实现，表 `grw_account_token`，AES-GCM 加密，同供应链收件箱的密钥管理），包刷新后经新接口 `CredentialWriter.rotate(key, value, expiresAt)` 回写；后台授权回调 `GET /api/admin/v1/growth/accounts/{id}/oauth/callback`（参照 `SocialLoginController` 的 state 与 PKCE 做法）；令牌到期前 7 天提醒（引流页「令牌」）。这改 `shop-spi-base` 与 `shop-spi-runtime`（R 泳道代码），需总控同意由本卡执行。备选：Pinterest 也经聚合服务发布，不直连——少一处 OAuth，但引流页定的是 Pinterest 直连（免费、最适合电商）。
  - **G3-2 聚合发布服务选型**（需要你决定，引流页「待确认 → 采购」）。推荐主用 Ayrshare Premium（$149/月，最成熟、文档与 SDK 最全），备用 Zernio（约 $6/月），上线前用测试账号两周对比后定主备；想保留自建退路时 Postiz Cloud 作第三候选。选定并开通前本卡只做契约、TCK、Pinterest 包与 growth 发布任务。
  - **G3-3 自有开发者应用。** Meta App Review、TikTok 应用审核周期不可控，TikTok 未审核前只能发私密帖。推荐现在就申请（引流页「立即」），审核通过后再评估直连。

### G4 联动与效果：link-in-bio、商品不可售暂停排期帖、帖子效果报表、渠道券码（已完成，PR #133）

- **目标**：Instagram / TikTok 主页链接指向自有的 bio 页；商品不可售时相关排期帖自动暂停、恢复可售时提示运营；运营能按帖子看到点击、订单、销售额；帖子可带按渠道生成的专属券码。
- **前置**：G3。
- **规格**：引流页「来源归因 → 2. 短链」（bio 页由买家站提供、条目为追踪短链、`go.` 站点放行 `/bio`）、「发布 SPI 与排期发布 → 商品不可售联动」「回执与指标」、「避坑 → 优惠券被滥用」；评审页 A6（建议下架暂停排期帖）、A7（订阅 `OfferChanged`）、B13（渠道券码用现有券能力）。
- **改动范围**：
  - `modules/growth`：`application/OfferAvailabilityListener`（订阅 `events.product.OfferChanged`、`events.inventory.StockChanged`）、`api/BioApi`（`entries(accountHandle)`）、`application/BioService`、`api/PostPerformanceApi`（`byPost(from, to)`、`byVariant`）、`application/ChannelCouponService`、表 `grw_bio_entry`、`grw_channel_coupon`；`allowedDependencies` 加 `"promotion :: api"`。
  - 迁移：`V<领号>__growth__bio_coupon.sql`；`V<领号>__config__growth_link_flags.sql`。
  - `web/web-buyer`：`growth/BioController`（`GET /api/buyer/v1/growth/bio/{handle}`，公开、`s-maxage=300`）；`web-buyer/package-info.java` 加 `"growth :: api"`。
  - 买家站：`frontend/buyer-web/src/app/bio/page.tsx`（与 `bio/[handle]`），每个条目是短链（`go.{基础域名}/{code}`）；网关 C1 已放行 `go.` 站点的 `/bio`（`domains.conf.template` 第 102–129 行），不改网关。
  - `web/web-admin`：`growth/PostPerformanceAdminController`、`growth/BioAdminController`、`growth/ChannelCouponAdminController`；admin-web `pages/growth/PostPerformancePage.tsx`、`BioPage.tsx`；`PostEditorPage` 加「渠道券」区块。
  - 测试：app `GrowthLinkageIntegrationTest`；buyer-web `bio-page.test.tsx`。
- **步骤**：
  1. **不可售暂停**（评审页 A7）：`OfferAvailabilityListener`（消费者 `growth.offer-availability`，`ConsumedEventGuard`）：`OfferChanged.changeType ∈ {OFF_SHELF, BANNED}` 或 `StockChanged.inStock = false` → 引用该 offer（经 `product_ids` → offer 映射，变体存 offerId 列表）且状态为 SCHEDULED 的变体置 `PAUSED`、删除未执行的 `grw_publish_task`（记暂停原因）；`ON_SHELF` / `UNBANNED` / `inStock = true` → 不自动恢复，收件箱写一条建议「恢复排期」（L0，运营一键重新排期）。`OfferChanged` 没有「暂停」类型，暂停售卖在现有模型里表现为下架或无库存（待定 G4-1）。选品复盘「建议下架」被采纳 → 下架 → 同一路径（评审页 A6）。
  2. **bio 页**：`grw_bio_entry`（`account_id`、`position`、`title`、`image_asset_id`、`short_link_id`、`starts_at`、`ends_at`、`status`）；发布带 bio 链接的变体时自动置顶一条（指向该变体的短链），过期自动下线；不可售的商品条目同样隐藏。买家站页面静态生成 + 5 分钟增量更新（流量洪峰避坑），条目链接是短链（点击计数在 analytics）。
  3. **效果报表**（主计划验收）：`PostPerformanceApi.byPost(from, to)` 每个帖子 / 变体一行：曝光、互动、平台点击（`grw_post_metrics`）、短链点击（analytics 按 `short_link_id`）、订单、销售额、毛利（analytics `TrafficReportApi.channels(level = CONTENT)`，按 `utm_content = pv_<id>` 对应，待定 G4-2）；默认模型 LAST_NON_DIRECT，可切换。页面按活动、平台、日期筛选。
  4. **渠道券码**（评审页 B13，已核实现有能力够用）：编辑器选「券规则」（`coupon_template`，`perUserLimit = 1`、有效期短）后，`ChannelCouponService` 调 `PromotionAdminApi.generateCodes(GenerateCodesCommand(batchNo = grw-<campaign>-<variant>, sellerId = 1, templateId, kind = PUBLIC, publicCode = <平台前缀><随机 6 位>, count = 1, maxRedemptions = growth.coupon.max-redemptions（200）, budget, operatorId))`，`grw_channel_coupon` 记 `variant_id`、`campaign_id`、`template_id`、`code`、`batch_no`（promotion 表没有渠道字段，渠道对应由 growth 存）；券码写进变体文案；报表加「券使用次数」（经 promotion 查询 `listBatchCodes` 的已兑换数）。
  5. 开关（0）：`growth.bio`、`growth.offer-pause`、`growth.channel-coupon`。
- **验收**：
  - `GrowthLinkageIntegrationTest`：
    - `delistPausesScheduledPosts`（主计划验收）：商品下架 → 其排期帖变体 `PAUSED`、发布任务删除；另一个商品不受影响；重新上架 → 收件箱一条恢复建议、变体仍为 PAUSED。
    - `outOfStockPausesToo`：`StockChanged(inStock = false)` 同样暂停。
    - `reportShowsClicksOrdersRevenuePerPost`（主计划验收）：造两个变体各自短链点击与带对应 `utm_content` 的已支付订单 → 报表每个帖子的点击、订单数、销售额与 analytics 直接查询一致。
    - `channelCouponCreatedOnce`：同一变体重复保存只生成一个码；码 `maxRedemptions = 200`，模板 `perUserLimit = 1`；买家第二次兑换被现有逻辑拒绝。
  - buyer-web `bio-page.test.tsx`（条目链接为短链、过期条目不显示、后端不可用时显示空状态）；部署后在 dev 打开 `/bio` 与 `go.` 端口路径（按「部署后验页面」）。
- **不做**：达人分佣（引流页上线后第二步）；付费广告转化回传；自动恢复排期（只建议）。
- **并行与冲突**：与 X4、AI1 并行。`web-buyer/package-info.java`、买家站新路由、`Permissions.java`、`menu.tsx` 只追加。
- **待定**：
  - **G4-1 「暂停售卖」在现有事件里没有专门类型。** 供应链因成本上涨暂停（`supply.cost.pause-threshold`）在现有代码里如何体现开工时确认：若是下架则走 OFF_SHELF；若只是可售数置 0 则走 `StockChanged`。两者都覆盖，不新增事件类型。
  - **G4-2 帖子级报表靠 `utm_content` 字符串对应。** K3 的内容层级按 `utm_content` 分组、不按 `variant_id`。推荐固定约定 `utm_content = pv_<变体 id base36>`（G2 生成，后台不允许手改），报表按此反查；以后需要更细再给 `ana_daily_channel_stats` 加 `variant_id` 列（改 K 泳道）。
  - **G4-3 公开券码被优惠券网站收录**（引流页避坑）：推荐每个变体单独的码 + 总次数上限 + 每人一次 + 短有效期（7–14 天），与 Shopify 折扣码的常见设置一致；需要更强防护时改 ONE_TIME 批量码（每个领取者一个），本卡先 PUBLIC。

---

## 泳道 AI：第一批动作

### AI1 第一批动作接入（L1）、内部类直接 L2、主动巡检

- **目标**：按 AI 自动化页的地图，把起始为 L1、且已有写入口的动作逐个接入动作网关；内部类（分类、分析、巡检）直接 L2；每天的主动巡检把问题连同建议动作送进收件箱；每个动作有动作编码、限额、回滚方式与一组评测样例，收件箱能批量批准。
- **前置**：N3（读工具与日报，未开工）、N2。各动作再依赖所属能力已合并：`supply.claim.submit` 依赖 S9，跟价依赖 S3 的 `SupplierCostChanged`（已有）。**拆 3 个 PR**（见步骤 8）。
- **规格**：AI 自动化页「自动化分级」（起始级别四问）、「全链路自动化地图」各表与「主动巡检」、「智能体架构 → 角色」「护栏」（权限、双重校验、提示注入、幂等与回滚、审计、评测、降级）、「度量」。
- **改动范围**：
  - `modules/agent`：`application/actions/` 下新动作类（见步骤 2 表格）；`application/skills/`（各技能的提示词调用与输出校验）；`application/triggers/`（事件触发：订阅 `events.supply.SupplierCostChanged`、`events.cs.*` 新工单、`events.product` 新评价、`events.supply` 异常工单开单——以各模块实际事件名为准，开工时确认）；`application/PatrolJob`（任务 `agent.patrol`）；`domain/eval/`（评测样例加载与断言）；`allowedDependencies` 在 N3 的基础上加 `"aftersale :: api"`、`"payment :: api"`、`"supply :: api"`（N3 已加 trade、product、inventory、cs、report、notification、user）。
  - 提示词：`modules/agent/src/main/resources/prompts/<skill>/v1.md`（`cs-classify`、`cs-reply-order-status`、`cs-reply-general`、`review-moderate`、`review-reply`、`supply-triage`、`pricing-follow`、`dispute-evidence`、`recon-explain`、`patrol-summarize`）与 `__agent__` 迁移登记；动作初始策略迁移 `V<领号>__agent__ai1_action_policies.sql`。
  - 评测样例：`modules/agent/src/test/resources/evals/<action 或 skill>/*.json`（每个 ≥ 8 条：输入快照、期望的结构、必须 / 禁止出现的内容、期望级别结果）；`modules/agent/src/test/java/.../eval/EvalSuiteTest`。
  - `web/web-admin`：N2 的 `InboxAdminController` 已有批量批准；本卡加 `agent/PatrolAdminController`（巡检结果与规则开关）；admin-web `pages/agent/InboxPage.tsx` 加按动作 / 角色筛选与批量批准的全选。
  - 测试：app `AgentActionsIntegrationTest`、`AgentPatrolIntegrationTest`。
- **步骤**：
  1. **范围判定**：地图里起始 L1 的动作，按「是否已有写入口」与「是否已由别的卡登记」分三类——别的卡已登记的（`listing.publish` X3、`listing.delist` / `listing.retitle` X4、`post.publish` G2）**本卡不重复**；没有写入口的（风控订单放行：订单级没有放行接口，只有改址复核的 `SellerFulfillmentApi.releaseRiskHold`）列入「不做」；其余见下表。
  2. **动作表**（级别为迁移写入的起始值；限额键由动作的 `LimitSpec` 定义；全部 `self.vsmall.2c` 一行，子身份继承）：

     | 动作编码 | 角色 | 写入口 | 起始 | 限额 | 回滚 |
     |---|---|---|---|---|---|
     | `pricing.follow-cost` 成本变动后跟价 | 定价员 | `PriceSellerApi.changePrices` + `confirmChanges`（`ChangeSource.AGENT`） | L1 | `maxPctPerChange: 0.05`、`perOfferPerDay: 1`；毛利不低于 `selection.margin.floor`；低于成本护栏照常走价格审批 | 改回原价（记原价） |
     | `cs.reply.order-status` 订单状态类回复 | 客服 | `OpsCaseApi.addNote(caseNo, content, visibleTo = REQUESTER)` | L1 | `perDay: 200`；回复只引用工具查到的订单与政策；买家要求转人工即不生成 | 不可撤回（对外可见），只能补一条更正——标「不可回滚」 |
     | `cs.reply.general` 其他工单回复 | 客服 | 同上 | L1（目标仍 L1） | `perDay: 100` | 不可回滚 |
     | `review.moderate` 评价审核（只自动通过） | 客服 | `CustomerReviewModerationApi.decide`（只允许 APPROVE；AI 判拒绝时转人，不生成拒绝动作） | L1 | `perDay: 500` | 改回待审（若 api 支持，开工时确认；不支持则标不可回滚） |
     | `review.reply` 评价回复 | 客服 | `CustomerReviewModerationApi.reply` | L1 | `perDay: 50` | 不可回滚 |
     | `supply.exception.retry` / `supply.exception.switch-source` 供应链工单分诊 | 订单管家 | `SupplyExceptionApi.resolve`（RETRY / SWITCH_SOURCE；涉及退款的类型一律不生成） | L1 | `perDay: 100` | 不可回滚（标明） |
     | `aftersale.logistics-remedy` 物流异常补发或退款 | 订单管家 | `AftersaleAdminApi.createOnBehalf`（RESHIP / REFUND_ONLY） | L1 | `maxAmount: 30.00`、`perBuyerPerMonth: 1`、`perDayAmount: 300.00` | 不可回滚（涉及钱，AI 自动化页「做了就收不回」） |
     | `dispute.evidence.prepare` 拒付证据整理 | 客服 | `PaymentAdminApi.saveDisputeEvidence`（只保存草稿，**提交 `submitDisputeEvidence` 永远人工**） | L1 | `perDay: 20` | 删除草稿 |
     | `supply.claim.submit` 向供应商提交索赔（已完成，#915–#917） | 订单管家 | `SupplyClaimApi.submit`（S9） | L1 | 金额 ≤ 采购成本（S9 已校验）、证据齐全（实现：证据可空、批准人补，#915） | `cancelClaim`（供应商受理前；受理后不可回滚） |
     | `promotion.plan` 促销与优惠券方案 | 营销员 | 无写入（只出方案） | L0 | — | — |

  3. **内部类直接 L2**（不对外、不涉及钱，AI 自动化页「内部类直接 L2」）：`cs.classify`（工单分类、摘要、关联订单，写工单内部字段——经 `OpsCaseApi` 的内部备注或标签接口，开工时确认）、`recon.explain`（对账差异原因说明，S9 的 `supply_recon_diff` 与 payment `reconcile_diff` 的备注，只出说明不调账）、`patrol.summarize`（巡检摘要）。这些也经网关登记（级别 L2、`shadow = 0`、限额宽松），保证审计与总开关一致。
  4. **触发**：事件触发器只做「准备」——收到事件 → 调读工具（N3）取上下文 → 调技能（`AiCompletionApi`）→ 校验（数字由代码重算、引用对象必须能查到，AI 自动化页「双重校验」）→ `ActionGatewayApi.submit`（`taintedInput = true`：买家留言、评价正文、供应商返回文本都算外部文本，网关保证不高于 L1）。触发器失败只记日志与指标 `shop.agent.trigger{skill, outcome}`，不影响原业务。
  5. **主动巡检**（`agent.patrol`，worker 每天洛杉矶 06:40）：AI 自动化页六类巡检各一个 `PatrolRule`（数字全部来自各模块 api 或报表接口，代码判定是否异常）：有流量没转化 / 转化突降（analytics 与 X1 的 `ProductTrafficApi`）、毛利低于底线 / 成本持续上涨（product 价格与 supply 成本）、畅销品库存将尽 / 长期缺货（inventory）、超时未发货 / 未签收 / 未处理的订单与工单（trade、cs，复用现有待办计数 `TodoCountApi`）、退货率差评率异常（X4 的只读 api 合并后接入，之前跳过）、外部服务花费异常（`agt_ai_call` 与供应链调用指标）。每条发现写收件箱（类型 SUGGESTION，带建议动作的预填输入，人一键转为对应动作）；同一对象同一规则 7 天内不重复。AI 只给发现写一句话摘要（`patrol.summarize`，L2），AI 不可用时只有规则结果。
  6. **评测**（AI 自动化页「评测」；N1 的「不做」留给本卡）：`EvalSuiteTest` 对每个技能读样例 → 用 claude-mock 的确定输出或录制的真实输出跑「校验 + 网关」全链路，断言：结构化输出合法、禁止内容不出现（个人信息、未查到的订单号、承诺性措辞）、级别结果符合期望（例如外部文本输入不会到 L2）。**对桩只能验证结构与护栏，不能验证回复质量**；真实模型的评测用 `-Deval.live=true` 手动跑（需要 key，结果写 `docs/demos/platform-spi/ai1-eval-<日期>.md`），改提示词或换模型前必须跑一次真实评测并对比上一次，不达标不上线。
  7. **批量批准**：收件箱按动作与角色筛选，全选当前页批量批准（N2 的 `InboxApi.batchApprove`，每条重新 `validate`，单条失败不影响其他，返回逐条结果）。
  8. **拆分**：PR ①评测框架、巡检、`cs.classify`、`cs.reply.*`、`review.*`；PR ②`pricing.follow-cost`、`supply.exception.*`、`supply.claim.submit`（S9 合并后）、`recon.explain`；PR ③`aftersale.logistics-remedy`、`dispute.evidence.prepare`、`promotion.plan`。每个 PR 独立的设计变更行与验收。
  9. 开关（0）：`agent.triggers`（全部事件触发器总开关）、`agent.trigger.<skill>`（逐个）、`agent.patrol`。
- **验收**：
  - 每个动作：`AgentActionsIntegrationTest` 一组用例——L1 提交后不生效、收件箱一条、批准后生效；限额（`maxPctPerChange`、`maxAmount`、`perBuyerPerMonth` 等）超出时被拒或转收件箱并标记；有回滚的批准后 `rollback` 能恢复（价格改回原价）；不可回滚的在 `agt_action_def` 标明（主计划验收「每个动作有动作编码、限额定义、回滚方式、一组评测样例」逐项断言 `ActionRegistry` 里每个动作四项齐全）。
  - `taintedInputNeverAutoExecutes`：把 `cs.reply.order-status` 策略配成 L2 → 来自买家留言的提交仍进收件箱。
  - `inboxBatchApprove`（主计划验收）：5 条 PENDING 批量批准，其中 1 条重新 `validate` 失败 → 4 条执行、1 条带原因留在收件箱。
  - `AgentPatrolIntegrationTest`（主计划验收「巡检结果进入收件箱」）：造一个超时未发货订单与一个毛利低于底线的商品 → 跑 `agent.patrol` → 收件箱两条 SUGGESTION，带建议动作；再跑一次不重复。
  - `EvalSuiteTest`：每个技能 ≥ 8 条样例全部通过（对桩）；缺样例的动作让测试失败（防止新动作漏评测）。
  - `aiDownRulesStillRun`：claude-mock 503 → 巡检照常出规则结果、摘要为空；触发器不生成动作、原业务不受影响。
  - 前端 `InboxPage.test.tsx`（筛选、全选批量批准、逐条结果）。
  - **待 Claude API key 与预算到位后复演**：每个技能跑一次真实评测，记录采纳预估与成本（每订单 AI 成本，AI 自动化页「度量」）；复演前只记「对桩通过」。
- **不做**：升级到 L2 与影子期报告、自动降级（AI2）；限额内的钱与上新（AI3：小额补偿、测款上架、付费推广）；风控订单放行（没有写入口，需另开卡给 trade 加订单级放行）；告警分诊与运维处置（没有告警事件源接入 agent，以后）；客服回复的「AI 生成」标识（等律师答复，见待定 AI1-2）；手机推送。
- **并行与冲突**：与 X4、G3、G4 并行。`modules/agent/package-info.java` 与 G1、N3 同文件只追加；各业务模块不改（只调现有 api）——若某个写入口不存在或语义不符，**停工上报**，不在本卡给别的模块加写接口。
- **待定**：
  - **AI1-1 限额初始值**（需要你决定，主计划「需要你处理的事项 → 限额初始值」）：表中数值是推荐的起步值（跟价 ±5%、补发或退款单笔 $30 / 每买家每月 1 次 / 每日 $300、评价自动通过每日 500），参考 Amazon 卖家常见的自动化规则与 AI 自动化页护栏；上线后按影子期数据调整。
  - **AI1-2 客服回复是否标明 AI 生成**（律师清单）。推荐在确认前 AI 回复一律 L1（人批准后以客服身份发出，与人工回复无区别），确认后若需标注，在回复模板加一行披露。
  - **AI1-3 订单级风控放行没有写入口。** 地图里「风控命中订单的放行或取消」起始 L1；现有只有取消（`OpsOrderApi.cancelByOps`）与改址复核的放行。推荐本卡只接「取消建议」（L1，`cancelByOps`），放行另开卡在 trade 加订单级 `releaseRiskHold` 后再接；或者你决定这一项保持人工。
  - **AI1-4 内部类动作要不要也经网关。** 推荐经网关（级别 L2），好处是审计、总开关、影子模式统一；代价是多一行 `agt_action_run`。不经网关则总开关管不到它们。

---

## 待定清单（汇总）

「决定方」：用户 = 需要你拍板（采购、法务、业务取值）；总控 = 技术取舍，由总控决定后写进开头「总控决定」。

### 需要用户决定

| 编号 | 卡 | 现象 | 推荐 |
|---|---|---|---|
| G3-2 | G3 | 聚合发布服务未选定，阻塞聚合接入包与账号开通 | 主用 Ayrshare Premium（$149/月）、备用 Zernio（约 $6/月），上线前两周对比试用；Postiz Cloud 作第三候选 |
| S5-5 | S5 | CJ 沙箱账号；预发与生产须是不同 CJ 账号（每个 Webhook 主题只能一个回调地址）；账号等级决定 QPS | 开通沙箱 1 个、正式账号 2 个（预发、生产）；先 Free 等级，大促前评估升级 |
| AI1-1 | AI1 | 动作限额初始值 | 按卡内表格起步，影子期后调整 |
| X2-3 | X2 | STANDARD 档是 Opus（单价约 Sonnet 2 倍），选品成本按 Sonnet 估算；AI 月预算 | 选品子预算 120 美元 / 月；是否把 STANDARD 换成 Sonnet 由你按总预算定 |
| X2-4 | X2 | 一期重点品类、毛利底线、获客成本假设、每日推荐数 | 默认 30% 毛利底线、$3 获客成本、5% 退货预留、每日 30 个；品类先限 3–5 个大类 |
| X3-2 | X3 | 发品协议审核不受第二审核人开关约束，影响现有 Agent 发品与开放接口 | 把开关同样用于发品协议审核（审核人 ≠ 提交人）；不改则改选品页写法 |
| G1-2 | G1 | 货源图片能否用于社媒（律师） | 默认只许站内，社媒逐家确认后放开 |
| AI1-2 | AI1 | 客服回复是否标明 AI 生成（律师） | 确认前 AI 回复一律 L1 人批准 |
| AI1-3 | AI1 | 订单级风控放行没有写入口 | 只接取消建议；放行保持人工或另开卡 |
| S9-2 | S9 | CJ 预充值入账方式（会计） | 预付账款：充值借 `SUPPLIER_PREPAID`、采购付款贷 `SUPPLIER_PREPAID` |
| S9-3 | S9 | CJ 索赔时限与证据要求（需登录 CJ 政策页） | 系统 30 天兜底提醒，作业标准售后完成后 7 天内提交 |
| G3-3 | G3 | Meta、TikTok 自有开发者应用 | 现在申请，审核通过后评估直连 |

### 需要总控决定

| 编号 | 卡 | 现象 | 推荐 |
|---|---|---|---|
| W4-1 | 全部 | 波次 4 是新增功能，但 X1、X2、X3、X4、G1、S5、S9 都要在现有模块里只追加 api 或枚举（product `ClientType`、supply、analytics、search、trade、aftersale） | 新模块、新包、新契约可在开关关闭下随时合并；改现有模块的部分须在 12/11 前合并，否则推迟到上线稳定两周后（同主计划冻结前取舍规则）；冻结期（12/18–1/18）不合并波次 4 的任何 PR |
| W4-2 | X3、X4、G2、AI1 | 动作放 agent 会成环（agent → selection → agent） | 已依赖 `agent :: api` 的业务模块在本模块实现 `AgentAction`，其余放 agent；改 N2 的 `modules/agent/CLAUDE.md` 约定 |
| W4-3 | S5、G3 | 运行时 `CallBudget` 恒为 unlimited，`qps_limit` / `daily_budget` 不执行 | 包按 `CallBudget` 申请 + 包内进程内限速兜底；单开「统一计量」卡（A9、N1-2）在运行时接 Redis 预算 |
| X1-1 | X1、X2 | AI 契约没有服务端工具（web_search），网页搜索来源与 AI 报告都要用 | `shop-spi-ai` 1.1 加可选服务端工具，网页搜索来源做成 selection 平台默认提供方；由 X1 执行 |
| X1-2 | X1 | 站内、人工来源拿不到平台 api，不能是接入包 | 做成 selection 平台默认提供方，改选品页模块表 |
| X1-3 | X1、X4 | analytics 没有按商品的数据 | analytics 加 `ProductTrafficApi` 与 `ana_order_offer` 快照，与 K2 错开合并 |
| X1-4 | X1 | 人工导入的开放接口与 MCP | 一期只做后台表单与 CSV |
| X2-1 | X2 | supply 没有对外运费试算 | supply 只追加 `SourceQuoteApi` |
| X2-2 | X2 | 支付手续费率不在配置里 | selection 自己的参数（2.9% + 0.30） |
| X3-1 | X3 | 发品调用方类型 | `ClientType` 加 `SELECTION` |
| X4-1 | X4 | 在 trade、aftersale、supply 加只读 api | 只追加只读接口，按 W4-1 安排 |
| X4-2 | X4 | 复盘毛利口径 | 销售额 − 优惠分摊 − 采购实付；S7 打开后与账本对账 |
| X4-3 | X4 | 评价按款汇总 | 直接用款级评分 |
| S5-1 | S5 | CJ 订单 id 变化留下重复的活订单（`(po_id, ext_order_id)` upsert） | 旧行置 REPLACED，核心改约 20 行，放 S5 |
| S5-2 | S5 | 供应商附加的包装行没有标准字段（`LineCost` 无属性） | 金额计入 `CostBreakdown.other`，不改契约 |
| S5-3 | S5 | `ORDER_CODE_EXIST` 回显已取消的订单 | 包返回 Rejected，核心换源 |
| S5-4 | S5 | `proceedFromCart` 要求同账号串行 | 运行时「包@连接」并发上限，或工单单线程处理 |
| S9-1 | S9 | 余额流水需扩契约 | `shop-spi-supply` 1.1：`PaymentPort.statement` 默认方法 + `WALLET_STATEMENT`（已完成：S9 先做缺省方法 #904，用户 2026-11-22 批准升 1.1 后补齐 #914） |
| G1-1 | G1 | 评价词表是第三套规则 | 上线后并入合规规则集 |
| G1-3 | G1 | 供应链 → 素材库 | 事件 `SourceProductImported` |
| G2-1 | G2 | 后端没有 HTML 转图片 | buyer-web `next/og` 渲染 |
| G2-2 | G2 | 审核放哪 | 收件箱即审核关口 |
| G2-3 | G2 | 活动编码规则 | `<季节><年>_<品类>`，校验格式 |
| G3-1 | G3 | OAuth 令牌不能持久化与轮换 | `shop-spi-base` 加可写凭证来源，growth 加密存储；需改 R 泳道代码 |
| G4-1 | G4 | 「暂停售卖」没有事件类型 | 下架与无库存两条路径都覆盖 |
| G4-2 | G4 | 帖子级报表靠 `utm_content` | 固定 `pv_<变体 id>` 约定 |
| G4-3 | G4 | 公开券码被收录 | 每变体一码 + 次数上限 + 每人一次 + 短有效期 |
| AI1-4 | AI1 | 内部类动作是否经网关 | 经网关（L2） |

需要回写设计文档的（各卡完成时记入 `docs/design-changes/platform-spi.md` 并同步主文档）：X1-2（选品页模块表与未来来源表）、X1-1（SPI 规范页 AI 能力、选品页「AI 分析」）、S9-1（供应链页 `PaymentPort` 代码）、S5-1 / S5-2（供应链页「Webhook 处理」第 4 条、领域模型）、G1-3（评审页 A8、供应链页方向表加 `SourceProductImported`）、G2-1（引流页「AI 内容生成」第 3 步）、G3-1（SPI 规范页凭证）、B13 已核实（评审页 B13 改为已确认）、W4-2（AI 自动化页「组成」动作所在模块）。
