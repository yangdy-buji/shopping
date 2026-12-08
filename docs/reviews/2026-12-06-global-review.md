# 一期全局代码 review（2026-12-06）

基线 `75f12edbb`。10 路只读评审（交易计价、支付结算、履约库存、售后客服营销、商品搜索发品、底座横切、接口层、B2B 与增长、两个前端、数据库）。
**状态（2026-12-07）：高优先级 H1–H13 全部修复并合并——H2、H3、H4、H7、H8、H9（PR #339，设计变更 iteration-5 #811–#814），H1、H5、H6、H12、H13（PR #341，#815–#819），H10、H11（PR #340）；五项待决定事项用户已按推荐方案确认：决定 1（阈值，#820）、决定 2（金额不符，#821）随 PR #341 合并，决定 3（死信，#822，PR #343）、决定 5（导出上限与分页规范，#823，PR #342）已合并；决定 4（接入包公共库）盘点后建议不建，等用户确认，代码未动；中优先级第 1 批（#824–#828，PR #345）已合并，第 2 批（#829–#831，PR #346）已合并，第 3 批（#832–#834，PR #347）已合并，第 4 批（#835–#836，PR #348）已合并，第 5 批（#837，PR #349）已合并，第 6 批（#838，PR #350）已合并，第 7 批（#839，PR #351）已合并，第 8 批（#840–#841，PR #352）已合并，第 9 批（#842：技术表保留 30 天）在 PR 中，其余中优先级、拆分与补注释未开始。** 下面每条来自读代码，没有跑测试或执行计划；标「已核」的是协调人对照代码确认过的，其余修之前先对行号。评审自己标「待核实」的沿用。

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
- 改地址重算运费把赠品算进去：`AddressChangePlanner.java:271-345`（改金额结果，要补用例并回写设计）。
- 实付 0 的子单任一退款即整单关闭（待核实）：`OrderProgressMapper.java:228-233`。
- 监听事务内调税务渠道 / 嵌套 REQUIRES_NEW：`OrderFollowUpListener.java:96`、`OrderTaxReverseListener.java:64`、`DisputeTaxReverseListener.java:89`。
- （部分已修 #841：跨模块读已挪到锁库存之前；时段续期依赖付款时限、逐行写改批量收益有限，不做）落单拿库存锁后仍做跨模块读与逐行写：`OrderPlacementService.java:239` 之后。
- 限购规则无缓存、逐行 SUM；买家订单列表每卡多次查库：`PurchaseLimitService.java:120-205`、`BuyerOrderService.java:104-118`。
- （已修 #821）支付成功但金额不符只打日志：`OrderPaymentListener.java:94-106`（是否自动退款需用户定）。

**支付**
- 人机验证令牌只判非空：`CheckoutPaymentService.java:530-534`。
- （已修 #825）接入包不可用时在途退款判失败：`RefundEngine.java:58-61, 211-216`，把 `PROVIDER_UNKNOWN` 归入可重试。
- （已修 #840）关单与发起支付并发、pay_no 锁 30 秒短于锁内渠道耗时：`CheckoutPaymentService.java:166-179, 318-398`，建尝试时库内行锁复查。
- （部分已修 #831：同幂等键金额不同时告警；另两项未做）支付宝本地取消后漏通知无兜底；长期 PENDING 的退款无时限告警；同幂等键不核对金额：`PayTransactionMapper.java:173-178`、`RefundEngine.java:241-249, 101-104`。
- （已修 #825）日对账只捕获 BizException，前一渠道失败后面不跑：`ReconcileJob.java:62-74`。

**履约 / 库存**
- `cancelWorkOrders` 遇合并回收工单必冲突（当前无调用方）：`ServiceAppointmentService.java:136-146`。
- （已修 #835）服务预约按 UTC 判「今天」：`ServiceAppointmentService.java:813, 1053`、`WorkOrders.java:541, 679`、`ServiceSlots.java:132`。
- 资质扫描与停派是无上限大事务：`ServiceAppointmentService.java:1051-1082`。
- 快递鸟把限流 / 配置故障判成终态：`KdniaoShippingProvider.java:293-302, 393-399`（终态码待对手册）。
- 读后无条件 UPDATE：`DeliveryControl.java:606`、`WorkOrders.java:1086, 1176`。
- 包裹无「已签收」终态，丢件判定与轮询随历史增长（待 EXPLAIN）：`TrackingService.java:474, 556`。

**售后 / 客服 / 营销 / 发票**
- （已修 #827）首扫即退失败回滚整条首扫事件：`AftersaleEventListener` `on(ReturnShipmentScanned)`、`ReturnFlow.java:494-497`。
- （已修 #839）节点超时处理失败无退避、每分钟原样重试：`AftersaleTimeoutService.java:52-167`。
- （已修 #820）中国站沿用美元阈值，另有写死阈值：`ReturnPolicyEngine.java:87-92`、`ApprovalPolicy.java:15`、`CompensationService.java:56-57`（人民币数值需用户定）。
- （已修 #829）安抚 30 天累计可并发绕过：`CompensationService.java:156-188`。
- （已修 #826）开票「超时 + 查无」无限循环：`InvoiceProcessor.java:195-202, 272-278`。
- 售后列表逐行查明细（N+1）：`AftersaleViews.java:98-104`。

**商品 / 搜索 / 开放接口**
- （已修 #829）`review_stat` 并发重算丢更新：`ReviewStore.java:714-741`。
- 开放接口先读完请求体才判 256KB；公开接口与鉴权失败无限流：`ListingOpenController.java:82/99`、`ApiKeyInterceptor.java:56-68`。
- 评价列表 N+1、索引回查逐产品查库、品牌 + 型号匹配只取无序前 500 行：`CustomerReviewService.java:427-432`、`OfferInternalService.java:378-419`、`CatalogListingConverter.java:296-300`。
- （已修 #833）事务内删对象存储：`ReviewCore.java:136-155`。

**底座 / 接口层**
- （已修 #824）入口幂等：业务成功后回写 Redis 失败会释放 Key：`BuyerIdempotency.java:39-56`、`AdminIdempotency`、`OpenIdempotency.java:50-57`，照 `B2bIdempotency` 收成一份。
- （已修 #834、#842：清理语句的索引已补；consumed_event、channel_event、supply_inbox 保留 30 天，可配置）`consumed_event`、`channel_event` 等只增不删；清理语句自身缺索引（`auth_session.expires_at`、`otp_challenge.created_at`、`notification_send_log.created_at`）。
- （已修 #822）事件发布登记无放弃路径、清理不分批：`EventPublicationMaintenanceJob.java:66-105`（死信是设计变更）。
- （部分已修 #828：客服三个任务逐条隔离；`CancelProcessor` 取数顺序、`PoReconciler`、`DailyChannelStatsService` 未做）多个任务队头阻塞或无逐条隔离：`CancelProcessor.java:76-150`、`PoReconciler.java:70,158`、`CaseSlaService.java:106-214`、`CsRetentionJob.java:60-80`、`DailyChannelStatsService.java:100-128`、`CaseAutoCloseJob.java:70` 等。
- （已修 #836；中国站代改地址的区县与区划码未带）后台代改地址 / 供应商虚拟仓写死 US：`OrderAdminController.java:424-445`、`SupplierAdminController.java:238`。
- （部分已修 #836：隐私导出上限提到一万条并在超出时报错；支付结果页未做）隐私导出静默截断 500 条；支付结果页轮询翻订单列表找子单：`PrivacyExportAssembler.java:38-39`、`OrderController.java:270-296, 377-379`。
- （已修 #832）赔付「改人工打款」展示与执行判定不一致：`CaseController.java:123-124` 对 `CompensationService.java:316-331`。

**B2B / Agent / 选品 / 报表**
- （部分已修 #837：预算累加不再丢；`submitBatch` 未做）`submitBatch` 先调服务商再落库；AI 预算累加乐观锁失败静默丢弃：`AiModelGateway.java:280-326`、`AiBudget.java:74-89`。
- 选品流水线认领不看状态：`PipelineRepository.java:99-138`。
- （已修 #837：上限可配，缺省 20000）B2B 图片哈希缓存超过 5000 条后全部失效：`SiteMediaCache.java:23-58`。
- 财务报表 366 天子单逐行进内存：`CrossModuleQueries.java:97-247`。

**前端**
- （已修 #838）结算页排队操作带过期版本号：`checkout-view.tsx:143-146`、`lib/use-page.ts:19-32`。
- （部分已修 #838：已加出错页，路由按需加载未做）后台无错误边界、路由全静态引入：`admin-web/src/router.tsx`。
- （已修 #838）买家取消订单无二次确认；加购失败显示成功样式：`orders-view.tsx:230-290`、`add-to-cart.tsx:97-184`。
- 后台 76 个提交按钮无加载态、约 70 个页面查询失败显示空表。

## 三、拆分清单（均未动手）

纯重构、行为不变，按体量排：
- `WorkOrders`（1315）→ Store / Views / Creator / Scheduling / Dispatch / Execution。
- `ChatReplyRules`（1108）→ 门面 + 7 个规则类（正则不能动，靠 `blocked.tsv` / `safe.tsv`）。
- `CheckoutApplicationService`（1103）→ Submit / Payment / PaymentRisk / SubmitResultQuery。
- `ServiceAppointmentService`（1083）→ 按接口 5 个类。
- `StaffImportCommand`（917）→ 按子命令 5 个类。
- `PurchaseOrderRepository`（886）、`CheckoutPaymentService`（871）、三个支付 Provider（约 800）、`CatalogImporter` / `SpecSheetImporter`、`OpportunityService`、`CartService`、`ReviewStore`、`DeliveryControl`、`AiModelGateway`、`ReturnFlow`、`PostingRules`、`CrossModuleQueries`、`ReconcileService`、`RefundFlow`、`BuyerAftersaleService`、`ItemSearcher`、`OfferService`、`PassportOidc`。
- 超长方法：`ReturnFlow.inspect`（160）、`PostService.createDraft`（163）、`SkillOutputCheck.check`（155）、`FinanceReportService.exportCsv`（155）、`ListingMcpTools.register`（143）、`PriceResultAssembler.assemble`（124）等。
- 前端：`CandidateDetailPage`、`TagsPage`、`ListingEditor`、`OffersPage`、`SearchOpsPage`、`ServicePages`、`AftersalePage`、`checkout-view`、`orders-view`。

注意：监听器类名决定发布登记的监听 id，带 `@ApplicationModuleListener` 的方法不要搬类；修缺陷与拆分分两个提交。

## 四、缺注释

各路共列出约 120 处关键逻辑缺注释或注释过期（如多处仍写 America/Los_Angeles、`UnpaidQuota.java:17`、`LogisticsWebhookService.java:82`）。明细未落到本文件，补注释时按上面各类重新过一遍。

## 五、需要用户决定（2026-12-07 已全部按推荐方案确认）

- 中国站金额阈值：阈值一律可配置；人民币初始值免退 20、首扫即退 300、面单费 10、强制退款复核 2000、安抚累计 200、单笔赔付 20000、签收 3000、保价 1000（#820，已实现）。
- 支付成功但金额不符：不自动退款，订单不推进，开 P1 系统工单转人工并告警（#821，已实现）。
- 事件发布登记：引入死信（补投超过上限转入死信表、告警、后台查看与重投），清理分批（#822，PR #343 已合并）。
- 支付包、物流包重复代码：上提到不属于契约的接入包公共库，不升契约版本（未实现：2026-12-07 盘点，六个包合计约 7,500 行，完全相同可直接搬走的约 150 行，新建公共库要改接入包依赖放行、镜像收集与校验脚本、契约测试依赖规则、门禁改动范围分类四处，`shop-spi-base` 不能放实现；建议不建，等用户确认）。
- 买家端页码分页：回写规范；导出保留同步、加行数上限，异步导出放二期（#823，PR #342 已合并；行数上限原来已有、写死 10000，改为运行参数 `admin.export.max-rows`）。
