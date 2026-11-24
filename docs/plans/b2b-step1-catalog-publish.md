# B2B 步 1：商品与发布 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 展示类目、商品与贸易说明在平台后台维护，点“发布”后 15 分钟内自动更新 B2B 预览站，后端停机不影响站点。

**Architecture:** 新领域模块 `b2b` 存展示数据，worker 把已发布内容写成版本化快照放 R2，再触发 Pages 构建；站点改为 Astro 静态站，构建时读快照生成全部页面。商品实体在产品库（`CatalogAdminApi`），`b2b` 只存展示层，不建零售 offer。

**Tech Stack:** JDK 25、Spring Boot 4、Spring Modulith、`JdbcClient`（参照 growth）、MySQL / Flyway、Testcontainers、React + Ant Design、Astro 5、TypeScript、sharp、Playwright、Cloudflare Pages / R2。

**Spec:** `docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §2、§4、§7.4（知识库表）、§9–§11

## Global Constraints

- 包 `com.yuanyuan.b2b`，`api` / `domain` / `application` / `infrastructure`；`@ApplicationModule(id = "b2b")`，步 1 的 `allowedDependencies = {"config :: api", "product :: api", "user :: api", "agent :: api", "channel-open :: api"}`（后两个到 T5、T8 才加；`chat`、`notification` 留给步 2、3）。
- 业务身份常量 `self.voyageseek.2b`；不调用 `BizIdentityApi.resolve`（它只会返回 2c）。
- 表名 `b2b_*`，登记 `db/table-owners.yml`；一个迁移文件只归一个 owner；时间 `DATETIME(3)` UTC；乐观锁用 `version` 条件更新，影响 0 行抛 `B2B_CONFLICT`。
- 错误码 `B2B_*`，枚举 `com.yuanyuan.b2b.api.B2bError implements ErrorCode`，中英文资源 key 都要有。
- 价格、库存、供应商、货源链接不得出现在 `b2b_listing`、快照、站点仓库的任何内容里。
- 双语字段一律 `{ "en": …, "zh": … }`，Java 用 `record Bilingual(String en, String zh)`。
- 后台接口前缀 `/api/admin/v1/b2b/`，DTO 类名以 `B2b` 开头，写接口走 `AdminIdempotency` 与审计。
- 功能开关 `b2b.site-publish` 默认关。
- R2 键一律带环境前缀：`shop.b2b.site-storage.prefix`（dev `dev/`、staging `staging/`、正式 `prod/`，空值启动失败）；`latest.json`、`snapshots/`、`media/` 都在前缀下，Pages 生产与预览各配自己的 `SNAPSHOT_PREFIX`。
- 站点仓库在 `~/works/voyageseek` 工作（先拉到 `2db4ac9`），不用 scratchpad 克隆。
- **共用代码任务 T1、T3 步 5、T5、T8（若动 `PiiGuard`）、T12 须 12 月 11 日前合并**；其余任务只动新模块。
- 站点：文件名不变（`product-{slug}.html`、`zh/product-{slug}.html`），视觉不变（沿用 `site.css`、`DESIGN.md`）；构建输出目录 `dist`；白名单拷贝，`*.md`、`*.json` 源文件不上线。
- 测试先写；每个任务结束本地跑该模块单测 + `ModularityTest` + 涉及的集成测试。

## Review Focus

1. 发布与编辑并发：运营正在保存时触发发布 → 快照要么是旧版要么是新版，不能是半截（单事务一致性读取）。落 T5。
2. 写 R2 中途失败或进程被杀 → `latest.json` 不变，线上不变，下次运行能继续，不留“发布中”死状态。落 T5。
3. 产品库里产品被封禁或召回后又有人点“发布商品” → 仍被拒，且已上架的在下一次构建消失。落 T3、T5。
4. 文案含 `<script>`、引号、`&`、超长英文单词、中文全角 → 页面按文本显示、不破版、JSON-LD 合法。落 T10。
5. 双击“发布”、两个运营同时发布、5 分钟防抖与手动发布撞在一起 → 只产生一次有效构建，状态不互相覆盖。落 T5。

## 文件结构

```text
modules/b2b/
  api/            B2bError, Bilingual, CategoryAdminApi, ListingAdminApi, KbAdminApi, SitePublishApi, ListingImportApi（及 Command / View）
  domain/         ListingStatus, ListingPublishPolicy, BlockedTerms, SlugRules, SnapshotModel（快照 record 树）, PublishRunStatus
  application/    CategoryService, ListingService, KbService, ProductBlockListener, SnapshotBuilder, SitePublishService, SitePublishJob, SiteLiveCheckJob, CatalogImporter, ListingTranslator, B2bSettings
  infrastructure/ CategoryRepository, ListingRepository, KbRepository, PublishRunRepository, R2SiteStorage, B2bStorageConfiguration
  src/main/resources/b2b/snapshot.schema.json     快照契约，站点仓库 contract/ 下放同一份
channel/channel-open/ api/SiteDeployApi, infrastructure/PagesDeployHookClient, SiteDeployConfiguration
web/web-admin/ …/web/admin/b2b/  B2bCategoryController, B2bListingController, B2bKbController, B2bPublishController, B2bMediaController
frontend/admin-web/src/pages/b2b/ b2bApi.ts, CategoriesPage, ListingsPage, ListingEditor, KbPage, PublishPage, BilingualInput
站点仓库 voyageseek（分支 b2b）：build.sh, package.json, astro.config.mjs, contract/snapshot.schema.json, fixtures/snapshot.json, src/{lib,layouts,components,pages,scripts}, public/, scripts/{fetch-snapshot,images,check-parity,check-links}.mjs, tests/
```

## 执行顺序

```text
T1 ─┬─ T2 ─┐
    └─ T3 ─┼─ T4 ─ T7 ─┐
           ├─ T5 ──────┼─ T13 演示
           └─ T6 ──────┤
T8（依赖 T3、T4）──────┤
T9 ─ T10 ─ T11 ────────┤   （站点，只依赖 T5 的快照契约文件，先用样例并行开工）
T12（独立，可最先做）───┘
```

---

### Task 1: 模块骨架、业务身份、权限、表（12/11 前）

**Files:**
- Create: `modules/b2b/{pom.xml,CLAUDE.md,src/main/java/com/yuanyuan/b2b/package-info.java}`、`api/{package-info,B2bError,Bilingual}.java`
- Create: `db/migration/V202612229430__b2b__catalog.sql`、`…431__config__b2b_identity_flags.sql`、`…432__user__b2b_roles.sql`
- Modify: `pom.xml`（`<module>` 与 dependencyManagement）、`app/pom.xml`、`web/web-admin/pom.xml`、`web/web-admin/src/main/java/com/yuanyuan/web/admin/package-info.java`、`db/table-owners.yml`、`modules/user/.../api/Permissions.java`、`domain/PresetRoles.java`、`AuditRetentionPolicy.java`（前缀 `b2b:` → `ONE_YEAR`）、`app/src/main/resources/application.yml`（`biz.identities."[2b]".capabilities.ai`：provider `claude`、connection `anthropic-main`）、根 `CLAUDE.md` 无需改
- Test: `app/src/test/java/com/yuanyuan/ArchitectureRules.java:354`（`MODULE_PACKAGES`）、`ModularityTest.java:28`（`EXPECTED_MODULES`）、`PresetRolesTest`、`PassportCatalogTest`（键列表与 `hasSize` 11→13）、`AdminGovernanceHttpIntegrationTest`（身份清单 6→9 个；`2b` 排在 `2c` 前，按 code 找而不用下标）、`SpiAdminHttpIntegrationTest` 若有钉住一并改

**Interfaces — Produces:**
- `record Bilingual(String en, String zh)`，`boolean complete()` = 两边 strip 后非空
- `enum B2bError`：`B2B_NOT_FOUND`(NOT_FOUND)、`B2B_CONFLICT`(CONFLICT)、`B2B_SLUG_TAKEN`、`B2B_REF_TAKEN`、`B2B_SLUG_LOCKED`、`B2B_LISTING_NOT_PUBLISHABLE`、`B2B_CATEGORY_IN_USE`、`B2B_CONTENT_BLOCKED`、`B2B_PUBLISH_DISABLED`、`B2B_PUBLISH_RUNNING`、`B2B_AI_UNAVAILABLE`
- 权限 `Permissions.B2B_LISTING="b2b:listing"`、`B2B_PUBLISH="b2b:publish"`、`B2B_KB="b2b:kb"`（其余权限点随步 2、3 加）；预置角色 id 32「B2B 业务员」（listing）、33「B2B 主管」（listing、publish、kb），管理员角色追加全部
- 身份 `2b`、`voyageseek.2b`、`self.voyageseek.2b`；开关 `b2b.site-publish`（0）；sys_config `b2b.publish.debounce-seconds`=300 INT、`b2b.publish.live-timeout-seconds`=900 INT、`b2b.listing.blocked-terms`（STRING，换行分隔；初稿：alibaba、1688、aliexpress、taobao、dhgate、made-in-china、supplier、factory price、wholesale price、阿里巴巴、淘宝、供应商、货源、工厂价、出厂价、FDA approved、medical grade、cure、antibacterial 99、100% safe、best in the world、医用级、治愈、最佳、第一、国家级）、标签 `plat.b2b`（`ext_definition`，targets `["PRODUCT"]`，capabilities NULL，buyer_visible 0）

**表（`V…430`）：**

| 表 | 列（省略 id BIGINT PK、created_at/updated_at、created_by/updated_by） |
|---|---|
| `b2b_category` | slug VARCHAR(64) UNIQUE、name JSON、intro JSON、cover_key VARCHAR(255)、cover_alt JSON、sort INT、enabled TINYINT、version INT |
| `b2b_category_rel` | (b2b_category_id, category_id) PK |
| `b2b_listing` | family_id BIGINT、ref_no VARCHAR(32) UNIQUE、slug VARCHAR(96) UNIQUE、category_id BIGINT、sort INT、content JSON（见 T3 `ListingContent`）、status VARCHAR(16)、first_published_at、unpublish_reason VARCHAR(64)、version INT；KEY(category_id, status)、KEY(family_id) |
| `b2b_listing_product` | (listing_id, product_id) PK、KEY(product_id) |
| `b2b_listing_media` | listing_id、sort、object_key、alt JSON；UNIQUE(listing_id, sort) |
| `b2b_redirect` | from_path VARCHAR(255) UNIQUE、to_path VARCHAR(255) |
| `b2b_kb_article` | code VARCHAR(64) UNIQUE、category VARCHAR(24)、sort、enabled、published_version_id BIGINT NULL、owner_id、version |
| `b2b_kb_version` | article_id、version_no、title JSON、body JSON、status DRAFT/PUBLISHED、reviewed_by、published_at；UNIQUE(article_id, version_no) |
| `b2b_publish_run` | catalog_version VARCHAR(40) UNIQUE、content_sha256 CHAR(64)、status VARCHAR(16)、trigger_type MANUAL/AUTO/ROLLBACK、trigger_by、reason、requested_at、building_at、live_at、fail_reason VARCHAR(255)、version；KEY(status) |
| `b2b_publish_request` | 单行 id=1：dirty TINYINT、dirty_since、requested_by |

- [ ] Step 1：把 `ModularityTest.EXPECTED_MODULES`、`PresetRolesTest`、`PassportCatalogTest`、`AdminGovernanceHttpIntegrationTest` 改成新期望；加 `modules/b2b/src/test/.../BilingualTest`（`new Bilingual("a"," ").complete()` 为 false；`("a","甲")` 为 true）
- [ ] Step 2：`./mvnw -pl app -am test -Dtest=ModularityTest,PresetRolesTest -Dsurefire.failIfNoSpecifiedTests=false`，Expected: FAIL（找不到模块 b2b）
- [ ] Step 3：按上表写迁移、骨架、权限与身份；JSON 列用 `JSON NOT NULL`
- [ ] Step 4：同一命令加 `PassportCatalogTest,MenuPermissionAlignmentTest,AuditRetentionPolicyTest,MessageResourceGuardTest` 全过；`python3 scripts/check-table-owners.py`、`python3 scripts/ops/check-migrations.py` 通过
- [ ] Step 5：commit `feat(b2b): 模块骨架、业务身份与权限（b2b 步 1 T1）`

### Task 2: 展示类目与知识库

**Files:** Create `api/{CategoryAdminApi,KbAdminApi}.java` 与 Command / View、`domain/{SlugRules,BlockedTerms}.java`、`application/{CategoryService,KbService,B2bSettings}.java`、`infrastructure/{CategoryRepository,KbRepository}.java`；Test `SlugRulesTest`、`BlockedTermsTest`、`app/src/test/java/com/yuanyuan/app/b2b/B2bCategoryKbIntegrationTest.java`

**Interfaces — Produces:**
- `CategoryAdminApi`: `long save(SaveB2bCategoryCommand(Long id, Integer version, String slug, Bilingual name, Bilingual intro, String coverKey, Bilingual coverAlt, int sort, List<Long> categoryIds, long operatorId))`、`void setEnabled(long id, int version, boolean enabled, long operatorId)`、`List<B2bCategoryView> list()`
- `KbAdminApi`: `long saveDraft(SaveKbDraftCommand(Long articleId, String code, KbCategory category, int sort, Bilingual title, Bilingual body, long operatorId))`、`void publish(long articleId, long operatorId)`、`void setEnabled(long, boolean, long)`、`List<KbArticleView> list(KbCategory)`、`KbArticleView get(long)`
- `enum KbCategory { COMPANY, PROCESS, SAMPLE, PACKAGING, TERMS, AFTERSALE, FAQ }`
- `SlugRules.isValid(String)`：`^[a-z0-9]+(-[a-z0-9]+)*$`，≤ 96
- `BlockedTerms.hits(List<String> terms, Collection<String> texts) → List<String>`：忽略大小写；纯 ASCII 词按词边界匹配，含中文的按包含匹配
- 类目、知识库、商品任一写操作成功后 `PublishRequests.markDirty(operatorId)`（T5 用；本任务先建 `application/PublishRequests` 只写 `b2b_publish_request`）

- [ ] Step 1：测试

```java
assertThat(SlugRules.isValid("enamel-pin-set")).isTrue();
assertThat(SlugRules.isValid("Enamel_pin")).isFalse();
assertThat(BlockedTerms.hits(List.of("supplier"), List.of("Suppliers Day"))).isEmpty();   // 词边界
assertThat(BlockedTerms.hits(List.of("supplier"), List.of("our Supplier ships"))).containsExactly("supplier");
assertThat(BlockedTerms.hits(List.of("货源"), List.of("稳定货源"))).containsExactly("货源");
```
集成：`slugTakenRejected`（第二个同 slug → `B2B_SLUG_TAKEN`）、`staleVersionConflicts`（→ `B2B_CONFLICT`）、`onlyLeafCategoryBindable`（绑非叶子 → `B2B_NOT_FOUND`）、`disableCategoryWithPublishedListingRejected`（→ `B2B_CATEGORY_IN_USE`，T3 后补数据，先用直接插行）、`draftDoesNotReplacePublished`（发布 v1 后存草稿 v2，`get().published().versionNo()==1`）、`publishRequiresBothLanguages`（缺 zh → `B2B_LISTING_NOT_PUBLISHABLE`）、`kbBlockedTermRejectedOnPublish`（→ `B2B_CONTENT_BLOCKED`）、`writeMarksDirty`
- [ ] Step 2：运行，Expected: FAIL
- [ ] Step 3：实现（叶子判断用 `CatalogAdminApi.getCategoryTree`）
- [ ] Step 4：测试通过；commit `feat(b2b): 展示类目与知识库（T2）`

### Task 3: 展示商品、发布判定、封禁联动

**Files:** Create `api/ListingAdminApi.java` 等、`domain/{ListingStatus,ListingContent,ListingPublishPolicy}.java`、`application/{ListingService,ProductBlockListener}.java`、`infrastructure/ListingRepository.java`；Modify `web/web-buyer` 商品页读取（见 Step 5）；Test `ListingPublishPolicyTest`、`B2bListingIntegrationTest`

**Interfaces — Produces:**
- `record ListingContent(Bilingual title, Bilingual shortText, Bilingual description, Bilingual badge, BilingualList highlights, BilingualList tags, Bilingual useCases, List<SpecRow> specs, Bilingual customization, BilingualList customOptions, BilingualList packaging, Bilingual moq, Bilingual sample, Bilingual leadTime, Bilingual documents, Integer moqQty)`；`record BilingualList(List<String> en, List<String> zh)`；`record SpecRow(Bilingual name, Bilingual value)`；`moq/sample/leadTime/documents` 为空时站点显示 `Confirmed per inquiry` / `按询盘确认`
- `ListingAdminApi`: `long save(SaveListingCommand(Long id, Integer version, long familyId, List<Long> productIds, String refNo, String slug, long categoryId, int sort, ListingContent content, List<MediaItem(String objectKey, Bilingual alt)> media, long operatorId))`；`long createWithProduct(CreateListingWithProductCommand(String requestId, long backendCategoryId, String productTitleEn, SaveListingCommand listing))`（familyId / productIds 由它填）；`ListingPublishCheck check(long id)`；`void publish(long id, int version, long operatorId)`；`void unpublish(long id, int version, String reason, long operatorId)`；`PageResult<B2bListingView> search(B2bListingQuery(Long categoryId, ListingStatus status, String keyword), PageQuery)`；`B2bListingView get(long)`
- `ListingPublishPolicy.check(Facts) → ListingPublishCheck(boolean ok, List<String> reasonKeys)`，`Facts(ListingContent content, List<MediaItem> media, boolean categoryEnabled, List<ProductStatus> products, List<String> blockedHits)`；reasonKeys 取自 `B2B_LISTING_NOT_PUBLISHABLE.{title,description,short,category,image,imageAlt,specs,noProduct,productBlocked,productNotActive,blockedTerm}`
- `createWithProduct`：同一事务内 `saveFamily`（无规格维度）→ `saveProduct(requestId, type GOODS, source PLATFORM, title = productTitleEn, mainImage/media = listing.media)` → `EntityTagApi.tag("PRODUCT", id, "plat.b2b", …, source "SYSTEM")` → 建 listing。以 requestId 在 `b2b_listing` 的 ref_no 唯一键兜底防重

- [ ] Step 1：单测 `ListingPublishPolicyTest`：完整内容 ok；逐项缺失各返回对应 reasonKey；任一产品 `BLOCKED` → `productBlocked`；全部产品非 ACTIVE → `productNotActive`；规格 0 行 → `specs`
- [ ] Step 2：集成 `B2bListingIntegrationTest`：`refTaken`、`slugLockedAfterFirstPublish`（首发后改 slug → `B2B_SLUG_LOCKED`）、`publishRejectedReturnsReasons`（details.reasons）、`createWithProductIsAtomic`（listing slug 冲突时产品库无新增款与产品）、`createWithProductTwiceSameRequestCreatesOne`、`productTaggedAndNoOffer`、`blockedProductUnpublishes`（发 `ProductChanged` BLOCKED → status UNPUBLISHED、unpublish_reason `PRODUCT_BLOCKED`、dirty=1；重复事件只处理一次）、`retiredProductKeepsPublishedAndRaisesTodo`（`TodoCountApi` 类型 `B2B_LISTING_PRODUCT_RETIRED`）、`republishAfterBlockRejected`、`concurrentSaveConflict`
- [ ] Step 3：运行，Expected: FAIL；实现；封禁监听参照 `OfferAvailabilityListener`（`@ApplicationModuleListener` + `ConsumedEventGuard`）；待办登记 `TodoCatalog`
- [ ] Step 4：测试通过
- [ ] Step 5：零售不可见：先写 `app` 集成测试 `b2bOnlyProductIsNotVisibleInRetail`——打了 `plat.b2b` 且无任何 offer 的产品，`/api/buyer/v1` 商品页返回 404、搜索 0 条、sitemap 数据不含。若现状已满足则只留测试；不满足时在 `ProductBuyerApi` 的页面查询里对“款下无任何 offer 且带 `plat.b2b`”返回未找到，并记 `b2b-#4`
- [ ] Step 6：commit `feat(b2b): 展示商品与发布判定（T3）`

### Task 4: 后台接口

**Files:** Create `web/web-admin/src/main/java/com/yuanyuan/web/admin/b2b/{B2bCategoryController,B2bListingController,B2bKbController,B2bMediaController}.java` + DTO；Modify `frontend/api-client/openapi/admin.json` 与 `src/generated`；Test `app/.../B2bAdminHttpIntegrationTest`

**Interfaces — Produces**（全部 JSON，id 为字符串）：

| 路径（前缀 `/api/admin/v1/b2b`） | 权限 |
|---|---|
| `GET/POST /categories`、`PUT /categories/{id}`、`POST /categories/{id}/enabled` | B2B_LISTING |
| `GET/POST /listings`、`GET/PUT /listings/{id}`、`GET /listings/{id}/check`、`POST /listings/{id}/publish`、`/unpublish`、`POST /listings/with-product` | B2B_LISTING |
| `GET/POST /kb`、`GET/PUT /kb/{id}`、`POST /kb/{id}/publish`、`/enabled` | 读 B2B_LISTING 或 B2B_KB，写 B2B_KB |
| `POST /media/uploads` → `ProductMediaApi.createImageUpload`（产品库原接口要 PRODUCT_OFFER，业务员会 403） | B2B_LISTING |

- [ ] Step 1：测试：无权限 403、每个写接口写一条审计（`b2b:*`）、同 Idempotency-Key 重放返回同一结果、`Accept-Language: zh-CN` 时 `B2B_LISTING_NOT_PUBLISHABLE` 的 reasons 为中文、未知 id 404、标题 201 字被 400 拒（标题 ≤ 120、短描述 ≤ 240、描述 ≤ 4000、列表 ≤ 12 条每条 ≤ 160、规格 ≤ 30 行、图片 1–8）
- [ ] Step 2：FAIL → 实现 → `./mvnw -pl app verify -Dtest=AppIntegrationTest -Dopenapi.write=true` 与 `npm run api:types` → PASS
- [ ] Step 3：commit `feat(b2b): 后台接口（T4）`

### Task 5: 快照与发布

**Files:** Create `domain/SnapshotModel.java`、`src/main/resources/b2b/snapshot.schema.json`、`application/{SnapshotBuilder,SitePublishService,SitePublishJob,SiteLiveCheckJob}.java`、`infrastructure/{PublishRunRepository,R2SiteStorage,B2bStorageConfiguration}.java`、`api/SitePublishApi.java`、channel-open `api/SiteDeployApi.java`、`infrastructure/{PagesDeployHookClient,SiteDeployConfiguration}.java`、`web/.../b2b/B2bPublishController.java`；Modify `ArchitectureRules.java:63`（`channelOnlyFrom(root,"open","cs","user","b2b")`）、`JobCatalog.java`（两个任务进 `MANUAL_ALLOWED`）、`application.yml`、`compose.yaml`（透传环境变量）、`shop-alert-rules.yaml`；Test `SnapshotBuilderTest`、`SnapshotSchemaTest`、`PagesDeployHookClientTest`、`B2bPublishIntegrationTest`（MinIO 当 R2）

**Interfaces — Produces:**
- 快照（`schemaVersion` 1，字段顺序固定、列表按 sort 再按 refNo，保证同内容同哈希）：

```json
{"schemaVersion":1,"catalogVersion":"20261124T153000Z-ab12cd34","generatedAt":"…Z",
 "categories":[{"slug","sort","name":{"en","zh"},"intro":{},"cover":{"key":"media/{sha256}.webp","alt":{}}}],
 "listings":[{"refNo","slug","category","sort","title":{},"shortText":{},"description":{},"badge":{},"highlights":{"en":[],"zh":[]},"tags":{},"useCases":{},"specs":[{"name":{},"value":{}}],"customization":{},"customOptions":{},"packaging":{},"terms":{"moq":{},"sample":{},"leadTime":{},"documents":{},"moqQty":null},"images":[{"key","alt":{}}]}],
 "kb":[{"code","category","sort","title":{},"body":{}}],
 "redirects":[{"from","to"}]}
```
  `contentSha256` = 去掉 `catalogVersion`、`generatedAt` 后的规范化 JSON 的 SHA-256；`catalogVersion` = UTC 时间 + `-` + 哈希前 8 位
- `SiteDeployApi.trigger(String site)`（site 只允许 `voyageseek`）→ `DeployTriggerResult(boolean accepted, String detail)`；属性 `shop.channel.site-deploy.hooks.voyageseek`（环境变量 `SITE_DEPLOY_HOOK_VOYAGESEEK`），2 s / 5 s 超时，日志与异常不得含 URL
- `SiteStorage`（b2b 内部接口）：`putIfAbsent(key, contentType, bytes)`、`put(key, contentType, bytes)`、`get(key)`；`R2SiteStorage` 内部持有自己的 `S3ObjectStorage`，**不暴露为 `ObjectStorage` bean**，不调 `ensureBucket()`；属性 `shop.b2b.site-storage.{endpoint,region(auto),bucket(voyageseek-site),prefix,access-key,secret-key}`（`B2B_SITE_S3_*`），未配置时发布抛 `B2B_PUBLISH_DISABLED`
- `SitePublishApi`: `long request(long operatorId)`、`long rollback(String catalogVersion, long operatorId)`、`PublishStatusView status()`、`PageResult<PublishRunView> runs(PageQuery)`
- `PublishRunStatus`: `BUILDING → WAITING_LIVE → LIVE | FAILED`，`SKIPPED`（内容没变）
- `POST /api/admin/v1/b2b/publish`、`POST /publish/rollback`、`GET /publish/status`、`GET /publish/runs`（B2B_PUBLISH）
- 站点版本探测：`shop.b2b.site-url` + `/build-info.json` 的 `catalogVersion`

- [ ] Step 1：单测：`sameContentSameHash`、`onlyPublishedAndEnabledIncluded`、`noInternalFieldsInJson`（序列化结果不含 `familyId`、`productId`、`operator`、`price`）、`matchesSchema`（用 JSON Schema 校验库，加到 b2b 测试依赖）、`hookUrlNeverLogged`
- [ ] Step 2：集成：`publishHappyPath`（桶里有 `{prefix}snapshots/{v}.json`、`{prefix}media/*`、`{prefix}latest.json`=`{"catalogVersion","key","contentSha256"}`，hook 收到 1 次，run=WAITING_LIVE）、`unchangedIsSkipped`、`mediaUploadFailureLeavesLatestUntouched`（run=FAILED，latest 仍是旧版，下一次成功）、`killedBuildingRunIsRecovered`（BUILDING 超 10 分钟的 run 置 FAILED 后可再发）、`doubleRequestOneRun`（第二次 → `B2B_PUBLISH_RUNNING`，不影响 dirty 合并）、`dirtyDebounced`（写 3 次、300 秒内只发 1 次；期间再写则 run 后 dirty 仍为 1）、`consistentRead`（构建读取开启 REPEATABLE READ 单事务，期间更新不混入）、`blockedProductExcludedEvenIfStillPublished`（构建时再核对产品状态）、`liveDetected`、`notLiveIn15MinutesFailsAndWarns`（日志 `B2B_SITE_PUBLISH_FAILED`，P2）、`rollbackPointsLatestAndHooks`、`flagOffRejects`
- [ ] Step 3：FAIL → 实现（`SitePublishJob` 每 30 秒看 dirty 与手动请求，`SiteLiveCheckJob` 每分钟；ShedLock、`JobHeartbeat`；外部 IO 不在事务里；媒体从 `ObjectStorage.get(key, 15 MB)` 取，按字节 sha256 命名）→ PASS
- [ ] Step 3b：T9 建好桶后，用真实 R2 跑 `R2SiteStorageSmoke`（`@EnabledIfEnvironmentVariable(B2B_SITE_S3_ENDPOINT)`：put / putIfAbsent / get / 覆盖 latest）。MinIO 通过不代表 R2 通过；校验和不兼容时把 `S3ObjectStorage` 的 request / response checksum 设为 `WHEN_REQUIRED`（共用代码，回归现有存储测试）
- [ ] Step 4：告警规则加 `B2B_SITE_PUBLISH_FAILED`（参照 :1039），runbook `docs/runbook/b2b-site.md#发布失败`；`python3 scripts/check-alert-rules.py`
- [ ] Step 5：commit `feat(b2b): 站点快照发布（T5）`

### Task 6: 初始导入

**Files:** Create `api/ListingImportApi.java`、`application/CatalogImporter.java`、`web/.../b2b/B2bImportController.java`、`scripts/b2b/import_site_catalog.py`（读站点仓库 `PRODUCT_CATALOG.json` 与 `assets/images/catalog/gallery/{image}-{1..4}-1000.webp`，经后台接口上传图片并提交）；Test `B2bImportIntegrationTest`、`scripts/test_import_site_catalog.py`

**Interfaces — Produces:** `POST /api/admin/v1/b2b/import`（B2B_PUBLISH，`dryRun` 参数）→ `B2bImportReport(int created, int updated, int unchanged, List<ImportTodo(String refNo, String field, String note)> todos)`；字段映射：`ref→refNo`、`page` 去 `product-` 与 `.html`→slug、`short/badge/tags/desc/highlights/custom/use/specs/custom_opts` 的 `_en/_zh` 合成双语；`trade_info.note/pack/terms/flow/faq` → 知识库 `site-note`(COMPANY)、`site-packaging`(PACKAGING)、`site-terms`(TERMS)、`site-flow`(PROCESS)（列表按一行一条）、`faq-1…n`(FAQ，标题=问、正文=答）

- [ ] Step 1：测试：用仓库内样例（3 个商品、2 类目）：首次 created=3、重跑 unchanged=3、改标题重跑 updated=1 且 slug 不变、`dryRun` 不写库、en/zh 规格行数不等 → 该商品进 todos 不导入、后台已人工改过的商品（version > 导入版本）默认不覆盖并进 todos、后台类目不存在时在根「B2B 贸易」下建叶子（无合规标记，进 todos 提示“零售前补”）
- [ ] Step 2：FAIL → 实现 → PASS；用真实 `2db4ac9` 数据在本地 dev 跑 dryRun，报告写进 PR（期望 24 商品、5 类目、知识库 4 + 5 篇）
- [ ] Step 3：commit `feat(b2b): 导入站点现有商品（T6）`

### Task 7: 后台页面

**Files:** Create `frontend/admin-web/src/pages/b2b/*`（见文件结构）；Modify `menu.tsx`（「B2B 贸易」→ 展示商品、展示类目、知识库、站点发布）、`router.tsx`、`menu.test.tsx`、`src/locales/{zh-CN,en-US}.json`

- [ ] Step 1：组件测试：`BilingualInput` 中英并排、缺一边显示“待补”；`ListingEditor` 发布按钮按 `/check` 结果置灰并逐条列原因；版本冲突提示“内容已被他人修改，刷新后重试”且不丢本地输入；`PublishPage` 四种状态文案（等待构建 / 已上线 / 失败可重试 / 无改动）、15 秒轮询、离开页面停止
- [ ] Step 2：FAIL → 实现（列表 Table + 编辑 Drawer，参照 `SourceCatalogPage`、`HelpPagesPage`；选款用现有产品库搜索接口，业务员没有产品库权限时只能走“同一表单新建”）
- [ ] Step 3：`npm run test -w admin-web`、`npm run lint`、`npm run build -w admin-web` 通过；本地起后端用浏览器走一遍：建商品 → 传图 → 发布 → 站点发布
- [ ] Step 4：commit `feat(admin): B2B 商品与发布页面（T7）`

### Task 8: AI 翻译草稿

**Files:** Create `application/ListingTranslator.java`、`src/main/resources/prompts/b2b-listing-translate/v1.md`、`db/migration/V202612229433__agent__b2b_prompts.sql`；Modify `ListingAdminApi`（`TranslateDraft translate(TranslateListingCommand(ListingContent content, String from, String to, long operatorId))`）、`B2bListingController`（`POST /listings/translate`）、`ListingEditor`；Test `ListingTranslatorTest`、`evals` 8 条（参照 growth-creative）

- [ ] Step 0：单测把 24 个商品的真实文案逐条过 `PiiGuard`（STRICT），记录命中数。有命中则本任务先做 `AiCallCommand.piiMode`（默认 STRICT；`PUBLIC_CONTENT` 只允许登记的技能用，ArchUnit 守护，见设计 §7.2），无命中则不动，留到步 4
- [ ] Step 1：测试：返回只含目标语言字段且列表长度与源一致，否则 `B2B_AI_UNAVAILABLE`；提示词变量不含 id；AI 关闭或超预算 → `B2B_AI_UNAVAILABLE`，表单内容不丢；AI 调用不在事务内；不写库（只回草稿）
- [ ] Step 2：FAIL → 实现（参照 `growth/application/CreativeGenerator`，`BizContext.of("self.voyageseek.2b")`，角色 `editor`，档位 LIGHT）→ PASS（claude-mock）
- [ ] Step 3：commit `feat(b2b): 商品文案翻译草稿（T8）`

### Task 9: Pages 发布链路验证与 build.sh（站点仓库）

**需用户先确认**：推一次 `master`（只加 `build.sh`，内容与现构建命令相同）、改 Pages 构建命令为 `sh build.sh`、建 R2 桶 `voyageseek-site` 与两对 S3 密钥（后端读写、Pages 只读，均限本桶）、建分支 `b2b` 的 deploy hook、预览环境变量。

- [ ] Step 1：`master` 提交 `build.sh`：`set -eu; rm -rf dist; mkdir -p dist; cp *.html robots.txt sitemap.xml dist/; cp -R assets zh dist/`；本地比对 `sh build.sh` 与原命令的 `dist` 逐文件相同（`diff -r`）
- [ ] Step 2：改构建命令，手动重新部署 master，抽查 10 个页面与 `SEASONAL_SOURCES.md` 仍 404；记录改前配置以便回退
- [ ] Step 3：建 `b2b` 分支，`build.sh` 临时写出 `dist/build-info.json`（含时间）；建 hook 并 POST，确认 `b2b.voyageseek.pages.dev/build-info.json` 变化、`voyageseekllc.com` 不变。**不通**：改用 Pages API 按分支建部署（`SiteDeployApi` 实现换掉，接口不变），结果写进 `docs/design-changes/b2b.md`
- [ ] Step 4：结果与操作步骤写 `docs/runbook/b2b-site.md`，commit

### Task 10: Astro 站与内容一致性（站点仓库，分支 `b2b`）

**Files:** 见文件结构。**Consumes:** T5 的快照契约（`contract/snapshot.schema.json` 与后端同一份，`npm run check` 比对哈希常量）。

**Produces:** `src/lib/snapshot.ts`：`loadSnapshot(): Promise<Snapshot>`（来源：R2 的 S3 接口，`aws4fetch` 以只读密钥对签名，环境变量 `R2_ENDPOINT`、`R2_BUCKET`、`SNAPSHOT_PREFIX`、`R2_ACCESS_KEY_ID`、`R2_SECRET_ACCESS_KEY`，先读 `latest.json` 再读快照与媒体；`CF_PAGES=1` 时缺任一变量即构建失败，本地缺省读 `fixtures/snapshot.json`）；页面：`index`、`product-catalog`、`product-[slug]`、`collections`、`about`、`contact`、`trade-policy`、`shipping-returns`、`terms`、`privacy`、`buyer-inquiry`、`inquiry-list`、`404`，各 en 与 `zh/`；`/build-info.json` `{catalogVersion, commit, builtAt}`

- [ ] Step 1：先写 `scripts/check-parity.mjs`：对 master 产物与新产物逐页比对——标题、description、canonical、hreflang、JSON-LD 类型、正文文本（去空白）、图片数、站内链接目标；48 对跳转页改由 `_redirects` 覆盖；差异须在 `parity-allow.json` 写明理由（预期的：Retail 链接去掉、聊天脚本去掉、导航服务端输出）
- [ ] Step 2：`fixtures/snapshot.json` 由 T6 映射脚本从 `PRODUCT_CATALOG.json` 生成（`scripts/b2b/import_site_catalog.py --emit-snapshot`）
- [ ] Step 3：`node --test tests/`：快照 schema 不符 → 构建失败；`schemaVersion` 2 → 失败；标题含 `<script>alert(1)</script> & "x"` → HTML 转义、JSON-LD 可 `JSON.parse`；缺 moq → 显示 `Confirmed per inquiry` / `按询盘确认`；一张图的商品不出缩略图条；空类目不出现在目录与首页；120 字连续英文不撑破 390 宽
- [ ] Step 4：FAIL → 实现（`build.format="file"`，图片 sharp 出 400 / 1000 webp，sitemap 用无 `.html` 的规范地址，与现状一致）→ PASS；`check-parity` 0 未解释差异
- [ ] Step 5：commit（分支 `b2b`，不动 master）

### Task 11: 站点交互、跳转、安全头与检查门禁（站点仓库）

- [ ] Step 1：测试（Playwright，375 / 390 / 430 / 1280，en + zh）：目录搜索、分类锚点、图库切换、选品清单增删（`inquiry-list` 改文本节点：localStorage 写入 `<img onerror>` 标题不执行）、询盘邮件正文分行、`?chat_demo=` 无效果、键盘可达、无控制台错误、无横向滚动
- [ ] Step 2：实现 TypeScript 脚本；`public/_redirects`（48 对旧跳转页 + 快照 redirects）、`public/_headers`（CSP `default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'`——内联样式如可去掉则收紧；HSTS、nosniff、Referrer-Policy、frame-ancestors 'none'）；Functions 留到步 2
- [ ] Step 3：`npm run check` = 类型 + 单测 + 构建 + parity + 站内链接 + 双语一致 + Playwright，全过；commit；推分支 `b2b` 看预览站

### Task 12: 空密钥启动与 B2B 部署档

**Files:** Create `deploy/env/prod-b2b.env`；Modify `scripts/deploy-prod.sh`（`--profile b2b`：跳过 :174–177、:184 与 :211–216 的支付 / 物流检查，仍要数据密钥、邮件、R2、hook）、`compose.yaml:101,173`（空值可传入：`${VAR-默认}`）；Test `scripts/test_deploy_domains.py` 旁新增 `scripts/test_deploy_prod_profile.py`

- [ ] Step 1：测试：`--profile b2b` 缺 R2 密钥失败、缺 Stripe 通过、任何 `*-mock` 服务在 compose 配置里出现即失败；默认 profile 行为逐字不变
- [ ] Step 2：实现；本机用空 `STRIPE_API_KEY`、`EASYPOST_API_KEY` 与 `ADDRESS_VERIFIER=stub` 启动 web + worker，`/actuator/health` UP；逐个核对定时任务空跑的报错与告警，清单写进 `docs/runbook/b2b-site.md`；不能启动的接入包改为非关键加载并记设计变更
- [ ] Step 3：commit `feat(deploy): B2B 部署档与空密钥启动（T12）`

### Task 13: 联调演示与收尾

- [ ] Step 1：staging 部署；R2 / hook / 预览变量配好（T9 清单）；导入 24 商品；发布
- [ ] Step 2：`scripts/demo/b2b/catalog_publish.py` 逐项断言：改标题发布 → 预览站中英文 ≤ 15 分钟更新；下架 → 页面消失且旧地址按跳转或 404；封禁产品 → 自动下架并重建；`docker stop shop-staging` → 预览站全部页面 200；回到上一版；旧 URL（master sitemap 的 70 条中的全部）可达
- [ ] Step 3：步 1 验收记录写 `docs/demos/b2b-step1/`，更新 `docs/plans/b2b-voyageseek.md`、`docs/design-changes/b2b.md`（含 `plat.b2b` 标签名、媒体上传接口、空密钥结果）、`docs/design/`、Claude Docs、事件目录与定时任务页、`docs/handoff.md`
- [ ] Step 4：生产切换（master 换 Astro）**不在本步**：等步 2 完成、服务器就绪后再问用户
