# shop-events — 领域事件契约库

> 规格：专题“系统交互”§5 事件目录（事件名、负载、消费方以该表为准）；总纲 §11“事件”；设计变更 A（`docs/design-changes/iteration-0.md`）。

## 为什么单独成库
设计里有“A 同步调用 B，同时 B 订阅 A 的事件”（商品 → 库存 + 库存订阅 OfferChanged；交易 → 履约 + 履约订阅 OrderPaid）。
事件若放在发布模块的包里，Spring Modulith 把监听算作对发布模块的依赖，形成循环，verify 失败（见 `EventCycleProbeTest`）。
事件放在本库后，监听方只依赖契约，不依赖发布模块。

## 约定
- 包：`com.yuanyuan.events.{发布模块}`，与事件目录的归属对应：trade-events → `events.trade`，渠道支付事件 → `events.channel.payment`，config-events → `events.config`。
- 事件是实现 `DomainEvent`（eventId、bizNo、occurredAt）的 record；金额用 `Money`，禁止 double / float；负载中不放明文个人信息。
- 只有发布模块能构造事件（调用构造器或静态工厂）：ArchUnit 规则“事件只能由所属的发布模块构造”。
- 只依赖 JDK 与 shop-common-core，不引用任何模块的 api 类型（需要的字段直接平铺在事件里）；maven-enforcer 禁止 Spring。
- 事件名与负载变更按前向兼容处理（只加字段）；二期外部化到消息队列时事件名与负载不变。

## 不是模块
本库不属于任何 Modulith 应用模块，没有 `@ApplicationModule`，也不登记表。

## 事件追加（切片 D2，变更 iteration-4 #403–#407）
- `events.inventory.StockValueChanged`：库存价值变动（采购入库、期初、调整 / 盘点、报损、首次定价补记），消费方 settlement
- `events.promotion.CouponIssued` 追加 reason、refNo（REFUND_REISSUE 时为售后单号），保留旧构造器

## 事件追加（切片 6B，变更 iteration-5 #151）
- `events.user.ConsentChanged`：同意状态实际变化（含注册），消费方 notification（营销同意副本）

## 迭代 6 切片 6A（变更 iteration-5 #120、#133）
- `events.fulfillment` 追加 WorkOrderCreated / Scheduled / Dispatched / Started / Completed / Failed / Cancelled / Reassigned / NoShow / ScheduleOverdue / VisitUpcoming、ProviderLicenseExpiring、ProviderSuspended（bizNo = 工单号或服务方、资质 id；不含地址与电话）

## 波次 3 切片 U1（变更 iteration-5 #204）
- `events.user.StockAlertTriggered`：alertId、cycle、buyerId、offerId、productId、channel、productTitle、productUrl；消费方 notification

## 事件追加（切片 U3，变更 iteration-5 #245）
- `events.search.CmsPagePublished`：帮助文章发布（slug、versionNo、materialChange 恒 false、effectiveAt），一期无消费方

## 波次 3 切片 U4（变更 iteration-5 #274）
- `events.product.ListingReviewOverdue`：一批新超时的发品提交（count、最多 20 个单号、最早截止），消费方 notification

## 功能收尾 C（变更 iteration-5 #350、#351、#364）
- `events.config.ExtDefinitionChanged`（消费方 product）、`events.product.EntityTagChanged`（一期无消费方）、`events.cs.CaseSlaEscalated`（消费方 notification）

## 平台 SPI 计划 A3（变更 platform-spi #11、#12）
- `events.trade` 的 OrderCreated、OrderPaid、OrderClosed、OrderCompleted、OrderCancelRequested、OrderAddressChanged 末尾追加 `String bizCode`（业务身份）；紧凑构造器把缺失（旧 JSON 反序列化得到 null）归一为空串；原签名构造器已在 A7 删除
- 父单级事件（OrderCreated、OrderAddressChanged）的 bizCode 是各子单身份的最近公共祖先；逐子单的身份从子单级事件取
- 以后给事件追加字段同此做法：加在末尾、缺失可用默认值、保留旧构造器，并用改动前登记的真实 JSON 做反序列化测试

## 平台 SPI 计划 A4（变更 platform-spi #20）
- `events.payment` 全部 10 个事件末尾追加 `String bizCode`（做法同 A3：紧凑构造器 null → 空串，原构造器已在 A7 删除）
- 值是所属支付单的业务身份，即**父单级身份**（各子单身份的最近公共祖先）；逐子单的身份从 `OrderPaid` 等子单事件或交易 `OrderBizCodeQueryApi` 取；提现等与订单无关的 `PayFlowRecorded` 为空串
- 旧格式反序列化测试：app `PaymentBizCodeIntegrationTest#paymentEventsRegisteredBeforeBizCodeStillDeserialize`（夹具 `app/src/test/resources/events/pre-biz-code/Pay*.json`、`Refund*.json`）

## 平台 SPI 计划 A5（变更 platform-spi #33、#34）
- `events.fulfillment` 的 FulfillmentSucceeded、FulfillmentFailed、OrderShipped、OrderDelivered、PackageShipped、PackageDelivered、DeliveryLabeled、ReshipDeliveryShipped、ShippingLabelCharged，`events.aftersale` 的 AftersaleCreated、AftersaleStatusChanged、AftersaleClosed、AftersaleRefunded、AftersaleReshipped、AftersaleChoiceRequired 末尾追加 `String bizCode`（子单 / 原子单的业务身份），做法同 A3；旧格式夹具 `app/src/test/resources/events/pre-biz-code/`，测试 `FulfillmentAftersaleBizCodeIntegrationTest#eventsRegisteredBeforeBizCodeStillDeserialize`
## 平台 SPI 计划 A6（变更 platform-spi #52）
- `events.cs` 的 CaseCreated、CaseReplied、CaseResolved、CaseSlaEscalated、ComplaintRuled、CompensationApproved、CompensationPaid 末尾追加 `String bizCode`（工单或订单的业务身份，与订单无关为空串）；做法同 A3（缺失归一为空串、原签名构造器已在 A7 删除）；旧 JSON 夹具 `app/src/test/resources/events/pre-biz-code/`

## 平台 SPI 计划 A7（变更 platform-spi #60、#62、#66）
- 带 `bizCode` 的 38 个事件只保留规范构造器（过渡与更早的旧签名构造器都已删除），紧凑构造器 null → 空串保留（旧 JSON 仍可反序列化）；都实现 common-core 的 `BizCoded`，监听入口据此写日志 MDC `biz_code`
- 守护 app `BizCodeConstructorGuardTest`：带 bizCode 的事件与 api record 只能有一个构造器；全仓库不得以空串字面量作为它们构造的末参（测试传真实身份，如 `self.vsmall.2c`）
- 以后给事件加 bizCode：末尾追加、紧凑构造器归一空串、实现 `BizCoded`、一次改全调用处（不再保留过渡构造器）、旧 JSON 夹具测试
- #33 列出的工单、券核销、轨迹异常、退货件、拦截与延迟、服务方事件 A7 暂不带 bizCode（#66），已由 A8 补齐（见下）

## 平台 SPI 计划 N1（变更 platform-spi #508）
- `events.agent.AiBatchCompleted`（新包，发布模块 agent）：AI 批量批次结束；bizNo = 平台批次 id，带 purpose（调用方的用途标记）、skill、成功 / 失败条数、bizCode（实现 `BizCoded`）；不带提示词与输出，调用方据 purpose 认领后经 `AiCompletionApi.batchResults` 取结果。一期无消费方（N3、AI1 起使用）
- `events.agent.ActionExecuted` / `ActionRolledBack` / `InboxItemCreated`（发布模块 agent，平台 SPI 计划 N2，platform-spi #529）：AI 动作生效（bizNo = 动作记录 id，带 actionCode、level、auto、target、operatorId，自动执行为 0）、被撤销（bizNo = 动作记录 id）、收件箱新增一条（bizNo = 条目 id，带 runId、type、flags）；均带 bizCode（`BizCoded`），不带动作输入与依据原文。一期无消费方
## 平台 SPI 计划 S3（供应链，变更 platform-spi #329）
- 新包 `events.supply`（发布模块 supply）：SupplierStockChanged、SupplierCostChanged、SupplierProductDelisted、PurchaseOrderAccepted、PurchaseOrderFailed、PurchaseOrderDelayed、PurchaseOrderCancelResolved（lines：itemId、quantity、success）、SupplierShipmentCreated（carrierCode 可空、previousTrackingNo、lines：itemId、quantity）、SupplierShipmentDelivered、SupplierCostIncurred（lines：itemId、offerId、quantity、unitCost、goodsUnitCost（S11，旧事件为空）；S7 在 bizCode 前加 paymentMode，platform-spi #900）、SupplierClaimSettled（S9 发布；settlementType 常量 REFUND_TO_BALANCE / RECEIVABLE / RESHIP / REJECTED，S7 定，#899）、SupplierWalletToppedUp（S9：预充值到账，结算借 SUPPLIER_PREPAID 贷 PLATFORM_BANK，#909）。全部带 bizCode（紧凑构造器把 null 归一为空串），不含收件人信息；消费方见专题「系统交互」§5


## 平台 SPI S6（2026-11-19，变更 platform-spi #380）
- `events.aftersale.AftersaleRefunded`、`AftersaleReshipped` 在 `bizCode` 前追加 `String reasonCode`（售后单原因码，发布登记里的旧事件为空）；供应链订阅二者生成索赔草稿（消费者 `supply.claim`）。供应链不调售后 api（会与履约 → 供应链成环），所以原因码放在事件上。
- 商品订阅 `events.supply` 的 SupplierProductDelisted 与 SupplierCostChanged（paused = true；消费者 `product.supplier-offer-sync`，开关 supply.offer-sync；平台 SPI S10，platform-spi #317）：没有其他可售来源的 offer 下架，成本暂停经 `SupplyExceptionApi.reportCostPause` 开运营工单。两个事件签名未改，javadoc 的「一期无消费方」已更新。
- 履约订阅 `events.supply` 的 PurchaseOrderCancelResolved、SupplierShipmentCreated、SupplierShipmentDelivered、PurchaseOrderFailed、PurchaseOrderDelayed（`SupplierEventListener`）。

## 平台 SPI 计划 G1（素材库，变更 platform-spi #703）
- `events.supply.SourceProductImported`（发布模块 supply）：货源商品登记或更新时带图片才发（`SourceCatalogApi.importProduct` / `importFromCatalog`，与登记同一事务）；bizNo = 外部商品 id，带 supplierId、sourceProductId、extProductId、imageUrls（供应商原图地址）、bizCode = `dropship.self.vsmall.2c`。消费方 agent `SupplierAssetListener`（登记素材库，缺省授权只许站内，按地址幂等；重复导入会再发事件）。

## 平台 SPI 计划 G3（变更 platform-spi #740 起）
- `events.growth.PostPublishFailed`：社媒帖子变体发布失败、不再自动重试（bizNo = 变体 id；postId、variantId、platform、reasonCode、bizCode），只有 growth 构造。一期没有订阅方（N2 收件箱合并后接通知，G4 报表可用）

## 平台 SPI 计划 A8（变更 platform-spi #68–#70）
- `events.fulfillment` 其余 35 个事件末尾追加 `String bizCode`、实现 `BizCoded`（做法同 A7：紧凑构造器 null → 空串、只有规范构造器）：WorkOrder* 11 个、ProviderLicenseExpiring、ProviderSuspended、VoucherRedeemed / RedemptionReversed / Expiring / Expired、CredentialViewed、CredentialPoolLow、PackageLost / Recovered / ReturnedToSender / TrackingRecovered、LogisticsException、TrackingNotActivated、ShipmentPickedUp、ReturnShipmentScanned / Signed / Exception、ReturnToSenderReceived、InterceptResult、ShipmentDelayed、ShipmentCancelRequired、DelayNoticeSent（删除了原 11 参构造器）、DelayNoticeResponded
- 值是子单身份；Provider*、CredentialPoolLow 与订单无关恒为空串；买家自寄且无预付面单的 ReturnShipment* 为空串（#69）
- 旧格式夹具 `app/src/test/resources/events/pre-biz-code/`（19 种取自 dev，16 种按改动前字段手写），测试 `FulfillmentAftersaleBizCodeIntegrationTest#a8EventsRegisteredBeforeBizCodeStillDeserialize`
- 仍不带 bizCode 的（不在 #66 清单）：trade 的 OrderAdjustmentRefunded、OrderRecallRefundRequired、PaidAfterClosed、SubmitAborted、CartItemAdded / Removed，inventory、promotion、product、user、config、search 的事件（#70）

## 平台 SPI 计划 A9（变更 platform-spi #70–#74）
- 其余 41 个事件（A8 开工复核时 `events/` 下还没实现 `BizCoded` 的全部事件）末尾追加 `String bizCode`、实现 `BizCoded`，做法同 A7（紧凑构造器 null → 空串、只有规范构造器；CouponIssued、CouponExpiring、OrderRecallRefundRequired、ProductChanged、ChannelPaymentEvent 的旧签名构造器已删除）。自此 shop-events 的事件全部实现 `BizCoded`
- 有单据身份：OrderAdjustmentRefunded、OrderRecallRefundRequired（子单）、PaidAfterClosed（父单公共祖先）、ReturnRestocked、AllocationReallocated（调用方经 StockApi 命令带入）、CouponReturned（触发售后单的子单身份）
- 恒为空串、发布方传 `com.yuanyuan.common.BizCoded.NONE`（javadoc 写明原因）：与订单无关的 31 个（商品、价格、库存水位与价值、营销活动与预算、券到期、用户、配置、CMS、购物车、渠道回调），以及发布时没有单据身份的 SubmitAborted、ReviewInvitationDue、CouponIssued、ChannelTicketEvent（#74）
- 旧格式夹具 `app/src/test/resources/events/pre-biz-code/`（41 种），测试 `FulfillmentAftersaleBizCodeIntegrationTest#a9EventsRegisteredBeforeBizCodeStillDeserialize`
- 新增事件请直接带 `bizCode` 并实现 `BizCoded`（与订单无关传 `BizCoded.NONE`）

## 平台 SPI S11（变更 platform-spi #922、#923）
- `events.inventory.ReturnRestocked` 在 bizCode 前加 `costSource`（STOCK / SUPPLIER，旧事件 null 归一为 STOCK）；`SupplierCostIncurred` 新增消费方 inventory
- `events.fulfillment.ReturnToSenderReceived`：直发包裹由轨迹自动登记发出，warehouseId 为供应商虚拟仓

## B2B 步 2（设计 22-B2B 贸易站 §8）
- `events.b2b`：InquirySubmitted、OpportunityCreated、OpportunityMovedToSales、OpportunityAssigned、OpportunityStatusChanged、QuoteSent、ContactEmailChanged（b2b-#37）、ContactAnonymized（bizCode 在末位，self.voyageseek.2b）；不带联系方式、公司名、留言、原因与金额

## B2B 步 3（聊天，b2b-#31）
- 新包 `events.chat`（发布模块 chat）：`ChatSessionClosed`、`ChatHandoffRequested`、`ChatActivity`（每会话每日最多一次）、`ChatSummaryReady`（步 4 发布）；`events.b2b.ContactAnonymized` 加 `chatSessionIds`、`InquirySubmitted` 加 `chatSessionId`（都在 bizCode 前，旧事件为空）。bizNo = 会话 id，带 bizCode（`self.voyageseek.2b`），不带消息内容与联系方式

## 中国站 C3-4c（电子发票，cn-#39）
- 新包 `events.invoice`（发布模块 invoice）：`InvoiceIssued`（蓝票开具）、`InvoiceReversed`（红冲，含运营人工回填）。bizNo = 开票记录号，带 bizCode；不带抬头、税号与联系方式。目前没有消费方
- `events.fulfillment` 追加 PickupReady、PickupExpiring、PickupRefundRequired（cn-#144；bizNo = 发货单号，不含取货码与取货人信息）
- `events.fulfillment.InstantRiderDelayed`（即时配送一直没人接单，cn-#170；bizNo = 发货单号，不含收货人信息），消费方 notification
- `events.fulfillment.ShipDeadlineAlert`（中国站发货期限提醒，cn-#166；bizNo = 发货单号，不含买家信息），消费方 notification
