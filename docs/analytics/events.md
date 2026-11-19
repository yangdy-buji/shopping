# 埋点事件字典（GA4 推荐电商事件）

依据：买家端前端架构 §8；隐私与合规（美国）“前端与第三方”；用户决定 #5（厂商中立的同意层与 dataLayer，GA4 衡量 ID 为配置、默认关闭，遵守 GPC，同意前不加载统计脚本，埋点不含个人信息）。实现：`frontend/buyer-web/src/lib/analytics.ts`（白名单与队列）、`components/consent/*`（同意层、GA4 加载器、页面级埋点）。

## 加载与发送规则

| 规则 | 实现 |
| --- | --- |
| 同意前不加载任何统计脚本 | `AnalyticsLoader` 只在“已同意分析 + 配置了衡量 ID（sys_config `web.ga4.measurement-id`）+ 不在 `/checkout`、`/pay`”时注入 gtag.js |
| Consent Mode v2 | 默认 ad_storage / ad_user_data / ad_personalization / analytics_storage 全部 denied，同意分析后只把 analytics_storage 更新为 granted；关闭 Google signals 与广告个性化 |
| GPC | `navigator.globalPrivacyControl` 为真时广告类恒关闭；分析类仍须买家主动同意 |
| 撤回 | 偏好中心取消分析 → `ga-disable-{ID}`、consent update denied、清 `_ga*` Cookie、丢弃未补发队列 |
| 支付路由 | 事件写 sessionStorage 队列（最多 20 条），离开支付路由、gtag 加载后补发 |
| 去重 | purchase 按子单号、refund 按售后单号，同一浏览器只发一次（localStorage 最近 50 个键） |
| 无个人信息 | 参数白名单（下表）；字符串值命中邮箱或美国电话形态时丢弃；不发 user_id、商品标题 |

dataLayer 同时写 GTM 风格对象 `{ event, ecommerce }`（先推 `{ ecommerce: null }` 清空），gtag 已加载时再调用 `gtag('event', name, params)`。

## 允许的参数

- 事件级：`currency`、`value`、`transaction_id`（子单号）、`item_list_id`、`item_list_name`、`payment_type`、`items`
- 商品级：`item_id`（offerId）、`price`、`quantity`、`item_category`（类目名）、`index`、`item_list_id`

## 事件

| 事件 | 触发点 | 参数 |
| --- | --- | --- |
| view_item_list | 类目列表页、搜索结果页（有结果时，`TrackEvent`） | item_list_id（`category_{id}` / `search_results`）、item_list_name（类目名 / “Search results”，不含搜索词）、currency、items[item_id, price, index, item_category?, item_list_id] |
| view_item | 商品详情页 | currency、value、items[item_id, price, quantity=1] |
| add_to_cart | 详情页“Add to cart”成功后 | currency、value、items[item_id, price, quantity] |
| begin_checkout | 购物车“去结算”创建结算会话成功后（结算页是支付路由，不在结算页记） | currency、value（预估小计）、items[item_id, price, quantity] |
| add_payment_info | 结算页生成支付确认令牌后（入队，离开支付路由后补发） | currency、value（应付）、payment_type=`CARD` |
| purchase | 支付结果页状态 SUCCEEDED，每个子单一条（入队，离开后补发） | transaction_id（子单号）、currency、value（子单应付）、items[item_id, price, quantity] |
| refund | 售后详情状态 REFUNDED（买家打开时） | transaction_id（子单号）、currency、value（本次退款合计）、items[item_id, quantity] |

## 已知限制与后续

- purchase / refund 的口径以服务端 Measurement Protocol 为准（设计 §8）：需要 GA4 API secret 与 client_id 传递方案，待 GA4 账号到位后由后端补齐（设计变更 iteration-4 #82）；当前浏览器侧事件只覆盖买家打开结果页 / 售后详情的情况。
- web-vitals 真实用户数据上报 GA4 随 GA4 账号到位后接入。
- 首页楼层暂未记 view_item_list。

## PostHog 漏斗事件（平台 SPI K2）

规格：引流页「交易漏斗分析」（`docs/design/01-总纲/19-引流与流量分析.md`）；计划 `docs/plans/platform-spi-wave3.md` K2。与上面的 GA4 事件**并存、口径各自独立**（待定 K2-3：是否下线 GA4 上线后再定）。

### 事件与属性

| 步骤 | 事件 | 产生方 | 属性（键：类型） |
|---|---|---|---|
| 1 到达 | `session_started` | 前端（每个浏览器会话一次） | landing_type：home / product / category / campaign / search / other；utm_source、utm_medium、utm_campaign、utm_content：token；source_class：organic / social / referral / direct / campaign；is_returning：bool |
| 2 浏览商品 | `product_viewed` | 前端（商品详情） | product_id：id；category_id：id（详情页数据暂无，不带）；price：number；in_stock：bool；fulfillment_type：physical / voucher / credential / service_appointment |
| 变点 | `out_of_stock_viewed` | 前端（详情页无货） | product_id：id |
| 3 加入购物车 | `cart_item_added` | 服务端（`CartItemAdded` 监听；游客由 web-buyer 记） | offer_id、product_id：id；quantity、cart_amount：number |
| 4 进入结算 | `checkout_started` | 服务端（结算会话创建成功） | item_count、amount：number；logged_in：bool |
| 5 填写地址 | `shipping_info_added` | 服务端（带地址创建结算或选地址成功，同会话同地址一次） | state：两位州码（不送详细地址）；freight、tax：number |
| 6 提交订单 | `order_submitted` | 服务端（`OrderCreated` 监听） | payment_method：card / paypal / wallet / bank / none / unknown（提交接口记下、转发时补）；amount、discount：number |
| 7 支付成功 | `order_paid` | 服务端（`OrderPaid` 监听） | order_no：id；pay_amount：number；attributed_source：token（K1 最后非直接归因，无为 unknown） |
| 8 发货 / 签收 | `order_shipped` / `order_delivered` | 服务端（履约事件监听） | hours_since_paid：number |
| 变点 | `checkout_error` | 服务端（结算创建、操作、提交失败） | error_code：错误码 |
| 变点 | `payment_failed` | 服务端（`PayFailed` 监听） | error_code：错误码 |
| 变点 | `search_no_result` | 服务端（搜索无结果） | term_hash：SHA-256（小写去空白的词，搜索词可能含个人信息，只送哈希） |

类型：token = `^[a-z0-9._-]{1,64}$`；id = `^[0-9A-Za-z_-]{1,40}$`；number 发 JSON 数字；bool 发 true / false。不在白名单的键丢弃，值类型不符或像邮箱、电话的丢弃（前端 `src/lib/posthog.ts`，服务端 `EventPropertyGuard`）。

### 发送方式

- 前端：不引 posthog-js SDK（会写 ph_* Cookie / localStorage、拉远程配置与 flags、体积大），`src/lib/posthog.ts` 手写客户端直接 `POST {host}/batch/`（text/plain 免预检、keepalive、不带本站 Cookie），只发上表三个浏览事件；`components/consent/posthog-loader.tsx` 按条件激活。配置来自 `GET /api/buyer/v1/site/settings` 的 `posthogHost`、`posthogKey`（开关 `analytics.posthog.browser`）。
- 服务端：关键事件先写分析模块发件箱 `ana_event_outbox`，worker 经接入包 `shop-plugin-analytics-posthog` 批量转发（开关 `analytics.posthog`），不受广告拦截影响、可与数据库对账；分析服务不可用不影响交易。

### distinct_id 与 $identify

- 游客：第一方匿名 id `yy_aid`（HttpOnly，前端经 `GET /api/buyer/v1/analytics/aid` 取；没有时前端不发任何事件）；已登录：`u_<用户 id>`。
- 登录时服务端发 `$identify`（distinct_id = `u_<id>`，`$anon_distinct_id` = yy_aid），把登录前的浏览事件关联到用户。

### 同意与隐私

- PostHog 是第三方：**先同意制**（用户决定 K1-1）——只在买家已同意分析时发送；前端还要求不在结算 / 支付路由与私有令牌路由；服务端转发前按用户模块的同意状态复核，未同意的事件不发送（置 DROPPED）。
- 事件里不带姓名、邮箱、电话、详细地址（只到州）、商品标题与搜索原词；会话回放一期不做（开关 `analytics.posthog.replay` 预留）。
