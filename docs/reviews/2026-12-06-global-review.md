# 一期全局代码 review（2026-12-06）

基线 `75f12edbb`。10 路只读评审（交易计价、支付结算、履约库存、售后客服营销、商品搜索发品、底座横切、接口层、B2B 与增长、两个前端、数据库）。
**状态（2026-12-13）：高优先级 H1–H13 全部修复并合并——H2、H3、H4、H7、H8、H9（PR #339，设计变更 iteration-5 #811–#814），H1、H5、H6、H12、H13（PR #341，#815–#819），H10、H11（PR #340）；五项待决定事项用户已按推荐方案确认：决定 1（阈值，#820）、决定 2（金额不符，#821）随 PR #341 合并，决定 3（死信，#822，PR #343）、决定 5（导出上限与分页规范，#823，PR #342）已合并；决定 4（接入包公共库）用户 2026-12-08 确认建，方案见第六节，首批已合并（#843，PR #355），第二批（其余接入包的设置读取与 HMAC，#920，PR #436）2026-12-12 已合并；中优先级第 1 批（#824–#828，PR #345）已合并，第 2 批（#829–#831，PR #346）已合并，第 3 批（#832–#834，PR #347）已合并，第 4 批（#835–#836，PR #348）已合并，第 5 批（#837，PR #349）已合并，第 6 批（#838，PR #350）已合并，第 7 批（#839，PR #351）已合并，第 8 批（#840–#841，PR #352）已合并，第 9 批（#842，PR #353）已合并；2026-12-08–09 其余中优先级逐项修完（#844–#862，PR #356–#382 中各自的 PR，逐条标在第二节），中优先级全部完成。拆分（第三节）2026-12-10–11 全部完成：超大类 #871–#896、超长方法 #897–#902、前端页面 #903–#911（PR #384–#426 中各自的 PR，逐项标在第三节），均为纯重构、行为不变；清单外按 80 行标准的超长方法 2026-12-13 也已拆完（71 个，#921–#991，PR #448–#458；扫描报的另 1 个 `AlipayClient.reply` 是把字符串里的花括号算进去的误报，实际 31 行，未拆；`ListingFieldDocs` 的 TABLE 常量与 11 个 record 声明不算方法），拆分中发现的三处缺陷另行修复（#993–#995，PR #463）。补注释（第四节）2026-12-12 完成：第一批（#912，PR #429）、第二至七批（#913–#918，PR #435），梳理中发现的前端写死洛杉矶时区一并修复（#919，PR #433）。review 以来设计分页的变更 2026-12-12 已同步到 Claude Docs 主文档。** 下面每条来自读代码，没有跑测试或执行计划；标「已核」的是协调人对照代码确认过的，其余修之前先对行号。评审自己标「待核实」的沿用。

规模：后端主代码约 40 万行；超过 660 行的类 44 个，超过 80 行的方法约 80 个。

## 一、建议先修（高）

| # | 领域 | 问题 | 位置 | 改法 |
|---|---|---|---|---|
| H1 | 履约 | 发货单 / 子单进度汇总并发丢更新：同单两个包裹同时出库或签收，订单永久停在部分发货 / 未签收，无任务兜底 | `fulfillment/application/ShipmentProgress.java:170-231, 318-401, 404-424` | 先锁发货单 / 履约单行再读兄弟行；加每小时对账任务 |
| H2 | 库存（中国站） | `offer_cost` 币种写死 USD | `inventory/infrastructure/InventoryMiscMapper.java:117` | 传 `SiteContext.currencyCode()`，修正中国站已有行 |
| H3 | 供应 | 采购付款成功后 `last_action=PAID` 被 `SUBMIT` 覆盖，下一轮再次付款（是否真扣两次待沙箱确认） | `supply/application/PurchaseOrderSubmitter.java:185, 246-251, 522-525` | 已付按 `paid_at` 判断，或这两个分支不改 action |
| H4 | 增长 | 社媒发布已钉住的提供方被清空，可能换家重复发帖 | `growth/application/PublishExecutor.java:297` | 传 `t.providerCode()` 保持钉住 |
| H5 | 搜索 | 索引监听器在数据库事务里同步写 OpenSearch，慢时占满监听额度 | `search/application/SearchIndexListener.java:36-97` | 改 `NOT_SUPPORTED`，先写索引再登记 |
| H6 | 底座 | 调 AI 的监听器（240 秒）与交易监听器共用 10 个并发额度 | `agent/application/triggers/*`，`app/.../EventListenerExecutionConfiguration.java:33-42` | 单独执行器，或监听器只落待处理行 |
| H7 | 营销 | 批量发券批次异常或重启后永久停在 RUNNING | `promotion/application/IssueBatchRunner.java:65-101` | finally 收尾 + 超时回收 |
| H8 | 商品（已核） | 图片 / 变体数超上限后仍逐张外网抓取 | `product/domain/listing/ImageChecks.java:34-46`，`VariantChecks.java:44` | 超限只记 Issue，不再逐张检查 |
| H9 | 商品（已核） | 批量上下架 / 封禁单事务，一行版本冲突整批回滚，且无数量上限 | `product/application/offer/OfferShelfService.java:208-233, 282-299, 368-387` | 逐个独立事务收集 failed；入口限 200 |
| H10 | 前端（中国站） | 后台写接口币种写死 USD，买家端残留 USD / en-US | `admin-web/src/pages/price/priceApi.ts:18,27`、`aftersale/aftersaleApi.ts:22` 等；`buyer-web/.../orders-view.tsx:594` 等 | 共用金额格式化，币种取站点 / 金额对象 |
| H11 | 前端 | 买家订单列表只取前 20 条，无翻页 | `buyer-web/src/components/trade/orders-view.tsx:46-56` | 加载更多 |
| H12 | 数据库 | 缺索引：`package(tracking_no, direction)`（扫码出库带锁扫表）、`package(claimed_tracking_no)`、`order_allocation(source_biz_no)`、`aftersale_order(pay_no)` / `(parent_order_no)`、`service_work_order(fulfillment_no)` / `(buyer_id)` | `ShipmentProgress.java:85`、`TrackingService.java:432`、`StockReturns.java:232`、`AftersaleOrderMapper.java:194` | 一个前向迁移；版本号须大于 `202612229790`（根 CLAUDE.md 的号已过时） |
| H13 | Agent | 扫描型触发器对不提交的判定不留痕，每轮重复调模型，只扫前 50 条（开关缺省关） | `agent/application/triggers/ReviewTriggers.java:71-104` 等 | 落运行记录、翻页、每轮预算 |

## 二、中优先级（按领域）

**交易**
- （已修 #830）自动完成暂停标记与原因表并发失配：`OrderCompletionService.java:100-150`，入口先 `lockOrder`。
- （已修 #844）改地址重算运费把赠品算进去：`AddressChangePlanner.java:271-345`（改金额结果，要补用例并回写设计）。
- （已修 #845，核实属实）实付 0 的子单任一退款即整单关闭：`OrderProgressMapper.java:228-233`。
- （已修 #846）监听事务内调税务渠道 / 嵌套 REQUIRES_NEW：`OrderFollowUpListener.java:96`、`OrderTaxReverseListener.java:64`、`DisputeTaxReverseListener.java:89`。
- （部分已修 #841：跨模块读已挪到锁库存之前；时段续期依赖付款时限、逐行写改批量收益有限，不做）落单拿库存锁后仍做跨模块读与逐行写：`OrderPlacementService.java:239` 之后。
- （已修 #847）限购规则无缓存、逐行 SUM；买家订单列表每卡多次查库：`PurchaseLimitService.java:120-205`、`BuyerOrderService.java:104-118`。
- （已修 #821）支付成功但金额不符只打日志：`OrderPaymentListener.java:94-106`（是否自动退款需用户定）。

**支付**
- （已修 #848）人机验证令牌只判非空：`CheckoutPaymentService.java:530-534`，交易只转交校验过的令牌，需要验证时停在 prepare。
- （已修 #825）接入包不可用时在途退款判失败：`RefundEngine.java:58-61, 211-216`，把 `PROVIDER_UNKNOWN` 归入可重试。
- （已修 #840）关单与发起支付并发、pay_no 锁 30 秒短于锁内渠道耗时：`CheckoutPaymentService.java:166-179, 318-398`，建尝试时库内行锁复查。
- （部分已修 #831：同幂等键金额不同时告警；另两项未做）支付宝本地取消后漏通知无兜底；长期 PENDING 的退款无时限告警；同幂等键不核对金额：`PayTransactionMapper.java:173-178`、`RefundEngine.java:241-249, 101-104`。
- （已修 #825）日对账只捕获 BizException，前一渠道失败后面不跑：`ReconcileJob.java:62-74`。

**履约 / 库存**
- （已修 #849）`cancelWorkOrders` 遇合并回收工单必冲突（当前无调用方）：`ServiceAppointmentService.java:136-146`。
- （已修 #835）服务预约按 UTC 判「今天」：`ServiceAppointmentService.java:813, 1053`、`WorkOrders.java:541, 679`、`ServiceSlots.java:132`。
- （已修 #850）资质扫描与停派是无上限大事务：`ServiceAppointmentService.java:1051-1082`。
- （已修 #851，终态码仍待对手册）快递鸟把限流 / 配置故障判成终态：`KdniaoShippingProvider.java:293-302, 393-399`（终态码待对手册）。
- （已修 #852）读后无条件 UPDATE：`DeliveryControl.java:606`、`WorkOrders.java:1086, 1176`。
- （已修 #853）包裹无「已签收」终态，丢件判定与轮询随历史增长（已 EXPLAIN，改为正向列举未终结状态走索引）：`TrackingService.java:474, 556`。

**售后 / 客服 / 营销 / 发票**
- （已修 #827）首扫即退失败回滚整条首扫事件：`AftersaleEventListener` `on(ReturnShipmentScanned)`、`ReturnFlow.java:494-497`。
- （已修 #839）节点超时处理失败无退避、每分钟原样重试：`AftersaleTimeoutService.java:52-167`。
- （已修 #820）中国站沿用美元阈值，另有写死阈值：`ReturnPolicyEngine.java:87-92`、`ApprovalPolicy.java:15`、`CompensationService.java:56-57`（人民币数值需用户定）。
- （已修 #829）安抚 30 天累计可并发绕过：`CompensationService.java:156-188`。
- （已修 #826）开票「超时 + 查无」无限循环：`InvoiceProcessor.java:195-202, 272-278`。
- （已修 #854）售后列表逐行查明细（N+1）：`AftersaleViews.java:98-104`。

**商品 / 搜索 / 开放接口**
- （已修 #829）`review_stat` 并发重算丢更新：`ReviewStore.java:714-741`。
- （已修 #855）开放接口先读完请求体才判 256KB；公开接口与鉴权失败无限流：`ListingOpenController.java:82/99`、`ApiKeyInterceptor.java:56-68`。
- （已修 #856）评价列表 N+1、索引回查逐产品查库、品牌 + 型号匹配只取无序前 500 行：`CustomerReviewService.java:427-432`、`OfferInternalService.java:378-419`、`CatalogListingConverter.java:296-300`。
- （已修 #833）事务内删对象存储：`ReviewCore.java:136-155`。

**底座 / 接口层**
- （已修 #824）入口幂等：业务成功后回写 Redis 失败会释放 Key：`BuyerIdempotency.java:39-56`、`AdminIdempotency`、`OpenIdempotency.java:50-57`，照 `B2bIdempotency` 收成一份。
- （已修 #834、#842：清理语句的索引已补；consumed_event、channel_event、supply_inbox 保留 30 天，可配置）`consumed_event`、`channel_event` 等只增不删；清理语句自身缺索引（`auth_session.expires_at`、`otp_challenge.created_at`、`notification_send_log.created_at`）。
- （已修 #822）事件发布登记无放弃路径、清理不分批：`EventPublicationMaintenanceJob.java:66-105`（死信是设计变更）。
- （已修 #828、#860：客服三个任务逐条隔离；`CancelProcessor`、`PoReconciler`、`DailyChannelStatsService` 改游标扫完）多个任务队头阻塞或无逐条隔离：`CancelProcessor.java:76-150`、`PoReconciler.java:70,158`、`CaseSlaService.java:106-214`、`CsRetentionJob.java:60-80`、`DailyChannelStatsService.java:100-128`、`CaseAutoCloseJob.java:70` 等。
- （已修 #836；中国站代改地址的区县与区划码未带）后台代改地址 / 供应商虚拟仓写死 US：`OrderAdminController.java:424-445`、`SupplierAdminController.java:238`。
- （部分已修 #836：隐私导出上限提到一万条并在超出时报错；支付结果页未做）隐私导出静默截断 500 条；支付结果页轮询翻订单列表找子单：`PrivacyExportAssembler.java:38-39`、`OrderController.java:270-296, 377-379`。
- （已修 #832）赔付「改人工打款」展示与执行判定不一致：`CaseController.java:123-124` 对 `CompensationService.java:316-331`。

**B2B / Agent / 选品 / 报表**
- （部分已修 #837：预算累加不再丢；`submitBatch` 未做）`submitBatch` 先调服务商再落库；AI 预算累加乐观锁失败静默丢弃：`AiModelGateway.java:280-326`、`AiBudget.java:74-89`。
- （已修 #857）选品流水线认领不看状态：`PipelineRepository.java:99-138`。
- （已修 #837：上限可配，缺省 20000）B2B 图片哈希缓存超过 5000 条后全部失效：`SiteMediaCache.java:23-58`。
- （已修 #858）财务报表 366 天子单逐行进内存：`CrossModuleQueries.java:97-247`。

**前端**
- （已修 #838）结算页排队操作带过期版本号：`checkout-view.tsx:143-146`、`lib/use-page.ts:19-32`。
- （部分已修 #838：已加出错页，路由按需加载未做）后台无错误边界、路由全静态引入：`admin-web/src/router.tsx`。
- （已修 #838）买家取消订单无二次确认；加购失败显示成功样式：`orders-view.tsx:230-290`、`add-to-cart.tsx:97-184`。
- （已修 #859：查询失败全局提示；#861、#862：提交按钮加载态，全部页面）后台 76 个提交按钮无加载态、约 70 个页面查询失败显示空表。

## 三、拆分清单（2026-12-10–11 已全部拆完，各项标“已拆 #N”）

纯重构、行为不变，按体量排：
- （已拆 #871）`WorkOrders`（1315）→ Store / Views / Creator / Scheduling / Dispatch / Execution。
- （已拆 #872）`ChatReplyRules`（1108）→ 门面 + 7 个规则类（正则不能动，靠 `blocked.tsv` / `safe.tsv`）。
- （已拆 #873）`CheckoutApplicationService`（1103）→ Submit / Payment / PaymentRisk / SubmitResultQuery。
- （已拆 #874）`ServiceAppointmentService`（1083）→ 按接口 5 个类。
- （已拆 #875）`StaffImportCommand`（917）→ 按子命令 5 个类。
- `PurchaseOrderRepository`（886，已拆 #876）、`CheckoutPaymentService`（871，已拆 #877）、三个支付 Provider（约 800，已拆 #878–#880）、`CatalogImporter`（已拆 #881）、`SpecSheetImporter`（已拆 #882）、`OpportunityService`（已拆 #883）、`CartService`（已拆 #884）、`ReviewStore`（已拆 #885）、`DeliveryControl`（已拆 #886）、`AiModelGateway`（已拆 #887）、`ReturnFlow`（已拆 #888）、`PostingRules`（已拆 #889）、`CrossModuleQueries`（已拆 #890）、`ReconcileService`（已拆 #891）、`RefundFlow`（已拆 #892）、`BuyerAftersaleService`（已拆 #893）、`ItemSearcher`（已拆 #894）、`OfferService`（已拆 #895）、`PassportOidc`（已拆 #896）。
- 超长方法：`ReturnFlow.inspect`（160，现 `ReturnInspection.inspect`，已拆 #897）、`PostService.createDraft`（163，已拆 #898）、`SkillOutputCheck.check`（155，已拆 #899）、`FinanceReportService.exportCsv`（155，已拆 #900）、`ListingMcpTools.register`（143，已拆 #901）、`PriceResultAssembler.assemble`（124，已拆 #902）等；清单外 80 行以上的 71 个已拆 #921–#991（PR #448–#458，#992 误报未用）。
- 前端：`CandidateDetailPage`（已拆 #903）、`TagsPage`（已拆 #904）、`ListingEditor`（已拆 #905）、`OffersPage`（已拆 #906）、`SearchOpsPage`（已拆 #907）、`ServicePages`（已拆 #908）、`AftersalePage`（已拆 #909）、`checkout-view`（已拆 #910）、`orders-view`（已拆 #911）。

注意：监听器类名决定发布登记的监听 id，带 `@ApplicationModuleListener` 的方法不要搬类；修缺陷与拆分分两个提交。

## 四、缺注释

各路共列出约 120 处关键逻辑缺注释或注释过期（如多处仍写 America/Los_Angeles、`UnpaidQuota.java:17`、`LogisticsWebhookService.java:82`）。明细未落到本文件，补注释时按上面各类重新过一遍。

- 第一批（#912，PR #429）：后端注释里的“洛杉矶 / America/Los_Angeles”统一改为站点业务日时区；`UnpaidQuota`（校正任务已存在）、`LogisticsWebhookService.receive`（缺事件 id、整批应答状态）补正。
- 第二至七批（#913–#918，PR #435）：领域层与应用层 60 行以上、没有方法注释的 116 个方法补 Javadoc（按模块分六个提交）。还没补的：约 198 个没有类注释的类，以及 40–60 行的较短方法；以后改到相关代码时顺手补。
- 前端写死洛杉矶时区（中国站日期差一天）与后台“洛杉矶”提示文案：改按站点业务日时区（#919，PR #433）。

## 五、需要用户决定（2026-12-07 已全部按推荐方案确认）

- 中国站金额阈值：阈值一律可配置；人民币初始值免退 20、首扫即退 300、面单费 10、强制退款复核 2000、安抚累计 200、单笔赔付 20000、签收 3000、保价 1000（#820，已实现）。
- 支付成功但金额不符：不自动退款，订单不推进，开 P1 系统工单转人工并告警（#821，已实现）。
- 事件发布登记：引入死信（补投超过上限转入死信表、告警、后台查看与重投），清理分批（#822，PR #343 已合并）。
- 支付包、物流包重复代码：上提到不属于契约的接入包公共库，不升契约版本（2026-12-07 盘点后曾建议不建；用户 2026-12-08 确认建，方案见第六节，设计变更 iteration-5 #843）。
- 买家端页码分页：回写规范；导出保留同步、加行数上限，异步导出放二期（#823，PR #342 已合并；行数上限原来已有、写死 10000，改为运行参数 `admin.export.max-rows`）。

## 六、接入包公共库方案（决定 4，用户 2026-12-08 确认建；#843）

**盘点**：六个支付、物流包（stripe、paypal、alipay、wechatpay、easypost、kdniao）约 7,500 行，绝大部分是各家协议的报文与状态映射，不该合并。逐字或几乎逐字重复的只有下面四组（约 150 行）；同样的写法在其余接入包里也有（设置读取 18 个文件、HMAC 与常量时间比较 4 个包），列为后续批次。

| 组 | 现状 | 公共库里的写法 |
|----|------|----------------|
| 连接参数读取 | `longSetting` 在 alipay、paypal、stripe、wechatpay 各一份；`present` / `required` 在 alipay、wechatpay 各一份；`duration`（纯数字按毫秒、否则 ISO-8601）在 easypost；`baseUrl` 去末尾斜杠在 wechatpay（`/$`）与 easypost（`/+$`） | `PluginSettings`：`nonBlank`、`present`、`required(ctx, key, 渠道名)`（异常仍是 `SpiException.authFailed("<渠道名> setting missing: <key>")`）、`longValue`、`duration`、`baseUrl`（统一去掉末尾所有斜杠） |
| RSA-SHA256 | alipay `AlipayCrypto` 与 wechatpay `WechatPayCrypto` 的 `privateKey` / `publicKey` / `pemBody` / `sign` / `verify` 逐字相同，只差异常消息；alipay 多剥 `BEGIN RSA …` 头 | `RsaSha256`：密钥解析的异常消息由调用方传入（各包消息不变）；PEM 头取两者的并集（wechatpay 多接受带 `RSA` 字样的头，PKCS#1 内容照样解析失败、报同样的错） |
| 按码点截断 | alipay、wechatpay 的 `limit`，wechatpay 发货信息的 `truncate` | `PluginText.limitCodePoints`（null 安全） |
| 常量时间比较 | easypost、kdniao 的签名比较 | `PluginDigests.constantTimeEquals`（两边按 UTF-8 字节比，任一为 null 为 false） |

不进首批：HTTP 客户端构建（各包超时、重定向、版本配置不同）、各家签名串拼法、金额换算（各家币种与精度规则不同）。

**放在哪、怎么打包**

- 模块 `plugins/shop-plugin-kit`（artifactId `shop-plugin-kit`，父 POM `shop-plugins-parent`），包名 `com.yuanyuan.pluginkit`。不放 `shop-spi-base`：契约只放类型不放实现，放进去就成了平台共享类，改一行要升契约版本。
- **随包私有**：接入包以普通依赖引用，并列进 `privateArtifacts`，打进各包的 `lib/`。运行时类加载器是自己优先（bmf `self-first`），`com.yuanyuan.pluginkit` 不在共享白名单里，所以每个包用自己 `lib/` 里那一份，平台 classpath 上没有它；不能写 `provided`（会 `NoClassDefFoundError`），也不进共享白名单（否则又成了跨包共享的版本耦合）。
- 公共库自己只依赖 `shop-spi-base`（`provided`，用 `CallContext`、`SpiException`），没有第三方依赖、不起线程。

**要改的构建与门禁（四处）**

1. 依赖放行：`plugins/pom.xml` 的 Enforcer `plugin-dependencies` 放行 `com.yuanyuan:shop-plugin-kit`；违规夹具测试 `PackageDependencyRulesTest` 照旧证明其他 `com.yuanyuan` 依赖会失败。
2. 镜像收集：`scripts/collect-plugins.sh` 只收有 `META-INF/services/com.yuanyuan.bmf.plugin.BusinessPlugin` 的模块（公共库不是包，没有产物目录）。
3. 契约测试（TCK）：`PackageChecks` 新增「随包私有的支持库」一类，包的类可以引用 `com.yuanyuan.pluginkit.`，但要求包的 `lib/` 里带着 `shop-plugin-kit-*.jar`，否则报错（防止有人误写成 `provided`）；与共享白名单 `ALLOWED_PLATFORM_PREFIXES` 分开，不改其含义。`PackageChecksTest` 补违规用例。semgrep `spi-package-sandbox.yml` 按 `plugins/**/src/main` 已覆盖公共库（它跑在包的类加载器里，同样不能起线程）。
4. 门禁改动范围：`scripts/ci/change_scope.py` 把 `plugins/shop-plugin-kit` 当全局（缺省加载的 stripe、paypal 依赖它）；`plugins/` 已在镜像相关前缀里，不用改；`scripts/baseline/needs_baseline.py` 把它算进交易主链路（美国站支付包依赖它）；对应的 `test_change_scope.py` 补用例。

**迁移**：六个包改用公共库，各包的异常消息、日志、对外行为逐字不变（已有测试断言不改）；kdniao 的整数参数读取是“非法值回落缺省”，语义不同，不迁。改动走全量门禁并重建镜像。规范页“商业能力 SPI 与业务身份规范”的“打包与依赖方向”、`plugins/CLAUDE.md` 同步改。

**第二批（#920）**：其余接入包改用公共库——12 个包里 `ctx.setting(k).filter(非空白)` 一律改为 `PluginSettings.nonBlank`；cj、tax-stripe、ayrshare、zernio、youtube、paypal 的根地址、超时、整数参数，nuonuo、aliyun-sms 的 `present`；公共库新增 `PluginDigests.hmac`，nuonuo、aliyun-sms、easypost、cj、support-stub 的 HMAC 与 cj、support-stub 的常量时间比较改用它。公共库 `baseUrl` 另去首尾空白。不迁：kdniao、nuonuo 的整数参数（非法值回落缺省）、smtp 的设置读取。至此第六节完成。
