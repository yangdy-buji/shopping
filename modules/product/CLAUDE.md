# product — 商品（含评价、发品协议）

> 迭代 0 骨架，随功能开发补全。规格以设计文档为准：`docs/design/01-总纲/`。

## 职责
商品（含评价、发品协议）。详见设计分页：03-商品（产品库与商家商品）/*；14-评价。

## 包结构
- `com.yuanyuan.product.api`：对外接口（interface）、DTO（record，命令以 Command 结尾，查询结果以 View 结尾）——其他模块唯一可依赖的包（`@NamedInterface("api")`）
- 领域事件：不放在本模块，放在事件契约库 shop-events 的 `com.yuanyuan.events.product` 包（实现 `DomainEvent` 的 record；只有本模块能构造，设计变更 A）
- `com.yuanyuan.product.domain` / `application` / `infrastructure`：模块内部，其他模块不可访问

## 对外 api
- `PriceQueryApi`（切片 2 契约）
- 发品协议 listing-protocol（切片 3；设计“Agent 发品与发品协议”）：
  - `ListingProtocolApi`：`getSpec`（ETag / notModified）、`searchCategories`、`validate`（dryRun）、`submit`（幂等键 (sellerId, externalRef, revision)，revision 不连续抛 `LISTING_REVISION_CONFLICT`）、`getSubmission`、`listSubmissions`、`withdraw`；DTO（Issue、IssueLocation、SubmissionView…）嵌套在接口内
  - `ListingProtocolAdminApi`：提交记录列表 / 详情（含原文）、按字段或章节驳回、通过（仅无产品提交时）
  - `ListingSkillPackApi`：技能包文件、整包 zip 与 sha256、agent-skills.json、llms.txt（web-open 以 /skills/listing/… 提供）
  - 错误码 `ListingError`（LISTING_）；事件（shop-events `events.product`）：`ListingSubmissionApproved`、`ListingSubmissionRejected`

## 发品协议子域（`*.listing` 包）
- `domain.listing`：纯 Java。`ListingMarkdownParser`（YAML 头部 + 固定章节，记录每个字段路径与章节的行号）、`ListingValidator`（唯一校验器，逐个实现设计的同步 Issue 代码；输出规范化文档）、`ListingSpecGenerator`（按类目生成模板 / 字段说明 / JSON Schema / 示例 / ETag）、`IssueCode`（代码表，含补充的 WARNING `SPECIFICATION_CONFLICT`）、`ContentRules`、`Gtin`
- `application.listing` 模块内端口（由 catalog / offer 子域实现）：
  - `ListingCatalogSource`：类目与属性模板、叶子类目搜索、品牌、GTIN 映射、sellerSku 归属、保修条款、offer 状态（只读）
  - `ListingConverter`：同步校验通过后在同一事务内“先匹配后建品”生成 offer 草稿与 product_submission；`withdraw` / `reject` 联动产品提交
  - `ListingImageInspector`：抓图检查（生产实现 `infrastructure.listing.HttpListingImageInspector`：http/https、禁内网与保留地址、逐跳复查重定向、15 MB、10 分钟缓存）
- 提交流程：解析 → 幂等 / revision 检查 → 事务外校验（含抓图）→ 事务内落库（VALIDATION_FAILED 或 IN_REVIEW）、旧的 IN_REVIEW 置 SUPERSEDED 并撤回其产品提交、调用 `ListingConverter`、写 listing_submission_offer；快速通道直接 APPROVED
- 监听：`ProductSubmissionReviewed` → APPROVED / REJECTED；`OfferChanged(ON_SHELF)` → PUBLISHED（按 eventId 幂等）
- 技能包源码：`src/main/resources/listing/skill/`（SKILL.md、CHANGELOG、compliance、示例、自检脚本）；字段字典、Issue 代码表、JSON Schema 与常用类目模板（`shop.listing.skill.template-category-ids`）运行时由同一套规范生成
- 配置：`shop.listing.images.allow-private-hosts`（仅本地调试）；单号 `LS` + 雪花 id 的 36 进制

## 测试
- `ListingValidatorTest`：黄金样例（`listing/skill/examples/keyboard.md`）与每个同步问题代码；`ListingSpecAndRulesTest`、`HttpListingImageInspectorTest`、`ListingSkillPackServiceTest`
- 端到端：app 的 `ListingProtocolIntegrationTest`（端口替身见 app 的 `PendingSliceStubsListing`）

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、inventory。监听其他模块的事件只依赖 shop-events，不算模块依赖。

## 归属的表
登记在 `db/table-owners.yml`（module: product）。

## 禁止事项
- 不访问其他模块的内部包、不读写其他模块的表、不跨模块 join
- 不得直接访问外部系统，外部调用一律经 channel 模块；不得调用接口模块（web-*）
