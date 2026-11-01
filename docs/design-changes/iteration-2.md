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

### 切片 1 多仓与运费

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 40 | 选仓“配送方”资格 | sourceAndLock / previewSourcing 的入参没有 offer.delivery_modes，库存也不能调商品；以“offer 在该仓有库存行”代替“仓的 operator_type 属于 offer 允许的配送方”（库存行只在 offer 对应配送方的默认仓由 OfferChanged 建立，或运营在该仓入库时建立）。OfferStockListener 仍固定在 PLATFORM 默认仓建行（迭代 1 #42 第一项未恢复） | 设计“资格过滤”与“按 offer.delivery_modes 在对应 operator_type 的默认仓建 0 库存行”都需要配送方，OfferChanged 没有 deliveryModes 字段 | 库存“选仓规则链”“领域事件” | 待确认：由商品给 OfferChanged 追加 deliveryModes（或 LockLine 追加 deliveryModes）后恢复按配送方建行与过滤 |
| 41 | 配送区域判定 | 取与收货地匹配的最精确一级（ZIP5 > ZIP3 > STATE），该级有排除行即不覆盖、有包含行即覆盖；都没匹配时，仓库没有包含行（只有排除行或没有行）视为全国配送；previewSourcing 的州由 zip3_region 推导；offer 级有货（StockChanged）与 batchGetStock 同口径只算 ACTIVE 仓：非启用仓的数量变化不切换，仓库启停用时对该仓有货且为唯一有货启用仓的 offer 发 StockChanged | 迭代 1 预置的 OAK1 没有区域行；设计只写“排除优先、精确度 ZIP5 > ZIP3 > STATE” | 库存“领域模型”Warehouse.covers | 待回写 |
| 42 | 迭代 1 #42 单仓简化在多仓下 | previewSourcing 恢复 5 分钟缓存（进程内，键 = 卖家 + 邮编前 3 位 + 全部行的 offer / 数量 / 主商品 offer）；offer 在某仓无库存行时该仓对它不参与（不再“默认仓无行即缺货”）；调整单的目标仓没有该 offer 的行而同卖家其他仓有时，确认时先建 0 库存行（INSERT … ON DUPLICATE KEY，写 INIT 流水，product_id 取已有行）——多仓第一次往新仓入库的唯一入口 | 设计“结果按 offer + 邮编前 3 位缓存 5 分钟”；不建行就无法给新仓录库存 | 库存“选仓预演”“核心接口” | 待回写 |
| 43 | 运费分区与邮编所属州 | 新增表 zip3_region（邮编前 3 位 → 州，种子按 USPS 区间整理，含 PR / VI / GU 与军邮，上线前需按 USPS 数据核对）与只读接口 `ShippingZoneQueryApi.zone / stateOfZip`（契约追加，履约 estimateDelivery、calculateFreight 缺州时调用）；shipping_zone 不预置数据（官方分区表待导入），查不到时按两州中心点（近似值）的距离换算 USPS 分区段，同州按 0 距离，未知地区 zone 9 | 设计“分区由发货地与收货地邮编前三位查表，查不到退化为直线距离”“时效表按承运服务 × 运费分区，分区由库存的 shipping_zone 算出”；履约不能读库存的表；没有可靠的 zip3 × zip3 官方数据可作种子 | 库存“表结构”“服务接口”；履约“详细设计” | 待确认：是否采购 / 导入 USPS 分区表，以及 zip3 坐标精度是否需要到 zip3 级 |
| 44 | WarehouseAdminApi 与接口补充 | 追加 `listServiceCapabilities(sellerId, warehouseId)`（编辑页回显，default 方法）；web-admin 新增 `GET warehouses/{id}`、`POST allocations/reallocate`（改派，权限 inventory:warehouse，幂等键 requestId / Idempotency-Key）；WarehouseItem 追加 priority、capabilities、version | 设计只有 replace 没有读；改派需要运营入口 | 库存“服务接口” | 待回写 |
| 45 | 选仓规则链细化 | 每一轮在“未用过且能整行承接至少一条剩余行”的仓中按配置顺序执行启用的规则；WHOLE_ORDER 没有整单仓时保留覆盖金额最多的仓（即拆仓主仓；预演、模拟没有金额时按数量）；规则后平手时平台仓优先、再按仓库编码；同一订单行不跨仓拆分；达到 maxPackages 仍有剩余记缺货；赠品先放主商品所在仓，否则在已用仓（未满时含新仓）中按同一规则链另选；安全库存兜底只在动用后能全部满足时采用；COVERAGE_DAYS = 该仓可承接行的可分配量合计 ÷ 日均销量合计（无销量视为很长），日均销量由新定时任务 inventory.stock-velocity 每晚汇总；未配置规则链时默认全部启用；saveRuleChain 整体替换，规则链与 maxPackages / 兜底开关共用 sourcing_setting.version 乐观锁；maxPackages 1–3、zoneTolerance 0–8；只有一个候选仓时即迭代 1 单仓行为；deductForReship 也走规则链（契约注释写“默认仓”，单仓时一致）；批量模拟重放过去 N 天（≤ 90，最多 500 条）选仓日志中的订单（收货邮编 + 主商品数量）并按当前库存计算拆单率与平均分区 | 设计只列规则与顺序，未定义规则组合、平手、赠品另选与模拟样本的细节 | 库存“选仓（订单寻源）”“实现与配置” | 待回写 |
| 46 | 改派细化 | 部分改派：原分配的 released_quantity 记转出数量（LOCKED 行的 deduct / unlock 改按 quantity − released − shipped，迭代 1 行为不变）；全部转出置 REALLOCATED（已有出库则 SHIPPED）；目标仓已有同一订单行的分配（如改派回原仓）时累加数量并复用该行；目标仓无行或可分配量不足抛 StockShortageException；记 sourcing_log（biz_no = requestId，result.type = REALLOCATE）；流水 operator = staff:{id}；AllocationView.quantity 对 LOCKED 行返回未转出数量 | order_allocation 唯一键 (order_no, item_id, warehouse_id, source_biz_no) 不允许同一行在同仓有两条分配 | 库存“分配结果与后续” | 待回写 |
| 47 | 运费模板细化 | freight_template 增加 delivery_by（#15 决定）与 operator_id；规则匹配：同一服务级别按 priority 先找包含收货州的 STATE 规则，再用 ALL 兜底；同一 query 内各行按 offer 指定模板分组计费后相加（模板停用、不属于该卖家或配送方时改用默认模板）；没有可用模板 deliverable = false（FUL_NO_FREIGHT_TEMPLATE 文案）；每个用到的服务级别须恰有一条 ALL 规则；默认模板不能取消默认或停用（先另设默认），每个卖家 + 配送方的第一个模板自动为默认；续重按单位向上取整；重量缺失按 0；FreightTemplateDto 追加 deliveryBy（保留旧构造器，默认 PLATFORM）；模板保存没有幂等键（DTO 无 requestId）。任务所列“金额阶梯 / 包邮门槛”按设计属于营销（运费模板只算基础运费，charge_mode 只有 FIXED / BY_WEIGHT / BY_QUANTITY），未加入。迁移为 seller 1 预置平台配送默认模板（按重量，首 16 oz $5.99、续 16 oz $1.00；AK / HI / PR $12.99 + $2.00；军邮与 GU / VI 不配送；加急 $14.99 + $2.00），金额为示例 | 设计未定义多模板汇总、停用后的计价与默认模板约束 | 履约“表结构”“服务接口” | 待确认：预置运费金额 |
| 48 | 权限点与菜单 | 新增权限点 inventory:warehouse（仓库与选仓规则，#6、#7；读接口也对 inventory:adjust 开放）与 fulfillment:setting（物流与发货设置，#8 运费模板）；admin-web 新增“库存与仓储”分组（仓库管理、选仓规则），运费模板挂在“交易”分组（设计分组名“订单与发货”） | 设计权限点目录未列这两页；本切片只能写 inventory / fulfillment 的迁移，预置角色的授予需 user 迁移 | 用户“权限点目录”；管理后台菜单 | 待合并处理：user 迁移给“自营运营”“仓库”授予 inventory:warehouse，“仓库”授予 fulfillment:setting |
| 49 | 预计送达细化 | 发货日 = 起算日（仓库当地时间截单前为当天，否则次日；遇非工作日顺延）+ handling_days 个工作日；在途按工作日；工作日排除周末与 carrier_holiday（迁移预置 2026–2027 美国联邦假日，承运商 *）；transit_time 预置承运商公布时效（STANDARD / EXPEDITED × zone 1–9），缺分区用 zone 9 行；多仓时 shipBy / earliest / latest 各取最晚，beforeCutoff 为全部仓都赶上截单；时区非法回退 America/Los_Angeles | 设计“当天起算，否则顺延一天；再加 handling_days，跳过非工作日” | 履约“交互校验补充：预计送达” | 待回写 |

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
