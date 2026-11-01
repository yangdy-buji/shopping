# trade — 交易（含计价）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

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
- `BuyerOrderApi`（web-buyer）：`list`、`detail`、`cancel`（迭代 2 仅待支付，先 tryClose）、`checkPayable`（签发 PayableToken）
- `SellerOrderApi`（web-admin，sellerId = 1）：`list`、`detail`；`OpsOrderApi`（web-admin）：`search`、`detail`、`logs`
- `PriceCalcApi`（web-buyer）：`display`（详情页预估到手价）、`cart`
- `PurchaseLimitApi`（web-admin / web-buyer）：`save`、`list`、`getLimitView`
- `OrderActionPolicy`（`evaluate` / `check`，唯一的可执行操作判定）、`OrderActionCalculator`、`OrderActionCodes`
- 共享视图与枚举：`OrderStatus`（canTransitTo）、`ReceiverSnapshot`（toString 掩码）、`LineView`、`OrderDetailView`、`SellerOrderRowView`、`PriceBreakdownView`（含 regulatoryFee）、`ActionView`、`ActionPermission`、`SaleAttr`；`OrderTrigger`、`CloseReason`、`CompleteType`、`OrderRefundStatus`、`OrderSource`、`OrderType`、`AftersaleSummary`、`ServiceMode`、`OperatorType`、`Viewer`、`BuyerOrderTab`、`CheckoutSource`、`CouponMode`、`LimitScope`、`LimitWindow`、`CountDimension`
- `TradeError`（TRADE_ 与 CHECKOUT_）
- 事件（shop-events `events.trade`）：`OrderCreated`、`OrderPaid`（子单金额明细带 bearer / purpose，另带行与金额汇总供通知邮件）、`OrderClosed`（带行）、`PaidAfterClosed`、`SubmitAborted`、`CartItemAdded`、`CartItemRemoved`；共用 `OrderLineBrief`
- 订阅（迭代 2）：`PaySucceeded`（校验金额 → WAIT_SHIP、同事务库存 deduct、税务 commit、发 OrderPaid；父单已关闭发 PaidAfterClosed）、`RefundSucceeded`（PAID_AFTER_CLOSED 记退款账本）、自身 `OrderCreated`（删除购物车行）
- 定时任务（迭代 2）：超时关单（每分钟扫 parent_order.idx_unpaid_deadline + 读时判定，关单前 tryClose）、税务补算（tax_estimated）、待付款与限购计数校正
- 后续：TradeInternalApi（售后用 getOrderForAftersale / getRefundable、自动完成 hold，迭代 3）、付款后取消与改地址、收据、SubscriptionApi（二期）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、product（batchGetOfferSnapshot、getEffectivePrices）、inventory（previewSourcing / sourceAndLock / unlock / deduct / batchGetStock）、promotion（quote / lock / dropGift / checkIdentityOnPay）、fulfillment（calculateFreight / estimateDelivery）、payment（startPayment / preparePaymentMethod / confirmPayment / tryClose / refund）、user（addressForOrder；风控 RiskApi 尚未提供，见变更 #28）、channel-tax（TaxProvider，ArchUnit 规定只有 trade 能调）。另依赖纯 Java 库 shop-pricing-core（非 Modulith 模块）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: trade）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
