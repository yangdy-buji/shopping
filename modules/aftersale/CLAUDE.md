# aftersale — 售后

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
售后。详见设计分页：07-售后（逆向交易）。

## 包结构
- `com.yuanyuan.aftersale.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.aftersale` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.aftersale.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 3 切片 0 契约，切片 3 实现。设计：07-售后“服务接口（Java）”“领域事件（Java）”“退款金额计算”；专题 04 价格与金额一致性 §5（四层上限、拆分）、10 交易状态机与钱货一致性；`docs/design-changes/iteration-3.md` #18、#19、#24–#26、#32。
- `AftersaleBuyerApi`（web-buyer）：`checkEligibility`（可申请类型、原因、按件上限、退货方式与面单费、须退赠品、联动服务）、`apply`（政策内自动批准；未发货仅退款直接 INTERCEPTING；建单前 pauseAutoComplete）、`reportNotReceived`（INR）、`cancel`、`modify`、`submitReturnShipment`（买家自寄）、`getReturnLabel`、`escalate`（转客服，返回工单号）、`list`、`detail`
- `AftersaleSellerApi`（web-admin 异常队列，sellerId = 1）：`list`（`AftersaleQueue` 页签）、`detail`、`previewRefund`（四层上限与拆分试算）、`approve`、`reject`、`negotiate`、`inspect`（验收分级、按行调低、赠品是否退回）、`initiateRefund`
- `AftersaleAdminApi`（web-admin 客服 / 运营）：`createOnBehalf`（force = 强制退款）、`retryRefund`、`updateTimeoutConfig` / `listTimeoutConfigs`、`replayTimeout`；平台介入（arbitrate）二期
- `AftersaleQueryApi`（web-admin 聚合客服侧栏与订单详情）：`listByOrder`、`find`；`orderEntries`（买家订单详情的售后入口，判定在 `OrderEntries`，与受理条件同一判定，iteration-5 #1048）
- 共享 record：`ItemApply`、`ItemAmount`、`GiftChoice`、`RefundSplit`（sourceId 字符串）、`AftersaleView`、`AftersaleSummaryView`、`AftersaleDetailView`、`AftersaleItemView`、`AftersaleGiftView`、`ReturnShipmentView`、`LogView`、`AftersaleListQuery`、`ReturnLabelView`
- 枚举：`AftersaleType`、`AftersaleStatus`、`Initiator`、`SystemTrigger`、`Responsibility`、`ActorType`、`ReturnMethod`、`InspectResult`、`GiftHandling`、`GiftResult`、`AftersaleRefundStatus`、`AftersaleQueue`、`AftersaleAction`；`ItemType` / `AmountComponent` 复用 shop-pricing-core
- `AftersaleError`（AFTERSALE_）
- 可退金额：按件上限与拆分只用 shop-pricing-core `RefundCalculator`，余额取交易 `TradeInternalApi.getRefundable`；退款滥用名单归用户模块（`RiskApi.refundRisk`、`RiskAdminApi`）
- 事件（shop-events `events.aftersale`）：`AftersaleCreated`、`AftersaleStatusChanged`、`AftersaleRefunded`（行拆分 `RefundedItem` / `RefundSplitBrief`、退运费拆分、扣减项、shippedBeforeRefund）、`AftersaleClosed`、`AftersaleReshipped`；共用 `GiftOutcome`、`ReshipLineBrief`
- 订阅（设计）：RefundSucceeded / RefundFailed（支付）；InterceptResult、ReturnShipmentScanned、ReturnShipmentSigned、PackageReturnedToSender、ReturnToSenderReceived、PackageLost、PackageRecovered、ShipmentCancelRequired、ShipmentDelayed、ShipmentPickedUp、TrackingNotActivated、ReshipDeliveryShipped、OrderShipped（履约）；OrderCancelRequested、OrderRecallRefundRequired（交易）

## 实现（迭代 3 切片 3，设计变更 iteration-3 #80–#99）
- `domain`（纯函数，单测覆盖状态机与金额分支）：`AftersaleTransitions`（迁移表，与设计 NEXT 一致）、`RefundMath`（四层上限：按件 → 行可退余额 → 子单可退 → 支付单可退；拆分走 pricing-core RefundCalculator；有效已退 = max(交易账本, 本模块已成功) + 本模块退款中）、`ReturnPolicyEngine`（窗口 30 天 / 质量 90 天 / 11–12 月延至 1 月 31 日、不可退、凭证、滥用名单、免退货阈值、面单费承担、首扫即退、INR 开放与判定）、`AftersaleActionPolicy`（买家 / 后台可执行动作，展示与执行共用）、`TimeoutRules`（超时配置匹配与工作日截止）
- `application`：`AftersaleApplications`（申请公共流程：幂等登记 aftersale_request → 订单事实 → 政策判定 → 建单 → 路由；系统建“仅退款（未发货）”）、`AftersaleFlow`（建单与行锁、自动完成暂停、须退赠品、同意与路由、拦截、预付面单、自寄 / 首扫 / 签收、验收、补发与无货转退款、关闭作废面单、转客服）、`RefundFlow`（进入退款中复核与拆分、提交后调支付、成功回补库存与释放、AftersaleRefunded、失败与重试）、`OrderFactsService`（交易 getOrderForAftersale / getRefundable + 本模块退款 → 四层上限输入；支付单可退预检）、`AftersaleStore`（聚合读取、按版本条件更新、迁移同事务写日志并发 AftersaleStatusChanged）、`AftersaleViews`、`ReasonCatalog`、`TimeoutConfigs`、`AftersaleTimeoutService` + `AftersaleJobs`（worker：aftersale.timeout、aftersale.compensate）、`AftersaleEventListener`
- 服务：`BuyerAftersaleService`（AftersaleBuyerApi；资格判定在 `AftersaleEligibility`，未收到货申请与丢件选择在 `NotReceivedClaims`，iteration-5 #893）、`SellerAftersaleService`（AftersaleSellerApi）、`AdminAftersaleService`（AftersaleAdminApi + AftersaleQueryApi）
- 订阅：RefundSucceeded / RefundFailed（只处理 AFTERSALE）、OrderCancelRequested、OrderRecallRefundRequired、ShipmentCancelRequired、InterceptResult、ReturnShipmentScanned / Signed、ReshipDeliveryShipped、ReturnToSenderReceived、PackageLost / PackageRecovered、PackageReturnedToSender（只记录）、ShipmentDelayed / TrackingNotActivated（写免审资格）、OrderShipped / ShipmentPickedUp（撤销）；系统建单在独立事务内执行，业务上不成立只记错误不重试
- sys_config：aftersale.return-window-days（30）、quality-window-days（90）、holiday-extension（true）、returnless-threshold（10.00）、fast-refund-max（100.00）、inr-wait（PT48H）、inr-auto-max（100.00）、inr-max-count-90d（2）、return-label-fee-estimate（7.99）；节点超时在 aftersale_timeout_config（管理后台可改）
- 表：aftersale_order、aftersale_item、aftersale_item_lock、aftersale_freight_lock、aftersale_fast_track、aftersale_gift、aftersale_refund_split、aftersale_log、aftersale_evidence、return_shipment、aftersale_reason、aftersale_timeout_config、aftersale_request（迁移 V202612084301）

## 测试
- 单测：`domain/RefundMathTest`（四层上限用例库与拆分）、`domain/ReturnPolicyEngineTest`、`domain/AftersaleStateMachineTest`（迁移表全量对照设计、可执行动作、超时规则）
- 集成：app 的 `AftersaleFlowIntegrationTest`（履约 / 营销 / 库存 / 支付用替身、交易为真实实现，覆盖各流程分支）、`AftersaleChainIntegrationTest`（stripe-mock 真实退款：冷静期一键取消、到仓退款）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、trade（TradeInternalApi）、fulfillment（拦截、暂停、退货面单、补发）、promotion（checkGiftReturn）、inventory（restore / deductForReship）、payment（refund）、cs（openSystemCase）、user（RiskApi.refundRisk，迭代 3 追加，变更 iteration-3 #18 待用户确认）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: aftersale）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 4 切片 2（拒付暂停，变更 iteration-4 #50）
- `AftersaleEventListener` 订阅 DisputeOpened / DisputeClosed → `RefundFlow.holdForDispute`（同一支付单下未终结售后单 dispute_hold = 1）/ `releaseDispute`（解除；退款中且未发出的重新发起退款）；回归见 app `AftersaleFlowIntegrationTest`（拒付暂停段）

## 迭代 4 上线前收尾 A（变更 iteration-4 #121、#123）
- 凭证展示（`AftersaleViews.evidenceUrl`）：只为 `aftersale/` 前缀签发 10 分钟签名 GET，其他键不展示（测试 `application/EvidenceUrlTest`）
- 强制退款双人复核：`AftersaleAdminApi` 追加 `requestForceRefund` / `reviewForceRefund` / `listForceRefundReviews`（View `ForceRefundReviewView`、`ForceRefundResult`，错误码追加 `AFTERSALE_SELF_REVIEW`）。同一订单强制退款累计（已执行 + 待复核 + 本次，服务端估算 `AftersaleApplications.requestedAmount`）严格大于 sys_config `aftersale.force-refund-review-threshold`（默认 500.00）时只登记 PENDING，否则直接执行记 AUTO_APPROVED；复核人 ≠ 发起人，条件更新；通过后以发起人的申请执行。`createOnBehalf(force = true)` 超过阈值拒绝（AFTERSALE_REVIEW_REQUIRED）。规则 `domain/ForceRefundReviewRule`（测试 `ForceRefundReviewRuleTest`），读写 `application/ForceRefundReviews`；表 aftersale_force_refund_review（迁移 V202612217501）。集成见 app `AftersaleFlowIntegrationTest#forceRefundAboveThresholdNeedsASecondReviewer`、`#forceRefundReviewOverHttpIsAuditedAndRejectsSelfReview`

## 全面 review（2026-11-02，分支 refactor/review-reverse）
- 拆分：`AftersaleFlow` 只保留建单、须退赠品与同意路由；`InterceptFlow`（拦截、先锁货再退钱）、`ReturnFlow`（退货仓、面单、自寄、首扫、签收、验收，`InspectInput`；面单拆在 `ReturnLabels`、验收拆在 `ReturnInspection`，入口仍在 `ReturnFlow`，iteration-5 #888）、`ReshipFlow`（补发、无货转退款）、`AftersaleCloser`（关闭、转客服）经 `AftersaleFlow` 同名字段访问（`flow.returns.inspect(...)` 等），协作类不反向依赖 `AftersaleFlow`；`keepAllGifts` / `addEvidence` 在 `AftersaleStore`
- 枚举：`domain.TimeoutAction`（超时动作，未识别按 ALERT）、`domain.ForceRefundReviewStatus`、`domain.RestockCondition`
- 强制退款按订单串行：`requestForceRefund` 以 `INSERT … ON DUPLICATE KEY UPDATE` 在 aftersale_request 建锚点行或对已有行加排他锁（`FORCE_ORDER_LOCK:{orderNo}`，`AftersaleMiscMapper.lockAnchor`；不用 INSERT IGNORE + FOR UPDATE，撞键时共享锁升级会死锁），再读累计与登记；回归 app `AftersaleFlowIntegrationTest#concurrentForceRefundsOnOneOrderCannotBypassTheReviewThreshold`、`#simultaneousForceRefundsOnAnOrderWithAnExistingAnchorDoNotDeadlock`、`#forceRefundAcceptsEmptyDescriptionAndReviewRemark`（说明 / 备注可空）
- 超时扫描 `dueForTimeout` 直接带回截止时间作游标（去掉逐单查询）

## review 跟进 C（2026-11-02，变更 iteration-4 #193、#194）
- `ReturnLabels.ensureLabel`（入口 `ReturnFlow.ensureLabel`）三段（短事务校验 → 事务外买面单 → 短事务回写），购买期间单已关闭 / 改自寄时自行作废；`submitReturn` / `AftersaleCloser.close` 的 `voidReturnLabel` 只是同事务登记（渠道提交后调用）
- `RefundRetries.retry(no, operatorId)`（iteration-5 #892 从 `RefundFlow` 拆出，入口 `AftersaleFlow.refundRetries`）自管短事务：置 PROCESSING 提交后在事务外调 `PaymentApi.retryRefund`，失败恢复原 refund_status 并抛出；`AdminAftersaleService.retryRefund` 不再 @Transactional
- 报表索引迁移 V202612219102（aftersale_order idx_updated）
- 测试：app `AftersaleFlowIntegrationTest#labelBoughtWhileTheBuyerCancelsIsVoidedWithoutBlockingTheCancel`、`#policyReturnWithPrepaidLabelRefundsOnFirstScanAndRestocksOnInspection`（支付拒绝重试恢复状态）

## review 跟进 C 残余风险（2026-11-03，变更 iteration-4 #240–#242）
- 面单购买占位：return_shipment `label_claim_token` / `label_claim_until`（V202612219601）。`ReturnLabels.ensureLabel` ①段条件更新抢占（`AftersaleMiscMapper.claimLabel`），没抢到返回当前行（无面单 = 生成中）；②失败、③回写后按令牌释放（`releaseLabelClaim`）；租约 sys_config `aftersale.label-claim-lease`（缺省 5 分钟），过期可接管，履约 / 渠道按幂等键先查已购
- 重试退款卡单：aftersale_order `refund_retry_at` / `refund_retry_by`（idx_refund_retry）；`RefundRetries.retry` 占位时记录，调支付在 `outsideTx`；`aftersale.compensate` 追加 `RefundRetries.reconcileStuckRetries`（阈值 sys_config `aftersale.refund-retry-stuck`，缺省 10 分钟）：按 `PaymentApi.queryRefund` 对账推进成功 / 续期 / 置失败 / 补调 `retryRefund`
- 测试：app `AftersaleFlowIntegrationTest#concurrentLabelRequestsBuyTheLabelOnlyOnce`、`#stuckRefundRetryIsReconciledByTheCompensationJob`；`AftersaleTestDoubles.Payment` 追加 `refundStates`（queryRefund）与 `crashRetryNext`

## 一期收尾 · 切片 P（变更 iteration-4 #360）
- aftersale_refund_split 追加 purpose（V202612222001）：拆分时从 `ComponentAmount.purpose` 写入，`AftersaleRefunded` 的 `RefundSplitBrief.purpose` 带出（结算据此把赔付券冲回负债）

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #382、#386）
- 退回发件人地址原因：ReturnToSenderReceived(ADDRESS) 建系统单停在 WAIT_SELLER_AUDIT / RTS_CHOICE（aftersale_timeout_config 7 天 AUTO_APPROVE，V202612222102）；同一订单已有 RTS 转重发的单则直接退款
- `AftersaleBuyerApi.resolveReturnToSender`（买家动作 CHOOSE_REDELIVERY）：重发 → `RefundFlow.restock` 按到仓回补 → 转 RESHIP（金额 0）；新地址经 `RedeliveryAddresses` 加密存 aftersale_order.reship_ship_to（`RedeliveryMapper`），`ReshipFlow.reship` 建补发时带给履约；退款 → 立即同意
- 细分节点常量 `AftersaleActionPolicy.LOST_CHOICE` / `RTS_CHOICE`
- `AftersaleTodoCounts`：WAIT_SELLER_AUDIT（不含等买家选择的单）、WAIT_SELLER_RECEIVE、RETURN_RECEIVED、RESHIP_PENDING、REFUND_FAILED
- 测试：app `AftersaleFlowIntegrationTest#addressReturnToSenderOffersOneFreeRedeliveryWithinSevenDays`

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #339）
- INR 签收证明：签收邮编与交易 `OrderForAftersaleView.shipToZip3` 前 3 位都有值且不同的包裹不算证明（`NotReceivedClaims.zipMismatch`）；测试 `application/InrZipMatchTest`

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #67、#69、#70）
- 召回类售后：`api/AftersaleRecallApi`（listForBuyer、claim、stats；`RecallLineView.claimable` 供买家端显示按钮）；`application/RecallClaims`：`register`（OrderRecallRefundRequired 带 recallNo：逐行登记 aftersale_recall_line，未出库行 `systemUnshipped(PRODUCT_RECALL)` 拦截退款并回填售后单号）、`claim`（REFUND → 仅退款（已发货）自动同意免退货；REPLACE → 补发进待审核；REPAIR → `CsCaseInternalApi.openSystemCase(RECALL_REPAIR)`，不建售后单）；不经 ReturnPolicyEngine（无窗口 / 质量期 / 不可退 / 滥用名单限制）
- 纯规则 `domain/RecallClaimRules`（初始状态、补救方式路由、可领取判定；测试 `RecallClaimRulesTest`）
- `AftersaleFlow.NO_GIFT_REASONS` 追加 PRODUCT_RECALL（召回不要求退回赠品、不扣赠品价值）
- `AftersaleEventListener.on(OrderRecallRefundRequired)`：recallNo 为空时维持原逻辑（单纯封禁：未出库行系统退款）
- 表 aftersale_recall_line（V202612222803）
- 测试：app `AftersaleFlowIntegrationTest#productRecallReachesBuyersAndOpensReturnlessRecallRemedies`（未出库自动退款、过质量期仍可领取、补救方式不符与越权被拒、幂等、无退货面单、REPLACE 待审核、REPAIR 转客服、看板统计）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `application/VirtualAftersale`：虚拟子单只开放 REFUND_ONLY_SHIPPED，金额来自履约 quoteRefund（服务券按次，行数量 0；凭证按份），政策内先 freeze 再自动同意，政策外（已查看凭证 CODE_INVALID、不可退券）客服同意时 override 冻结；冻结金额不一致 409
- `AftersaleApplications.applyVirtual` / `systemVoucherExpired`（VoucherExpired autoRefund → 系统单，SystemTrigger.VOUCHER_EXPIRED）；`AftersaleFlow.approve` 虚拟分支；`RefundFlow.complete` 先 revoke、`releaseAll` unfreeze
- `ItemApply.uses`（3 参构造器保留）、`LineSpec.uses`、aftersale_item.virtual_uses；`EligibilityView.virtual`（`VirtualRefundView`）；`ReasonCatalog.selectableVirtual`（实物申请不展示虚拟原因）
- 迁移 V202612223264：virtual_uses 列与原因 UNUSED_VOUCHER / CODE_NOT_NEEDED / CODE_INVALID / VOUCHER_EXPIRED
- 测试：app `VirtualGoodsChainIntegrationTest`

## 波次 1 遗留修复 W1F（变更 iteration-5 #181、#184）
- OrderRecallRefundRequired 无 recallNo（单纯封禁）→ `RecallClaims.registerBlocked`：未出库的行建系统仅退款并拦截，已出库的 GOODS 行转客服（来源 PRODUCT_BLOCKED，幂等键 子单号:行号）
- VoucherExpired 自动退款没建出来（BizException、该行在其他售后单中）→ 转客服（来源 VOUCHER_EXPIRY_REFUND，幂等键券号）
## 迭代 6 切片 6A（服务行售后，变更 iteration-5 #131、#132）
- `application/ServiceWorkOrders`（工单同步调用）、`ServiceAftersale`（申请与系统单）；`AftersaleApplications.systemService` / `linkedAfterMainRefund`；`InterceptFlow` 服务行“拦截”即取消工单；`AftersaleEventListener` 订阅 WorkOrderFailed、WorkOrderCancelled、AftersaleRefunded；`domain/ServiceRefundRules`（测试 `ServiceRefundRulesTest`）
- `AftersaleSellerApi.redoService`、动作 REDO_SERVICE；原因 SERVICE_UNFULFILLED（V202612224404）；sys_config aftersale.service-quality-window（P90D）

## 功能收尾 C（变更 iteration-5 #359）
- `OrderFactsService.policy`：订单行带 plat.final_sale（下单快照，propagate 含 AFTERSALE）时无理由窗口为 0；测试 `application/FinalSalePolicyTest`

## 功能收尾 E（变更 iteration-5 #413）
- 买家售后资格（`AftersaleEligibility`）：不可无理由退货（`PolicySnapshot.nonReturnable`，含 plat.final_sale）的截止日取质量问题 90 天，`policyIn` 为 false；生鲜（`PolicySnapshot.fresh`，快照带 `qualityHours`，cn-#145）按小时截止、只开放已发货仅退款；测试 app `AftersaleChainIntegrationTest` Order 3

## 小功能收尾 F2（变更 iteration-5 #501）
- 扩展点 `domain/ext/AftersalePolicyExt`（`FinalSaleAftersalePolicy`）；`OrderFactsService.policyOf`，静态 `policy` 只给单测用标准实现集

## 一期剩余功能 G（变更 iteration-5 #532、#533）
- `application/AftersaleJobDeadlines`：aftersale.timeout 的 `JobDeadlineSupport`；大盘重放用 handle(no, false)（未到期不动），售后页的强制重放不变

## 售后跟进 E27–E30（2026-11-11，变更 iteration-5 #710–#715，分支 fix/aftersale-followup）
- E27 未收到货 / 丢件退运费：`domain/NotReceivedFreightRule`（原因 NOT_RECEIVED / PACKAGE_LOST；本单退完子单剩余 GOODS 才退运费余额）+ `application/NotReceivedFreight`（持子单运费锁、写 refund_freight_amount 与 seller_borne_freight；锁冲突不退并记内部日志）。`AftersaleFlow.approve` 的 freight 为 null 时按规则（INR 自动、丢件选择 / 超时默认退款、客服同意未填退运费）；`ReshipFlow.reshipToRefund` 同样套用；`RefundFlow.preview` freight 为 null 时取 `previewDefault`（试算与执行同一判定）
- E28 面单失败：`ReturnLabels.recordLabelFailure`（原因取履约 details.reason，`LabelFailReason.retryable` 共用判定；非业务异常按 PROVIDER_ERROR）→ `domain/ReturnFollowUpRules.afterLabelFailure`（5 / 15 分钟退避，共 3 次）；最终失败 `markLabelFailed` 条件更新只成功一次 → 买家可见日志 RETURN_LABEL_FAILED + 转客服 RETURN_LABEL_FAILED；`aftersale.compensate` 追加 `ReturnFlow.retryDueLabels`；`ReturnShipmentView.labelIssue`（RETRYING / FAILED）；取面单失败返回 `AFTERSALE_RETURN_LABEL_FAILED`（variant retrying）
- E29 在途超时：`AftersaleTimeoutService.scanOverdueReturns`（随 aftersale.timeout，idx_in_transit 游标翻页，不限售后单状态）→ `overdueReturn`（锁内复核、`markOverdueCase` 只转一次、RETURN_OVERDUE 日志、RETURN_IN_TRANSIT 工单，已退款的标题标明）；节点超时 IN_TRANSIT 共用同一标记
- E30 轨迹异常：订阅 `ReturnShipmentException` → `ReturnFlow.onReturnException`（track_exception、买家可见 RETURN_EXCEPTION 日志；已退款立即转客服 RETURN_EXCEPTION，未退款的退回发件人转客服，其余只记录；`markExceptionCase` 只一次）
- 迁移 V202612227001（return_shipment 跟进列与 idx_label_retry）；`AftersaleAction` 追加 RETURN_LABEL_FAILED / RETURN_EXCEPTION / RETURN_OVERDUE
- 测试：`domain/NotReceivedFreightRuleTest`、`domain/ReturnFollowUpRulesTest`；app `AftersaleFlowIntegrationTest` Order 50–53

## 售后与订单详情展示（2026-11-12，变更 iteration-5 #740–#744，分支 fix/aftersale-order-display）
- `domain/BuyerVisibility`：买家时间线只保留写给买家的正文（卖家 / 平台的 REJECT、NEGOTIATE，买家自己的 APPLY / MODIFY），`AftersaleViews.timeline(internal = false)` 引用；子单进度 `orderProgress`（任一 REFUNDING → REFUND_IN_PROGRESS，否则 INTERCEPTING → CANCELING）
- api `AftersaleQueryApi.orderProgress(orderNo)` + 枚举 `OrderAftersaleProgress`：web-buyer 订单详情原样转述（调用前须先经交易校验订单归属）
- `EligibilityView.refundByQuantity`（第 i 项 = 申请 i + 1 件，`RefundMath.quantityCap`，与 apply 同一算法；最多 99 件；12 参构造器保留）：买家申请页只展示，不在前端折算
- 测试：`domain/BuyerVisibilityTest`、`application/RefundByQuantityTest`；app `AftersaleFlowIntegrationTest`（预估、买家时间线正文、orderProgress）

## 平台 SPI 计划 A5：业务身份（2026-11-17，变更 platform-spi #30、#32–#36）
- `aftersale_order.biz_code`（V202612229040，默认空串，索引 idx_biz_created；存量按 seller_id + fulfillment_type 用与交易 V202612229010 相同的 CASE 回填）：`AftersaleFlow.create` 取 `TradeInternalApi.getOrderForAftersale(..).bizCode()`（原子单身份），之后不变；`AftersaleOrderMapper.insert` 显式列出 biz_code（null 按空串）
- 事件末尾 `bizCode`（缺失归一为空串，保留旧签名构造器）：AftersaleCreated、AftersaleStatusChanged、AftersaleClosed、AftersaleRefunded、AftersaleReshipped、AftersaleChoiceRequired，取售后单上的 biz_code
- 只存储与传递，不参与任何判定。测试：app `FulfillmentAftersaleBizCodeIntegrationTest`、`FulfillmentAftersaleBizCodeMigrationIntegrationTest`

## 平台 SPI 计划 A7 跟进（变更 platform-spi #67）
- `AftersaleCloser.close` / `openCase`（含 worker 超时关单、转客服）在原子单业务身份作用域内执行，日志带 MDC `biz_code`

## 平台 SPI S6（2026-11-19，变更 platform-spi #380、#382）
- `AftersaleRefunded` / `AftersaleReshipped` 带售后单原因码 `reasonCode`（供应链判定供应商责任生成索赔草稿）。
- 退货仓（`ReturnFlow.setupReturn`）：原发货仓是供应商虚拟仓（`WarehouseBrief.type = SUPPLIER`）时改用卖家默认平台仓（`WarehouseAdminApi.listWarehouses` 的 isDefault、非虚拟仓、ACTIVE），地址快照与面单目的地随之改；只在虚拟仓时才查仓库列表。退回发件人路径未改（直发包裹回到供应商，留给 S9）。测试 app `DropshipFulfillmentIntegrationTest`。

## 平台 SPI 计划 X4：上架后复盘的只读 api（2026-11-20，变更 platform-spi #661）
- `api/AftersaleStatsApi.byOffer(offerIds, from, to)`（实现 `application/AftersaleStatsService`，JdbcClient 只读 aftersale_order × aftersale_item）：申请时间 UTC [from, to)（≤ 92 天、≤ 200 个 offer）；有效售后单 = 非 REJECTED、非未退款即关闭；退货 = RETURN_REFUND，未收到货 = 原因 NOT_RECEIVED，纠纷 = 申请平台介入或转过客服工单；退款 = 退款成功单的行同意（验收）金额。调用方：selection（复盘的退货率、纠纷率）。

## 平台 SPI 计划 A9（变更 platform-spi #71、#72）
- 售后把售后单上的原子单身份带给下游命令：`FulfillmentApi.TrackReturnCommand.bizCode`（买家自寄，`ReturnFlow.submitReturn`）、`StockApi.RestoreCommand.bizCode`（退货入仓回补，`RefundFlow`）

## 平台 SPI S11：直发退回发件人（2026-11-24，变更 platform-spi #924）
- `ReturnToSenderReceived` 的仓是本单分配的供应商虚拟仓时（`ReturnFlow.isSupplierWarehouse`）不设回补仓，退款后不回补库存；退款、7 天改址重发、邮件与自营一致

## 中国站 C3-3b（变更 cn-#34）
- 给买家与后台的退货面单链接经 `AftersaleViews.printable` 只放行 http(s)；快递鸟上门取件的面单引用不给，内部仍以 `label_url` 非空表示已有面单

## 全局 review 中优先级（变更 iteration-5 #839）
- 节点超时处理失败退避：aftersale_order `timeout_fail_count` / `timeout_retry_at`（V202612229801）。`AftersaleTimeoutService.scan` 失败时 `markTimeoutFailed`（次数加一、写下次可重试时间），`dueForTimeout` 与 `AftersaleJobDeadlines.oldestDue` 跳过未到时间的单；成功后 `clearTimeoutFailed`。间隔 sys_config `aftersale.timeout.retry-backoff-minutes`（缺省 5,15,60,240，用完沿用最后一个），连续失败达到 `aftersale.timeout.alert-after-failures`（缺省 5）记 ERROR、之前记 WARN。后台强制重放不看退避。测试 `application/AftersaleTimeoutBackoffTest`、app `AftersaleFlowIntegrationTest`（丢件选择超时段）

## 全局 review 中优先级（变更 iteration-5 #854）
- 列表摘要批量：`AftersaleViews.summaries(rows, internal)` 一页的售后行、退货运单（只买家视图）各一次 IN 查询（`itemsOf` / `shipmentsOf`），首图一次 `itemImages`；`AftersaleQueries.list`、`listByOrder` 用它，单个 `summary` 委托它。测试 `application/AftersaleSummaryBatchTest`

## 发布基线 BL-R09（变更 iteration-5 #870）
- 补发（RESHIP）建单行金额为 0（`AftersaleFlow.itemRow`，与赠品同；买家申请、代客、召回换新都走这里）；无货转退款仍由 `ReshipFlow.reshipToRefund` 按件上限改写

## 门店自提退款（变更 cn-#144，迁移 V202612229946）
- 订阅 PickupRefundRequired → `AftersaleApplications.systemPickup`（SystemTrigger PICKUP_EXPIRED / PICKUP_UNAVAILABLE，原因码同名）整单仅退款（未发货）；没建出来转客服（来源 PICKUP_REFUND，幂等键发货单号）
- 门店标为缺少或损坏的行 `restock_condition = DEFECTIVE`，`RefundFlow.restock` 对未发货退款也按它回残次，其余仍回可售

## 自提单的限制（变更 cn-#148、#149）
- `application/PickupLimits`：展示（AftersaleEligibility）与执行（申请、未收到货、退差价）共用；只限买家，客服强制退款不受限。判定来自履约 `PickupApi.orders`

## 多商家（变更 iteration-5 #1067）
- `AftersaleAdminApi.list(sellerId 可空, query)`：平台看全部商家；`AftersaleSummaryView.sellerId`（旧签名构造器为 0）
- `AftersaleSellerApi` 的写命令末尾带 `byPlatform`（旧签名构造器为 false）：平台员工代第三方商家处理时时间线记 PLATFORM；自营单仍记 SELLER
