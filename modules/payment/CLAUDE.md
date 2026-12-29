# payment — 支付

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
支付。详见设计分页：08-支付。

## 包结构
- `com.yuanyuan.payment.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.payment` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.payment.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约（实现随切片 3）。设计：08-支付“服务接口（Java）”“领域事件（Java）”“关键流程”；专题 01-系统交互 §4.2、§4.3、§5；`docs/design-changes/iteration-2.md` #18、#21。
- `PaymentApi`（调用方：交易 CheckoutApplicationService、web-buyer 结果页；二期售后）：
  - `startPayment`：验签 `PayableToken`（common.paytoken），金额只取令牌；payDeadline 读时判定；同一父单一张支付单
  - `preparePaymentMethod`：失败计数 / 人机验证 → inspect 确认令牌，返回支付方式身份哈希，不扣款
  - `confirmPayment`：验签 `RiskTicket`，BLOCK 置 FAILED(RISK_BLOCKED)，ALLOW 用 ConfirmationToken 确认（3DS 返回 CLIENT_SECRET）
  - `queryByParentOrder`、`tryClose`（CLOSABLE / PAYING，交易关单前调用）、`refund` / `queryRefund`（幂等键 (bizType, bizNo)）
- 枚举：`PaymentMethodType`、`TxnStatus`、`FailReason`、`PayOrderStatus`、`CloseOutcome`、`RefundBizType`、`RefundMethod`、`RefundStatus`（与 channel-payment 同名枚举各自定义：交易与 web-buyer 不能接触渠道类型）
- `PaymentError`（PAY_）
- 事件（shop-events `events.payment`）：`PaySucceeded`、`PayFailed`、`PayFlowRecorded`、`RefundSucceeded`、`RefundFailed`；迭代 4：`DisputeOpened`、`DisputeClosed`、`EarlyFraudWarningReceived`
- 订阅：`ChannelPaymentEvent`（推进尝试与支付单）；交易 `OrderClosed`（兜底关闭）、`PaidAfterClosed`（按该笔交易全额退款）
- 后续：offSessionCharge、FundTransferApi、SavedMethodApi、PaymentAdminApi

## 实现（迭代 2 切片 3）
- `application.PaymentApiService`（PaymentApi）→ `CheckoutPaymentService`（start、零元单）、`PaymentMethodPreparer`（prepare、PayPal 落单前建单）、`PaymentConfirmer`（confirm），三者共用 `PaymentAttempts`（iteration-5 #877）、`PayCloseService`（tryClose）、`RefundEngine`（退款）
- `PaymentResultProcessor`：尝试与支付单的唯一状态推进入口（webhook、同步确认、兜底查询、tryClose 共用），每个迁移一个 REQUIRES_NEW 事务（`PaySupport.tx`），条件更新保证乱序 / 重复只生效一次；成功：锁支付单 → 锁尝试 → 校验实收 → COLLECT 流水 + PayFlowRecorded → WAIT_PAY → PAID + PaySucceeded；支付单已关闭 / 已被另一笔支付 → 不发 PaySucceeded，自动全额退款 PAID_AFTER_CLOSED / DUPLICATE_PAYMENT（变更 #63）
- `ChannelEventProcessor`：订阅 ChannelPaymentEvent（监听器 NOT_SUPPORTED，不占外层连接），channel_event (provider, event_id) 去重，处理失败置 FAILED 由重试任务再处理
- `TradeEventListener`：OrderClosed 兜底 tryClose（提交后执行）、PaidAfterClosed 退款（与支付侧退款同一幂等键）
- 渠道调用一律在数据库事务之外；事务提交后的渠道请求经 `PaySupport.afterCommit`，失败由兜底任务补偿
- 令牌：`PayTokens` 用 common-core `PayTokenSigner` 验签（变更 #60）；支付方式身份 = HMAC(hmac-key, "pmid:" + 指纹)
- Redis（`infrastructure.PayRedis`）：pay_no 锁、付款失败计数（5 次要求人机验证、10 次暂停 24 小时；变更 #65）
- 定时任务（worker，`PaymentJobs` → 逻辑 `PaymentCompensation`）：payment.pending-txn-query、payment.pending-refund-query、payment.event-backfill、payment.channel-event-retry
- 一期渠道固定 stripe（ChannelRouter / provider_route 随 PayPal 加入）；卡更新事件记 IGNORED（拒付与早期欺诈预警见迭代 4）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、channel-payment、user（一期收尾切片 F #398：隐私处理器回执 PrivacyTaskApi 与法律保留 LegalHoldApi，同客服；user 不依赖 payment，无环）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: payment）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 迭代 3 切片 3 追加
- `PaymentApi.retryRefund(refundNo, operatorId)`（default，实现在 PaymentApiService / RefundEngine.reopen）：FAILED 的退款单重新预留可退余额、新建尝试（seq + 1、记操作人）后提交渠道；售后“退款失败重试”转调（变更 iteration-3 #86）

## 迭代 4 切片 2（拒付与早期欺诈预警，变更 iteration-4 #40–#44）
- `application.DisputeProcessor`（ChannelEventProcessor 分派）：每个渠道事件一个 REQUIRES_NEW 事务，按 (provider, channel_dispute_id) INSERT IGNORE 建行再锁行；正式拒付首次出现 → refund_hold = 1 + `DisputeOpened`；余额交易逐笔记 DISPUTE（channel_ref = 拒付号）/ DISPUTE_REVERSAL / 拒付费 FEE（channel_ref = 余额交易号）+ PayFlowRecorded（refBizType = DISPUTE）；结案 won → WON、lost → LOST（已复核接受 → ACCEPTED），败诉 / 接受累加 dispute_lost_amount，同一交易无其他进行中拒付才解除 refund_hold，发 `DisputeClosed`；问询（warning_* / charge_refunded）只记录（INQUIRY_CLOSED）；早期欺诈预警按预警号去重发 `EarlyFraudWarningReceived`；交易找不到返回 FAILED 由重试任务处理
- 纯规则 `domain.DisputeRules`（渠道状态映射）
- `PaymentAdminApi`（拒付部分）→ `application.DisputeAdminService`：列表、详情（支付事实、证据草稿、提交记录）、指派、证据草稿（Stripe 文本字段白名单）、提交证据（渠道调用在事务外，`pay_dispute_evidence` 记 SENT / FAILED）、接受拒付发起与复核（复核人 ≠ 发起人，复核通过调渠道 close）；审计由 web-admin 记录
- 错误码追加 PAY_DISPUTE_NOT_FOUND / STATE / REVIEW_REQUIRED / EVIDENCE_INVALID
- 表：pay_dispute（追加 parent_order_no、channel_status、inquiry、accept_requested_at）、pay_dispute_evidence、pay_fraud_warning（V202612215001）
- EvidenceAssembler 与 DisputeEvidenceJob：迭代 4 收尾 B 实现为 web-admin 汇总 + 截止前 3 天提醒（#132、#134，见下）
- 测试：`domain/DisputeRulesTest`、`application/DisputeServicesTest`；链路 app `DisputeChainIntegrationTest`

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #132、#133、#134）
- `DisputeOpened` / `EarlyFraudWarningReceived` 追加 userId（`DisputeProcessor.buyer`：pay_order.payer_type = BUYER 的 user_id）
- 举证截止提醒：`application/DisputeEvidenceReminder` + 任务 `payment.dispute-evidence-reminder`（每小时第 41 分）；pay_dispute 追加 evidence_reminded_at（V202612217403）；新事件 `DisputeEvidenceDue`
- 证据草稿汇总不在本模块：管理后台 `POST /payment/disputes/{no}/evidence/assemble` 在 web-admin 聚合后调 `saveDisputeEvidence`（#134）
- 测试 `application/PaymentJobsTest`；链路 app `DisputeChainIntegrationTest`

## review-money（2026-11-02，分支 refactor/review-money）
- 兜底任务逐条容错：`PaymentCompensation` 各任务与 `ChannelEventProcessor.retry` 单条异常只记日志不中断整批；负载无法解析的渠道事件置 FAILED 并累加重试次数
- 兜底查询后仍处理中（放弃的 3DS 等）`PayTransactionMapper.touchProcessing` 刷新 updated_at 排到队尾，避免饥饿
- 退款成功后渠道又报失败：只记 error 日志转人工（自动冲回待设计决定）
- `ChannelEventProcessor`：事件类型按 `StandardEventType` 容错解析，处理状态 `ProcessStatus` 枚举（库中存名称）；`DisputeProcessor.apply` 拆为 newRow / openIfFormal / mergeChannelFields / close
- refund_order 补索引 idx_status_finished、idx_updated（V202612218201，供 report 只读查询）
- 测试：`application/PaymentCompensationTest`、`application/PaymentResultProcessorTest`、`RefundEngineTest#failedAfterSucceededChangesNothing`

## review 跟进 B 资金正确性（2026-11-02，分支 fix/review-money-followup，变更 iteration-4 #180–#188）
- 放弃的 3DS：`PayCloseService.settle` 按渠道状态分支，REQUIRES_ACTION 在支付截止 + 10 分钟（`ABANDONED_ACTION_WINDOW`，与交易顺延 2 × 5 分钟对齐）后取消 PaymentIntent 并关单；REQUIRES_PAYMENT_METHOD / FAILED 取消后可关；取消被拒（刚成功）按已支付推进
- `CheckoutPaymentService.startPayment`：陈旧的进行中尝试（渠道回到 requires_payment_method，且确认提交超过 `CONFIRM_IN_FLIGHT` 30 秒，或 requires_action 且确认提交超过 `STALE_ACTION` 5 分钟）取消后新建；取消后复查，已成功 → PAY_ALREADY_PAID、仍处理中 → PAY_IN_PROGRESS
- `PaymentApiService.refund` / `retryRefund`：渠道请求经 `PaySupport.afterCommit` 推迟到调用方事务提交后（无事务立即执行）；`afterCommit` 挂 afterCompletion(COMMITTED)
- 退款重发：暂时性错误（UNAVAILABLE / RATE_LIMITED / AUTH_FAILED）指数退避（1 分钟起、单次 ≤ 1 小时）最多 10 次（`RefundEngine.MAX_AUTO_RETRIES`），refund_attempt.retry_count / next_retry_at（V202612219201）；charge_already_refunded（`CHANNEL_PAYMENT_ALREADY_REFUNDED`）不释放预留
- 退款异常待办：表 pay_refund_exception；`application/RefundExceptions`（登记 + 指标 shop_payment_refund_exceptions_total{type}）、`application/RefundExceptionService`（api `RefundExceptionAdminApi`：列表、处理 ACKNOWLEDGE / RESUBMIT / MARK_SUCCEEDED / MARK_FAILED）；类型 FAILED_AFTER_SUCCEEDED（不自动冲回）、RETRY_EXHAUSTED、CHANNEL_ALREADY_REFUNDED；渠道结果到达自动关闭后两类；后两类处理后再次发生时重新打开（`RefundExceptionMapper.reopen`）
- 错误码追加 PAY_REFUND_EXCEPTION_NOT_FOUND / STATE / ACTION_INVALID
- 测试：`application/RefundEngineTest`（退避、超限、渠道已退、成功后又失败、自动关闭）、`application/RefundExceptionServiceTest`（类型与动作、状态校验、重新提交）；app `PaymentFlowIntegrationTest` Order 9–12

## 一期收尾 · 切片 P（资金与支付，变更 iteration-4 #360–#367）
- 线下退款与“支付与退款”后台：api `PaymentOpsAdminApi` → `application/PaymentOpsAdminService`（支付单 / 退款单查询、失败重试转调 retryRefund、线下退款登记 FAILED → OFFLINE_PENDING 并重新预留、复核 → OFFLINE_DONE + REFUND 流水 provider = offline + RefundSucceeded(OFFLINE)，驳回释放预留）；双人复核统一校验 `domain/DualControl`（PAY_REVIEW_REQUIRED）。refund_order 线下列（V202612222002）
- 收款手续费：`application/PostPaymentService`（收款推进提交后事务外 queryPayment，展开 latest_charge.balance_transaction 取 fee → FEE 流水 channel_ref = charge id）；同时负责保存本次的卡
- 渠道日对账：api `ReconcileAdminApi` → `application/ReconcileService`（入口、查询与处置；逐行匹配与自动补单在 `ReconcileMatcher`，差异登记、LOCAL_ONLY 与次日复核在 `ReconcileDiffs`，iteration-5 #891）；任务 `application/ReconcileJob`（payment.reconcile，UTC 03:00 对前一 UTC 日；功能开关 payment.reconcile 默认关闭，关闭只写心跳，#368）；表 settlement_batch / settlement_line / reconcile_diff（V202612222004，pay_flow 补 idx_reconcile）；自动补单（漏处理的支付 / 退款事件、漏记的手续费）记 AUTO_FIXED，跨日先 PENDING_NEXT_DAY，次日复核转 OPEN；PAYOUT 按渠道明细补写流水；差异处置双人复核
- 已保存的支付方式：api `SavedMethodApi` → `application/SavedMethodService`（列表 / 设默认 / 删除先渠道 detach；`setupFor` 校验归属、确保渠道 Customer；`saveFromPayment` 同卡去重）；表 pay_customer、saved_payment_method，pay_transaction 追加 saved_method_id / setup_future_usage / channel_customer_id（V202612222005）；`CheckoutPaymentService` 支持 savedMethodId / savePaymentMethod（复用尝试须同一 setup；已保存卡 prepare 不 inspect、confirm 不带令牌）
- 错误码追加 PAY_REVIEW_REQUIRED、PAY_REFUND_STATE、PAY_OFFLINE_REFUND_INVALID、PAY_RECONCILE_DIFF_NOT_FOUND / STATE、PAY_RECONCILE_INVALID、PAY_METHOD_NOT_FOUND
- 测试：`application/PaymentOpsAdminServiceTest`、`ReconcileServiceTest`、`SavedMethodServiceTest`；`ReconcileJobTest`；app `PaymentFlowIntegrationTest` Order 13（线下退款）、14（日对账）、15（保存与使用已保存的卡，stripe-mock）、16（Balance Transactions 调用形态对 stripe-mock）

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #386）
- `PaymentTodoCounts`（common `TodoCountApi`）：DISPUTE_EVIDENCE_DUE、REFUND_EXCEPTION_OPEN、RECONCILE_DIFF_OPEN（OPEN / RESOLVING）、REFUND_OFFLINE_PENDING

## 一期收尾切片 F（2026-11-03，变更 iteration-4 #398、#399，检查表 D2）
- `application/PaymentPrivacyHandler`：订阅 PrivacyRequestCreated（modules 含 payment，监听器 NOT_SUPPORTED）；EXPORT 回执已保存卡张数；DELETE 法律保留跳过，否则逐张 Stripe detach 后删除 saved_payment_method，任一失败回执 FAILED（可重试），全部成功后 pay_customer 去标识（user_id → -id、erased_at，V202612222401）；回执保留说明为支付记录 7 年
- `SavedMethodMapper` 追加 allOf / deleteSaved / customersOf / eraseCustomer；data_inventory 补登 47 saved_payment_method、48 pay_customer（handler payment）
- 测试：`application/PaymentPrivacyHandlerTest`；app `PrivacyRightsIntegrationTest#closingTheAccountDetachesSavedCardsAndDeidentifiesThePaymentCustomer`（stripe-mock）

## 迭代 5 切片 5E：PayPal 与渠道路由（变更 iteration-5 #101–#115）
- 渠道路由 `application/ChannelRouter` + `domain/RouteRule` + 表 provider_route（V202612223501，种子 stripe / paypal）：按支付方式、币种、金额区间、灰度选第一条命中且就绪的渠道，缓存 30 秒，坏规则跳过、表空退回内置默认；`PaymentApi.paymentOptions(userId, amount)`（收银台选项 + 前端公开参数）
- `CheckoutPaymentService`：provider 由路由给出（常量 STRIPE / PAYPAL 取代 PROVIDER）；PayPal：`createWalletOrder`（`PaymentApi.createWalletOrder`，custom_id = `PayTokens.walletBinding`）→ start 只建本地尝试 → `PaymentMethodPreparer.preparePayPal` 核对已批准 / 绑定 / 金额 / 未被他人使用后 `PayTransactionMapper.bindWalletOrder`，身份 = HMAC("pmid:paypal:" + payer id) → confirm = capture；金额不符作废尝试 PAY_AMOUNT_MISMATCH，其余 PAY_WALLET_ORDER_INVALID；PayPal 不支持已保存的支付方式
- `RefundEngine`：渠道请求带 channelChargeId；PERMANENT 追加 REFUND_TIME_LIMIT_EXCEEDED
- 补拉 `PaymentCompensation.backfill` 遍历路由里就绪的渠道；对账 `ReconcileService.PROVIDERS` = stripe、paypal、wechatpay（cn-#30），`ReconcileJob` 按渠道开关（stripe：payment.reconcile；paypal：payment.reconcile.paypal，V202612223502 默认关闭；wechatpay：payment.reconcile.wechatpay，V202612229660 默认关闭）与对账日距今天数 `lagDays`（缺省 1，wechatpay 2）
- 后台支付单搜索按 PayPal 订单号 / capture id 也能命中
- 错误码追加 PAY_WALLET_ORDER_INVALID、PAY_AMOUNT_MISMATCH
- 测试：`application/ChannelRouterTest`、`PaymentCompensationTest#backfillVisitsEveryReadyProviderAndToleratesOneFailing`、`ReconcileJobTest#perProviderFlags`；app `PayPalFlowIntegrationTest`（paypal-mock 容器）

## 零元单（2026-11-14，变更 iteration-5 #781）
- `PaymentApi.settleWithoutCharge(SettleZeroCommand)`（default 方法，实现 `CheckoutPaymentService.settleWithoutCharge`）：令牌金额须为 0；同一父单一张支付单，pay_no 锁内建 provider = `internal`（`CheckoutPaymentService.INTERNAL`）、method = `PaymentMethodType.NONE` 的尝试，经 `PaymentResultProcessor.succeed` 推进，只发一次 PaySucceeded；已支付返回当前视图
- `succeed` 金额为 0 不写 COLLECT 流水、不发 PayFlowRecorded；零额尝试遇支付单非待支付不推进、不退款
- 渠道收银台（start）令牌金额为 0 → `PAY_ZERO_AMOUNT_NO_CHANNEL`；`PayTokens.verifyPayable` 放宽为金额 ≥ 0
- NONE 不映射渠道（`PaymentMappings.toChannel` 抛错）、路由规则忽略；`RefundEngine.create` 拒绝内部交易；`PostPaymentService` 跳过内部交易
- 测试：`application/ZeroSettleTest`；链路 app `AftersaleChainIntegrationTest` Order 3

## 银行卡最低扣款 $0.50（2026-11-14，变更 iteration-5 #782）
- 常量 common-core `com.yuanyuan.common.model.CardMinimum`（与商品设价提示共用）
- `CheckoutPaymentService.start`：卡类（CARD / APPLE_PAY / GOOGLE_PAY）金额 0 < x < 0.50 在路由前 → `PAY_AMOUNT_BELOW_CARD_MINIMUM`，不建支付单、不调渠道；PayPal 不受影响
- `ChannelRouter`：DEFAULTS 的 stripe 规则 minAmount 0.50；卡类只因低于规则 minAmount 未命中 → 同一错误码；provider_route id 1 加 minAmount（V202612228602）
- 测试：`application/ChannelRouterTest#cardMinimumLeavesOnlyPayPalBelowFiftyCents`、`#builtInDefaultsCarryTheCardMinimum`、`ZeroSettleTest#cardMethodsBelowFiftyCentsAreRejectedBeforeRouting`

## 平台 SPI 计划 A4：业务身份（变更 platform-spi #16–#21）
- `pay_order.biz_code`、`refund_order.biz_code`（V202612229020，默认空串，索引 idx_biz_created）：支付单取父单身份（各子单身份的最近公共祖先），由交易传入——`StartPaymentCommand.bizCode`、`SettleZeroCommand.bizCode`（末尾组件，null → 空串，原签名构造器已在 A7 删除）、`tryClose(parentOrderNo, reason, bizCode)`（default 重载，只用于墓碑行）；`CheckoutPaymentService.ensureOrder` / `PayCloseService.tombstone` 只在 INSERT 时写，之后不变。退款单在 `RefundEngine.create` 取原支付单的值
- PayPal 预建单（createWalletOrder）不落支付单，PayPal 支付单与卡同一路径（落单后 startPayment）
- 存量回填 api `PaymentBizCodeApi`（`application/PaymentBizCodeService`）：`parentOrderNosMissingBizCode(after, limit)`、`backfillBizCodes(父单号→身份)`，只写空值行、退款单随支付单、不改 updated_at 与 version；调用方是交易任务 trade.payment-biz-code-backfill（支付不能调交易）
- 10 个支付事件末尾 `bizCode`（所属支付单的值 = 父单级身份；PAYOUT 等与订单无关的流水为空串）；`PaySupport.recordFlow` 末参 bizCode；`DisputeProcessor.bizCode(o)` 取值（支付单缺失为空串）
- 只加列与传递，不按业务身份分支
- 测试：`application/PaymentBizCodeServiceTest`；app `PaymentBizCodeIntegrationTest`

## 平台 SPI 计划 A7（变更 platform-spi #60）
- `StartPaymentCommand`、`SettleZeroCommand` 与十个支付事件只保留规范构造器（`tryClose` 两参重载保留，#18）

## 平台 SPI 计划 M5：收款连接（设计变更 platform-spi #852–#853）
- `pay_transaction`、`refund_order`、`pay_dispute`、`pay_customer`、`saved_payment_method` 有 `connection_id`（迁移 V202612229307）：渠道调用选中的收款连接的副本，供查询与报表；渠道路由以 channel-payment 的绑定表为准。
- 写入点：`CheckoutPaymentService` 建单、`PaymentConfirmer` 确认后经 `PaymentAttempts.recordConnection` 调 `PayTransactionMapper.recordConnection`（只写空值行）；`RefundEngine`、`DisputeProcessor` 从原交易复制；`SavedMethodService` 写 Customer（`ChannelPaymentApi.connectionOf`）与已保存的卡（原交易）。
- 渠道命令不带业务身份（A7 守护，platform-spi #853）：渠道按站点身份选连接；退款回到原交易的连接，不按当前身份配置重新路由。


## 卡校验结果 AVS / CVC / 3DS（2026-11-29，变更 iteration-5 #805，用户决定 A1）
- 契约：spi `CardChecks` + `PaymentDetails.cardChecks`（可空，原构造器保留）；channel `ChannelPaymentQueryResult.cardChecks`（`ChannelCardChecks`，枚举以名称传递）
- 存储：pay_transaction 可空列 card_checks_charge、avs_check / avs_line1_check / avs_postal_check / avs_raw、cvc_check / cvc_raw、three_ds_result / three_ds_liability_shift / three_ds_version / three_ds_raw、channel_risk_level / channel_risk_score、card_checks_at（V202612229540）；`PayTransactionMapper.writeCardChecks` 不改 version 与 updated_at，以 card_checks_at 乐观并发
- 写入：`PostPaymentService.afterSucceeded`（与手续费、保存卡同一次查询）；失败：`ChannelEventProcessor` 的 PAYMENT_FAILED → `PaymentResultProcessor.recordFailedCardChecks` → `PostPaymentService.afterFailed`（只卡类、事务提交后查一次）；`PaymentResultProcessor.apply` 的 FAILED 直接用查询结果
- 合并：纯规则 `domain/CardCheckRules`（同一扣款按组取更确定 / 更全的值，重复不写；扣款号不同以新扣款为准）；历史数据不回填
- 展示：`PaymentOpsAdminApi.TxnRowView.cardChecks`（`CardChecksView`，原构造器保留）；拒付 `paymentFacts` 追加卡校验键（`DisputeAdminService.cardCheckFacts`，只放有值的），证据汇总随 paymentFacts 写进 uncategorized_text
- 测试：`domain/CardCheckRulesTest`、`application/CardChecksRecordingTest`；app `PaymentFlowIntegrationTest` Order 19

## 中国站 C0-2（变更 cn-#1、cn-#21）
- 主代码不再写 `Money.usd(` 与无参 `Money.zero()`（semgrep `money-explicit-currency`）：新建金额 `Money.of(x, SiteContext.currency())`，写库 currency 列与空值回落 `SiteContext.currencyCode()`；读自单据行的金额沿用行上的币种；`ChannelRouter.DEFAULTS` 的 USD 内置路由与卡类最低额留到 C3-1（cn-#7）

## 中国站 C3-1a（变更 cn-#29）
- `PaymentMethodType` 在 `NONE` 前加 `WECHAT_PAY`、`ALIPAY`；`ChannelRouter`：收银台顺序末尾加两者，内置美元默认只在站点币种为美元时回落（`defaults(currency)`）
- 新 api `PaymentRouteSiteApi.alignToCurrency`（`RouteSiteService`）：中国站 site-init 启用币种含站点币种的 `provider_route` 行、停用其余；CNY 规则迁移 `V202612229650`（id 101 wechatpay、102 alipay，缺省停用）
- `pay_transaction.front_action_type`（为空即 CLIENT_SECRET）与加宽的 `client_secret_enc`：建单记动作类型，复用尝试与 3DS 返回原类型
- 卡类下限 `CardMinimum.below` 按金额币种（人民币无卡类下限）
- 测试 `RouteSiteServiceTest`、`ChannelRouterTest#builtInDefaultsOnlyApplyToTheUsdSite`

## 中国站 C3-1b（变更 cn-#30）
- 对账加微信支付：`ReconcileService.PROVIDERS` 含 `CheckoutPaymentService.WECHATPAY`；`ReconcileJob.lagDays` 对 wechatpay 取前两日（次日北京账单 UTC 次次日 02:00 才生成）；开关 `payment.reconcile.wechatpay`（V202612229660）。测试 `ReconcileJobTest#wechatPayReconcilesTwoDaysBack`
- 收银台接入随 C3-1c（见下节）

## 中国站 C3-1c（变更 cn-#31）
- `StartPaymentCommand` 末尾加 `payerOpenId`、`clientType`（带 bizCode 的 record 只留规范构造器，调用方都补两项；主代码不以字面量 null 收尾，内部零元用 `NO_PAYER_OPENID` / `NO_CLIENT_TYPE`；toString 掩码 openid）；`PAY_WECHAT_PAYER_REQUIRED`（小程序缺 openid）
- `CheckoutPaymentService`：放行 WECHAT_PAY（不支持保存支付方式），只请求 WECHAT_PAY、有 openid 才传渠道；复用 `wechatReusable`（CREATED、同额、同前端动作、建单 `WECHAT_PREPAY_REUSE` 110 分钟内）
- 漏回调兜底：`PayTransactionMapper.findStale` 加 CREATED + 未提交确认 + 已建渠道单 + front_action_type ∈ (WECHAT_JSAPI, QR_CODE, APP_PARAMS) + updated_at 超阈值；`touchProcessing` 只放宽到这类 CREATED；`PaymentCompensation.queryOne` / `awaitsBuyerOnFrontAction`
- 新 api `PaymentApi.syncByParentOrder`（默认方法同 queryByParentOrder）：最后一笔是等待买家操作的微信尝试时查一次渠道，`PayRedis` 节流 3 秒
- `PaymentApi.parentOrderNoOfTxn(txnNo)`（cn-#124）：支付流水号（微信商户订单号）→ 父单号，不校验归属，web-buyer `GET /orders/by-payment/{txnNo}` 再按本人取子单
- 测试 `WechatCheckoutTest`；整链 app `CnSiteIntegrationTest#wechatPayStartsNativeOrJsapiAndRecoversAMissedCallback`

## 中国站 C3-2（变更 cn-#32）
- `CheckoutPaymentService`：放行 ALIPAY（不支持保存支付方式；发起端小程序 / App 拒绝 PAY_CAPABILITY_UNSUPPORTED），只请求 ALIPAY；跳转地址不复用、不存密文，每次点支付取消旧尝试另签
- 兜底查询 `findStale` / `touchProcessing` / `awaitsBuyerOnFrontAction` 的前端动作类型加 REDIRECT_URL（PayPal 尝试不记前端动作，不受影响）
- 对账：`ReconcileService.PROVIDERS` 加 alipay，`ReconcileJob.lagDays` 支付宝 2 天，开关 `payment.reconcile.alipay`（迁移 V202612229670，缺省关）
- 整链 app `CnSiteIntegrationTest#alipayRedirectsToThePagePayAndRecoversAMissedNotice`

## 手机浏览器微信 H5 支付（变更 cn-#87）
- `PaymentMethodType.availableOn(clientType, clientConfig)`：手机浏览器（`h5`）的微信支付要渠道公开参数 `h5Enabled=true`，收银台列表与 `CheckoutPaymentService.start` 共用；start 先路由出渠道再判定，不可用时不建支付单
- 前端动作 REDIRECT_URL 一律不存密文、不复用（支付宝、微信 H5）；付款人 IP 经 `ChannelCreatePaymentCommand.payerClientIp` 传渠道（只给微信支付）
- 测试 `WechatCheckoutTest`、`PaymentMethodTypeTest`；整链 app `CnSiteIntegrationTest#wechatPayStartsNativeOrJsapiAndRecoversAMissedCallback`

## 中国站 C3-3d（变更 cn-#36）
- 对外 `PaymentShippingApi`：`requestShippingUpload`（交易在父单全部实物子单发货后登记；只对 SUCCEEDED、wechatpay、front_action_type = WECHAT_JSAPI 的支付尝试登记，其余 NOT_APPLICABLE）、后台 `listShippingUploads` / `retryShippingUpload`
- `ShippingInfoService`：表 `pay_shipping_upload`（V202612229710，txn_no 主键，INSERT IGNORE 幂等）；登记事务提交后上传（`PaySupport.afterCommit`），openid 发送时经 `WechatAuthApi.openidOf(userId, 连接 appId)` 现查不落库；RETRY 按 `BACKOFF` 退避，用完或 REJECTED 记 FAILED
- 任务 `payment.shipping-info-upload`（`PaymentJobs`，每分钟第 45 秒）；错误码 `PAY_SHIPPING_UPLOAD_NOT_FOUND`、`PAY_SHIPPING_UPLOAD_NOT_RETRYABLE`
- 整链 app `CnSiteIntegrationTest#miniProgramOrdersUploadShippingInfoOnceWithRetry`

## 全局 review 中优先级（变更 iteration-5 #840）
- 关单与发起支付在支付单行锁上串行：`CheckoutPaymentService.newTxn` 锁 pay_order 复查仍待支付、无本次没看到过的未终结尝试再插入；`bindChannelPayment` 影响 0 行（建渠道单期间被取消）→ 先 `recordAbandonedChannelPayment` 把渠道单号记到已取消的尝试上（回调按渠道单号找尝试，到账走自动退款），再 `abandonChannelPayment` 撤渠道单并报 PAY_ORDER_CLOSED / PAY_IN_PROGRESS；`PayCloseService.settle` 对未建渠道单的尝试用 `PaymentResultProcessor.cancelIfUnbound`（`PayTransactionMapper.markCanceledIfUnbound`，`channel_payment_id IS NULL`），取消不了按渠道状态处理。pay_no 的 Redis 锁时长 `shop.payment.start-lock-ttl`（缺省 PT2M）。测试 `application/CheckoutStartRaceTest`

## 渠道事件到期删除（变更 iteration-5 #842）
- `ChannelEventRetentionJob`（worker，`payment.channel-event-retention`）：`ChannelEventMapper.deleteSettledBefore` 删 DONE / IGNORED 且收到满 `payment.channel-event.retention-days`（缺省 30，不低于 7）天的行；`deleteExhaustedFailedBefore` 删重试用尽（`ChannelEventProcessor.MAX_RETRY`）且满 `payment.channel-event.failed-retention-days`（缺省 90）天的 FAILED；AMOUNT_MISMATCH 不删

## 商品描述（变更 cn-#128）
- `StartPaymentCommand.goodsDescription`（末尾）→ 渠道命令的 `statementDescriptor`，只对 wechatpay、alipay（cn-#133）传，Stripe 会当账单后缀；支付宝不允许的特殊字符由接入包 `AlipayPayments.subjectText` 去掉。测试 `WechatCheckoutTest#goodsDescriptionGoesToWechatAndAlipayOnly`

## 商家收款账户与转账（变更 iteration-5 #1068）
- `SellerPayoutApi`（`SellerPayoutService`）：渠道取 `shop.seller.payout-provider`（空 = 本站点不能在线转账）；表 `pay_seller_account`、`pay_seller_transfer`（转账与撤回同表）
- 先占租约再调渠道；重发时带 `resend`，由接入包先查有没有做成。成功写资金流水 `SELLER_TRANSFER`（转出为负、撤回为正，refBizType = SELLER_BILL），`ReconcileMatcher` 一并对账
- 合单支付（iteration-5 #1071，中国站 `wechatpay-ecommerce`）：`startPayment(cmd, shares)` 只给入驻商家的订单用，`ChannelRouter.fits` 保证它只走支持分账或支持商家转账的渠道，合单渠道不收其他订单。子单表 `pay_split`，逻辑全在 `SplitPayments`（金额摊分是纯函数 `SplitAllocation`）
  - 分账与退款互斥：分账前锁子单并核对没有在途退款；分账中的退款等下次重试。`RefundRequestCommand.orderNo` 指明子单，关单后到账、重复付款的整笔退款由 `RefundEngine.refundWhole` 按子单拆开
  - 分账后退款先退回服务费（`refund_order.give_back`），商家承担的部分写 `SELLER_TRANSFER` 流入流水，refBizNo = 原结算单号；这类流水不在微信交易账单里，对账排除
  - 测试：`SplitPaymentsTest`、app `CnSiteIntegrationTest#marketplaceOrdersArePaidIntoEachSellersAccountThenSplitAndRefunded`（真实接入包 + 进程内桩）
- 商家开户申请（iteration-5 #1072）：`SellerApplymentApi`（`SellerApplymentService`，表 `pay_seller_applyment`）。证件图片、证件号、银行账号只经过，不能落库、不能进日志；带这些字段的 record 都覆盖 `toString`
  - 先占一行（SUBMITTING）再调渠道；结果没确认停在 SUBMITTING，可用同一申请号再交。`record` 按 version 条件更新，核对结果不会盖掉刚重新提交的
  - `SellerPayoutApi.account` 在开通前返回申请的状态、账户号为空；开通时写 `pay_seller_account`
- 合单付款的发货信息（#1072）：`ShippingPackage.orderNo` 指明子单，`ShippingInfoService.bySplit` 换成渠道的子单号，接入包据此改用合单接口
- 任务 `payment.seller-reversal-retry` 核对结果未知的撤回；转账的核对由 settlement 的任务重调 `transfer`
