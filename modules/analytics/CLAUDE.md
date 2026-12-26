# analytics — 流量分析

> 平台 SPI 计划 K1（2026-11-17）新建。规格以设计文档为准：`docs/design/01-总纲/19-引流与流量分析.md`「来源归因」「模块与数据表」「避坑」（短链单点、追踪与隐私合规）；评审页 `20-子系统联通性评审与优化建议.md` B10、B11。
> 细化与偏差见 `docs/design-changes/platform-spi.md` #400–#414（K1）、#420–#428（K3 问卷与报表，2026-11-18）、#429–#439（K2 漏斗事件与 PostHog，2026-11-19）。K4 商品 feed 在 search 模块。

## 职责
触点采集与登录合并、短链跳转与点击小时汇总、订单归因（最后非直接 / 首次 / 线性三种模型）、支付后自报来源问卷、流量分析日汇总与报表（含毛利：只对已发货子单，读账本）。漏斗事件发件箱与转发（K2：加购之后的服务端事件经 SPI 契约 `shop-spi-analytics` 发给 PostHog，只发已同意分析的访客与用户；后台漏斗经同一契约查询）。触点与归因只存第一方，不同步给任何第三方。

## 包结构
- `api`（X1 只读追加）：`ProductTrafficApi`（`ordersByProduct` 读 `ana_order_offer` × LAST_NON_DIRECT 归因、`shortLinkClicksByFamily` 读商品详情页短链点击；区间 ≤ 92 天；给选品站内热度来源，platform-spi #607）
- `api`：`TouchpointApi`（record → `RecordResult(tracking, recorded)`、mergeToUser）、`ShortLinkApi`（resolve、recordClick、homeUrl）、`ShortLinkAdminApi`（create、list、disable）、`AttributionQueryApi`（byOrder）、`SurveyApi`（status、answer；K3）、`TrafficReportApi`（channels、daily、selfReported、funnel；K3，funnel 由 K2 接上）、`ServerEventApi`（record、identify、notePaymentMethod、静态 termHash；K2）、`AnalyticsError`（ANA_TARGET_NOT_ALLOWED、ANA_SHORT_LINK_NOT_FOUND、ANA_SURVEY_ANSWERED、ANA_SURVEY_FORBIDDEN、ANA_SURVEY_UNAVAILABLE、ANA_REPORT_RANGE_INVALID）
- `domain`（纯函数）：`SourceClassifier`（UTM / 来源域名 → source、medium，站内跳转判定）、`AttributionModels`（三种模型、窗口、尾差）、`BotDetector`（机器人与设备大类）、`ShortLinks`（目标白名单、6 位 Base62 码、跳转地址拼 UTM 与 utm_id）、`FunnelEvents`（K2 事件字典：13 个事件、产生方、属性键 → 类型，漏斗 8 步）、`EventPropertyGuard`（白名单、类型归一、邮箱 / 电话 / 卡号 / 街道形态丢弃）
- `application`：`TouchpointService`、`TrackingConsent`、`ShortLinkService`、`ClickRecorder`（异步点击）、`OrderAttributionService`（OrderPaid 监听 + 查询；K3 起同时写快照的父单号与是否账号首单）、`TouchpointPurgeJob`、`AnalyticsSettings`、`SurveyService`、`ShipmentListener`（PackageShipped 记包裹号、OrderShipped 记发货时间）、`DailyChannelStatsService`（毛利补算与整日重算）、`DailyChannelStatsJob`、`TrafficReportService`；K2：`ServerEventService`（入发件箱，事件 id = 来源 id + 事件名的 UUID v3）、`FunnelEventListener`（CartItemAdded、OrderCreated、OrderPaid、PayFailed、OrderShipped、OrderDelivered）、`FunnelTiming`（hours_since_paid）、`ServerEventForwarder` + `ServerEventForwardJob`（转发与清理）、`FunnelReportService`（漏斗查询与 Redis 缓存）
- `infrastructure`：`AnalyticsRepository`（JdbcClient，只读写 ana_* 表）、`AnalyticsReportRepository`（问卷、包裹、毛利、日汇总与报表查询）、`EventOutboxRepository`（ana_event_outbox；K2）

## 关键规则
- 同意（评审页 B11，用户决定 2026-11-17，待律师确认）：第一方触点按退出制——请求带 `Sec-GPC: 1`，或访客（`VISITOR`，subjectId = yy_aid）/ 用户的 `ANALYTICS` 为 DENIED、WITHDRAWN 时不记；没有记录视为未退出。只调 `user :: api` 的 `ConsentApi.current`，不另建同意表
- 匿名访客 id：买家站第一方 Cookie `yy_aid`（HttpOnly、SameSite=Lax、30 天，字母数字与连字符 16–40 位，与同意记录的访客 id 格式一致）。只在 `tracking = true` 时由买家站下发；下单时随子单保存在 `trade_order.ext_attrs["plat.anon_id"]`（评审页 B10），归因时经 `trade :: api` 的 `OrderAttributionQueryApi.anonIdOf` 读取
- 去重：同一访客同一来源 `analytics.touchpoint.dedup`（默认 PT30M）内只记一次（Redis `ana:tp:<anon>:<hash>`，Redis 不可用时照记）
- 短链：后端路径 `GET|HEAD /go/{code}`（网关 C1 把 `go.{base}/{码}` 与旧端口 `/go/` 转发到这里，不带 Cookie）；302 到目标（拼 UTM 与 `utm_id=sl_<码>`），不存在或停用 302 到首页；不建会话、不写 Cookie；HEAD 不计点击；映射缓存 `ana:sl:<码>` 10 分钟（不存在缓存 1 分钟），停用时删除；目标只能与 `shop.buyer.base-url` 同协议、同主机、同端口
- 归因：OrderPaid（消费者 `analytics.attribution`，`ConsumedEventGuard` 幂等；已有归因行也跳过）→ ana_order_anon → 窗口 `analytics.attribution.window`（默认 P30D）内匿名 id 或用户的触点（最多 200 个）→ 三种模型；金额 = itemAmount − discountAmount（不含运费、税、州规定费用）；归因行带来源快照（触点清理后报表仍可用）
- 问卷（K3）：一个父单只问一次，答案（含 SKIPPED）写到父单下每个子单（`ana_order_survey` 子单号主键）；只允许订单本人且已支付（经 `trade :: api` 的 `OrderAttributionQueryApi.groupOf`）；他人与不存在的订单同为 403；other_text 含邮箱、电话、卡号（`PiiMasker.scrub`）即丢弃
- 日汇总（K3）：业务日 America/Los_Angeles（Java 里换算成 UTC 区间，不用 `CONVERT_TZ`）× 三种模型 × 来源四元组（空值存空串），整日先删后插；orders 为归因权重和；new_customers 为首单买家去重数
- 毛利（K3-1）：COGS 凭证挂在包裹号上（bizType COGS），发货 10 分钟后按包裹号读 `LedgerQueryApi.journalsByBiz`；毛利 = 归因收入 − SELF_COGS，按权重分摊；出库无成本或账本未入账的保持为空，不在本模块重算成本
- 漏斗事件（K2）：服务端事件只写发件箱 `ana_event_outbox`，worker 转发（不在业务事务内调外部）；转发前按先同意制判定（访客或用户的分析用途为 GRANTED 且都未拒绝 / 撤回），未同意置 DROPPED；order_paid 的 attributed_source、order_submitted 的 payment_method 在转发时补；失败退避（1 分钟起翻倍，上限 1 小时），连续 24 小时失败放弃并告警
- 开关（feature_flag，默认关）：`analytics.touchpoint`（律师确认前生产不得打开）、`analytics.attribution`（关闭时确认消费、不补算）、`analytics.shortlink`（只控制计点击，跳转不受影响）、`analytics.survey`（问卷，K3）、`analytics.posthog`（服务端漏斗事件与漏斗查询，K2）、`analytics.posthog.browser`（买家站浏览事件，K2）、`analytics.posthog.replay`（预留）

## 对外 api 的调用方
- web-buyer：`TouchpointController`（`POST /api/buyer/v1/analytics/touchpoints`，买家站 proxy 服务端调用，免 CSRF、按访客限频）、`ShortLinkController`（`/go/{code}`）、`BuyerAuthController.establish`（登录后 mergeToUser）
- web-buyer：`SurveyController`（`GET/POST /api/buyer/v1/orders/{orderNo}/source-survey`，提交带 Idempotency-Key；K3）
- web-buyer（K2）：`FunnelRecorder` → `ServerEventApi`（结算、加购、搜索、登录），`AnalyticsAidController`
- web-admin：`ShortLinkAdminController`（`/api/admin/v1/analytics/short-links`，权限 `analytics:link`，新建带 Idempotency-Key）、`TrafficReportAdminController`（`/api/admin/v1/analytics/channels|daily|self-reported|funnel`，权限 `analytics:read`；K3）

## 依赖的模块
`allowedDependencies = {"config :: api", "user :: api", "trade :: api", "settlement :: api"}`（settlement：K3 毛利读 COGS 凭证）。订阅事件：trade 的 OrderPaid，fulfillment 的 PackageShipped、OrderShipped（K3）；K2 另订阅 trade 的 CartItemAdded、OrderCreated，payment 的 PayFailed，fulfillment 的 OrderDelivered。外部系统只经 SPI（`shop-spi-runtime` 的 `SpiInvoker` + 契约 `shop-spi-analytics`，接入包 `plugins/shop-plugin-analytics-posthog` 不在平台 classpath；ArchUnit「分析服务只经 analytics 模块调用」）。

## 归属的表
`db/table-owners.yml`（module: analytics）：ana_touchpoint、ana_short_link、ana_link_click_hourly、ana_order_anon、ana_order_attribution（V202612229301）；ana_order_survey、ana_daily_channel_stats、ana_order_package 与 ana_order_anon 增列（V202612229316，K3）；ana_event_outbox（V202612229326，K2）；ana_order_offer（V202612229338，X1：归因时从 OrderPaid.lines 快照子单商品行）。开关与参数在 config 的 V202612229302、V202612229317、V202612229327（K2）；预置角色授权在 user 的 V202612229318。

## 定时任务（worker，登记在专题 08）
- `analytics.touchpoint-purge`：每月 1 日洛杉矶 04:47，删除 13 个月前的触点（每批 1000 行）；手动执行不开放
- `analytics.daily-channel-stats`：每小时第 30 分（洛杉矶），先补毛利，再重算前一业务日、当天与毛利有变化的支付日；可手动执行（K3）
- `analytics.event-forward`：每分钟第 15 秒，转发发件箱到期行（一次最多 20 批 × 500 条）；可手动执行（K2）
- `analytics.event-outbox-purge`：每天洛杉矶 04:17，删除 7 天前已结束的发件箱行；手动执行不开放（K2）

## 测试
- 单测：`domain/SourceClassifierTest`、`domain/AttributionModelsTest`、`domain/BotDetectorTest`、`domain/ShortLinksTest`、`application/SurveyServiceTest`、`application/DailyChannelStatsServiceTest`
- 集成（app）：`AnalyticsAttributionIntegrationTest`（UTM 触点 → 登录合并 → 下单支付 → 三行归因；重复 OrderPaid 幂等；短链 302、无 Set-Cookie、点击与机器人计数、停用；外域与 http 目标被拒；退出 / GPC / 同意回写带 yy_aid 不记；开关关闭不记）
- 集成（app，K3）：`AnalyticsReportIntegrationTest`（问卷可跳过、每单只答一次、他人 403；报表与归因表直接 GROUP BY 一致；毛利只对已发货；客服 403）
- 单测（K2）：`domain/FunnelEventContractTest`（事件名与属性键等于引流页事件表、无个人信息键）、`domain/EventPropertyGuardTest`、`application/ServerEventForwarderTest`
- 集成（app，K2）：`AnalyticsFunnelIntegrationTest`（已同意访客全链路事件到达桩且无个人信息、分析服务不可用时下单不受影响并重试、未同意不发、漏斗接通）、`AnalyticsPackageIntegrationTest`（PostHog 包从 zip 加载）
- 买家站：`frontend/buyer-web/src/lib/attribution.test.ts`、`src/lib/posthog.test.ts`、`src/components/consent/posthog-loader.test.tsx`、`src/components/survey/source-survey.test.tsx`；管理后台：`src/pages/analytics/TrafficPage.test.tsx`

## 禁止事项
- 不存 IP、UA、完整来源地址与逐条点击明细；日志不写匿名 id 以外的标识
- 不把触点与归因同步给第三方（PostHog 等走 K2 的先同意制）；发给分析服务的属性只能来自 `FunnelEvents` 白名单并经 `EventPropertyGuard`，不得加姓名、邮箱、电话、地址、邮编
- 不访问其他模块的表与内部包

## 平台 SPI 计划 X4：上架后复盘的只读 api（2026-11-20，变更 platform-spi #661）
- `ProductTrafficApi` 追加 `channelsByOffers(offerIds, from, to)`（`ana_order_offer` × LAST_NON_DIRECT，按来源四元组汇总权重和与收入；没有归因行的子单记 direct）与 `shortLinkClicksForFamilies(familyIds, from, to)`（商品详情页短链点击，按款）；≤ 500 个 id、区间 ≤ 92 天。调用方：selection 复盘（渠道与帖子、流量参考）。按商品的漏斗（曝光、详情页访问、加购）仍没有：K2 的漏斗经 PostHog 只到全站。

## 全局 review 中优先级（变更 iteration-5 #860）
- `DailyChannelStatsService.fillMargins`：回看期内按 (shipped_at, order_no) 游标扫完（`AnalyticsReportRepository.ordersAwaitingMargin(from, to, after, limit)`），每张子单一个事务、失败只记日志；测试 `DailyChannelStatsServiceTest#marginFillScansPastAFullBatchAndIsolatesFailures`

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- `FunnelEventListener`、`OrderAttributionService` 跳过测试单；`OrderMarkedTest` 时删除归因、丢弃未转发的事件
