# search — 搜索（含 CMS）

规格以设计文档为准：`docs/design/01-总纲/05-搜索与导购.md`；买家端页面见 `02-角色与交互/01-买家端.md` #1–#3，管理后台见 `02-管理后台（一期）.md` #3。实现与设计的差异见 `docs/design-changes/iteration-1.md` 第三节（S1–S12）。

## 职责
- 商品索引（OpenSearch，别名 `item`，物理索引 `item_v*`）：按产品一个文档、按 family 折叠，事件驱动同步 + 全量重建
- 买家搜索与类目列表：关键词、前台类目（展开为后台类目）、品牌 / 价格 / 属性 / 有货 / 履约类型 / 配送方筛选，分面，排序，零结果减词重试与拼写建议
- CMS 简版：首页楼层（`home_config`）

## 包结构
- `api`：`SearchApi`（搜索、类目树）、`HomeApi`（买家首页）、`MerchandisingAdminApi`（首页配置）、`SearchIndexAdminApi`（重建）、`SearchError`（SEARCH_ / CMS_）、`SortType`、`FloorType`
- `domain`：`ItemDocument`（索引文档）、`FloorContent`（楼层内容校验与规范化，链接只允许站内路径或 https）
- `application`：
  - `SearchCatalogSource`（**数据源端口**，商品切片合并后由商品模块读接口实现，见下）
  - `ItemDocumentFactory`（可索引判定与文档组装，纯函数）、`CategoryTree` / `CategoryCache`（前台类目树，缓存 60 秒）
  - `ProductIndexer`（按产品回查重建）、`SearchIndexListener`（ProductChanged / OfferChanged / PriceChanged / StockChanged，ConsumedEventGuard 幂等）
  - `IndexRebuildService` + `RebuildIndexJob`（worker 每日 04:20 LA）、`SearchService`、`HomeService`
- `infrastructure`：`OpenSearchClient`（RestClient + Jackson 3；查询 1 秒、写入 30 秒）、`ItemIndexStore`（别名、写入、bulk、切换）、`ItemSearcher`（查询构造与解析）、`RebuildLock`、`HomeConfigMapper`；映射在 `resources/search/item-index.json`

## 数据源端口 SearchCatalogSource
- `getProductsForIndex(productIds)`：产品 + 在售 offer（含 gift_only、不可搜索的，由搜索排除）；不存在的 id 不返回
- `listIndexableProductIds(cursor, limit)`：按 productId 升序游标，全量重建用
- `frontendCategories()`：前台类目扁平列表（含 slug、映射的后台类目）
- 价格、库存不在端口里：直接用 `PriceQueryApi.getProductPriceSummaries`、`StockQueryApi.batchGetStock`

## 可索引规则（ItemDocumentFactory）
产品 ACTIVE、非 SERVICE，至少一个在售且非 gift_only、可搜索（cap_flags 第 0 位）的 offer，且有价格汇总；否则删除文档。库存结果里没有的 offer 视为无货。代表 offer = 价格汇总的 lowestOfferId，其 priceHidden 决定列表是否隐藏价格。

## 同步与重建
- 写入带 external_gte 版本（回查开始时刻毫秒）；写到全部 `item_v*`，重建期间新旧索引都收到增量
- 写入前确保别名存在（初始索引 `item_v1`），不会自动建出名为 item 的普通索引
- 全量重建：新建 → 导入 → 数量校验（≥ 导入 × 95% 且 ≥ 旧 × 50%）→ 原子切别名 → 删旧；与后台触发共用 shedlock 锁 `search.rebuild-index`
- OpenSearch 不可用不阻止启动；健康指示器 `opensearch` 如实反映（不在 readiness 组）；监听器失败时事件保持未完成，由 worker 补投

## 对外 api
- 买家（web-buyer）：`SearchApi.search` / `categoryTree`、`HomeApi.getHome`（应用内缓存 60 秒，变更即失效本实例）
- 管理后台（web-admin）：`MerchandisingAdminApi`（cms:home）、`SearchIndexAdminApi`（system:config）

## 依赖的模块
config（只读）、product（PriceQueryApi）、inventory（StockQueryApi）、promotion（活动标签，未接入）。监听事件只依赖 shop-events。

## 归属的表
`home_config`（`db/table-owners.yml`）。迁移编号 `V2026111209NN__search__*`。

## 配置
`shop.search.opensearch.url`（OPENSEARCH_URL）、`query-timeout`、`write-timeout`；`shop.search.index.replicas`（OPENSEARCH_REPLICAS，单节点为 0）；`shop.search.rebuild.cron`、`min-ratio`。

## 测试
- 单测：`ItemDocumentFactoryTest`、`CategoryTreeTest`、`FloorContentTest`、`SearchServiceTest`、`ItemSearcherTest`
- 集成：`app/.../SearchCmsIntegrationTest`（MySQL + Redis + OpenSearch 容器，内存数据源替身）；容器共用 `OpenSearchTestContainer`
- 测试默认把 OpenSearch 指向不可达地址，绝不连本机 dev 的 9200

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 除自有的 OpenSearch 索引外，不直接访问外部系统（见设计变更 S1）；不得调用接口模块（web-*）
- 列表不展示券后价或到手价，只展示索引里的价格与划线价
