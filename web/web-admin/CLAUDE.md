# web-admin — 管理后台接口 /api/admin/v1

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
管理后台接口 /api/admin/v1。详见设计分页：16-工程与规范/02-API 与鉴权规范；02-角色与交互/02-管理后台（一期）。

## 包结构
- `com.yuanyuan.web.admin.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.web.admin` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.web.admin.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `/api/admin/v1/auth`：`login`（密码 + TOTP；未绑定时返回 MFA_ENROLL_REQUIRED）、`mfa/enroll`、`password`、`logout`；`/api/admin/v1/session`
- 员工经 Passport 登录（变更 5-#785，`STAFF_AUTH_MODE=PASSPORT`）：`auth/config`（模式与应急开关）、`auth/passport/start`（限流，PKCE + state 绑定浏览器）、`auth/passport/callback`（换码、校验 ID Token、`StaffDirectoryApi.resolveForLogin`、权限取自令牌 `permissions`）、`auth/passport/events`（接收 `secevent+jwt` 安全事件，`jti` 去重，向 Passport 重取成员后同步并删会话，CSRF 豁免、凭签名）。LOCAL 模式这些接口 404。应急登录仍走 `auth/login`，会话 `breakGlass=true`，前端顶部红色告警条。运维见 `docs/runbook/passport-staff-login.md`
- OIDC 客户端 `auth/PassportOidc`（授权请求、回调换令牌与 ID Token 校验、安全事件验签、退出）；发现文档与 JWKS 缓存、HTTP 收发与 JSON 解析在 `auth/PassportTransport`（iteration-5 #896 拆出，PassportOidc 构造时建唯一实例、共用同一个 RestClient；三项缓存与 JWKS 双检锁同在该类）。测试：`PassportLoginControllerTest`、`PassportEventControllerTest`；app `PassportLoginIntegrationTest`、`PassportEventIntegrationTest`
- 会话不跨登录模式（`auth/StaffSessionModeGuard`，排在 AccessInterceptor 之前）：PASSPORT 模式只认 `shop.authMode=PASSPORT` 或 `shop.breakGlass=true` 的会话，LOCAL 模式只认本地会话（无该属性按本地）；不符合的吊销 auth_session 并作废会话，本请求按未登录（受保护接口 401，公开接口照常）。客服坐席列表（`cs/CsSettingsAdminController`）同步 Passport 成员时，同步成 DISABLED 或角色指纹变化即经 `StaffSessionRevoker` 删会话
- `/api/admin/v1/system`：员工账号、角色、权限点、审计日志
- `/api/admin/v1/inventory`（`inventory:adjust`）：`warehouses`、`stocks`（keyword：数字匹配 offerId / productId，否则经商品模块按标题 / sellerSku 解析为 offerIds）、`stocks/{offerId}/safety-stock`、`adjustments`（提交幂等键 requestId 或 Idempotency-Key）、`adjustments/{no}/confirm`、`adjustments/{no}/cancel`、`logs`；写操作与审计（inventory:adjustment:submit / confirm / cancel、inventory:safety-stock）用 TransactionTemplate 放在同一事务；sellerSku / title 由控制器经 OfferInternalApi.batchGetOfferSnapshot 补充；stockAlertSubscribers 随用户模块到货提醒交付，当前为空
- `/api/admin/v1/inventory`（`WarehouseAdminController`，权限点 inventory:warehouse，读接口也对 inventory:adjust 开放；迭代 2 切片 1）：`warehouses/{id}`（详情含配送区域与服务能力）、`POST warehouses`（幂等键：编码）、`PUT warehouses/{id}`（version）、`warehouses/{id}/status`、`warehouses/{id}/service-areas`、`warehouses/{id}/service-capabilities`、`sourcing/rule-chain`（GET / PUT，version）、`sourcing/simulate`（单笔或 historyDays 批量，rules 试算不保存）、`sourcing/logs`、`allocations/reallocate`（改派，requestId 或 Idempotency-Key）；审计 action inventory:warehouse:* / inventory:sourcing:rule-chain / inventory:allocation:reallocate。响应 record 以 Warehouse / Sourcing 前缀命名
- `/api/admin/v1/fulfillment/freight-templates`（`FreightTemplateAdminController`，权限点 fulfillment:setting）：列表、新建、`PUT {id}`（version）、`{id}/disable`；金额 `FreightMoney`；审计 fulfillment:freight-template:save / disable
- `/api/admin/v1/fulfillment`（`fulfillment/ShippingCenterAdminController`，迭代 3 切片 1，权限点 fulfillment:ship；风控解除 fulfillment:risk_review）：`deliveries?tab=`（打单队列含失败原因、待交接、商家配送各页签）、`orders/{orderNo}/packages`、`orders/{orderNo}/delay-notices`、`labels/batch`（批量打单，含拆包 / 箱规 / 称重覆盖）、`labels/merge` + `label-batches/{batchNo}`（合并 PDF，鉴权下载、no-store）、`packages/{no}/void`、`outbound/scan`、`handovers`（POST / GET）、`deliveries/{no}/ship-by`、`deliveries/{no}/risk-release`、商家配送 `carriers`、`deliveries/{no}/ship`、`tracking-imports`（CSV 文本）、`packages/{no}/tracking`；审计 action fulfillment:*；响应 record 以 Ship 前缀命名
- id 与数量在 JSON 中以字符串收发（API 规范 §2）
- `/api/admin/v1/prices`（`PriceAdminController`，权限点 product:price；审批同一权限点，后端禁止审批自己的改价）：`offers/{offerId}`（有效价、划线价、价格行、参考价）、`offers/{offerId}/logs`、`offers/{offerId}/strike-evidence`、`changes`（改价，body 带 requestId 幂等键）、`changes/preview`、`changes/{requestId}/confirm`、`sales`、`sales/{priceId}/cancel`、`msrp`、`msrp/{priceId}/verify`、`approvals`、`approvals/{id}`、`guardrails`（GET / PUT）。商家视角 seller_id = `MerchantApi.SELF_SELLER_ID`；写操作与 `AuditApi.record` 在同一事务（TransactionTemplate），`sales` 例外（护栏触发时改价单须提交保留，审计在其后单独事务）。金额 DTO `PriceMoney`（amount 字符串，最多 2 位小数，只收 USD）；响应 record 以 Price 前缀命名，避免 OpenAPI schema 重名
- `/api/admin/v1/catalog`（`product:category`；类目树、模板、属性、品牌的读接口也对 `product:offer` / `product:review` 开放）：后台类目、类目属性模板、属性、品牌、前台类目及绑定
- `/api/admin/v1/product-library`（`product:offer`；停产与封禁为 `product:review`）：款、产品、先匹配（match）、新产品提交与修改建议、商品图片预签名上传（`media/uploads`）
- `/api/admin/v1/offers`（`product:offer`，商家视角 sellerId = 1）：offer 列表 / 编辑页（含上架前置条件原因 `blockers`）/ 保存 / 上下架、保修条款、品牌授权提交
- `/api/admin/v1/product-reviews`（`product:review`）：产品提交审核（发品协议的多变体提交按 sellerSku 绑定各自变体）、offer 内容审核、品牌授权审核、封禁与解封
- 商品写接口经 `product/ProductAdminSupport.audited`：业务调用与 `AuditApi.record` 在同一事务（TransactionTemplate）提交，action 形如 `product:offer:save`；JSON 中 id 一律字符串
- `/api/admin/v1/listing`：发品提交记录列表 / 详情（listing:submission 或 product:review）、驳回 / 通过（product:review；驳回联动产品提交，通过联动命中产品库 offer 的内容审核）、`POST validate`（与开放接口同一校验器，供商品表单复用；listing:submission 或 product:offer）。响应 record 以 Listing 前缀命名（ListingSubmissionItem、ListingOfferItem…），避免与商品审核的 SubmissionItem / OfferItem 在 OpenAPI 中重名
- `/api/admin/v1/system/open-api-keys`：发品协议 API Key 列表、签发、吊销、轮换（open:manage）
- `/api/admin/v1/risk`（`risk/RiskAdminController`，risk:manage）：`blocks`（列表 / 加入，幂等键 requestId 或 Idempotency-Key）、`blocks/{id}/remove`、`configs`（GET 含默认值）、`configs/{key}`（PUT）、`decisions`；审计在用户模块 RiskAdminApi 内与写操作同事务。响应 record 以 Risk 前缀命名
- `/api/admin/v1/orders`（`trade/OrderAdminController`，trade:order:read）：运营视角订单查询（`orderNo` 按前缀判断：S 子单、P 父单、纯数字为后几位，变更 iteration-5 #1075；买家 id、状态、时间）、`orders/{orderNo}`（收货人默认脱敏，持有 user:read 显示明文）、`orders/{orderNo}/logs`；`/api/admin/v1/purchase-limits`（product:offer，商品编辑页限购设置，审计在交易 PurchaseLimitApi 内同事务）。响应 record 以 Order / Limit 前缀命名。迭代 3 切片 4（trade:order:operate）：`orders/{orderNo}/force-close`、`/cancel`、`/complete`、`/postpone-completion`（原因必填，审计在交易内同事务）、`orders/parents/{parent}/address-change/preview` 与 `/address-change`（Idempotency-Key）；详情追加 subText、timeline
- `/api/admin/v1/search/ops`（search:ops，`cms/SearchOpsAdminController`，切片 U2）：同义词（含 `synonyms/apply` 重建）、`term-rules`、`hot-terms`、`suggest-terms`（含 `sync`）、`query-report`、`status`、`sitemap/regenerate`；写操作记审计
- `/api/admin/v1/cms/home`（cms:home）：楼层列表、新建、编辑（version）、`publish`、`offline`、`order`、`preview?at=`
- `/api/admin/v1/search/index`（system:config，记审计）：状态、`rebuild`（异步，202；已有重建在进行时 409）、`products/{id}/reindex`。部署后的首次全量重建由 worker 自动触发（search 的 `IndexBootstrapJob`），无需在这里手动执行
- `/api/admin/v1/settlement/ledger`（settlement:read，只读）：`journals?bizNo=&bizType=`、`balances?accountPrefix=&asOf=`、`daily-summary?businessDay=`、`revenue-recognition?orderNo=`（迭代 3：子单收入确认核对，无凭证 404）；金额 `MoneyJson`（amount 字符串）
- `/api/admin/v1/settlement/tax-recalc`（`TaxRecalcAdminController`，settlement:read，只读；迭代 2 切片 5）：降级估算税的补算记录（status、orderNo 子单或父单、state、paidFrom / paidTo、分页）与 `summary`（笔数、待补算、已重算，估算 / 重算 / 差异合计）；数据来自交易 TaxRecalcQueryApi
- `/api/admin/v1/reports`（`report/ReportAdminController`，settlement:read；迭代 4 切片 1）：`finance/sales-tax?from=&to=&granularity=MONTH|DAY`、`finance/daily-revenue`、`finance/ledger-balances`（JSON，含交叉核对与借贷平衡）、`finance/{sales-tax|daily-revenue|ledger-balances}.csv`（no-store，X-Content-SHA256，审计 report:finance:export 与审计同一事务；借贷不平 500 REPORT_LEDGER_UNBALANCED）、`reconciliation?businessDay=`（每日对账差异汇总与连续零差异天数）；数据来自 report 的 FinanceReportApi / ReconciliationApi；DTO 以 Report 前缀命名
- `/api/admin/v1/aftersales`（`aftersale/AftersaleAdminController`，aftersale:handle，验收另开放 aftersale:inspect；迭代 3 切片 3）：队列与列表（queue）、详情、`{no}/refund-preview`、`approve`、`reject`、`negotiate`、`inspect`、`seller-refunds`、`on-behalf`（force 需 aftersale:force_refund）、`{no}/retry-refund`、`{no}/replay-timeout`、`timeout-configs`（GET / PUT system:config）、`buyers/{id}/refund-risk`、`buyers/{id}/refund-abuse`；写操作与 AuditApi 同一事务（TransactionTemplate），响应 record 以 Afs 前缀命名
- `/api/admin/v1/promotion`（`promotion/PromotionAdminController`，迭代 3 切片 2）：`promotions`（列表 / 详情 / 新建 / 修改 / `{id}/status`）、`templates`（同上）、`issues`（发券，promotion:issue）、`coupons`（查询）与 `coupons/{id}/void`（promotion:issue）、`codes`（生成 / 列表 / `{id}/disable`）、`code-batches/{batchNo}/codes.csv`、`stats`；其余为 promotion:manage。写操作与审计同一事务（promotion:*）；DTO 以 Promo 前缀命名（`PromotionAdminDtos`）
- `/api/admin/v1/cs`（`cs/CsAdminController`，迭代 3 切片 5）：`cases`（统一队列，按处理时限排序；statuses / types / sla = BREACHING / BREACHED / mine / keyword）、`cases/{caseNo}`（详情 + 侧栏，每次查看记审计 cs:case:view）、`cases/{caseNo}/assign|transfer|notes|status|resolve|reopen|link`（cs:case）；`compensations`（POST 发起 GOODWILL，cs:compensation，requestId 幂等）、`compensations`（GET / `{no}`）、`compensations/{no}/approve`（cs:compensation:approve，approverMaxLevel 由权限点换算：approve → 3，#126）、`compensations/{no}/payout`（cs:compensation:payout）、`compensation-rules`（只读）；写操作与审计（cs:case:* / cs:compensation:*）同一事务。侧栏由 `cs/CsSidebarAssembler` 聚合：订单（OpsOrderApi.detail）、包裹（FulfillmentApi.listPackages）、售后（AftersaleQueryApi）、赔付（OpsCaseApi.listCompensations），姓名 / 电话掩码、无街道、邮编前 3 位、邮箱掩码，分区失败标 unavailable。DTO 以 Cs 前缀命名
- `POST /api/admin/v1/cs/tool-sidebar/{provider}`（`cs/ToolSidebarController`，`@PublicEndpoint`，CsrfFilter 精确豁免）：外部客服工具侧栏，经 cs → channel-open 验签（失败 401），返回同一份脱敏侧栏，审计 cs:sidebar:tool-view（accountType SYSTEM）
- `/api/admin/v1/supply/manual`（`supply/ManualSupplyAdminController`，平台 SPI 计划 S4，权限 supply:operate，platform-spi #358）：`purchase-orders?tab=AWAITING_ACCEPT|AWAITING_SHIPMENT|SHIPPED`、`purchase-orders/{poNo}`（收件人掩码）、`purchase-orders/{poNo}/ship-to`（明文，审计 supply:manual:view-ship-to）、`carriers`（履约承运商字典）、`purchase-orders/{poNo}/accept|ship|delivered|reject`、`stock`（人工货源库存录入）；写操作带 Idempotency-Key，成功后写审计（业务在供应链自己的事务里，接单还要事务外续传，审计单独记录）。录运单时校验承运商编码在字典里。响应 record 以 Manual 前缀命名
- `/api/admin/v1/supply`（平台 SPI 计划 S8，platform-spi #390–#399；S4 的 `SupplyAdminController` 拆入下列控制器，原路径、operationId、`Sup*` schema 名不变）：读 supply:read（持 manage / operate 也可读），维护 supply:manage，处理 supply:operate；写操作带 Idempotency-Key、成功后经 `supply/SupplyAdminSupport` 写审计 `supply:*`
  - `SupplierAdminController`：`suppliers`（列表 / 新建，可带 virtualWarehouse 一键建 SUPPLIER 虚拟仓）、`suppliers/{id}`（PUT 修改，version）、`suppliers/{id}/status`、`supplier-warehouses`（虚拟仓下拉）、`suppliers/{id}/connections`（列表 / 登记）、`suppliers/{id}/available-connections`（部署配置里未占用的连接）、`suppliers/{id}/connections/{rowId}`（PUT 引用名、限流、日预算）与 `/status`
  - `SourceCatalogAdminController`：`source-products`（列表，可按 curationStatus / 登记）、`catalog/search`（目录搜索，manage）、`catalog/import`（加入候选）、`catalog/{id}`、`catalog/{id}/checks`（自动校验）、`catalog/{id}/approve|reject`、`catalog/listing-categories`、`catalog/{id}/listing-draft`（listing-md/v1 草稿）、`catalog/{id}/listing-submissions`（`ListingProtocolApi.submit` 工作台导入，不直接建商品）
  - `BindingAdminController`：`bindings`（offerId 或 supplierId 列表 / 绑定）、`bindings/{id}/unbind`
  - `PurchaseOrderAdminController`：`purchase-orders/board`、`purchase-orders`、`purchase-orders/{poNo}`（只读，收件人掩码）
  - `SupplyExceptionAdminController`：`exceptions`、`exceptions/{id}`、`exceptions/{id}/claim|resolve`（operate）
  - `DeliveryIssueAdminController`：`delivery-issues`（直发发货单待办，履约 `DropshipIssueApi`）、`delivery-issues/{deliveryNo}/retry-handoff|resolve`（operate）
  - `CarrierMappingAdminController`：`carrier-mappings`（列表 / 保存，编码须在履约承运商字典）、`carrier-mappings/carriers`
  - `SupplyHealthAdminController`：`health`（连接健康 + 运行时近一小时调用量与失败率，按接入包）
  - 测试 `supply/SupplyAdminControllerTest`（写接口不接受 supply:read 的反射守护、发品草稿、包匹配）；HTTP 403 与掩码见 app `SupplyAdminHttpIntegrationTest`
- `/api/admin/v1/ops/event-dead-letters`（`system/EventDeadLetterAdminController`，权限 system:job，变更 iteration-5 #822）：事件死信列表（分页，最近被放弃的在前；不返回事件正文）、`{id}/requeue`（放回事件发布登记，与审计 `system:job:event-requeue` 同一事务；不存在 404、已重投 409）。读写经 shop-common 的 `EventDeadLetterStore`（infra 表只有 common / app 能访问，不走 platform-config）；页面是 admin-web 定时任务页的“事件死信”页签
- 每个接口必须声明 `@RequirePermission`、`@StaffOnly` 或 `@PublicEndpoint`，否则默认拒绝（AccessInterceptor）；会话空闲 30 分钟 / 绝对 12 小时，Cookie `SHOP_ADMIN_SID`；员工的商家视角固定 seller_id = 1

## 测试
- 单测：`promotion/PromotionAdminControllerTest`、`cs/CsSidebarAssemblerTest`（脱敏与分区降级）、`aftersale/AftersaleAdminDtosTest`（入参转换，非法数量 400）、`fulfillment/ShippingCenterAdminControllerTest`（warehouseId 非法 400）
- 集成：财务报表、CSV 审计与对账接口见 app 的 `FulfillmentReturnChainIntegrationTest`；订单查询与限购设置见 app 的 `TradeFlowIntegrationTest#purchaseLimitBlocksSubmitAndAdminSeesOrders`；税务补算差异见 `TradeFlowIntegrationTest#estimatedTaxIsRecalculatedWhenEngineIsBackAndDifferenceIsReported`；账本与建仓、商品、运费模板的真实链路见 `TradeChainIntegrationTest`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、user、merchant、product、inventory、search、listing、trade、promotion、payment、aftersale、fulfillment、cs、settlement、notification、report、analytics、supply（S4）。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: web-admin）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不编排资金链路（由交易模块 CheckoutApplicationService 完成）；不另写一套可执行操作判定，原样透传各领域 ActionPolicy

## 迭代 4 切片 2
- `/api/admin/v1/payment/disputes`（`payment/DisputeAdminController`，payment:dispute；接受拒付 payment:dispute:accept）：列表（status、keyword）、`evidence-fields`、`{no}`（详情）、`PUT {no}`（指派与备注）、`PUT {no}/evidence`（草稿）、`POST {no}/evidence/submit`、`POST {no}/accept`（发起）、`POST {no}/accept/review`（复核，复核人 ≠ 发起人）；审计 action payment:dispute:*（证据只记字段名）；DTO 以 Dispute 前缀命名
- 发货中心页签追加 DISPUTE_HOLD

## 迭代 4 上线前收尾 A（变更 iteration-4 #123）
- `/api/admin/v1/aftersales/on-behalf`（force）改调 `requestForceRefund`：响应 `AfsResult` 追加 reviewNo / reviewStatus（PENDING 时 aftersaleNo 为空）；`GET /aftersales/force-refund-reviews?status=`（AfsForceRefundReview，reviewable = 待复核且非本人发起）、`POST /aftersales/force-refund-reviews/{no}/review`（{approved, remark}），均需 aftersale:force_refund；审计 aftersale:force-refund:request / aftersale:force-refund / aftersale:force-refund:review（被拒的复核也记）

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #134）
- `POST /api/admin/v1/payment/disputes/{no}/evidence/assemble`（payment:dispute）：`payment/DisputeEvidenceAssembler` 聚合交易（父单下子单与行、收货快照）、履约（正向包裹、签收证明）、客服（工单摘要）、退款政策链接（法律页面开关开启时）→ Stripe 证据字段；默认只补空字段，overwrite = true 覆盖；返回 filledFields 与 unavailable；审计 payment:dispute:evidence_assemble 只记字段名。草稿含收件人姓名、邮箱、完整收货地址（Stripe 物流证据需要），不含电话
- 测试 `payment/DisputeEvidenceAssemblerTest`

## 2026-11-02 全面 review（分支 refactor/review-edge）
- 缺陷修复：发货中心 `deliveries` / `handovers` 的 warehouseId、售后代客创建 / 卖家主动退款的 quantity 非法时由 500 改为 400（COMMON_INVALID_ARGUMENT）
- 拆分（行为、路径与 OpenAPI schema 不变）：`aftersale/AftersaleAdminDtos`、`price/PriceAdminDtos`、`product/ProductLibraryDtos`（请求 / 响应 record 与入参转换移出控制器）；
  `payment/DisputeEvidenceAssembler.build` 按证据分段拆为私有方法
- 分页：PageQuery 统一上限 200（超出 400）；部分接口另按 100 截断（`Math.min(size, 100)`），两种口径并存，未统一（改变对外行为）

## review 跟进 B 资金正确性（变更 iteration-4 #185）
- `/api/admin/v1/payment/refund-exceptions`（`payment/RefundExceptionAdminController`，payment:refund:exception）：`GET`（status = OPEN / RESOLVED）、`POST {id}/resolve`（{action, remark}，备注必填）；审计 payment:refund-exception:resolve（支付侧执行后单独事务记录，失败也记）；DTO 以 RefundException 前缀命名。集成测试见 app `PaymentFlowIntegrationTest` Order 12

## review 跟进 D（2026-11-02，变更 iteration-4 #205）
- 分页 size 上限由 `PageQuery`（100，超限截断）统一处理，接口层不再写 `Math.min(size, 100)`；库存关键字查 offer 按 100 翻页取最多 200 个

## 代码质量 · 枚举化（2026-11-02，变更 iteration-4 #213、#214）
- 保存 offer（fulfillmentType、deliveryModes）与运费模板（deliveryBy）的请求体保持 string，控制器用 `FulfillmentType.parse` / `DeliveryBy.parse`（忽略大小写）解析，非法值分别 PRODUCT_NOT_SUPPORTED_YET、COMMON_INVALID_ARGUMENT、FUL_FREIGHT_TEMPLATE_INVALID；响应（OfferItem、OfferDetail、FreightTemplateItem、ShipDeliveryRow）为枚举；单测 `product/OfferAdminRequestTest`

## 提示文案 I18N 第二阶段 · Y 组（变更 iteration-4 #270、#271）
- 入参校验文案改为 `MessageText.variant`（`cs/CsAdminDtos.invalid` 收 MessageText）；测试 `AdminMessageTextTest`（反射调用各控制器的解析方法，英文逐字不变、key 正确）

## 一期收尾 · 切片 P（变更 iteration-4 #361–#367）
- `/api/admin/v1/payment/orders`、`/orders/{payNo}`、`/refunds`、`/refunds/{no}`、`/ops-counts`（payment:read）；`/refunds/{no}/retry`、`/refunds/{no}/offline`、`/refunds/{no}/offline/review`（payment:refund:manage，复核人 ≠ 登记人）（`payment/PaymentOpsAdminController`，DTO 以 Pay 前缀命名）
- `/api/admin/v1/payment/reconcile/batches`、`/diffs`、`/counts`（payment:read）；`/runs`、`/diffs/{id}/resolve`、`/diffs/{id}/review`（payment:reconcile）（`payment/ReconcileAdminController`，DTO 以 Reconcile 前缀命名）
- 审计 payment:refund:retry / offline-request / offline-review、payment:reconcile:run / resolve / review（调用后单独事务，失败也记）；operationId 显式命名

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #385–#388）
- `GET /api/admin/v1/dashboard`（`dashboard/DashboardController`，@StaffOnly）：`TodoCatalog` 按权限过滤待办卡片，`TodoAggregator` 并行聚合全部 `TodoCountApi`（单来源 2 秒超时、失败降级不缓存、成功缓存 30 秒）；指标来自 report `OpsDashboardApi`，只给 trade:order:read 或 settlement:read；DTO 以 Dash 前缀命名。单测 `dashboard/TodoAggregatorTest`
- `POST /api/admin/v1/promotion/issues/uploads`（`promotion/IssueFileController`，promotion:issue）：名单 CSV 预签名 PUT；`POST /issues` 的 `PromoIssueRequest` 追加 fileKey（保留 6 参数构造器）
- 物流与发货设置页只用已有的 `/fulfillment/settings*` 接口

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #336）
- `trade/OrderRemarkExportController`：`GET/POST /orders/{orderNo}/remarks`（读 trade:order:read、写 trade:order:operate，审计在交易内）、`GET /orders.csv`（trade:order:read，筛选同订单列表，同步上限 10000 行，掩码、防公式注入，审计 trade:order:export，X-Content-SHA256）

## 一期收尾切片 U（变更 iteration-4 #304、#309）
- `/api/admin/v1/privacy`（`system/PrivacyAdminController`，privacy:handle）：requests（列表 / 详情 / extend / complete / reject / retry / tasks/mark）、holds（列表 / 建立 / release）、consents（记审计 privacy:consent:view）、inventory；写操作审计在用户模块内
- `POST /api/admin/v1/cs/cases/{caseNo}/contact/reveal`（`cs/GuestContactAdminController`，cs:case；理由必填，审计 cs:contact:view）

## 一期收尾切片 F（2026-11-03，变更 iteration-4 #396）
- `/api/admin/v1/system/configs`、`configs/{key}`（PUT）、`feature-flags`、`feature-flags/{key}`（PUT）（`system/ConfigAdminController`，system:config）：带 version 条件更新；修改与审计 `system:config:update`（targetType SYS_CONFIG / FEATURE_FLAG，detail 旧值 → 新值，敏感值掩码）同一事务；DTO ConfigItem / FlagItem / UpdateConfigRequest / UpdateFlagRequest / ConfigChangeResult
- `GET /api/admin/v1/system/flag-status?keys=…`（`system/FlagStatusController`，@StaffOnly，变更 5-#791）：功能开关是否开启，只返回白名单内、请求中的键与 enabled（最多 20 个），判定走 `FeatureFlags.isOn`；后台页面用它显示“未开启”说明。白名单加键时同步 admin-web `src/featureFlags.tsx` 的 KNOWN_FLAGS

## 用户决定落地 · 切片 D（2026-11-03，变更 iteration-4 #400）
- `TodoCatalog` 追加 STOCK_COST_MISSING“库存缺成本”（OPS 组，权限 inventory:adjust，跳转 /inventory；计数来自库存 `InventoryTodoCounts`）

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #70、#72）
- `/api/admin/v1/recalls`（`product/RecallAdminController`，product:review）：`POST`（发起，requestId 或 Idempotency-Key，审计 product:recall:open）、`GET`（列表，status）、`GET {recallNo}`（召回单 + 进度看板：交易 TradeRecallApi.progress 的触达，售后 AftersaleRecallApi.stats 的申请与完成）、`POST {recallNo}/advance`（立即推进触达，审计 product:recall:advance）、`POST {recallNo}/close`（version，审计 product:recall:close）；DTO 以 Recall 前缀命名

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `fulfillment/PickupDeskAdminController`（fulfillment:pickup，cn-#144）：`/fulfillment/pickups` 列表、`stores`、`lookup`（与核销台共用限频）、`{deliveryNo}/ready|label|unavailable|hand-over|record|extend|confirm-expired`；审计 fulfillment:pickup:*（不含取货人信息与取货码）
- `fulfillment/VoucherDeskAdminController`（fulfillment:voucher:redeem）：`/fulfillment/vouchers/stores`、`lookup`、`redeem`、`redemptions/{no}/reverse`、`redemptions`；审计 fulfillment:voucher:redeem / reverse
- `fulfillment/CredentialPoolAdminController`（fulfillment:credential）：`/fulfillment/credentials`（概况）、`imports`（每行一条，offer 须为本商家 CREDENTIAL）、`{offerId}/items`、`items/{poolId}/void`、`failures`、`failures/{orderNo}/retry`；审计 fulfillment:credential:* / fulfillment:virtual:retry
- `fulfillment/StoreAdminController`（merchant:store；列表也对核销与商品编辑开放）：`/merchant/stores`（GET / POST）、`PUT /{id}`；审计 merchant:store:save

## 迭代 5 切片 5B 评价（变更 iteration-5 #53）
- `/api/admin/v1/customer-reviews`（`review/CustomerReviewAdminController`）：`queue`（review:moderate）、列表 / `{id}` / `reject-reasons`（review:moderate 或 review:reply）、`{id}/decision`、`{id}/author-relation`（review:moderate）、`{id}/reply`（review:reply，自营 sellerId = 1）；写操作与审计（review:moderate / review:author-relation / review:reply，targetType CUSTOMER_REVIEW）同事务；DTO 以 Cr 前缀命名
- `TodoCatalog` 追加 CUSTOMER_REVIEW_PENDING（评价待审核与举报，/customer-reviews）

## 迭代 5 切片 5E（变更 iteration-5 #112）
- `GET /api/admin/v1/reports/finance/payment-methods`（settlement:read，`ReportPaymentMethods`：每日 × 渠道 × 支付方式 + 期间合计）与 `finance/payment-methods.csv`（同审计口径）

## 迭代 5 切片 5D 投诉与举报（变更 iteration-5 #91–#93）
- `cs/CsComplaintAdminController`：`/cs/cases/{no}/ruling`（cs:complaint）、`/notice/review|takedown|decision`（举报 cs:complaint 或 cs:ip_notice，侵权通知须 cs:ip_notice）、`/notice/counter`、`/notice/rights-holder-action`、`/notice/counter-contact/reveal`（理由必填，审计 cs:notice:counter-contact:view）、`/legal-hold/release`（cs:ip_notice）；审计 cs:complaint:rule、cs:notice:*、cs:case:legal-hold:release
- 工单详情 `CsCaseDetail` 追加 offerId、complaint（`CsComplaint`）、notice（`CsNotice`）；游客 / 权利人联系方式追加 phone、address
- `TodoCatalog` 追加 COMPLAINT_PENDING_RULING、NOTICE_PENDING_REVIEW、NOTICE_RESTORE_DUE（链接 /cs/complaints）

## 用户决定落地 · 切片 D2（2026-11-03，期初库存，变更 iteration-4 #405）
- `POST /api/admin/v1/inventory/opening-balance`（inventory:adjust）：{warehouseId, lines[{offerId, quantity, unitCost}], remark} → 调用 `StockManageApi.recordOpeningBalance`（每仓一次、当场确认），与审计 `inventory:opening-balance`（detail：仓、行数、合计金额）同一事务；`GET /api/admin/v1/inventory/opening-balance`（已录入列表，AdjustmentRecord）。供 `scripts/ops/init-data.py --opening-inventory` 调用

## 波次 1 遗留修复 W1F（变更 iteration-5 #180、#183、#188）
- `fulfillment/VoucherLookupRateLimiter`：`/fulfillment/vouchers/lookup` 每名员工每分钟 30 次（sys_config web.rate.voucher-lookup.per-operator），超限 429；Redis 故障放行
- `/inventory/opening-balance`（GET / POST）权限改为 inventory:opening-balance
- `TaxRecalcAdminController` 复用 `LedgerAdminController.MoneyJson`（两个同名 record 由 app 的 schema 同名测试查出）

## 迭代 6 切片 6A（变更 iteration-5 #135、#137）
- `fulfillment/ServiceAdminController`（`/service/**`，DTO 前缀 Svc；权限 fulfillment:service:provider / dispatch / technician）；`product/OfferServiceAdminController`（`/offers/{id}/services`）；`POST /aftersales/{no}/redo-service`；待办 WORK_ORDER_UNASSIGNED

## 波次 3 切片 U1（变更 iteration-5 #211）
- 库存列表 `stockAlertSubscribers` 经 `BuyerAssetApi.countWaitingAlerts`

## 切片 U3（变更 iteration-5 #240–#256）
- `system/JobOpsAdminController`（/system/jobs，system:job；审计 system:job:run）、`system/FlowAdminController`（/system/flows，system:config，只读）、`system/NotificationTemplateAdminController`（/notification，notification:template；审计 notification:template:* / notification:mapping:update，DTO 前缀 Notify）、`cms/CmsPageAdminController`（/cms/pages，cms:page；审计 cms:page:*，不记正文）、`settlement/TaxConfigAdminController` + `TaxSettingsValidator`（/tax，tax:config；审计 tax:config:update）；`GET /prices/msrp/pending`；`GET /listing/metrics`

## 波次 3 切片 U4（变更 iteration-5 #270–#277）
- `listing/ListingSkillReleaseAdminController`（`/listing/skill-releases`，listing:skill:release，DTO 前缀 SkillRelease）：`overview`、列表、`{version}/files`、`{version}/archive`、`POST`（暂存）、`{version}/approve|reject|deprecate`；审计 listing:skill:*
- 提交列表参数 overdue；`TodoCatalog` 追加 LISTING_REVIEW_OVERDUE；`ApiKeyItem.idle`

## 功能收尾 C（变更 iteration-5 #350–#374）
- `product/TagAdminController`（/tags，ext:definition、ext:tag）：定义与能力复核、实例打标（商品走 EntityTagApi、订单走 OrderTagApi）、批量、规则、offer 可选属性；审计 ext:*
- `listing/ComplianceRulesAdminController`（/listing/rule-sets、/listing/inspection-cases；listing:rules、listing:inspection）；审计 listing:rules:*、listing:inspection:*
- `cs/CsSettingsAdminController`（/cs/settings，cs:settings）；审计 cs:settings:*；`cases?sla=ESCALATED`
- `PromoScope` 追加 tagCodes、excludeTagCodes；`TodoCatalog` 追加 INSPECTION_CASE_OPEN、RULESET_PENDING_REVIEW、CASE_ESCALATED

## 功能收尾 E（变更 iteration-5 #411、#413）
- `CsSettingsAdminController`：非法优先级、非数字员工 id 返回 400；接口层测试 app `AdminGovernanceHttpIntegrationTest`（连同规则库、巡检、标签退役与批量）

## 一期剩余功能 G（变更 iteration-5 #520–#553）
- `system/JobOpsAdminController`：大盘追加 processedToday、lastProcessed、itemsFailedToday、maxOverdueSeconds、replayable；`POST /system/jobs/{job}/replay`（审计 system:job:replay）
- `system/NotificationLogAdminController`（notification:log）：`/notification/send-log`（审计 notification:log:search）、`/notification/broadcasts`；`NotificationTemplateAdminController` 追加 `/templates/{code}/{channel}/locales`、映射 filterExpr
- `system/ConsentConfigAdminController`（/privacy/consent-config，privacy:handle）：文案变更自动升 site.consent.text-version
- `settlement/TaxConfigAdminController`：tax.fallback.zip-rates、`/tax/code-mappings`（审计 tax:code-mapping:update）
- `price/MsrpEvidenceFiles`：`/prices/msrp/evidence-uploads`、`/prices/msrp/{id}/evidence-url`
- `cs/GuestContactAdminController`：`/cs/cases/{no}/guest-reply`（审计 cs:guest:reply）
- `cms/CmsPageAdminController`：发布带 materialChange；`TodoCatalog` 追加 TAX_NEXUS_ATTENTION、JOB_FAILING

## 买家账号（2026-11-11，变更 iteration-5 #700–#704）
- `/api/admin/v1/buyers`（`risk/BuyerAdminController`，查询 user:read，封禁 / 解封 user:ban）：`POST search`（{email, userId, status, page, size}；条件放请求体，完整邮箱不进 URL；email 精确匹配）、`GET {userId}`（详情 + 操作记录）、`POST {userId}/ban`、`POST {userId}/unban`（{reason, version, requestId}，或 Idempotency-Key）；邮箱只返回掩码；审计在用户模块 BuyerAdminApi 内同事务，封禁提交后吊销该买家全部会话。DTO 以 Buyer 前缀命名（BuyerItem、BuyerDetail、BuyerHistoryItem、BuyerStatusRequest）
- 测试 `risk/BuyerAdminControllerTest`；集成见 app `RiskIntegrationTest#bannedBuyerSessionsDieImmediatelyAndUnbanRestoresSignIn`
- 前端页面 `frontend/admin-web/src/pages/risk/BuyersPage.tsx`（菜单 资金与风控 → 买家账号，/buyers，user:read）

## UAT 对账修复（2026-11-11，变更 iteration-5 #721、#726）
- `report/ConsistencyRecheckAdminController`：`POST /reports/consistency-diffs/checks/{checkNo}/recheck`（payment:reconcile，理由必填；只支持组合 4），逐条审计 report:consistency:recheck 与复核同事务
- `settlement/OpeningValuationAdminController`：`GET / POST /settlement/opening-valuation`（inventory:opening-balance）：试算与补记期初库存估值（金额服务端算，不一致 409 REPORT_OPENING_VALUATION_MISMATCH），审计 settlement:opening-inventory:post 与记账同事务

## 退回签收（2026-11-12，变更 iteration-5 #747）
- `ShippingCenterAdminController` `POST /fulfillment/return-to-sender/receive`（fulfillment:ship，operationId fulfillmentReceiveReturnToSender，审计 fulfillment:return-to-sender:receive）→ `ShipReturnReceiveResult`；扫码出库不再接受退回件

## 按预置角色走查跟进（2026-11-14，变更 iteration-5 #770–#775）
- `dashboard/DashboardController`：经营指标只给 `report:dashboard`；`TodoCatalog` 分组按业务领域，卡片权限点须能打开链接页面（前端按菜单权限拦截无权页面）
- 错误体 message：`/api/admin/**` 按 Accept-Language 可为中文（common `I18nConfiguration.AdminAwareLocaleResolver`，资源 `messages_zh_CN.properties`）；集成测试 app `AdminGovernanceHttpIntegrationTest` Order 5


## 平台 SPI 计划 A2（变更 platform-spi #8）
- `system/BizIdentityAdminController`：`GET /api/admin/v1/system/biz-identities` 业务身份只读列表（权限沿用 system:config；编辑界面在 R6）；测试 app `AdminGovernanceHttpIntegrationTest#bizIdentityRegistryIsSeededListedAndResolvable`

## 平台 SPI 计划 K1：短链管理（变更 platform-spi #412）
- `analytics/ShortLinkAdminController`：`GET /api/admin/v1/analytics/short-links`（最近 100 条，带累计点击）、`POST`（Idempotency-Key，目标须为本站，否则 ANA_TARGET_NOT_ALLOWED）、`POST /{id}/disable`；权限 `analytics:link`（菜单与预置角色在 K3）
- `trade/AdminIdempotency` 改为 public，供其他包复用
- 测试：app `AnalyticsAttributionIntegrationTest#shortLinkRedirects302AndCountsClick`、`#shortLinkToForeignHostRejected`

## 平台 SPI 计划 R6：平台配置 / 扩展与接入（变更 platform-spi #270–#279）
- `spi/SpiAdminController`（`/api/admin/v1/spi`）：`GET /packages`（spi:read，本实例状态、最近错误、近一小时调用量与失败率、是否在停用清单）、`POST /packages/{code}/disable|enable`（spi:manage；关键包停用须 `confirmCode` = 包编码；写 `SpiPackageStateApi` 与审计同一事务，提交后 `SpiPackageStates.reconcile()` 本实例立即对齐；FAILED 409、未加载 404）、`GET /biz-identities`、`GET /biz-identities/{code}/config`（spi:read，合并配置逐项来源）、`POST /biz-identities`、`POST /biz-identities/{code}/disable|enable`（biz-identity:manage，带 version）
- 只经 `SpiInvoker` 与 `SpiPackageStates` 使用运行时（依赖 shop-spi-runtime），不引用包命名空间里的类（R5 ArchUnit）
- `system/BizIdentityAdminController` 权限改为 spi:read（原 system:config，platform-spi #8 → #275）
- 审计动作 `spi:package:disable|enable`、`biz-identity:create|disable|enable`（7 年）
- 测试：`spi/SpiAdminControllerTest`；app `spi/SpiAdminHttpIntegrationTest`

## 平台 SPI 计划 G1（素材库与内容红线，变更 platform-spi #700–#709）
- `agent/AssetAdminController`（`/api/admin/v1/agent`，权限 `agent:asset`）：`GET /assets`（source 精确或以 `:` 结尾按前缀、status、scope、productId、分页）、`GET /assets/{id}`、`GET /assets/{id}/usages`、`PUT /assets/{id}/license`（Idempotency-Key；审计 `agent:asset:license`，记前后授权范围与状态、受影响引用数，7 年）、`POST /content-check`（无副作用，违规说明按请求语言）。依赖追加 agent（Modulith `agent :: api`）。
- 页面 admin-web「营销与导购 → 素材库」`pages/agent/AssetsPage.tsx`（测试 `AssetsPage.test.tsx`）。

## 平台 SPI 计划 G4（引流联动与效果，变更 platform-spi #754–#762）
- `growth/PostPerformanceAdminController`（`GET /api/admin/v1/growth/performance`，growth:read；from / to 洛杉矶业务日、model、campaignId、platform、productId）、`growth/BioAdminController`（`/api/admin/v1/growth/accounts/{id}/bio`，查看 growth:read，增改 growth:edit，审计 growth:bio:*）、`growth/ChannelCouponAdminController`（`/api/admin/v1/growth/posts/{id}/coupons`，查看 growth:read，生成 growth:edit，审计 growth:post:coupon）；`PostAdminController` 加 `POST /posts/{id}/resume`（growth:review，审计 growth:post:resume）、状态加 bio / offerPause / channelCoupon、帖子加暂停字段。
- 工作台待办 `GROWTH_RESUME_SUGGESTED`（growth:review）。页面 admin-web `pages/growth/PostPerformancePage.tsx`（`/growth/posts/performance`）、`BioPage.tsx`（`/growth/accounts/:id/bio`），不进左侧菜单。

## 平台 SPI 计划 A9（变更 platform-spi #71）
- 改派接口 `POST /inventory/allocations/reallocate`（`WarehouseAdminController`）按订单号经交易 `OrderBizCodeQueryApi` 取子单身份，放进 `StockApi.ReallocateCommand.bizCode`（库存不依赖交易，AllocationReallocated 用它）；接口契约不变

## 平台 SPI 计划 N2：待我处理与自动化级别（变更 platform-spi #520–#534）
- `agent/InboxAdminController`（`/api/admin/v1/agent/inbox`，agent:inbox）：列表（status / type / actionCode 分页）、详情、`POST /{id}/approve`、`/{id}/approve-with-edit`（`inputJson`）、`/{id}/reject`（reason、note）、`/batch-approve`（逐条各自事务，失败带错误码）、`/runs/{runId}/rollback`；每个写操作与 `AgentAudit` 同一事务
- `agent/ActionPolicyAdminController`（`/api/admin/v1/agent/policies`，agent:policy）：`GET /actions`、`GET ?actionCode=`（身份树、本身配置、生效策略与来源）、`PUT`（新增 / 按 version 修改）、`POST /remove`、`GET /switches`、`POST /suggest-only`（须 `confirm = true`，经 `ConfigAdminApi.updateFlag` 改 `agent.suggest-only`）、`POST /submit`（手动提交一个动作，来源 `USER:<员工 id>`，Idempotency-Key；网关自己管事务，审计在提交之后另记）
- 审计动作 `agent:inbox:approve|approve-edit|reject`、`agent:run:rollback`、`agent:action:submit`、`agent:policy:set|remove`、`agent:suggest-only:on|off`（7 年）
- 测试：app `ActionGatewayIntegrationTest#httpPermissionsAndAudit`
- B2B 贸易站（步 1，模块 `b2b`，包 `web/admin/b2b`，接口前缀 `/api/admin/v1/b2b/`，DTO 以 `B2b` 开头）：随后续任务加入控制器；权限 `b2b:listing`、`b2b:publish`、`b2b:kb`，审计前缀 `b2b:`（1 年）。详见 `modules/b2b/CLAUDE.md`。
- B2B 站点发布（`B2bPublishController`，`/api/admin/v1/b2b/publish`，权限 `b2b:publish`）：发布、回滚只登记请求（审计 `b2b:site-publish`、`b2b:site-rollback`），worker 执行；`status`、`runs` 只读。
- B2B 站点跳转（`B2bRedirectController`，`/api/admin/v1/b2b/redirects`，权限 `b2b:publish`，b2b-#42）：列表、`POST`（Idempotency-Key，审计 `b2b:redirect-create`）、`DELETE /{id}`（审计 `b2b:redirect-delete`）；校验在 b2b 的 `RedirectRules`。
- B2B 规格表导入与内部贸易信息（b2b-#44）：`B2bImportController` `POST /b2b/import/spec-sheet`（`b2b:publish` + `b2b:cost`，dryRun 只读，真跑 Idempotency-Key，审计 `b2b:import-spec-sheet`，DTO `B2bSpecSheetDtos`）；`B2bProductTradeController`（`/b2b/listings/{id}/trade`，`GET`、`PUT /{productId}`，`b2b:cost`，Idempotency-Key，审计 `b2b:cost-save`）：底价只在这两处与报价行的 `belowFloor` 布尔里出现，不进 web-b2b。展示商品 DTO 带 `ingredients`、`variants`、`detailImages`。
- B2B 商机（步 2 T7）：`B2bOpportunityController`（`/b2b/opportunities`，`.csv`，动作、手工建、`contact/reveal`、附件下载）、`B2bQuoteController`（`/opportunities/{no}/quotes`，PDF）、`B2bAssignRuleController`（`/assign-rules`、`/assignable-staff`）、`B2bContactController`（`/contacts/{id}/anonymize`，lead + contact）。权限 b2b:opportunity 或 b2b:opportunity-lead，`B2bAdminSupport.viewer` 给可见范围；写接口只回商机号（入口幂等存响应，详情里有买家写的文字）；reveal、明文导出（`POST /opportunities/export`，GET 的 `.csv` 只掩码）、匿名化理由必填（里面的邮箱、电话掩码后再记），审计 `b2b:contact:*` 7 年。附件先写审计（已提交）再取对象。
- B2B 采购商（波 E，b2b-#37）：`B2bCompanyController`（`/b2b/companies`）、`B2bContactController`（`PUT /contacts/{id}`（改姓名、电话要 contact 与理由）、`POST …/email`（lead + contact，理由必填）、`POST …/adopt-diff`（contact，理由必填））；可见范围同商机，写接口只回号与字段名，审计 `b2b:company:update`、`b2b:contact:update|email|adopt` 只记字段名。
- 工作台商机待办（B2B_OPPORTUNITY_NEW、B2B_FOLLOW_DUE、B2B_OTHER_INQUIRY）：聚合的是全局数，非主管在 `DashboardController.b2bScoped` 按可见范围重数。
- B2B 在线接待（`web/admin/chat`，`/api/admin/v1/chat`，DTO 以 `Chat` 开头；b2b-#33）：读 `chat:agent` 或 `chat:manage`，接待动作 `chat:agent`，`settings` `chat:manage`。`desk`（五个队列一次取）、`sessions`（历史；没有 manage 限自己的）、`sessions/{id}`（上下文，联系人掩码，不含正文）、`sessions/{id}/transcript?after=`、`sessions/{id}/events`（SSE，路径要与网关模板的正则一致）、`accept|takeover|messages|end|transfer|followup/clear`、`presence`、`agents`、`settings`。T15（b2b-#36）：`sessions/{id}/summaries`、`sessions/{id}/translate`（调模型，秒级，不在事务里；`ChatTranslateLimiter` 同一会话 10 秒一次，429）、`sessions/{id}/messages/preview`，权限与审计同原文（preview 只给 `chat:agent`）；发消息可带预览过的 `translation`；详情带 `ai`。商机下 `chats/{id}/summaries|translate` 同归属判定。报表 `B2bReportController`（`/b2b/reports`，`b2b:opportunity-lead`）、水位 `GET /b2b/kb/prompt-size`。
  - 写操作经 `ChatAdminSupport.write`：幂等 + 成功后单独写审计（写不上打 ERROR，不让已生效的操作报错），不包外层事务（原因见 `modules/chat/CLAUDE.md`）；发消息只按 clientMessageId，不用入口幂等（会存正文）
  - 取原文与建 SSE 先走 `openTranscript`：不是自己接待的写审计 `chat:transcript:view`（每个固定 10 分钟窗口一条，本进程短路），写不上不给看。按商机看走 `ChatOpportunityAdminController`（`/b2b/opportunities/{no}/chats`，商机权限，会话须属于这条商机）
  - 测试 app `ChatDeskHttpIntegrationTest`
- 工作台待办 `B2B_LISTING_PRODUCT_RETIRED`（OPS 组，b2b:listing，跳转 /b2b/listings；计数来自 b2b `B2bTodoCounts`）。

## 后台验收 2026-12-18 D3、D4（用户同意）
- `POST /api/admin/v1/orders/search`（trade:order:read）：请求体带买家邮箱（不进 URL），经 user `BuyerAdminApi.search` 按 email_hash 精确解析成买家 id，查无此人或与 userId 冲突返回空页；`OrderPage.buyerUserId` 给前端导出 CSV 用。GET /orders 与 /orders.csv 加 `product`
- 商品列表 `OfferItem` 末尾加 `unitPrice`（当前有效价，`PriceQueryApi.getEffectivePrices`）与 `available`（`StockQueryApi.batchGetStock` 合计），一页各一次批量查询

## 当前物流提供方（变更 cn-#126）
- `GET / PUT /api/admin/v1/fulfillment/settings/logistics-provider`（fulfillment:setting）：可选性由履约判定，写 `ConfigAdminApi.updateDedicatedConfig`，与审计 `fulfillment:logistics-provider:switch` 同一事务

## 入驻商家（变更 iteration-5 #1065、#1066）
- 暂停商家时把它的在售报价全部下架（`SellerAdminController`），恢复后由商家自己重新上架
- 售后处理不写死自营：`AftersaleAdminController` 由售后单 / 订单解析所属商家，审计 seller_id 记该商家（#1067）
- `GET /api/admin/v1/merchant/seller-options`（`SellerOptionController`）：订单、售后页的商家名称与筛选；没有第三方商家时前端不显示商家列
- 报送数据 `SellerTaxReportController`（#1073，只中国站）：导出身份与收入 CSV，两个权限都要有，导出记审计
