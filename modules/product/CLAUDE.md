# product — 商品（含评价、发品协议）

> 规格以设计文档为准：`docs/design/01-总纲/03-商品（产品库与商家商品）/00-商品（产品库与商家商品）.md`（表结构、领域模型、服务接口、事件）；价格见同目录 `02-价格模型.md`；页面见 `02-角色与交互/02-管理后台（一期）.md` #2、#18、#27–#29。

## 职责
商品（含评价、发品协议）。迭代 1 已实现：后台类目与属性模板、品牌、前台类目；产品库（款、产品、规格属性、媒体、图文、版本快照）、产品提交与审核（先匹配、后建品）；商家商品 offer 与上下架、店铺保修条款、已授权品牌清单与快速通道；价格子域；发品协议子域（见下文）。

## 包结构
- `com.yuanyuan.product.api`：对外接口与 DTO（直接放在 api 包，不建子包；Modulith 命名接口只覆盖一个包）。设计里放在 domain 的枚举与值对象（ProductType、OfferStatus、ReturnPolicy、Compliance、VariantAttr……）因被 DTO 引用而放在 api 包，domain 直接复用
- `domain.catalog`：`Gtins`（GS1 校验位、规范化 14 位）、`CatalogRules`（slug、变体键、产品状态迁移、字段来源优先级、类目层级 ≤ 3）、`ProductMatching`（匹配打分）
- `domain.offer`：`OfferShelfPolicy`（上架前置条件的唯一判定）、`OfferRules`（状态迁移、快速通道、授权有效期读时判定）、`CapFlags`（cap_flags 位：0 不可搜索 / 1 不可加购 / 2 不可售 / 3 隐藏价格）
- `application`：`ProductSupport`（JSON 列、UTC 时间与 LA 业务日、雪花 id、requestId 幂等、事件发布）
- `application.catalog`：`CategoryService`、`ProductLibraryService`、`SubmissionService`（实现 ProductSubmissionApi）、`CatalogAdminService`（实现 CatalogAdminApi，按子域委派）、`ProductMediaService`（实现 ProductMediaApi）
- `application.offer`：`OfferService`（实现 OfferSellerApi；保存的新建 / 编辑在 `OfferEditor`，列表与编辑视图在 `OfferReads`，iteration-5 #895）、`OfferShelfService`（上下架、封禁、审核联动、自动上架）、`BrandAuthorizationService`、`OfferInternalService`（实现 OfferInternalApi）、`ProductBuyerService`（实现 ProductBuyerApi）、`PricedOfferLookupAdapter`（实现价格子域端口 PricedOfferLookup）、`PublishIntentListener`
- `infrastructure.catalog` / `infrastructure.offer`：MyBatis-Plus 行对象（public 字段、`IdType.INPUT` + IdGenerator）与 Mapper；无单列主键的表（前台类目绑定、图文、幂等记录）用 `CatalogSqlMapper` 注解 SQL
- 领域事件在 shop-events 的 `com.yuanyuan.events.product`，只有本模块构造

## 对外 api
- `CatalogAdminApi`（运营）：类目 / 属性 / 模板 / 品牌 / 前台类目、款与产品（运营建品创建即 ACTIVE，requestId 幂等，version 乐观锁）、停产（在售 offer 下架）、封禁（全部 offer BANNED）、品牌授权审核、offer 内容审核、提交审核（通过时同一事务建品并回填 offer、发 PRODUCT_BOUND）、封禁 / 解封 offer、查询；召回见下文“迭代 5 切片 5C”（`ProductRecallApi`）
- `ProductSubmissionApi`（商家视角）：`matchProducts`（GTIN 精确 → 品牌 + 型号 + 关键属性 → 关键词模糊）、`submitNewProduct`、`suggestEdit`、`withdraw`、`mySubmissions`
- `OfferSellerApi`（商家视角）：`saveOffer`（productId 或 submissionId；快速通道；publishNow / publishIntent）、`onShelf` / `offShelf`（逐个判定）、保修条款、`getOfferForEdit`（含 `blockers`）、`submitBrandAuthorization`；scheduleShelf / bindServices / listApplicableServices 不在本迭代
- `ProductBuyerApi`：`getProductDetail`（BLOCKED 照常返回，web-buyer 映射 410）、`getFamilyDetail`（按款取详情；v 无效时取默认变体：在售 ACTIVE → ACTIVE → RETIRED → BLOCKED，DRAFT 不可见；只给 B2B 用的款——带 plat.b2b 且款下没有任何 offer——按不存在处理，b2b-#4；返回 requestedMatched）、`getFrontendCategoryTree`（节点带由名称生成的 slug）、`batchGetCards`。OfferBrief 带 priceHidden / addToCartDenied（cap_flags 判定在 `domain.offer.CapFlags`），详情带 variantDimensions
- `OfferInternalApi`：`batchGetOfferSnapshot`（≤ 200）、`listOnShelfOffersByProduct`、`getProductForIndex`、`getProductsForIndex`（≤ 200，搜索回查批量版，不存在的不返回）、`listIndexableProductIds`；`ProductIndexView.searchableAttrValues`（模板 searchable 的属性值，带 valueId）与 `OfferSnapshotView.firstOnShelfAt` 为切片 4 追加（设计变更 #84、#85）
- `ProductMediaApi`：`createImageUpload`（预签名 PUT，key `product/yyyy/MM/{id}.{ext}`，jpeg/png/webp ≤ 10 MB）
- `ImageIngestApi`（平台 SPI G1b，platform-spi #730、#731）：`ingest(url, keyPrefix)` 按地址安全抓取并转存，给 agent 素材库用；实现 `infrastructure.listing.SafeImageIngestService` 复用 `SafeImageFetcher`（SSRF / DNS rebinding、15 MB、超时、重定向逐跳复查，不放松）与 `HttpListingImageInspector.analyze`（JPEG / PNG / GIF / WebP、可解码、像素上限），key `keyPrefix + sha256 + 扩展名`，keyPrefix 须在 `ObjectStorage.PUBLIC_PREFIXES` 内（否则 PRODUCT_IMAGE_INGEST_INVALID）；结果 STORED / REJECTED（不可重试）/ FAILED（可重试，`SafeImageFetcher.Fetched.retryable`：网络与超时、5xx、408 / 429、存储写失败）。不要在事务里调用。测试 `SafeImageIngestServiceTest`
- 价格：`PriceQueryApi`、`PriceSellerApi`、`PriceAdminApi`，见下文“价格（子域）”
- 事件：`ProductChanged`（CREATED / EDITED / RETIRED / BLOCKED）、`OfferChanged`（CREATED / EDITED 带 changedFields / ON_SHELF / OFF_SHELF / BANNED / UNBANNED / PRODUCT_BOUND / DELETED）、`ProductSubmissionReviewed`；业务事务内经 ApplicationEventPublisher 发布
- 监听：`PriceChanged`、`StockChanged`（变为有货）→ publish_intent 自动上架（`@ApplicationModuleListener` + ConsumedEventGuard）

## 关键规则
- 上架前置条件只在 `OfferShelfPolicy` 判定：产品 ACTIVE、内容审核 APPROVED、`PriceQueryApi.hasEffectivePrice`、实物 `StockQueryApi` inStock、配置完整（退货政策；实物须产品毛重、配送方合法、商家配送须备货天数；券与凭证须履约配置）、未封禁、cap_flags 位 2（不可售）未置位。生鲜类目（中国站 `PERISHABLE`，cn-#145）的退货政策还须带 `qualityHours`；不售品类只在 `ListingCatalog.notAllowed` 判定。编辑页原因与执行同一判定
- 中国站退货政策（cn-#167）：实物商品不支持七天无理由须有 `ReturnPolicy.exemptReason`（`ReturnExemptReason` 四类法定理由），支持的不少于 7 天；`OfferEditor` 保存、`OfferShelfPolicy` 上架、`OfferChecks` 发品校验共用 `ReturnPolicy` 上的判定；发品文档必须写 `offer.returnPolicy`，类目默认只对生鲜有效
- 一期限制：成色 NEW、销售模式 IN_STOCK、履约类型 PHYSICAL / VOUCHER / CREDENTIAL，其余保存时拒绝（PRODUCT_NOT_SUPPORTED_YET）；类目 restricted_type 非空拒绝建品（PRODUCT_CATEGORY_NOT_ALLOWED）
- 快速通道：产品 ACTIVE 且品牌在本商家授权清单中（ACTIVE 且 valid_to ≥ 今天，按 LA 业务日）→ 内容审核直接 APPROVED，否则 PENDING
- 新产品提交审核通过：建款与全部变体（来源 SELLER）；表单发品的关联 offer 绑定到第一个变体，发品协议的多变体提交（variantSellerSkus）按 offer.sellerSku 绑定到各自变体
- publish_intent 上架后清零（手动下架不会被事件再次自动上架）；停产与封禁也清零
- `on_shelf_at` 为最近一次上架时间；`first_on_shelf_at` 只在首次上架时写入（搜索新品排序，迁移 V202611130900）
- 并发：款、产品、offer、提交、授权都用 version 条件更新，影响 0 行抛 PRODUCT_VERSION_CONFLICT（409）
- 幂等：saveProduct / saveOffer / submitNewProduct / suggestEdit 的 requestId 记在 `product_request_log`（与业务同事务）
- product 与 offer 不物理删除；后台删除是逻辑删除（`deleted_id` = 自己的 id，`OfferDeletionService` 判定能不能删，变更 iteration-5 #1054）：新写的列表、匹配、唯一性查询要带 `deleted_id = 0`，按 id 读历史的不带；产品每次变更写 `product_version` 快照

## 价格（子域）
规格：03-商品/02-价格模型（全文）；专题“价格与金额一致性”“超时与定时任务”；管理后台 21“价格治理”、30“价格管理”。包：`product.api`（接口与 DTO 直接放 api 包，设计写的 `product.price.api` 因 Modulith 命名接口只覆盖一个包而并入）、`product.{domain,application,infrastructure}.price`。

### 对外 api
- `PriceQueryApi`（共享契约）：`getEffectivePrices`（≤ 200，按 `at` 判断窗口；无有效价的 offer 不在结果中）、`getProductPriceSummaries`（在售且非赠品 offer 的起价）、`hasEffectivePrice`（上架前置条件、购物车、结算共用）。对外字符串：source = LIST / SALE，strikeType = WAS_PRICE / MSRP / NONE（映射只在 `PriceSource`、`StrikeType`、`PriceCodes`）
- `PriceSellerApi`：`changePrices`（幂等键 requestId；未触发护栏立即写入，触发返回 NEED_CONFIRM / PENDING_APPROVAL，拦截项 REJECTED）、`confirmChanges`、`previewBatch`、`scheduleSale`（同一套护栏；触发时抛 PRICE_GUARDRAIL_CONFIRM_REQUIRED，改价单已提交可确认）、`cancelSale`、`submitMsrp`、`listChangeLog`、`getOfferPrices`（新增）。命令带 operatorId（设计签名未含）
- `PriceAdminApi`：`approveChange`（不能审批自己的改价）、`listPendingApprovals`、`saveGuardrail`、`listGuardrails`（新增）、`verifyMsrp`、`getStrikeEvidence`
- 事件（shop-events `events.product`）：`PriceChanged`（立即生效的改价、限时价 / 计划调价到点开始、限时价结束或取消、MSRP 核验通过；业务事务内发布；COST 不发）、`PriceApprovalRequested`（改价进入待审批）
- 错误码：`PriceError`（PRICE_ 前缀）

### 规则（实现口径）
- 取价纯函数在 `domain.price`（jacoco 规则：该包行与分支覆盖率 ≥ 90%）：`EffectivePriceResolver`（窗口 [start, end) 半开、只排除 CANCELED、同类型取 start_at 最新）、`PricePlanner`（REGULAR 截断上一条并取消其后已排期的 REGULAR；SALE 必须有起止、不得与未取消的 SALE 重叠、须已有标准价；开始时间已过去按 now）、`Guardrail`（OFFER → CATEGORY → GLOBAL 就近匹配；BELOW_MIN / ABOVE_MAX 拦截；首次设价不判涨跌幅）、`DailyPriceCalculator`（业务日按 America/Los_Angeles，夏令时日 23 / 25 小时；时间加权只在有价时段内）、`ReferencePriceCalculator`
- 前期价：截至业务日的 90 天、只计 on_shelf；非永久促销按 on_sale = 0 日子的 regular_price 计天数，取 ≥ 28 天中最近出现的价格；sale_days_90 > 45 为永久促销，限时价一起计算并 was_eligible = 0
- 划线价：前期价（eligible）优先，其次已核验且在 90 天有效期内的 MSRP；必须高于有效单价
- MSRP 行的 start_at / end_at = 核验时刻 / +90 天；新提交取消旧的待核验提交，核验通过才替代已核验的旧 MSRP
- 价格版本 = price_change_log 中该 offer 的最大 price_version（唯一键 (offer_id, price_version) 兜底并发，冲突 409）；立即生效的写入记日志，未来生效的行由定时任务到点记日志（来源 SCHEDULE）
- 护栏只作用于 REGULAR / SALE，基准为当前标准价、成本为当前 COST 行；全局默认护栏（降幅 30%、二次确认）由迁移预置
- 只能给 PricedOfferLookup 返回的、属于该商家、productId 非空且非 BANNED 的 offer 设价；不属于该商家按不存在处理
- 不做本地缓存：PriceChanged 只在发布实例内投递，多实例下缓存会读到旧价（运营改价须即时生效）；`bypassCache` 不影响结果
- 定时任务（worker，ShedLock）：`product.price-schedule` 每分钟（SCHEDULED → ACTIVE、ACTIVE 到 end_at → EXPIRED，游标翻页、单行事务）；`product.price-daily` 洛杉矶 00:10 生成刚结束业务日的 price_daily 与 offer_reference_price（可重跑覆盖）。逻辑在 `PriceScheduleService`、`PriceSnapshotService`
- 类目护栏按 offer 所绑定产品的后台类目（`PricedOffer.categoryId`）就近匹配，只匹配该叶子类目本身；
- 已知缺口：`unitPricePerMeasure` 要等产品净含量；`price_daily.units_sold` 待交易模块合并销量；成本取 COST 行（库存移动加权成本就绪后改读库存）

### 表
offer_price、price_guardrail、price_change_request、price_change_log、price_daily、offer_reference_price（迁移 `V202611101000__product__price.sql`；price_list / volume_tier 为二期）。

## 发品协议（子域）
规格：03-商品/01-Agent 发品与发品协议（全文）；管理后台“发品 / 提交记录”。包：`product.api`（`ListingProtocolApi`、`ListingProtocolAdminApi`、`ListingSkillPackApi`、`ListingError`，DTO 嵌套在接口内）、`product.{domain,application,infrastructure}.listing`。设计变更：iteration-1 #43–#69、#100–#115（退出演示后的修正）。

### 对外 api
- `ListingProtocolApi`：`getSpec`（ETag / notModified）、`searchCategories`、`validate`（dryRun）、`submit`（幂等键 (sellerId, externalRef, revision)，revision 不连续抛 `LISTING_REVISION_CONFLICT`）、`getSubmission`、`listSubmissions`、`withdraw`
- `ListingProtocolAdminApi`：提交记录列表 / 详情（含原文）、按字段或章节驳回、通过（仅无产品提交时）
- `ListingSkillPackApi`：技能包文件、整包 zip 与 sha256、agent-skills.json、llms.txt（web-open 以 /skills/listing/… 提供）
- 错误码 `ListingError`（LISTING_）；事件（shop-events `events.product`）：`ListingSubmissionApproved`、`ListingSubmissionRejected`

### 结构
- `domain.listing`（纯 Java）：`ListingMarkdownParser`（YAML 头部 + 固定章节，记录字段路径与章节行号）、`ListingValidator`（唯一校验器，逐个实现同步 Issue 代码，输出规范化文档；2026-11-02 review 按段拆为 `ListingCheck` 共享上下文 + `VariantChecks` / `AttributeChecks` / `ImageChecks` / `ComplianceChecks` / `OfferChecks` / `BodyChecks`，入口只保留头部、类目与执行顺序）、`ListingSpecGenerator`（模板 / 字段说明 / JSON Schema / 示例 / ETag；模板不预填任何事实，示例为虚构且必须通过校验）、`SpecificationMatching`（Specifications 行与属性的名称规范化匹配、数值 + 单位比较）、`IssueCode`、`ContentRules`（每处命中一条 Issue）、`Gtin`
- `application.listing`：`ListingProtocolService`、`ListingAdminService`、`ListingReviewListener`、`ListingSkillPackService`、`ListingSubmissions`（提交记录存取）
- 模块内端口与实现（协议子域不直接读写商品表）：
  - `ListingCatalogSource` → `CatalogListingSource`：类目与模板（含停用；叶子带模板，按 category_attribute.sort）、叶子类目搜索、品牌（大小写不敏感精确匹配）、GTIN 映射（variantAttrs 键为属性 code）、sellerSku 归属、保修条款（ACTIVE 且属于商家）、offer 状态。合规必填取 category.compliance_flags；`NET_CONTENT` 标记表示要求 netContent（#61）
  - `ListingConverter` → `CatalogListingConverter`：与提交记录同一事务同步调用，先匹配后建品（#62）。命中 → `OfferSellerApi.saveOffer`（publishNow = false）建 / 更新 offer 草稿，内容不一致另生成 EDIT_SUGGESTION（#66）；未命中 → 一个多变体 NEW_PRODUCT 产品提交（带 listingSubmissionNo 与 variantSellerSkus）+ 每变体一个 DRAFT offer；新版本沿用同一 sellerSku 的草稿（`relinkSubmission` / `bindExistingProduct`，#64）；快速通道 = 全部命中且各 offer 内容审核已直接通过；publishIntent 只写 offer.publish_intent；`withdraw` / `reject` 联动产品提交，`approve` 联动命中产品库 offer 的内容审核（#67）
  - `ListingProductBinding`（application.catalog 定义）→ `ListingProductBindingAdapter`：产品提交审核通过时按 sellerSku 绑定变体后，同一事务回填 listing_submission_offer.product_id（#63）
  - `ListingImageInspector` → `infrastructure.listing.HttpListingImageInspector`：解码 JPEG / PNG / GIF / WebP，尺寸与主图白底（边缘白色比例 + 四角白色计数：四角不白为背景 ERROR，四角白而边缘不足为贴边 WARNING）；成功缓存 10 分钟、失败 60 秒
  - `ListingImageStore` → `infrastructure.listing.ObjectStorageListingImageStore`：提交事务前把外部图片转存到对象存储（key `product/listing/{sha256}.{ext}`），失败 422 IMAGE_FETCH_FAILED（#68）
  - 抓取统一走 `SafeImageFetcher`：Apache HttpClient 5 + 自定义 DnsResolver（只解析一次、校验全部地址、连接固定到校验过的地址，Host / SNI 保持原域名）、http/https、禁内网与保留地址、逐跳复查重定向、15 MB（#69；是否改经 channel 模块待确认）
- 图文：Description 用 commonmark 渲染（原始 HTML 转义）+ 未对应属性的 Specifications 行作规格表，再经 `ProductLibraryService.sanitize`（jsoup 白名单）写 detailHtml（`ListingContentRenderer`）

### 流程
- 提交：解析 → 幂等 / revision 检查 → 事务外校验（含抓图）→ 通过则事务外转存图片 → 事务内落库（VALIDATION_FAILED 或 IN_REVIEW）、旧的 IN_REVIEW 置 SUPERSEDED 并撤回其产品提交、调用转换端口、写 listing_submission_offer；快速通道直接 APPROVED
- 监听：`ProductSubmissionReviewed` → APPROVED / REJECTED；`OfferChanged(ON_SHELF)` → PUBLISHED（按 eventId 幂等）
- 技能包源码：`src/main/resources/listing/skill/`（版本 `ListingSkillPackService.VERSION`，改动后按语义化版本递增并写 CHANGELOG）；字段字典、Issue 代码表、JSON Schema、templates/README.md 与常用类目的模板和示例（`shop.listing.skill.template-category-ids`，templates/ 与 examples/）运行时由同一套规范生成
- dryRun 的 revision 检查与 submit 同口径：同 revision 同内容只给 WARNING（等同重试）
- 配置：`shop.listing.images.allow-private-hosts`（仅本地调试与集成测试）；单号 `LS` + 雪花 id 的 36 进制

- 平台 SPI X3（platform-spi #651、#652）：`ClientType` 加 `SELECTION`（智能选品一键上架，offer 来源映射 `CreatedVia.AGENT`）。「审核须另一人」开关 `product.review.require-different-reviewer` 同样作用于发品协议：`ListingCaller.operatorId` 非空（站内助手、工作台、一键上架）时产品提交记 `submitted_by = operatorId`，`ListingProtocolAdminApi.approve` 也查提交人 ≠ 审核人（`PRODUCT_SELF_REVIEW`）；开放接口 / MCP（无 operatorId）与快速通道不受限。

## 依赖的模块
按总纲 §3 调用矩阵：config（只读）、inventory（`StockQueryApi`）。监听其他模块的事件只依赖 shop-events。对象存储经 shop-common 的 `ObjectStorage`（S3 / MinIO，托管基础设施，不是外部渠道）。发品协议按 URL 抓取商家图片在本模块 infrastructure 内完成（#56、#69，待确认是否改经 channel）。

## 归属的表
category、attribute、attribute_value、category_attribute、brand、frontend_category、frontend_category_rel、product_family、product、product_attribute_value、product_media、product_detail、product_version、product_submission、warranty_terms、offer、brand_authorization、product_request_log（迁移 V202611100900–02；价格表见价格子域的迁移）；发品协议 listing_submission、listing_submission_offer（V202611140900）。offer_service、offer_shelf_schedule、recall_case、entity_tag 按计划后续迭代建。

## 测试
- 领域单测：`CatalogDomainTest`、`OfferDomainTest`、`ProductBuyerServiceTest`（默认变体、能力位）；发品协议 `ListingValidatorTest`（黄金样例与每个同步问题代码）、`ListingSpecAndRulesTest`（模板不预填事实、生成的示例通过校验、Schema 必填与 id 字符串）、`SpecificationMatchingTest`、`ListingSkillPackServiceTest`（包内示例通过校验、README 与实际内容一致）、`ListingConversionMappingTest`（图文渲染、图片选择、合规映射、19 位 id）、`HttpListingImageInspectorTest`（SSRF / DNS 固定、重定向、WebP、四角白色、缓存、转存）；黄金样例在测试资源 `listing/golden-keyboard.md`（app 测试另有一份）
- 集成测试：app 的 `CatalogFlowIntegrationTest`（真实 HTTP，覆盖建类目到上架、自动上架、PRODUCT_BOUND、封禁 / 停产、买家与内部读接口、事件与审计）；`ListingProtocolIntegrationTest`（协议层，端口用 `ListingPortDoubles` 替身）；`ListingCatalogIntegrationTest`（发品全链路，不用替身，含 MinIO）

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）；审计由 web-admin 调 AuditApi（本模块不依赖 user）

## review 跟进 D（2026-11-02，变更 iteration-4 #200）
- 发品协议：`ListingYamlBinder`（YAML 头部绑定，从 `ListingMarkdownParser` 拆出）、`ListingFieldDocs`（字段说明数据表，`ListingSpecGenerator.fields` 委派）；`ComplianceChecks` / `ImageChecks` 按段拆小方法
- 产品库：`ProductContentWriter`（变体与必填属性校验、属性 / 媒体整体替换、版本快照）、`ProductAttributeViews`（AttrValue / AttrDisplay / IndexAttrValue 读视图）；协作类不开事务，事务在 `ProductLibraryService`
- 前台类目：`FrontendCategoryService`（从 `CategoryService` 拆出，`CatalogAdminService`、`ProductBuyerService`、`OfferInternalService` 直接注入）
- `ListingProtocolService.persist`、`CatalogListingConverter.convert`、`SubmissionService.matchProducts` 拆为命名小方法（行为与问题顺序不变）

## 代码质量 · 枚举化（2026-11-02，变更 iteration-4 #210–#217）
- 履约类型 / 配送方式用 shop-common-core 的 `FulfillmentType` / `DeliveryBy`：`SaveOfferCommand`、`OfferEditView`、`OfferSnapshotView`、`OfferBrief` 等 api 记录、`OfferRow.fulfillmentType`、`OfferShelfPolicy.Facts`；`offer.delivery_modes` 仍为 JSON 文本列，读经 `ProductSupport.readDeliveryModes`
- `OfferShelfPolicy.PHASE1_FULFILLMENT`、`ListingValidator` 允许值与 JSON Schema 的 enum 由枚举生成（输出不变）；发品协议 `offer.fulfillmentType` / `offer.deliveryModes` 忽略大小写，规范化文档写大写；`ListingDocument` 保持原文字符串

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #384、#386）
- 发品协议图片上传：`ListingProtocolApi.createImageUpload`（`ListingUploads`：uploadId `upl_` + 32 位十六进制，key `listing-upload/{sellerId}/{uploadId}`，JPEG / PNG / WebP ≤ 10 MB，15 分钟）；`HttpListingImageInspector.inspectUpload` 读回对象（`ObjectStorage.get`）按文件头与解码检查；`ObjectStorageListingImageStore.rehostUpload` 提交通过后转存到 `product/listing/{sha256}`（被覆盖不转存）；转存结果键 `ListingProtocolService.uploadKey`，`CatalogListingConverter.media` 按同一键取平台地址
- 技能包 1.2.0（SKILL.md 上传说明）
- `ProductTodoCounts`：SUBMISSION_PENDING_REVIEW、OFFER_CONTENT_PENDING、PRICE_APPROVAL_PENDING、LISTING_IN_REVIEW
- 测试：`HttpListingImageInspectorTest#uploadedImagesAreInspectedPerSellerAndRehosted`；app `ListingCatalogIntegrationTest`（MinIO 真实上传、私有、校验失败、转存）

## 一期收尾 · 切片 T（2026-11-03，变更 iteration-4 #337、#338）
- 上架前置条件追加“实物须有可用运费模板”：`OfferShelfPolicy.Facts.freightTemplateAvailable`；`OfferShelfService` 经 `SellerFulfillmentApi.listFreightTemplates`（指定模板 ACTIVE 且配送方一致，或该配送方有 ACTIVE 默认模板；查询失败不阻断）。依赖的模块追加 fulfillment（只读，调用矩阵变化待用户确认）
- `price_daily.units_sold`：表 offer_daily_sales（V202612222202），`application/price/DailySalesListener`（OrderPaid + / AftersaleRefunded −，洛杉矶业务日，ConsumedEventGuard 幂等，同事务回写已生成的 price_daily）；`PriceSnapshotService` 读当日净销量
- 价格护栏成本优先取库存移动加权成本（`StockQueryApi.averageCosts`），无入库记录时取 COST 行
- 测试：`OfferDomainTest#physicalOfferNeedsAnAvailableFreightTemplate`、`application/offer/FreightTemplateAvailabilityTest`、`application/price/DailySalesListenerTest`

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #63–#65）
- 召回：`api/ProductRecallApi`（openRecall / closeRecall / listRecalls / getRecall / listPublicRecalls）、`RecallRemedy`（REFUND / REPLACE / REPAIR）、错误码 PRODUCT_RECALL_NOT_FOUND；`application/catalog/RecallService`：按产品召回 → `ProductLibraryService.blockProduct`（已 BLOCKED 的跳过）；按 offer 召回 → `OfferShelfService.ban`（只封禁指定 offer）；同一事务插 recall_case 并发 `ProductRecallOpened`（events.product：recallNo、productIds、offerIds、remedy、title、noticeUrl）；requestId 幂等（product_request_log，操作 recall:open）
- 入参规则 `domain/catalog/RecallRules`（范围 1–200 个 id、标题 ≤ 200、危害 ≤ 512、正文 ≤ 5000、链接只收 http / https、单号 RC + 36 进制）；测试 `RecallRulesTest`
- 表 recall_case（V202612222801）；`CatalogAdminApi.openRecall` 不再计划实现（拆为 ProductRecallApi）
- 发品技能包 1.3.0：SKILL.md MCP 工具表、agent-skills.json `mcp.available = true`、llms.txt 链接 /mcp（`ListingSkillPackService.VERSION`）
- 测试：app `CatalogFlowIntegrationTest`（召回段：HTTP 发起、幂等重放、产品 BLOCKED 与 offer BANNED、事件、看板、买家公开公告、结束与版本冲突、404）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- 上架前置条件：券与凭证的履约配置按履约 `VirtualConfig.validate` 逐项给原因（`OfferShelfPolicy`）
- 商品详情 `OfferBrief.fulfillmentDisplay` = `VirtualConfig.display`（购买前条款）
- 发品协议：offer.fulfillmentConfig（`ListingDocument.Offer` 追加，YAML 任意映射转普通 Map，`OfferChecks` 同一套校验，实物忽略），转换器带入 SaveOfferCommand；技能包 1.4.0
- 测试：`OfferDomainTest`（配置不合法原因）、`ListingValidatorTest#voucherOfferNeedsAValidFulfillmentConfig`

## 评价（子域，迭代 5 切片 5B，变更 iteration-5 #30–#57）
规格：14-评价（全文）；隐私与合规 FTC 16 CFR 465 行；通知与统计 §2 ReviewInvitationDue。包：`product.api`（`CustomerReviewApi`、`CustomerReviewModerationApi`、`CustomerReviewError`，DTO 嵌套在接口内；类型名用 CustomerReview 前缀，避免与商品审核 product:review 混淆）、`product.{domain,application,infrastructure}.review`。
- `domain.review`：`ReviewAutoModerator`（个人信息 / 链接广告 / 敏感词 / 无关内容 → PASS 或 SUSPECT，**入参不含星级**，自动审核不直接驳回）、`ReviewRules`（平均分 HALF_UP 一位小数、昵称脱敏、上传 key 归属、正文长度、资格读时判定）
- `application.review`：`ReviewEligibilityListener`（OrderCompleted 实物子单的 GOODS 行、VoucherRedeemed 首次核销、FulfillmentSucceeded 凭证发放 → review_eligibility；实付为 0 记激励来源 FREE_PRODUCT）、`CustomerReviewService`（提交 = 同款更新原评价并写 review_revision、追评一次、删除、投票、举报、列表 / 汇总 / 我的评价、隐私导出、邀评退出）、`ReviewModerationService`（队列、列表、详情、人工审核、作者身份、商家回复、隐私删除）、`ReviewCore`（自动审核留痕、按款重算 review_stat 并发 ReviewPublished / ReviewRemoved、图片下线）、`ReviewMedia`（预签名上传、审核通过重新编码去 EXIF 转存 product/review/、删除）、`ReviewInvitationService` + `ReviewJobs`（worker：product.review-invite 每 15 分钟按子单发 ReviewInvitationDue；product.review-expire 每小时）、`ReviewInvitationTokens`（一键退出邀评的 HMAC 令牌）、`ReviewPrivacyHandler`（PrivacyRequestCreated：导出回执条数 / 删除匿名化，经 user 的 PrivacyTaskApi 回执）
- `infrastructure.review`：`ReviewStore`（JdbcClient；评价、审核队列、图片、汇总；状态迁移条件更新）、`ReviewEligibilityStore`（资格与邀评）、`ReviewInteractionStore`（修改记录、审核记录、举报、投票、回复；iteration-5 #885 拆出）、`common 的 ImageSanitizer`
- 待办 `ProductTodoCounts` 追加 CUSTOMER_REVIEW_PENDING
- 表：review_eligibility、review、review_revision、review_media、review_reply、review_moderation、review_report、review_stat、review_helpful_vote、review_invite_optout（V202612223301）；参数 sys_config review.*（V202612223302）
- 依赖追加 `user :: api`（隐私处理器回执与法律保留，#47 待用户确认）
- 测试：`domain/review/ReviewDomainTest`；app `ReviewFlowIntegrationTest`（MySQL + Redis + MinIO）

## 波次 1 遗留修复 W1F（变更 iteration-5 #181）
- `ProductChanged` 追加 blockSource：`ProductLibraryService.blockForRecall`（RecallService 用）= RECALL，交易按 ProductRecallOpened 处理；`blockProduct` 为空，交易按单纯封禁处理

## 迭代 6 切片 6B（变更 iteration-5 #157）
- 邀评退出状态并入通知模块的统一偏好（REVIEW_INVITATION_EMAIL）：`CustomerReviewApi` 去掉 optOutInvitations、optOutInvitationsByToken、invitationsOptedOut，改为 `invitationOptOutUser(token)` 只校验令牌；ReviewInvitationDue 对退出的买家照发，由通知发送关口拦截。review_invite_optout 保留、不再写入

## 迭代 6 切片 6A（搭配服务，变更 iteration-5 #121）
- 表 offer_service（V202612224402）；`OfferSellerApi.saveOfferServices` / `listOfferServices`；`OfferServiceView`、`ServiceSpec` 追加字段；服务 offer 不要求履约配置（OfferShelfPolicy）；ServiceType 移到 common.model

## 波次 3 切片 U1（变更 iteration-5 #204、#211）
- `application/offer/StockAlertProductAdapter` 实现 user 的 `StockAlertProductSource`（标题、地址、offer 能否购买）；`ProductCardView` 追加 priceHidden

## 波次 3 切片 U2（变更 iteration-5 #234）
- `OfferInternalApi.searchFallbackProductIds`：OpenSearch 不可用时搜索的降级候选（ACTIVE、非服务、有在售 offer，标题词前缀，类目按 path 含子类目，id 倒序，上限 200）；只给 id，判定与卡片由搜索按建索引的同一套规则组装

## 切片 U3（变更 iteration-5 #249、#256）
- `PriceAdminApi.listPendingMsrp`；`ListingProtocolAdminApi.metrics`（`ListingSubmissionMapper.statsByClient` / `topIssues`）

## 波次 3 切片 U4（发品运营，变更 iteration-5 #270–#279）
- 技能包发布：`api/ListingSkillReleaseAdminApi`（stage / approve / reject / deprecate / list / files / archive / overview）、`application/listing/ListingSkillReleaseService`、`SkillReleaseCatalog`（快照读取、sha256 校验、别名缓存 30 秒）、`domain/listing/SkillReleaseRules`（版本比较、别名解析、双人复核、CHANGELOG 段落）；表 listing_skill_release（V202612224801）；快照对象 `listing-skill/{version}/{sha256}.zip`（私有）
- `ListingSkillPackService`：有发布记录后由快照下发，否则运行时生成；升版本后要到后台暂存并复核才上线；`verifyExamples` 发布前自检；技能包 1.5.0
- `ReviewDeadlineJob`（worker，product.listing-review-deadline，每 15 分钟）+ `ListingReviewEscalation`：发 `ListingReviewOverdue`；待办 LISTING_REVIEW_OVERDUE 读时判定、SKILL_RELEASE_PENDING_REVIEW；`AdminSubmissionQuery.overdue`
- 发品协议 serviceOptions 落库：`CatalogListingConverter.applyServiceOptions`；`ListingDocument.serviceOptionsDeclared` 区分没写与空列表；校验 `OfferChecks.serviceOptions` + `ValidationLookups.serviceOfferUsable`
- 测试：`SkillReleaseRulesTest`、`ListingSkillPackServiceTest#publishedSnapshotIsServedInsteadOfLiveBuild`、`ListingValidatorTest#serviceOptionsMustBeOwnServiceOffersOnPlatformDeliveredGoods`；app `ListingCatalogIntegrationTest`（U4 段：全链路含 MinIO）

## 验收修复 B（变更 iteration-5 #320–#349）
- `OfferSellerApi.updateCapabilities`（只改位 0、位 3）、`OfferEditView.notSearchable / priceHidden`；`OfferInternalApi.recentUnitsSold`（搜索排序）；`ReviewEligibilityListener.on(VoucherRedemptionReversed)` 收回未评价的资格

## 功能收尾 C（变更 iteration-5 #351–#354、#368–#373）
- 标签：`api/EntityTagApi`、`application/offer/EntityTagService`（cap_flags 只由这里物化，`updateCapabilities` 写标签）、`EntityTagJobs`（product.tag-expiry、product.tag-rule-apply）、`ExtDefinitionListener`、`domain/offer/TagMaterializer`；表 entity_tag、tag_rule；快照 `OfferSnapshotView.tags / extAttrOptions / propagatedAttrs` 有值；依赖追加 platform-config
- 规则库：`api/ComplianceRulesApi`、`application/listing/ComplianceRuleBook`（30 秒快照）、`ComplianceRulesService`、`ComplianceInspectionJob`；`domain/listing/RuleBook`（判定）、`ContentRules`（结构规则与种子）、`ComplianceInspection`；`ValidationLookups.contentRules()` 默认内置；表 compliance_rule_set、compliance_inspection_case、compliance_whitelist
- 技能包 1.6.0
- 测试：`domain/offer/TagMaterializerTest`、`domain/listing/RuleBookTest`；app `TagsRulesSlaIntegrationTest`

## 小功能收尾 F2（变更 iteration-5 #483、#489、#490、#501）
- `application/offer/TagRuleIncrementalListener` → `EntityTagService.applyRulesFor`；`application/listing/ComplianceInspectionListener` → `ComplianceRulesService.scanOffer` / `scanProduct`；全量任务保留兜底
- `OfferQuery.tagCode`（查 entity_tag）
- 扩展点 `domain/offer/ext`：OfferPublishCheckExt、ProductDisplayExt
- 测试：app `TagsRulesSlaIntegrationTest` Order 24、25

## 设价提示：低于 $0.50（变更 iteration-5 #782）
- `api/PriceHint`（code、英文 message、key `PRICE_HINT.<code>`）；`PriceSellerApi.PriceItemResult.hints`（保留 6 参构造）
- `domain/price/PriceHints.of(type, amount)`：REGULAR / SALE 低于 common-core `CardMinimum` 给 BELOW_CARD_MINIMUM；不是护栏命中项，不影响状态；`PriceChangeService` 的结果按金额重算；预览 `previewItem`：低价条目都进 flagged（只有提示的仍 APPLIED）
- 发品协议不含价格，未加 Issue code（技能包仍 1.6.0）
- 测试：`domain/price/PriceHintsTest`、`application/price/PricePreviewHintTest`；web-admin `price/PriceHintTextTest`

## 内容红线类（平台 SPI 计划 G1，变更 platform-spi #702）
- 规则类别新增 `RuleBook.CONTENT_REDLINE`（规则号 `redline.<类别>.<名>`）：只给 agent 内容红线检查器用；`scan()`（巡检）跳过，发品校验按类别取规则不读它——现有发品与巡检结果不变（`RuleBookContentRedlineTest`）。
- `RuleBook.scanSpans(text, kinds)`（带位置；含 HEALTH_VERB 时按同句动词 + 疾病词）、`defines(kind)`；api `ContentRuleScanApi`（scan、defines、ruleVersion），实现 `application/listing/ContentRuleScanService`（读 `ComplianceRuleBook` 快照）。调用方 agent。
- 迁移 V202612229346：以已发布版本为底发布新版本（+9 条红线规则，与 agent `ContentRedLines.builtin()` 相同）。

## 供应商下架 / 成本暂停联动 offer（平台 SPI 计划 S10，变更 platform-spi #317、#318）
- `application/offer/SupplierOfferSyncListener`（消费者 `product.supplier-offer-sync`，`ConsumedEventGuard`；开关 `supply.offer-sync` 关闭或 offerIds 为空时在登记前返回）订阅 `events.supply.SupplierProductDelisted` 与 `SupplierCostChanged(paused = true)`：供应链已在同一收件事务里把该货源对应的虚拟仓清零（同仓有备用绑定时按备用货源重算）；按 `StockQueryApi.batchGetStock(..).inStock` 判定还有没有其他可售来源——有则不动，没有则 `OfferShelfService.offShelfBySystem(offerId, reason)` 下架（`offer.off_shelf_reason` = SUPPLIER_DELISTED / SUPPLIER_COST_PAUSED，V202612229391；清 publish_intent；`putOnShelf` 清空原因码）。成本暂停再经 `supply.api.SupplyExceptionApi.reportCostPause` 开 COST_PAUSED 工单（现价、建议价 = 现价 × 新成本 ÷ 旧成本向上取到 .99、是否已下架）。恢复不自动上架。
- 依赖新增 `supply :: api`（pom 与 `allowedDependencies`；supply 不依赖 product，不成环）。
- 测试：`application/offer/SupplierOfferSyncListenerTest`（建议价）；app `SupplierOfferSyncIntegrationTest`。

## 发品协议走查修复（变更 iteration-5 #793）
- `ListingCatalog.Category.hasDefaultReturnPolicy` 与 `returnPolicyResolvable(doc)`：校验器（`OfferChecks`）与提交转换（`CatalogListingConverter.returnPolicy` → `OfferService.saveOffer`）同一判定，类目无默认且文档不写时 FIELD_REQUIRED `offer.returnPolicy`；规范字段表、JSON Schema、模板与示例随之变化，ETag 只对无默认的类目变化
- `ListingYamlBinder.unknownKeys`：固定结构对象里的未知键报 FIELD_TYPE WARNING（与顶层一致）；自由键映射（attributes、variantAttrs、offer.fulfillmentConfig）不查
- 技能包 1.7.0（改技能包内容或生成的 fields / issue-codes 时升版本并写 CHANGELOG 段落）

## 中国站 C3-4a 上架税率判定（变更 cn-#37）
- `OfferShelfPolicy.Facts` 末尾加 `taxRateConfigured`（保留旧构造器）：false 时上架原因 `TAX_RATE_MISSING`（字段 taxCode，文案 `SHELF_BLOCKER.TAX_RATE_MISSING`）
- `application/offer/InclusiveTaxShelfCheck`（`shop.site.tax-inclusive` 打开时）：产品税码（空则类目税码，与下单快照同口径）须在运行参数 `tax.cn-inclusive.rates` 里有税率；`OfferShelfService` 经 setter 注入，一批判定读一次税率表
- 测试：`OfferDomainTest#inclusiveTaxSiteNeedsARateForTheTaxCode`、`InclusiveTaxShelfCheckTest`

## 中国站 C4-1c 商品导出导入（变更 cn-#42，设计 §5.11 第 1 条）
- `api/ProductTransferApi`：`export(productId)` → `TransferDocument`（格式 `product-transfer/v1`：来源站、类目路径、品牌、型号、GTIN、标题、卖点、纯文本描述、包装清单、属性按编码、变体属性、重量、图片主图在前；不带价格、库存、offer）；只支持实物（GOODS），否则 `PRODUCT_TRANSFER_UNSUPPORTED`
- `suggestCategories(doc)`：按来源叶子类目名走发品协议的类目推荐；`importAsDraft(cmd)`：按目标类目规范把文件转成发品文档（`application/transfer/ListingMarkdown`，`publish: false`、offer NEW / PHYSICAL / PLATFORM、图片 OWN_PHOTO、属性与变体属性只保留目标类目有的，其余列在 droppedAttributes），以 WORKBENCH 调用方提交（externalRef `XFER-{来源站}-{来源产品号}`，重复导入修订号 +1）；结果是待审核的发品提交，校验不过时运营在发品工作台按问题改了再提交
- 发品提交自己管事务（图片转存在事务外），web-admin 导入接口的审计在提交后单独记；导出审计 `product:product:export`、导入 `product:product:import`（留存归 `product:product:` 一年）
- 限制：按单个产品导出，款（family）的分组不保留，导入后各自成新产品；包装尺寸来源站没有时由运营在导入时填
- 测试：`ListingMarkdownTest`（渲染结果本站解析器可解析、属性过滤）、`HtmlTest`、`ProductChainIntegrationTest#exportedProductImportsAsDraftSubmission`

## 全局 review 中优先级（变更 iteration-5 #856）
- 评价列表“已编辑”一次查一页（`ReviewInteractionStore.revisedIds`）
- 搜索回查 `OfferInternalService.IndexBatch`：款、品牌名、属性（`ProductLibraryService.indexAttrs` / `ProductAttributeViews.indexAttrs`）批量取，类目、路径、前台类目每个类目一次；单个回查同一路径
- 品牌 + 型号匹配一律 `ProductLibraryService.productsByModel`（id 游标每批 500 扫完，不再只看无序前 500 行），发品转换与提交匹配共用
- 测试 `application/catalog/IndexBatchLookupTest`

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- `ProductBuyerApi.getFamilyDetail(…, viewerTags)`、`hiddenProducts`：限定受众的商品对没有会员标的人等同不存在；`DailySalesListener` 不计测试单并处理 `OrderMarkedTest`；`ReviewEligibilityListener` 不给测试商品评价资格

## 自提逾期未取不邀请评价（变更 cn-#149）
- `ReviewEligibilityListener` 跳过 `completeType = UNCOLLECTED`，测试 `ReviewEligibilityUncollectedTest`；商品的 `pickupOnly`（生鲜，cn-#147）随 offer 快照与商品页给出

## 第三方商家删报价（变更 iteration-5 #1066）
- `OfferDeletionService`：第三方商家删报价只删自己的报价，不连带删产品（产品库共用，可能有别家在卖）；自营规则不变
