# 小程序对接：后端接口缺口与补充方案（C5-3）

- **日期**：2026-12-07
- **来源**：对照小程序 uxapp（`feat/buyer-api-adapter`，`4910207`）`src/services/**` 与页面内 `api.js` 调用的全部接口，和买家接口契约 `frontend/api-client/openapi/buyer.json`（164 个路径）。
- **结论**：D3《移动多端》列的缺口 G1–G10 已随中国站切片 C2–C4 全部落地；主链路（登录、结算、微信支付、订单、售后、地址、发票、评价、活动）都有接口。剩余缺口是四项只读或小改动（B1–B4），外加两项建议小程序隐藏、两项待确认。
- **小程序侧任务**：uxapp 仓库 `Docs/backend-gap-and-miniapp-tasks.md`（`1c770ad`），由小程序侧执行。
- **设计变更**：cn-#56；设计 23 页 §5.11 第 6 条。

## 1. 缺口与方案

| # | 小程序需要 | 现状 | 方案 | 状态 |
| --- | --- | --- | --- | --- |
| B1 | 各状态订单数量（个人中心角标、订单列表页签） | 只能逐个页签调 `/orders?tab=&size=1` 读 `total` | `GET /api/buyer/v1/orders/counts` → `{ waitPay, waitShip, shipped, completed, aftersale }`（子单数，判定与列表页签同一套条件）。待评价数用 `GET /reviews/pending` | 已实现 |
| B2 | 个人信息页的手机号 | `GET /account/profile` 只有昵称与邮箱 | 响应追加 `phoneMasked`（中国大陆手机号 `138****1234`，其他号码只留末两位 `***23`，没有为 null）；明文手机号不下发 | 已实现 |
| B3 | 消息按分类筛选、单条详情 | `/inbox` 只能按未读筛选；没有单条查询 | `GET /inbox`、`GET /inbox/unread-count` 加可选 `category`（`TRANSACTIONAL` / `MARKETING`，其他值 400）；新增 `GET /inbox/{id}`（不是本人的或不存在 404 `COMMON_NOT_FOUND`） | 已实现 |
| B4 | 券详情、券适用商品 | 只有“我的券”列表；搜索只能按活动筛选 | `GET /coupons/{couponId}`（本人的券：列表项字段 + 适用范围摘要 + `qualifyingItemsPath`）；`GET /catalog/search?coupon={templateId}` 只返回该券适用范围内的商品，响应带 `coupon { id, label }`；券模板是草稿（未启用）或不存在时结果为空，已暂停、已结束的仍给范围 | 已实现 |

实现要点：

- **B1**：`BuyerOrderApi.counts(userId)`，一次按状态分组计数加一次售后计数；售后条件与 `BuyerOrderTab.AFTERSALE` 相同（`aftersale_status` 或 `refund_status` 不为 `NONE`）。
- **B2**：`BuyerApi.BuyerView` 末尾追加 `phoneMasked`（保留旧构造器），掩码在用户模块做，接口层不接触明文。
- **B3**：`InboxApi` 加带 `category` 的 `list` / `unreadCount` 与 `get`；不加索引（按收件人的现有索引已把范围收窄到单个买家，保留 180 天）。
- **B4**：营销 `PromotionQueryApi.couponQualifyingScope(templateId)` 复用活动范围视图与搜索的 `PromotionScopeFilter`；`SearchQuery` 末尾追加 `couponTemplateId`（保留旧构造器）；`promotion` 与 `coupon` 同时传 400。草稿模板不给范围；已暂停、已结束的模板仍给（已发出的券在有效期内照常可用，计价取候选券不看模板状态）。`qualifyingItemsPath` 为 `/search?coupon={templateId}`，与活动详情同一写法。

## 2. 不由后端补的

| 项 | 处理 |
| --- | --- |
| 拼团、积分、删除消息、性别 | 平台没有这些能力，小程序隐藏入口（消息保留 180 天自动清理） |
| 修改退货运单号 | 没有单独接口；小程序先隐藏入口。重复提交 `return-shipment` 的行为未核实 |
| 款内全部变体的价格库存一次返回、购物车行带款 id | 小程序现在各多一次请求能用；联调后看性能再定 |
| 分类页运营横幅 | 没有数据来源，小程序区块留空 |

## 3. 待用户确认

| 项 | 说明 | 建议 |
| --- | --- | --- |
| 头像存服务端 | 设计里 `UpdateProfileCommand.avatarUrl` 为“一期不支持”；要做需要上传接口、公开存储与图片审核 | 一期不做，小程序头像只存本机（微信 `chooseAvatar`）；需要在评价等处展示头像时再做。**2026-12-30 已做（cn-#160）**：上传与保存见 `docs/api/README.md` 3.9；只给本人看，没有图片审核 |
| 真机联调环境 | m6 的中国站 staging 只在 Tailscale 内可达、http、微信走模拟服务；真机要公网 https 入口与真实小程序 AppID、密钥 | 等 C5-1e 阿里云环境；提前联调可经 Cloudflare Tunnel 给 m6 开入口（需用户批准） |

## 4. 验证

- 单测：`OrderControllerTest`、`BuyerProfileAndStatusRulesTest`、`ProfileControllerTest`、`InboxControllerTest`、`QualifyingScopeTest`、`SearchPromotionFilterTest`、`CouponControllerTest`。
- 集成测试：`TradeFlowIntegrationTest`（订单数量与各页签 total 一致）、`PrivacyRightsIntegrationTest`（站内信分类与单条、别人的 404）、`TradeChainIntegrationTest`（券详情、按券搜索、与 promotion 同传 400）；OpenAPI 快照已更新。
- 小程序侧在 B1–B4 合并并部署 m6 后接入。
- 对接文档：`docs/api/README.md`（对接指南）、`docs/api/buyer-api-reference.md`（全部买家接口的入参与返回，生成）；同步一份到 uxapp `Docs/backend-api/`。
