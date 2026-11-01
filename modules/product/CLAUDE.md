# product — 商品（含评价、发品协议）

> 规格以设计文档为准：`docs/design/01-总纲/03-商品（产品库与商家商品）/00-商品（产品库与商家商品）.md`（表结构、领域模型、服务接口、事件）；价格见同目录 `02-价格模型.md`；页面见 `02-角色与交互/02-管理后台（一期）.md` #2、#18、#27–#29。

## 职责
商品（含评价、发品协议）。迭代 1 已实现：后台类目与属性模板、品牌、前台类目；产品库（款、产品、规格属性、媒体、图文、版本快照）、产品提交与审核（先匹配、后建品）；商家商品 offer 与上下架、店铺保修条款、已授权品牌清单与快速通道；价格子域见 `application/price`（同事并行实现）。

## 包结构
- `com.yuanyuan.product.api`：对外接口与 DTO（直接放在 api 包，不建子包；Modulith 命名接口只覆盖一个包）。设计里放在 domain 的枚举与值对象（ProductType、OfferStatus、ReturnPolicy、Compliance、VariantAttr……）因被 DTO 引用而放在 api 包，domain 直接复用
- `domain.catalog`：`Gtins`（GS1 校验位、规范化 14 位）、`CatalogRules`（slug、变体键、产品状态迁移、字段来源优先级、类目层级 ≤ 3）、`ProductMatching`（匹配打分）
- `domain.offer`：`OfferShelfPolicy`（上架前置条件的唯一判定）、`OfferRules`（状态迁移、快速通道、授权有效期读时判定）
- `application`：`ProductSupport`（JSON 列、UTC 时间与 LA 业务日、雪花 id、requestId 幂等、事件发布）
- `application.catalog`：`CategoryService`、`ProductLibraryService`、`SubmissionService`（实现 ProductSubmissionApi）、`CatalogAdminService`（实现 CatalogAdminApi，按子域委派）、`ProductMediaService`（实现 ProductMediaApi）
- `application.offer`：`OfferService`（实现 OfferSellerApi）、`OfferShelfService`（上下架、封禁、审核联动、自动上架）、`BrandAuthorizationService`、`OfferInternalService`（实现 OfferInternalApi）、`ProductBuyerService`（实现 ProductBuyerApi）、`PricedOfferLookupAdapter`（实现价格子域端口 PricedOfferLookup）、`PublishIntentListener`
- `infrastructure.catalog` / `infrastructure.offer`：MyBatis-Plus 行对象（public 字段、`IdType.INPUT` + IdGenerator）与 Mapper；无单列主键的表（前台类目绑定、图文、幂等记录）用 `CatalogSqlMapper` 注解 SQL
- 领域事件在 shop-events 的 `com.yuanyuan.events.product`，只有本模块构造

## 对外 api
- `CatalogAdminApi`（运营）：类目 / 属性 / 模板 / 品牌 / 前台类目、款与产品（运营建品创建即 ACTIVE，requestId 幂等，version 乐观锁）、停产（在售 offer 下架）、封禁（全部 offer BANNED）、品牌授权审核、offer 内容审核、提交审核（通过时同一事务建品并回填 offer、发 PRODUCT_BOUND）、封禁 / 解封 offer、查询；`openRecall` 迭代 5
- `ProductSubmissionApi`（商家视角）：`matchProducts`（GTIN 精确 → 品牌 + 型号 + 关键属性 → 关键词模糊）、`submitNewProduct`、`suggestEdit`、`withdraw`、`mySubmissions`
- `OfferSellerApi`（商家视角）：`saveOffer`（productId 或 submissionId；快速通道；publishNow / publishIntent）、`onShelf` / `offShelf`（逐个判定）、保修条款、`getOfferForEdit`（含 `blockers`）、`submitBrandAuthorization`；scheduleShelf / bindServices / listApplicableServices 不在本迭代
- `ProductBuyerApi`：`getProductDetail`（BLOCKED 照常返回，web-buyer 映射 410）、`getFrontendCategoryTree`、`batchGetCards`
- `OfferInternalApi`：`batchGetOfferSnapshot`（≤ 200）、`listOnShelfOffersByProduct`、`getProductForIndex`、`listIndexableProductIds`
- `ProductMediaApi`：`createImageUpload`（预签名 PUT，key `product/yyyy/MM/{id}.{ext}`，jpeg/png/webp ≤ 10 MB）
- `PriceQueryApi`：价格子域
- 事件：`ProductChanged`（CREATED / EDITED / RETIRED / BLOCKED）、`OfferChanged`（CREATED / EDITED 带 changedFields / ON_SHELF / OFF_SHELF / BANNED / UNBANNED / PRODUCT_BOUND）、`ProductSubmissionReviewed`；业务事务内经 ApplicationEventPublisher 发布
- 监听：`PriceChanged`、`StockChanged`（变为有货）→ publish_intent 自动上架（`@ApplicationModuleListener` + ConsumedEventGuard）

## 关键规则
- 上架前置条件只在 `OfferShelfPolicy` 判定：产品 ACTIVE、内容审核 APPROVED、`PriceQueryApi.hasEffectivePrice`、实物 `StockQueryApi` inStock、配置完整（退货政策；实物须产品毛重、配送方合法、商家配送须备货天数；券与凭证须履约配置）、未封禁、cap_flags 位 2（不可售）未置位。编辑页原因与执行同一判定
- 一期限制：成色 NEW、销售模式 IN_STOCK、履约类型 PHYSICAL / VOUCHER / CREDENTIAL，其余保存时拒绝（PRODUCT_NOT_SUPPORTED_YET）；类目 restricted_type 非空拒绝建品（PRODUCT_CATEGORY_NOT_ALLOWED）
- 快速通道：产品 ACTIVE 且品牌在本商家授权清单中（ACTIVE 且 valid_to ≥ 今天，按 LA 业务日）→ 内容审核直接 APPROVED，否则 PENDING
- 新产品提交审核通过：建款与全部变体（来源 SELLER），关联的待审核 offer 绑定到第一个变体
- publish_intent 上架后清零（手动下架不会被事件再次自动上架）；停产与封禁也清零
- 并发：款、产品、offer、提交、授权都用 version 条件更新，影响 0 行抛 PRODUCT_VERSION_CONFLICT（409）
- 幂等：saveProduct / saveOffer / submitNewProduct / suggestEdit 的 requestId 记在 `product_request_log`（与业务同事务）
- product 与 offer 不物理删除；产品每次变更写 `product_version` 快照

## 依赖的模块
按总纲 §3 调用矩阵：config（只读）、inventory（`StockQueryApi`）。监听其他模块的事件只依赖 shop-events。对象存储经 shop-common 的 `ObjectStorage`（S3 / MinIO，托管基础设施，不是外部渠道）。

## 归属的表
category、attribute、attribute_value、category_attribute、brand、frontend_category、frontend_category_rel、product_family、product、product_attribute_value、product_media、product_detail、product_version、product_submission、warranty_terms、offer、brand_authorization、product_request_log（迁移 V202611100900–02；价格表见价格子域的迁移）。offer_service、offer_shelf_schedule、recall_case、entity_tag 按计划后续迭代建。

## 测试
- 领域单测：`CatalogDomainTest`、`OfferDomainTest`
- 集成测试：app 的 `CatalogFlowIntegrationTest`（真实 HTTP，覆盖建类目到上架、自动上架、PRODUCT_BOUND、封禁 / 停产、买家与内部读接口、事件与审计）

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）；审计由 web-admin 调 AuditApi（本模块不依赖 user）
