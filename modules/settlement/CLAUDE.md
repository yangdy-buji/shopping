# settlement — 资金与结算

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
资金与结算。详见设计分页：09-资金与结算。

## 包结构
- `com.yuanyuan.settlement.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.settlement` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.settlement.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 3：账本最小版，决定 #3 只记付款时的合同负债）。设计：09-资金与结算 §5 复式记账、§6 ledger_journal / ledger_posting、§7、§9-5。
- 记账由事件驱动，无同步写接口：
  - `PayFlowRecorded`（现金侧）：COLLECT 借 PLATFORM_CLEARING:{provider} / 贷 BUYER_RECEIPT_SUSPENSE；FEE 借 CHANNEL_FEE / 贷 PLATFORM_CLEARING；REFUND 借 REFUND_SUSPENSE / 贷 PLATFORM_CLEARING
  - `OrderPaid`（业务侧，按子单，自营）：借 BUYER_RECEIPT_SUSPENSE（实付）/ 贷 SALES_TAX_PAYABLE（税与州规定费用）、DEFERRED_REVENUE（商品与运费扣除全部优惠后的净额）；金额来自事件的 details，不反查交易
  - 凭证以来源 eventId 幂等（uk_source_event），只追加不修改；关单后到账的收款与退款只经过待匹配科目
- `LedgerQueryApi`（调用方：web-admin；只读。report 导出需要的调用方向待确认，变更 #31）：`journalsByBiz`、`balances(asOf, accountPrefix)`、`dailySummary(businessDay)`
- `SettlementError`（SETTLE_）
- 本迭代无对外事件；发货转收入（OrderShipped）、退款拆分、拒付、面单费、CompensationPaid 随迭代 3；结算单、转账、佣金为二期

迭代 3 切片 0 契约追加（实现随切片 4）。设计：09-资金与结算 §5（自营收入确认、退款与赔付分录）、§7；用户决定 #2；`docs/design-changes/iteration-3.md` #31、#32。
- 账本仍完全事件驱动，不新增写接口：OrderShipped（默认，发货时转收入）或 OrderDelivered（sys_config 切换签收时）→ 借 DEFERRED_REVENUE 贷 SELF_REVENUE；AftersaleRefunded（按结算自身是否已记该子单转收入凭证决定冲合同负债或收入，事件的 shippedBeforeRefund 仅供参考；税、面单费、赠品扣减）；OrderAdjustmentRefunded（改地址差额）；ShippingLabelCharged（SELF_LOGISTICS_COST / LOGISTICS_PAYABLE）；CompensationPaid（COMPENSATION_EXPENSE / COMPENSATION_COUPON_LIABILITY）
- `LedgerQueryApi` 追加只读 `revenueRecognition(orderNo)`（default）→ `RevenueRecognitionView`；枚举 `RecognitionPoint`（SHIPPED / DELIVERED）
- `SettlementError` 追加 SETTLE_EVENT_OUT_OF_ORDER、SETTLE_REFUND_EXCEEDS_BOOKED
- 待确认：逐包裹还是按子单转收入（变更 #31）；自营 COGS 已于切片 D 实现（见文末）

## 实现（迭代 2 切片 3）
- `domain.PostingRules`（纯函数记账规则；科目常量与收付、收入、退款、拒付规则；成本与库存在 `InventoryPostingRules`，直发成本、索赔与预充值在 `DropshipPostingRules`，iteration-5 #889）、`Journal`（去 0 分录 + 借贷平衡校验）、`Posting`（负数金额反向记）
- `application.LedgerService`：订阅 PayFlowRecorded / OrderPaid 写 ledger_journal（uk_source_event 幂等）与 ledger_posting；实现 LedgerQueryApi（业务日按 America/Los_Angeles）
- 凭证口径：收款 PAY / 父单号，OrderPaid PAY / 子单号，退款 REFUND / 退款单号；赔付券不冲减合同负债（变更 #69）

## 实现（迭代 3 切片 4，变更 iteration-3 #102、#110、#111）
- `domain.PostingRules` 追加：`forRecognition`（借 DEFERRED_REVENUE 贷 SELF_REVENUE，0 不出凭证）、`breakdown` / `forAftersaleRefunded`（R = 拆分 − 税 − 赠品扣减 − 上架费；借收入或合同负债与应交税，贷 REFUND_SUSPENSE 与 SELF_LOGISTICS_COST）、`forAdjustmentRefunded`（改地址差额）、`forShippingLabel`、`forCompensation`、`deferredOf`
- `application.RevenueLedgerListener`：OrderShipped / OrderDelivered（首个事件到达时按 sys_config settlement.revenue-recognition-point 锁定确认时点，满足即转收入）、AftersaleRefunded / OrderAdjustmentRefunded（按台账判定冲收入或合同负债，超额 SETTLE_REFUND_EXCEEDS_BOOKED）、ShippingLabelCharged、CompensationPaid；付款凭证未到 SETTLE_EVENT_OUT_OF_ORDER 重试
- 台账表 ledger_revenue_recognition（V202612084002，回填迭代 2 子单），`LedgerService.revenueRecognition` 读它
- 凭证 bizType：PAY / REVENUE / REFUND / ADJUSTMENT（bizNo = 子单号）、LOGISTICS（包裹号）、COMPENSATION（赔付单号）；自营 COGS 见文末切片 D（COGS / 包裹号或售后单号）
- 测试：`domain/RevenuePostingRulesTest`（资金页 §5.5 示例的自营口径黄金用例）、app `TradeFlowIntegrationTest` Order 20–22（转收入、退款、改地址差额借贷平衡）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、payment、trade（只用 `OrderBizCodeQueryApi` 取凭证业务身份，平台 SPI 计划 A6；交易不依赖结算，不成环）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: settlement）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 4 切片 2（拒付分录，变更 iteration-4 #47）
- `PostingRules.forPayFlow` 追加：DISPUTE（借 DISPUTE_HOLD 贷 PLATFORM_CLEARING）、DISPUTE_REVERSAL（反向）、refBizType = DISPUTE 的 FEE（付出借 DISPUTE_FEE、退回贷 DISPUTE_FEE）；凭证 bizType = DISPUTE、bizNo = 拒付号
- `application/DisputeLedgerListener`：DisputeClosed LOST / ACCEPTED → 借 DISPUTE_LOSS（金额 − 税）、SALES_TAX_PAYABLE（税），贷 DISPUTE_HOLD；税额取交易 `DisputeLossQueryApi`（按子单剩余额拆分、台账已结案读台账，与交易税务冲回逐分一致，iteration-4 #410；此前按本台账 paid_booked / tax_booked 自行拆分，部分退款后会多冲）；台账追加 parent_order_no、paid_booked、tax_booked（V202612215003，OrderPaid 时写入）
- 依赖纯 Java 库 shop-pricing-core；一期 DisputeOpened 不记账（二期清分置 HELD）
- 测试 `application/DisputeLedgerTest`

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #136）
- `DisputeLedgerListener` 追加 OrderClosed（reason = DISPUTE_LOST）：剩余合同负债借 DEFERRED_REVENUE 贷 DISPUTE_LOSS（`PostingRules.forDisputeCancelReversal`，凭证 DISPUTE / 子单号），台账 `dispute_reversed`（V202612217401）；合同负债余额、转收入金额与退款可冲余额都扣除它
- 测试 `application/DisputeLedgerTest`（冲销、幂等、已转收入不记、付款凭证未到重试）

## review-money（2026-11-02）
- `PostingRules` 金额组件分类统一走 `isTax` / `isCompensationCoupon`；`Posting.DEBIT` / `CREDIT` 常量（库中仍存 D / C）

## 交易缺陷修复（2026-11-03，变更 iteration-4 #287）
- `PostingRules.forOrderPaid` 对全零子单（赠品异仓单独成组的 0 元子单）返回 null、不出凭证；`LedgerService` 仍建收入确认台账行。测试 `domain/PostingRulesTest#zeroGiftOrderPaidPostsNothing`、app `TradeFlowIntegrationTest` Order 26

## 一期收尾 · 切片 P（变更 iteration-4 #360、#362、#365）
- 赔付券退款拆分：`PostingRules.breakdown` 把 COUPON 且 purpose = COMPENSATION 的拆分单列（`RefundBreakdown.compensation`），收入 / 合同负债按不含赔付券的毛额冲减，另贷 COMPENSATION_COUPON_LIABILITY；purpose 为空的旧事件按营销券处理
- 线下退款：provider = offline 的 PayFlowRecorded 现金科目为 PLATFORM_BANK（`PostingRules.clearing`）
- PAYOUT：借 PLATFORM_BANK 贷 PLATFORM_CLEARING:{渠道}（凭证 PAYOUT / 提现号）
- 测试 `domain/RevenuePostingRulesTest#compensationCouponSplitRestoresLiabilityInsteadOfRevenue`、`domain/PostingRulesTest#offlineRefundCreditsBank`

## 用户决定落地 · 切片 D（2026-11-03，自营 COGS，检查表 D3，变更 iteration-4 #400、#401）
- `InventoryPostingRules.forShipmentCost(PackageShipped)`：自营包裹按行成本合计借 SELF_COGS、贷 INVENTORY_ASSET（凭证 COGS / 包裹号）；无成本的行不计，合计 0 不出凭证
- `InventoryPostingRules.forReturnRestocked(ReturnRestocked)`：resellable 时按原出库成本借 INVENTORY_ASSET、贷 SELF_COGS（凭证 COGS / 售后单号）；残次、无成本、非自营不记
- `application/CogsLedgerListener` 订阅两事件（eventId 幂等），无成本打告警日志（包裹号 / 售后单号 + offerId）
- 已知限制：采购入库、盘点、残次处置不记账，INVENTORY_ASSET 为贷方余额（待财务录期初，#401；已由切片 D2 补齐，见下节）；成本按包裹出库确认，与收入确认时点可能不同
- 赔付券补发（D5，#402）不在本模块记账：退款凭证已贷回 COMPENSATION_COUPON_LIABILITY（#360），不订阅 CouponIssued
- 测试 `domain/CogsPostingRulesTest`；app `FulfillmentReturnChainIntegrationTest` 场景 A

## 用户决定落地 · 切片 D2（2026-11-03，库存账务补齐，变更 iteration-4 #403–#406）
- 新科目 PURCHASE_PAYABLE（应付采购款）、INVENTORY_GAIN_LOSS（存货盘盈盘亏）、OPENING_BALANCE_EQUITY（期初权益）
- `InventoryPostingRules.forStockValue(StockValueChanged)`：各行带符号金额借 / 贷 INVENTORY_ASSET，对方按 reason（PURCHASE → 应付采购款；OPENING → 期初权益；COUNT / DAMAGE → 盘盈盘亏；COST_ADOPTION → 期初时期初权益、否则盘盈盘亏），同一对方科目增减分别汇总；只记自营，全 0 不出凭证；凭证 INVENTORY / 调整单号或售后单号
- `CogsLedgerListener.on(StockValueChanged)`（eventId 幂等）。INVENTORY_ASSET 不再只有贷方；残次零账面（报损时转入损失，处置不记账）
- 未做：向供应商付款（借 PURCHASE_PAYABLE 贷 PLATFORM_BANK）随财务付款登记；RTV / LIQUIDATE 回收金额不入账
- 测试 `domain/InventoryPostingRulesTest`

## UAT 对账修复（2026-11-11，变更 iteration-5 #726、#727，请用户确认）
- 唯一的同步写接口 `api/InventoryOpeningApi.postOpeningValuation`（`application/InventoryOpeningService`）：期初库存估值补记，`InventoryPostingRules.forOpeningValuation` 凭证 INVENTORY / OPENING-VALUATION、固定来源键 `settlement:opening-inventory-valuation:v1`（全库一次），借 INVENTORY_ASSET 贷 OPENING_BALANCE_EQUITY（负数反向），凭证日期为记账当时；金额由报表试算、web-admin 调用
- 测试 `domain/OpeningValuationPostingRulesTest`、`application/InventoryOpeningServiceTest`

## 平台 SPI 计划 A6（2026-11-17，变更 platform-spi #45–#49、#54）
- 表 `ledger_journal.biz_code`（V202612229050）：凭证业务身份；与订单无关的凭证（PAYOUT、INVENTORY、期初估值）为空串。只存储与传递，不参与记账判定；“只追加不修改”的例外：只允许从空串补写一次
- `domain.Journal` 末尾加 `bizCode`（`Journal.of` 一律空串）；监听器 `ledger.post(j.withBizCode(ledger.bizCodeOf(事件 bizCode, 订单号...)))`：事件值优先，否则按事件里的订单号查交易 `OrderBizCodeQueryApi`（子单 → 子单身份，父单 → 公共祖先）。新增记账入口须同样带上身份
- 回填：`application/LedgerBizCodeBackfillJob`（worker，`settlement.biz-code-backfill`，启动 1 分钟后一次、之后每天，可手动执行）按 biz_no 批量查交易，只写空串行；业务号不是订单号的存量凭证（包裹、售后、赔付、退款、拒付号）回填不了（#48）
- 测试：app `SettlementCsBizCodeIntegrationTest`

## 平台 SPI 计划 A7（变更 platform-spi #61）
- 凭证身份优先取事件的 bizCode：PayFlowRecorded、DisputeClosed（父单级）、AftersaleRefunded、PackageShipped、OrderShipped / OrderDelivered / FulfillmentSucceeded 转收入（子单级）；事件为空串（旧事件）时仍按订单号查 `OrderBizCodeQueryApi`
- ShippingLabelCharged 仍只按订单号查（只有售后单号时按 #47 留空，与事件值不等价）

## 平台 SPI 计划 S7（2026-11-21，直发成本入账，变更 platform-spi #897–#903）
用户 2026-11-21 决定按主流电商做法落地、不等会计（上线前建议会计复核，改科目只改 `PostingRules` 常量）。
- 新科目：`DROPSHIP_COGS`（直发销售成本，单列，S7-1）、`SUPPLIER_PREPAID`（供应商预付款，CJ 预充值，S9-2）、`SUPPLIER_CLAIM_RECEIVABLE`（索赔应收）
- `application/SupplyLedgerListener`（同时实现 `api/SettlementOpsApi`）：订阅 `SupplierCostIncurred`（写 `ledger_supplier_cost`，po_no 唯一）、`PackageShipped`（biz_code `dropship.*` 且行上无库存成本，写 `ledger_dropship_package`）、`SupplierClaimSettled`（写 `ledger_supplier_claim`）。按发货单配对：先 upsert 锁 `ledger_dropship_delivery` 行，再加锁读暂存，后到的一方给每个待配对包裹出凭证 COGS / 包裹号（借 DROPSHIP_COGS，贷 SUPPLIER_PREPAID（payment_mode = PREPAID_WALLET）或 PURCHASE_PAYABLE），金额 `DropshipPostingRules.dropshipPackageAmount`（按行累计件数分摊，补齐的包裹吃尾差，合计 = 采购单实付）；来源键 `settlement:dropship-cogs:<包裹号>`。索赔 REFUND_TO_BALANCE / RECEIVABLE 借 SUPPLIER_PREPAID / SUPPLIER_CLAIM_RECEIVABLE、贷 DROPSHIP_COGS（凭证 SUPPLIER_CLAIM / 索赔单号，来源键 `settlement:supplier-claim:<索赔单号>`），RESHIP、REJECTED 不出凭证
- 开关 `settlement.dropship-cost`（V202612229415，缺省 0）：关闭时只暂存；打开后实时出凭证。打开前的暂存由 `SettlementOpsApi.postPendingDropshipCosts(asOf)` 补出（同一来源键，幂等；开关关闭时 SETTLE_DROPSHIP_COST_DISABLED），调用方 web-admin `DropshipCostAdminController`（`POST /api/admin/v1/settlement/dropship-costs/backfill`，inventory:opening-balance，理由必填，审计 settlement:dropship-cost:backfill）
- `CogsLedgerListener` 对直发包裹不再打「COGS missing」告警
- 已知限制：直发退货入平台仓按均价估值（对方 INVENTORY_GAIN_LOSS），DROPSHIP_COGS 不冲回（#903）；钱包付款到发货之间 SUPPLIER_PREPAID 账面高于钱包余额（在途）；充值入账随 S9
- 测试：`domain/DropshipPostingRulesTest`；app `DropshipFulfillmentIntegrationTest` Order 9（关开关只暂存、打开后补记与实时凭证金额 = 采购单实付、索赔冲减、当日试算平衡）

## 平台 SPI S11：直发退货冲回（2026-11-24，变更 platform-spi #926，取代 #903①）
- `CogsLedgerListener.on(ReturnRestocked)`：costSource = SUPPLIER 时 `InventoryPostingRules.forDropshipReturnRestocked`——该行已出过直发成本凭证（`SupplyLedgerListener.costBooked`，索引 V202612229441）贷 DROPSHIP_COGS，否则贷 INVENTORY_GAIN_LOSS；不看开关，存货科目随库存计价同步

## 多商家打底（变更 iteration-5 #1063）
- `domain/ClearingRules`（纯函数）：付款、退款、改地址差额、未发货拒付败诉的清分；`domain/SellerPostingRules`：平台入驻与联营的分录。自营分录仍在 `PostingRules`，不受影响
- `application/ClearingService`：取扣点规则、读写 `settle_entry`；由 `LedgerService`、`RevenueLedgerListener`、`DisputeLedgerListener` 在同一事务里调用，先锁台账行
- 按台账 `cooperation_mode`（下单快照）分支，不看商家当前模式。新增影响商家应得的分录时，必须同时写清分，保持 SELLER_PENDING 余额 = 清分合计（联营在确认收入后相等）
- 没有生效的扣点规则抛 `SETTLE_COMMISSION_RULE_MISSING` 等重试；开通第三方商家前先配规则
- 测试 `application/SellerSettlementFlowTest`、app `SellerClearingIntegrationTest`

## 商家出账（变更 iteration-5 #1064）
- 对外：`SellerSettlementApi`（只读，全部按 sellerId 过滤）、`OpsSettlementApi`（扣点规则、出账、付款登记、暂停、调账；审计由 web-admin 同事务记）
- `SettleHoldListener`：售后按子单、拒付按父单暂停，建立与解除可乱序；拒付败诉须手动解除。`SellerBillService`：出账、付款、调账、扣点版本；`SellerBillJob` 每天跑、每家每月一张
- 清分在库状态只有 PENDING / SETTLEABLE（已入单）/ SETTLED，“暂停”“可结算”由 `SellerBillMapper.VIEW_STATUS` 推导，不要写进库
- 出账不记账；付款登记（借 SELLER_PENDING 贷 PLATFORM_BANK）与调账通过（SELLER_ADJUSTMENT）才记账
- 测试：`app` 的 `SellerBillIntegrationTest`（真实数据库）

## 结算单经渠道转账（变更 iteration-5 #1068）
- `SellerBillPayoutService`（`SellerBillPayoutApi`）：单先改 PAYING 再调 payment `SellerPayoutApi.transfer`；渠道拒绝退回 CREATED 并记 `payout_error`，结果未知留在 PAYING 由 `SellerPayoutJob`（`settlement.seller-payout`）核对
- 入账只在 `SellerPayoutListener`（订阅 PayFlowRecorded，type = SELLER_TRANSFER，refBizNo = 结算单号）：转出记账并改 PAID；撤回记反向分录并写 ADJUSTMENT 清分
- 收付通（iteration-5 #1071）：`transfer` 要带每张子单的净额（`SellerBillMapper.saleOrders`），分账没做完时单留在 PAYING 并记 `payout_error`
- 自动转账开关 `settlement.auto-payout`，缺省关闭
- 测试：app `SellerPayoutIntegrationTest`（模拟渠道）

## 拒付由商家承担（变更 iteration-5 #1069）
- `DisputeChargeService`（`OpsSettlementApi.chargeDispute`）：只对已败诉的拒付（`settle_hold.lost_amount` 有值）；货款部分取自 trade `DisputeLossQueryApi.lostParts`，经 `ClearingRules.disputeCharge` 冲回清分并解除暂停，已付款的单不改
- 测试：`SellerSettlementFlowTest`；app `SellerBillIntegrationTest`

## 涉税报送的收入信息（变更 iteration-5 #1073）
- `SellerIncomeApi`（web-admin 导出用）：按清分明细的入账日汇总一段时间内平台入驻商家的销售、退款、费用与订单数；联营商家和调账不含
- 测试：app `SellerBillIntegrationTest`
