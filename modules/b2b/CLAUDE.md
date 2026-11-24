# b2b — B2B 贸易站（VoyageSeek）

> B2B 步 1（目录与发布）新建。规格以设计文档为准：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §4.1–4.2；实施计划见 `docs/plans/` 下的 B2B 步 1 计划。

## 职责
展示类目、商品展示内容（款级双语内容、展示图、旧路径跳转）、知识库（步 2、3）、站点快照发布（去抖、构建、上线确认、回滚）。业务身份固定 `self.voyageseek.2b`，不调用 `BizIdentityApi.resolve`（它只会返回 2c）。

## 包结构
- `api`：`B2bError`（B2B_ 前缀，中英文提示在 common-core i18n 资源）、`Bilingual`（`{en, zh}`，`complete()` 两边非空）
- `api` 另有 `CategoryAdminApi`、`KbAdminApi`、`KbCategory`；`domain`：`SlugRules`、`BlockedTerms`；`application`：`B2bCategoryService`（不叫 CategoryService，避免与 product 的 bean 名冲突）、`KbService`、`B2bSettings`、`PublishRequests.markDirty`（写操作同事务标记待发布）；`infrastructure`：各 Repository

## 关键规则
- 价格、库存、供应商、货源链接不得出现在 `b2b_listing`、快照与站点仓库的任何内容里。
- 双语字段统一 JSON `{ "en": …, "zh": … }`；乐观锁用 `version` 条件更新，影响 0 行抛 `B2B_CONFLICT`。
- 功能开关 `b2b.site-publish` 默认关；sys_config：`b2b.publish.debounce-seconds`（300）、`b2b.publish.live-timeout-seconds`（900）、`b2b.listing.blocked-terms`（换行分隔的违禁词）。
- 权限：`b2b:listing`、`b2b:publish`（敏感）、`b2b:kb`；预置角色 32「B2B 业务员」（listing）、33「B2B 主管」（listing、publish、kb）；审计前缀 `b2b:` 留存 1 年。
- 商品标签 `plat.b2b`（ext_definition，targets PRODUCT，买家不可见）。AI 绑定在 `biz.identities."[2b]"`（provider claude、connection anthropic-main）。

## 依赖的模块
`allowedDependencies = {"config :: api", "product :: api"}`（叶子类目判断；当前只列代码实际用到的，后续任务加入 product、user、agent、channel-open）。调用方：web-admin `/api/admin/v1/b2b/**`（随后续任务加入）。

## 归属的表
`db/table-owners.yml`（module: b2b）：b2b_category、b2b_category_rel、b2b_listing、b2b_listing_product、b2b_listing_media、b2b_redirect、b2b_kb_article、b2b_kb_version、b2b_publish_run、b2b_publish_request（V202612229430）。身份、开关、参数与标签在 config 的 V202612229431；角色在 user 的 V202612229432。
