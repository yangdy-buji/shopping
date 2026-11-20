# growth — 引流（社媒帖子）

> 平台 SPI 计划 G2（2026-11-19）新建。规格以设计文档为准：`docs/design/01-总纲/19-引流与流量分析.md`「AI 内容生成、人工编辑与审核」「发布 SPI 与排期发布」「来源归因 → 链接规范、短链」「模块与数据表」「避坑」；评审页 `20-子系统联通性评审与优化建议.md` A6、A8、B13。计划 `docs/plans/platform-spi-wave4.md` G2（G3 发布、G4 联动与效果在本模块继续）。
> 细化与偏差见 `docs/design-changes/platform-spi.md` #710–#729。

## 职责
社媒账号、引流活动、帖子创意与各平台变体（AI 生成 + 人工编辑）、模板出图、自动检查、审核与排期、发布队列（只写入，G3 执行）。每个变体一个短链。

## 包结构
- `api`：`PostDraftApi`（`createDraft`，后台与选品复盘「加推」共用，`requestId` 幂等；不要在事务里调用）、`PostAdminApi`（status、get、list、editPost、editVariant、check、submitForReview、approve、reject、schedule、archive、renderImage、revertForUnlicensedAssets）、`GrowthAccountApi`、`CampaignApi`、`Platform`（utmSource 小写）、`PostStatus`、`GrowthError`（GRW_，details.issues 带检查问题）
- `domain`（纯函数）：`PlatformRules`（各平台字数、话题标签、图片数、链接是否可点的静态表；G3 起以接入包 PlatformProfile 为准）、`ScheduleSpreader`（同商品各平台错峰，业务日洛杉矶）、`PriceMentions`（文案里的 $ 金额）、`CampaignCodes`、`VariantLinks`（UTM 与帖子链接）、`RenderSignature`（出图签名，与买家站同算法）
- `application`：`PostService`（生成、编辑、归档、授权变更置回草稿）、`PostReviewService`（检查、提交、审核通过写队列、驳回、改排期）、`PostAdminService`、`CreativeGenerator`（AI）、`PostChecks`（自动检查）、`ProductFacts`（商品、售价、可售库存）、`TemplateRenderer`（出图）、`PostViews`、`AccountService`、`CampaignService`、`GrowthSettings`
- `infrastructure`：`GrowthRepository`（JdbcClient，grw_*）、`PublishQueueWriter`（grw_publish_task 唯一写入器）
- 资源：`prompts/growth-creative/v1.md`（登记 V202612229361，改正文必须升版本并新增 `__agent__` 迁移）

## 关键规则
- **发布队列只能由审核通过写入**：`PublishQueueWriter.enqueue` 的 SQL 条件核对帖子 APPROVED / SCHEDULED 且有审核人（否则 0 行 → GRW_NOT_APPROVED）；ArchUnit 规则限定只有 `PostReviewService` 调用。审核通过后再改帖子任何内容（创意或变体）→ 回到 DRAFT、撤出队列（PENDING 置 CANCELLED），须重新审核。
- 审核：动作网关 N2 合并前，growth 自己的状态机 DRAFT → IN_REVIEW → APPROVED → SCHEDULED，审核权限 `growth:review`（人工审核即执行）。N2 合并后：「提交审核」改为 `ActionGatewayApi.submit(post.publish)`，`PostPublishAction`（本模块实现 `AgentAction`，总控决定 W4-2）的 execute 委托 `PostReviewService.approve`。
- 自动检查（提交审核与审核通过时各一次，G3 发布前再跑）：红线与违禁词（agent `ContentGuardApi`）、价格（文案 $ 金额 = 引用商品某在售 offer 的当前售价或划线价）、在售与可售库存 ≥ `growth.stock.min-for-post`、平台限制、素材社媒授权（agent `AssetApi.usable`）、启用中的同平台账号。
- AI：只经 agent `AiCompletionApi`；变量里商品与素材用短编号（P1 / A1），不放雪花 id（长数字会被个人信息守卫当成卡号）；AI 未开启、超预算、不可用或输出不合法 → 空白变体（aiStatus UNAVAILABLE / FALLBACK）。AI 调用在事务外。
- 短链：每个变体在与变体同一事务里建一个（`ShortLinkAdminApi.create`，目标为买家站商品页或首页），`utm_content = pv_<变体 id 的 base36>`。
- 素材：保存变体时先 `releaseUsage` 再 `bindUsage(POST_VARIANT, 变体 id, SOCIAL_ORGANIC)`，有不可用的整个保存失败；后台改素材授权（web-admin `AssetAdminController`）后调 `revertForUnlicensedAssets` 把受影响的未发布帖子置回草稿。
- 出图：买家站 `frontend/buyer-web/src/app/api/internal/post-template/[template]/route.tsx`（next/og），HMAC 签名覆盖全部参数与图片地址、5 分钟有效；后端存对象存储公开前缀 `assets/<sha256>.png`（与 G1b 素材转存同一约定），登记 OWN 素材。
- 开关（默认关）：`growth.enabled`（关：后台只读、不能生成草稿）、`growth.ai-creative`；sys_config `growth.stock.min-for-post`（20）、`growth.schedule.min-gap`（PT2H）、`growth.account.warmup-days`（21）。配置 `shop.growth.render-key`（GROWTH_RENDER_KEY）+ `shop.buyer-web.internal-url`。

## 依赖的模块
`allowedDependencies = {"config :: api", "analytics :: api", "agent :: api", "product :: api", "inventory :: api"}`（G4 再加 promotion）。不依赖 selection（趋势主题 id 与证据由调用方传入）。调用方：web-admin `growth/PostAdminController`、`GrowthAccountAdminController`、`CampaignAdminController`（`/api/admin/v1/growth/**`），`agent/AssetAdminController`（授权变更后置回草稿）。

## 归属的表
`db/table-owners.yml`（module: growth）：grw_account、grw_campaign、grw_post、grw_post_variant、grw_publish_task（V202612229359）。开关与参数在 config 的 V202612229360；提示词登记在 agent 的 V202612229361；权限在 user 的 V202612229362。

## 权限
`growth:read`（查看）、`growth:edit`（建帖、编辑、出图、提交审核、归档、活动）、`growth:review`（审核通过 / 驳回、排期）、`growth:account`（社媒账号，敏感）；自营运营（id 2）预置。审计前缀 `growth:`（7 年）。

## 测试
- 单测：`domain/ScheduleSpreaderTest`、`domain/PlatformRulesTest`、`domain/PriceMentionsAndLinksTest`、`domain/RenderSignatureTest`（与买家站同一组测试向量）
- 集成（app）：`GrowthPostIntegrationTest`（幂等、每个变体自己的短链、未审核不进发布队列与审核后再编辑撤出、红线拦截、价格不一致、库存不足、未授权素材与撤销后置回草稿、AI 不可用给空白模板）
- 前端：buyer-web `src/lib/post-template.test.ts`、`src/app/api/internal/post-template/[template]/route.test.ts`；admin-web `src/pages/growth/PostEditorPage.test.tsx`、`src/menu.test.tsx`

## 未做（交 G3 / G4 / N2 之后）
发布执行与回执、配额与按次成本（G3）；link-in-bio、商品不可售暂停排期帖、效果报表、渠道券码（G4）；动作网关审核与 `post.publish` L1 策略（N2 合并后）。
