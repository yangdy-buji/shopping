# search — 搜索（含 CMS）

规格以设计文档为准：`docs/design/01-总纲/05-搜索与导购.md`；买家端页面见 `02-角色与交互/01-买家端.md` #1–#3，管理后台见 `02-管理后台（一期）.md` #3。实现与设计的差异见 `docs/design-changes/iteration-1.md`“切片 4 搜索与 CMS”一节（#70–#89）。

## 职责
- 商品索引（OpenSearch，别名 `item`，物理索引 `item_v*`）：按产品一个文档、按 family 折叠，事件驱动同步 + 全量重建
- 买家搜索与类目列表：关键词、前台类目（展开为后台类目）、品牌 / 价格 / 属性 / 有货 / 履约类型 / 配送方筛选，分面，排序，零结果减词重试与拼写建议
- CMS 简版：首页楼层（`home_config`）；全站顶部公告也存这张表（页面 `SITE`、类型 `ANNOUNCEMENT`，只此一种组合；`HomeApi.currentAnnouncement()`，60 秒缓存；变更 iteration-5 #1044）；首页首屏文案同理（类型 `HERO`，`HomeApi.currentHero()`，经买家首页接口的 `hero` 下发，#1045）

## 包结构
- `api`（X1 只读追加，platform-spi #608）：`SearchQueryStatsApi.queryStats(from, to, limit)`（`search_query_stat` 前 N 个词的逐日行，≤ 92 天；给选品站内热度来源；没放进 `SearchApi` 以免改 web-buyer 的测试替身）
- `api`：`SearchApi`（搜索、类目树）、`HomeApi`（买家首页）、`MerchandisingAdminApi`（首页配置）、`SearchIndexAdminApi`（重建）、`SearchError`（SEARCH_ / CMS_）、`SortType`、`FloorType`
- `domain`：`ItemDocument`（索引文档）、`FloorContent`（楼层内容校验与规范化，链接只允许站内路径或 https）
- `application`：
  - `SearchCatalogSource`（**数据源端口**，由 `infrastructure.ProductCatalogSource` 调商品模块读接口实现，见下）
  - `ItemDocumentFactory`（可索引判定与文档组装，纯函数）、`CategoryTree` / `CategoryCache`（前台类目树，缓存 60 秒）
  - `ProductIndexer`（按产品回查重建）、`SearchIndexListener`（ProductChanged / OfferChanged / PriceChanged / StockChanged，ConsumedEventGuard 幂等；不开事务：先查是否消费 → 事务外重建 → 成功后短事务登记，变更 iteration-5 #818）
  - `IndexRebuildService` + `RebuildIndexJob`（worker 每日 04:20 LA）+ `IndexBootstrapJob`（worker，部署后首次全量重建）、`SearchService`、`HomeService`
- `infrastructure`：`ProductCatalogSource`（数据源端口实现）、`OpenSearchClient`（RestClient + Jackson 3；查询 1 秒、写入 30 秒）、`ItemIndexStore`（别名、写入、bulk、切换）、`ItemSearcher`（查询构造与解析）、`RebuildLock`、`HomeConfigMapper`；映射在 `resources/search/item-index.json`
- `ItemSearcher`（iteration-5 #894 拆分）：入口 `search`、`Criteria` / `Result` 与委托留在本类；请求构造（查询、筛选、排序、提权、折叠、分面、规格数聚合）在 `ItemSearchRequests`，结果解析（卡片、分面、拼写建议、规格数回写）在 `ItemSearchResults`；查询体快照不变

## 数据源端口 SearchCatalogSource（实现：`infrastructure.ProductCatalogSource`，设计变更 #84、#86）
- `getProductsForIndex(productIds)`：调 `OfferInternalApi.getProductsForIndex`（≤ 200，批量）。产品 + 在售 offer（只放 ON_SHELF，含 gift_only、不可搜索的，由搜索排除）；不存在的 id 不返回；slug 取款式 slug（familySlug）；categoryPath 为后台类目路径（根到叶）；属性取 `searchableAttrValues`（带 valueId）
- cap_flags 置位表示被拒绝（ext_capability_bit）：`searchable = (capFlags & 1) == 0`，`priceHidden = (capFlags & 8) != 0`；`firstOnShelfAt` 取 offer.first_on_shelf_at（#85）；hasInstallService = 服务含 INSTALL / DELIVERY_INSTALL
- `listIndexableProductIds(cursor, limit)`：调 `OfferInternalApi.listIndexableProductIds`（游标为最后一个 productId 的十进制字符串），全量重建用
- `frontendCategories()`：`ProductBuyerApi.getFrontendCategoryTree` 拍平（只含启用节点，按 sort 先序，parentId 一级为空，image 取 icon，slug 由商品模块按名称生成）；搜索侧缓存 60 秒（#88）
- 价格、库存不在端口里：直接用 `PriceQueryApi.getProductPriceSummaries`、`StockQueryApi.batchGetStock`

## 可索引规则（ItemDocumentFactory）
产品 ACTIVE、非 SERVICE，至少一个在售且非 gift_only、可搜索（cap_flags 第 0 位）的 offer，且有价格汇总；否则删除文档。库存结果里没有的 offer 视为无货。代表 offer = 价格汇总的 lowestOfferId，其 priceHidden 决定列表是否隐藏价格。

## 同步与重建
- 写入带 external_gte 版本（回查开始时刻毫秒）；写到全部 `item_v*`，重建期间新旧索引都收到增量
- 写入前确保别名存在（初始索引 `item_v1`），不会自动建出名为 item 的普通索引
- 全量重建：清残留（持锁后先删不是别名指向的 `item_v*`，上次重建被杀留下的；别名还没有时保留 `item_v1`）→ 新建 → 导入 → 数量校验（≥ 导入 × 95% 且 ≥ 旧 × 50%）→ 原子切别名 → 删旧；与后台触发共用 shedlock 锁 `search.rebuild-index`
- 部署后首次全量重建（#87）：worker 的 `IndexBootstrapJob`（锁 `search.index-bootstrap`，启动 30 秒后每分钟）检测到别名不存在或仍是 `item_v1`（只有增量写入引导出的索引）时重建一次，成功后本进程不再检测；不依赖人工或部署脚本
- OpenSearch 不可用不阻止启动；健康指示器 `opensearch` 如实反映（不在 readiness 组）；监听器失败时事件保持未完成，由 worker 补投

## 对外 api
- 买家（web-buyer）：`SearchApi.search` / `categoryTree` / `categoryTrail`（详情页面包屑，iteration-5 #810）、`HomeApi.getHome`（应用内缓存 60 秒，变更即失效本实例）
- 管理后台（web-admin）：`MerchandisingAdminApi`（cms:home）、`SearchIndexAdminApi`（system:config）

## 依赖的模块
config（只读）、product（PriceQueryApi、OfferInternalApi、ProductBuyerApi）、inventory（StockQueryApi）、promotion（`PromotionQueryApi.qualifyingScope`：买家搜索按活动筛选，#760；活动标签未接入）。监听事件只依赖 shop-events。

## 归属的表
`home_config`（`db/table-owners.yml`）。迁移编号 `V2026111209NN__search__*`。

## 配置
`shop.search.opensearch.url`（OPENSEARCH_URL）、`query-timeout`、`write-timeout`；`shop.search.index.replicas`（OPENSEARCH_REPLICAS，单节点为 0）；`shop.search.rebuild.cron`、`min-ratio`；`shop.search.bootstrap.initial-delay`、`interval`。

## 测试
- 单测：`ItemDocumentFactoryTest`、`CategoryTreeTest`、`FloorContentTest`、`SearchServiceTest`、`ItemSearcherTest`（含查询体快照 `requestBodiesMatchSnapshot`，快照 `src/test/resources/item-searcher-requests.txt`；改查询结构时用 `-Dsnapshot.write=true` 重新生成并审阅差异）、`ProductCatalogSourceTest`（端口映射口径）、`IndexBootstrapJobTest`（首次重建的检测与重试）
- 集成：`app/.../SearchCmsIntegrationTest`（MySQL + Redis + OpenSearch 容器，内存数据源替身，只测搜索语义）、`app/.../SearchChainIntegrationTest`（不用替身：后台建品上架 → 事件索引 → 买家搜索、改价、首次重建与后台重建、下架移除）；容器共用 `OpenSearchTestContainer`
- 测试默认把 OpenSearch 指向不可达地址，绝不连本机 dev 的 9200

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 除自有的 OpenSearch 索引外，不直接访问外部系统（见设计变更 #70）；不得调用接口模块（web-*）
- 列表不展示券后价或到手价，只展示索引里的价格与划线价

## 迭代 5 切片 5B 评分（变更 iteration-5 #56）
- `SearchCatalogSource.ratings` / `productIdsOfFamily`（`ProductCatalogSource` 经 product 的 CustomerReviewApi）；`ItemDocumentFactory.build` 带款级评分写 rating_avg / review_count；`SearchIndexListener` 收到 ReviewPublished / ReviewRemoved 按款重建全部产品

## 迭代 6 切片 6A（变更 iteration-5 #121）
- 服务 offer（SERVICE_APPOINTMENT）与赠品专用 offer 一样不进搜索（`ProductCatalogSource.toOffer`）；ServiceType 改引 common.model

## 波次 3 切片 U2 搜索运营（变更 iteration-5 #220–#239）
- 归属的表追加：`search_synonym`、`search_term_rule`、`hot_search_term`、`search_suggest_term`、`search_query_stat`、`sitemap_entry`（迁移 V2026122246NN）
- `SearchService`：干预规则（`TermRuleCache`，快照 60 秒）→ 索引查询 → OpenSearchUnavailable 时走 `DegradedSearch`（`SearchCatalogSource.searchCandidates` + `ProductIndexer.build`，结果带 degraded）；`QueryStatRecorder` 只计无筛选的关键词首屏，每个 web 实例自带后台线程刷盘（调度只在 worker），查询词不写日志
- `OpenSearchBreaker`（resilience4j 核心包）只包买家查询（`ItemIndexStore.search`、`SuggestStore.suggest`）；写入、重建、健康检查不经过。指标 `SearchMetrics`，告警 shop-search-degraded，开关 `search.force-degraded`
- 同义词只在建索引时写入分析器（`ItemIndexStore.applySynonyms`），保存后经全量重建生效（后台“立即生效”或每日重建）；保存时用 `SynonymTerms` 严格校验
- 联想：`SuggestService` + `SuggestStore`（suggest_term 固定索引 + 商品索引 suggest），`SuggestTermSync` 由 worker 每 5 分钟同步；热搜 `HotTermSynthesizer`
- sitemap：`SitemapListener`（消费者 search.sitemap）→ `SitemapService`（sitemap_entry 增量、每日校正、写对象存储 sitemap/*.xml、白名单读取；pages 文件含帮助中心，变更 #293）
- 任务（`SearchOpsJobs`，worker）：search.suggest-sync、search.hot-terms、search.sitemap-generate、search.sitemap-reconcile
- 对外 api 追加：`SearchApi.suggest` / `hotTerms` / `recordClick` / `sitemapFile`，`SearchOpsAdminApi`（search:ops）；依赖追加 `OfferInternalApi.searchFallbackProductIds`
- 测试：`app/.../SearchOpsIntegrationTest`（替身数据源）、`SearchChainIntegrationTest.searchOps`（真实商品模块的 sitemap 事件、降级 SQL、后台接口与审计）；OpenSearch 容器跨测试类共用，本类前后清索引

## 切片 U3 帮助中心（变更 iteration-5 #243–#245）
- `api/CmsPageApi`、`application/CmsPageService`、表 cms_page、cms_page_version（V202612224703，含 7 篇预置文章）；已发布版本不可改；生效版本读时判定（已生效的版本号最大的一版）；发 `events.search.CmsPagePublished`（一期无消费方）。错误码 CMS_PAGE_*。政策页不在 CMS（#244）

## 验收修复 A（变更 iteration-5 #304）
- 指标 `shop_search_index_write_failed_total{op}`（`ProductIndexer`、`IndexRebuildService` 计数，异常照常抛出）；`SearchClusterProbeJob`（`search.cluster-probe`，worker，每分钟）→ `shop_search_disk_used_percent`、`shop_search_write_blocked`；告警 shop-search-index-write-failed、shop-opensearch-disk、shop-opensearch-write-blocked
- 测试：`SearchClusterProbeJobTest`；app `SearchWriteBlockedIntegrationTest`（真实 OpenSearch 写入块）

## 小功能收尾 F2（变更 iteration-5 #480–#483）
- extTags：`OfferForIndex.tags` → `ItemDocumentFactory` 取可索引 offer 并集 → `ext_tags`（映射一直在，回填见 docs/runbook/oncall.md §8）
- 买家 `SearchQuery.tags`：`SearchService.visibleTags` 只留 buyer_visible 的 TAG；`ItemSearcher` 筛选与分面 key = tag（`Criteria.tagFacet` 为空不出聚合，快照不变）；`DegradedSearch` 同样过滤
- `SearchIndexListener` 消费 EntityTagChanged；`SearchCatalogSource.productIdOfOffer`
- 测试 `application/ExtTagsTest`；app `SearchChainIntegrationTest`（打标 → 筛选、内部标签、后台筛选、撤标）

## 一期剩余功能 G（变更 iteration-5 #520–#527）
- 政策页进 CMS：cms_page.type = POLICY（V202612225801，7 页，由 buyer-web 生成器从静态页生成，逐字一致）；`CmsPageApi.findPolicyPage`；`domain/PolicyTemplateValidator`（白名单 `resources/cms/policy-template-allowlist.json`，与 buyer-web 同源）；政策页不能下线（CMS_PAGE_POLICY_NOT_ARCHIVABLE）、只有 POLICY 能标 materialChange
- CmsPagePublished 现有消费方：通知（重大变更 → POLICY_UPDATE）、web-buyer（失效买家站缓存）、config（Terms 生效更新条款版本）；定时版本到点由 `CmsEffectiveSweepJob`（search.cms-effective-sweep，worker，每分钟）再发一次（cms_page_version.effective_announced_at，V202612225802）
- 测试 `domain/PolicyTemplateValidatorTest`；app `notification/application/RemainingFeaturesIntegrationTest`

## 列表一键加购（变更 iteration-5 #690）
- `ItemCardView.fulfillmentTypes`：`ItemSearchResults.card` 读索引 `fulfillment_types`，`DegradedSearch` 取 `ItemDocument.fulfillmentTypes`；买家端据此只对纯实物显示一键加购

## 结算与浏览体验 C1（变更 iteration-5 #737）
- `SearchApi.SearchQuery` 紧凑构造器：minPrice > maxPrice 时自动交换（OpenSearch 与降级查询同口径）；测试 `api/SearchQueryTest`

## 活动商品筛选（变更 iteration-5 #760）
- `SearchQuery.promotionId`：`SearchService` 经营销 `PromotionQueryApi.qualifyingScope` 取生效活动范围，转成 `domain.PromotionScopeFilter`（与营销 ScopeMatcher 同口径：卖家、履约类型、排除优先、包含取并集、不圈品为全店、圈的 offer 全下架时 match_none），`ItemSearcher` 渲染为一个 bool 子句，置顶 / 主查询 / 减词重试都带；`DegradedSearch` 用同一 `matches`。活动未生效或不存在 → 空结果、`SearchResultView.promotion` 为空；不计查询统计。不改索引映射
- 测试：`application/SearchPromotionFilterTest`、`DegradedSearchTest`、`infrastructure/ItemSearcherTest`；app `SearchCmsIntegrationTest#promotionFilterReturnsOnlyQualifyingItems`

## 平台 SPI K4：Google Merchant Center 商品 feed（变更 platform-spi #440–#447）
- 与 sitemap 同一链路：`MerchantFeedListener`（消费者 search.merchant-feed：ProductChanged / OfferChanged / PriceChanged / StockChanged）→ `MerchantFeedService` 维护 `merchant_feed_item`（按 offer，V202612229314）→ worker `search.merchant-feed-generate`（每小时第 37 分，`shop.search.merchant-feed.cron`）逐条回查后写对象存储 `feeds/google-merchant.xml` → `SearchApi.merchantFeedFile`（只接受 google-merchant.xml）→ web-buyer `GET /api/buyer/v1/catalog/feeds/{name}` → 买家站 `/feeds/google-merchant.xml`
- 判定 `MerchantFeedRules`（纯函数）：只收实物、GOODS、非赠品、可搜索、不隐藏价格、非订阅、无年龄限制、有价格 / 标题 / 主图的 offer，其余记 excluded_reason；下架、停售、拒绝可售、无货 → out_of_stock；下架 / 停售超过 30 天移除；链接 `/p/{familySlug}-{familyId}?v={productId}&utm_source=google_shopping&utm_medium=feed&utm_campaign=…`；GTIN 校验 `domain/Gtins`，无 GTIN 且无「品牌 + 型号」→ identifier_exists = no，品牌缺省为店铺品牌
- 端口：`SearchCatalogSource.offersForFeed`（任意状态的 offer，经 `OfferInternalApi.batchGetOfferSnapshot` + `getProductsForIndex`）；价格 `PriceQueryApi.getEffectivePrices`（WEB、数量 1），库存 `StockQueryApi.batchGetStock`
- 开关 `search.merchant-feed`（默认 0；关闭时监听直接返回、不登记消费不写表、生成跳过、出口 404）；sys_config `search.merchant-feed.store-brand`（vsmall）、`search.merchant-feed.utm-campaign`（gmc_free_listings）；`search.merchant-feed-reconcile` 每日 03:25 LA 补漏与清理；两个任务都可手动执行
- 不输出运费（Merchant Center 账号级配置）、google_product_category、item_group_id；不调用 Google API
- 归属的表追加：`merchant_feed_item`
- 测试：`domain/MerchantFeedXmlTest`（规则文件 `src/test/resources/merchant-feed/rules.json` + 独立 DOM 校验器 `MerchantFeedValidator`）、`application/MerchantFeedRulesTest`；app `MerchantFeedIntegrationTest`（真实商品链路，内存对象存储）
- 小程序对接（C5-3，cn-#56）：`SearchQuery` 末尾加 `couponTemplateId`（14 参构造器保留，`withCoupon`）；`SearchService` 经 `PromotionQueryApi.couponQualifyingScope` 取范围、复用 `PromotionScopeFilter`，结果的 `promotion` 带券模板 id 与券名（接口层放到响应的 `coupon`）；与 `promotionId` 同传抛 COMMON_INVALID_ARGUMENT；按券筛选不进查询统计。
