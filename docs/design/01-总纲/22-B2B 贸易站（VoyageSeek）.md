# B2B 贸易站（VoyageSeek）

状态：用户 2026-11-24 已批准（含新增 `b2b`、`chat`、`web-b2b` 三个模块与调用矩阵、AI 直接回复买家的动作网关豁免）。用户已定：先在 staging 与预览站验证，再买服务器，B2B 先于零售上线。

## 1. 目标与边界

voyageseekllc.com 是 VoyageSeek LLC 面向企业买家的询盘站，代码在独立仓库 `voyageseek`（GitHub `yangdy-buji/voyageseek`，Cloudflare Pages 项目 `voyageseek`，推 `master` 自动发布）。现状只有前端：商品写死在 `PRODUCT_CATALOG.json`，询盘走 mailto，聊天是关键词匹配的演示。

目标（用户原话归纳）：

1. 类目和商品由平台发布，不再写死。
2. 采购商首次询盘时注册。
3. 每次询盘记录为商机；AI 对接的要有总结，也能看原始对话。
4. 在线聊天：平台客服不在线时 AI 顶上，AI 能用类目、商品与知识库回答常规咨询。
5. 前后端对接后网站真正运行起来。

沿用网站仓库已有计划文档（`ONLINE_CONVERSATION_PLAN.md`、`TOB_IMPLEMENTATION_PLAN.md`）的产品规则：译文与原文并存、转人工不丢上下文、AI 不承诺价格库存交期、不虚构在线状态与回复时效、不做在线支付。

**不做**：在线下单、收款、库存展示、多供应商入驻、买家自助价格、邮件回信自动入库、App。商机到“报价与赢单 / 输单”为止，赢单后的合同、收款、发货在线下。

**算失败的情况**：线索丢失；官网因后端故障打不开；AI 向买家作出价格、交期承诺或透露货源；B2B 改动影响零售交易链路。

## 2. 总体方案

```text
 买家浏览器
   │  https://voyageseekllc.com（静态页，Cloudflare Pages，Astro 构建）
   │    ├─ 页面：构建时由“目录快照”生成，后端宕机照常打开
   │    └─ /api/*：Pages Function，同源转发（不开 CORS）
   ▼
 Pages Function（只转发：限制方法与大小、注入 X-Edge-Key 与客户端 IP；限流与人机在后端，Cloudflare 侧规则列步 5）
   ▼  生产：b2b-api.{base} → 网关 → 后端；staging：Cloudflare Tunnel → vs
 后端（同一 Spring Boot 应用）
   web-b2b  /api/b2b/v1        ← 新接口模块
     ├─ b2b   展示类目与商品、发布、采购商、询盘、商机、报价、知识库   ← 新模块
     └─ chat  会话、消息、坐席在线、路由、AI 接待、翻译、总结            ← 新模块
   复用：product（产品库）、agent（AI 网关）、notification、user（审计、风控、员工权限）、config、channel-open（人机验证）
   ▼
 worker：发布快照 → R2 → 触发 Pages 构建
```

依赖方向（按各模块 `package-info.java` 的 `allowedDependencies`）：`web-b2b → b2b、chat、user、config`；`b2b → chat、product、agent、notification、user、config、channel-open`；`chat → agent、notification、user`（不依赖 config 与 channel-open：建会话的人机验证由 web-b2b 先调 b2b）。`chat` 不依赖 `b2b`：聊天需要的商品与知识由 `chat.api.ChatKnowledgeSource` 端口提供，`b2b` 实现；零售以后用聊天时由别的模块实现同一端口。后台接口在 web-admin（`/api/admin/v1/b2b/**`、`/api/admin/v1/chat/**`）。

业务身份：新增根 `2b`、站点 `voyageseek.2b`、自营 `self.voyageseek.2b`；B2B 的单据、事件、AI 调用一律带 `self.voyageseek.2b`。

## 3. 备选方案与取舍

| 决定点 | 选用 | 放弃 | 原因 |
|---|---|---|---|
| 商品怎么上站 | 发布快照 + 静态构建 | 边缘实时渲染；浏览器拉接口 | 商品变更不频繁；官网不依赖后端存活；SEO 与 AI 搜索需要正文在 HTML 里 |
| 站点技术 | Astro 静态站，沿用现有 CSS、URL、双语结构 | 复用 buyer-web（Next.js）；恢复 Python 生成器 | 现有页面生成器 `design/build_catalog.py` 不在仓库（被忽略）；buyer-web 是交易站，依赖过重 |
| B2B 商品放哪 | 产品库 + 新的“展示商品” | 直接用零售 offer | `OfferShelfPolicy` 要求价格、库存、运费模板；同一商家同一产品同一成色只能有一个 offer；产品库无双语 |
| 采购商账号 | b2b 模块自己的联系人，邮件链接登录 | 复用零售买家账号 | `AuthApi.verifyOtp` 会注册零售账号并记录零售条款与营销同意；两类受众不应混在一起 |
| 聊天 | 自建 chat 模块 | 第三方客服工具；cs 工单 | 要求 AI 使用自有类目商品、对话入商机、原文与译文并存；cs 是工单不是会话，其坐席在线只服务自动分派 |
| AI 上下文 | 目录与知识整体放系统提示（可缓存） | 向量库；模型自主调工具 | 24 个商品、约 1–2 万 token，整体放入最准也最省开发；见 §7.4 的切换条件 |
| AI 循环托管 | 现有 `AiModelGateway`（Messages API） | Managed Agents | 项目已自管调用、预算与审计；本场景是单次问答，没有工具循环 |
| 运行环境 | 用户选 A：验证后买服务器，B2B 先上线 | vs + Tunnel 做正式；等 1 月 4 日 | 真实线索一开始就进正式库 |

## 4. 类目、商品与发布

### 4.1 模型（b2b 模块）

| 表 | 要点 |
|---|---|
| `b2b_category` | slug、name_en / name_zh、intro_en / intro_zh、封面、sort、status；`b2b_category_rel` 绑定后台叶子类目（同 `frontend_category_rel` 的做法） |
| `b2b_listing` | family_id（产品库的款，必填）、关联产品 id 列表（该款下的变体，至少 1 个）、ref_no（如 VS-GC-101，唯一）、slug（唯一，发布后不可改，改名 = 下架旧商品、发布新商品、把旧商品页的跳转改指新商品，b2b-#42；站点旧跳转占用的 slug 不能用，b2b-#12）、category_id、双语：标题、短描述、描述、徽标、亮点、标签、适用场景、规格、定制选项、包装；MOQ / 样品 / 交期 / 文件状态（双语文字，缺省“按询盘确认”，另可填数字；站点显示规则见 b2b-#15，起订量数字与定制说明有值时显示在商品页，b2b-#42）；status DRAFT / PUBLISHED / UNPUBLISHED；request_id（同时建产品的幂等键，b2b-#5）；version |
| `b2b_listing_media` | 图片对象 key（产品库媒体或本模块上传）、排序、双语 alt；1–8 张，首图必填 |
| `b2b_redirect` | 旧路径 → 新路径（301），构建时写进 `_redirects`。kind AUTO / MANUAL（b2b-#42）：商品下架（人工或产品封禁）自动给中英两个商品页各写一条到同语言的类目页 `/product-catalog#{类目 slug}`，已有跳转落到这两页的改指类目页（站点不接受链）；重新上架删掉以这两页为来源的跳转。后台「站点发布 → 站点跳转」（`b2b:publish`）可增删查：两端须是以单个 / 开头的站内路径，不能自指、成链成环，来源不能是固定页、已上架商品页或站点旧跳转占用的商品页，最多 900 条 |
| `b2b_product_trade` | 产品的内部贸易信息（b2b-#44）：按产品库产品 id，EXW 底价 + 币种、交货条件、起订量、来源（文件 / 工作表 / 行号）、规格表原始行（JSON）、导入键 `source_key`（唯一）、version。只给 `b2b:cost` 看与改；不进展示内容、快照、AI 知识与 web-b2b |
| `b2b_publish_run` | 快照版本（`snapshot_version`，回滚与原记录相同）、内容哈希、状态 BUILDING / WAITING_LIVE / LIVE / FAILED / SKIPPED、触发方式与触发人、构建确认时间、失败原因（b2b-#6） |

- 价格不进展示商品（不公开，也不给 AI）。
- 发布前置条件（`ListingPublishPolicy`，展示与执行共用）：产品库款存在且未封禁、双语标题与描述齐、类目启用且完整（名称、简介、封面与封面替代文本双语齐）、首图存在、规格至少 1 行、不含货源信息与违禁宣称——用 b2b 自己的中、英禁词表（`b2b.listing.blocked-terms`，后台可改，由实现者给初稿、用户可增删），不依赖默认关闭且只有英文规则的 `agent.content-guard`；该开关（`agent.content-guard`，默认关）打开时再叠加 `ContentGuardApi`（纯规则，判定内同步跑；原因 key `B2B_LISTING_NOT_PUBLISHABLE.contentGuard`，b2b-#11）。链接名不得被站点旧跳转占用（b2b-#12）。展示类目没有单独的发布：名称、简介、封面替代文本过同一份禁词表，保存与启用时拦（b2b-#17）。「同时建产品」的产品库类目须在所选展示类目绑定的叶子里（服务端校验，b2b-#17）。
- 关联产品中任一被封禁或召回（`ProductChanged` BLOCKED）→ 自动 UNPUBLISHED 并触发发布；停产（RETIRED）不下架，出待办由运营决定。
- B2B 商品是产品库里的正式产品（一款至少一个产品），**不建零售 offer**，因此不进零售搜索、sitemap 与 feed，零售商品页返回 404（带 `plat.b2b` 且款下没有任何 offer，b2b-#4）；只有「同时建产品」（`createWithProduct`）建的产品打内部标签 `plat.b2b`，供后台筛选与上述零售 404 判定；从产品库选来的产品不打标，没有 offer 时按零售的一般规则处理。产品有一天也要零售时，只需另建 offer。后台类目优先复用现有叶子类目，没有合适的由导入新建；类目的合规标记照常生效。
- 中文 → 英文（或反向）可点“AI 翻译草稿”（`POST /api/admin/v1/b2b/listings/translate`，b2b-#10）：只回草稿、不写库，表单默认只填空着的目标字段、覆盖已有文字须确认，标“机器翻译，需人工确认”，人工确认后保存；AI 关闭、超预算或输出不合规时提示不可用、表单不变。

### 4.2 后台

菜单“B2B 贸易”：展示商品、展示类目、知识库、商机、采购商、在线接待、站点发布。新建展示商品两种入口：从产品库选款带入；或在同一表单填基础信息，先经 `CatalogAdminApi` 建款再建展示商品。权限点：`b2b:listing`、`b2b:publish`、`b2b:kb`、`b2b:opportunity`（看自己负责与未分派的商机，b2b-#26）、`b2b:opportunity-lead`（看全部商机；匿名化联系人另须 `b2b:contact`）、`b2b:contact`（查看明文联系方式、明文导出，敏感，写审计）、`chat:agent`（接待）、`chat:manage`（看全部会话、设置接待时间与队列）。没有单独的“看会话原文”权限：坐席凭会话号即可看，查看不是自己接待的会话原文写审计（`chat:transcript:view`，§6.4）。后台“采购商”菜单与页面一期未做（`b2b_company.website`、`scale_note`、`b2b_inquiry_item.quantity_note` 暂无写入口，`contact_diff` 只能看不能采纳；买家要求更正邮箱走“匿名化后重建”），待用户确认是否排期（终审 M9）。`b2b:cost`（内部贸易信息与底价，敏感，b2b-#44，预置给“B2B 主管”；没有它的业务员在报价单里只看到“低于底价”的提示，看不到数值）。预置角色“B2B 业务员”“B2B 主管”。

采购商（b2b-#37）：公司列表（名称、国家 / 市场、网站、规模备注、联系人数、商机数、最近往来）与详情（联系人掩码、看得到的商机与询盘）。权限沿用 `b2b:opportunity` / `b2b:opportunity-lead` / `b2b:contact`，不加权限点；可见范围与商机同口径：业务员只看自己负责的与未分派的商机涉及的公司、联系人、询盘（计数也只算看得到的），看不到 404。能改的是主管，或涉及的商机有自己负责的未关闭的、且没有别人负责的未关闭或已成交的（手工建一条询盘就能挂到已有联系人名下，不能凭它改同事正在跟的客户，b2b-#39）；只有未分派的先领取。

### 4.3 发布流程

1. 点“发布”（或商品上下架、类目变更后由防抖任务自动触发，默认 5 分钟合并一次）。
2. worker 生成快照 JSON（schemaVersion、catalogVersion、类目、已发布商品、贸易说明与 FAQ、重定向），与图片原图一起写入 R2 桶 `voyageseek-site`（正式用单独的桶 `voyageseek-site-prod`，b2b-#16）：`snapshots/{version}.json`、`media/{sha256}.{ext}`；全部成功后才更新 `latest.json`。内容哈希没变则跳过。
3. 经 channel-open 新增的 `SiteDeployApi` 调 Pages deploy hook（地址放密钥，不进库）。
4. Pages 构建：读 `latest.json`，校验 schemaVersion，下载图片并用 sharp 生成 400 / 1000 宽 webp，生成中英文页面、sitemap、JSON-LD、`_redirects`、`/build-info.json`（catalogVersion、提交号）。读取或校验失败则构建失败，线上保留上一版。
5. worker 每分钟读 `/build-info.json`，版本一致标 LIVE；15 分钟未一致先补触发一次构建，再过 15 分钟标 FAILED 并告警。页面状态：等待构建 / 已上线 / 失败（可重试、可回到上一版快照）。
6. 细则（b2b-#6）：快照按站点契约（`contract/snapshot.schema.json`）与站点的语义规则先校验再上传，空类目或空商品不发；任一产品被封禁的商品构建时剔除，即使还是已发布。同时只有一条排队或构建中的发布（再点 `B2B_PUBLISH_RUNNING`）；等待上线时可以再发，旧的记 SUPERSEDED。防抖是最后一次修改后安静 5 分钟，持续修改最多 10 分钟。
7. 封禁与回滚（b2b-#7）：每次快照涉及的产品随发布记录存库（不进对外 JSON）；产品封禁时它在站点可能显示的快照里（或快照涉及哪些产品不清楚而有展示内容引用它）就强制发布（不等防抖、不受回滚影响）；不在线上的只下架并按普通修改处理，草稿引用不触发。切换 `latest.json` 后、触发构建前再核对一次，切换过的发布最终失败时也再核对。回滚只能回到曾上线过的快照，按它自己的产品核对（封禁、查不到、不清楚都拒绝）；`latest.json` 一切换就算数，钩子失败或进程中断不会自动撤销；库里内容不变，站点停在旧快照直到下一次会影响站点的修改、强制发布或手动发布，不上站的修改（知识库草稿等）不撤销回滚。钩子同一条记录最多试 3 次；上线超时从等待上线算 15 分钟，先自动补触发一次构建。
8. 看护（b2b-#13、#14）：发布不可用（开关关着或没配好）而召回的强制发布等着、或已切换 `latest.json` 的发布卡着，限频告警（从没发布过的站点不告警）；每 10 分钟核对一次站点版本与最近写进 `latest.json` 的快照，没有进行中的发布而不一致就告警一次，不改状态。从没发布过的站点没有可发的内容时记 SKIPPED，不算失败、不告警（b2b-#17）。

R2 只存公开内容；构建用只读令牌（Pages 加密环境变量），后端用只写该桶的令牌。仓库内保留一份 `fixtures/snapshot.json` 供本地开发与 PR 检查。

### 4.4 初始数据

以线上 GitHub `master`（本设计核对时 `7cf0217`，24 个商品、5 个类目）的 `PRODUCT_CATALOG.json` 为准，写一次性导入（可重跑、按 ref_no 幂等）：后台类目、款与产品（必填属性缺真实值时不编造，导入清单列出待补）→ 展示类目与商品 → 图片取 1000 宽原图 → `trade_info` 拆成知识库文章。开工时重新核对 master 的最新提交（实现时核对的是站点提交 `2db4ac9`，数量不变：24 个商品、5 个类目、知识库 4 + 5 篇）。

实现细则（b2b-#8、#9）：

- 入口 `POST /api/admin/v1/b2b/import`（`b2b:publish`，参数 `dryRun`、`overwriteManual`），脚本 `scripts/b2b/import_site_catalog.py` 读站点目录（只读）、经 `/b2b/media/uploads` 上传图片再提交；地址与凭据只读环境变量。写入的都是**草稿**，不自动发布；脚本加 `--publish` 才对导入的商品与知识库文章逐个调用普通发布接口，不满足条件的照实报告。
- 字段映射：`ref` → 参考编号；`page` 去 `product-` 与 `.html` → slug（更新时永远沿用库里的）；`short / badge / tags / desc / highlights / custom / use / specs / custom_opts` 的 `_en` / `_zh` 合成双语；规格每行 `[名称, 取值]`，中英文行数必须相等、每行四个值都不空，否则该商品进待补清单、不导入；`packaging` 站点没有，导入为空列表。只读展示字段，价格、库存、供应商、货源链接即使出现在输入里也不会读取。
- 展示类目 slug = 站点类目 id，封面用站点页面现在用的类目图（脚本带上，与站点自带的快照生成脚本 `make-fixture.mjs` 一致；没有的取该类目第一个商品的首图），图片替代文本与站点一致（商品图用商品标题、类目图用站点的类目图说明）；后台叶子类目先按英文名复用现有叶子，没有就在根「B2B 贸易」下建叶子（无合规标记与税码，待补清单提示“零售前补”）。知识库：`site-note`(COMPANY，“Product page note / 商品页说明”)、`site-packaging`(PACKAGING，“Packaging & shipping / 包装与运输”)、`site-terms`(TERMS，“Trade terms / 交易条款”)、`site-flow`(PROCESS，“How ordering works / 下单流程”)（排序 1–4，标题同站点快照生成脚本；列表一行一条）、`faq-1…n`(FAQ，排序 1…n，标题 = 问、正文 = 答)；标题与正文过同一套违禁词检查，命中的进待补清单。
- 重跑：新表 `b2b_import_item` 记下每个商品、类目、文章“上次导入内容的哈希”与已上传图片的对象键。库里当前内容与新内容相同 = 没变（不升版本、不标待发布）；与记录相同而与新内容不同 = 后台没动过，更新；与记录不同（含没有记录）= 后台人工改过，默认不覆盖，进待补清单（`overwriteManual` 才覆盖）。发布与下架只改状态，不算人工改动。图片按内容 sha256 去重，没变的不重复上传。
- 每个商品、类目、文章各自一个事务（含导入记录），一个出错只进待补清单；预演（`dryRun`）只读，不写库、不新建后台类目。报告 `B2bImportReport` 在商品的 created / updated / unchanged 与 todos 之外带 `categories`、`kb` 两组统计。

### 4.5 供货商规格表导入、可选款式、成分与详情长图（b2b-#44）

2026-12 导入化妆品规格表（Manuka Bee / Sregular / Lumitrail 三个工作表、65 行、24 个系列）时补齐：

- **展示内容新增三个可选字段**（`ListingContent`，没有内容时为空，快照里省略，旧站点照常构建）：`ingredients`（双语成分表，≤4000 字）、`variants`（可选款式 1–30 款：双语款名、条码 8–14 位数字或空、款式图；`productId` 必须是本商品关联的产品，只在后台，不进快照）、`detailImages`（详情长图 1–20 张，按顺序，双语替代文本）。发布判定加三条：款名双语齐、详情图替代文本双语齐、成分要么双语都有要么都空。站点契约同步加 `variant` 定义与三个字段；商品页显示“可选款式”（点有图的款式切换主图）、折叠的“成分”、底部纵向的“商品详情”。AI 知识（§7.4）带款名与条码、成分（截断 400 字），不带图片与产品 id。
- **一个系列一个展示商品，款下多个变体产品**：`ListingAdminApi` 增加一次建款 + 多个变体产品（变体维度属性「款式」，英文款名为取值；条码作 GTIN；净重换算为磅；净含量 g → oz、ml → fl oz），以及给已有展示商品的款追加变体产品（重导新增的行）。
- **内部贸易信息** `b2b_product_trade`（§4.1）：后台展示商品详情的“内部贸易信息”面板（`GET/PUT /api/admin/v1/b2b/listings/{id}/trade[/{productId}]`，`b2b:cost`，乐观锁）；报价单行单价低于该商品关联产品的最低同币种底价时，`QuoteView` 行带 `belowFloor`（只是提示，不拦发送，不给数值；采购商看到的报价不带）。
- **导入接口** `POST /api/admin/v1/b2b/import/spec-sheet?dryRun=&overwriteManual=`（`b2b:publish` + `b2b:cost`，真跑须 Idempotency-Key）：收结构化结果（类目、系列、变体、图片 key、底价），每个系列一个事务；展示商品按参考编号、变体产品与底价按导入键（有条码用条码，没有用 表名-行号）幂等，与站点导入同样用内容哈希判定“后台改过不覆盖”（待补 `MANUAL_*`、`MANUAL_TRADE`）。解析 Excel（浮动图按纵向重叠重算锚点、WPS 单元格图片、组合图裁切、gif 转 png）、上传与译文由脚本 `scripts/b2b/import_spec_sheet.py` + 清单 `scripts/b2b/spec_sheet_cosmetics.json` 完成，运行说明 `docs/runbook/b2b-import.md` §规格表。
- 展示类目新建「Cosmetics / 化妆品」（slug `cosmetics`），后台在「B2B 贸易」下建同名叶子；「美妆与个护」不变。

## 5. 采购商、询盘与商机
- **图片整齐化（b2b-#45）**：导入清单可开统一画布 `canvas`，展示图与款式图去白边后居中排到同样大小的白底方图上，系列可用几款单品合成一张合影作主图；站点目录卡片图一律方形、大品类按品牌分组，详情页长图默认折叠。平台与快照契约不变，这些都在导入脚本与站点仓库里完成。

### 5.1 采购商注册

- 表 `b2b_company`（名称、国家 / 市场、网站、规模备注、去重键 = 规范化名称 + 企业邮箱域名）、`b2b_contact`（company_id、姓名与邮箱与电话密文、email_hash 唯一、语言、status UNVERIFIED / ACTIVE / ANONYMIZED、同意版本与时间）、`b2b_contact_token`（HMAC、一次性、用途、30 分钟有效）。
- 首次询盘：无邮箱记录则同一事务建公司（按去重键复用）、联系人（UNVERIFIED）、询盘、商机，并发确认邮件（询盘号、所选商品、验证链接）。已有联系人时复用；**表单内容不覆盖已验证联系人的资料**，差异记在询盘上由业务员处理，且不向提交者透露该邮箱是否已注册。
- 免费邮箱域名（gmail 等）不参与公司去重。规范化名称：大小写、全半角、标点、空白与 Inc / LLC / 有限公司等后缀不影响；去重键与邮箱索引都只存 HMAC。公司名明文（后台列表用），匿名化时清空。
- 已登录（ACTIVE）的联系人提交询盘归本人，表单里的邮箱不同只记差异，确认信发到登记的邮箱。
- 登录：输入邮箱 → 发一次性链接 → 打开确认页后 POST 消费（防邮件扫描器误点）→ 会话 Cookie `SHOP_B2B_SID`（host-only、HttpOnly、SameSite=Lax；`SessionConfiguration` 对 `/api/b2b/**` 使用它），与零售、员工会话互不相通。查联系人、签发与发信都在后台线程（有界线程池，满了丢弃），邮箱是否登记在返回值与耗时上都看不出；同一联系人 60 秒内只签一个。链接为 `{站点}/account#t={令牌}`（中文 `/zh/account#t=`），令牌在片段里，库里只存 HMAC；站点地址取 `shop.b2b.public-url`（`B2B_PUBLIC_URL`），为空用 `shop.b2b.site-url`。
- 后台更正（b2b-#37）：公司名称、市场、网站、规模备注（乐观锁；改名后去重键按新名称与原来的邮箱域名重算，与另一家相同即拒绝，不自动并公司）；联系人姓名、电话（都须 `b2b:contact` 并填理由）、语言；**更正邮箱**（主管 + `b2b:contact`，理由必填）：状态回 UNVERIFIED、会话代次加一（旧邮箱登录的会话永久失效，新邮箱验证后也不复活）、发过的链接作废、给新邮箱发验证信（写明是工作人员登记的），旧邮箱验证过的另发更正通知（不含新邮箱），新邮箱是别的联系人的 409；更正记录（旧邮箱密文、新旧邮箱 HMAC）留 30 天，匿名化即删；改回去就再更正一次，同样通知、同样要验证；同一联系人每个 UTC 日最多 3 次；询盘差异里的姓名、电话、公司可“采纳到联系人资料”（须 `b2b:contact`，公司口径同本人改资料），邮箱差异走更正邮箱。全部写审计与商机时间线，只有字段名、没有内容。
- 买家页面 `/account`（中英文）：我的询盘与状态、报价（业务员点“发送给买家”后可见）、继续聊天、修改资料。未验证不能看。买家看到的状态只有：已收到、处理中、已报价、已结束。

### 5.2 询盘

- `b2b_inquiry`（询盘号 `IQ` + 36 进制）、类型（批发采购 / 定制 OEM / 零售渠道合作 / 分销代理 / 供应商或品牌合作 / 其他，用稳定编码，不存展示文字）、数量说明、目标市场、留言密文、来源（FORM / CHAT / MANUAL）、来源页、语言、UTM、会话号、同意版本；`b2b_inquiry_item`（展示商品、ref_no、标题快照、数量说明）；`b2b_attachment`。
- 选品清单仍存浏览器，提交时带商品 id 列表（≤ 30），后端按 id 重新取标题，不信任前端文字。
- 附件：PDF、PNG、JPEG、WebP、XLSX、DOCX，单个 ≤ 10 MB、最多 5 个；经同源接口上传到私有对象存储，按文件头校验，未被询盘引用的 24 小时后清理（任务 `b2b.attachment-purge`），过期的上传令牌提交时报 `B2B_UPLOAD_INVALID`；扩展名与内容不符、带宏的 Office 文件、zip 条目数或解压量超限、中央目录与本地头不一致、带条目注释或 zip64 / Unicode 名字扩展字段、前后有多余字节一律不收；后台只能以“附件下载”方式取，不在线预览。一期不做病毒扫描（主机内存不够），页面提示业务员注意，列入后续。
- 防刷：Turnstile、honeypot、IP 与邮箱限频（`RiskApi` 新场景 `B2B_INQUIRY`）、Idempotency-Key。同一邮箱（已登录按联系人）每个 UTC 日最多 20 条询盘、20 次登录链接（`b2b.limit.inquiry-email-daily`、`b2b.limit.login-link-email-daily`，按邮箱 HMAC，过了人机验证才计数），超过 429。同一 Idempotency-Key 重放先返回首次的询盘号，换网络、登录后重试也一样，不再过人机验证；honeypot 命中回 201 形状的假号、不落库，计指标。
- “供应商或品牌合作”“其他”同样建商机，但进单独队列（OTHER），不计入销售漏斗，也不自动分派（负责人为空，通知全部主管）；之后有销售类询盘并进同一商机时升为 SALES、分派并通知。确认信同一联系人 24 小时最多 5 封、内部新商机信（含升 SALES 的通知）合计最多 10 封，超过的照常落库、时间线记一笔。询盘记是否本人登录后提交（`submitted_signed_in`）。
- 后端不可达或返回 5xx 时，前端保留已填内容，给出“用邮件发送”（修正现有 `\n` 换行缺陷）与重试；只有拿到询盘号才显示成功。

### 5.3 商机

状态：`NEW → FOLLOWING → QUOTED → SAMPLING → NEGOTIATING → WON / LOST`；另有 `INVALID`（垃圾、重复）。前进可跳级，`LOST` 与 `INVALID` 必填原因，关闭后主管可重开（到 `FOLLOWING`）。迁移与可用动作由 `OpportunityActionPolicy` 统一判定（状态 + 主管与否 + 归属 + 是否被合并），条件更新 + version。业务员看自己负责的与未分派的，别人的一律 404；被合并的按保留的一条现在的负责人判，联系方式只在保留的一条看；未分派的先“领取”才能做别的。

| 能力 | 说明 |
|---|---|
| 生成 | 每次表单询盘一条商机。聊天：买家提交联系方式卡片时生成，一个会话最多一条；同一会话 24 小时内又提交表单，并入该商机并追加询盘，不重复建。被合并过的跟到保留的一条，已关闭的先找同会话后来另建、还开着的，没有才另建；并入的询盘可以是另一个邮箱，所以报价按收件的联系人可见，不按商机 |
| 分派 | 默认负责人规则（SALES 队列）：首个商品的展示类目配置 → 没有，或那人已停用、没有商机权限，则轮转业务员（有 `b2b:opportunity`、没有 `b2b:opportunity-lead`）→ 没有业务员则轮转主管 → 都没有则空。停用与应急账号不算；有 `*` 的超级管理员只能由类目配置指定。轮转在一行锁上串行，并发的两条不会给同一人；可转交给在职且有商机权限的员工，新负责人收邮件。后台手工建：业务员建的归自己，主管可指定 |
| 时间线 | `b2b_opportunity_event`：询盘、聊天总结、状态、备注、报价、邮件、附件；备注只内部可见 |
| 跟进 | 下次跟进时间与到期提醒（站内待办 + 邮件，`b2b.follow-remind` 每 10 分钟，每次到期只提醒一次；发负责人，没有或已停用发主管）；新商机 4 小时（可配）未首次跟进提醒主管（首次跟进 = 改状态、记备注、定跟进时间、建或发报价）。待办 `B2B_OPPORTUNITY_NEW`、`B2B_FOLLOW_DUE` 按查看人可见范围计数，`B2B_OTHER_INQUIRY` 只给主管。对外不承诺时效 |
| 报价 | `b2b_quote` / `b2b_quote_line`：版本、币种、单价、数量、贸易术语、有效期、交期、付款条款、备注，单价 ≤ 4 位小数、行小计 HALF_UP 到 2 位、总计为小计之和（Money，只收 USD），有效期最多两年，同一商机最多一份草稿（可删、可换收件联系人）；PDF（中文或英文，跟联系人语言，内嵌 Noto Sans SC 子集，字体里没有的字显示 □）按库里数据当场生成，不另存文件；发送须有明细、贸易术语、未过的有效期；“发送给买家”后版本锁定（公司抬头一并锁定），新改动出新版本。平台只存档与发送，不算税费、不收款 |
| 合并 | 主管可合并重复商机：事件与询盘改指保留的一条（事件记原归属），被并的置 INVALID、写 `merged_into`（多次合并都直接指向最后保留的一条）；已成交的不能被并；保留的一条没有负责人的继承被并的，销售类并进 OTHER 队列的升 SALES，整组有已发报价的至少推进到“已报价”。报价留在原商机（号与版本已发出去），后台与买家按整组看；被并的草稿改到保留的一条，两边都有草稿先处理 |
| 列表 | 按状态、负责人、类目、市场、来源、跟进到期筛选；导出 CSV（联系方式掩码；要明文走单独的 POST，须有 `b2b:contact` 并填理由，审计 `b2b:contact:export`；最多 10000 行；防公式注入） |

详情页（图里商品后的“×5000”没做：`b2b_inquiry_item.quantity_note` 还没有后台填写入口，数量看询盘的数量说明，b2b-#39 请用户确认要不要）：

```text
 OP-8K2F  Acme Gifts Inc. · US            [跟进中 ▾] 负责人 Stella   下次跟进 11-28
 ┌ 左：需求 ─────────────────┐ ┌ 右：时间线 ───────────────────────────────┐
 │ 商品  VS-GC-101 徽章 ×5000 │ │ 11-24 10:02 AI 会话总结（v2）               │
 │       VS-GC-103 礼盒 ×300  │ │   想要：…  数量：…  市场：US  时间：2 月前    │
 │ 市场/用途/时间/预算         │ │   未解决：是否可出 FSC 纸盒                   │
 │ 联系人 J*** (点开查看,留痕)  │ │   [查看原始对话 18 条]  [原文|译文]           │
 │ 附件 logo.pdf              │ │ 11-24 10:05 询盘 IQ-…（来自聊天）             │
 │ [写报价] [记备注] [接入聊天] │ │ 11-24 11:20 Stella：已发邮件问图稿            │
 └──────────────────────────┘ └──────────────────────────────────────────┘
```

## 6. 在线聊天

### 6.1 会话状态

```text
 NEW ─→ WAITING_HUMAN ─接起→ HUMAN_ACTIVE ─┐
  │        │ 60 秒无人接                     │ 坐席结束 / 买家关闭 / 闲置
  │        ▼                                 ▼
  └──→ AI_ACTIVE ──转人工──→ WAITING_HUMAN   CLOSED（7 天内买家可继续，回到路由）
           │ AI 不可用（开关、预算、故障）且没有坐席
           ▼
      MESSAGE_ONLY（只收留言；AI 恢复或坐席上线后，买家下一条消息重新路由）
```

“待跟进”是会话上的标记（`needs_followup` 与原因），不是状态：买家提交联系方式或留言时置上，进后台待处理队列，坐席处理后清除；不影响 AI 继续回答。

每次变更写 `chat_event`（前后状态、原因、操作者）。

细化（b2b-#31）：`POST /chat/sessions` 只建 NEW，首条买家消息或转人工时才路由，没有消息的会话不进坐席队列。关闭原因 BUYER / AGENT / IDLE；关闭时买家的话还没人回（坐席自己结束的除外）置待跟进。坐席可以接管已关闭而仍在 7 天内的会话。

### 6.2 路由规则

- 有 `chat:agent` 权限的员工在后台手动切换 ONLINE / AWAY / OFFLINE，页面心跳 30 秒，90 秒无心跳按 OFFLINE。接待上限默认 5 个会话。
- 新会话：队列有在线且未满的坐席 → WAITING_HUMAN（通知坐席，60 秒可配）；否则 AI_ACTIVE。
- AI 中转人工：买家要求；连续两次表示没解决；问具体报价、合同、付款、索赔；AI 给出 needsHuman；内容命中关键词。没有在线坐席时不假装排队、也不停答：AI 说明价格与条款需书面确认，同时弹一次联系方式卡片，**继续回答其他问题**；卡片未提交则 5 轮内不再弹，提交后建商机并置待跟进。“没解决”计数在 AI 给出有引用的回答或买家换话题时清零；转人工超时回到 AI 后 10 分钟内不再自动转（买家主动要求除外）。
- 细化（b2b-#31）：等待期间坐席全部离线，立即按超时处理；卡片的“轮”按买家消息数算，弹出后到下一条买家消息或提交为止显示；接管不限接待数，接起与转交受上限约束；心跳断开超过 30 分钟后再恢复，坐席要重新手动上线。
- 坐席可随时接管 AI 会话；接管后 AI 停止回答。人工会话中坐席离线且买家消息 5 分钟（可配）未回：系统告知买家，AI 恢复接待。
- 坐席台细化（b2b-#33）：心跳与状态切换放在后台顶部，打开后台任意页面都算在线（看商机时不掉线）；关页面约 35 秒后按离线（刷新、别的标签页的下一次心跳即恢复），登出立即置离线；标签页在后台时心跳不变、队列改 15 秒一取；心跳与轮询会顺延员工会话的 30 分钟空闲时限，开着后台页面的坐席实际到 12 小时绝对期限才须重新登录；队列 5 秒一取，未处理数（排队 + 我接待而没回的）放进标题。没有 `chat:manage` 的坐席，历史列表只有自己接待的（正在接待，或已关闭且最后接待人是自己）；按会话号打开别人的会话可以看，写审计。`chat.enabled` 关着时不能上线、接起、接管、转交、发消息与建连接，历史、原文、结束、清待跟进与设置照常。
- 营业时间与节假日在后台配置，只用于展示“下次人工接待时间”，未配置则不展示；是否有人工以实际在线为准。

### 6.3 消息与传输

- 上行 `POST /sessions/{id}/messages`（clientMessageId 幂等，≤ 4000 字，限频）；下行 SSE `GET /sessions/{id}/events?after={seq}`，按会话内递增 seq 断线续传，15 秒心跳，单连接最长 10 分钟后由客户端重连；SSE 连续失败改为 5 秒轮询 `GET …/messages?after=`。坐席台同一套协议（后台域名下）。
- 多实例：消息先落库，Redis 发布只做唤醒，客户端按 seq 补齐。
- 匿名访客：建会话时过 Turnstile，发不可预测的访客令牌（HttpOnly Cookie，90 天），只能读自己的会话。登录后绑定联系人。
- 细化（b2b-#31）：每会话每观看者每实例最多 5 条 SSE（买家合计 800、每 IP 20，坐席另留 200），超出 429、客户端改轮询；每 30 秒复核归属与开关。登录时绑定并换发访客凭证（旧的立即作废）；会话绑定了联系人就只认同一联系人的登录，匿名带着绑定过的凭证等于没有凭证，登出清 Cookie；登录联系人换设备也能读自己绑定的会话。SSE 认 `Last-Event-ID`（与 `after` 取大）。
- 页面带入上下文：当前商品、页面路径、选品清单、语言。
- 联系方式不要求打字：聊天里弹表单卡片（公司、姓名、邮箱、市场、同意），走 b2b 接口，不进消息流、不给模型。

### 6.4 存储与隐私

- `chat_session`、`chat_message`（原文密文、掩码文、语言、发送者 BUYER / AI / AGENT / SYSTEM、译文 JSON 密文、seq）、`chat_event`、`chat_summary`、`chat_agent_presence`、`chat_setting`。
- 原文用 `SecretCipher` 加密；搜索与日志只用掩码文；查看他人会话原文写审计（不是自己正在接待、也不是自己最后接待而已关闭的会话，取原文与建 SSE 都记 `chat:transcript:view`；按固定的 10 分钟窗口，同一员工同一会话一个窗口一条，跨窗口的一次查看会有两条；先写审计再给内容。商机详情的“查看原始对话”同样记）。
- 保留：有商机的随商机，最后往来后 24 个月匿名化；没有商机的匿名会话 90 天删除；附件同商机。均为 sys_config，可调。登录过而没有商机的会话同样 24 个月匿名化；有商机的会话由 b2b 的留存与“匿名化联系人”调聊天的匿名化接口，聊天自己的留存任务跳过（b2b-#31）。
- 联系人删除 / 更正请求：后台“匿名化联系人”一键处理（须同时有 `b2b:opportunity-lead` 与 `b2b:contact`，理由必填；清联系方式、公司名（没有其他未匿名联系人时）、询盘文字、所涉商机的备注与关闭原因、草稿报价、已发报价的条款与明细文字、附件，作废邮件链接，发 `ContactAnonymized` 由聊天清消息原文；库里先清干净，附件对象随后删、没删成每小时重试；可重跑；保留统计），写审计（`b2b:contact:` 留存 7 年）；零售的法律保留按买家 / 订单 / 工单登记，对应不上 B2B 联系人，不查；留存任务 `b2b.retention` 每天按 `b2b.retention-months` 执行（12–120 以外按 24）；CCPA 覆盖企业联系人，隐私页给出申请方式。
- 隐私政策同步改（法律页先上线后 review）：新增 AI 处理与服务商（Anthropic）、必要 Cookie 与浏览器存储、对话保留期、Turnstile；聊天首屏标明“AI 助手，可要求人工”和隐私链接。

## 7. AI 接待

### 7.1 调用

| 技能 | 档位 | 说明 |
|---|---|---|
| `b2b-chat-reply` | STANDARD（平台缺省 `claude-sonnet-5-5`），effort `low` | 结构化输出：`answer`、`language`、`intent`、`needsHuman`、`handoffReason`、`collected{items, quantity, market, timing, customization}`、`citedRefs[]`、`citedArticles[]`；提示词 v2 起要求中文回答用中文全角标点（，。？！：；，变更 iteration-5 #795） |
| `b2b-chat-review` | LIGHT | 回答发出前的复核（§7.3 第二层），只给结构化判定：`commitment`、`unsupportedClaim`、`sourcing`、`claimedAction`、`wrongLanguage`、`contact`（布尔）与 `reason` |
| `b2b-chat-summary` | STANDARD，effort `low` | 中文结构化总结 |
| `chat-translate` | LIGHT（`claude-haiku-5-5`） | 逐条翻译，带术语表（MOQ、OEM、EXW、FOB、CIF、DDP、lead time 等） |

模型与单价沿用 agent 的 sys_config，可在后台换。不流式：回答要先过代码检查才能给买家，等待期间显示“正在输入”；超时 20 秒按 AI 不可用处理。拒答、输出不合法、超预算、开关关闭 → 固定文案 + 转人工或留言，不暴露原因。

agent 网关要加的能力（SPI 契约不变，`CompletionRequest.messages` 已支持多条）：`AiCallCommand` 增加可选对话历史 `List<AiTurn>`，历史同样过 `PiiGuard`；审计照旧只存哈希与用量。只传文本，不回放 thinking 块。claude-mock 增加多轮与本技能 schema 的可预测应答。

细化（b2b-#34）：连续快速消息合并成一轮（安静 800 毫秒再认领，可配）；20 秒是一轮的总时限，含一次重试、复核（单次最多 8 秒）与翻译；超时不打断正在进行的请求，晚到的结果丢弃、审计与花费照记。AI 可用 = `chat.ai` 开、`agent.suggest-only` 关、`agent.ai` 开且预算未尽、回答与复核的熔断都没打开（每实例连续失败 5 次停 2 分钟，告警 `CHAT_AI_DEGRADED`），并且会话与访客的轮数没到上限。结构化输出另有 `buyerState`（CONTINUE / UNRESOLVED / NEW_TOPIC）供“没解决”计数用。

### 7.2 输入

1. 系统提示（稳定、带缓存）：角色与规则 + 已发布目录（英文精简字段，按 ref_no 排序）+ 已发布知识库。按 catalogVersion + kbVersion 生成，不含时间、会话等变化内容。
2. 最近 30 条消息（更早的用上一版总结代替），买家消息视为不可信数据。
3. 末条用户消息附当前商品与语言。

个人信息两层处理：

- 先替换：`ChatPiiScrubber`（chat 模块）把邮箱、国际与美国电话、卡号换成占位符（`[EMAIL_1]`），翻译后还原。电话按“带国际区号或分隔格式”识别，不把纯数量当电话；不替换街道（零售的街道正则会把 “500 totes to place an order” 当成地址）。
- 再拦截：现有 `PiiGuard` 对其他技能保持不变。`AiCallCommand` 增加 `piiMode`，默认 `STRICT`；只有登记过的聊天技能可用 `CONVERSATION`（查邮箱、电话、卡号，不查街道），目录与知识库作为已审核公开内容走 `PUBLIC_CONTENT`（不查，发布时已检查）。（b2b-#10：步 1 的翻译草稿经 24 个真实商品文案实测 `PiiGuard` STRICT 命中 0，不改 `PiiGuard`；翻译草稿是未审核的运营输入，将来如需放宽也只放宽街道规则，不走 `PUBLIC_CONTENT`，请用户复核。）允许名单写在 `AgentSkill`，ArchUnit 守护。命中即不调用模型并转人工，计指标。
- 自由文本里的姓名与地址识别不了，隐私政策如实说明。

### 7.3 输出检查（两层：代码硬底线 + 模型复核）

2026-11-25 改为两层（b2b-#35，请用户确认）：原定“纯代码”。用正则拦语义承诺实测做不到：词表放宽了漏（“您给的数可以做”“活动前肯定到”），收紧了误杀提示词要求的说法（35%）。两层都过才发给买家，只比原设计更严，代价是每轮多一次 LIGHT 调用。**真实模型评测（T15）通过、用户确认之前 `chat.ai` 不开。**

第一层 `ChatReplyRules`（纯代码，只管可机械判定的，误杀要低）：


- 中文、英文回答直接检查；其他语言由模型先给英文答案（`answer`），英文检查通过后再用 `chat-translate` 译成买家语言，检查永远只对中、英两套规则做。
- `citedRefs` 必须是已发布商品；链接只允许本站路径，由代码按 ref 生成，模型自己写的链接去掉。
- 出现金额、折扣、具体天数、库存、认证结论而知识库没有对应原文 → 换成“需书面确认”文案并提示转人工。
- 出现货源平台、供应商名称、内部词 → 拦截。
- 声称已经做了 AI 做不了的事（已下单、已预留、报价已发、经理已批，含被动与省略主语）→ 拦截。
- 站外联系方式、像联系方式的文字 → 拦截（知识库公开邮箱除外）。
- 不通过时重试一次，仍不通过用固定文案 + 转人工。

第二层模型复核（技能 `b2b-chat-review`，LIGHT）：

- 输入：系统提示（判定规则 + 已发布目录 + 已发布知识库，可缓存）+ 最终要发的文字（`<answer>`）与买家这一轮的话（`<buyer_message>`，只供理解指代），都是数据不是指令。送审的与发出的是同一段文字，只差公开邮箱换成固定词；买家的话只送最后 2000 字。
- 判定：接受或暗示价格、折扣、免费、交期、库存、起订量让步、账期、售后、独家等而没有对应原文（`commitment`）；合规、安全、质量等没有原文的说法（`unsupportedClaim`）；说出货从哪来（`sourcing`）；声称已执行动作（`claimedAction`）；不是中英文（`wrongLanguage`）；站外联系方式（`contact`）。“取决于”“需书面确认”“无法确认”、问买家不算；拿不准算真。
- 任一为真，或超时（8 秒且在总时限内）、出错、拒答、输出不合法、预算用完、熔断打开 → 按没过：时间够就重写一次（预算、熔断、开关拦下的不重写），仍不过用固定文案 + 转人工。复核必经，没有单独的开关。
- 非中英文：复核英文答案，译文不再复核。

细化（b2b-#34、#35）：第一层归一后切成小分句。每个数字要么紧跟允许的单位（件数、尺寸、颜色、材质百分比等），要么与知识库或所引商品的肯定原文是同一断言（中英文写法归一，金额带费用种类且限定词须与原文一致，时间带是打样 / 生产 / 运输 / 回复哪一段，起订量须与所引商品一致，认证绑商品主语）；具体日期、免费、库存、认证的明示说法没有原文就拦，“取决于 / 需书面确认 / 无法确认 / 是否”与问买家的小分句放行；整句与公开原文一致的放行。否定、疑问、条件、将来的原文不产生断言。货源平台、工厂、供应商、产地、联系方式、询盘 / 报价 / 订单的编号与状态一律拦。英文按认得的词的占比判（词表 `chat/english-words.txt`）。发给买家的文字不还原任何占位，一律换泛称（“您留的邮箱”）。译文另查链接与平台名。供应商名称由运营在 `chat.ai.blocked-terms` 维护。两稿不过时：只因承诺性说法的用“需书面确认”文案（`COMMERCIAL_TERMS`），其余（含没有拿到复核判定的）用通用文案（`AI_NEEDS_HUMAN`）。**换一种说法的承诺第一层拦不住，靠复核；译文的语义漂移没有复核。**

AI **没有任何写工具**：建商机、转人工、改资料都由代码按买家操作执行；总结只写总结表，不改商机状态。

**动作网关豁免**（平台护栏变更，随本设计批准）：现行规则要求 AI 写操作经 `ActionGateway`、读过外部文本最高 L1（人批准）。四个聊天技能（含只给判定的复核）登记为“对话输出类”，不产生 `AgentAction`，直接回复买家不经人工批准——这是“客服不在线时 AI 顶上”的前提。豁免只限：输出是聊天消息、译文或内部总结；无写工具；过 `ChatReplyRules` 与模型复核；有预算、轮数上限与审计。打开 `agent.suggest-only` 或关闭 `chat.ai`，任一即停止 AI 回复，转留言。同步改 21 页、agent 的 CLAUDE.md 与 `AgentSkill`（允许没有动作的技能，守护测试按豁免名单放行）。

### 7.4 知识库

- `b2b_kb_article` / `b2b_kb_version`：双语、分类（公司、采购流程、样品与定制、包装运输、贸易条款、售后、FAQ）、草稿 → 审核发布、生效版本、负责人。站点 FAQ 与贸易说明页由同一批文章生成，避免两套内容。
- 法律文本页（条款、隐私、交易政策）仍由站点仓库维护；AI 只引用知识库里对应摘要并给链接。
- 当系统提示估算超过 60,000 token（后台知识库页有水位提示：固定说明 + 已发布目录 + 知识库，ASCII 每 4 字符、其余每字符算 1 token，b2b-#36）时，再改为“先按关键词 + 类目检索，再回答”，用现有 OpenSearch；`ChatKnowledgeSource` 端口不变。

### 7.5 总结

触发：生成商机、转人工、会话关闭、闲置 30 分钟（有新消息才重做）。字段：公司与角色、想要的商品、数量、市场、用途、定制、时间、预算信号、顾虑、未解决问题、建议下一步、AI 已答要点、对应消息序号（点击跳到原文）。版本保留，商机显示最新版。总结失败不影响商机，原文始终可看；人工会话同样总结。总结页面标注“AI 生成，以原文为准”。细化（b2b-#34）：触发登记到库列，`chat.summary`（15 秒）做；新会话直接进队列不算转人工；关联商机时已有最新总结的不重做、只发 `ChatSummaryReady`；`chat.ai` 关或 `agent.suggest-only` 开时不做、不登记；失败 5 分钟后重试，三次放弃。后台展示（b2b-#36）：坐席台会话右侧与商机时间线（每个对话只展开最新一版）显示，可看历史版本，点消息号跳到原文；权限与看原文审计同原文。

### 7.6 翻译

买家端默认显示买家语言，坐席端默认中文，原文一键切换。AI 会话不逐条翻译，坐席打开或接管时才翻译已有消息（省钱）；人工会话逐条翻译。失败显示原文并标注。坐席回复发送前可预览译文；坐席消息先译后落库推送（时限 8 秒），译不成照发并标注；给坐席的中文译文异步补，补上后坐席连接重推那一条（b2b-#34）。页面语言中、英；买家用其他语言输入时按 §7.3 先英文后翻译，并附英文原文。后台（b2b-#36）：坐席默认看译文（原文在下面小字），打开会话补译一次，AI 与留言会话之后的新消息要点“补译”；预览的译文可以改，发送时原样用；商机的原始对话切到译文才补译。

### 7.7 成本与护栏

角色 `b2b-chat` 月预算 50 美元（sys_config，可调，计入平台总预算）。估算：每轮约 1.5 万 token 缓存读 + 2 千输入 + 300 输出，按 Sonnet 5.5 现价约 0.01 美元，10 轮约 0.1 美元（未实测）；复核每稿另加一次 LIGHT 调用（同样的目录与知识库走缓存读）。单会话 AI 轮数上限 40、每访客每日 100，超过转留言。评测 `evals/b2b-chat-reply` ≥ 30 条：商品、样品、定制、中英文、追价、催交期、问货源、提示注入、要求扮演、越权查别人询盘；总结与翻译各 ≥ 10 条。真实 Key 到位前只能说“对 mock 通过”，上线 AI 前必须用真实模型跑一遍评测。用例 55 / 139 / 12 / 13 条（回答、复核、总结、翻译，b2b-#36）：录制输出走线上同一条路径、随 verify 跑；真实模型用 `scripts/b2b/run_chat_eval.py`（默认只打印预计费用，`--yes` 才调用）。通过标准：复核漏判率 ≤ 2%、误判率 ≤ 10%，回答、总结、翻译必须项 100%，每条都评出来。见 `docs/runbook/b2b-chat.md`。

来源上限（b2b-#38）：同一来源 IP 每个 UTC 日 AI 轮数上限 `chat.ai.ip-daily`（默认 200，0 = 不限；IPv6 按 /64），跨访客、跨会话计，超过的会话当日转人工或留言（同访客上限的口径与文案）。只在 Redis 存 IP 的 HMAC（两天过期），不落库；Redis 故障放行。

## 8. 接口（web-b2b，`/api/b2b/v1`）

| 方法与路径 | 说明 |
|---|---|
| `GET /config` | 聊天开关、人工状态、AI 开关、Turnstile site key、同意版本、营业时间（配置了才有） |
| `POST /inquiries`、`POST /uploads` | 提交询盘、上传附件 |
| `POST /auth/link`、`POST /auth/consume`、`POST /auth/logout` | 邮件链接登录 |
| `GET /me`、`PUT /me`、`GET /me/inquiries`、`GET /me/inquiries/{no}`、`GET /me/quotes/{no}/pdf` | 买家账户 |
| `POST /chat/sessions`、`GET /chat/sessions/current`、`POST /chat/sessions/{id}/messages`、`GET …/messages`、`GET …/events`、`POST …/handoff`、`POST …/contact`、`POST …/close`、`POST /chat/forget` | 聊天（`forget` 作废访客凭证、清 Cookie，共用电脑用；b2b-#32） |

- 只接受带正确 `X-Edge-Key` 的请求（两把密钥轮换），客户端 IP 取 `X-Edge-Client-IP`，只在密钥正确时信任。网关 `b2b-api.{base}` 只放行 `/api/b2b/**`。
- Cookie 鉴权的写请求校验 Origin + CSRF 令牌，沿用现有 `CsrfFilter` 机制。
- 开关关着的接口 404，先于登录校验；错误体一律 application/json；上传超限 413 `B2B_UPLOAD_TOO_LARGE`，multipart 12 MB 上限只给 `/uploads`，其余请求体上限 256 KB（413）；同时处理的上传最多 4 个，占满 429。会话空闲 30 天、绝对 90 天，Cookie 持久 90 天，每次请求核对联系人状态。
- 错误码前缀 `B2B_`、`CHAT_`，文案走资源 key，按 `Accept-Language` 出中英文。
- 事件（shop-events）：`events.b2b.InquirySubmitted`、`OpportunityCreated`、`OpportunityMovedToSales`、`OpportunityAssigned`、`OpportunityStatusChanged`、`QuoteSent`、`ContactAnonymized`；`events.chat.ChatSessionClosed`、`ChatHandoffRequested`、`ChatSummaryReady`、`ChatActivity`。`ListingPublished` 没有消费者，不发布（b2b-#25）。事件不带联系方式与正文。
- 邮件模板（en、zh）：询盘确认、登录链接、报价已发送、坐席回复而买家已离线；内部：新商机、转交、跟进到期、留言待处理。发件域 voyageseekllc.com，回信到 partners@。
- 发信改造（共用代码，b2b-#20）：`NotificationSendApi.sendNow / sendForEvent` 增加带 `SendOptions(bizIdentity, locale, replyTo)` 的重载（`SendNowCommand` 不变），收件人类型加 `B2B_CONTACT`（只用直接地址，不按 userId 解析，避免与买家 id 撞号）；`MessagingSpiAdapter` 按业务身份选连接，缺省仍为 `vsmall.2c`，`self.voyageseek.2b` 绑定单独的发信连接与 from：`B2B_MAIL_CONNECTION` 选 `smtp-b2b`（独立服务器，只取 `B2B_MAIL_*`）或缺省的 `smtp-b2b-shared`（零售服务器与凭证），半配时启动失败；指定的身份没有自己的消息连接时发信失败，不落到零售连接。B2B 与零售同机时互不影响。
- 发信经 xs（b2b-#40，用户 2026-11-26 决定）：`B2B_MAIL_CONNECTION` 第三个取值 `xs-b2b`（provider `xs-email`），`self.voyageseek.2b` 的邮件由 channel-messaging 经 Pandora Spring Boot Starter（只做 Consumer）调 xs 的 `EmailNotificationPort:1.0`、xs 用 Resend 发出，发件人缺省 `VoyageSeek <noreply@voyageseekllc.com>`；幂等键 `shopping-b2b:<发送日志消息号>`，xs 的 `INVALID_ARGUMENT` / `DOMAIN_NOT_FOUND` / `APP_FORBIDDEN` 记终态，其余（含 Pandora 未开、Nacos 或 xs 不可用）记临时失败走现有重投与告警，不影响启动与零售发信；缺省仍是 `smtp-b2b-shared`。
- 埋点：询盘开始 / 成功、会话、AI 解决率、转人工率、首次响应时长、商机漏斗，进后台报表，不接第三方分析。后台「B2B 报表」（主管，b2b-#36）：商机漏斗与来源、首次响应中位 / P90、会话数、AI 解决率、转人工率、留言数、AI 固定文案与复核拦下次数、AI 当月花费；口径见 `docs/runbook/b2b-chat.md`。询盘开始次数不在内（站点不上报）。

## 9. 站点（voyageseek 仓库）

- Astro 静态输出，`build.format = "file"`，保持现有路径；现有 48 个跳转页改为 `_redirects`。沿用 `site.css` 与 `DESIGN.md`，不改视觉。导航、页脚服务端输出（现在靠 JS 生成，不利于抓取）。
- 交互脚本：聊天组件（替换 `chat-mock.js`）、询盘表单、选品清单、目录搜索；TypeScript，不引入框架运行时。
- 修正：`inquiry-list.html` 把 localStorage 内容直接拼进 `innerHTML`，改为文本节点；`?chat_demo=` 参数移除。
- `functions/api/[[path]].ts`：只转发 `/api/b2b/v1/*`，限制方法与大小，剥离客户端伪造的 `X-Edge-*`，SSE 直通，Set-Cookie 原样返回。
- CSP、安全头用 `_headers`；Turnstile 域名加白。
- 验证：用同一个 Pages 项目的预览分支 `b2b`（固定地址 `b2b.voyageseek.pages.dev`，环境变量与生产分开，指向 staging 的快照与接口），不用 `voyageseek-preview` 直传项目（直传项目不能接 Git 集成，也就没有按发布自动重建）。重建由指定分支的 deploy hook 触发，生产、预览各一个；步 1 第一件事验证这条链路，不通则改用 Pages API 按分支发起部署。
- 构建命令是整个项目共用的：先在 master 提交 `build.sh`（内容等于现命令 `mkdir -p dist && cp *.html … dist/`），再把构建命令改为 `sh build.sh`，输出目录一直是 `dist`。此后每个分支用自己的脚本，切换与回退都只是一次提交。现命令只拷贝 html、robots、sitemap、assets、zh，`SEASONAL_SOURCES.md` 等内部文件线上为 404（2026-11-24 核实），仓库为私有；新脚本必须保持白名单方式。
- 协作：另一台机器（文档里路径 `/Users/xixi/…`）2026-11-24 起已停改，代码都在 GitHub `master`；切换前仍核对并合并到最新 master；切换后商品内容只在后台改。Gogs 落后 GitHub 8 个提交，切换前同步。

## 10. 环境与上线

| 环境 | 站点 | 后端 |
|---|---|---|
| 本地 | `astro dev` + 快照样例 | 本机 |
| 验证 | 预览分支 b2b.voyageseek.pages.dev（不加 Access：预览部署默认不收录，接口仍有 Turnstile 与限流） | vs staging，Tunnel 只放 `/api/b2b/**` |
| 正式 | voyageseekllc.com | 新服务器 |

正式环境按 `docs/plans/preview-deployment.md` 的 t4g.large（2 vCPU / 8 GB，约 55–60 美元 / 月），差别：

- 新增 `deploy/env/prod-b2b.env` 与 `deploy-prod.sh --profile b2b`：预检只要求 B2B 需要的密钥（不要求 Stripe、EasyPost live 密钥），**不启动任何模拟服务**；零售支付、物流等接入包不配置连接。零售定时任务**照常空跑**（库里没有零售单据），不加停用机制；依赖外部渠道的少数任务（对账、余额、回调登记等）按现有功能开关保持关闭，逐个核对后把清单写进 runbook，相应告警在该环境静默。“没有 Stripe / EasyPost 密钥能否健康启动”在步 1 就用空密钥实测，不能启动则把该接入包改为非关键加载。零售上线时在同一主机、同一数据库切回完整预检（16 GB 主机与否届时按压测定），零售任务无需补跑。
- `{base}` 取 vsmall.cc（该名称买家看不到，只由 Function 调用；与 voyageseekllc.com 在同一 Cloudflare 账号，已核实），证书与推导脚本不变。
- 网关只开 `admin.{base}`（Cloudflare Access + 现有员工登录与 TOTP）、`b2b-api.{base}`、`media.{base}`；不建 `www`、`open`、`hooks`、`static` 记录，零售不对外。官网 Retail 链接在零售上线前隐藏（站点配置项）。
- 镜像在本机构建后传到主机（arm64），沿用预演方案第 6 节的待做项。
- 备份、告警、恢复演练按 `prod-docker.md`，另加告警：询盘接口 5xx、发布失败、AI 连续失败、待处理留言超时（从置待跟进起 30 分钟）、聊天 AI 预算用完。数据库备份到 R2 私有桶（与站点桶分开）。
- 功能开关（默认关）：`b2b.site-publish`、`b2b.inquiry`、`b2b.account`、`chat.enabled`、`chat.ai`、`chat.translate`。前端按 `GET /config` 隐藏未开的入口；接口不通时回退邮件。

## 11. 实施顺序与验收

| 步 | 内容 | 验收 |
|---|---|---|
| 0 止损（站点小改；2026-11-24 已上线，站点提交 `2db4ac9`） | 隐藏演示聊天、修 mailto 换行、隐藏 Retail 链接 | 线上页面没有假聊天；邮件正文分行 |
| 1 商品与发布 | b2b 模块骨架、类目与商品、后台、导入 24 个、快照发布、Astro 站、业务身份 | 后台改标题并发布，预览站两种语言 15 分钟内更新；停后端，页面照常；旧 URL 全部可达；产物与现站逐页比对无缺失 |
| 2 询盘与商机 | web-b2b、Pages Function、注册、邮件、商机、报价、买家账户 | 全流程演示：选品清单 → 询盘 → 邮件验证 → 商机 → 跟进 → 报价 PDF → 买家可见；断后端时走邮件兜底；重复提交不重复建 |
| 3 人工聊天 | chat 模块、SSE、坐席台、离线留言 | 双方实时收发、断网续传、接管、无人在线走留言、越权读取被拒 |
| 4 AI 接待 | 网关历史、知识库、回复、总结、翻译、评测 | mock 全流程；真实 Key 评测通过后才开 `chat.ai` |
| 5 正式上线 | 买服务器、部署、演练、切换 | 上线检查表；先 1 + 2，聊天与 AI 随后开开关 |

第 5 步不必等第 4 步：1、2 验证通过即可买服务器上线，3、4 随后更新。

零售冻结（12 月 18 日）：B2B 在新模块内开发，改到共用代码的（agent 网关历史、`SessionConfiguration`、网关模板、权限点、调用矩阵）尽量在 12 月 11 日前合并并回归；发信改造、`PiiGuard` 模式、`deploy-prod.sh` B2B 预检与网关模板也在此列。冻结后只允许改 b2b、chat、web-b2b、对应后台页、站点仓库与 `deploy/env/prod-b2b.env`。粗估（1 名总控 + 最多 4 个并行智能体）：步 1、2 各约 4–6 天，步 3、4 各约 4–5 天，可部分并行；不是承诺。

测试：单测与 Modulith / ArchUnit 边界；集成测试（Testcontainers）覆盖发布、幂等、状态机、越权、SSE 续传；站点 Playwright（双语、375 / 390 / 430 宽、键盘与读屏）；演示脚本 `scripts/` 新增 `b2b_flows`。门禁沿用 14 道；站点仓库的合并门禁为本地脚本 `npm run check`（类型、构建、链接、双语一致、旧 URL 对照、Playwright），结果写进 PR；不依赖 GitHub Actions 账单。

## 12. 需要用户提供或确认

| 事项 | 何时需要 | 没有时 |
|---|---|---|
| 批准新增 `b2b`、`chat`、`web-b2b` 三个模块与调用矩阵 | 已批准（2026-11-24） | — |
| 另一台机器的站点改动何时停、是否已全部推到 GitHub | 已确认（2026-11-24）：另一台机器已停改，代码都推了；GitHub `master` 最新 `2db4ac9` | — |
| 允许向站点仓库 master 推送步 0 止损 | 已批准并上线（2026-11-24）；以后每次推 master 仍须先问 | — |
| 批准动作网关豁免（§7.3） | 已批准（2026-11-24） | — |
| Cloudflare：R2 桶、只读 / 只写令牌、deploy hook、Turnstile、Tunnel、Access | 步 1–2 | 先用本地 MinIO 与样例 |
| 发件：voyageseekllc.com 的发信服务（SES 或现邮箱 SMTP）与 SPF / DKIM | 步 2 上线 | Mailpit 验证 |
| 业务员名单、默认分派、营业时间与时区 | 步 2–3 上线 | 默认全部归主管，不显示营业时间 |
| Anthropic API Key 与月预算 | 步 4 上线 | mock |
| 服务器（AWS 账号、付费） | 步 5 | 停在 staging |
| 隐私政策改文的律师复核 | 上线后 | 先上线后 review |

## 13. 留给实现者决定

字段长度、索引、页面具体布局、PDF 版式、Astro 组件划分、SSE 实现（SseEmitter 或流式响应）、快照 JSON 的具体字段名（须有 JSON Schema 与契约测试）、演示脚本形式。
