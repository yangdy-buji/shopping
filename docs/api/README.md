# 买家接口对接指南

给买家端（买家站、微信小程序、App）对接后端用。两份文档配合看：

- 本文：通用约定、登录、主流程怎么串、常用枚举、联调环境。
- [buyer-api-reference.md](buyer-api-reference.md)：全部买家接口的入参与返回结构，由脚本从契约快照生成（`python3 scripts/docs/gen-buyer-api-reference.py`）。
- 契约原件：`frontend/api-client/openapi/buyer.json`（OpenAPI 3，后端测试保证与代码一致）。字段有疑问以它为准。
- 参考实现：买家站 `frontend/buyer-web/src`（结算页组件树、支付结果页、中国版地址表单都有现成写法）。

管理后台（`/api/admin/v1`）、B2B 站（`/api/b2b/v1`）、开放接口（`/open/…`）不在本文范围。

## 1. 通用约定

| 项 | 约定 |
| --- | --- |
| 前缀 | `/api/buyer/v1` |
| 格式 | 请求与响应都是 JSON（UTF-8）。成功时响应体直接是数据，没有外层信封 |
| 失败 | HTTP 4xx / 5xx，响应体 `{ code, message, details, traceId }`。`code` 是带模块前缀的错误码（`COMMON_`、`AUTH_`、`USER_`、`TRADE_`、`CHECKOUT_`、`PAY_`、`PROMO_`、`INVOICE_` 等）；`message` 可直接展示给买家；`details` 是结构化补充（如最新组件树；表单校验类错误带 `details.fields`）；报问题时带上 `traceId`（没有链路追踪时也有值，与响应头 `X-Request-Id` 相同；客户端可以自己带 `X-Request-Id`（8–64 位字母、数字、短横线），服务端沿用） |
| 语言 | 带 `Accept-Language: zh-CN` 时提示文案出中文（中国站只出中文） |
| id | 一律是字符串（订单号、商品 id、地址 id 等都是），不要转成数字 |
| 金额 | `{ amount: "12.34", currency: "CNY" }`，`amount` 是字符串，不要用浮点数运算 |
| 数量 | 字符串或整数，以接口参考为准 |
| 时间 | ISO-8601 UTC（如 `2026-12-07T08:00:00Z`），展示时换成站点时区（`GET /site/settings` 的 `businessZone`） |
| 分页 | `page` 从 1 起、`size` 有上限（各接口摘要里写了）；返回 `{ items, total, page, size }` |
| 幂等 | 写接口带请求头 `Idempotency-Key`（或请求体里的 `requestId` / `submitToken`，各接口摘要里写了用哪个）。同一个键重试返回同一个结果，超时后重试必须用原来的键 |
| 乐观锁 | 带 `version` / `expectVersion` 的接口，版本不一致返回 409，`details` 里通常带最新数据，直接用它重新渲染 |
| 按钮 | 订单详情返回 `actions[]`（`code`、`enabled`、`reason`）；售后列表与详情返回 `actions`（字符串数组，只列可执行的）。**按它渲染按钮，不要在前端按状态自己推** |
| 状态文案 | 订单、售后、券都带 `statusText`，按站点语言（中国站中文）直接显示；状态码仍以 `status` 为准 |

### 1.1 客户端请求头（小程序、App）

| 请求头 | 说明 |
| --- | --- |
| `X-Client-Type` | `miniprogram`、`app`、`h5`（手机浏览器）、`web`。小程序每个请求都带 `miniprogram` |
| `X-App-Version` | 客户端版本，数字点分（如 `1.2.0`）。后端配置了最低版本时，版本过低或没带返回 **426** `COMMON_CLIENT_UPGRADE_REQUIRED`，要提示升级 |
| `X-Device-Id` | 16–64 位字母、数字、`-`、`_`，本机生成一次后保存（风控与领券限次用） |
| `X-Session-Token` | 登录后拿到的 `sessionToken`，之后每个请求都带 |

### 1.2 会话与 CSRF

- **小程序、App**：用请求头会话。登录接口返回 `sessionToken`，存本地，之后带 `X-Session-Token`。请求头会话不校验 CSRF。**不要同时带 `SHOP_SID` Cookie**：带了会话 Cookie 后端就按浏览器处理并要求 CSRF 头。
- **浏览器**：会话在 HttpOnly Cookie `SHOP_SID`，写请求要带 CSRF 头 `X-XSRF-TOKEN`（值取 Cookie `XSRF-TOKEN`）。
- **游客购物车**：令牌在 HttpOnly Cookie `SHOP_CART`（30 天）。小程序未登录加购时要自己保存并回带这一个 Cookie；登录后第一次访问购物车或结算接口时后端自动合并。
- **401**：`COMMON_UNAUTHENTICATED` 表示没登录或会话失效——清掉本地 `sessionToken`，重新登录后重放一次。`AUTH_REAUTH_REQUIRED` 表示这个操作要求近期登录过（如注销账户），提示重新验证即可。
- **403 / 404**：访问别人的订单、券、消息等一律按不存在处理（404），不会泄露是否存在。

### 1.3 公开与需登录

不带会话也能调的：站点设置、首页、类目、搜索、商品详情与估价、活动详情与活动标签、可领的券列表、帮助与政策页、行政区划、承运商、购物车（游客）、游客联系客服。其余接口要登录，未登录返回 401。

## 2. 登录

站点开了哪些登录方式看 `GET /site/settings` 的 `loginMethods`。

### 2.1 微信小程序

1. `wx.login()` 拿 `code` → `POST /auth/wechat/login`，请求体 `{ app: "miniprogram", code }`。
2. 看返回的 `status`：
   - 已有账号：带 `sessionToken`、`userId`、`displayName`，登录完成。
   - `PHONE_REQUIRED`：带 `bindToken`，要绑定手机号。
3. `POST /auth/wechat/bind-phone`，二选一：
   - `{ bindToken, phoneCode }`：`<button open-type="getPhoneNumber">` 回调里的 `code`（推荐）；
   - `{ bindToken, phone, challengeId, code }`：先 `POST /auth/otp/send` 给手机号发验证码，请求体要带 `wechatBind: true`（否则未注册的手机号不发）。

   返回 `sessionToken`。手机号已有账号时后端自动合并。

   已设密码的账号也可以用密码登录、不绑定微信（cn-#156，提审测试账号用）：`POST /auth/password/login { phone, password, wechatBindToken }`，`wechatBindToken` 传第 2 步的 `bindToken`，返回 `sessionToken`。同一个账号可以被多个微信这样登录，付款用当前微信；会话失效后要重新输入密码。返回 `AUTH_SOCIAL_BIND_EXPIRED` 时重新 `wx.login` 走第 1 步取令牌。
4. `GET /auth/session` 校验当前会话（启动时调一次）；`POST /auth/logout` 退出。

### 2.2 手机号或邮箱验证码

`POST /auth/otp/send`（手机号或邮箱二选一，60 秒冷却）→ `POST /auth/otp/verify`（未注册则同时注册）。小程序、App 的返回里带 `sessionToken`。

中国站注册与登录分开（cn-#97），手机号未注册时上面两个接口返回 `AUTH_PHONE_NOT_REGISTERED`、不发短信：

- 注册：`POST /auth/register/otp` → `POST /auth/register`（带 `agreementAccepted: true`），通过即登录；之后 `PUT /auth/password` 设密码、`PUT /account/profile` 设昵称，都可以不设。
- 登录：`POST /auth/password/login { phone, password }`，不发短信。连错多次后返回 429 `RISK_CHALLENGE_REQUIRED`，完成人机验证后带 `challengeToken` 重试；开启人机验证的站点发短信也一样（cn-#98）。手机号已注册、未注册等错误可能在要求验证之前就返回，也可能在带令牌重试时返回，两处都要处理（cn-#155）。
- 忘记密码：`POST /auth/password/reset/otp` → `POST /auth/password/reset { challengeId, phone, code, newPassword }`，通过即登录，其他设备退出。
- 修改密码：`PUT /auth/password { currentPassword, newPassword }`；首次设置不带 `currentPassword`，要求 15 分钟内登录过。`GET /auth/password` 查是否已设。
- 密码规则：8–64 位，只用英文字母、数字和符号，须同时含字母和数字，不能是常见密码或含本人手机号（`AUTH_PASSWORD_RULES`）。

## 3. 主流程

### 3.1 浏览

| 场景 | 接口 |
| --- | --- |
| 站点参数（币种、语言、时区、客服电话与时段、退货天数、是否价内含税、登录方式） | `GET /site/settings`（公开，可缓存） |
| 首页 | `GET /catalog/home` |
| 类目树 | `GET /catalog/categories` |
| 搜索与类目列表 | `GET /catalog/search`（`q`、`categoryId`、`brand`、`minPrice`、`maxPrice`、`attr`、`inStock`、`sort`、`page`、`size`；`promotion={活动 id}` 或 `coupon={券模板 id}` 只看适用商品，两者不能同传）。结果按“款”折叠，卡片里 `familyId` 是款、`productId` 是代表规格 |
| 联想词、热搜 | `GET /catalog/search/suggest`、`GET /catalog/search/hot` |
| 商品详情 | `GET /product-families/{familyId}?v={productId}`：产品、offers、有效价、可售、同款变体 |
| 商品页的活动与可领券 | `GET /promotions/tags?offerIds=`、`GET /coupons/claimable?offerId=` |
| 评价 | `GET /product-families/{familyId}/rating-summary`、`…/reviews` |

商品的层级：款（family）→ 产品（product，一个规格）→ offer（可售卖的报价，带价格与库存）。加购、下单用 `offerId`。

### 3.2 购物车

- `GET /cart`、`GET /cart/count`（角标）。
- `POST /cart/items` 加购（带 `Idempotency-Key`；同 offer 合并数量）。
- `POST /cart/actions`：勾选、改数量、换规格、删除等放在一个操作列表里，同批原子；版本不一致时按最新数据执行。
- 购物车行与结算行的 `data` 带 `productId`（规格）与 `familyId`（款，商品已下线时为 null）；换规格弹层用 `GET /product-families/{familyId}?v={productId}` 取同款变体。

### 3.3 结算、提交、支付

结算页是**服务端驱动的组件树**：后端返回地址、商品分组、配送、优惠券、金额明细、提交栏等组件和各自的数据，前端按组件渲染、把买家操作发回去。

1. `POST /checkout/sessions` 创建会话（`FROM_CART` 带勾选的购物车行，或 `BUY_NOW` 带 `offerId` 与数量），返回组件树与 `sid`、`version`。
2. 买家改地址、选配送、选券：`POST /checkout/sessions/{sid}/actions`，请求体 `{ expectVersion, requestSeq, actions: [{ type, … }] }`。常用 `type`：`SET_ADDRESS`（`addressId`）、`SET_SHIPPING`、`APPLY_COUPON`（`couponId`）、`REMOVE_COUPON`、`SET_COUPON_MODE`。返回新的组件树；409 `CHECKOUT_VERSION_CONFLICT` 时 `details.latest` 就是最新组件树。
   - **到店自提**（中国站，总开关打开且有可自提门店时）：组件树多一个 `fulfillMode` 组件，`data` 有 `mode`（`DELIVERY` / `PICKUP`）、`pickupAvailable`、`reasonCode` 与 `reason`（不能自提的原因）、`shortLineKeys`（造成不能自提的结算行：门店不够或不支持自提）、`store`（名称、地址、电话、营业时间、预计备好时间 `readyAt`、可以自己取消到什么时候 `cancelUntil`，没有截单限制为 null）、`pickupOnly`（有生鲜，只能自提：不显示快递，没选自提提交会返回 `PICKUP_ONLY` 警告）、`selfService`、`contactName`、`contactPhone`、`requiredTerms`（付款前必须让买家勾选同意的条款版本；选了自提时为 `["PICKUP_NO_REFUND_V2"]`，页面写明“过了截单时间不能自己取消，逾期未取不退款；商品有质量问题或门店备不齐货仍可退款”，提交时原样放进 `acceptedTermsVersions`，漏传返回 `TRADE_PICKUP_TERMS_REQUIRED`）。切换用 `SET_FULFILL_MODE`（`mode`，可带 `storeId`），填取货人用 `SET_PICKUP_CONTACT`（`contactName`、`contactPhone`）。选了自提后没有 `shipping` 组件，地址组件的 `shipTo` 为 null，运费为 0。没有这个组件就一律按快递处理。
   - **同城即时配送**（中国站，cn-#170，总开关打开且有门店开通时）：同一个 `fulfillMode` 组件多一个 `data.instant`：`available`、`reasonCode` 与 `reason`（不能送的原因，直接显示）、`storeName`、`distanceMeters`（直线距离）、`fee`（配送费）、`minAmount`（起送价，没有为 null）、`readyAt`（现在付款预计何时从门店送出）、`lineKeys`（造成不能送的结算行）。选它用 `SET_FULFILL_MODE`、`mode = INSTANT`，选中后 `data.mode` 是 `INSTANT`；收货地址照常要填，没有 `shipping` 组件的可选项。只有即时配送、没有自提门店时没有 `store`、`pickupOnly` 等自提的键，不要显示自提。选好后换了送不到的地址会返回阻断警告 `INSTANT_UNAVAILABLE`，让买家换方式。
   - **即时配送的订单页**（cn-#170）：订单详情的 `instant` 不为 null 时按它显示进度，不查物流：`stage` 为 `PREPARING` 备货中 / `FINDING_RIDER` 正在叫骑手 / `RIDER_ASSIGNED` 骑手已接单 / `RIDER_AT_STORE` 骑手已到店 / `DELIVERING` 配送中 / `DELIVERY_FAILED` 没送到（门店会联系）/ `DELIVERED` 已送达；`delayed = true` 时提示附近骑手较少，可以继续等或取消订单全额退款；`canceling = true` 表示在撤回骑手，撤回后退款。没送完时每 30 秒刷新一次订单。“联系骑手”只在 `RIDER_ASSIGNED`、`RIDER_AT_STORE`、`DELIVERING` 显示，点了才调 `GET /orders/{orderNo}/rider`，`found = false` 提示稍后再试，不要轮询。即时配送单没有“修改地址”。
   - **群选开放即时配送**：`deliveryModes` 可能含 `INSTANT`；不认识的取值忽略。
   - 算距离要收货地址的地图位置：地址接口的 `address` 可带 `longitude`、`latitude`（十进制字符串，**GCJ-02**，成对、选填；小程序 `wx.chooseLocation` 返回的就是 GCJ-02，直接用）。没标时 `reasonCode = NO_LOCATION`：引导买家标位置，`PUT /addresses/{id}` 存好后再发一次 `SET_ADDRESS`。**编辑地址时不传坐标就会清掉**：只改收货人、手机号时把原来的坐标带回来，改了省市区或详细地址就不要带。
3. 提交：`POST /checkout/sessions/{sid}/submit`，请求体 `{ submitToken, expectVersion, expectedPayAmount: { amount, currency }, acceptedTermsVersions, paymentMethod: { methodType } }`。`submitToken` 取组件树提交栏的数据（`submitBar.data.submitToken`），它也是幂等键。
   - `methodType`：中国站 `WECHAT_PAY`、`ALIPAY`；美国站银行卡与 `PAYPAL`（银行卡的取值与确认方式见买家站实现）。可用方式查 `GET /payment-methods/options?amount=`。
   - 价格变了返回 `TRADE_PRICE_CHANGED`，`details.latest` 是最新组件树，重新渲染后让买家再确认。
4. 调起支付：看返回的 `nextAction`。
   - `WECHAT_JSAPI`：`JSON.parse(nextAction.value)` 就是 `wx.requestPayment` 的参数包（小程序；付款人 openid 后端按登录用户查，不用传）。
   - `REDIRECT_URL`：整页跳转（支付宝网页支付）。
   - 微信网页扫码：`nextAction.value` 是二维码内容。
   - 应付为 0 时没有 `nextAction`，直接成功。
5. 提交请求超时：`GET /checkout/submit-results/{submitToken}` 轮询 `PROCESSING / CREATED / ABORTED`，不要换一个 token 重新提交。
6. 支付结果页：`GET /orders/parents/{parentOrderNo}/payment-result?sync=true`，状态 `SUCCEEDED / PROCESSING / FAILED / CLOSED`。`sync=true` 会向支付渠道查一次，回调丢了也能推进。
7. 待支付订单重新支付：`POST /orders/parents/{parentOrderNo}/pay`，请求体 `{ paymentMethod: { methodType } }` 加 `Idempotency-Key`，返回同第 4 步。

订单以**父单**（`parentOrderNo`）为支付单位，**子单**（`orderNo`）为履约单位：一次提交可能按发货仓拆成多个子单，付款、支付结果、收据按父单，发货、物流、售后、发票按子单。

### 3.4 订单

| 场景 | 接口 |
| --- | --- |
| 列表 | `GET /orders?tab=&page=&size=`，`tab`：`ALL / WAIT_PAY / WAIT_SHIP / SHIPPED / COMPLETED / AFTERSALE`。返回子单卡片，`parentOrderNo` 相同的合并成一张订单卡片 |
| 各页签数量 | `GET /orders/counts` → `{ waitPay, waitShip, shipped, completed, aftersale, toReview, aftersaleInProgress }`；`aftersale` 含已处理完的售后，角标用 `aftersaleInProgress`（售后或取消处理中）；`toReview` 是还没评价的商品行数（与 `GET /reviews/pending` 同一来源，已评价可追评的不算） |
| 列表卡片物流 | 已发货（`SHIPPED`）的卡片带 `logistics { packageCount, carrierName, trackingNo, latestStatus, latestText, latestAt }`：最新一条轨迹取全部包裹里最晚的，还没有轨迹时 `latest*` 为空；其他状态为 null。详细轨迹用 `GET /orders/{orderNo}/tracking` |
| 详情 | `GET /orders/{orderNo}`：状态 `WAIT_PAY / WAIT_SHIP / SHIPPED / COMPLETED / CLOSED`，`statusText` 可直接显示，`actions[]` 是可执行操作 |
| 从微信订单打开（小程序） | 微信“小程序购物订单”跳回时只带商户订单号（`TXN` 开头的支付流水号，不是订单号）：`GET /orders/by-payment/{txnNo}` → `{ parentOrderNo, orderNos }`。`orderNos` 只有一个时直接开详情，多个时开列表或让买家选。要登录；查不到、不是本人的或已删除返回 404 `TRADE_ORDER_NOT_FOUND`，退回订单列表 |
| 取消 | `POST /orders/{orderNo}/cancel`，`{ reason }` |
| 确认收货（中国站） | `POST /orders/{orderNo}/confirm-receipt`，前端先二次确认 |
| 再次购买 | `POST /orders/{orderNo}/rebuy` |
| 删除订单 | `POST /orders/{orderNo}/delete`，请求体可空，前端先二次确认；返回 `{ orderNo, deletedAt }`，重复删除返回同一结果。只有 `actions[]` 里 `DELETE` 且 `enabled` 的子单能删（已完成或已取消，没有处理中的售后与拒付）；删除后列表、数量、详情、物流、发票、待评价都不再返回，按订单号查询一律 404 `TRADE_ORDER_NOT_FOUND`，已有的售后单仍可查。不能恢复。**按父单合并展示的卡片**用 `POST /orders/parents/{parentOrderNo}/delete` 一次删掉整张卡：能删的子单都删，还不能删的保留，返回 `{ parentOrderNo, deletedOrderNos, remainingOrderNos }`，`remainingOrderNos` 为空表示整张卡已删除；一个都不能删时返回 `TRADE_ACTION_NOT_ALLOWED` |
| 物流 | `GET /orders/{orderNo}/tracking`：逐包裹，`events[]` 是轨迹 |
| 到店自提（中国站） | 自提订单的详情带 `pickup`，快递订单为 null，见下 |
| 付款后改地址 | `GET /orders/parents/{parentOrderNo}/address-change/preview` → `POST …/address-change` |

`actions[].code` 常见取值：`PAY`、`CANCEL`、`CANCEL_AFTER_PAY`、`CONFIRM_RECEIPT`、`APPLY_RETURN`、`VIEW_LOGISTICS`、`REBUY`、`MODIFY_ADDRESS`、`DOWNLOAD_RECEIPT`、`DELETE`。`enabled = false` 时显示 `reason`。

**到店自提**（中国站，`GET /orders/{orderNo}` 的 `pickup` 不为空时）：

- 页面用 `pickup` 代替收货地址和物流：`status`（`PENDING_PICKUP_PREP` 备货中 / `READY_FOR_PICKUP` 待取货 / `DELIVERED` 已取货；还没建发货单时为空，按备货中显示）、`pickupNo` 取货号、`packageCount`、`expectedReadyAt`、`holdUntil` 最晚取货时间、`pickedUpAt`、`refunding`（正在退款，不能取货）、`cancelWaitingForStore`（已申请取消，等门店确认包裹还在后退款）、`selfService`（这一单能否自助取件）、`cancelNeedsStoreCheck`（现在申请取消要等门店确认包裹还在才退款，取消前的提问据此写明）、门店名称、地址、电话、`businessHours`、`staffedHours`、`closedDates`、`note`。`actions[]` 里没有改地址、查看物流、确认收货。
- 取货码：`GET /orders/{orderNo}/pickup-code` → `{ pickupNo, token, expiresAt, code, refreshAfterSeconds }`，只在待取货且没有退款时可取。`token` 画成二维码给店员扫，按 `refreshAfterSeconds` 重新取；`code` 是 8 位数字码，要同时报取货人手机号后 4 位。返回错误时停止刷新并重新取订单。不要缓存或写进日志。
- 自助取件：包裹标签上的二维码是 `https://www.vsshop.cn/pickup/{token}`。登录后 `GET /pickups/{token}` 核对（不出库），返回订单号、取货号、件数、商品、`pickedUpAt`、`block`；`block` 为空才显示“确认取走”，调 `POST /pickups/{token}/confirm`，重复调用结果相同。`block` 取值：`SELF_OFF`、`STORE_CLOSED`、`OVER_LIMIT`、`EXPIRED`、`REFUNDING`、`HOLD`、`NOT_READY`。标签无效返回 404 `FUL_PICKUP_LABEL_INVALID`，不是本人的包裹返回 403 `FUL_PICKUP_NOT_YOURS`。
- 截单与逾期：`pickup.cancelUntil` 是买家可以自己取消到的时刻（可为 null），过后 `CANCEL_AFTER_PAY` 不可用并带 `reason`，直接显示它，不要自己按时间判断能不能取消。`pickup.closedUncollectedAt` 不为空表示逾期未取、门店已结案：不退款，`pickedUpAt` 为 null，标题用 `statusText`，不要写成已取货。
- 补差价：`pickup.dueAmount` 不为空时，提示买家到店补这个金额（在店里付，不经过平台）；这时 `selfService` 为 false，扫码核对的 `block` 为 `PRICE_DUE`，由店员交货。

### 3.5 售后

1. `GET /aftersales/eligibility?orderNo=&itemId=`：一次返回可申请的类型、原因列表（`reasons[]`，`requireEvidence`）、可退上限、退货方式。`qualityHours` 不为空的是生鲜：只有仅退款，`deadline` 按小时截止，页面要写到时分，并说明凭照片申请、不用寄回。商品页 `returnPolicy.qualityHours` 与结算行 `data.qualityHours` 不为空时，下单前写明“不支持七天无理由，签收或自提后 N 小时内有质量问题可凭照片申请退款”。
2. 要凭证时先 `POST /aftersales/evidence-uploads` 签发上传地址（见 §3.9）。
3. `POST /aftersales` 加 `Idempotency-Key`，请求体 `{ orderNo, type, reasonCode, description, items: [{ itemId, quantity, amount }], returnMethod, evidenceFileKeys, pickupAddressId }`。第 1 步返回 `pickupAddressRequired = true`（自提订单）且 `returnMethod` 是 `PREPAID_LABEL`（上门取件）时，`pickupAddressId` 必填，取自买家地址簿；其他情况不传。自提订单不能选补发。
4. `GET /aftersales?status=&orderNo=&page=&size=`：`status` 可多选（重复参数或逗号分隔，如 `status=REFUNDING,REFUNDED`），列表项带 `statusText`、`actions`、`firstItemImage`；`GET /aftersales/{aftersaleNo}`（时间线、退货方式、退款金额、`actions`，商品行 `items[].image`）。
5. 买家自寄：详情的 `returnAddress { name, phone, country, region, city, district, regionCode, line1, line2, postalCode }` 是寄回地址（只在自寄且 `WAIT_BUYER_RETURN` / `WAIT_SELLER_RECEIVE` 时有值；仓库没登记发货地址时 `name` 是仓库名、`phone` 为空）。寄出后 `POST /aftersales/{aftersaleNo}/return-shipment`，`{ carrierCode, trackingNo, requestId }`，快递公司取 `GET /carriers`。中国站另有“上门取件”退货方式（看 `returnMethods`）。
6. 撤销 `POST /aftersales/{aftersaleNo}/cancel`；对结果有异议 `POST …/escalate`。

售后状态：`INTERCEPTING / WAIT_SELLER_AUDIT / WAIT_BUYER_RETURN / WAIT_SELLER_RECEIVE / REJECTED / INTERVENING / REFUNDING / REFUNDED / RESHIPPING / RESHIPPED / CLOSED`。

### 3.6 地址

- `GET /addresses`（没有单条查询，从列表取）、`POST /addresses`、`PUT /addresses/{addressId}`（带 `version`）、`DELETE /addresses/{addressId}`；最多 20 个。
- 中国站地址：`{ receiverName, phone, country: "CN", region: 省, city: 市, district: 区县, regionCode: 6 位区划码, line1: 详细地址, postalCode }`。省市区用 `GET /geo/regions?parent=` 逐级取（`parent` 为空取省级）。
- `wx.chooseAddress` 返回的 `nationalCode` 即 `regionCode`，`provinceName / cityName / countyName` 对应 `region / city / district`。

### 3.7 优惠券与活动

| 场景 | 接口 |
| --- | --- |
| 我的券 | `GET /coupons?tab=AVAILABLE\|USED\|EXPIRED`；`status` 有 `AVAILABLE / LOCKED（下单占用中）/ USED / EXPIRED / VOIDED` 五种，文案用 `statusText` |
| 券详情 | `GET /coupons/{couponId}`：列表项全部字段，加 `scope`（适用范围摘要）与 `qualifyingItemsPath` |
| 券适用商品 | `GET /catalog/search?coupon={templateId}`，响应带 `coupon { id, label }` |
| 领券、兑换优惠码 | `GET /coupons/claimable?offerId=`、`POST /coupons/claim`、`POST /coupons/redeem` |
| 活动标签 | `GET /promotions/tags?offerIds=`（key 是 offerId，`text` 如“满¥50减¥5”） |
| 活动详情与适用商品 | `GET /promotions/{promotionId}`；适用商品 `GET /catalog/search?promotion={id}` |

`qualifyingItemsPath` 是买家站的页面路径（如 `/search?coupon=123`）。小程序取其中的查询参数去调 `GET /catalog/search`，不要直接当接口地址用。

### 3.8 发票（中国站）

- `PUT /invoices/{orderNo}` 申请或改抬头：`{ company, name, taxNo, email, mobile, special, address, phone, bankName, bankAccount }`（单位抬头要 15–20 位税号）。子单已付款、未关闭才能申请，子单完成后开具，开具后最多改一次抬头。
- `GET /invoices/{orderNo}`（含 `pdfUrl / ofdUrl`；没申请时 `INVOICE_NOT_FOUND`）、`GET /invoices`。
- 抬头不合法返回 400 `INVOICE_TITLE_INVALID`，`details.fields` 是出错字段名数组（`name`、`taxNo`、`special`、`mobile`、`email`、`address`、`phone`、`bankName`、`bankAccount`），一次列全。注意：地址接口的 `details.fields` 是“字段 → 文案”的对象，两者形状不同。

### 3.9 上传图片（评价、售后凭证、投诉证据、头像）

用**预签名 PUT**：先调签发接口（`POST /reviews/media-uploads`、`POST /aftersales/evidence-uploads`、`POST /cs/complaints/evidence-uploads`、`POST /account/avatar-uploads`）拿到上传地址、要带的请求头和 `fileKey`，再把文件内容 PUT 到那个地址，最后在业务请求里提交 `fileKey`。

小程序里 `wx.uploadFile` 只能发 multipart POST，用不了；要读出文件内容后用 `wx.request` 发 PUT（`data` 传 ArrayBuffer，请求头照签发接口返回的带）。

**头像**（cn-#160）：

1. `POST /account/avatar-uploads`，传 `{ contentType, contentLength }`（压缩后的真实值）。支持 `image/jpeg`、`image/png`、`image/webp`，不超过 2 MB。返回 `{ key, uploadUrl, expiresAt, headers }`，15 分钟内有效。
2. 把图片 PUT 到 `uploadUrl`，类型和大小必须和申请时一致。
3. `PUT /account/profile`，`avatarUrl` 传第 1 步的 `key`。返回的 `avatarUrl` 是完整的公开地址，页面用它显示。用同一个 `key` 重试结果相同。

- 服务端保存时重新编码为 JPEG，去掉拍摄信息，最长边 640 像素。地址支持四档小图。
- `avatarUrl` 不传：头像不变。传 `""` 或 `null`：清空。传当前头像地址：不变。其他地址（外链、别人的图片、商品图）一律 400 `USER_PROFILE_INVALID`。
- 只改头像时可以不传 `nickname`。没有头像时返回 `""`。`GET /auth/session` 不含头像。
- 错误码：未登录 401 `COMMON_UNAUTHENTICATED`；类型不支持 415 `USER_AVATAR_TYPE_UNSUPPORTED`；超过 2 MB 413 `USER_AVATAR_TOO_LARGE`；没上传成功或不是图片 400 `USER_PROFILE_INVALID`。
- 头像在买家接口里只返回给本人，另外后台订单列表给工作人员看（变更 iteration-5 #1076），后端不做内容审核。以后要在评价等处给别人看，先接内容审核。

### 3.10 评价、消息、个人中心

| 场景 | 接口 |
| --- | --- |
| 待评价 | `GET /reviews/pending`（评价邀请目前只发邮件，不进站内信；角标用 `GET /orders/counts` 的 `toReview`） |
| 提交、追评、我的评价 | `POST /reviews`、`POST /reviews/follow-ups`、`GET /reviews/mine` |
| 站内信 | `GET /inbox?category=&unreadOnly=&page=&size=`（`category`：`TRANSACTIONAL` 交易物流、`MARKETING` 优惠活动）、`GET /inbox/{id}`、`GET /inbox/unread-count?category=`、`POST /inbox/read`（`{ ids }`，空为全部已读）、`POST /inbox/read-all?category=`（只标该分类，空为全部） |
| 资料 | `GET /account/profile` → `{ userId, email, nickname, phoneMasked, avatarUrl }`；`PUT /account/profile` 改昵称、头像（见 3.9）。手机号只下发掩码（`138****1234`） |
| 收藏、足迹、到货通知 | `/account/favorites`、`/account/recent-views`、`/account/stock-alerts` |
| 客服 | `POST /cs/cases` 提交咨询、`GET /cs/cases`、`…/replies`；客服电话与时段在 `GET /site/settings` |

## 4. 平台没有的能力

拼团、积分、删除站内信（保留 180 天自动清理）、性别、修改已提交的退货运单号。前端不要留这些入口。

## 5. 联调环境

| 环境 | 地址 | 说明 |
| --- | --- | --- |
| 中国站 staging | `https://www.vsshop.cn`（接口 `https://www.vsshop.cn/api/buyer/v1`，2026-12-26 起小程序用这个；图片与直传 `https://www.vsshop.cn/shop-media/…`；以前存的图片地址仍是 `https://uxapp.yangdy.com/shop-media/…`，照常能打开） | 微信登录、微信支付、开票指向模拟服务，支付宝是沙箱，快递是真实接口。小程序 request 合法域名要有 `https://www.vsshop.cn`（接口与 `wx.request` PUT 直传）；用裸域 `https://vsshop.cn` 调接口现在也通，但正式环境的网关把裸域 301 跳到 www，小程序请统一用 www。门禁在这台机器上跑的时候站点会停约 25 分钟 |
| 真机联调 | 同上，按需临时切换 | 真机的 `wx.login` 要真实小程序 AppID：把测试站的微信登录与微信支付一起临时切到正式，步骤见 `docs/runbook/cn-wechatpay.md`“小程序支付上线” |

## 6. 接口变更时

1. 后端改接口后重新生成契约快照（`./mvnw -pl app verify -Dtest=AppIntegrationTest -Dopenapi.write=true`）与前端类型（`frontend` 下 `npm run api:types`）。
2. 重新生成接口参考：`python3 scripts/docs/gen-buyer-api-reference.py`。
3. 约定有变化时同步改本文。
