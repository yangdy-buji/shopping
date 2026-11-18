# analytics — 流量分析

> 平台 SPI 计划 K1（2026-11-17）新建。规格以设计文档为准：`docs/design/01-总纲/19-引流与流量分析.md`「来源归因」「模块与数据表」「避坑」（短链单点、追踪与隐私合规）；评审页 `20-子系统联通性评审与优化建议.md` B10、B11。
> 细化与偏差见 `docs/design-changes/platform-spi.md` #400–#414（K1）、#420–#428（K3 问卷与报表，2026-11-18）。后续：K2 漏斗事件与 PostHog（接上后实现 `TrafficReportApi.funnel`）、K4 商品 feed。

## 职责
触点采集与登录合并、短链跳转与点击小时汇总、订单归因（最后非直接 / 首次 / 线性三种模型）、支付后自报来源问卷、流量分析日汇总与报表（含毛利：只对已发货子单，读账本）。只存第一方数据，不把触点同步给任何第三方。

## 包结构
- `api`：`TouchpointApi`（record → `RecordResult(tracking, recorded)`、mergeToUser）、`ShortLinkApi`（resolve、recordClick、homeUrl）、`ShortLinkAdminApi`（create、list、disable）、`AttributionQueryApi`（byOrder）、`SurveyApi`（status、answer；K3）、`TrafficReportApi`（channels、daily、selfReported、funnel；K3）、`AnalyticsError`（ANA_TARGET_NOT_ALLOWED、ANA_SHORT_LINK_NOT_FOUND、ANA_SURVEY_ANSWERED、ANA_SURVEY_FORBIDDEN、ANA_SURVEY_UNAVAILABLE、ANA_REPORT_RANGE_INVALID）
- `domain`（纯函数）：`SourceClassifier`（UTM / 来源域名 → source、medium，站内跳转判定）、`AttributionModels`（三种模型、窗口、尾差）、`BotDetector`（机器人与设备大类）、`ShortLinks`（目标白名单、6 位 Base62 码、跳转地址拼 UTM 与 utm_id）
- `application`：`TouchpointService`、`TrackingConsent`、`ShortLinkService`、`ClickRecorder`（异步点击）、`OrderAttributionService`（OrderPaid 监听 + 查询；K3 起同时写快照的父单号与是否账号首单）、`TouchpointPurgeJob`、`AnalyticsSettings`、`SurveyService`、`ShipmentListener`（PackageShipped 记包裹号、OrderShipped 记发货时间）、`DailyChannelStatsService`（毛利补算与整日重算）、`DailyChannelStatsJob`、`TrafficReportService`
- `infrastructure`：`AnalyticsRepository`（JdbcClient，只读写 ana_* 表）、`AnalyticsReportRepository`（问卷、包裹、毛利、日汇总与报表查询）

## 关键规则
- 同意（评审页 B11，用户决定 2026-11-17，待律师确认）：第一方触点按退出制——请求带 `Sec-GPC: 1`，或访客（`VISITOR`，subjectId = yy_aid）/ 用户的 `ANALYTICS` 为 DENIED、WITHDRAWN 时不记；没有记录视为未退出。只调 `user :: api` 的 `ConsentApi.current`，不另建同意表
- 匿名访客 id：买家站第一方 Cookie `yy_aid`（HttpOnly、SameSite=Lax、30 天，字母数字与连字符 16–40 位，与同意记录的访客 id 格式一致）。只在 `tracking = true` 时由买家站下发；下单时随子单保存在 `trade_order.ext_attrs["plat.anon_id"]`（评审页 B10），归因时经 `trade :: api` 的 `OrderAttributionQueryApi.anonIdOf` 读取
- 去重：同一访客同一来源 `analytics.touchpoint.dedup`（默认 PT30M）内只记一次（Redis `ana:tp:<anon>:<hash>`，Redis 不可用时照记）
- 短链：后端路径 `GET|HEAD /go/{code}`（网关 C1 把 `go.{base}/{码}` 与旧端口 `/go/` 转发到这里，不带 Cookie）；302 到目标（拼 UTM 与 `utm_id=sl_<码>`），不存在或停用 302 到首页；不建会话、不写 Cookie；HEAD 不计点击；映射缓存 `ana:sl:<码>` 10 分钟（不存在缓存 1 分钟），停用时删除；目标只能与 `shop.buyer.base-url` 同协议、同主机、同端口
- 归因：OrderPaid（消费者 `analytics.attribution`，`ConsumedEventGuard` 幂等；已有归因行也跳过）→ ana_order_anon → 窗口 `analytics.attribution.window`（默认 P30D）内匿名 id 或用户的触点（最多 200 个）→ 三种模型；金额 = itemAmount − discountAmount（不含运费、税、州规定费用）；归因行带来源快照（触点清理后报表仍可用）
- 问卷（K3）：一个父单只问一次，答案（含 SKIPPED）写到父单下每个子单（`ana_order_survey` 子单号主键）；只允许订单本人且已支付（经 `trade :: api` 的 `OrderAttributionQueryApi.groupOf`）；他人与不存在的订单同为 403；other_text 含邮箱、电话、卡号（`PiiMasker.scrub`）即丢弃
- 日汇总（K3）：业务日 America/Los_Angeles（Java 里换算成 UTC 区间，不用 `CONVERT_TZ`）× 三种模型 × 来源四元组（空值存空串），整日先删后插；orders 为归因权重和；new_customers 为首单买家去重数
- 毛利（K3-1）：COGS 凭证挂在包裹号上（bizType COGS），发货 10 分钟后按包裹号读 `LedgerQueryApi.journalsByBiz`；毛利 = 归因收入 − SELF_COGS，按权重分摊；出库无成本或账本未入账的保持为空，不在本模块重算成本
- 开关（feature_flag，默认关）：`analytics.touchpoint`（律师确认前生产不得打开）、`analytics.attribution`（关闭时确认消费、不补算）、`analytics.shortlink`（只控制计点击，跳转不受影响）、`analytics.survey`（问卷，K3）

## 对外 api 的调用方
- web-buyer：`TouchpointController`（`POST /api/buyer/v1/analytics/touchpoints`，买家站 proxy 服务端调用，免 CSRF、按访客限频）、`ShortLinkController`（`/go/{code}`）、`BuyerAuthController.establish`（登录后 mergeToUser）
- web-buyer：`SurveyController`（`GET/POST /api/buyer/v1/orders/{orderNo}/source-survey`，提交带 Idempotency-Key；K3）
- web-admin：`ShortLinkAdminController`（`/api/admin/v1/analytics/short-links`，权限 `analytics:link`，新建带 Idempotency-Key）、`TrafficReportAdminController`（`/api/admin/v1/analytics/channels|daily|self-reported|funnel`，权限 `analytics:read`；K3）

## 依赖的模块
`allowedDependencies = {"config :: api", "user :: api", "trade :: api", "settlement :: api"}`（settlement：K3 毛利读 COGS 凭证）。订阅事件：trade 的 OrderPaid，fulfillment 的 PackageShipped、OrderShipped（K3）。不调用接口模块与外部系统。

## 归属的表
`db/table-owners.yml`（module: analytics）：ana_touchpoint、ana_short_link、ana_link_click_hourly、ana_order_anon、ana_order_attribution（V202612229301）；ana_order_survey、ana_daily_channel_stats、ana_order_package 与 ana_order_anon 增列（V202612229316，K3）。开关与参数在 config 的 V202612229302、V202612229317；预置角色授权在 user 的 V202612229318。

## 定时任务（worker，登记在专题 08）
- `analytics.touchpoint-purge`：每月 1 日洛杉矶 04:47，删除 13 个月前的触点（每批 1000 行）；手动执行不开放
- `analytics.daily-channel-stats`：每小时第 30 分（洛杉矶），先补毛利，再重算前一业务日、当天与毛利有变化的支付日；可手动执行（K3）

## 测试
- 单测：`domain/SourceClassifierTest`、`domain/AttributionModelsTest`、`domain/BotDetectorTest`、`domain/ShortLinksTest`、`application/SurveyServiceTest`、`application/DailyChannelStatsServiceTest`
- 集成（app）：`AnalyticsAttributionIntegrationTest`（UTM 触点 → 登录合并 → 下单支付 → 三行归因；重复 OrderPaid 幂等；短链 302、无 Set-Cookie、点击与机器人计数、停用；外域与 http 目标被拒；退出 / GPC / 同意回写带 yy_aid 不记；开关关闭不记）
- 集成（app，K3）：`AnalyticsReportIntegrationTest`（问卷可跳过、每单只答一次、他人 403；报表与归因表直接 GROUP BY 一致；毛利只对已发货；客服 403）
- 买家站：`frontend/buyer-web/src/lib/attribution.test.ts`、`src/components/survey/source-survey.test.tsx`；管理后台：`src/pages/analytics/TrafficPage.test.tsx`

## 禁止事项
- 不存 IP、UA、完整来源地址与逐条点击明细；日志不写匿名 id 以外的标识
- 不把触点与归因同步给第三方（PostHog 等走 K2 的先同意制）
- 不访问其他模块的表与内部包
