# b2b — B2B 贸易站（VoyageSeek）

> B2B 步 1（目录与发布）新建。规格以设计文档为准：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §4.1–4.2；实施计划见 `docs/plans/` 下的 B2B 步 1 计划。

## 职责
展示类目、商品展示内容（款级双语内容、展示图、旧路径跳转）、知识库（步 2、3）、站点快照发布（去抖、构建、上线确认、回滚）；采购商、询盘、附件、商机（步 2，§5）。业务身份固定 `self.voyageseek.2b`，不调用 `BizIdentityApi.resolve`（它只会返回 2c）。

## 包结构
- `api`：`B2bError`（B2B_ 前缀，中英文提示在 common-core i18n 资源）、`Bilingual`（`{en, zh}`，`complete()` 两边非空）
- `api` 的 `ListingAdminApi`（展示内容建改、同时建产品、发布判定、发布、下架、查询）与 `ListingContent` 等值对象（字段归一，不为 null）；`domain.ListingPublishPolicy` 是唯一的发布判定（展示与执行共用）；`application`：`ListingService`、`ListingProducts`（经 product api 查产品归属与状态、反查）、`ProductBlockListener`、`B2bTodoCounts`
- `api` 另有 `CategoryAdminApi`、`KbAdminApi`、`KbCategory`；`domain`：`SlugRules`、`BlockedTerms`；`application`：`B2bCategoryService`（不叫 CategoryService，避免与 product 的 bean 名冲突）、`KbService`、`B2bSettings`、`PublishRequests.markDirty`（写操作同事务标记待发布）；`infrastructure`：各 Repository

- 站点发布：`api.SitePublishApi`（请求、回滚、状态、记录）；`domain`：`SnapshotModel`（字段顺序即 JSON 顺序）、`SnapshotRules`（schema 管不到的规则）、`SiteImages`、`SiteStorage`（站点桶端口）、`PublishFailure`；`application`：`SnapshotReader`（一个 REPEATABLE READ 只读事务读完）、`SnapshotBuilder`（纯计算）、`SnapshotJson`（规范化 JSON 与哈希）、`SnapshotValidator`、`SitePublisher`（worker 一轮）、`SiteLiveChecker`、`SitePublishService`、两个任务；`infrastructure`：`R2SiteStorage`、`SiteBuildInfoClient`、`PublishRunRepository`
- 初始导入（b2b-#8、#9）：`api.ListingImportApi`（`importCatalog`、`knownImages`）、`application.CatalogImporter`（入口与编排；每个商品 / 类目 / 文章各自一个事务，预演只读；iteration-5 #881 拆出 `CategoryImporter`、`ListingImporter`、`KbImporter`、`ImportRun`、`ImportRecords`，以及与规格表导入共用的 `ImportHashes`、`BackendCategories`、`ImportTexts`）、`infrastructure.ImportItemRepository`（表 `b2b_import_item`）；入口 web-admin `B2bImportController`（`/api/admin/v1/b2b/import`），脚本 `scripts/b2b/import_site_catalog.py`，运行说明 `docs/runbook/b2b-import.md`。重跑与“后台人工改过”用内容哈希判定，不用版本号（发布也会升版本）；内容没变不写库、不升版本、不标待发布；slug 更新时沿用库里的；只写草稿；输入里的价格、库存、供应商、货源链接不读取。

- 规格表导入（b2b-#44）：`api.SpecSheetImportApi` → `application.SpecSheetImporter`（入口与编排；iteration-5 #882 拆出 `SpecSheetCategories`、`SpecSheetListings`、`SpecSheetContents`、`SpecSheetTrades`、`SpecSheetRun`；一个系列一个事务；展示商品按参考编号、变体产品与底价按导入键 `b2b_product_trade.source_key` 幂等；内容哈希记在 `b2b_import_item`，后台改过不覆盖）；`ListingAdminApi` 一次建款 + 多变体产品（变体属性「款式」，`VariantAttribute`）与追加变体；`api.ProductTradeAdminApi` / `application.ProductTradeService` / `infrastructure.ProductTradeRepository`（表 `b2b_product_trade`，底价、交货条件、起订量、原始行，只给 `b2b:cost`）。报价行 `belowFloor` 由 `QuoteService` 按 `floorsByListing`（同币种最低底价）算，只是布尔。脚本 `scripts/b2b/import_spec_sheet.py`、清单 `scripts/b2b/spec_sheet_cosmetics.json`，运行说明 `docs/runbook/b2b-import.md`。
- 展示内容可选字段 `ingredients`、`variants`（`VariantItem`，`productId` 只在后台）、`detailImages`（b2b-#44）：快照里空的省略；款式图、详情图同样经 `mediaKey` 上传站点桶；AI 知识带款名、条码与截断的成分。底价、ITF-14、装箱原始数据只在 `b2b_product_trade`，不得进展示内容。
- 采购商与询盘（步 2 T5，b2b-#28）：`api.B2bGuardApi`（人机验证与风控）、`InquiryApi`（提交 = 公司 + 联系人 + 询盘 + 附件引用 + 商机一个事务；采购商查自己的）、`ContactAuthApi`（邮件链接）、`ContactApi`（本人资料、会话是否还有效）、`AttachmentApi`；`domain`：`OpportunityActionPolicy`（状态迁移与可用动作的唯一判定，展示与执行共用）、`CompanyDedup`、`FreeMailDomains`、`AttachmentSniffer` + `OfficeZip`、`AttachmentNames`、`B2bIdentity`；`application`：`InquiryService`、`OpportunityAssigner`、`StaffDirectory`、`ContactTokens`、`LoginLinkSender`、`InquiryMailListener` / `OpportunityMailListener`、`AttachmentService` + `AttachmentPurgeJob`、`B2bSecrets`（加解密与 HMAC）、`B2bFields`（清洗与长度）

## 关键规则
- 价格、库存、供应商、货源链接不得出现在 `b2b_listing`、快照与站点仓库的任何内容里。
- 双语字段统一 JSON `{ "en": …, "zh": … }`；乐观锁用 `version` 条件更新，影响 0 行抛 `B2B_CONFLICT`。
- 写操作加锁顺序：类目行 → 展示内容行 → `b2b_publish_request`（markDirty 放最后）。类目停用锁同一类目行。
- 发布与“改已发布的内容”：先锁行、写好关联行，再在新事务里读最新已提交的产品状态；封禁监听在封禁提交后反查关联行（FOR SHARE，等未提交的）并锁展示内容行，所以任何先后都会下架。不要把状态读取挪到写关联行之前。
- 已发布的内容保存后仍须满足发布条件，否则整个保存拒绝；草稿保存不标记待发布。
- `createWithProduct` 以 `b2b_listing.request_id` 幂等；建款、产品、标签 `plat.b2b`、展示草稿同一事务，不建 offer。只给 B2B 用的款（带标签、无 offer）零售商品页 404（b2b-#4，判定在 product `getFamilyDetail`）。
- `createWithProduct` 的产品库类目须在所选展示类目绑定的叶子里（锁类目行后 `relsOfCurrent` 当前读，`B2B_CATEGORY_NOT_BOUND`；同一 requestId 的重放先返回）。导入时已有类目没绑定的，新商品进待补，不擅自绑定。
- 类目没有单独的发布，保存后直接上站：名称、简介、封面替代文本在保存与启用时过违禁词（`CategoryRules.blockedHits`，`B2B_CONTENT_BLOCKED`）。
- 展示图只收 `ObjectStorage.PUBLIC_PREFIXES` 下的 jpg / jpeg / png / webp key，1–8 张；slug 最长 80（快照契约）。
- 类目“完整”= 名称、简介、封面替代文本双语且封面 key 有效（`CategoryRules`、`MediaKeys`，与展示图同一规则）。不完整的类目可以保存，但不能发布进去；启用且有已发布内容的类目不能改成不完整（`B2B_CATEGORY_IN_USE`，类目行锁内判）。T5 快照略过不完整或停用的类目。
- 连接数：`check` / `publish` / 改已发布的内容在本事务之外另开新事务读产品状态，每次同时占 2 个数据库连接；不要在列表页逐行调用 `check`，也不要在同一外层事务里建产品又发布（新事务看不到未提交的产品）。
- `SitePublishJob` 构建期间反复上报心跳（首次发布传图可能超过三个周期）；`JobRound.take` 本就允许同一轮多次上报，不影响运行结果统计。
- 站点契约归站点仓库（`~/works/voyageseek/contract/`）：`resources/b2b/snapshot.schema.json` 与测试向量是原样拷贝，改契约先改站点再 `cp` 过来。规范化 JSON 手写，不用 Jackson 输出（键序与控制字符转义都不同）；`SnapshotJsonTest` 用契约向量守。
- `resources/b2b/reserved-slugs.json` 同样是站点仓库 `contract/` 的原样拷贝（站点旧跳转占用的商品链接名，`domain.ReservedSlugs`；`ReservedSlugsTest` 钉住哈希，更新时 `cp` 并改哈希）。占用的在保存、同时建产品（`B2B_SLUG_RESERVED`）、发布判定（`slugReserved`）、导入（待补 `SLUG_RESERVED`）、`SnapshotRules` 都拒绝。
- 站点跳转（b2b-#42）：`api.RedirectAdminApi`（列表、手工加、删）、`application.RedirectService`（同时管下架自动写与上架删除，`ListingService.publish` / `unpublish` 与 `ProductBlockListener` 在同一事务调用）、`domain.RedirectRules`（路径规则，`SnapshotRules` 共用）。下架：两个商品页 → 同语言类目页 `/product-catalog#{类目}`，已有落到它们的跳转改指类目页；上架：删以它们为来源的跳转。写之前 `RedirectRepository.lockAll`（锁整表），加锁顺序 展示内容行 → 跳转表 → 发布标记；`ProductBlockListener` 锁完全部展示内容行再写跳转。
- 快照只含：启用且完整的类目、其下已发布且产品都查得到、没有封禁的商品（停产的保留）、启用且有已发布版本的知识库、`b2b_redirect`。空类目或空商品直接失败。先校验后上传，`latest.json` 最后写；图片按字节 sha256 命名、按内容识别类型。
- 同一时刻最多一条 BUILDING（建记录前锁 `b2b_publish_request` 行）；加锁顺序再往后是发布记录行。等待上线时可以再发，新的写完 `latest.json` 后旧的 WAITING_LIVE 记 FAILED（SUPERSEDED，不告警）。
- `dirty` 用 `generation` 比较并清除：`markDirty` 同事务加一，构建在同一快照里先读它，成功后计数没变才清，期间的修改不丢；失败不清。
- `catalog_version` = `run-{id}`（每条记录唯一），快照版本看 `snapshot_version`；上线确认按后者比。
- 写 `latest.json` 前先条件更新记录（`beforeLatest`），已被判中断的放弃。时限：构建 8 分钟 < 中断判定 10 分钟 < 任务锁 15 分钟，改一个要一起改。
- “内容没变”只在 `latest.json` 指的快照最近一条记录是 LIVE / WAITING_LIVE 时跳过，失败的能原样重发。
- `latest_at` = `latest.json` 已切到这条记录：先记 `content_sha256`（关口），写 latest，再记 `latest_at`。写报错、进程中断都去桶里核对 latest 指着谁，再决定继续还是失败（读不到就留着）；之后只由同一条记录重试钩子（3 次），不从库里重建。
- 自动发布：安静满去抖时间，或最早一次修改起两个去抖时间。失败后同样内容（按认领时的计数）：内容问题等下一次修改，其余隔 15 分钟；退避只看**不是回滚**的最近一条，回滚被拒或失败不能挡住积压的发布。
- 产品封禁：在“站点可能显示的快照”（`possiblyOnSite`：最近确认上线的，及它之后写过 latest 的全部）的产品集 `b2b_publish_run_product` 里，或有快照不清楚涉及哪些产品而它被任何展示内容引用 → **强制发布**（`force_reason`，`markForced`，与 dirty 一起按计数清）；不在线上的，下架了只是普通标记，只有草稿或早已下架的引用它则什么都不做（不能撤销回滚）。强制发布不等去抖、不因“与回滚时相同”跳过，失败隔 5 分钟。
- 封禁不漏的四道（都在 `SiteBlockGuard`）：产品集先于 latest 落库；切换后、触发构建前 `recheck`（重试与恢复也先核对；数据库一时出错就不触发构建，当作钩子没成再来）；切换过 latest 的记录以失败告终（钩子放弃、`fail()`、NOT_LIVE）时在**同一事务**里 `forceIfBlockedOnSite`——回滚或“内容相同跳过”可能已清掉强制标记而站点还是旧快照；内容没变跳过时产品并进已发出去的那条。`forceIfBlockedOnSite` 见已有强制标记就不再加计数，否则失败退避失效。开关关闭或没配好时强制发布也不跑。
- 回滚：只回到曾上线过的快照；按目标快照自己的产品集核对（封禁、查不到、空集都拒绝；V202612229443 之前发布的快照没有产品集，不能回滚到）。执行那一刻之前的修改算积压，`latest` 切换即清；站点停在旧快照，自动发布算出的内容等于回滚时的 `db_sha256` 就跳过（知识库草稿、停用的类目这类不上站的修改）；哈希在切换之后才算、算不出不影响回滚：内容本身发不出去（空目录、缺图、坏图）记全零，之后修好的照发；恢复时库里没再改过就补记；仍为空的，自动发布记 SKIPPED（`ROLLED_BACK_HASH_UNKNOWN`）保持回滚，但待发布标记留着、告警一次、`status.rolledBackHashUnknown` 可见，等人工发布，直到会影响站点的修改、强制发布或手动发布。`status.rolledBack` = latest 指着回滚记录，给页面显示。
- 上线超时从 `waiting_at` 算，第一次超时补触发一次构建（`rehooked`）；记失败后只要 latest 还指着它，24 小时内上线仍改 LIVE。
- 回滚补哈希（含恢复时）：`Work.after` 在失败落库、告警之后才跑（冷缓存要下载全部图片）；恢复时补哈希另给 8 分钟时限；自动发布先看“与 latest 指着的快照相同”再看 `keepsRollback`，相同时以它为回滚基准。
- 看护：发布不可用而召回等着或已切换的记录卡着 → `B2B_SITE_PUBLISH_UNAVAILABLE`（进程内限频 10 分钟，从没发布过不告警）；`SiteLiveChecker` 每 10 分钟漂移核对 → `B2B_SITE_DRIFT`（恢复一致之前只一次，不改状态）。两条各有 Loki 规则，限频窗口与规则窗口一起改。从没写过 latest 的站点 EMPTY_* 记 SKIPPED 带原因、不告警、标记留着。
- 图片哈希缓存（`SiteMediaCache`，worker 内存、最多 5000）：公开前缀的 key 内容寻址，或上传签名 10 分钟内可被覆盖写；隔 30 分钟第二次看到没变才不再读。新增会覆盖写公开 key 的地方要重新考虑它。
- R2 写入、部署钩子、站点探测都不在数据库事务里；`SiteStorageException`、失败原因、日志不含端点、密钥、钩子地址。web 角色只判断可用，不做外部 IO。
- 待办 `B2B_LISTING_PRODUCT_RETIRED`：已发布内容里有停产产品（不自动下架）。
- 配置 `shop.b2b.site-storage.*`（B2B_SITE_S3_*）、`shop.b2b.site-url`（B2B_SITE_URL）：没配端点发布不可用；配了端点而前缀或密钥为空、或 `SHOP_ENV` 不是 prod 而前缀是 `prod/`，启动失败。正式用单独的桶 `voyageseek-site-prod`。运行手册 `docs/runbook/b2b-site.md`。
- 功能开关 `b2b.site-publish` 默认关；sys_config：`b2b.publish.debounce-seconds`（300）、`b2b.publish.live-timeout-seconds`（900）、`b2b.listing.blocked-terms`（换行分隔的违禁词）。
- 权限：`b2b:listing`、`b2b:publish`（敏感）、`b2b:kb`；预置角色 32「B2B 业务员」（listing）、33「B2B 主管」（listing、publish、kb）；审计前缀 `b2b:` 留存 1 年。
- 步 2 起：`b2b:opportunity`、`b2b:opportunity-lead`（敏感）、`b2b:contact`（敏感）；角色 32 追加 opportunity、contact、`chat:agent`，33 追加全部（V202612229461）。开关 `b2b.inquiry`、`b2b.account` 默认关，参数在 V202612229460。站点接口在 web-b2b。
- 联系方式与访客写的文字只以 `SecretCipher` 密文落库；索引用 `B2bSecrets` 的 HMAC（按用途加前缀）。事件、日志、时间线 meta、内部邮件都不带；发信地址只在发信的监听器 / 后台线程里解密。
- `InquiryService.submit` 自己开新事务，并发靠唯一键（request_id、email_hash、dedup_key、chat_session_id）：`DuplicateKeyException` 整个事务回滚重来，不要在外层事务里调。加锁顺序（全模块）：公司（按 id 升序）→ 联系人 → 令牌 / 同会话的商机 → 附件 → 轮转锁行（`b2b_sales_rotation` 的 staff_id = 0，最后）。员工名单在事务外先读。
- 已有联系人（含未验证）的资料不被表单覆盖，差异密文记在 `b2b_inquiry.contact_diff_cipher`；确认信只发到登记的邮箱，正文只有询盘号、目录标题与链接，不放提交者写的文字。
- 发信上限：确认信同一联系人 24 小时 5 封（`ContactTokens.CONFIRMS_PER_DAY`，按令牌数；令牌由询盘号推出，补投不多签）、内部新商机信与升 SALES 通知合计 10 封，超过只在时间线记 EMAIL skipped。先后按库里的毫秒时间 + id 排（`MailPoint`），只数到自己为止。
- `requestLink` 同步部分不查库（防枚举），后台是自己的有界线程池，满了丢弃；令牌原文只在邮件里，不进事件、日志。登录链接用 `sendNow`，确认信与员工信用 `sendForEvent`，都带业务身份；采购商的带 `b2b.reply-to`。
- 附件：先写对象再落库、落库失败删对象；清理先认领（`purge_at`，认领后不能再引用）再删对象再删行。对象键前缀 `b2b/attachment/` 不在 `ObjectStorage.PUBLIC_PREFIXES`，只能经 `AttachmentApi.read` 取。
- 报表统计 `api.OpportunityReportApi`（`OpportunityReportRepository`，只读；漏斗按状态记录算到过哪一段，口径见 `docs/runbook/b2b-chat.md`）。
- 买家看报价经 `api.BuyerQuoteApi`（T6 定义，T7 实现；web-b2b 可选注入）：只有 SENT、发给本人的。
- 报价按 `b2b_quote.contact_id` 可见：同一会话并入的商机可能有两个邮箱的询盘。合并商机时要把询盘的 `opportunity_id` 一起改指保留的一条。
- 后台商机（步 2 T7，b2b-#30）：`api.OpportunityAdminApi`、`QuoteAdminApi`、`BuyerQuoteApi`、`AssignRuleApi`、`ContactPrivacyApi`，查看人 `B2bViewer`。可见范围与动作只在 `OpportunityAccess` + `OpportunityActionPolicy`（归属 `Ownership`）判，列表 SQL 条件与它一致；写方法 `MANDATORY` 事务、先锁商机行再判版本；`createManual` 自己开新事务。
- 后台商机实现：`application.OpportunityService`（事务边界与入口，`@Transactional` 只在这里）委托 `OpportunityQueries`（列表、导出、待办计数、详情）、`OpportunityActions`（改状态、重开、认领、转交、备注、约跟进）、`OpportunityMerger`（合并），共用格式转换 `OpportunityFormat`（iteration-5 #883）。
- 加锁顺序：公司 → 联系人 → 原商机 → 保留商机 → 报价。合并先锁两条涉及的全部联系人，与匿名化、提交询盘串行。死锁在合并与匿名化里转成 `B2B_CONFLICT`。
- 负责人（可见范围、列表、导出）一律按保留的一条算（`OpportunityAdminRepository.OWNER`），不要直接用被合并那条的 `owner_id`。
- `merged_into` 永远直接指向最后保留的一条（再合并时改指）；报价不跟着改 `opportunity_id`（草稿除外），查报价按“整组”（`COALESCE(merged_into, id)`）。
- 报价金额只在 `QuoteMath` 算；发送后锁定；PDF 由 `QuotePdfRenderer` 当场生成，字体在 common 的 `resources/fonts/`（与拣货单共用）（`scripts/b2b/make_quote_font.py` 再生成），字体对象不能跨文档复用，渲染不占数据库连接。
- 匿名化 `ContactAnonymizer`：库里清干净（事务）→ 删附件对象（事务外）。规模备注（`b2b_company.scale_note`）只要公司里有人匿名化就清。新增存联系人或访客文字的列要在 `ContactPrivacyRepository` 里清，`B2bOpportunityIntegrationTest#anonymizingLeavesNoPersonalDataAnywhere` 扫全表守着。已引用附件 `purge_at` 非空 = 已匿名化、读不到。
- 采购商（波 E，b2b-#37）：`api.CompanyAdminApi`（`application.CompanyService`、`infrastructure.CompanyRepository`），写方法 `MANDATORY`，先判可见与归属再按 公司 → 联系人 → 询盘行 加锁。换公司名的口径只在 `ContactCompanies`（本人改资料与采纳差异共用）；差异的判定只在 `ContactDiff`（提交、采纳、清理共用）。
- 公司与联系人的可见、能不能改只在 `ContactAccess` 判（展示与执行共用；执行在加锁后用当前读再判一次，顺序 公司 → 联系人 → 商机 → 询盘，公司一路先 `lockContactsOfCompany`）。
- 邮箱更正记录 `b2b_contact_email_change`（旧邮箱密文，30 天由 `b2b.retention` 删、匿名化即删）：通知旧地址的补投与每日 3 次的计数靠它，别处不要留旧邮箱。联系人改挂走要调 `ContactCompanies.released`。
- 会话代次 `b2b_contact.session_epoch`：更正邮箱加一；接口层核对会话用 `ContactApi.sessionValid`，不要只用 `isActive`（新邮箱验证后会又是 ACTIVE）。发链接的邮箱只用 `ContactTokens.Issued.emailCipher`（签发时锁住的），不用之前读到的。作废令牌用 `ContactRepository.voidTokens`，不要删 INQUIRY_CONFIRM 的行（补投会重插同一个令牌）。
- 任务 `b2b.follow-remind`（每 10 分钟，先发后记，requestId 按“商机 + 这次到期”）、`b2b.retention`（每天）。
- 员工按本地角色判定（PASSPORT 模式下本地角色表冻结，同 agent 经营日报）。
- 商品标签 `plat.b2b`（ext_definition，targets PRODUCT，买家不可见）。AI 绑定在 `biz.identities."[2b]"`（provider claude、connection anthropic-main）。

- AI 翻译草稿（T8）：`ListingAdminApi.translate` → `application.ListingTranslator`（角色 editor、技能 b2b.listing.translate、LIGHT、提示词 `prompts/b2b-listing-translate/v1.md`，迁移 V202612229446 登记哈希；改正文要升版本并新迁移）。不开事务、不写库，只回草稿；输出由代码核对（字段、列表与规格行数同源、长度同保存校验 `api.ListingTextLimits`、无标记、多数字段不是目标语言即作废）；数字对不上与个别字段语言可疑不作废草稿，记进 `TranslateDraft.numberWarnings` / `languageWarnings`（字段键如 `title`、`specs.0.value`），页面提示“请核对数字 / 译文语言”。不合规或 AI 关闭 / 超预算 / 出错 → `B2B_AI_UNAVAILABLE`。变量只有源文字（`<source>`，尖括号转义）与语言名。评测样例 `src/test/resources/evals/b2b-listing-translate/`（`ListingTranslatorEvalTest`）。claude-mock 对该提示词有可预测应答。
- 发布判定的内容红线：开关 `agent.content-guard`（默认关）打开时 `ListingService.guardHits` 另调 `ContentGuardApi`（纯规则），原因 key `B2B_LISTING_NOT_PUBLISHABLE.contentGuard`。

## 依赖的模块
`allowedDependencies = {"config :: api", "product :: api", "agent :: api", "channel-open :: api", "user :: api", "notification :: api"}`（user：员工与风控；notification：发信；agent：AI 翻译与内容红线；叶子类目判断、建款与产品、打标签、产品状态；`SiteDeployApi` 触发站点构建；当前只列代码实际用到的）。订阅 `events.product.ProductChanged`（消费者 `b2b.product-block`，只处理 BLOCKED）。调用方：web-b2b `/api/b2b/v1/**`（现只用 `B2bError`）、web-admin `/api/admin/v1/b2b/**`（随后续任务加入）。

## 归属的表
`db/table-owners.yml`（module: b2b）：b2b_category、b2b_category_rel、b2b_listing、b2b_listing_product、b2b_listing_media、b2b_redirect、b2b_kb_article、b2b_kb_version、b2b_publish_run、b2b_publish_run_product、b2b_import_item（V202612229445，导入记录）、b2b_product_trade（V202612229781，内部贸易信息；权限 `b2b:cost` 在 user 的 V202612229782，预置给角色 33）、b2b_publish_request（V202612229430；`b2b_listing.request_id` 在 V202612229435；发布记录的 `snapshot_version`、`request_generation` 与 `b2b_publish_request.generation` 在 V202612229442；复审的列与 b2b_publish_run_product 在 V202612229443，参数说明在 config 的 V202612229444）。身份、开关、参数与标签在 config 的 V202612229431；角色在 user 的 V202612229432。
步 2（V202612229463）：b2b_company、b2b_contact、b2b_contact_token、b2b_contact_email_change（V202612229509）、b2b_inquiry、b2b_inquiry_item、b2b_attachment、b2b_opportunity、b2b_opportunity_event、b2b_assign_rule、b2b_sales_rotation、b2b_quote、b2b_quote_line。T7 的 V202612229466 放宽单价到 4 位小数、加 `buyer_company`；模板 B2B_STAFF_ASSIGNED 在 notification 的 V202612229468。个人数据清单在 user 的 V202612229464，`b2b.reply-to` 在 config 的 V202612229465。
- 聊天（步 3 接线，b2b-#32）：`ChatContacts` 实现 `chat.api.ChatContactDirectory`；`ChatEventListener` 订阅 `events.chat`（`ChatActivity` 顺延联系人与商机的最后往来，`ChatHandoffRequested` / `ChatSessionClosed` 有商机的记时间线 `CHAT`，`ChatSummaryReady` 记 `CHAT_SUMMARY`（版本号、覆盖序号），无正文）；匿名化发 `ContactAnonymized` 带本人询盘与商机关联的会话号，聊天据此清会话。依赖 `chat :: api`。
- AI 接待的知识（步 4，b2b-#34）：`B2bChatKnowledge implements ChatKnowledgeSource`，与站点快照同一套判定（`SnapshotReader` + `SnapshotBuilder`），英文精简字段，没有价格、库存、货源；版本 = 内容哈希，缓存 60 秒（召回的商品最多 60 秒后 AI 不再提）。
