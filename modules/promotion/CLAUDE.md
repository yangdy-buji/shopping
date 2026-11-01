# promotion — 营销

> 迭代 2 切片 2：空实现与优惠码 SPI 桩；真实规则随迭代 3。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
营销。详见设计分页：10-营销与优惠；专题 13-赠品。

## 包结构
- `com.yuanyuan.promotion.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.promotion` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.promotion.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
迭代 2 切片 0 契约。设计：10-营销与优惠“与交易的协作”“服务接口（Java）”；专题 04-价格与金额一致性 §4.4；一期实施计划迭代 2“营销只接空实现与优惠码 SPI 桩”。
- `PromotionCalcApi`（调用方：交易计价流水线与提交订单）：`quote`（无副作用，按 QuoteMode 裁剪）、`lock`（幂等键父单号，PROMO_QUOTE_CHANGED / PROMO_ORDER_ABORTED）、`dropGift`、`checkIdentityOnPay`、`markUsed`、`release`、`getUsage`
  - 迭代 2 由空实现提供：quote 不命中活动、券候选为空；优惠码桩返回 valid = false；lock 只登记占用（幂等、可释放）
- 枚举：`QuoteMode`、`LineType`、`PromoKind`、`Bearer`、`CouponPurpose`、`CouponType`、`UnusableReason`、`GiftUnavailableReason`（设计在 domain，api DTO 引用故放 api）
- `PromotionError`（PROMO_）
- 订阅：交易 `OrderPaid`（锁定 → 已使用）、`OrderClosed`（仅未付关单释放），`application.PromotionOrderListener`，按 eventId 去重

迭代 3 切片 0 契约追加（实现随切片 2）。设计：10-营销与优惠“服务接口（Java）”“领域模型（Java）”“领域事件（Java）”“退款规则”；`docs/design-changes/iteration-3.md` #27–#29、#32。
- `PromotionCalcApi` 追加（default）：`checkGiftReturn(GiftReturnQuery)`（售后退赠试算）、`onRefund(RefundNotice)`（整单全额退款返还券，正常由 AftersaleRefunded 驱动）；行级分摊仍是 `LineAllocation`（部分退款按交易明细与 RefundCalculator.split，不另设查询）
- `BuyerCouponApi`（web-buyer）：`listClaimable`、`claim`、`redeemCode`、`myCoupons`、`promotionTags`
- `PromotionAdminApi`（web-admin 营销中心；客服调赔付券）：活动 `savePromotion` / `changePromotionStatus` / `getPromotion` / `listPromotions`；券模板（含运费券 SHIPPING_OFF）`saveTemplate` / `changeTemplateStatus` / `getTemplate` / `listTemplates`；`issue` / `getIssueBatch`；`issueCompensationCoupon`；优惠码 `generateCodes` / `disableCode`；`voidCoupon`；`stats`
- `PromotionQueryApi`（搜索）：`tagsByOffers`
- 规则 record：`ScopeRule`、`Tier`、`ThresholdRules`、`FreeShippingRule`、`GiftRule`、`GiftOption`、`CouponValidity`、`AudienceRule`；枚举 `PromotionType`、`PromotionStatus`、`Distribution`、`CouponSource`、`CouponStatus`、`ValidityType`、`GiftTrigger`、`CouponTab`、`TemplateStatus`、`CodeKind`
- `PromotionError` 追加 10 个码（PROMO_PROMOTION_NOT_FOUND、PROMO_TEMPLATE_EXHAUSTED、PROMO_BUDGET_REQUIRED、PROMO_RULE_INVALID 等）
- 事件（shop-events `events.promotion`）：`PromotionChanged`、`CouponIssued`、`CouponExpiring`、`BudgetAlert`、`GiftQuotaExhausted`、`CouponReturned`
- 订阅（设计）：OrderPaid、OrderClosed、AftersaleRefunded；新客判定依赖 user.api `CustomerLifecycleApi`（实现归属待定，缺省按非新客，变更 #29）

## 实现（迭代 2 切片 2；`docs/design-changes/iteration-2.md` #56、#57）
- `application.NoopPromotionCalcService`：quote 无优惠（promotionVersionDigest 固定 noop-v1）；lock 按父单号 INSERT IGNORE 登记 LOCKED，expectedDiscount ≠ 0 抛 PROMO_QUOTE_CHANGED，墓碑未过期抛 PROMO_ORDER_ABORTED；markUsed 条件更新 LOCKED → USED；release 未锁定也写 RELEASED + 墓碑（7 天，读时判定）；getUsage NONE / LOCKED / USED / RELEASED
- 优惠码扩展点 `domain.PromoCodeValidator`（模块内部），桩 `application.UnsupportedPromoCodeValidator` 一律无效
- 测试：`NoopPromotionCalcServiceTest`；集成见 app `TaxPromotionIntegrationTest`
- 后续（迭代 3 切片 2）：按上述契约实现真实满减 / 券 / 包邮 / 优惠码规则

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、product、user。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: promotion）：promotion_order_lock（迭代 2）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
