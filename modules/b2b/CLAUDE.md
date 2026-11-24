# b2b — B2B 贸易站（VoyageSeek）

> B2B 步 1（目录与发布）新建。规格以设计文档为准：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §4.1–4.2；实施计划见 `docs/plans/` 下的 B2B 步 1 计划。

## 职责
展示类目、商品展示内容（款级双语内容、展示图、旧路径跳转）、知识库（步 2、3）、站点快照发布（去抖、构建、上线确认、回滚）。业务身份固定 `self.voyageseek.2b`，不调用 `BizIdentityApi.resolve`（它只会返回 2c）。

## 包结构
- `api`：`B2bError`（B2B_ 前缀，中英文提示在 common-core i18n 资源）、`Bilingual`（`{en, zh}`，`complete()` 两边非空）
- `api` 的 `ListingAdminApi`（展示内容建改、同时建产品、发布判定、发布、下架、查询）与 `ListingContent` 等值对象（字段归一，不为 null）；`domain.ListingPublishPolicy` 是唯一的发布判定（展示与执行共用）；`application`：`ListingService`、`ListingProducts`（经 product api 查产品归属与状态、反查）、`ProductBlockListener`、`B2bTodoCounts`
- `api` 另有 `CategoryAdminApi`、`KbAdminApi`、`KbCategory`；`domain`：`SlugRules`、`BlockedTerms`；`application`：`B2bCategoryService`（不叫 CategoryService，避免与 product 的 bean 名冲突）、`KbService`、`B2bSettings`、`PublishRequests.markDirty`（写操作同事务标记待发布）；`infrastructure`：各 Repository

## 关键规则
- 价格、库存、供应商、货源链接不得出现在 `b2b_listing`、快照与站点仓库的任何内容里。
- 双语字段统一 JSON `{ "en": …, "zh": … }`；乐观锁用 `version` 条件更新，影响 0 行抛 `B2B_CONFLICT`。
- 写操作加锁顺序：类目行 → 展示内容行 → `b2b_publish_request`（markDirty 放最后）。类目停用锁同一类目行。
- 发布与“改已发布的内容”：先锁行、写好关联行，再在新事务里读最新已提交的产品状态；封禁监听在封禁提交后反查关联行（FOR SHARE，等未提交的）并锁展示内容行，所以任何先后都会下架。不要把状态读取挪到写关联行之前。
- 已发布的内容保存后仍须满足发布条件，否则整个保存拒绝；草稿保存不标记待发布。
- `createWithProduct` 以 `b2b_listing.request_id` 幂等；建款、产品、标签 `plat.b2b`、展示草稿同一事务，不建 offer。只给 B2B 用的款（带标签、无 offer）零售商品页 404（b2b-#4，判定在 product `getFamilyDetail`）。
- 展示图只收 `ObjectStorage.PUBLIC_PREFIXES` 下的 jpg / jpeg / png / webp key，1–8 张；slug 最长 80（快照契约）。
- 类目“完整”= 名称、简介、封面替代文本双语且封面 key 有效（`CategoryRules`、`MediaKeys`，与展示图同一规则）。不完整的类目可以保存，但不能发布进去；启用且有已发布内容的类目不能改成不完整（`B2B_CATEGORY_IN_USE`，类目行锁内判）。T5 快照略过不完整或停用的类目。
- 连接数：`check` / `publish` / 改已发布的内容在本事务之外另开新事务读产品状态，每次同时占 2 个数据库连接；不要在列表页逐行调用 `check`，也不要在同一外层事务里建产品又发布（新事务看不到未提交的产品）。
- 待办 `B2B_LISTING_PRODUCT_RETIRED`：已发布内容里有停产产品（不自动下架）。
- 功能开关 `b2b.site-publish` 默认关；sys_config：`b2b.publish.debounce-seconds`（300）、`b2b.publish.live-timeout-seconds`（900）、`b2b.listing.blocked-terms`（换行分隔的违禁词）。
- 权限：`b2b:listing`、`b2b:publish`（敏感）、`b2b:kb`；预置角色 32「B2B 业务员」（listing）、33「B2B 主管」（listing、publish、kb）；审计前缀 `b2b:` 留存 1 年。
- 商品标签 `plat.b2b`（ext_definition，targets PRODUCT，买家不可见）。AI 绑定在 `biz.identities."[2b]"`（provider claude、connection anthropic-main）。

## 依赖的模块
`allowedDependencies = {"config :: api", "product :: api"}`（叶子类目判断、建款与产品、打标签、产品状态；当前只列代码实际用到的，后续任务加入 user、agent、channel-open）。订阅 `events.product.ProductChanged`（消费者 `b2b.product-block`，只处理 BLOCKED）。调用方：web-admin `/api/admin/v1/b2b/**`（随后续任务加入）。

## 归属的表
`db/table-owners.yml`（module: b2b）：b2b_category、b2b_category_rel、b2b_listing、b2b_listing_product、b2b_listing_media、b2b_redirect、b2b_kb_article、b2b_kb_version、b2b_publish_run、b2b_publish_request（V202612229430；`b2b_listing.request_id` 在 V202612229435）。身份、开关、参数与标签在 config 的 V202612229431；角色在 user 的 V202612229432。
