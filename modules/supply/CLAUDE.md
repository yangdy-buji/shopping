# supply — 供应链核心

> 平台 SPI 计划 S3（2026-11-18）新建。规格以设计文档为准：`docs/design/01-总纲/17-供应链（货源与供应商对接）.md`「架构与模块划分」「领域模型与数据表」「核心流程」「非功能要求」「核心实现」；评审页 `20-子系统联通性评审与优化建议.md` B1、B2、B9；计划 `docs/plans/platform-spi-wave3.md` S3（总控决定 S1-1、S3-1、S4）。
> 细化与偏差见 `docs/design-changes/platform-spi.md` #320–#349（S3）、#350–#361（S4 人工供应商）。下游：S4 人工供应商、S6 接入履约与逆向、S7 成本入账、S8 管理后台、S9 索赔与资金对账。

## 职责
供应商与连接、货源商品与绑定（键 `offer_id`）、采购单状态机与提交循环、路由与换源、Webhook 收件箱、库存与成本同步、发货登记与承运商映射、取消与改址（核心侧）、异常工单。只经货源契约 `shop-spi-supply` 与运行时 `SpiInvoker` 碰供应商；对外只经 api 与 `events.supply`。

## 包结构
- `api`：`SupplierAdminApi`（供应商、连接（S8 加修改 updateConnection 与未占用连接 availableConnectionIds）、承运商映射）、`SourceCatalogApi`（登记 / 目录搜索与拉取 / 查看 / 候选审核；S8 加自动校验 checks 与 markListed）、`BindingApi`（bind / unbind / listByOffer / list（S8 按供应商），`supply_sku_binding` 唯一写入方）、`PurchaseOrderBoardApi`（S8 采购单看板：八栏计数与积压、列表、详情；收件人只给掩码，续传状态只给阶段名）、`PurchaseOrderApi`（S6 调用：createForDelivery / requestCancel / updateShipTo / get / listByOrder）、`SupplyInboxApi`（web-hook 调用）、`SupplyExceptionApi`（工单列表、认领、重试 / 换源 / 关闭）、`SupplyHealthApi`（连接健康、主题最近收到时间、积压计数）、`ManualFulfillmentApi`（S4 人工供应商的运营录入：列表 / 收件信息明文 / 接单 / 拒单 / 运单 / 签收 / 库存录入）、`ShipToDto`（toString 掩码）、`SupplyError`（`SUP_*`，资源 key 同名）
- `domain`（纯函数）：`PurchaseOrderStatus`、`PurchaseOrderTransitions`（17 条边）、`SourceRouter`、`FreightCheck`（S3c 运费预询价与付款前判定）、`CurationChecks`（S8 选品自动校验六项）
- `application`：`SupplierAdminService`、`SourceCatalogService`、`BindingService`、`PurchaseOrderService`（api 实现）、`PurchaseOrderWriter`（状态写回、受理、拒单与换源、路由建单）、`PurchaseOrderSubmitter`（提交循环）、`CancelProcessor`、`SupplyInboxService`（收件与消费）、`SupplierEventHandler`、`ShipmentRecorder`、`SourceStockApplier`、`StockSyncer`、`PoReconciler`、`StockPuller`、`WebhookHealthChecker`、`SlaChecker`、`SupplyExceptionService`、`SupplyHealthService`、`ManualFulfillmentService`（S4）、`PurchaseOrderBoardService`（S8）、`SupplierCalls`（调用接入包的唯一入口）、`ShipToCodec`（收件信息加解密）、`SupplyExceptions`（开工单）、`SupplySettings`、`SupplyJobs`（worker 外壳）
- `infrastructure`（JdbcClient）：`SupplierRepository`、`CatalogRepository`、`PurchaseOrderRepository`（采购单与行）、`PurchaseOrderQueries`（列表、对账与 SLA 扫描、看板计数）、`SupplierOrderRepository`、`PurchaseShipmentRepository`、`PurchaseOrderCallRepository`、`CancelRequestRepository`（后五个拆自 `PurchaseOrderRepository`，iteration-5 #876）、`InboxRepository`、`ExceptionRepository`

## 关键规则
- **连接**：`connection_id` 是运行时连接登记 `shop.biz.connections` 的键（凭证、参数在部署配置）；采购单落下选中的 `provider_code` 与 `connection_id`，之后查询、付款、取消、对账一律按单据定向（`SupplierCalls.call(provider, connection, bizCode, …)`）。
- **外部调用不在事务里**：先条件更新认领（`lease_until` + version），事务外调用，新事务写回；状态迁移只经 `PurchaseOrderWriter.move`（先查迁移表，再 `WHERE status = ? AND version = ?`）。
- **结果未知不盲重试**：声明 `ORDER_LOOKUP_BY_EXTERNAL_REF` 的先 `findByExternalRef(po_no)` 再决定；没声明的转人工（NEEDS_ACTION + 工单），不重提。
- **换源**只在发货单所在的虚拟仓内（库存已在该仓预占）；可换的原因 OUT_OF_STOCK、PRODUCT_DELISTED、PRICE_CHANGED、账号被封；新单号 `<首单号>-<序号>`。
- **库存**：虚拟仓可售数只经 `StockManageApi.syncSupplierAvailable` 写（每个绑定单独 REQUIRES_NEW 事务），报告数 = ⌊货源合计 ÷ pack_qty⌋；库存模块不订阅供应链事件。
- **个人信息**：收件信息只以密文存 `ship_to_enc`（另存州与邮编前 3 位）；收件箱报文密文存库；日志、事件、调用轨迹不带收件信息。
- **人工供应商（S4，提供方 `manual`，接入包 `plugins/shop-plugin-supply-manual`）**：包无状态，运营录入经续传状态带回——`ManualFulfillmentService` 把 `{"stage":"ACCEPTED_BY_OPERATOR","extOrderId","actualTotal","currency"}` / `{"stage":"REJECTED_BY_OPERATOR","reasonCode"}`（扁平 JSON、值全是字符串，写入前校验，格式与包的 `ManualState` 两边各写一份）写进采购单并立即到期，再在事务外 `PurchaseOrderSubmitter.process` 续传一次，受理与换源仍只走提交循环与 `PurchaseOrderWriter`。运单录入经 `ShipmentRecorder.record(…, knownCarrierCode)`（平台承运商编码，不经映射）；签收复用 `SupplierEventHandler.delivered`；库存录入经 `SourceStockApplier`（来源键 `manual:<uuid>`）。别的提供方的采购单在录入接口里视为不存在。
- **CJ（S5，提供方 `cj`，接入包 `plugins/shop-plugin-supply-cj`，platform-spi #362–#369）**：供应商订单 id 变化（`OrderStatusChanged.ref.attributes.previousSupplierOrderId`）或原单被拆走时，`SupplierOrderRepository.replaceSupplierOrder` 把旧行置 `REPLACED`、新行继承付款信息、采购单 `ext_order_id` 改指新 id（`supply_supplier_order.status` 除 `SupplierOrderStatus` 外还可能是 REPLACED，读这一列不要直接 `valueOf`）；`importFromCatalog` 从变体 attributes `dimsMm` / `hsCode` 取尺寸与 HS 编码。预期总额含运费见下条（S3c 解决 #368）
- **运费预询价（S3c，platform-spi #348、#349）**：`PurchaseOrderSubmitter` 在提交中、无续传状态、没预询过时对声明 `FREIGHT_QUOTE` 的提供方先 `quoteShipping`（`domain/FreightCheck.choose`：最慢天数 ≤ `supply.po.freight-max-days` 里最便宜），方式存 `shipping_option` 并作为 `preferredShippingOption` 下单，`expected_total` / `max_acceptable_total` 改为「货款 + 运费」，另存 `quoted_freight`、`max_acceptable_freight`（`PurchaseOrderRepository.freightQuote` / `applyFreightQuote`）。付款前预询过的单先 `get` 一次，待付款视图有成本且合计 = 应付时货款、运费分开判定（`FreightCheck.judge`），否则比总额；原因码 FREIGHT_ABOVE_MAX / GOODS_ABOVE_MAX / PRICE_ABOVE_MAX。没声明 `FREIGHT_QUOTE` 的提供方（人工、内存）口径不变，只记日志。
- 配置：`shop.supply.webhook-base-url`（compose 取 `PUBLIC_HOOKS_URL`）——Webhook 健康重新登记回调用。
- 开关（feature_flag，默认关）：`supply.enabled`（总开关：任务跳过、Webhook 404、不再建新采购单）、`supply.po.submit`（提交循环）、`supply.sync`（库存、成本、下架）、`supply.manual`（S4 人工录入，V202612229323）。参数：`supply.po.max-overrun`、`supply.po.freight-overrun`（0.10）、`supply.po.freight-overrun-min`（1.00）、`supply.po.freight-max-days`（10，V202612229369）、`supply.cost.pause-threshold`、`supply.webhook.stale-after`、`supply.po.retry-max-backoff`、`supply.curation.min-stock`（选品校验库存阈值，默认 10）、`supply.curation.max-sla-days`（默认 5）。
- 连接不共用（S8 platform-spi #391）：一个 `connection_id` 只给一个供应商；人工供应商在部署配置预登记了 `manual-main`、`manual-2`、`manual-3`。

## 对外 api 的调用方
- web-hook：`supply.SupplyWebhookController`（`POST /webhooks/supply/{providerCode}/{connectionId}`，验签失败 401、未开通 / 连接不存在 404、包不可用 503）
- fulfillment（S6）：`PurchaseOrderApi`（交接 createForDelivery、拦截 requestCancel、改址 updateShipTo、改址可见性 listByOrder）
- web-admin（S4、S8，`/api/admin/v1/supply/*`）：`ManualFulfillmentApi`（人工采购单）；`SupplierAdminApi`（供应商与连接、承运商映射）、`SourceCatalogApi`（登记、目录搜索、校验、审核、markListed）、`BindingApi`、`PurchaseOrderBoardApi`（看板）、`SupplyExceptionApi`、`SupplyHealthApi`——审计都由 web-admin 记

## 订阅的事件（S6）
- `events.aftersale.AftersaleRefunded` / `AftersaleReshipped`（消费者 `supply.claim`）→ `AftersaleClaimListener`：卖家责任、发货后、原因属供应商责任时写 `supply_claim` 草稿（`ClaimRepository`，claim_no = 售后单号）并开工单 CLAIM_PENDING（platform-spi #381）

## 依赖的模块
`allowedDependencies = {"config :: api", "inventory :: api"}`（S6 去掉预留的 aftersale：履约 → 供应链、售后 → 履约已有，再依赖售后会成环；索赔监听只订阅售后事件）；Maven 依赖 shop-spi-supply、shop-spi-runtime、inventory。不依赖履约（S3-1），不引用任何包（plugin / testplugin）的类（ArchUnit）。

## 发布的事件（`events.supply`）
SupplierStockChanged、SupplierCostChanged、SupplierProductDelisted、PurchaseOrderAccepted、PurchaseOrderFailed、PurchaseOrderDelayed（sla-check）、PurchaseOrderCancelResolved、SupplierShipmentCreated、SupplierShipmentDelivered、SupplierCostIncurred（S7 起带供应商 paymentMode，结算据此选贷方科目）、SupplierClaimSettled（S9）、SourceProductImported（G1，登记带图时）。

## 归属的表
`db/table-owners.yml`（supply）：supply_supplier、supply_connection、supply_source_product、supply_source_variant、supply_cost_history、supply_source_stock、supply_sku_binding、supply_purchase_order、supply_purchase_order_line、supply_po_call、supply_supplier_order、supply_shipment、supply_claim、supply_wallet_txn、supply_inbox、supply_sync_cursor、supply_exception、supply_category_mapping、supply_carrier_mapping、supply_cancel_request（V202612229312）。开关与参数在 config 的 V202612229313。

## 定时任务（worker，登记在专题 08，`JobCatalog.MANUAL_ALLOWED`）
- `supply.po-submit`（每 30 秒）、`supply.inbox-consume`（每 10 秒）、`supply.po-cancel`（每 30 秒）
- `supply.po-reconcile`（每 15 分钟）、`supply.webhook-health`（每小时）、`supply.stock-pull`（每小时，热点 2 小时 / 全量每天）、`supply.sla-check`（每 15 分钟）

## 测试
- 单测：`domain/PurchaseOrderStateMachineTest`（17 条边 + 全组合拒绝）、`domain/SourceRouterTest`、`domain/FreightCheckTest`（S3c）、`domain/CurationChecksTest`、`application/PurchaseOrderBoardServiceTest`（S8）、`application/PurchaseOrderWriterTest`（实付分摊、退避、同步请求号）
- 集成（app）：`CjSupplierFlowIntegrationTest`（S5：CJ 包从 zip 加载、对 cj-mock 容器跑通目录入库、下单付款受理（S3c：缺省上限、预询运费、运费超容差拦截）、发货、拆单、运单号替换、缺货换源、订单 id 变化、验签去重、结果未知先反查）；`SupplyAdminHttpIntegrationTest`（S8 后台接口与角色权限）；`ManualSupplierFlowIntegrationTest`（S4：人工包从 zip 加载、等待人工 → 接单受理 → 运单 → 签收、拒单失败、库存录入、开关）；`SupplyOpsIntegrationTest`（异常工单重试与换源、人工拦截结果、订单对账、库存拉取分层、SLA 与延迟事件、Webhook 健康、健康 api、无目录端口的搜索）；`SupplyCoreIntegrationTest`（内存供应商测试包，每个场景一个连接：结果未知先反查、重复提交只一单、webhook 去重与验签、库存同步虚拟仓、缺货换源与失败、承运商未映射与签收、取消与改址、连接登记校验）

## 禁止事项
- 不在数据库事务里调用接入包；不绕过 `PurchaseOrderWriter` 改采购单状态
- 不直接写库存、履约的表；不监听交易事件建采购单（由履约 S6 调 `createForDelivery`）
- 日志不打收件信息与 Webhook 报文

## 平台 SPI 计划 G1（素材库，变更 platform-spi #703）
- `ImportSourceProductCommand` 末尾加 `imageUrls`（保留 7 参构造器）；`importProduct` 有图时在同一事务发 `SourceProductImported`（agent 登记素材，supply 不依赖 agent）；`importFromCatalog` 带目录详情的 images，登记改经 `TransactionTemplate`（原自调用不经代理、没有事务）。
- 后台 S4 手工登记接口没有图片字段，未改。

## 只读试算（平台 SPI X2，platform-spi #617）
`api/SourceQuoteApi`（实现 `application/SourceQuoteService`）：`product`（目录端口 getProduct，不登记货源）、`stock`（库存端口，同变体多仓合计）、`quote`（运费端口，一件、按运费排序），经供应商首个启用连接；错误 `SUP_CATALOG_*`、`SUP_STOCK_UNSUPPORTED`、`SUP_QUOTE_UNSUPPORTED`、`SUP_QUOTE_UNAVAILABLE`。调用方：selection（选品测算）。测试 `application/SourceQuoteServiceTest`。

## 平台 SPI 计划 X4：上架后复盘的只读 api（2026-11-20，变更 platform-spi #661）
- `api/SourceHealthApi`（实现 `application/SourceHealthService`，只读本模块的表，不调接入包）：`byOffer(offerIds, from, to)` 经绑定汇总当前可售数（启用绑定各仓合计 ÷ pack_qty）、已受理采购单数、缺货拒单数（REJECTED + OUT_OF_STOCK）、索赔数、采购实付（行成本，实际单价优先，加采购单实付总额高出行成本部分按比例分摊——CJ 应付含运费）、成本变化（首选绑定变体）；`bySupplier(supplierIds, from, to)` 给综合分供应维 v2（已提交采购单数、缺货拒单、索赔）。区间 ≤ 92 天、≤ 200 个 id，超限 `SUP_INVALID_ARGUMENT`。调用方：selection。

## 平台 SPI 计划 S10：供应商下架 / 成本暂停停掉货源（2026-11-21，变更 platform-spi #317）
- 开关 `supply.offer-sync`（V202612229392，默认关；`SupplySettings.offerSyncEnabled` 还要求 supply.enabled、supply.sync）。`application/SourceHold`：下架（`SupplierEventHandler.delisted`）`stopDelisted`；成本涨幅超阈值（`costChanged`，paused）`pauseForCost`——`supply_sku_binding.hold_reason` = COST_PAUSED、`held_at`（V202612229390）。二者都按（offer, 虚拟仓）剩下的可用绑定（启用、未暂停、变体 ACTIVE）重算：有就按 priority 最小的那个的货源库存同步，没有就同步 0；请求号来源键 `hold:<收件去重键>`，观测时间取 max(当前, 这些货源最近观测)。
- `SourceStockApplier` 在开关打开时跳过已下架变体与暂停的绑定（Webhook、拉取、人工库存录入都经这里）。采购路由不看 hold（已下单的直发单照旧路由，付款上限兜底）。
- 工单类型 `SupplyExceptionApi.COST_PAUSED`（对象 `REF_VARIANT` = 货源变体 id，原因 COST_UP）：由商品模块调用 `reportCostPause` 开单（在调用方事务里，详情 ≤ 500 字）；RETRY → `SourceHold.release`（清除暂停、立即按 `supply_source_stock` 最近值重算，来源键 `release:<工单 id>:<版本>`）；CLOSE 保留暂停；`BindingApi.bind`（upsert）清除暂停。
- 调用方新增：product（`reportCostPause`）。
- 测试：app `SupplierOfferSyncIntegrationTest`。

## 平台 SPI 计划 S9：索赔与资金对账（2026-11-21，变更 platform-spi #904–#913）
- 契约：`PaymentPort.statement(ctx, from, to, cursor)` 缺省方法（抛 UNSUPPORTED），`WalletStatement` / `WalletTxn` / `WalletTxnType`；契约 1.1 加能力 `WALLET_STATEMENT`（用户 2026-11-22 批准，#904、#914）。流水同步与资金对账只对声明 WALLET_STATEMENT 的连接（没声明的不调 statement、不对账），水位仍按 WALLET_BALANCE；声明了却抛 UNSUPPORTED 按不支持跳过（兜底）
- `api/SupplyClaimApi`（`application/ClaimService`）：草稿提交（可赔上限 = 所选行采购实付，超出不调包）、取消、回复、线下登记；`application/ClaimTracker`：ClaimUpdated 只推进状态，`syncDue`（getClaim）、`deadlineCheck`；结算时发一次 `SupplierClaimSettled`（REFUND_TO_BALANCE / RECEIVABLE / RESHIP / REJECTED）
- `api/SupplyFinanceApi`（`application/WalletService`）：流水同步（新 RECHARGE 发 `SupplierWalletToppedUp`）、对账（`domain/WalletRecon`，差异 PENDING_NEXT_DAY → OPEN + RECON_DIFF 工单 → AUTO_CLOSED / 人工 RESOLVED、IGNORED）、水位（WALLET_LOW / WALLET_IDLE，gauge `shop.supply.wallet.*`、`shop.supply.recon.open_diffs`）；WalletChanged 只记快照
- `application/SupplyTodoCounts`（TodoCountApi）：SUPPLY_CLAIM_PENDING、SUPPLY_RECON_DIFF、SUPPLY_WALLET_LOW
- AI1 动作 `supply.claim.submit`（agent 模块，#915–#917）只经 `SupplyClaimApi.list / get / submit / cancel` 调用：agent 扫 DRAFT 草稿起草提交建议（L1），批准后 `submit`，供应商受理前（SUBMITTED）撤回走 `cancel`
- 表：`supply_recon_diff`、`supply_wallet_snapshot`（V202612229416，`supply_claim` 补提交与跟踪列）；开关 `supply.claims`、`supply.wallet-recon`，参数 `supply.claim.submit-within`（P30D，CJ 实际时限待确认）、`supply.wallet.low-days`、`supply.wallet.idle-alert-days`（V202612229417）
- 定时任务：`supply.claim-sync`（每小时第 23 分）、`supply.claim-deadline`（洛杉矶 05:10）、`supply.wallet-statement`（洛杉矶 04:20）、`supply.wallet-watermark`（每小时第 41 分），均可手动执行
- 调用方：web-admin `SupplyClaimAdminController`（supply:operate）、`SupplyFinanceAdminController`（supply:finance）
- 测试：`domain/ClaimProgressTest`、`domain/WalletReconcilerTest`；app `CjSupplierFlowIntegrationTest`（索赔、截止、流水对账、水位）、`DropshipFulfillmentIntegrationTest` Order 10（线下索赔）

## 平台 SPI S11：退回发件人索赔与货款单价（2026-11-24，变更 platform-spi #922、#925）
- `AftersaleClaimListener`：原因 RETURN_TO_SENDER 不论责任方都建草稿（REFUND；转重发的也是 REFUND）；补发事件排除本次补发自己的采购单，索赔对准之前发的那张
- `PurchaseOrderWriter.goodsUnitCost`：`SupplierCostIncurred.lines[].goodsUnitCost` = 行货款 ÷ 平台件数（向下取两位，不高于该行实付）

## 入站消息到期删除（变更 iteration-5 #842）
- `SupplyInboxRetentionJob`（worker，`supply.inbox-retention`）：`InboxRepository.deleteProcessedBefore` 删 PROCESSED 且处理满 `supply.inbox.retention-days`（缺省 30，不低于 7）天的行；`deleteFailedBefore` 删满 `supply.inbox.failed-retention-days`（缺省 90）天的 FAILED（迁移 V202612229804 补索引 (status, processed_at)）

## 全局 review 中优先级（变更 iteration-5 #860）
- `CancelProcessor.runDue`（每页 50）与 `PoReconciler.runDue`（每页 500）按 id 游标扫完全部待处理 / 受理后未完结的记录，不再只看队头一批；测试 `application/SupplyScanPagingTest`

## 已付判定与已付单不换源（变更 iteration-5 #1043，T18）
- `supply_purchase_order.paid_at`（V202612229909）：付款 PAID / PENDING 与无应付直接记 PAID 的分支写入，`COALESCE` 只写一次；判定一律用 `PurchaseOrderWriter.paid`（`paid_at` 非空，或待付款且 `last_action = PAID` 兼容旧版本），不要再直接比 `last_action`。
- 已付的单：提交循环只续传 submit、不再付款；`PurchaseOrderWriter.rejected` 对已付单改走 `holdPaid`——不迁移、不换源、不发 `PurchaseOrderFailed`，停住（`last_action = PAID_HOLD`）并开 `PAID_NOT_ACCEPTED`（PO，SLA 4 小时）；付款后业务拒绝、需人工同样开 `PAID_NOT_ACCEPTED`（不进 agent 的 `SupplyTriageRules`，涉及钱不交 AI）。人工换源仍允许（退款后），但不再尝试付款前取消。
- 测试：`application/PaidMarkerTest`；app `SupplyOpsIntegrationTest` 的 `paidOrder*`（内存供应商 `fault.submitPaid`）。
