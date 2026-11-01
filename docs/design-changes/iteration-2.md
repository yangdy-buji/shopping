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

| 32 | 契约包不计入新代码覆盖率门禁 | scripts/diff-coverage.sh 后端排除 `*/api/*.java` 与 `events/`；契约中含逻辑的类型（如 OrderStatus 迁移判定）由实现模块单测 | 契约先行（一期实施计划 §6）的 PR 只有接口与枚举，按门禁必然 0%；实现合并后这些类型自然被覆盖 | 工程与交付规范 §5 | 记录于此 |

### 最小风控（user RiskApi）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 70 | 风控表与存储 | 表名按设计 `risk_decision` / `risk_blocklist` / `risk_config`（阈值放 risk_config，不放 sys_config）；`risk_blocklist.value_hash` = HMAC-SHA256(`shop.security.hmac-key`, 类型:规范化值)（设计写 SHA-256）。各类型规范化：ACCOUNT 买家 id、EMAIL_DOMAIN 小写域名、IP 规范字面量（IPv6 压缩）、DEVICE 去空白、CARD `类型:指纹哈希`、ADDRESS `line1\|line2\|city\|region\|zip[\|country]`经 AddressNormalizer 得 normalized_hash（与地址簿合并口径一致）；value_display 脱敏（地址按设计示例并掩门牌号：`*** MAIN ST *** CA`）；增加 removed_by 列；`risk_decision` 不按月分区，改由 worker 任务 risk.purge-decisions 每日删除 90 天前记录 | IP、邮箱域名、设备号明文空间小，无密钥的 SHA-256 可被字典反推；MySQL 分区要求每个唯一键含分区列，与 uk_request(request_id) 冲突；HMAC 密钥轮换时黑名单需重算（届时随密钥轮换方案处理） | 用户、商家与权限“表结构 / 风控” | 待回写 |
| 71 | assess 口径 | 先查黑名单（命中 → BLOCK，原因码 `BLOCKLIST_{类型}`，score 100）；否则按场景读 `velocity.{scene}` 规则在 Redis 固定窗口计数（键 `risk:v:{scene}:{dim}:{哈希前 32 位}:{window}:{桶号}`，一次 Lua 完成 INCR + EXPIRE），计数超过 challengeAt → CHALLENGE（score 60）、超过 blockAt → BLOCK，原因码 `VELOCITY_{维度}`；游客的 ACCOUNT 维度按邮箱计。默认规则：SEND_OTP = IP 每小时 20（与迭代 1 IP 限流一致）、设备每小时 20、邮箱每天 30；SIGN_UP = IP 每小时 30、设备每天 10；其余场景默认只查黑名单（交易、营销上线时在后台配置）。requestId 幂等（已有判定原样返回、不再计数，INSERT IGNORE 防并发重复）；求值在虚拟线程中限时（`assess.timeout-ms`，默认 150ms，可调 10–2000），超时或 Redis / 库故障按 ALLOW 降级，原因码 `RISK_DEGRADED`，WARN 日志 + 计数器 `risk.assess.degraded{scene}` 告警；判定记录以独立事务（REQUIRES_NEW）写入，调用方回滚不影响；阈值本地缓存 30 秒（本实例改后立即失效）。attributes 键追加为 RiskApi 常量：`paymentIdentityType` / `paymentIdentityHash`（CONFIRM_PAYMENT 查 CARD 黑名单与计频）、`lowStock`（迭代 2 只记录）。identityKeys 的各哈希与同类黑名单 value_hash 相同，交易可直接用于合并计数。#28 中“ALLOW / REVIEW / DENY 并签发 riskTicket”以契约为准：枚举为 ALLOW / CHALLENGE / BLOCK（与设计一致），riskTicket 由交易 checkPaymentRisk 签发 | 30ms 是耗时目标，不宜直接作为超时阈值（容器环境抖动）；设计“超时按 ALLOW 降级并告警” | 用户“风控”；专题“防恶意占库存与限购”§5 | 待回写 |
| 72 | 迭代 2 的 CHALLENGE 降级口径 | 人机验证（Turnstile / hCaptcha）留到上线加固：assess 的 challengeProvider 为 null，verifyChallenge 恒返回 false 且不回写 challenge_passed；调用方收到 CHALLENGE 时按“稍后再试”拒绝、不得放行：抛 `RISK_CHALLENGE_REQUIRED`（RATE_LIMITED → 429，带 retryAfterSeconds = 60 与 Retry-After 头）；BLOCK 抛 `RISK_BLOCKED`（403，通用文案，不透露命中的名单）。用户模块的 SEND_OTP（替代迭代 1 的 IP 限流；邮箱 60 秒冷却仍在 OtpService）与 SIGN_UP（验证码注册在消费验证码前判定，被拦时码仍可用；社交注册在建号前判定；每次尝试独立 requestId）按此处理；交易（SUBMIT_ORDER / CONFIRM_PAYMENT / ORDER_ADDRESS_CHANGE）、营销（CLAIM_COUPON / REDEEM_CODE）沿用同一口径（与已有的 PAY_CAPTCHA_REQUIRED、PROMO_CODE_CHALLENGE_REQUIRED 同为 RATE_LIMITED） | 设计 CHALLENGE = 需人机验证。未上线挑战时放行会让频率规则形同虚设；当作 BLOCK 又会把正常高频用户长期拒之门外；“稍后再试”在窗口过去后自然恢复，体验与迭代 1 限流一致 | 用户“风控”；专题“防恶意占库存与限购”§4、§5 | 待回写（上线加固接入人机验证后改为前端挑战 + verifyChallenge 放行） |
| 73 | RiskAdminApi 与后台 | 新增 `user.api.RiskAdminApi`（追加，不改 RiskApi 签名）：addBlock（同值生效中则幂等返回原 id，已移除则重新激活；INSERT IGNORE 先建行）、removeBlock、listBlocks、updateConfig、追加 listConfigs（设计只有 updateConfig，后台读不到当前值）、listDecisions；设计的 `JsonNode` 改 `Map<String, Object>`（同 #16）；BlockView 增加 expired、createdBy，RiskDecisionView 增加 actorType、score、ipMasked、bizNo、challengePassed；写操作与审计同事务（risk:block:add / risk:block:remove / risk:config:update，detail 只含脱敏值）。权限点新增 `risk:manage`（风控名单与阈值，敏感；设计未给 code）；web-admin `/api/admin/v1/risk`（blocks、blocks/{id}/remove、configs、configs/{key}、decisions）；admin-web 菜单新增分组“资金与风控 → 用户与风控”（设计菜单分组；页面 #13 的风控部分：黑名单、频率规则、判定记录；用户查询与封禁、退款滥用名单、一键关单不在本切片）；UserError 追加 RISK_CHALLENGE_REQUIRED、RISK_BLOCKED、RISK_BLOCK_NOT_FOUND、RISK_BLOCK_INVALID、RISK_CONFIG_INVALID | 设计 RiskAdminApi 返回字段不够后台展示；api 不依赖 Jackson | 用户“服务接口 / 风控”；管理后台 #13；权限点目录 | 待回写 |
| 74 | refundRisk 与事件计数 | `refundRisk` 迭代 2 恒返回 LOW、不在滥用名单、计数 0；refund_risk 表与 AftersaleRefunded / AftersaleClosed 监听留到迭代 3（售后）；设计的 OrderClosed / PayFailed 风控计频、DisputeOpened 风险标记、一次性邮箱库、账号注册时长与关联账号数等信号留到上线加固或对应切片 | 售后在迭代 3；迭代 2 决定 #28 只要求黑名单 + 频率规则 | 用户“风控” | 记录于此 |

## 三、本迭代按计划留到后续迭代的内容

| 内容 | 计划迭代 | 原因 |
| --- | --- | --- |
| 满减、优惠券、包邮、优惠码的真实规则 | 迭代 3 | 一期实施计划：迭代 2 营销只接空实现与优惠码 SPI 桩，计价流水线预留营销步骤 |
| 发货转收入 | 迭代 3 | 决定 #3 |
| 交易：付款后取消、改地址（previewAddressChange / changeAddress、OrderAddressChanged、OrderAdjustmentRefunded）、rebuy、收据、SellerOrderApi 备注与导出、OpsOrderApi 强制关单与代为完成、TradeInternalApi、OrderCancelRequested / OrderCompleted 等事件 | 迭代 3 | 一期实施计划迭代 3（取消、改地址、售后）；切片 0 只放迭代 2 用到的方法 |
| 营销：checkGiftReturn、onRefund、PromotionQueryApi、BuyerCouponApi、PromotionAdminApi、PromotionChanged 等事件 | 迭代 3 | 同上 |
| 支付：offSessionCharge、FundTransferApi、SavedMethodApi、PaymentAdminApi、拒付事件（DisputeOpened / DisputeClosed / EarlyFraudWarningReceived） | 迭代 3 / 二期 | 拒付与对账后台随迭代 3；代扣、转账为二期 |
| 渠道支付：queryDispute、fetchSettlement、chargeOffSession、Connect | 迭代 3 / 二期 | 同上 |
| 税务 adjust（改地址重算） | 迭代 3 | 随改地址 |
| 履约：fulfill / updateReceiver / 售后协作 / 发货中心；ServiceAppointmentApi（holdSlot / releaseSlot） | 迭代 3；服务类商品随迭代 6 | 迭代 1 #13 服务类商品推后 |
| 结算页 slotPickers、autoRenewDisclosures；CheckoutAction 中的券、赠品、服务、时段操作 | 迭代 3 / 6 / 二期 | 迭代 2 返回 CHECKOUT_ACTION_UNSUPPORTED |
| 风控：人机验证挑战（Turnstile / hCaptcha）与 verifyChallenge、refund_risk 与退款滥用名单、OrderClosed / PayFailed 计频、DisputeOpened 风险标记、一次性邮箱与账号注册时长等信号 | 上线加固 / 迭代 3 | #72、#74 |
