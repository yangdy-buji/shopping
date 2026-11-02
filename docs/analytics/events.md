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
