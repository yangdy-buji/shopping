# promotion — 营销

> 迭代 3 切片 2：满减、商品券、运费券、满额包邮与优惠码真实规则（买赠推后）。规格以设计文档为准：`docs/design/01-总纲/`。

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
- `PromotionQueryApi`（搜索）：`tagsByOffers`、`qualifyingScope`（#760）
- 规则 record：`ScopeRule`、`Tier`、`ThresholdRules`、`FreeShippingRule`、`GiftRule`、`GiftOption`、`CouponValidity`、`AudienceRule`；枚举 `PromotionType`、`PromotionStatus`、`Distribution`、`CouponSource`、`CouponStatus`、`ValidityType`、`GiftTrigger`、`CouponTab`、`TemplateStatus`、`CodeKind`
- `PromotionError` 追加 10 个码（PROMO_PROMOTION_NOT_FOUND、PROMO_TEMPLATE_EXHAUSTED、PROMO_BUDGET_REQUIRED、PROMO_RULE_INVALID 等）
- 事件（shop-events `events.promotion`）：`PromotionChanged`、`CouponIssued`、`CouponExpiring`、`BudgetAlert`、`GiftQuotaExhausted`、`CouponReturned`
- 订阅：OrderPaid、OrderClosed、AftersaleRefunded；新客判定依赖 user.api `CustomerLifecycleApi`（切片 2 在用户模块最小实现，取不到按非新客，变更 #29、#67）
- 切片 2 追加（default，变更 #70）：`PromotionAdminApi.listCodes` / `listBatchCodes` / `listCoupons` 与 `PromoCodeView`

## 实现（迭代 3 切片 2；`docs/design-changes/iteration-3.md` #60–#76，迭代 2 的 #56、#57 演进）
- 规则引擎 `domain.QuoteEngine`（纯函数）：30 满减（按卖家取命中最高一档、优惠最大者，Allocator 按 ITEM_PRICE 分摊）→ 40 商品券（门槛与百分比按满减后金额，按“ITEM_PRICE − 已分摊满减”分摊；“不与满减同享”的券与满减比较取优）→ 55 运费优惠（同卖家满包邮与运费券二选一取优，按分组运费分摊）；一单 1 张商品券 + 1 张运费券；自动选优平局规则固定（增益 → validTo → 已领 → id）；DISPLAY 只算满减与券预估（含可领未领模板），CART 不算运费优惠；`promotionVersionDigest` 只由命中活动 / 模板的 id + version 决定。范围匹配 `domain.ScopeMatcher`（排除优先，包含取并集，父类目经商品 getProductsForIndex 补路径与品牌）
- `application.PromotionCalcService`（PromotionCalcApi）：quote 装载生效活动（ACTIVE 且在起止内，读时判定）、买家券、优惠码候选（`PromoCodeService`）；lock 先查父单头（LOCKED / USED 重放直接返回，墓碑未过期 PROMO_ORDER_ABORTED）→ 重算比对 expectedDiscount（PROMO_QUOTE_CHANGED）→ INSERT IGNORE 父单头 → 逐项写 promotion_usage 并条件更新预算（`BudgetLedger`）、券 AVAILABLE → LOCKED、优惠码兑换并生成绑定券、新客名额，任一失败 PROMO_LOCK_FAILED（随交易事务回滚）；markUsed / release 逆向迁移券、预算、优惠码、新客名额；checkIdentityOnPay 按支付方式身份复核每人限领与新客名额；onRefund 按售后单号幂等累加已退分摊，整父单 GOODS 行退完时按模板返还券并发 CouponReturned
- `application.PromotionOrderListener`：OrderPaid（markUsed + 记有占用父单的订单行）、未付 OrderClosed（release）、AftersaleRefunded（自行判定是否整单退完 → onRefund）
- `application.BuyerCouponService`（BuyerCouponApi + PromotionQueryApi）：可领券（领券中心 / 商品页按范围过滤）、领取（requestId 幂等、每人限领按账号与设备 `coupon_claim_identity`、总量条件扣减）、兑换优惠码（立即生成可用券）、我的券三个页签、活动标签
- `application.PromotionAdminService`（PromotionAdminApi）：活动与券模板 CRUD（requestId 入口幂等、带资须设预算、状态迁移条件更新、视图按时间展示 SCHEDULED / ENDED）、发券批次（名单异步 / 单张同步，`IssueBatchRunner`）、赔付券（默认模板 id = 1，幂等键 COMP:{赔付单号}）、优惠码（通用码 / 一次性码批量去易混字符）、作废、统计
- 定时任务（worker）：`CouponExpiryJob`（promotion.coupon-expiry，每小时置过期 + 3 天内到期提醒 CouponExpiring）、`IssueBatchJob`（promotion.issue-batches，每分钟执行待发批次）
- 事件：PromotionChanged（运营改状态、预算用尽暂停）、CouponIssued（领取、发放、兑换、赔付；提交订单时兑换的码券不发）、CouponExpiring、BudgetAlert（80% / 100%）、CouponReturned；GiftQuotaExhausted 随买赠
- 测试：`domain/QuoteEngineTest`（叠加与互斥用例库、专题示例分摊尾差、运费优惠）、`application/PromotionApplicationTest`（规则校验、预算告警、到期任务、发券批次、降级）、`application/PromotionOrderListenerTest`（整单退完判定与分摊冲回）；集成见 app `PromotionIntegrationTest` 与 `TradeChainIntegrationTest#thresholdPromotionAndCouponOrderAmountsMatchDetailsAndCouponIsUsed`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、product（getProductsForIndex 补类目路径与品牌、batchGetOfferSnapshot）、user（RiskApi.identityKeys / verifyChallenge、CustomerLifecycleApi）。另依赖纯 Java 库 shop-pricing-core（Allocator）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: promotion）：promotion_order_lock（迭代 2）；迭代 3：promotion、coupon_template、coupon、coupon_claim_identity、new_buyer_quota、promo_code、promotion_usage、coupon_issue_batch、promotion_order_item、promotion_refund（V202612084201）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）

## 全面 review（2026-11-02，分支 refactor/review-reverse）
- 拆分：`PromotionAdminService` 保留活动与券模板 CRUD 并作 PromotionAdminApi 门面（事务边界在门面），发券 / 赔付券 / 作废 / 券列表在 `CouponDistributionAdmin`，优惠码在 `PromoCodeAdmin`，统计在 `PromotionStats`；活动与券模板的保存前校验在 `PromotionRules`（纯函数，review 跟进 D）；规则引擎计算顺序 55（运费优惠）在 `domain.ShippingPromoStage`，`QuoteEngine.quote()` 的满减 / 商品券分摊提为 `applyThreshold` / `applyGoodsCoupon`
- 枚举：`domain.BudgetRef`（枚举名即 BudgetAlert.refType）、`domain.UsageStatus`、`domain.OrderLockStatus`；券状态用 api `CouponStatus`
- 缺陷修复：`CouponIssuer` 写券撞唯一键时冲回模板发放量（领券 / 赔付券 / 批次并发撞键后被捕获回查，此前 issued_count 多计）；回归 `application/CouponIssuerTest`
- DISPLAY 试算中新客判定一次计算只查一次

## 提示文案 I18N 第二阶段 · 交易（2026-11-03，变更 iteration-4 #292）
- `PromotionCalcApi.PromoCodeOutcome` 追加 `reason`（APPLIED / INVALID / CHALLENGE_REQUIRED / FULLY_REDEEMED / EXPIRED / NEW_CUSTOMERS_ONLY / ALREADY_USED）、`messageKey`、`args`；`PromoCodeOutcome.of(...)` 填英文兜底；`PromoCodeService.problem` 返回 `Problem(reason, MessageText)`；兑换优惠码失败的 PROMO_CODE_INVALID 带该 key。测试 `application/PromoCodeOutcomeTextTest`

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #385）
- 上传文件发券：`IssueTarget.UploadedFile(fileKey)` 由 `CouponDistributionAdmin` 经 `ObjectStorage.get` 读回名单 CSV（前缀 `PromotionAdminApi.ISSUE_FILE_PREFIX`，≤ `ISSUE_FILE_MAX_BYTES` 1 MB），`domain/BuyerIdCsv` 解析（首列买家 id、表头、去重、坏行行号），之后与名单批次相同（target_type = FILE）；错误 key `PROMO_RULE_INVALID.audienceFileMissing` / `.audienceFileLine`
- 人群发券（Segment）仍拒绝，二期随人群服务
- 测试：`domain/BuyerIdCsvTest`、`application/PromotionAdminMessagesTest`

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #331）
- `PromotionCalcApi.Nudge` 追加 `sellerId`、`messageKey`、`args`（5 参构造器保留）与 `Nudge.keyed` / `message()`；`QuoteEngine.thresholdNudge` 与 `ShippingPromoStage` 改用 key `promo.nudge.ORDER_PROMO` / `promo.nudge.SHIPPING_PROMO`（去掉英文字面量，英文逐字不变）；测试 `QuoteEngineTest` 追加断言

## 用户决定落地 · 切片 D（2026-11-03，赔付券部分退款补发，检查表 D5，变更 iteration-4 #402）
- `PromotionCalcService.onRefund`：本次退款拆回的赔付券（usage 或模板 purpose = COMPENSATION）金额 > 0 且原券不返还时，用原券模板补发等额赔付券（`CouponIssuer`，来源 COMPENSATION，批次 `REISSUE:{售后单号}:{原券 id}`，有效期沿用原券天数，取不到 365 天）；整单退完且模板 returnOnRefund、此前未部分退过 → 照旧返还原券、不补发；此前已部分退过（已补发）→ 整单退完时补发本次部分、不返还原券；整单退完但模板不返还 → 补发
- 补发不记账（结算退款凭证已贷回负债），营销券不补发
- 测试 `application/PromotionCalcServiceTest#compensationCouponIsReissuedForTheRefundedPortion`、app `PromotionIntegrationTest#compensationCouponPartialRefundReissuesAnEqualCoupon`

## 用户决定落地 · 切片 D2（2026-11-03，补发券通知，变更 iteration-4 #407）
- 赔付券退款补发的 `CouponIssued` 带 `reason = REFUND_REISSUE` 与 `refNo = 售后单号`（`CouponIssuer.Spec` 追加 reason、refNo，保留 12 参构造器）；通知据此发退款场景专用模板，其他发券不变

## VS Mall 改版 · 全店满额包邮查询（2026-11-10，变更 iteration-5 #625）
- api `StorePromotionApi.storeFreeShipping(sellerId)` → `Optional<StoreFreeShippingView>`（promotionId、threshold、shippingMethods、includeSalePrice）；调用方 web-buyer `/site/free-shipping`
- 实现 `application.StoreFreeShippingService`：`PromotionCatalog.active`（与计价同一生效判定）中 FREE_SHIPPING、范围不限（不圈品、无排除、履约类型不限或含 PHYSICAL）、预算未用完的，取门槛最低（平局优先级高、id 小）；按卖家缓存 60 秒
- 测试 `application/StoreFreeShippingServiceTest`

## 结算与浏览体验 C1（变更 iteration-5 #730–#731）
- 凑单提示：满减（`QuoteEngine.thresholdNudge`）与包邮（`ShippingPromoStage`）在活动没有参与行时不提示；满减文案 key 改为 `promo.nudge.ORDER_PROMO_QUALIFYING`（“Add $X of qualifying items to save $Y”），旧 key 保留给缓存中的旧报价

## 活动商品链接（变更 iteration-5 #760）
- `PromotionQueryApi.qualifyingScope(promotionId)` → `QualifyingScopeView`（BuyerCouponService）：`PromotionCatalog.activeRow` 与计价同一生效判定（`effective`），未生效为空；label 用 `tagText`（不露运营活动名）；offerIds / excludeOfferIds 经 batchGetOfferSnapshot 换算成产品。调用方：搜索按活动筛选
- Nudge 的 promotionId 一直都有；买家站据此链接 `/search?promotion={id}`。测试 `application/QualifyingScopeTest`、`domain/QuoteEngineTest`

## 平台 SPI 计划 A9（变更 platform-spi #71、#73、#74）
- `PromotionCalcApi.RefundNotice` 末尾加 `bizCode`（触发退款的售后单所属子单的身份，`PromotionOrderListener` 取 `AftersaleRefunded.bizCode`）；CouponReturned 取它（子单身份，不是父单公共祖先）
- BudgetAlert、GiftQuotaExhausted、PromotionChanged、CouponExpiring 与订单无关，CouponIssued 按券不按订单（#74），都传 `BizCoded.NONE`

## 中国站 C4-1b 活动详情与按站点的标签文案（变更 cn-#41，设计 §5.11 第 4 条）
- `BuyerCouponApi.promotionDetail(id)`（default 方法）→ `PromotionDetailView`：只给 `PromotionCatalog.effectiveAnyType` 查到的当前生效活动；阶梯按门槛升序，适用范围的 offerIds 换成产品，赠品带件数与退货说明
- web-buyer `GET /api/buyer/v1/promotions/{promotionId}`（`@PublicEndpoint`，tag buyer-coupon）：查不到 404 `PROMO_PROMOTION_NOT_FOUND`；`qualifyingItemsPath` = `/search?promotion={id}`
- `tagText` / `giftText` 按站点：中国站 “满¥X减¥Y”（多档用“，”连接）、“满¥X包邮” / “包邮”；美国站英文不变；金额符号按币种（USD $、CNY ¥）
- 测试：`QualifyingScopeTest`（阶梯排序、范围映射、赠品文案）、`CnSiteIntegrationTest#promotionDetailIsPublicAndLabelledInChinese`
- 小程序对接（C5-3，cn-#56）：`BuyerCouponApi.couponDetail(buyerId, couponId)` → `CouponDetailView(coupon, scope)`（只给本人的券，`scopeSummary` 与活动详情共用）；`PromotionQueryApi.couponQualifyingScope(templateId)`：草稿或不存在为空，已暂停 / 已结束仍给范围（已发出的券照常可用）；返回的 `QualifyingScopeView.type` 为 null、label 为券名。
- 券适用范围摘要 `BuyerCouponService.scopeText` 按站点语言（cn-#57）：中国站“全场通用 / 全场通用（部分商品除外）/ 指定商品可用”，美国站不变；测试 `PromotionApplicationTest`

## 平台券用于所有商家（变更 iteration-5 #1067）
- `coupon_template.cross_seller`；`CouponCandidate.crossSeller`。`QuoteEngine` 里 `CouponEval.dropsPromoOf` 是这张券会使满减失效的商家集合
- `QualifyingScopeView.ALL_SELLERS = 0`：搜索侧 sellerId 为 0 时不加商家条件（`ItemSearchRequests`、`PromotionScopeFilter`）
- 规则校验在 `PromotionRules.validateTemplate`：须 bearer = PLATFORM，不能是 SHIPPING_OFF
