# web-buyer — 买家接口 /api/buyer/v1

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
买家接口 /api/buyer/v1。详见设计分页：16-工程与规范/02-API 与鉴权规范；02-角色与交互/01-买家端。

## 包结构
- `com.yuanyuan.web.buyer.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.web.buyer` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.web.buyer.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `/api/buyer/v1/auth`：`otp/send`、`otp/verify`、`session`、`logout`、`logout-all`、`sessions`（列表 / 远程登出）、`sessions/revoke?token=`（“不是我”）、`providers`、`{google|apple}/authorize`、`{provider}/callback`、`social/bind`
- `/api/buyer/v1/addresses`：列表、新增、编辑（version）、删除、`verify`
- `/api/buyer/v1/catalog` 切片 U2 追加：`search/suggest`、`search/hot`（public 60 秒）、`search/click`（匿名计数，no-store）、`sitemaps/{name}`（名字白名单）；`search` 响应追加 `degraded`
- `/api/buyer/v1/catalog`（公开，`catalog/CatalogController`）：`home`（首页楼层，Cache-Control public 60 秒）、`categories`（前台类目树，public 60 秒）、`search`（搜索与类目列表，`attr=attrId:valueId` 可重复，`fulfillmentType` 取商品模块的 PHYSICAL / VOUCHER / CREDENTIAL，`page × size ≤ 1000`，no-store；索引数据来自商品、价格、库存的真实实现，见 search 模块）；这些 GET 不下发 XSRF Cookie，可缓存响应不带 Set-Cookie
- 会话：滑动 30 天 / 绝对 90 天，Cookie `SHOP_SID`；登录时轮换会话 id；设备 Cookie `SHOP_DID`
- OIDC（`auth/OidcClient`）：授权码 + PKCE，在这里换码并校验 id_token（签名、iss、aud、exp、nonce），只把校验后的身份交给 user；客户端 id 为空的提供方不启用
- `/api/buyer/v1/product-families/{familyId}?v=`（`product/ProductPageController`，`@PublicEndpoint`，游客可用）：商品详情 = 产品 + 在售 offers（商品）+ 有效价（PriceQueryApi，按请求时刻；含划线价与类型、限时价截止）+ 可售（StockQueryApi，只有实物看库存）+ 店铺名（MerchantApi）+ 同款变体与维度。v 为空或不属于该款时取默认变体。状态码：ACTIVE / RETIRED / 全部下架 200（availability = IN_STOCK / DISCONTINUED / OUT_OF_STOCK），BLOCKED 410（PRODUCT_GONE），不存在 404。隐藏价格（OfferBrief.priceHidden）不输出 price
- `/api/buyer/v1/product-families/{familyId}/route?v=`：路由判定（slug、变体参数是否有效、状态），不取价格与库存；buyer-web 的 proxy 据此 301 / 410 / 404
- 详情与路由判定都是 `Cache-Control: no-cache`，不做任何结果缓存：运营改价、上下架下一次请求即生效（设计变更 #90）
- 组装在 `product/ProductPageAssembler`；能力位（隐藏价格、不可加购）由商品模块判定后给出，这里不读 cap_flags 位图
- id 一律以字符串返回（雪花 id 超出 JavaScript 安全整数）
- 交易（迭代 2 切片 4，`trade/` 与 `page/`，变更 iteration-2 #89）：`/cart`（游客可用，令牌 HttpOnly Cookie `SHOP_CART` 30 天；登录后首次访问购物车 / 结算接口惰性合并并清除 Cookie）、`/cart/items`、`/cart/actions`、`/cart/count`、`/cart/lines/{lineKey}/spec-options`、`/purchase-limits`；需登录：`/checkout/sessions`（创建）、`/checkout/sessions/{sid}`、`/{sid}/actions`、`/{sid}/submit`、`/checkout/submit-results/{token}`、`/orders`、`/orders/{orderNo}`、`/orders/{orderNo}/cancel`、`/orders/parents/{parent}/pay`（Idempotency-Key）、`/orders/parents/{parent}/payment-result`；迭代 3 切片 4：`/orders/{orderNo}/cancel` 扩展到付款后（冷静期内一键取消、之后申请取消），`/orders/parents/{parent}/address-change/preview?addressId=` 与 `/address-change`（Idempotency-Key，带 expectedVersion）。购物车与结算返回组件树 `PageView`（`CartPageAssembler` / `CheckoutPageAssembler` + 各 `ComponentProvider`，店铺名经 MerchantApi 补）；操作 JSON 由 `trade/TradeRequests` 按 type 映射为 CartAction / CheckoutAction；版本冲突与价格变化的 details.latest 转为组件树（`TradeWeb.withPage`）；payableToken 不下发浏览器
- 迭代 2 切片 0 契约：`page/PageView`（组件树：Component、ComponentAction、ParamSpec、Hierarchy、PageMessage）与 `page/ComponentProvider`（专题“结算页与购物车组件化协议”§5.2）；切片 4 实现 CheckoutPageAssembler / CartPageAssembler 与 /checkout/sessions、/cart 路由，CartAction / CheckoutAction 的 JSON 多态（判别字段 type = 各子类型 `type()`）在这里映射
- 物流（迭代 3 切片 1，`trade/TrackingController`）：`/orders/{orderNo}/tracking`（子单逐包裹轨迹，揽收前是否展示运单号按发货设置）、`/orders/{orderNo}/delay-notices`、`/orders/{orderNo}/delay-notices/respond`（FTC 延迟通知同意等待 / 取消，CONSENT / CANCEL）

- 售后（迭代 3 切片 3，`aftersale/AftersaleController`，响应 record 以 Afs 前缀命名）：`/aftersales/eligibility?orderNo=&itemId=`、`POST /aftersales`（申请）、`/aftersales/not-received`、`GET /aftersales`、`/aftersales/{no}`、`/{no}/cancel`、`/{no}/modify`、`/{no}/return-shipment`、`/{no}/return-label`、`/{no}/escalate`、`/aftersales/evidence-uploads`（预签名 PUT）；幂等键 Idempotency-Key 或请求体 requestId；付款后取消仍走 `/orders/{orderNo}/cancel`
- 营销（迭代 3 切片 2，`promotion/CouponController`）：`/coupons/claimable?offerId=`（游客可看）、`/coupons/claim`、`/coupons/redeem`（requestId 或 Idempotency-Key）、`/coupons?tab=`、`/promotions/tags?offerIds=`；结算页组件树增加 `coupon` 组件（`CheckoutPageAssembler.Coupon`：候选、选券模式、APPLY_COUPON / REMOVE_COUPON / SET_COUPON_MODE）

- 客服（迭代 3 切片 5，`cs/CaseController`，均需登录）：`/cs/cases`（POST 站内咨询 / GET 我的服务单）、`/cs/cases/{caseNo}`（只含对买家可见的记录，不暴露处理人）、`/cs/cases/{caseNo}/replies`、`/withdraw`、`/rating`、`/cs/compensations`、`/cs/compensations/{no}/switch-to-manual`、`/cs/contact-token`（买家令牌，#127）；写接口 requestId 或 Idempotency-Key。发起投诉见下文迭代 5 切片 5D
- 迭代 4 切片 4（`site/`，变更 iteration-4 #80–#84）：`GET /site/settings`（`SiteSettingsController`，公开，public 60 秒，不下发 XSRF Cookie）返回法律页面开关 `site.legal-pages`（迁移 V202612217201 起默认打开，变更 #140）、GA4 衡量 ID（sys_config `web.ga4.measurement-id`，格式不合法为 null）与法律页面主体信息 `legalEntityName` / `legalContactEmail` / `legalAddress`（sys_config `site.legal.entity-name` / `contact-email` / `address`，空、超过 200 字符或邮箱格式不合法为 null，变更 #141）；`/privacy/consents`（POST，游客可用；Sec-GPC: 1 时广告与出售共享强制 DENIED、来源 GPC；登录买家同时写账号并合并访客状态）、`/privacy/requests`（POST 游客只能 OPT_OUT_SALE、requestId 幂等；GET 我的请求，@BuyerOnly）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、user、merchant、product、inventory、search、listing、trade、promotion、payment、aftersale、fulfillment、cs、settlement、notification、report。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 测试
- 单测：`OidcClientTest`、`CspReportControllerTest`、`promotion/CouponControllerTest`、`ProductPageAssemblerTest`（价格、划线、限时价、隐藏价格、可售口径、410、no-cache）、`trade/OrderControllerTest`（支付结果页按父单取子单）
- 集成：app 的 `ProductChainIntegrationTest#buyerDetailReflectsPriceStockAndStatusImmediately`（真实 HTTP，不用替身）；交易接口见 app 的 `TradeFlowIntegrationTest`（游客购物车与合并、结算组件树、提交与幂等、订单只能看自己的）

## 归属的表
登记在 `db/table-owners.yml`（module: web-buyer）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不编排资金链路（由交易模块 CheckoutApplicationService 完成）；不另写一套可执行操作判定，原样透传各领域 ActionPolicy

## 迭代 4 切片 2（安全自查）
- 售后凭证文件键只接受本接口为当前买家签发的格式（`AftersaleController.evidenceKeys`，最多 9 个；S-03，测试 `aftersale/EvidenceKeysTest`）
- 编辑地址缺省的 verified / isDefault 按 false（S-05）

## 迭代 4 上线前收尾 A
- 来源 IP：`getRemoteAddr()` 由 common `TrustedProxyFilter` 按可信代理解析（变更 iteration-4 #120）；售后时间线 evidenceUrls 为 10 分钟签名 GET（#121）

## 2026-11-02 全面 review（分支 refactor/review-edge）
- 缺陷修复：`/orders/parents/{parent}/payment-result` 曾只在买家订单第 1 页 50 条里找子单，改为按创建时间倒序翻页（同一父单子单相邻，找到后遇到其他父单即停，最多 20 页）
- 组件 id 前缀（line: / group: / shop: / shipping: / note:）只在 `page/PageSupport` 定义
- 风险（未改，需 trade 追加 api）：支付结果页的状态映射（notPayableReason → SUCCEEDED / CLOSED / FAILED / PROCESSING）写在接口层；子单详情逐个 detail 调用（N+1），宜由 BuyerOrderApi 提供按父单查询

## review 跟进 D（2026-11-02，变更 iteration-4 #204）
- 注册（验证码、社交登录）的条款版本改读 sys_config `site.legal.terms-version`（`LegalVersions`）；`shop.legal.terms-version` / `TERMS_VERSION` 已移除、不再生效。买家列表 size 仍在接口层限 50

## 提示文案 I18N（变更 iteration-4 #231、#233）
- `PageContext.locale` 取请求 Locale（`ShopMessages.currentLocale()`，Accept-Language 经 common 的 localeResolver）；`CheckoutPageAssembler.localized` 按该 Locale 解析计价警告（messages 与 submitBar.blockReason）
- `TradeWeb.withPage` 用 `BizException.withDetails` 改写 details，保留文案 key

## 提示文案 I18N 第二阶段 · Y 组（变更 iteration-4 #270）
- 入参校验文案改为 `MessageText.variant`；测试 `BuyerMessageTextTest`（反射调用各控制器的解析方法，英文逐字不变、key 正确）

## 提示文案 I18N 第二阶段 · 交易（变更 iteration-4 #294）
- `CheckoutPageAssembler.localized` 同时解析结算变化提示与优惠码结果（无警告时也解析）；`CartPageAssembler` 解析购物车调整提示；`OrderController.reason` 按 `ActionView.reasonKey` 解析可执行操作原因；`TradeWeb.withPage` 本地化 TRADE_SUBMIT_BLOCKED 的 details.reason 并去掉 reasonKey / reasonArgs。响应 DTO 不变
- 测试 `page/CheckoutWarningLocaleTest#changesAndPromoCodesAreResolvedWithThePageLocale`

## 一期收尾 · 切片 P（变更 iteration-4 #366）
- `/api/buyer/v1/payment-methods`（GET 列表、POST `{id}/default`、DELETE `{id}`，`account/PaymentMethodController`）
- 提交订单与重新支付的 paymentMethod 追加 `savedMethodId`（字符串）、`savePaymentMethod`（`TradeRequests.PaymentMethodRequest.toConfirmation`）

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #382）
- `POST /aftersales/{no}/redelivery`（`aftersale/RedeliveryController`）：退回发件人地址原因后选择改地址免费重发（addressId 取自本人地址簿，经 `BuyerApi.addressForOrder` 解析）或退款；Idempotency-Key 或请求体 requestId

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #331–#335）
- `trade/OfferEstimateController`（`@PublicEndpoint`，no-store）：`GET /offers/{offerId}/price-estimate`（PriceCalcApi.display，游客 60 秒缓存在交易侧；无有效价 204）、`GET /offers/{offerId}/delivery-estimate?zip=&quantity=`（5 位邮编，原因按 Locale）、`GET /offers/{offerId}/subtotal-estimate?quantity=`（PriceCalcApi.cart，购买区小计，iteration-5 #691）、`GET /offers/shipping-estimate?regionCode=&items=offerId:数量`（中国站按省试算运费与送达，PriceCalcApi.shippingPreview，cn-#99）；`site/SitePaymentMethodController`：`GET /site/payment-methods` 本发起端可用的支付方式（公开）
- 订单：`POST /orders/{orderNo}/rebuy`、`GET /orders/parents/{parent}/receipt`；创建结算会话支持 `source = REORDER` + `reorderNo`
- 购物车店铺分组 `promotionHints` 改为 `[{kind, text, shortfall}]`（`CartPageAssembler.hints` 按页面 Locale 解析）

## 一期收尾切片 U（变更 iteration-4 #300–#317）
- `/site/settings` 追加 challengeProvider、challengeSiteKey；`/auth/otp/send`、`/auth/otp/verify` 请求体追加 challengeToken
- `site/PublicRateLimiter`（公开写接口限频，429 + Retry-After）：`/privacy/consents`、`/privacy/requests`、`/cs/contact`
- `/privacy/requests`：DELETE 与注销同一前置判定（`account/ClosureGuard`）；`GET /privacy/requests/{no}/export`（`site/PrivacyExportAssembler`，各模块只读接口实时汇总）；列表项追加 downloadable
- `cs/GuestContactController`：`POST /cs/contact`（免登录，限频 + 人机验证）
- `account/InboxController`：`/inbox`、`/inbox/unread-count`、`/inbox/read`、`/inbox/read-all`
- `auth/AccountSecurityController`：`/auth/email-change/start | confirm-current | confirm-new | undo`（敏感操作 15 分钟内登录过；完成后当前会话换新 id）
- `account/AccountClosureController`：`GET /account/closure-check`、`POST /account/close`

## 一期收尾切片 F（变更 iteration-4 #398）
- 隐私导出 `site/PrivacyExportAssembler` 追加 `savedPaymentMethods`（经 SavedMethodApi：类型、品牌、尾号、有效期）

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #72）
- `aftersale/RecallController`：`/recalls`（`Notices`，@PublicEndpoint，no-cache：GET 会下发 XSRF Cookie）列表与 `/{recallNo}` 公告（不含发起人）；`/account/recalls`（`Mine`，@BuyerOnly）我的召回行与 `POST /account/recalls/claims`（requestId 或 Idempotency-Key；choice 须等于召回补救方式）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `trade/VirtualGoodsController`：`/vouchers?tab=`、`/vouchers/{no}`、`POST /vouchers/{no}/redeem-token`（no-store）、`/orders/{no}/vouchers`、`/orders/{no}/credentials`、`/credentials`、`POST /credentials/{no}/view`（带 verificationToken，no-store）
- `auth/StepUpController`：`/auth/step-up/start`、`/auth/step-up/verify`
- 售后：申请行 `uses`（服务券）、资格响应 `virtual`（`AfsVirtual`）；商品详情 Offer 追加 `virtualTerms`，凭证可售看凭证池（`ProductPageAssembler` 依赖 FulfillmentApi）

## 迭代 5 切片 5B 评价（变更 iteration-5 #51、#52）
- `review/ReviewController`：公开 `GET /product-families/{familyId}/reviews`（star、withMedia、productId、sort、page / size ≤ 50）、`/rating-summary`、`POST /reviews/invitations/opt-out-by-token`；登录 `/reviews/pending`、`/reviews/mine`、`POST /reviews`（昵称经 BuyerApi 取后交评价模块脱敏）、`/reviews/follow-ups`、`DELETE /reviews/{id}`、`/{id}/helpful`、`/{id}/report`、`/reviews/media-uploads`、`/reviews/invitations`、`/reviews/invitations/opt-out`
- 隐私导出 `site/PrivacyExportAssembler` 追加 `reviews`

## 迭代 5 切片 5E：PayPal（变更 iteration-5 #101、#102、#110、#111）
- `POST /api/buyer/v1/checkout/sessions/{sid}/paypal-order`（{submitToken}）、`POST /api/buyer/v1/orders/parents/{parent}/paypal-order`：建 PayPal 订单，返回 `PayPalOrderResponse`（orderId、approveUrl、amount）；之后照常 submit / pay，paymentMethod = {methodType: PAYPAL, confirmationRef: 订单号}
- `GET /api/buyer/v1/payment-methods/options?amount=`：收银台可用支付方式（渠道路由），PayPal 带 clientId 与 environment
- 售后详情 `AfsDetail.refundTo`（原路退回的支付方式，取订单 paymentMethodBrief）

## 迭代 5 切片 5D 投诉与举报（变更 iteration-5 #81、#86）
- `cs/CaseController`：`POST /cs/complaints`（@BuyerOnly，requestId 或 Idempotency-Key）、`POST /cs/complaints/evidence-uploads`（预签名 PUT，键 cs/complaint/{买家}/{uuid}.ext，照片或视频 ≤ 20MB）；服务单详情追加 complaint（裁决与理由，不含处置细节）
- `cs/ReportController`：`POST /cs/reports`（免登录；登录买家的举报记本人；`PublicRateLimiter.REPORT` 限频 + 人机验证）

## 迭代 6 切片 6C（变更 iteration-5 #172）
- `trade/DelayResponseController`（@PublicEndpoint，no-store）：`GET /delay-responses?token=`（只读）、`POST /delay-responses`（{token, response}）；`PublicRateLimiter.DELAY_LINK` 限频。响应无个人信息
- `/orders/{no}/delay-notices` 响应追加 canCancel、outcome

## 波次 1 遗留修复 W1F（变更 iteration-5 #185）
- 隐私导出 `site/PrivacyExportAssembler` 的 `supportRequests[].complaint`：投诉的对象、原因、正文、证据文件名（不放签名地址）、裁决与理由；测试 `site/PrivacyExportAssemblerTest`

## 迭代 6 切片 6B（变更 iteration-5 #152、#156、#157、#162）
- `account/NotificationPreferenceController`：`GET /account/notification-preferences`、`PUT /account/notification-preferences/{key}`（@BuyerOnly）；公开 `GET` / `POST /notifications/unsubscribe?token=`（POST 是 List-Unsubscribe-Post 目标，CsrfFilter 精确豁免）
- `review/ReviewController` 的邀评退出写统一偏好；隐私导出追加 notificationPreferences

## 迭代 6 切片 6A（变更 iteration-5 #137）
- `trade/OfferServicesController`（公开 `/offers/{id}/services?zip=`）、`trade/ServiceOrderController`（`/service-orders/{no}`、`/slots`、`/schedule`）；结算组件 services（`CheckoutPageAssembler.Services`）、购物车行 services、订单行 service；加购与立即购买请求追加 serviceOfferIds

## 波次 3 切片 U1（变更 iteration-5 #205–#211）
- `account/BuyerAssetController`（@BuyerOnly）：`/account/favorites`、`/account/recent-views`（含 `/merge`）、`/account/stock-alerts`、`/account/product-asset-state`；`account/ProductCardsController`（公开 `/catalog/product-cards?productIds=`，no-store）；卡片 `account/BuyerAssetCards` 直接读商品、价格、库存
- 隐私导出追加 favorites、recentlyViewed、stockAlerts

## 切片 U3（变更 iteration-5 #243）
- `site/HelpController`（@PublicEndpoint，public 60 秒，不下发 XSRF Cookie）：`GET /help/articles`、`/help/articles/{slug}`

## 功能收尾 E（变更 iteration-5 #410）
- `PageSupport.attrOptions`：购物车与结算行的 `attrOptions`（与商品页 attrChoices 同形）、`unresolvedAttrs`、`CHANGE_LINE_ATTRS`；页面组件 `frontend/buyer-web/src/components/trade/line-attr-editor.tsx`

## 最后一轮全量验证（变更 iteration-5 #432）
- 订单详情行 `LineResponse` 追加 `extAttrs`（买家可见的下单属性）；测试 `trade/OrderResponsesTest`

## 一期剩余功能 G（变更 iteration-5 #520、#526、#531、#544）
- `site/HelpController`：`GET /policies/{slug}`（PolicyPageResponse，public 60 秒，不下发 XSRF）
- `site/BuyerCacheRevalidator`：CmsPagePublished（已生效的）→ buyer-web `/api/internal/revalidate`（shop.buyer-web.internal-url / revalidate-secret，任一为空不调用；失败只计 shop_buyer_revalidate_total）
- `/site/settings` 追加 consentBannerEnabled、consentTitle、consentBody、consentTextVersion；结算页 shopGroup.promotionHints

## 验证修复（变更 iteration-5 #590）
- `site/BuyerCacheRevalidator` 的 JDK HttpClient 必须 `HTTP_1_1`：默认 HTTP_2 对明文 http 发 h2c 升级，buyer-web（Next.js）直接断连，失效从未成功。测试 `BuyerCacheRevalidatorTest#revalidateSucceedsAgainstServerThatDropsH2cUpgrade`（原始 socket 桩，带 Upgrade 即断连）。调明文内部服务的 JDK 客户端一律指定 HTTP_1_1；com.sun HttpServer 桩会忽略 Upgrade 头，测不出这个问题

## VS Mall 改版（变更 iteration-5 #625）
- `promotion/StoreFreeShippingController`：`GET /site/free-shipping`（@PublicEndpoint，public 60 秒，/site/ 下不下发 XSRF）→ `{active, threshold{amount,currency}, shippingMethods}`，经 promotion `StorePromotionApi`（一期卖家固定 1）；buyer-web 公告条、首页保障条、详情页据此显示包邮文案。测试 `promotion/StoreFreeShippingControllerTest`

## 买家封禁与资料（2026-11-11，变更 iteration-5 #701、#705）
- `auth/BuyerSessionRecheck`（WebMvcConfigurer + 拦截器，`/api/buyer/**`）：带买家会话的请求按会话节流复核账号状态（`AuthApi.refreshBuyerSession`；会话属性 `shop.buyerStatusCheckedAt`；间隔 `shop.auth.buyer-status-recheck` 默认 PT5M，0 = 每次）。账号不可登录时用户模块已吊销全部会话，这里作废本请求会话：@BuyerOnly 接口 401，游客可用接口按游客继续。显示名变化时重写会话主体（`SessionPrincipal.withDisplayName`）
- `GET /auth/session` 每次复核（不节流），返回最新显示名；封禁 / 注销 401
- `account/ProfileController`：`GET / PUT /api/buyer/v1/account/profile`（{nickname}；规则在用户模块；保存后重写当前会话显示名；avatarUrl 不传不变、null 或空串清空，cn-#160；不收手机号）；`account/AvatarUploadController`：`POST /account/avatar-uploads` 签发头像直传
- 测试 `auth/BuyerSessionRecheckTest`、`account/ProfileControllerTest`；buyer-web 组件 `components/account/profile-form.tsx`（账户页 Profile 区块）

## 结算与浏览体验 C1（变更 iteration-5 #738）
- `product/ProductPageAssembler`：在售兄弟变体调 `CartApi.sellableProducts`，`ProductPageView.Sibling.sellable`（与加购同一判定，不暴露数量）；测试 `product/ProductPageAssemblerTest`
- buyer-web：`lib/category-route.ts`（proxy 判定不存在的类目 404，#736）、`components/account/address-form.tsx`（地址簿与结算页共用校验表单，#735）

## 售后与订单详情展示（2026-11-12，变更 iteration-5 #740–#746）
- 订单详情 `OrderController.detailOf`：先 `BuyerOrderApi.detail`（归属校验），再取售后 `orderProgress` 与售后入口 `orderEntries`（发货后才取，并入 `actions`；退回途中只留 VIEW_RETURN，iteration-5 #1048）；`OrderDetailResponse` 追加 refundedAmount、progress（CANCELLATION_IN_PROGRESS / REFUND_IN_PROGRESS，`OrderResponses.buyerProgress` 只转述）、returningToSender；行追加 refundedQuantity。支付结果页的子单同样经 detailOf
- `AfsEligibility.refundByQuantity`：按件预估（后端算，前端只展示）

## 活动商品链接（2026-11-12，变更 iteration-5 #760）
- `CatalogController.search` 追加 `promotion` 参数，响应 `promotion: {id, label}`（活动生效时）；`CartPageAssembler.hints` 输出追加 `promotionId`（字符串，旧式字符串提示为 null）。测试 `page/CartHintsLocaleTest`
- buyer-web：`lib/trade.qualifyingItemsHref`（购物车 / 结算页 “Shop qualifying items” → `/search?promotion={id}`）、`lib/catalog.promotionParam`；搜索页按活动筛选时不需要关键词，活动结束提示 `page.search.promotionUnavailable`

## 平台 SPI 计划 K1：触点与短链（变更 platform-spi #401、#403–#406、#410）
- `analytics/TouchpointController`：`POST /api/buyer/v1/analytics/touchpoints`（买家站 proxy 服务端转发，免 CSRF；`PublicRateLimiter.TOUCHPOINT` 每访客每分钟 30 次、每 IP 6000 次；`Sec-GPC: 1` 不记；返回 tracking / recorded）
- `analytics/ShortLinkController`：`GET|HEAD /go/{code}` 302（不建会话、不写 Cookie，HEAD 不计点击）
- `analytics/AnonymousVisitor`：读 Cookie yy_aid（格式校验）；`CheckoutController.submit` 传入 `SubmitOrderCommand.anonId`；`BuyerAuthController.establish` 登录后 `TouchpointApi.mergeToUser`（失败只告警）；`PrivacyController.saveConsent` 把 yy_aid 也作为 VISITOR 记一份同意
- 测试：app `AnalyticsAttributionIntegrationTest`

## 平台 SPI 计划 K2：漏斗事件（变更 platform-spi #433、#436）
- `analytics/FunnelRecorder`：调 `analytics :: api` 的 `ServerEventApi`（只写分析模块的发件箱；任何失败吞掉告警，不掩盖原业务异常）。调用点：`CheckoutController`（会话创建成功 → checkout_started；带地址创建或 SET_ADDRESS 成功 → shipping_info_added；创建 / 操作 / 提交失败 → checkout_error；提交成功按父单号记支付方式 `notePaymentMethod`）、`CartController.add`（游客加购 → cart_item_added；登录买家走交易的 CartItemAdded）、`CatalogController.search`（有词、第一页、无结果、未降级 → search_no_result，只送词的哈希 `ServerEventApi.termHash`）、`BuyerAuthController.establish`（登录后 `$identify` 关联 yy_aid）
- `analytics/AnalyticsAidController`：`GET /api/buyer/v1/analytics/aid` 回显请求 Cookie 的 yy_aid（`no-store`，不生成、不写 Cookie），买家站发 PostHog 浏览事件时作 distinct_id
- `site/SiteSettingsController`：响应加 `posthogHost`、`posthogKey`（开关 `analytics.posthog.browser` 打开且 `shop.analytics.posthog.browser-host` / `browser-key` 配置时才有）
- 测试：app `AnalyticsFunnelIntegrationTest`

## 平台 SPI 计划 G4（link-in-bio，变更 platform-spi #757）
- `growth/BioController`：`GET /api/buyer/v1/growth/bio`、`/{handle}`（`@PublicEndpoint`，`Cache-Control: public, max-age=60, s-maxage=300`）→ `growth :: api` 的 `BioApi.entries`（条目是追踪短链；开关 growth.bio 关闭为空）。`package-info` 依赖加 `"growth :: api"`。买家站页面 `frontend/buyer-web/src/app/bio/`。
- 测试：app `GrowthLinkageIntegrationTest#bioShowsPublishedInstagramLinkAndHidesUnavailable`
## staging 走查修复（变更 iteration-5 #792）
- `trade/TrackingController`：`/orders/{orderNo}/tracking`、`/delay-notices` 先 `BuyerOrderApi.requireOwned`，他人或不存在的订单 404 TRADE_ORDER_NOT_FOUND（原来 200 `[]`）；测试 `TrackingControllerTest`

## 中国站 C0-5（变更 cn-#24）
- `GET /api/buyer/v1/geo/regions?parent=`（`account/GeoRegionController`，公开、`Cache-Control: public, max-age=3600`；parent 为空返回省级，非 6 位返回空）
- 地址 DTO、订单收件人响应加 `district`、`regionCode`；地址国家缺省取站点国家

## 中国站 C1-2（变更 cn-#26）
- `site/SiteSettingsController`：响应末尾加 `currency`、`locale`（`shop.i18n.supported-locales` 第一个）、`businessZone`、`country`（`SiteContext`）与 `icpNo`、`psbNo`、`servicePhone`、`serviceHours`（sys_config `site.icp-no`、`site.psb-no`、`site.service.phone`、`site.service.hours`，迁移 V202612229620）。测试 `SiteSettingsControllerTest`，整链在 app `CnSiteIntegrationTest`

## 中国站 C2-1（变更 cn-#27）
- `auth/BuyerAuthController`：`/auth/otp/send`、`/otp/verify` 请求体加可选 `phone`（`email` 不再必填）；只带 `phone` 走 `AuthApi.sendPhoneOtp` / `verifyPhoneOtp`，两个都带或都不带 400 `COMMON_INVALID_ARGUMENT`
- `site/SiteSettingsController`：响应末尾加 `loginMethods`（`AuthApi.loginMethods()`，与认证接口的拒绝同一判定）

## 中国站 C2-2（变更 cn-#28）
- 微信登录 `WechatLoginController`（`/auth/wechat/login` 小程序 / App、`/bind-phone`、`/authorize` 与 `/callback` 公众号 H5，state 复用 `OidcStateStore`，H5 绑定令牌放会话属性 `shop.wechat.bind`）；换码 `WechatClient`（`jscode2session`、`sns/oauth2/access_token`、`stable_token` 缓存、`getuserphonenumber` 只收 86、凭据失效重试一次）；配置 `WechatConfiguration`（`shop.wechat.api-base`、`authorize-base` 只在测试指向桩，`miniprogram` / `h5` / `app` 的 `app-id`、`app-secret`）
- 请求头会话：`BuyerSessionResponse` 末尾加 `sessionToken`（`ClientHeaders.headerSession` 成立时为会话 ID，否则空），设备 ID 取 `X-Device-Id`
- 测试 `WechatClientTest`；整链在 app `CnSiteIntegrationTest#miniprogramSignsInWithWechatOverTheSessionTokenHeader`
- 小程序密码登录（cn-#156）：`/auth/password/login` 带 `wechatBindToken` 时不绑定微信，openid 记会话属性 `shop.wechat.miniprogram-payer`，`WechatPayer` 优先用它作付款人

## 中国站 C3-1a（变更 cn-#29）
- 站点设置末尾加 `minAmountHints`（站点币种的卡类下限，美国站 CARD / APPLE_PAY / GOOGLE_PAY → "0.50"，中国站空表）

## 中国站 C3-1c（变更 cn-#31）
- `auth/WechatPayer`：微信支付补发起端（X-Client-Type）与付款人 openid（小程序端按登录用户查小程序 AppID 下的 openid，丢弃买家带来的确认令牌）；`CheckoutController.submit`、`OrderController.pay` 经它
- `SubmitResponse` 末尾加 `nextAction {type, value}`（nextActionClientSecret 只在 CLIENT_SECRET 时有值）；`payment-result?sync=true` → `PaymentApi.syncByParentOrder`
- 前端 `components/trade/wechat-pay.tsx`（扫码面板，每 2 秒带 sync 查结果）；`MethodTabs` 加 `available`
- 测试 `auth/WechatPayerTest`、`trade/SubmitResponseTest`

## 中国站 C3-2（变更 cn-#32）
- `auth/WechatPayer`：支付宝只补发起端（不查 openid、丢弃确认令牌）；收银台选项 `payment-methods/options` 对原生客户端（小程序、App）去掉支付宝
- 前端 `components/trade/alipay.tsx`（`redirectOf` 只认 http / https，`browser.go` 整页跳转）；收银台与重新支付页加支付宝，`PayWith` 加 ALIPAY；文案 `trade.alipay`、`trade.methodTabs.alipay`（scopes 已登记）
- 测试 `account/PaymentOptionsClientTest`、`auth/WechatPayerTest`、`alipay.test.tsx`
- 小程序对接（C5-3，cn-#56，方案 `docs/plans/miniprogram-api-gaps.md`）：`GET /orders/counts`（`OrderController`）；`GET /account/profile` 响应加 `phoneMasked`；`GET /inbox`、`/inbox/unread-count` 加可选 `category`，`GET /inbox/{id}`（别人的或不存在 404）；`GET /coupons/{couponId}`（列表项字段平铺 + `scope` + `qualifyingItemsPath`）；`GET /catalog/search?coupon={templateId}`（响应 `coupon { id, label }`，与 `promotion` 同传 400）。
- 对接文档：`docs/api/README.md`（约定与主流程）与 `docs/api/buyer-api-reference.md`（生成）；改了买家接口，更新契约快照后跑 `python3 scripts/docs/gen-buyer-api-reference.py` 一并提交。

## 全局 review 2026-12-13（变更 iteration-5 #1001）
- 支付结果页的子单改由 `BuyerOrderApi.subOrderNos` 按父单直接取，不再翻买家订单列表（上文 2026-11-02 的“翻页找子单”与“需 trade 追加 api”已被取代）

## 中国站支付宝登录（cn-#122）
- `auth/AlipayLoginController`（`/auth/alipay/authorize`、`/link`、`/callback`、`/bind-phone`；state 复用 `OidcStateStore`，绑定令牌放会话）、`AlipayLoginClient`（签名、换标识、按应答原文验签）、`AlipayLoginConfiguration`（`shop.alipay-login.*`，密钥用凭据引用）；`AlipayLogin.available()` 是站点设置 `alipayLogin` 与接口拒绝的同一判定
- 前端只在电脑浏览器与支付宝 App 内置浏览器显示（buyer-web `lib/device.ts` 的 `canUseAlipayLogin`）
- 测试 `AlipayLoginClientTest`、`AlipayLoginControllerTest`、`SiteSettingsControllerTest`

## 电脑网页微信扫码登录（cn-#129）
- `auth/WechatWebLoginController`（`/auth/wechat/web/authorize`、`/link`、`/callback`；绑定令牌与公众号共用会话属性，绑手机号仍是 `/auth/wechat/bind-phone`，多一种 `password`）、`WechatWebLoginClient`、`WechatWebLoginConfiguration`（`shop.wechat-web-login.*`）；`WechatWebLogin.available()` 是站点设置 `wechatWebLogin` 与接口拒绝的同一判定
- 前端只在电脑浏览器显示（`lib/device.ts` 的 `canUseWechatWebLogin`）；支付宝、微信的绑定表单共用 `social-bind-form.tsx`
- 测试 `WechatWebLoginControllerTest`、`SiteSettingsControllerTest`、buyer-web `social-login.test.tsx`

## 商家执照与自营标识（变更 iteration-5 #1073）
- `product/SellerLicenseController`：公开接口，只跳转到审核通过的营业执照，其他情况一律 404
- `selfOperated`：商品报价、购物车与结算分组、订单详情都带；自营和联营为 true（卖家是平台），平台入驻为 false；订单取下单时的合作模式
