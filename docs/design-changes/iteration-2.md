# 迭代 2：设计变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。决定回写主文档后在此标注。

## 一、已确认的决定

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | Stripe 联调方式 | 开发期用 stripe-mock（Stripe 官方模拟服务）与录制的 webhook 样本开发和测试支付适配器、验签与幂等；用户提供 Stripe 测试模式 key（sk_test / pk_test，开启 Stripe Tax）后切换到真实测试环境跑退出演示 | 用户确认（2026-11-01）；外部依赖表“Stripe 账号激活”最晚 11/20 | 一期实施计划 迭代 2 | 记录于此 |
| 2 | 备用税率 | Stripe Tax 不可用时按州基础销售税率降级计税（表放 sys_config，可热调），降级计税的订单打标，事后用 Stripe Tax 重算对账 | 用户确认（2026-11-01）；设计“备用税率降级与打标” | 价格与金额一致性 / 交易 | 记录于此 |
| 3 | 账本口径 | 迭代 2 只记付款时的合同负债（ASC 606），发货 / 签收转收入留到迭代 3，等财务 11/27 前确定确认时点 | 用户确认（2026-11-01）；外部依赖表“财务：ASC 606 收入确认时点” | 资金与结算 | 记录于此 |

## 二、实现中的细化与偏差

### 切片 0 契约（api 包与事件）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 10 | 计价流水线的位置与形态 | `AmountComponent`、`ItemType` 放 shop-pricing-core（设计在 trade.api.model），trade.api 复用；流水线的纯数据模型（PriceLine、SplitGroup、AmountDetail、PriceWarning、PromotionQuote、TaxResult、PriceResult）、`PriceStep`、`PriceContext`（接口）、`PricingEngine`（接口）、`StepOrder` 放 pricing-core；调用其他模块的步骤（取价、选仓预演、营销 quote、运费、税）在交易实现 PriceStep | 设计的 PriceContext / PriceStep 在 trade.domain 并直接持有 ReceiverSnapshot、TagContext、QuoteResult 等模块类型；pricing-core 只能依赖 shop-common-core，`ComponentBalance` 引用 AmountComponent；一期实施计划要求计价流水线在 pricing-core | 交易“计价流水线（Java）”；价格与金额一致性 §6.1 | 待回写 |
| 11 | ComponentBalance.sourceId | String（设计 Long） | order_amount_detail / order_refund_detail.source_id 为 VARCHAR(64)，无来源填空串 | 价格与金额一致性 §6.1 | 待回写 |
| 12 | TaxProvider 的位置 | 放 channel-tax.api（设计写“交易定义并持有，实现在 trade-infra”）；只被 trade 调用（ArchUnit 已有规则）；改地址 `adjust` 随迭代 3 加入 | 总纲 §3 调用矩阵“交易 → 渠道（税务）TaxProvider.quote / commit / reverse”、领域模块不得直接访问外部系统 | 交易“计价流水线”TaxProvider 段 | 待回写 |
| 13 | 税按子单计算、州规定费用 | TaxRequest 按拆单分组给出发货地与行；TaxQuote 按分组返回 calculationId、行税、运费税、regulatoryFees、estimated；`commit(calculationId, orderNo)`、`reverse(orderNo, refundNo, lines)` 按子单；PriceBreakdownView、PriceResult 增加 regulatoryFee | Stripe Tax 一次计算只有一个 ship_from，多仓拆单各子单发货地不同；设计的 TaxQuote 只有一个 calculationId 与 freightTax、没有 REGULATORY_FEE 与降级标记，而“价格与金额一致性”§4.3 要求运费税与 REGULATORY_FEE 落在子单级、降级打标 | 交易“计价流水线”；价格与金额一致性 §4.3 | 已决定：按子单计税（协调人按建议，2026-11-01） |
| 14 | 库存预演与改派 | 不改已有签名：`PreviewSourcingQuery` 只有 shipToZip，多仓按州配送区域过滤时由 zip 推导州（shipping_zone / zip3 表）；`PreviewAllocation` 按 offer 一个仓、无数量，同一 offer 不跨仓拆分；新增 `StockApi.reallocate`（`ReallocateCommand` 比设计多 quantity，可部分改派）与事件 `AllocationReallocated`，新方法为 default（抛 UnsupportedOperationException），不破坏迭代 1 实现 | 迭代 1 已实现的签名不动；设计“一个订单行通常只对应一个仓” | 库存“服务接口” | 记录于此（建议：若需要同 offer 跨仓拆分或按州过滤，切片 1 新增 previewSourcingV2 而不是改签名） |
| 15 | 运费接口 | `FreightQuery` 增加 queryKey（结果按它回填）、deliveryBy（平台配送 / 商家配送用不同模板）；`FreightQuote` 增加 queryKey；`FreightLine` 增加 weightLb；`SellerFulfillmentApi` 迭代 2 只含运费模板，并新增 `disableFreightTemplate`；FreightTemplateDto 增加 status、version、operatorId | 设计“每个卖家 + 配送方 + 配送方式一个 FreightQuery”，但 FreightQuote 只有 sellerId，同一卖家多组无法对应；freight_template 表没有配送方字段——平台配送运费模板如何区分需切片 1 在迁移中补 delivery_by 列（或约定平台配送模板 seller_id = 0） | 履约“服务接口”、表 freight_template | 已决定：freight_template 增加配送方列 delivery_by（PLATFORM / SELLER），不用 seller_id = 0 约定（切片 1 落地） |
| 16 | WarehouseAdminApi | 设计中的 JsonNode 改 `Map<String, Object>`（api 不引入 Jackson）；SaveWarehouseCommand 增加 operatorType、isDefault；getRuleChain 返回 `RuleChainView`（含 maxPackages、allowSafetyStockFallback、version，设计只返回规则列表，saveRuleChain 的 expectedVersion 无处读取）；changeStatus / replace* 增加 sellerId（按卖家隔离） | 迭代 1 约定与多租户隔离 | 库存“服务接口” | 待回写 |
| 17 | 交易调用商品的形态 | 交易不另建 SaleMode / BillingMode / FulfillmentType / Bearer：订单快照里用字符串，判定复用 product.api 的枚举；设计调用 `batchEffectivePrice(offerIds, at, bypassCache)`，实际为 `PriceQueryApi.getEffectivePrices(EffectivePriceQuery)`（含数量、bypassCache）；设计用到的 `OfferSnapshotView.saleMode().supportedInPhase1()`、`shipRestriction().blocks(shipTo)` 不存在，`OfferSnapshotView` 也没有品牌名与型号（ProductSnapshot 需要）、版本为 int | 迭代 1 已实现的签名不动，交易在自己的适配器里映射 | 交易“领域模型 / 计价流水线” | 记录于此（品牌、型号若订单快照必须保存，切片 4 前给 OfferSnapshotView 追加字段） |
| 18 | 支付枚举两份 | payment.api 自有 PaymentMethodType、TxnStatus、FailReason、PayOrderStatus、CloseOutcome、RefundBizType、RefundMethod、RefundStatus；channel-payment.api 自有 PaymentMethodType、ChannelStatus、FailReason、RefundChannelStatus、StandardEventType 等，由 payment 映射 | 交易、web-buyer 依赖 payment.api；若 payment.api 暴露渠道类型，调用方违反“channel-payment 只被 payment 与 web-hook 调用” | 支付“领域模型与 Provider SPI” | 记录于此 |
| 19 | 渠道支付入站与补充 | 新增 `PaymentWebhookApi.receive(provider, headers, body)`：验签、写 payment_webhook_inbox、同事务发布 ChannelPaymentEvent；`ChannelPaymentApi` 增加 queryRefund（PaymentProvider 有、渠道接口漏列）；`ChannelPaymentEvent` 不带原始负载（可能含账单地址、邮箱），带 inboxId 便于排障；listEvents 只返回标准化结果，不发布 | 事件只能由 channel-payment 构造，web-hook 不能自己发；设计未给入口签名 | 系统交互 §2；支付“webhook 处理” | 待回写 |
| 20 | 错误码 | 每模块一个枚举：TradeError（TRADE_ / CHECKOUT_）、PaymentError（PAY_）、SettlementError（SETTLE_）、FulfillmentError（FUL_）、PromotionError（PROMO_）、TaxError（CHANNEL_TAX_）、ChannelPaymentError（CHANNEL_PAYMENT_）；InventoryError 追加 INV_WAREHOUSE_DEFAULT_REQUIRED、INV_WAREHOUSE_CODE_DUPLICATE、INV_RULE_CHAIN_INVALID。设计的 CART_NOT_ALLOWED 前缀未登记，写为 TRADE_CART_NOT_ALLOWED；ORDER_ABORTED 写为 PROMO_ORDER_ABORTED（同 INV_ORDER_ABORTED）；设计未列码的模块按需最小集 | 总纲 §11 前缀登记（ErrorCodePrefix） | 总纲 §11；各领域页 | 待回写 |
| 21 | 退款事件字段名 | RefundSucceeded / RefundFailed 的 bizType 改名 refundBizType | 与 DomainEvent.bizNo 并列易混（bizNo 是业务单号，bizType 是退款类型） | 支付“领域事件” | 待回写 |
| 22 | 交易 RefundStatus | 改名 OrderRefundStatus | 与 payment.api.RefundStatus 重名，web 模块同时引用时冲突 | 交易“领域模型” | 待回写 |
| 23 | 子包与同名操作、组件树 | 设计子包（trade.api.model / checkout.action / cart.action / pricing / event / internal、fulfillment.api.service）并入 api；CartAction 与 CheckoutAction 的同名操作（ChangeQty、ChangeSku、ChangeLineAttrs、SetField）嵌套在各自 sealed 接口内，每个子类型给出 `type()` 判别值，Jackson 多态映射在 web-buyer；组件树 PageView / ComponentProvider 放 web-buyer `page` 包，ComponentProvider 不继承 ExtensionPoint（扩展框架一期未建） | 迭代 1 约定 api 不建子包、api 不依赖 Jackson | 组件化协议 §4.2、§5.2 | 记录于此 |
| 24 | ReceiverSnapshot | 增加 poBox、military、residential；email 取账号邮箱（user.api.AddressSnapshot 没有 email） | 配送限制判定需要地址分类；收据与通知按账号邮箱 | 交易“领域模型” | 待回写 |
| 25 | 结算结果与提交 | CheckoutResult 增加 source、addressId、shipTo、promoCodes，行改为 `CheckoutLineView`（按 lineKey；设计复用订单 LineView，结算阶段没有 itemId）；slotPickers、autoRenewDisclosures 随服务类商品与二期订阅再加；SubmitOrderCommand / SubmitOrderView 两份设计（交易页与组件化协议页）字段不同，取并集；价格变化时最新结果放在 TRADE_PRICE_CHANGED 的错误 details（不在 SubmitOrderView.latest）；RiskTicketView.riskTicket 直接用 common.paytoken.RiskTicket | 结算页地址与优惠码组件需要；两处设计冲突 | 交易“服务接口”；组件化协议 §4.1、§5.1 | 待回写 |
| 26 | 小的类型调整 | AddCartItemCommand / BuyNowLine 的 planId 可空（订阅二期）；PriceCalcApi.CartLineInput.quantity 用 Quantity（设计 int）；OpsOrderQuery.email 保留但交易忽略（web-admin 经用户模块解析为 userId，交易不存邮箱索引） | 总纲 §11 数量用 Quantity；交易不保存买家邮箱索引 | 交易“服务接口” | 待回写 |
| 27 | 交易事件负载 | `OrderLineBrief` 共用并增加 title、image、unitPrice、payAmount，去掉 tags（一期未启用）；OrderPaid 增加 lines、金额汇总（item / discount / freight / tax / regulatoryFee）、taxEstimated、orderCountInParent（不放支付方式品牌与尾号：根 CLAUDE.md 禁止事件带卡信息，邮件的支付方式摘要由通知从 PaySucceeded 按 parentOrderNo 取——PaySucceeded 的 cardBrand / cardLast4 是设计原有字段，只有通知与交易消费），AmountDetailBrief 增加 purpose；OrderClosed 增加 sellerId、lines；PaidAfterClosed 增加 userId；枚举一律字符串 | 事件目录要求 OrderClosed 带订单行、AmountDetailBrief 带 purpose，设计 record 缺；通知模块不能调交易（调用矩阵），ORDER_CONFIRMED 邮件（含收据）的内容只能来自事件；事件库不依赖模块 | 交易“领域事件”；系统交互 §5 | 待回写 |
| 28 | checkPaymentRisk 依赖的用户风控 | user.api 没有 RiskApi（assess / verifyChallenge）；契约保留 checkPaymentRisk 签名 | 交易需按支付方式身份限购、黑名单并签发 riskTicket | 用户“风控” | 已决定：迭代 2 补最小 RiskApi（user 模块：黑名单 + 频率规则，assess 返回 ALLOW / REVIEW / DENY 并签发 riskTicket；人机验证挑战留到上线加固）——迭代 1 已把风控推迟到迭代 2 与下单风控一起做 |
| 29 | TradeInternalApi 的调用方向 | 迭代 2 不放 TradeInternalApi | 设计写“售后、支付查可退余额 getRefundable”，但支付 → 交易被明确禁止；getOrderForFulfillment 需要履约 → 交易，调用矩阵未列（履约订阅 OrderPaid，同时同步调交易会形成依赖环） | 交易“服务接口”internal；总纲 §3 | 已决定：迭代 2 不放 TradeInternalApi；可退余额只给售后（迭代 3），履约查订单方向另议（迭代 3 前定） |
| 30 | 通知邮件的聚合粒度 | OrderPaid 按子单发、ORDER_CONFIRMED 按父单一封：通知按 parentOrderNo 聚合，收齐 orderCountInParent 条后发送 | 一张父单多仓拆单会有多条 OrderPaid | 通知与统计 §2 | 已决定：下单确认邮件按父单聚合，收齐 orderCountInParent 个子单后发一封 |
| 31 | LedgerQueryApi 的调用方 | 迭代 2 只给 web-admin 调用（退出演示核对） | 资金与结算 §7 写“报表模块经只读接口 LedgerQueryApi 导出财务报表”，但总纲 §3 调用矩阵中 report 只能调商家、用户与渠道（消息），report 的 allowedDependencies 也没有 settlement | 总纲 §3；资金与结算 §7 | 已决定：迭代 2 只给 web-admin；report → settlement 的矩阵调整随报表需求再定 |

### 切片 3 支付（channel-payment、payment、账本最小版、web-hook）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 60 | 支付令牌签名算法 | common-core 新增 `PayTokenSigner`（纯 JDK）：派生密钥 `K = HMAC-SHA256(shop.security.hmac-key, "yuanyuan:paytoken:v1")`；签名 `"v1." + base64url无填充(HMAC-SHA256(K, 前缀 + canonicalPayload()))`，前缀 PayableToken 为 `PAYABLE\|`、RiskTicket 为 `RISK\|`；常量时间验签；shop-common 装配为懒加载 Bean。交易（切片 4）签发 payableToken / riskTicket 必须用它（`signer.signed(token)`）。支付方式身份 = `HMAC-SHA256(hmac-key, "pmid:" + 渠道指纹)` 十六进制 64 位，存 pay_transaction.card_fingerprint（不存渠道原始指纹） | 设计只规定共用 record 与规范化顺序，算法“由实现决定”；两个切片并行，需要一个双方共用的实现 | 支付“服务接口”令牌段；common-core CLAUDE.md | 待回写（请切片 4 采用） |
| 61 | Stripe 支付方式参数 | 创建 PaymentIntent 传 `allowed_payment_method_types = [card]`；Apple Pay / Google Pay 是 card 的钱包形态，按 `card.wallet.type` 识别为 APPLE_PAY / GOOGLE_PAY。SDK 固定 stripe-java 34.0.0（2026-10-01 发布），开发与测试对接同期 stripe-mock v0.206.0 | 设计写“显式限定 payment_method_types 为 card、apple_pay、google_pay”；当前 Stripe API 已改为 allowed_payment_method_types，且 apple_pay / google_pay 不是可选的独立类型（stripe-mock 对 payment_method_types 直接报参数不允许） | 支付“Stripe 对接映射” | 待回写 |
| 62 | 未发起支付即关单 | tryClose 找不到支付单时写一张 CLOSED 的“墓碑”支付单（user_id = 0、金额 0）再返回 CLOSABLE；此后用仍在有效期内的旧 payableToken 发起支付返回 PAY_ORDER_CLOSED；queryByParentOrder 对墓碑返回 PAY_ORDER_NOT_FOUND | 买家取消早于 startPayment 完成时，旧令牌在 payDeadline 前仍可验签通过，会在关单后扣款 | 支付“关单与迟到的支付” | 记录于此 |
| 63 | 关单后到账、重复支付的事件 | 支付单已 CLOSED（或已被另一笔支付）时，成功的那笔：尝试置 SUCCEEDED、写 COLLECT 流水并发 PayFlowRecorded，**不发 PaySucceeded**，支付侧直接建退款单全额退款（PAID_AFTER_CLOSED / DUPLICATE_PAYMENT，biz_no = txnNo）；订阅交易 PaidAfterClosed 也按同一 (biz_type, biz_no) 退款，两条路径只退一次；成功那笔的金额与支付单当前应付不一致（交易改价重签令牌后，旧尝试取消失败又先扣款成功）同样不认作货款，按 DUPLICATE_PAYMENT 全额退款，支付单保持待支付 | 设计 PayOrder.markPaid 返回 false 即由支付退款（竞态清单“支付 markPaid 返回 false”）；PaySucceeded “支付单只发一次” | 支付“关单与迟到的支付”；交易状态机 §6 | **待用户确认**：正常关单（先 tryClose）后才到账时交易收不到 PaySucceeded，也就不会发 PaidAfterClosed，通知的“关单后到账说明邮件”不会触发。建议通知改为订阅 RefundSucceeded(refundBizType = PAID_AFTER_CLOSED) 发说明邮件 |
| 64 | 本迭代的支付表 | 只建 pay_order、pay_transaction、refund_order、refund_attempt、channel_event、pay_flow；pay_transaction 增加 client_secret_enc（PaymentIntent client_secret 的 AES-GCM 密文，复用尝试时返回原前端动作）、confirm_token_hash（confirmPayment 幂等）；pay_order 增加 close_reason；refund_attempt 增加 idx_channel_refund；channel_event.payload 存标准化字段（不存渠道原文）、增加 process_note。拒付、已保存支付方式、路由、对账、pay_attempt_block 随后续迭代建表；付款尝试失败计数与 24 小时暂停只用 Redis（pay:fail / pay:block） | 迭代 2 范围 | 支付“表结构” | 记录于此 |
| 65 | 人机验证令牌 | preparePaymentMethod 在失败 5 次（session / 账号 / IP）时返回 captchaRequired，带 captchaToken 即放行、不校验；10 次暂停 24 小时（PAY_CAPTCHA_REQUIRED）；riskTicket = CHALLENGE 时 confirmPayment 返回 PAY_CAPTCHA_REQUIRED 不扣款 | 令牌校验在用户模块 RiskApi.verifyChallenge，支付不能调用用户（allowedDependencies 只有 config、channel-payment）；决定 #28 人机验证挑战留到上线加固 | 支付“防恶意占库存与盗卡测试” | 记录于此（上线加固时由交易在 checkPaymentRisk 前校验） |
| 66 | webhook 验签失败的状态码 | 返回 400（CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID），不落收件箱 | API 与鉴权规范 §10“验签失败返回 400 并告警”、契约 PaymentWebhookApi 注释均为 400；切片任务说明写的是 401 | API 与鉴权规范 §10 | 按设计实现，**请用户确认** |
| 67 | 渠道手续费流水 | 迭代 2 不写 FEE 流水：payment_intent.succeeded 不带手续费，取 balance_transaction 需要额外调用；ChannelPaymentEvent.fee 为空 | 退出标准只核对订单金额、税额与合同负债；手续费随迭代 3 对账（fetchSettlement / Balance Transactions）补齐 | 支付“手续费”“对账任务” | 记录于此 |
| 68 | 收件箱与渠道状态 | payment_webhook_inbox（channel-payment）保存原始请求体的 AES-GCM 密文（可能含账单地址、邮箱），状态 PUBLISHED / IGNORED，重复投递返回 DUPLICATE；渠道把“requires_payment_method + last_payment_error”报为 ChannelStatus.FAILED；confirmPayment 同步返回 succeeded 时先 queryPayment 取扣款 ID 与实收再推进（结果与 webhook 共用条件更新，只生效一次） | 原文排障需要但不得明文落库；契约 ChannelStatus 注释“REQUIRES_PAYMENT_METHOD → CREATED / FAILED” | 系统交互 §2；支付“webhook 处理” | 记录于此 |
| 69 | 账本凭证口径 | 凭证 bizType / bizNo：收款 PAY / 父单号，OrderPaid PAY / 子单号，退款 REFUND / 退款单号，手续费 FEE / 父单号；OrderPaid 中 COUPON 且 purpose = COMPENSATION 不冲减合同负债，另借 COMPENSATION_COUPON_LIABILITY；明细之和 ≠ payAmount 时抛 SETTLE_EVENT_AMOUNT_MISMATCH（事件留在发布登记中待人工处理）；PayFlowRecorded 的 DISPUTE / PAYOUT 本迭代不记账；OrderPaid 一律按自营口径（二期平台商家另写规则）。管理后台只读接口 /api/admin/v1/settlement/ledger（journals、balances、daily-summary，权限点 settlement:read）与“资金与结算 / 账本查询”页 | 资金与结算 §5 表格；按父单号与子单号都能查到两侧凭证，便于退出演示逐笔核对 | 资金与结算 §5、§7 | 记录于此 |

## 三、本迭代按计划留到后续迭代的内容

| 内容 | 计划迭代 | 原因 |
| --- | --- | --- |
| 满减、优惠券、包邮、优惠码的真实规则 | 迭代 3 | 一期实施计划：迭代 2 营销只接空实现与优惠码 SPI 桩，计价流水线预留营销步骤 |
| 发货转收入 | 迭代 3 | 决定 #3 |
| 交易：付款后取消、改地址（previewAddressChange / changeAddress、OrderAddressChanged、OrderAdjustmentRefunded）、rebuy、收据、SellerOrderApi 备注与导出、OpsOrderApi 强制关单与代为完成、TradeInternalApi、OrderCancelRequested / OrderCompleted 等事件 | 迭代 3 | 一期实施计划迭代 3（取消、改地址、售后）；切片 0 只放迭代 2 用到的方法 |
| 营销：checkGiftReturn、onRefund、PromotionQueryApi、BuyerCouponApi、PromotionAdminApi、PromotionChanged 等事件 | 迭代 3 | 同上 |
| 支付：offSessionCharge、FundTransferApi、SavedMethodApi、PaymentAdminApi、拒付事件（DisputeOpened / DisputeClosed / EarlyFraudWarningReceived） | 迭代 3 / 二期 | 拒付与对账后台随迭代 3；代扣、转账为二期 |
| 支付（切片 3 实现后的余项）：退款人工重试与线下退款（永久失败目前只发 RefundFailed(permanent)）、FEE 流水与日对账、拒付 / 早期欺诈预警 / 卡信息更新事件的处理（本迭代 channel_event 记 IGNORED）、AmountCheckJob、PayPal 渠道、ChannelRouter 与 provider_route | 迭代 3 / 一期后续 | 见变更 #64、#67 |
| 渠道支付：queryDispute、fetchSettlement、chargeOffSession、Connect | 迭代 3 / 二期 | 同上 |
| 税务 adjust（改地址重算） | 迭代 3 | 随改地址 |
| 履约：fulfill / updateReceiver / 售后协作 / 发货中心；ServiceAppointmentApi（holdSlot / releaseSlot） | 迭代 3；服务类商品随迭代 6 | 迭代 1 #13 服务类商品推后 |
| 结算页 slotPickers、autoRenewDisclosures；CheckoutAction 中的券、赠品、服务、时段操作 | 迭代 3 / 6 / 二期 | 迭代 2 返回 CHECKOUT_ACTION_UNSUPPORTED |
