# trade — 交易（含计价）

> 迭代 2 切片 4 实现购物车、结算与下单。规格以设计文档为准：`docs/design/01-总纲/`；实现中的细化与偏差见 `docs/design-changes/iteration-2.md` #80–#99。

## 职责
交易（含计价）。详见设计分页：06-交易（购物车·计价·订单）；专题 02/03/04/05/09/10。

## 包结构
- `com.yuanyuan.trade.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.trade` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.trade.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 4；计价流水线纯计算部分在 shop-pricing-core，随切片 2）。设计：06-交易“服务接口（Java）”“领域模型（Java）”“计价流水线（Java）”“领域事件（Java）”；专题 04 价格与金额一致性、09 结算页与购物车组件化协议、10 交易状态机与钱货一致性、05 废单与资源补偿、14 防恶意占库存与限购、01 系统交互 §4.0–§4.6 与 §5；`docs/design-changes/iteration-2.md` #10–#27。

设计中的子包（api.model / api.checkout.action / api.cart.action / api.pricing / api.event / api.internal）一律并入 `api`；同名操作嵌套在 `CartAction` / `CheckoutAction` 内区分。`AmountComponent`、`ItemType`、`PriceWarning` 复用 shop-pricing-core（`com.yuanyuan.pricing.core`），`PayableToken` / `RiskTicket` 来自 `com.yuanyuan.common.paytoken`。

- `CartApi`（web-buyer）：`list`、`add`（TRADE_CART_NOT_ALLOWED / TRADE_CART_FULL）、`applyActions(CartActionsCommand)`（`CartAction`：SELECT、UNSELECT、SELECT_SHOP、SELECT_ALL、CHANGE_QTY、CHANGE_SKU、CHANGE_SERVICES、CHANGE_LINE_ATTRS、REMOVE、CLEAR_INVALID、SET_FIELD；版本不一致不报错）、`specOptions`、`count`、`mergeGuest`；CART 模式计价（不算运费与税）
- `CheckoutApi`（web-buyer）：`createSession`、`getSession`、`applyActions`（`CheckoutAction` 15 种，同批原子，CHECKOUT_VERSION_CONFLICT / CHECKOUT_ACTION_UNSUPPORTED / CHECKOUT_ACTION_INVALID；迭代 2 不支持券、赠品、服务、时段）、`submit`（幂等键 submitToken；TRADE_PRICE_CHANGED 带最新结果）、`checkPaymentRisk`（签发 RiskTicket）、`getSubmitResult`
- `BuyerOrderApi`（web-buyer）：`list`、`detail`、`cancel`（迭代 2 仅待支付，先 tryClose）、`checkPayable`（签发 PayableToken）、`pay`（切片 4 追加：待付款父单重新支付，交易编排支付，变更 #91）
- `SellerOrderApi`（web-admin，sellerId = 1）：`list`、`detail`；`OpsOrderApi`（web-admin）：`search`、`detail`、`logs`
- `PriceCalcApi`（web-buyer）：`display`（详情页预估到手价）、`cart`
- `PurchaseLimitApi`（web-admin / web-buyer）：`save`、`list`、`getLimitView`
- `OrderActionPolicy`（`evaluate` / `check`，唯一的可执行操作判定）、`OrderActionCalculator`、`OrderActionCodes`
- 共享视图与枚举：`OrderStatus`（canTransitTo）、`ReceiverSnapshot`（toString 掩码）、`LineView`、`OrderDetailView`、`SellerOrderRowView`、`PriceBreakdownView`（含 regulatoryFee）、`ActionView`、`ActionPermission`、`SaleAttr`；`OrderTrigger`、`CloseReason`、`CompleteType`、`OrderRefundStatus`、`OrderSource`、`OrderType`、`AftersaleSummary`、`ServiceMode`、`OperatorType`、`Viewer`、`BuyerOrderTab`、`CheckoutSource`、`CouponMode`、`LimitScope`、`LimitWindow`、`CountDimension`
- `TradeError`（TRADE_ 与 CHECKOUT_）
- 事件（shop-events `events.trade`）：`OrderCreated`、`OrderPaid`（子单金额明细带 bearer / purpose，另带行与金额汇总供通知邮件）、`OrderClosed`（带行）、`PaidAfterClosed`、`SubmitAborted`、`CartItemAdded`、`CartItemRemoved`；共用 `OrderLineBrief`
- 订阅（迭代 2）：`PaySucceeded`（校验金额 → WAIT_SHIP、同事务库存 deduct、税务 commit、发 OrderPaid；父单已关闭发 PaidAfterClosed）、`RefundSucceeded`（PAID_AFTER_CLOSED 记退款账本）、自身 `OrderCreated`（删除购物车行）
- `TaxRecalcQueryApi`（web-admin，settlement:read；切片 5 追加，变更 #101）：降级估算税的补算记录 `list` 与汇总 `summary`（估算 / 重算 / 差异）
- 定时任务（迭代 2）：超时关单 trade.pay-timeout-close（每分钟扫 parent_order.idx_unpaid_deadline + 读时判定，关单前 tryClose）；计数校正 trade.unpaid-quota-reconcile（每小时）与 trade.limit-count-reconcile（每日，变更 #100）；税务补算 trade.tax-recalc（每小时，变更 #101）
- 后续：收据、rebuy、SubscriptionApi（二期）

迭代 3 切片 0 契约追加（实现随切片 4 / 切片 3 联调；`docs/design-changes/iteration-3.md` #10、#21–#24、#32）：
- `TradeInternalApi`（只给售后）：`pauseAutoComplete` / `resumeAutoComplete`（`AutoCompleteHoldReason`）、`getOrderForAftersale`、`getRefundable`（`RefundableView` / `LineBalance` / `FreightBalance`，组件余额为 pricing-core `ComponentBalance`）；不放 getOrderForFulfillment——交易在支付成功推进时调用履约 `fulfill` 建履约单（变更 #10，待用户确认）
- `InvoiceSourceApi`（只给 invoice，中国站 C3-4c，cn-#39；ArchUnit 守）：`source(orderNo)` → 行净额（实付 − 已退）、未退数量、税码、下单税率与运费余额（`getRefundable` 的 `FreightBalance.balance()`），不含收货人信息
- `BuyerOrderApi` 追加 `previewAddressChange`、`changeAddress`（default）；`cancel` 签名不变、语义扩展到付款后（`CancelRequestReason`）
- `OpsOrderApi` 追加 `forceClose`、`cancelByOps`、`completeByOps`、`postponeCompletion`、`changeAddressByOps`（default）
- channel-tax `TaxProvider.adjust`（default，按子单）
- `TradeError` 追加 TRADE_ADDRESS_CHANGE_LIMIT、TRADE_ADDRESS_FEE_INCREASED、TRADE_ADDRESS_UNDELIVERABLE、TRADE_ADDRESS_VERSION_CONFLICT、TRADE_CANCEL_NOT_ALLOWED、TRADE_DISPUTE_HOLD
- 事件追加（shop-events `events.trade`）：`OrderCancelRequested`、`OrderAddressChanged`（不带地址，只带州与 zip3）、`OrderAdjustmentRefunded`（`AdjustmentSplit`）、`OrderCompleted`、`OrderRecallRefundRequired`；共用 `OrderFeeDiffBrief`

## 实现（迭代 2 切片 4）
- 计价：`application/pricing` 的交易步骤只往上下文放输入，不写金额组件——OfferCheck 3（offer 快照、在售 / gift_only / 预售 / 不可售位 / 配送限制）、LimitCheck 5（限购只读校验 + 可售量提示）、BasePrice 10（PriceQueryApi.getEffectivePrices）、Split 20（previewSourcing + `domain/SplitPlanner`，预计送达）、OrderPromotion 30（calculateFreight 按“卖家 + 配送方 + 配送方式”一次、Allocator 按重量分摊；营销 quote）、Gift 35、Tax 60（TaxBases 取计税基数，摘要一致复用税计算）。引擎 `TradeConfiguration` 用 pricing-core `DefaultPricingEngine.withLibrarySteps`（落账 11–61 与汇总 90 在库内）；上下文 `domain/TradePriceContext`（携带 `TradePricingInput` 与 `TradePricingFacts`）
- 购物车 `application/cart`：内存模型 `CartModel` → 登录（cart_item / cart_meta，本地事务，version + 1）或游客（Redis cart:guest:{token}，Lua 比较 version）写回；`CartCatalog` 读快照、有效价、可售量与限购；`CartViews` 组装 CartResult（CART 模式计价）
- 购物车代码结构（iteration-5 #884）：`CartService`（CartApi 入口：读、加购、操作列表、可售标记、游客合并）、`CartAddPolicy`（加购判定）、`CartLineEditor`（操作执行与数量截断）、`CartWriter`（写回与冲突重试）、`CartSpecOptions`（换规格候选）、`CartChecks`（入参与行查找校验）。
- 结算 `application/checkout`：会话与结果缓存、计价快照（`domain/CheckoutSnapshot` 内含 pricing-core PriceSnapshot）在 `CheckoutStore`（Redis）；`CheckoutCalculator` 一次计算（地址快照 → 计价 → 风控 → 组装 → 新 submitToken）；操作处理器 `CheckoutActionHandlers`（CHANGE_QTY / CHANGE_SKU / REMOVE_LINE / CHANGE_LINE_ATTRS / SET_ADDRESS / SET_SHIPPING / APPLY_PROMO_CODE / REMOVE_PROMO_CODE / SET_FIELD）；`CheckoutApplicationService` 编排提交（幂等 submitToken、处理中标记、SUBMIT 重算比对、废单记录与 SubmitAborted），支付在 `CheckoutPayments`，付款风控签发 RiskTicket 在 `CheckoutPaymentRisk`，重复提交与提交结果查询在 `SubmitResultQuery`（iteration-5 #873；依赖单向：提交 → 结果 → 支付 → 付款风控）；`OrderPlacementService` 同一事务内限购计数 → 待付款配额 → 营销 lock → sourceAndLock → 落单 → OrderCreated
- 订单 `application/order`：`OrderPaymentListener`（PaySucceeded → 父单条件更新 → 子单 WAIT_SHIP、库存 deduct、买家已付统计、OrderPaid；父单已关闭发 PaidAfterClosed；RefundSucceeded(PAID_AFTER_CLOSED) 记退款账本）、`OrderCloseService`（先 tryClose，再本地事务关单、unlock、回退限购与配额、OrderClosed）、`PayTimeoutCloseJob`（worker，trade.pay-timeout-close，每分钟）、`OrderFollowUpListener`（OrderCreated 删购物车行、OrderPaid 税务 commit）、买家 / 卖家 / 运营查询与 `OrderViews`
- 限购 `application/limit`：`PurchaseLimitService`（规则维护与审计、只读校验、提交时 Redis Lua 原子计数 + purchase_record、关单返还、付款前 CARD 维度复核）、`UnpaidQuota`（账号 / 地址 / 设备三维待付款配额，默认 3，sys_config trade.unpaid-quota）
- 计数校正 `application/limit/CounterReconciler`（任务 `CounterReconcileJobs`，worker）：待付款配额以 UNPAID 父单数、限购计数以 purchase_record 为准；只修正连续两轮观察到的同一差异（观察存 trade:reconcile:{unpaid|limit}），Lua 比较后设置
- 税务补算 `application/tax/TaxRecalcService`（任务 `TaxRecalcJob`，worker；表 order_tax_recalc）：OrderPaid（tax_estimated）登记 → 按父单重建计税请求 quote(SUBMIT)，仍估算留 PENDING；否则记差异（QUOTED）并 commit（COMMITTED）；不改订单金额与账本
- 税务冲回入口 `application/tax/PendingTaxReversals`（表 order_tax_reverse_pending，迁移 V202612229905，变更 iteration-5 #1028）：售后退款与拒付败诉的冲回都经 `reverseOrDefer`；估算税子单补算未提交时记待办，补算提交后 `flush` 补发、任务每轮收尾 `flushCommitted` 兜底；失败次数上限 `trade.tax-reverse-pending.max-attempts`（默认 10）到达后转 FAILED 并打 ERROR
- 可执行操作：`domain/DefaultOrderActionPolicy`（同时是 OrderActionPolicy 与 OrderActionCalculator），内置流程 `domain/BuiltinFlow`
- sys_config：trade.pay-timeout（PT15M）、trade.pay-timeout-low-stock（PT5M）、trade.pay-timeout-grace（PT1M）、trade.unpaid-quota（3）、trade.split.max-groups（10）
- Redis 键：cart:guest:{token}、trade:cart:added:{userId}:{offerId}（加购事件 5 分钟去重）、trade:checkout:session:{sid}、trade:checkout:result:{sid}、trade:checkout:source:{sid}（过期后跳转用，1 天）、trade:submit_token:{token}（快照，10 分钟）与 `:processing`、trade:limit:{limitId}:{window}:{dim}:{value}、trade:unpaid:{dim}:{value}、trade:reconcile:{unpaid|limit}（校正任务上一轮观察到的差异）

## 实现（迭代 3 切片 4，`docs/design-changes/iteration-3.md` #100–#112）
- 建履约单：`OrderFulfillmentStarter` 监听本模块 OrderPaid（支付推进提交后，失败由事件发布登记重投，不回滚支付推进；变更 #113）对实物子单调 `FulfillmentApi.fulfill`（`FulfillCommands` 从下单快照组装：收件信息、行、重量与危险品等级（offer_snapshot 迭代 3 起写入）、承诺发货与送达）
- 履约事件 `OrderFulfillmentListener`：PackageShipped → outbound_at；OrderShipped（allShipped）→ SHIPPED、auto_complete_at（平台配送）；ShipmentPickedUp（商家配送）设截止；OrderDelivered → delivered_at、截止 min(当前, 签收 + T2)；PackageDelivered → 行 signed_at；LogisticsException / PackageReturnedToSender / PackageLost 写暂停，PackageTrackingRecovered / PackageRecovered 解除；状态不允许时记 illegal_transition
- 完成 `OrderCompletionService`（暂停 / 恢复、自动完成、运营代完成与延后）+ `AutoCompleteJob`（worker，trade.auto-complete，每 10 分钟）；表 auto_complete_hold
- 售后联动 `OrderAftersaleListener`（行 / 子单售后汇总；AftersaleRefunded 写退款账本 `RefundLedger`（组件累计 ≤ 原值，子单已退与 refund_status 以账本为准）、行已退、交付前退完关单（ALL_REFUNDED，OrderClosed wasPaid = true）、解除丢件 / 退回暂停，最后发 `OrderRefundRecorded`（账本幂等挡住的重复投递不发；电子发票据此对账，cn-#53））；税务冲回 `OrderTaxReverseListener`（独立监听）
- `TradeInternalService`：pause / resumeAutoComplete、getOrderForAftersale、getRefundable（组件余额 = order_amount_detail − order_refund_detail）
- 付款后取消 `OrderCancelService`：OrderActionPolicy（CANCEL_AFTER_PAY / CANCEL_BY_OPS）→ cancel_request_no 条件更新 → OrderCancelRequested（冷静期内 BUYER_CANCEL_IN_COOLING，之后 BUYER_CANCEL_REQUEST，客服 OPS_CANCEL）
- 改地址 `application/address`：`AddressChangeService`（试算与修改，买家与运营共用；风控、履约 updateReceiver 与回滚、本地事务、事务外差额退款）、`AddressRefundListener`（OrderAddressChanged 兜底退款与 TaxProvider.adjust；RefundSucceeded / RefundFailed(ADDRESS_CHANGE) → 退款账本与 OrderAdjustmentRefunded）；纯计算 `domain/AddressChangeMath`；表 order_address_change（地址 AES-GCM 密文）
- 运营操作（`AdminOrderServices.OpsOrderService`）：forceClose、cancelByOps、completeByOps、postponeCompletion、previewAddressChangeByOps / changeAddressByOps，审计与本地变更同一事务
- 可执行操作 `DefaultOrderActionPolicy`：迭代 3 动作与订单事实 `OrderFacts`；改地址按父单口径（`OrderViews.context(…, parentScope)`）
- 巡检：迭代 3 的 trade.consistency-check 已在迭代 4 迁到报表模块 report.consistency-check（用户决定 #4，变更 iteration-4 #23；规则 `report.domain.ConsistencyRules`，结果表 consistency_diff）。trade_consistency_diff 保留（前向兼容，旧记录已复制到 consistency_diff），本模块不再读写，确认无回滚需要后删除
- sys_config（迭代 3）：trade.auto-complete.promise-buffer（P7D）/ no-promise（P10D）/ after-delivered（P7D）/ after-resume（P3D）、trade.cancel.cooling-period（PT30M）、trade.address-change.max（2）

## 迭代 3 切片 2（营销接入，变更 iteration-3 #65、#74）
- 结算会话选券：`CheckoutSession.Input` 追加商品券 / 运费券槽位，处理器 APPLY_COUPON / REMOVE_COUPON / SET_COUPON_MODE（券类型经营销 BuyerCouponApi.myCoupons 判定槽位）；`OrderPromotionStep` 把选券模式映射为营销 Selection（MANUAL 空槽位传 0），营销 quote 结果存 `TradePricingFacts.quoteResult`；`CheckoutCalculator` 输出券候选（couponOptions）与选券操作
- `PriceCalcApi.display` 逐个 offer 单件计价并给出 CouponHint

## 测试
- 单测：`domain/TradeDomainTest`（拆单、单号、限购窗口、可执行操作、计价上下文、会话输入）、`domain/Iteration3DomainTest`（改地址差额、迭代 3 可执行操作、次数上限文案随配置；禁止组合测试随巡检迁到 report 的 ConsistencyRulesTest）、`application/address/AddressChangeRulesTest`、`application/checkout/OrderSnapshotFactoryTest`、`application/order/OrderProgressRulesTest`（完成截止时间、取消原因、售后汇总、组件校验、税务冲回行）、`application/checkout/CheckoutCalculatorTest`（变化提示、配送方式继承）、`application/order/PayTimeoutCloseJobTest`、`application/limit/CounterReconcileJobsTest`、`application/tax/TaxRecalcJobTest`、`application/checkout/CouponSelectionTest`（选券槽位、模式切换、券候选文案、Selection 映射、详情页券提示）；`application/checkout/OrderNumbersTest`（占号、撞号重试，iteration-5 #1058）
- 集成：app 的 `TradeFlowIntegrationTest`（含税务补算与计数校正，Order 13 / 14；迭代 3 切片 4 Order 20–24；review 追加 Order 25 并发退款账本）、`TradeChainIntegrationTest`（不用替身的退出标准全链路）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、product（batchGetOfferSnapshot、getEffectivePrices）、inventory（previewSourcing / sourceAndLock / unlock / deduct / batchGetStock / getAllocations）、promotion（quote / lock / dropGift / checkIdentityOnPay）、fulfillment（calculateFreight / estimateDelivery；迭代 3：fulfill、verifyAddress、checkAddressModifiable、updateReceiver、listDeliveries / listPackages）、payment（startPayment / preparePaymentMethod / confirmPayment / tryClose / refund）、user（addressForOrder、getBuyer、listAddresses、RiskApi.assess、AuditApi.record）、channel-tax（TaxProvider，ArchUnit 规定只有 trade 能调）。另依赖纯 Java 库 shop-pricing-core（非 Modulith 模块）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: trade）。迭代 3 切片 4 新增 auto_complete_hold、order_address_change、trade_consistency_diff，trade_order 追加 outbound_at 与取消请求列（V202612084001）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 4 切片 2（拒付与早期欺诈预警，变更 iteration-4 #46、#47、#49）
- `application/order/OrderDisputeListener`：DisputeOpened → 父单下已付子单记 `trade_order_dispute`（OPEN）+ auto_complete_hold(DISPUTE)；DisputeClosed → 解除，败诉 / 接受按 `DisputeShares`（子单剩余额：实付 − 已退、税 − 已退税，pricing-core `DisputeSplit`）拆到子单回写台账（iteration-4 #410）；税务冲回在 `DisputeTaxReverseListener`（消费键 trade.disputeTaxReverse，按行组件余额 `domain/DisputeTaxLines`，幂等键 拒付号-序号，降级估算且补算未提交的跳过告警；渠道失败只重试它）；结算经 `api/DisputeLossQueryApi` 取同一拆分；EarlyFraudWarningReceived → 未出库且无进行中拒付 `OrderCancelService.requestSystemCancel`（OrderCancelRequested(EARLY_FRAUD_WARNING)），否则订单日志 EFW_MANUAL_REVIEW 转人工
- disputeHold（订单可执行操作 `OrderFacts.disputeHold`、售后订单视图）取自 trade_order_dispute 的 OPEN 记录（`OrderViews.disputeHold`）
- 表 trade_order_dispute（V202612215005）；测试 `domain/DisputeTaxLinesTest`，链路 app `DisputeChainIntegrationTest`

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #130、#135）
- `application/order/DisputeLossCloser`：DisputeClosed LOST / ACCEPTED → 整笔扣回（`DisputeShares.parts` 份额 + 已退 ≥ 实付；台账已结案读台账）、WAIT_SHIP 未出库、无进行中售后、正向发货单无出库件的子单：同步 `FulfillmentApi.interceptDelivery`（幂等键 DL + 雪花号）→ `StockApi.releaseUnshipped`（拒付号:子单号）→ `OrderProgressMapper.closeDisputeLost` → OrderClosed(DISPUTE_LOST, wasPaid = true)；其余记订单日志 DISPUTE_LOST_MANUAL 转人工
- `CloseReason.DISPUTE_LOST`、`OrderTrigger.DISPUTE_LOST`；refund_status = CHARGEBACK（`OrderRefundStatus` 追加），退款账本与 refunded_amount 不变（拒付扣回金额记在 trade_order_dispute）；买家副标题说明经发卡行退回
- 测试 `application/order/DisputeLossCloserTest`、`DisputeSharesTest`（部分退款后拒付的精确金额）、`DisputeTaxReverseListenerTest`；链路 app `DisputeChainIntegrationTest` 场景 A

## 2026-11-02 全面 review（分支 refactor/review-trade）
- 缺陷修复：`RefundLedger.record` 先 `OrderProgressMapper.lockOrder`（SELECT … FOR UPDATE 子单行）再做幂等、组件校验与 refunded_amount 回写，同一子单并发退款串行化；
  `RefundSucceeded(PAID_AFTER_CLOSED)` 改经 `RefundLedger` 记账（按 (bizNo, 子单) 幂等，再投递不再撞唯一键）；MODIFY_ADDRESS 次数上限文案随 trade.address-change.max
- 拆分（行为不变）：
  - 改地址：`AddressChangeService`（编排、落库、退款）+ `AddressChangePlanner`（试算：可改判定、运费按重量分摊、按父单重算税、预计送达）+ `AddressChangeRules`（幂等键、风控请求号、原因码 → 错误码、地址转换）
  - 落单：`OrderPlacementService`（资源预占 reserveLimits / lockPromotion / lockStock 与写单编排）+ `OrderRows`（父单 / 子单 / 订单行组装）+ `OrderSnapshotFactory`（下单快照、承诺发货时间）
  - 结算：`CheckoutCalculator`（计算编排）+ `CheckoutViews`（警告、分组、可执行操作、券候选、金额分解、变化提示）；`CheckoutApplicationService.submit` 拆出 verifySubmit / placeOrAbort；`CheckoutService.createSession` 按来源拆 fromCart / buyNow
  - 支付推进 `OrderPaymentListener.handlePaid` 拆出 advanceOrders / publishPaid；税务补算 `TaxRecalcService.recalcParent` 拆出 requeueExpired / commitQuoted
- 共用：`application/tax/GroupTaxes`（GroupTax 的税 / 州规定费用汇总，补算与改地址共用）、`domain/OfferDisplay`（offer 展示标题与规格，购物车 / 结算 / 订单行共用）
- 枚举：内部 `domain/PayStatus`（parent_order.pay_status）；订单日志的状态迁移事件与操作人用 `OrderTrigger` / `OperatorType`（非迁移事件 CREATE、DISPUTE_OPENED、DISPUTE_CLOSED、EFW_MANUAL_REVIEW、DISPUTE_LOST_MANUAL 仍为字符串）；
  `TradeSqlMapper.countedQuantity` 收 `CountDimension`，SQL 内 `<choose>` 选列（不再 `${column}`）
- Mapper SQL 与 Lua 脚本为文本块
- 测试：`application/address/AddressChangeRulesTest`、`application/checkout/OrderSnapshotFactoryTest`；app `TradeFlowIntegrationTest` Order 25（并发退款账本）与 Order 8 追加（关单后到账退款再投递幂等）

## review 跟进 C（2026-11-02，变更 iteration-4 #192）
- 锁序约定：同一事务既改 trade_order 又改 order_item 时先 `OrderProgressMapper.lockOrder`；`OrderAftersaleListener` 两个监听（AftersaleStatusChanged、AftersaleRefunded）都先锁子单行
- 报表索引迁移 V202612219101（trade_order idx_paid / idx_updated、parent_order idx_paid、order_refund_detail idx_created、order_tax_recalc idx_quoted，供 report 只读查询，#195）
- 测试 `application/order/OrderAftersaleLockOrderTest`

## review 跟进 D（2026-11-02，变更 iteration-4 #204、#205）
- `parent_order.terms_version`（V202612218902）：`OrderPlacementService` 落单时按 `LegalVersions.termsVersion(sys_config)` 写入当时有效的条款版本（服务端为准，`SubmitOrderCommand.acceptedTermsVersions` 不采信）
- 结算可用券 `CheckoutActionHandlers.CouponSlots.owned` 按 PageQuery 上限 100 翻页（最多 2000 张）

## 提示文案 I18N（变更 iteration-4 #233）
- 计价警告只给 key + 参数：`PriceWarnings.of(code, lineKey)` / `variant(code, lineKey, V_*, args…)`（变体常量 `V_*`）、`keyed`（结算页补充的 RISK_BLOCKED / RISK_CHALLENGE）、`literal`（只用于转述履约 undeliverableReason）；文案在 common-core `i18n/messages.properties`，web-buyer 按 Locale 解析。禁止在 pricing 步骤、PriceWarnings、CheckoutViews 写字面量文案（semgrep `biz-message-literal`）
- `PurchaseLimitService.LineVerdict` 追加 `limit`、`perCustomer`（限购警告文案 `LIMIT_EXCEEDED.perOrder/perCustomer`）
- 测试 `domain/PriceWarningsTextTest`（英文逐字不变、key 与参数、Redis 旧 JSON 可读）

## 交易缺陷修复（2026-11-03，变更 iteration-4 #280–#286）
- 赠品归组：`GiftStep`（35）加入赠品行后按卖家用同形请求（商品行 + 带主商品 offer 的赠品行）调 previewSourcing，经 `SplitPlanner` 重拆——同仓并入主商品分组，异仓单独成组（运费 0、只提供 STANDARD、按其仓估算送达）；重拆改变商品分组或超上限时退回并入主商品分组。`SplitStep` 的 `previewLine` / `recordPreview` / `splitLines` / `estimate` 为共用静态方法；`TradePricingFacts.previewWarehouse` 为 lineKey → 仓
- 落单：`OrderRows.withoutLines` 去掉只缺赠品时被放弃的赠品行（子单 / 父单金额随之扣减）；整组被放弃的赠品分组不建子单；落单读 `calc.normalizedInput()`（继承后的配送方式与子单参数）
- 结算：`CheckoutCalculator` 复用会话风控结论（地址未变时，`reusable` / `known`），子单参数按 `inheritByGroup` 与配送方式同规则继承；提交比对用 `PriceSnapshot.sameBuyerVisible`（任何买家可见价格项变化都重新确认）；废单原因换仓记 PRICE_CHANGED、CHALLENGE 记 RISK_CHALLENGE
- 购物车：登录购物车写回按 cart_meta.version 条件递增（`TradeSqlMapper.casCartVersion`，事务外 `ensureCartMeta` 建行），冲突回滚后重读重试最多 5 次，仍冲突 COMMON_CONFLICT；`deleteUserLines` 先递增版本再删行
- 运费分摊复用 pricing-core `FreightSplitter`
- 测试：`application/pricing/GiftStepTest`、`application/checkout/CheckoutRiskReuseTest`、`application/checkout/OrderRowsTest`、`CheckoutCalculatorTest` 追加；app `TradeFlowIntegrationTest` Order 26（真实库存第二个仓：赠品异仓单独成组一次提交成功、赠品分组整组缺货不建子单、同仓赠品缺货金额一致）、Order 27（并发加购不丢数量）
- 后续项（#286）：`PriceCalcApi.display` 60 秒匿名缓存（随详情页接入）、购物车凑单提示（需营销 Nudge 带卖家与文案 key）

## 提示文案 I18N 第二阶段 · 交易（2026-11-03，变更 iteration-4 #290–#299）
- 错误与提示只给 key + 参数：`new BizException(code, MessageText.variant(...))`；`CheckoutActionHandler.Invalid(MessageText)`、`FieldWhitelist.validate` → `Optional<MessageText>`、`CartAddPolicy.addVerdict` → MessageText；semgrep `biz-message-literal` 覆盖全模块（含 formatted / 三元）
- api 记录带 key：`PriceChange.keyed`（`price.change.*`）、`CartAdjustment.keyed`（`cart.adjustment.*`）、`PromoCodeView.keyed`、`ActionView.disabled(code, MessageText, deadline)`（`reasonKey` / `reasonArgs`，`DefaultOrderActionPolicy.check` 按同一 key 抛错）；英文 message 构造时从资源填（Redis 旧数据只有英文）
- `PriceWarnings.blockedDetails`：TRADE_SUBMIT_BLOCKED 的 details（code / lineKey / reason + reasonKey / reasonArgs，web-buyer 本地化 reason 后去掉内部字段）
- `OrderPromotionStep.undeliverable`：履约给出 `undeliverableText` 时按 key 构造 UNDELIVERABLE 警告
- `PurchaseLimitService.LineVerdict` 去掉无消费方的 message 字段
- 换仓回滚（WarehouseChanged）后 `OrderPlacementService.evictPreviews(calc)` 经 `StockApi.evictPreview` 清库存选仓预演缓存，再按 CONFIRM 重算（#295）
- 未迁移的展示标签（订单状态 / 副标题、购物车失效短标签、券不可用原因、ActionPermission.reason）见 #299
- 测试 `domain/TradeMessagesTextTest`（新 key 与原英文逐条比对）、`application/pricing/UndeliverableWarningTest`；app `TradeFlowIntegrationTest` Order 28（换仓回滚后立即重新确认成功）

## 一期收尾 · 切片 P（变更 iteration-4 #360、#366）
- `TradeInternalService.getRefundable` 的组件余额带出 order_amount_detail.purpose（赔付券拆分记账）
- `CheckoutApi.PaymentMethodConfirmation` 追加 `savedMethodId`、`savePaymentMethod`（2 参构造器保留）与 `present()`；`CheckoutPayments.pay` 透传给 startPayment，使用已保存的卡时允许没有确认令牌

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #330–#339）
- 换仓直接落单：`CheckoutApplicationService.placeOrAbort` 捕获 WarehouseChanged → 清预演缓存 → `resubmitIfUnchanged`（复用风控结论按当前库存重算 SUBMIT，比 CONFIRM 快照 sameBuyerVisible、expectedPayAmount、各行预计送达 `sameDelivery`、无阻断）→ 同父单号再 place 一次；否则 TRADE_PRICE_CHANGED（#330）
- 计价：`PriceCalcApi.display` 游客结果走 `application/pricing/DisplayPriceCache`（60 秒，PriceChanged 清 offer、PromotionChanged 全清，`@TransactionalEventListener` + common `LocalCacheInvalidation` 广播）；`PriceCalcApi.deliveryPreview`（`DeliveryPreviewService`：配送限制 → previewSourcing → calculateFreight → estimateDelivery，不锁库存）；凑单提示 `PromoNudges`（购物车店铺分组 `CartShopGroup.hints` / `PromoHint` 与 `PriceCalcApi.cart` 的 `SellerPromoHint` 同源）
- 再次购买与收据：`BuiltinFlow` 买家付款后各阶段与已关闭有 REBUY / DOWNLOAD_RECEIPT，`OrderFacts.hasReceipt`；`application/order/RebuyReceiptService`（`reorderLines` 供 rebuy 与 CheckoutApi REORDER 来源共用、`receipt` 即时组装）；`BuyerOrderApi.rebuy` / `receipt`（`RebuyView`、`ReceiptView`、`ReceiptOrder`）
- 内部备注与导出：表 order_remark（V202612222201）；`OpsOrderApi.addRemark` / `remarks` / `export`（`OrderRemarkView`、`OrderExportRow`）
- `TradeInternalApi.OrderForAftersaleView.shipToZip3`（当前收货邮编前 3 位，售后 INR 比对）
- Redis 频道：shop:cache-evict:trade.display-price
- 测试：`application/checkout/WarehouseSwitchDeliveryTest`、`application/pricing/DisplayPriceCacheTest`、`application/pricing/DeliveryPreviewServiceTest`、`domain/TradeDomainTest`（已关闭可再次购买、收据需付款）；app `TradeFlowIntegrationTest` Order 28–31

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #66、#68）
- 召回触达：`application/order/RecallNoticeListener`（ProductRecallOpened → 登记任务并立即推进一轮）、`RecallNoticeService`（实现 `api/TradeRecallApi`：progress / advance；扫描按 item_id 游标匹配 order_item.product_id 或 offer_id，已付款子单登记 recall_notice + recall_notice_item，待支付父单在事务外 `OrderCloseService.close(PRODUCT_BLOCKED)`；发送逐子单发 `OrderRecallRefundRequired`（带 recallNo、remedy、recallTitle）并标记 SENT；两轮扫描，第 2 轮在 rescan_at 后）、`RecallNoticeJob`（worker，trade.recall-notice，每分钟第 30 秒）；纯规则 `domain/RecallScan`（测试 `RecallScanTest`）
- `infrastructure/RecallNoticeMapper` 的读方法一律 `flushCache`：监听器为 NOT_SUPPORTED，事务同步仍开启，整个方法共用一个 SqlSession，不刷新会读到一级缓存里的旧任务行
- sys_config：trade.recall.rescan-delay（PT30M）、trade.recall.scan-batch（500）、trade.recall.scan-max-batches（20）、trade.recall.send-batch（200）
- 表 recall_notice_task、recall_notice、recall_notice_item（V202612222802）；`OrderRecallRefundRequired` 首次由本模块发布
- 测试：app `AftersaleFlowIntegrationTest#productRecallReachesBuyersAndOpensReturnlessRecallRemedies`（触达、两轮扫描到 DONE、重投不重复）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- 下单快照 `OrderSnapshots.OfferSnapshot.fulfillmentConfig`（虚拟商品；12 参构造器保留），`FulfillCommands` 带入 `FulfillmentLineDto.fulfillmentConfig`；`OrderFulfillmentStarter` 对全部履约类型调 fulfill
- `application/order/OrderVirtualListener`：FulfillmentSucceeded → SHIPPED（凭证设 auto_complete_at = 发放 + N 天），FulfillmentFailed → 订单日志，VoucherRedeemed / VoucherExpired / CredentialViewed(allViewed) → `OrderCompletionService.completeVirtualIfSettled`
- `OrderCompletionService`：完成方式 VIRTUAL_SETTLED / ISSUED_PLUS_N（`CompleteType` 追加）；服务券不按时间完成（未到终态清 auto_complete_at）；依赖 FulfillmentApi.virtualState
- `OrderAftersaleListener`：虚拟子单退款后，未获得价值的全额退款 SHIPPED → CLOSED（`OrderProgressMapper.closeVirtualAllRefunded`），否则判完成
- `BuiltinFlow.stageActions(status, fulfillmentType)` / `buyerStatusText(status, fulfillmentType)`：虚拟子单 VIEW_CODE、无改地址，文案 Ready to use / Code issued / Completed；`DefaultOrderActionPolicy` VIEW_CODE
- `LimitCheckStep`：凭证可售量 = 凭证池可用数，不足 OUT_OF_STOCK 阻断；服务券不限量
- 测试：`domain/TradeDomainTest#virtualFlowsShowCodesInsteadOfLogistics`；app `VirtualGoodsChainIntegrationTest`

## 迭代 5 切片 5E：PayPal（变更 iteration-5 #102、#107、#111）
- `CheckoutApi.createPayPalOrder(userId, sid, submitToken)`（按该 token 的 CONFIRM 快照应付金额经支付建 PayPal 订单，幂等键 会话 + token；token 不是当前 token 或快照过期 CHECKOUT_SUBMIT_TOKEN_INVALID）、`BuyerOrderApi.createPayPalOrder(userId, parentOrderNo)`（重新支付，按 checkPayable 金额）；返回 `CheckoutApi.WalletOrderView`
- 提交 / 重新支付：`methodOf("PAYPAL")` → PaymentMethodType.PAYPAL（confirmationRef = PayPal 订单号）；`CheckPaymentRiskCommand` 追加 paymentIdentityType（旧构造器 CARD），风控 ATTR_PAYMENT_TYPE 传 PAYPAL
- 订单支付方式摘要：PayPal 为“PayPal”（`OrderPaymentListener.brief`）
- 测试 `application/checkout/PayPalMethodTest`、`application/order/PaymentBriefTest`

## 波次 1 遗留修复 W1F（变更 iteration-5 #181）
- `RecallNoticeListener` 追加 ProductChanged(BLOCKED)（blockSource = RECALL 的跳过）→ `RecallNoticeService.openBlock` + `runOnce`：复用召回扫描与两轮推进，`recall_notice_task.kind = BLOCK`（V202612224201），任务键 `blockKey` = BLK{产品}-{版本}；只登记 WAIT_SHIP 子单（`RecallScan.plan(hits, Kind)`），待支付按 PRODUCT_BLOCKED 关单，发 OrderRecallRefundRequired（reason = PRODUCT_BLOCKED，无 recallNo）
- 测试 `domain/RecallScanTest`；app `AftersaleFlowIntegrationTest#plainProductBlockClosesUnpaidOrdersAndRefundsUnshippedLines`
## 迭代 6 切片 6B（变更 iteration-5 #158–#160）
- `application/cart/AbandonedCartProvider` 实现 notification 的 `AbandonedCartSource`（依赖追加 notification :: api）：候选按 cart_meta.updated_at（V202612224304 索引），复核购物车未再更新、更新前 1 小时起无新父单、有可购买行（CartApi.list 的有效行）
## 迭代 6 切片 6A（送装与安装，变更 iteration-5 #122、#123、#129、#130）
- `application/pricing/ServiceLineStep`（order 4）：按 offer_service 展开服务子行，SERVICE_NOT_AVAILABLE / SLOT_REQUIRED；`TradePricingFacts.providerDelivery`；`SplitPlanner` SHIP_MODE 维度；服务方配送分组不收运费
- 结算：`CheckoutServices`（服务选项、时段、连带失效）、处理器 ToggleService / HoldSlot；`CheckoutSession.Input.slotHolds`；`OrderPlacementService.renewSlots` 续期到 pay_deadline（同事务）；`OrderCloseService` 关单释放
- 购物车：`domain/ServiceSelection`（互斥、依赖）、`CartLineEditor.changeServices`；再次购买带回可选服务
- 流程：`BuiltinFlow.orderFlowType(…, hasInstall)`；`OrderFulfillmentListener` 工单事件维护 SERVICE_PENDING；`OrderViews.serviceHints`、`LineView.service`；改地址校验覆盖 SERVICE_NOT_COVERED
- 依赖：fulfillment `ServiceAppointmentApi`；测试 `domain/ServiceSelectionTest`

## 切片 U3（变更 iteration-5 #252）
- `api/FlowQueryApi`（交易流程查看，只读）：`application/order/FlowQueryService` 读 `BuiltinFlow`（新增 nextStages、timeouts）与 `infrastructure/FlowStatsMapper`（未到终态子单数）

## 验收修复 B（变更 iteration-5 #320–#349）
- `application/cart/TradePrivacyHandler`（处理模块追加 trade：删除请求清购物车）；`OrderVirtualListener.on(VoucherRedemptionReversed)` → `OrderCompletionService.reopenVirtualIfUnsettled`（VIRTUAL_SETTLED 子单退回 SHIPPED，`OrderTrigger.VOUCHER_REVERSED`）；测试 `application/cart/TradePrivacyHandlerTest`、app `VirtualGoodsChainIntegrationTest`

## 功能收尾 C（变更 iteration-5 #355–#359）
- `domain/LineAttrs`（买家属性判定、订单行快照、按环节取标签与属性、拆单标签）；`CartService` 加购 / 改参数 / 换规格，`CheckoutActionHandlers.ChangeLineAttrs`，`CheckoutApplicationService.requireLineAttrs`（提交复核）；`OrderRows.item` 写 tags、ext_attrs；`SplitPlanner.SplitLine.splitTag`；`OrderPromotionStep` 带 tagCodes；`api/OrderTagApi`、`application/order/OrderTagService`，表 order_tag；依赖追加 platform-config
- 测试 `domain/LineAttrsTest`；app `TradeChainIntegrationTest` Order 7

## 功能收尾 E（变更 iteration-5 #410、#413）
- `LineAttrs.Check.unresolved()`：缺必选或已选值失效；`CartViews` / `CheckoutViews` 据此给行上的 `attrOptions`、`unresolvedAttrs`、`CHANGE_LINE_ATTRS` 与阻断警告 `PriceWarnings.ATTR_REQUIRED`，提交复核（requireLineAttrs）错误码不变
- `CartItemRow.extAttrs`、`serviceOfferIds` 为 `FieldStrategy.ALWAYS`：清空要写 NULL。新增可清空字段时同样处理，updateById 默认跳过 null

## 小功能收尾 F2（变更 iteration-5 #488、#500–#503）
- 扩展点 `domain/ext`：CartAddCheckExt、OrderSubmitCheckExt、OrderCreatedExt（调用点 `application/order/OrderCreatedExtListener`，一期没有生产实现）；SplitRule 在平台 SPI 计划 R4 搬到 shop-spi-base `com.yuanyuan.spi.ext.trade`，大件规则 `OversizeSplitRule` 在场景包 `scenes/shop-scene-oversize`（`LineAttrs.splitTag(executor, offer)`，执行器为空时没有拆单维度；`LineAttrsTest` 以 test 范围依赖场景包）。新增判定优先写成实现类，不要再在流程里按 code 判断
- `CheckoutCalculator.dropRetiredAttrs` → changes EXT_ATTR_DROPPED；`verifySubmit` 对确认后才废弃的走 TRADE_PRICE_CHANGED
- `OrderEvents.lines` 带 tags 与 extAttrs；测试 `application/order/OrderEventsTest`、`OrderCreatedExtListenerTest`；app `TradeChainIntegrationTest` Order 9

## 一期剩余功能 G（变更 iteration-5 #532、#533、#544）
- `application/order/TradeJobDeadlines`：trade.pay-timeout-close、trade.auto-complete 的 `JobDeadlineSupport`（最早截止、按单重放与任务同一方法）
- `CheckoutApi.SplitGroupView.hints`（12 参构造器保留）：CONFIRM 的 SHIPPING_PROMO 包邮差额，同一卖家只放第一个分组；`PromoNudges.bySeller(QuoteResult)` 公开
- 订单支付摘要 `OrderPaymentListener.brief`（“Visa •••• 4242”、PayPal）显示名统一用 common `PaymentLabels`（UAT E8，变更 iteration-5 #752）

## 结算与浏览体验 C1（变更 iteration-5 #738）
- `CartApi.sellableProducts(productIds)`：各产品在售非赠品 offer 任一通过 `CartAddPolicy.addVerdict`（与加购同一判定）即可售，只返回布尔；web-buyer 商详 `Sibling.sellable` 用它（规格选择器标 out of stock）
- 测试 `application/cart/CartSellableProductsTest`

## 订单详情退款与进度事实（2026-11-12，变更 iteration-5 #742、#743、#746，分支 fix/aftersale-order-display）
- `OrderDetailView` 追加 refundedAmount（trade_order.refunded_amount）、cancelRequested（与 subText “Cancellation requested” 同一判定）、returningToSender（SHIPPED 未签收且 auto_complete_hold 有 RETURN_TO_SENDER）；`LineView` 追加 refundedQuantity。旧构造器保留。statusText / subText 不变（后台与脚本在用）
- 交易不调售后（售后已依赖交易）：退款中 / 拦截中由 web-buyer 取售后 `AftersaleQueryApi.orderProgress` 合成

## 零元单（2026-11-14，变更 iteration-5 #781）
- `CheckoutPayments.pay`：服务端应付为 0 → `payZero`（忽略支付方式；按账号 `RiskApi.assess(CONFIRM_PAYMENT)`，BLOCK / 未通过的 CHALLENGE 返回 FAILED 不结算；通过后 `PaymentApi.settleWithoutCharge` 并回写 pay_no，返回 SUCCEEDED）；不调 checkCard 与 checkIdentityOnPay；重新支付经 `BuyerOrderService.pay` 走同一分支
- 每账号每业务日上限：sys_config `trade.zero-pay.daily-limit`（默认 3，≤ 0 不限，V202612228601），`verifySubmit` 最后一步按 `TradeSqlMapper.countZeroPayOrdersSince` 判定，超限废单（VALIDATION）抛 `TRADE_ZERO_PAY_DAILY_LIMIT`
- 支付摘要 method NONE → “No payment needed”（common-core `PaymentLabels`）
- 测试：`application/checkout/ZeroPayOrderTest`；链路 app `AftersaleChainIntegrationTest` Order 3

## 平台 SPI 计划 A3：业务身份（变更 platform-spi #9–#13）
- `trade_order.biz_code`（V202612229010，默认空串，存量按 A2 规则回填，索引 idx_biz_created）：`OrderPlacementService.writeOrders` 逐个拆单分组调用 config `BizIdentityApi.resolve(sellerId, fulfillmentType, shipNodeType)` 写入，之后不变；发货节点类型取该子单实际预占仓的类型（`lockStock` 从 `sourceAndLock` 分配的 `WarehouseBrief.type` 收集，`ShipNodeType.parse`；供应商虚拟仓 → dropship.self.vsmall.2c，供应链 S1，platform-spi #10、#304），无仓或类型未知为 null；命中停用身份抛 CONFIG_BIZ_IDENTITY_DISABLED，整笔落单回滚
- 事件 `OrderCreated`、`OrderPaid`、`OrderClosed`、`OrderCompleted`、`OrderCancelRequested`、`OrderAddressChanged` 末尾 `bizCode`：子单级事件取子单 `TradeOrderRow.bizCode`；父单级（OrderCreated、OrderAddressChanged）取子单身份的最近公共祖先 `domain/BizCodes`（#11）。本模块发事件一律传真实值，旧签名构造器已在 A7 删除
- 视图 `OrderDetailView`、`SellerOrderRowView`、`OrderCardView` 带 `bizCode`（只返回，不参与 OrderActionPolicy 等任何判定）
- A3b（变更 platform-spi #14、#15）：`TradeInternalApi.OrderForAftersaleView` 末尾 `bizCode`（子单 biz_code，保留原两个构造器传空串）；只读 api `OrderBizCodeQueryApi.bizCodesByOrderNos(Collection<String>) → Map<String,String>`（单次上限 `MAX_BATCH = 500`，超限 COMMON_INVALID_ARGUMENT 变体 `trade.bizCodeBatchTooLarge`；子单号优先、父单号取 `BizCodes.commonAncestor`、未知号不返回、null / 空白 / 重复忽略），实现 `application/order/OrderBizCodeService`（两次 IN 查询）；同类 public 方法 `parentBizCode(parentOrderNo)` 是父单身份的复用入口（A4 发起支付处调用）。payment、fulfillment 被交易依赖，不能调用这两个接口（#15）
- A5（变更 platform-spi #30）：`FulfillCommands.of` 把子单 `TradeOrderRow.bizCode` 传给 `FulfillCommand.bizCode`（不取 OrderPaid.bizCode：A3 之前登记的 OrderPaid 重投时为空串，行上已回填）；只改传参
- 只加列与传递，不按业务身份分支；flow_code、购物车分组不变
- 测试：`domain/BizCodesTest`；app `TradeBizCodeMigrationIntegrationTest`、`AppIntegrationTest#tradeEventsRegisteredBeforeBizCodeStillDeserialize`、`TradeChainIntegrationTest` Order 2、`VirtualGoodsChainIntegrationTest` Order 1

## 平台 SPI 计划 A4：支付单业务身份（变更 platform-spi #16、#18、#19）
- `CheckoutPayments.pay` 用 `OrderBizCodeService.parentBizCode` 算父单身份，传给 `StartPaymentCommand` / `SettleZeroCommand`；`OrderCloseService.close` 调 `PaymentApi.tryClose(parent, reason, bizCode)`（从未发起支付时的墓碑支付单）。只改传参，不改业务逻辑
- 回填 `application/order/PaymentBizCodeBackfill`（支付 `PaymentBizCodeApi` 列缺身份的父单号 → `OrderBizCodeQueryApi` 查 → 写回；查不到的跳过、游标前进）与任务 `PaymentBizCodeBackfillJob`（worker，trade.payment-biz-code-backfill，启动后 2 分钟、之后每小时，`shop.trade.payment-biz-code-backfill.initial-delay / interval` 可调；手动执行白名单）
- 测试：`application/order/PaymentBizCodeBackfillTest`、`OrderCloseServiceBizCodeTest`、`application/checkout/ZeroPayOrderTest#bothPaymentPathsCarryTheParentBizCode`；app `PaymentBizCodeIntegrationTest`

## 平台 SPI 计划 A7（变更 platform-spi #60、#62）
- api 视图 `OrderForAftersaleView`、`OrderCardView`、`OrderDetailView`、`SellerOrderRowView` 与六个交易事件只保留规范构造器
- 日志 MDC `biz_code`：`CheckoutPayments.pay`（父单身份，INFO `pay order: parent=…`）、`OrderCancelService.requestCancel`（子单）、`OrderCloseService.close`（父单）

## 平台 SPI 计划 K1：订单保存匿名访客 id（变更 platform-spi #403）
- `CheckoutApi.SubmitOrderCommand` 末尾加 `anonId`（买家站 Cookie yy_aid，可空；保留原 12 参构造器）；`OrderPlacementService.place` 把它写进各子单 `ext_attrs["plat.anon_id"]`（格式不合格不写；不进 OrderCreated 的子单参数）
- 新只读接口 `api/OrderAttributionQueryApi.anonIdOf(orderNo)`（实现 `application/order/OrderAttributionQueryService`），调用方 analytics；没有放进 `TradeInternalApi`（它只给售后）
- 测试：app `AnalyticsAttributionIntegrationTest#utmVisitThenPaidOrderWritesThreeModels`
- K3（platform-spi #421）：同一接口加 `groupOf(orderNo)`（同父单全部子单与是否已付、下单买家），供 analytics 支付后问卷校验订单本人与已支付；测试 app `AnalyticsReportIntegrationTest#surveySkippableAndOncePerOrder`

## 平台 SPI 计划 X4：上架后复盘的只读 api（2026-11-20，变更 platform-spi #661）
- `api/ProductSalesQueryApi.salesByOffer(offerIds, from, to)`（实现 `application/order/ProductSalesQueryService`，JdbcClient 只读 order_item × trade_order × trade_order_dispute）：已支付子单（支付时间 UTC [from, to)，≤ 92 天、≤ 200 个 offer）按 offer 汇总子单数、件数、行金额、行优惠、行已退与其中拒付的子单数；赠品行不计。调用方：selection（复盘指标、命中率）。不放进 `TradeInternalApi`。

## 平台 SPI 计划 A9（变更 platform-spi #71、#73、#74）
- OrderAdjustmentRefunded、OrderRecallRefundRequired 带子单 biz_code（召回发送的 `RecallNoticeMapper.pending` 在模块内 LEFT JOIN trade_order 带出）；PaidAfterClosed 带父单身份（`BizCodes.commonAncestor`）
- SubmitAborted（子单未落库）、CartItemAdded / Removed（与订单无关）传 `BizCoded.NONE`
## staging 走查修复（变更 iteration-5 #792）
- `BuyerOrderApi.requireOwned(userId, orderNo)`：子单不存在或不属于本人抛 TRADE_ORDER_NOT_FOUND（与 `detail` 同一判定，`BuyerOrderService.owned`）；web-buyer 物流轨迹与延迟通知先调它

## 中国站 C0-2（变更 cn-#1、cn-#21）
- 主代码不再写 `Money.usd(` 与无参 `Money.zero()`（semgrep `money-explicit-currency`）：新建金额 `Money.of(x, SiteContext.currency())`，写库 currency 列与空值回落 `SiteContext.currencyCode()`；读自单据行的金额沿用行上的币种

## 中国站 C0-5（变更 cn-#24）
- `ReceiverSnapshot` 末尾加 `district`、`regionCode`（14 参构造器保留，旧 JSON 读出为空）；结算、改地址、`FulfillCommands.address` 透传；国家空值回落 `SiteContext.country()`
- 测试 `application/order/ReceiverRegionHopTest`

## 中国站 C3-1c（变更 cn-#31）
- `PaymentMethodConfirmation` 末尾加 `payerOpenId`、`clientType`（4 参、2 参构造器保留，toString 掩码）；`wechatPay()`，`present()` 对微信支付为真
- `CheckoutPayments.payInChannel`：先 `zeroPayRisk` 同口径的账号风控，再 startPayment（WECHAT_PAY），不 prepare / confirm、不按卡限购；返回 REQUIRES_ACTION 与下一步动作；`methodOf` 加 WECHAT_PAY / ALIPAY（Apple / Google Pay 仍按 CARD）
- `SubmitOrderView` 末尾加 `nextActionType`（9 参构造器保留）
- 测试 `checkout/WechatPayOrderTest`

## 中国站 C3-2（变更 cn-#32）
- `PaymentMethodConfirmation.alipay()`、`paidInChannel()`（微信支付或支付宝），`present()` 对两者为真
- `payWechat` 改为 `payInChannel(req, token, bizCode, method)`，微信支付与支付宝共用：账号风控 → startPayment → REQUIRES_ACTION 与下一步动作

## 中国站 C3-3d（变更 cn-#36）
- `WechatShippingListener`（OrderShipped allShipped，只在中国站）：父单全部实物子单的正常发货单（不含补发、已取消 / 拦截）发出后，把各子单带运单号的正向包裹（≤ 15）交给 `PaymentShippingApi.requestShippingUpload`；联系方式 `PiiMasker.maskCnMobile`；不向外抛异常。另监听 `FulfillmentSucceeded`（cn-#67）：纯虚拟父单（未关闭子单都是 VOUCHER / CREDENTIAL）全部 `virtualState.issued` 后按 `VIRTUAL` 登记一个无运单号的包裹；再监听 `OrderClosed`（wasPaid，cn-#120）：子单关闭后剩余实物子单都已发货就补登记，没有剩余实物子单时按虚拟判定
- 依赖已有的 `fulfillment :: api`（listDeliveries / listPackages）与 `payment :: api`；单测 `WechatShippingListenerTest`

## 中国站 C3-4a 价内含税（变更 cn-#37）
- `TaxStep.map` 把渠道的 `GroupTax.inclusive` 带进 `TaxResult.includedByLine` 与 `GroupTax.includedFreight`；`OrderRows` 写 `order_item.included_tax_amount` / `tax_rate`、`trade_order.included_freight_tax` / `freight_tax_rate`（迁移 V202612229730，美国站为空）
- 价内含税的应付税为 0、不是估算：不出“税为估算”提示、不进 `tax_recalc`、TAX 明细没有 source_id（不 commit）；退款冲回行税额为 0 不调用
- 测试：`TaxStepInclusiveTest`（含旧结算快照反序列化）

## 中国站确认收货（C4-1a，cn-#40）
- 动作 `CONFIRM_RECEIPT`：`BuiltinFlow.stageActions` 只在中国站（`SiteContext.chinaSite()`）实物子单 SHIPPED 时加给买家；`DefaultOrderActionPolicy` 判定已发货且无暂停原因（不可用原因 receiptShippedOnly / receiptHeld），deadline 带 auto_complete_at
- 执行 `BuyerOrderApi.confirmReceipt` → `OrderCompletionService.completeByBuyer`（`OrderProgressMapper.completeByBuyer` 条件更新，complete_type `BUYER_CONFIRMED`，日志 `BUYER_CONFIRM_RECEIPT`，发 OrderCompleted）；已完成直接返回
- 买家接口 `POST /api/buyer/v1/orders/{orderNo}/confirm-receipt`（web-buyer `OrderController`，返回详情）；单测 `domain/ConfirmReceiptPolicyTest`，中国站整链 `CnSiteIntegrationTest#buyerConfirmsReceiptUnlessAfterSalesHoldsIt`

## 全局 review 中优先级（变更 iteration-5 #841）
- `OrderPlacementService.place`：品牌卡片（`brands`）、扩展属性定义、条款版本在预占资源之前读，库存行锁持有期间不再跨模块查库；送装时段续期仍在锁库存之后（依赖付款时限）
- 小程序对接（C5-3，cn-#56）：`BuyerOrderApi.counts(userId)` → `OrderCounts(waitPay, waitShip, shipped, completed, aftersale)`（default 为全 0）；`BuyerOrderService.counts` 一次按状态分组计数加一次售后计数，售后条件与页签 AFTERSALE 共用 `aftersaleOnly`。

## 全局 review 中优先级（变更 iteration-5 #844–#846）
- 改地址运费不计赠品（`AddressChangePlanner.freightItems` / `giftOnly`，测试 `AddressChangeFreightItemsTest`）
- 实付 0 的子单退款关单按件（`OrderAftersaleListener.zeroPayStillOpen`，测试 `ZeroPayRefundCloseTest`）
- 税务监听（`OrderFollowUpListener.on(OrderPaid)`、`OrderTaxReverseListener`、`DisputeTaxReverseListener`）改为 `@Async(ListenerExecutors.SLOW)` + `@TransactionalEventListener`：不持事务调渠道、不写消费记录，幂等靠 channel-tax
- 限购只读校验规则缓存 `trade.limit.rules-cache-seconds`（保存后失效并广播 `trade.limit-rules`，`reserve` 读库），已购数量一次校验内按规则 + 周期只查一次（测试 `PurchaseLimitCacheTest`）；买家订单列表批量预取 `OrderViews.prefetch` / `Facts`（#847）
- 转给支付的人机验证令牌只转校验过的（`CheckoutPayments.captchaForPayment`，未启用人机验证时不转交），支付要求验证时停在 prepare 返回 RISK_CHALLENGE_REQUIRED（#848，测试 `CardPayCaptchaTest`）

## 全局 review 2026-12-13（变更 iteration-5 #1001）
- `BuyerOrderApi.subOrderNos(userId, parentOrderNo)`：父单下全部子单号（子单号升序），父单归属与 `checkPayable` 同一判定；调用方 web-buyer 支付结果页

## 后台验收 2026-12-18 D3、D7（用户同意）
- 订单查询 `OpsOrderQuery.orderNo` 收子单号、父单号或其中一段，按前缀判断（`AdminOrderServices.orderNo`，变更 iteration-5 #1075）；`SellerOrderRowView.userId` 供后台取昵称（#1076）
- 订单查询 `OpsOrderQuery.product`（8 参构造器保留）：18 位以内数字按 order_item 的 offer_id / product_id，否则按标题包含（转义 `%` `_`）；后台列表、导出共用 `AdminOrderServices.product`。`SellerOrderRowView.itemSummary` 为第一条商品行标题（一页一次查询）
- 承运商轨迹时间（发货、签收、行签收、首个包裹出库）早于子单付款时间时按收到事件的时间记并记 WARN（`OrderFulfillmentListener.notBeforePaid`，测试 `FulfillmentEventTimeTest`）：测试环境轨迹带固定历史时间，会让收入确认与自动完成提前

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- `application/pricing/OfferAudience`（谁不能买）、`application/checkout/TestGoods`（是否测试单、禁止混单）、`OrderPlacementService` 同事务打标、`OrderTagService`（plat.test 按整张父单打 / 撤）、`application/order/TestOrderMarks`（付款后补标发 `OrderMarkedTest`）、`OrderSql.NOT_TEST`（统计 SQL 排除）
- 测试 `OfferAudienceTest`、`TestOrderMarksTest`；app `TradeChainIntegrationTest` Order 11

## 买家删除订单（变更 iteration-5 #1057）
- `BuyerOrderApi.delete`：动作 `DELETE`（COMPLETED / CLOSED，无进行中售后与拒付）→ `OrderProgressMapper.markBuyerDeleted` 条件更新 `trade_order.buyer_deleted_at`（V202612229929），日志 `BUYER_DELETE`；只隐藏不删数据，重复删除返回首次时间。`deleteByParent` 按父单逐个子单同一判定，能删的删、不能删的返回
- 买家口径一律经 `BuyerOrderService.visible` / `owned`；客服、个人信息导出、已有售后单用 `detailIncludingDeleted` / `listIncludingDeleted`。不经交易取数的买家接口（发票、券码、评价、申请售后）在 web-buyer 用 `deletedOrderNos` / `requireNotDeleted` 过滤，新增按订单号的买家接口也要接上
- 测试：`domain/DeleteOrderPolicyTest`、`application/order/BuyerOrderOwnershipTest`、中国站整链 `CnSiteIntegrationTest#buyerConfirmsReceiptUnlessAfterSalesHoldsIt`

## 微信里的商品描述（变更 cn-#128）
- `application/order/GoodsText`：微信支付下单 `description`（`CheckoutPayments.goodsDescription`，只对 WECHAT_PAY 与 ALIPAY（cn-#133），失败返回 null 不影响付款）与发货信息 `item_desc`（`WechatShippingListener`）共用；标题 + 规格（标题已含的不重复）+ 数量，≤ 120 码点，超长写“等N种商品”；半角逗号与反引号会替换，否则微信对账单分列错位。测试 `GoodsTextTest`

## 到店自提的结算与落单（变更 cn-#144，迁移 V202612229941、9942）
- 会话 `CheckoutSession.PickupChoice`（按卖家，切回快递 active = false 但保留）；动作 `SET_FULFILL_MODE`、`SET_PICKUP_CONTACT`；能不能自提只由 `SplitStep.pickup` 判定（展示与提交同一份，`TradePricingFacts.Pickup`），门店来自履约 `PickupApi`
- 选了自提：所有选仓预演与 `sourceAndLock` 都带 `facts.storeWarehouse()`，不换仓；分组键带 `|SM=PICKUP`，`shippingMethod` = PICKUP，不查运费模板、不进运费券。新增选仓调用时要一并带上
- 收货快照 = 取货人 + 门店地址，`normalizedHash` 为空（门店地址不能算作同一买家）；`CheckoutResult.shipTo` 此时是门店地址，web-buyer 不当收货地址展示
- 测试：中国站整链 `CnSiteIntegrationTest#pickupCheckoutLocksTheStoreWarehouseAndNeedsAContact`
- 自提单取消前先查履约发货单，已交货直接拒绝（`OrderCancelService`）；签收事件可能先于出库事件到达，`OrderProgressMapper.markShipped` 按签收时间封顶自动完成时间
- 截单、逾期只限买家的 CANCEL_AFTER_PAY（`OrderActionContext.pickupCancelLock`，来自 `PickupApi.orders`），客服与系统取消不受限；逾期未取结案的子单文案与时间线见 `OrderViews.uncollected`，`OrderCompleted.completeType` 为 UNCOLLECTED（cn-#148、#149）
- 只能自提的商品（生鲜）：`TradePricingFacts.pickupOnlyLines` → 警告 PICKUP_ONLY（cn-#147）
- 同城即时配送（cn-#170）：能不能送只由 `InstantEligibility` 判定（`TradePricingFacts.Instant`，门店、距离、配送费来自履约 `InstantApi`），会话只存选没选（`Input.instant`），门店每次按地址重选；与自提共用“从门店出货”的处理（`SplitPlanner.fromStore`、`facts.storeMethod()` / `storeWarehouse()`），配送费在 `OrderPromotionStep.instantFee` 写入、不进营销运费。落单 `ship_mode = INSTANT`、`instant_snapshot`，不写 `pickup_store_id`

## 多商家打底（变更 iteration-5 #1063）
- 依赖追加 merchant（只用 `MerchantApi.getSeller`）：`OrderPlacementService` 把商家合作模式快照到 `trade_order.cooperation_mode`，`OrderPaid.cooperationMode` 带给结算
- 商品快照 `ProductSnapshot.categoryId` → `OrderPaid.lines[].categoryId`，结算按类目取扣点；旧订单为空
- `OpsOrderQuery.sellerId`（空为全部商家）、`SellerOrderRowView.sellerId`：后台订单列表与导出按商家筛选（#1067）

## 入驻商家的订单付款（变更 iteration-5 #1071）
- `SellerModes.requireNotMixed`：中国站自营（含联营）与平台入驻的商品不能同单（`TRADE_SELLERS_MIXED`），结算会话创建与提交时各查一次；美国站不限
- `CheckoutPayments.sellerShares`：父单有 `cooperationMode = MARKETPLACE` 的子单时，按子单把应付和平台出资的优惠（明细 bearer = PLATFORM）交给支付；PayPal 落单前建单直接拒绝
- 改地址差额只能从一张子单退：中国站入驻父单有两张以上子单要退差额时不可改
