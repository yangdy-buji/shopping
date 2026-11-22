# 波次 3 任务卡：子系统底座（流量分析、供应链核心与人工供应商、AI 底座）

> 2026-11-16 入库，2026-11-17 补「总控决定」一节（优先于卡内写法）。展开自主计划 `docs/plans/platform-spi-master.md`「波次 3：子系统底座」表格的 14 行：K1–K4、S1–S4、S6–S8、N1–N3（S5、S9 属波次 4）。
> 格式同主计划波次 1–2：每张卡六项（目标、前置、改动范围、步骤、验收、不做），卡末另列「并行与冲突」，有需要总控拍板的写「待定」。
> 现有代码核对基线：`github/main` 的 `4f83eecd`（2026-11-16 fetch）。波次 1–2 的任务（A1–A7、R1–R6、C1、C2）在该基线上**都还没有合并**：卡里引用的 `shop-spi-base`、`BizContext`、`CallContext`、`CallBudget`、`SpiException`、`SpiInvoker`、`plugins/`、`spi/shop-spi-tck`、`biz_code` 列、`BizIdentityApi` 都写「由 Ax / Rx 新增」，开工前以对应任务合并后的实际代码为准，名字不一致即停工上报。
> 规格分页简称同主计划：引流页（`19-引流与流量分析.md`）、供应链页（`17-供应链（货源与供应商对接）.md`）、AI 自动化页（`21-AI 驱动的全链路自动化.md`）、评审页（`20-子系统联通性评审与优化建议.md`）、SPI 规范页（`16-工程与规范/05-商业能力 SPI 与业务身份规范.md`）。

## 总控决定（2026-11-17，优先于下文）

| 待定 | 决定 |
|---|---|
| S1-3 直发退货入仓目标（2026-11-18） | 并入 S6（见 S6-5）：售后选退货入仓目标仓时，原发货仓是 SUPPLIER 虚拟仓就改用平台仓（卖家默认仓 `is_default = 1`），S6 改动范围加 `modules/aftersale` 选目标仓一处。 |
| K1-1 同意口径 | 用户确认方案 A：第一方触点与归因按退出制（只有 DENIED / WITHDRAWN / GPC 不记），PostHog 等第三方仍先同意。已加入律师审阅清单；确认前生产开关 `analytics.touchpoint` 关闭，dev / staging 打开验证。 |
| S1-1、S6-1、S6-2 接入方式 | 用户确认按代码改为同步调用：可售数由供应链调 `StockManageApi.syncSupplierAvailable` 写入；取消接在 `interceptDelivery` 的异步拦截上；改址在 `updateReceiver` 里同步调用供应链。供应链页方向表、评审页 B1 表与主计划 S6 行按此改写（由 S1、S6 执行者在各自 PR 里同步 `docs/design/`）。 |
| S1-2 仓类型来源 | A3（PR #49，platform-spi #10）落单时 `shipNodeType` 暂传 null：交易的拆单分组与 `WarehouseBrief` 都没有仓类型。**S1 必须把仓类型带进 `WarehouseBrief`（或分仓预演结果），并把交易落单改为 `ShipNodeType.parse(type)`**，否则直发订单会落成 `self.vsmall.2c`；S1 验收的 `dropship.self.vsmall.2c` 断言即覆盖这一点。S1 的改动范围因此含 `modules/trade` 落单处一行。 |
| 父单级事件的 bizCode | A3 定为各子单身份的最近公共祖先（platform-spi #11），总控接受。下游一律从子单级事件或单据上的 `biz_code` 取值。 |
| S4 人工供应商的能力声明（2026-11-18，S2 发现） | 人工供应商**不声明** `ORDER_LOOKUP_BY_EXTERNAL_REF`：包无状态，`findByExternalRef(ctx, poNo)` 与 `get(ctx, ref)` 拿不到 `AdapterState`，查不到订单，声明了会过不了货源 TCK。结果未知时由核心转人工，不重提；`get` 需要的信息放在 `SupplierOrderRef.attributes`；运营录入的进展在 TCK 里用 `externalProgress` 钩子模拟（platform-spi #312、#316）。 |
| 其余待定 | 按卡内推荐执行，执行者开工时复核。 |

## 波次 3 总览

### 泳道与依赖

```text
泳道 K（分析，赶上线，优先级最高）
  K1 触点、短链、订单归因 ──┬─▶ K2 漏斗事件（PostHog 接入包）
   (A3、C1)                 ├─▶ K3 支付后问卷与流量分析页
                            └─▶ K4 Google Merchant Center 商品 feed
泳道 S（供应链）
  S1 供应商虚拟仓 (A3) ─────────────────────────┐
  S2 货源契约与 TCK (R5) ─▶ S3 供应链核心 ─┬─▶ S4 人工供应商 ─┐
                                          ├─▶ S6 接入履约与逆向 (S1、R3) ─┤─▶ S8 管理后台
                                          └─▶ S7 成本入账（会计答复）      ┘
泳道 N（AI 底座）
  N1 AI 模型接入 (R5、R2) ─▶ N2 动作网关与收件箱 (R6) ─▶ N3 读工具与日报
```

与主计划表格相比的前置调整（理由在各卡「待定」）：

- K2 增加前置 R5（接入包要继承 TCK 基类）。
- S6 增加前置 R3（直发处理器按 `biz:` 条件匹配，R3 才提供）。
- N1 增加前置 R2（接入包工程目录 `plugins/` 由 R2 建）。

### 工作量与派工

| 任务 | 粗估 | 主要改动 | 可与谁并行 | 与谁改同一文件 |
|---|---|---|---|---|
| K1 | 大（6–8 人日） | 新模块 analytics、trade 下单命令、web-buyer、buyer-web `proxy.ts` | S1、S2、N1 | 根 `pom.xml`、`app/pom.xml`、`db/table-owners.yml`、`ArchitectureRules.java`（与 S3、N1） |
| K2 | 中（4–5 人日） | `spi/shop-spi-analytics`、`plugins/shop-plugin-analytics-posthog`、analytics 转发、buyer-web 浏览事件 | K3、K4、S3、N2 | `plugins/pom.xml`（与 S4、N1）；`frontend/buyer-web/src/lib/analytics.ts`（与 K3 不同文件，可并行） |
| K3 | 中（3–4 人日） | analytics 问卷与报表、web-buyer、web-admin、两个前端 | K2、K4、S4、S6 | `Permissions.java`、`PresetRoles.java`、`menu.tsx`（与 S4、S8、N2） |
| K4 | 中（3–4 人日） | search 模块 feed 生成、web-buyer 文件出口 | K2、K3、S 泳道、N 泳道 | `modules/search/CLAUDE.md`（无他人） |
| S1 | 中（3–4 人日） | inventory、trade（传仓类型给解析器） | K1、S2、N1 | `StockApi.java`（与 S6 读取，S6 在后） |
| S2 | 中（3 人日） | `spi/shop-spi-supply`、`spi/shop-spi-tck` 货源部分 | K1、S1、N1 | `spi/pom.xml`（与 K2、N1） |
| S3 | 大（8–10 人日） | 新模块 supply、`events/.../supply`、web-hook | K2、K4、N2 | 根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`、`web-hook/package-info.java` |
| S4 | 中（3–4 人日） | `plugins/shop-plugin-supply-manual`、web-admin 录入页 | S6、S7、K3、N3 | `plugins/pom.xml`、`Permissions.java`、`menu.tsx` |
| S6 | 大（6–8 人日） | fulfillment（处理器、交接任务、拦截、改址、追踪、延迟） | S4、S7、K3、N3 | `FulfillmentApi.java`、`DeliveryControl.java`（无他人） |
| S7 | 小（2 人日，答复前只做到一半） | settlement | S4、S6、S8 | `PostingRules.java`（无他人） |
| S8 | 中（4–5 人日） | web-admin `supply` 包、admin-web `pages/supply/` | S7、N3 | `menu.tsx`、`router.tsx`、`Permissions.java` |
| N1 | 中（4–5 人日） | `spi/shop-spi-ai`、`plugins/shop-plugin-ai-claude`、新模块 agent（AI 调用、预算、审计） | K1、S1、S2 | 根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java` |
| N2 | 大（7–9 人日） | agent（动作、策略、网关、收件箱）、web-admin、admin-web | K2、K4、S3 | `Permissions.java`、`menu.tsx`、`router.tsx` |
| N3 | 中（4 人日） | agent 读工具、日报任务、notification 模板 | S4、S6、K3 | `notification` 模板迁移（无他人） |

建议派工顺序（同时不超过 4 个；**波次 2 与 5a 的任务也占这 4 个名额**，波次 3 只在空出的名额里派）：

1. 第 1 批：K1、S1；R5 合并后加 S2、N1（N1 还要 R2）。
2. 第 2 批：K2、K4、S3、N2（N2 等 R6）。K1 合并后 K 泳道优先占名额。
3. 第 3 批：K3、S4、S6、N3。
4. 第 4 批：S7（会计答复前只做到卡内说明的那一步）、S8。

冲突规则：根 `pom.xml`、`app/pom.xml`、`db/table-owners.yml`、`app/src/test/java/com/yuanyuan/ArchitectureRules.java`、`modules/user/src/main/java/com/yuanyuan/user/api/Permissions.java`、`modules/user/src/main/java/com/yuanyuan/user/domain/PresetRoles.java`、`frontend/admin-web/src/menu.tsx`、`router.tsx` 都只追加行，先合并先得，后合并者变基；Flyway 版本号各泳道在自己的号段里按卡内编号取，不重号。

### 全波次共同约定

- **编号段**：设计变更 S #300–#399、K #400–#499、N #500–#599。**迁移版本号 2026-11-18 起改为全局领号**（`~/.cache/shop-spi/claim-migration.sh [个数]`，门禁要求新版本高于 main 最大版本；platform-spi #91），卡内写的 `V20261222929x`–`V2026122294xx` 文件名只作模块与描述参考，版本号以领到的为准。
- **一个脚本只动一个模块的表**：`sys_config`、`feature_flag` 归 config 模块，种子必须单独成 `__config__` 脚本（现有例子 `db/migration/V202612223502__config__payment_reconcile_paypal_flag.sql`）；权限点进预置角色用 `__user__` 脚本（例子 `V202612228402__user__role_walk_permissions.sql`）。
- **功能开关**：每个新功能一个 `feature_flag`（`com.yuanyuan.common.config.FeatureFlags.isOn`，开关不存在视为关闭），默认 `enabled = 0` 上线；可热调参数放 `sys_config`（`com.yuanyuan.common.config.SysConfig`）。上线前需要打开的开关，完成时写进 `docs/handoff.md`「上线前配置」。
- **新模块**：`modules/<名>`，artifactId 用模块名，包 `com.yuanyuan.<名>`，下分 `api` / `domain` / `application` / `infrastructure`；`package-info.java` 用 `@org.springframework.modulith.ApplicationModule(id, displayName, allowedDependencies)`（参照 `modules/inventory/src/main/java/com/yuanyuan/inventory/package-info.java`）；在 `ArchitectureRules.MODULE_PACKAGES` 登记；有自己的 `CLAUDE.md`。
- **事件**：放 `events/src/main/java/com/yuanyuan/events/<发布模块>/`，实现 `DomainEvent`（eventId、bizNo、occurredAt），不带明文个人信息，带 `bizCode`；ArchUnit 规则「事件只能由所属的发布模块构造」自动覆盖新包；新事件写进 `events/CLAUDE.md` 与专题「系统交互」§5 事件目录。消费方用 `com.yuanyuan.common.event.ConsumedEventGuard` 幂等。
- **权限点**：加在 `Permissions`（常量 + `Permissions.ALL` 的 `Definition`），预置角色加在 `PresetRoles` 与 `__user__` 迁移；Passport 模式下目录登记取 `Permissions.ALL`（`modules/user/src/main/java/com/yuanyuan/user/application/PassportCatalog.java`），无须另改。接口用 `@RequirePermission`，无权限 403。
- **文案**：用户可见提示一律资源 key（`common-core/src/main/resources/i18n/messages.properties`；后台中文另有 `messages_zh*`，参照 #774 的做法），semgrep `biz-message-literal` 拦截字面量。
- **个人信息**：日志用 common 的掩码组件（`com.yuanyuan.common.pii.PiiMasker` / `PiiLogValueMasker`）；事件、指标、发往外部分析与 AI 的负载只放内部 id、州、邮编前 3 位。
- **定时任务**：worker 角色（`@Profile("worker")`）+ `@Scheduled` + `@SchedulerLock`，任务名 `<模块>.<动作>`，登记到专题「超时与定时任务」；有截止字段的任务实现 `com.yuanyuan.common.job.JobDeadlineSupport`（参照 `FulfillmentJobDeadlines`）。
- **对外写接口**：支持 `Idempotency-Key`（`com.yuanyuan.common.idempotency.RedisIdempotencyStore`，参照 `web/web-buyer/.../trade/OrderController.java`）。
- **外部依赖**：PostHog、Google Merchant Center、Claude API 一律先对本地桩或模拟验收；卡内「待账号到位后复演」的项，复演前不记为达成。
- **完成定义**：同主计划「任务卡格式」六条（单测、集成测试放 `app`、门禁 14 道、`docs/design-changes/platform-spi.md` 加一行、模块 `CLAUDE.md`、资源 key、主计划状态）。

---

## 泳道 K：流量分析

### K1 触点、短链、订单归因

- **目标**：上线当天起，每笔已支付订单都能归到来源（三种模型），短链可跳转并按小时计点击。
- **前置**：A3（`trade_order.biz_code` 与 `OrderPaid.bizCode`）、C1（`go.{基础域名}` 网关站点）。
- **规格**：引流页「来源归因」（1 链接规范、2 短链、3 触点采集、4 订单归因）、「模块与数据表」（`ana_*` 表）、「避坑」（短链单点、追踪与隐私合规）；评审页 B10、B11、B3。
- **改动范围**：
  - 新模块 `modules/analytics`（artifactId `analytics`，包 `com.yuanyuan.analytics`，Modulith id `analytics`，`allowedDependencies = {"config :: api", "user :: api", "trade :: api"}`）；根 `pom.xml` `<modules>`、`app/pom.xml` 依赖；`ArchitectureRules.MODULE_PACKAGES` 加 `analytics`；`modules/analytics/CLAUDE.md`。
  - 迁移：`V202612229301__analytics__touchpoint_shortlink_attribution.sql`（`ana_touchpoint`、`ana_short_link`、`ana_link_click_hourly`、`ana_order_attribution`、`ana_order_anon`）；`V202612229302__config__analytics_flags.sql`；`db/table-owners.yml` 新增 `analytics:` 段。
  - `modules/trade`：`api/CheckoutApi.SubmitOrderCommand` 加组件 `String anonId`（保留旧签名构造器）；`application/checkout/OrderPlacementService` 写入子单 `ext_attrs` 的 `plat.anon_id`；`api/TradeInternalApi` 加只读查询 `anonIdOf(String orderNo)`。
  - `web/web-buyer`：新包 `com.yuanyuan.web.buyer.analytics`（`TouchpointController`、`ShortLinkController`）；`trade/OrderController`（或提交接口所在控制器）读匿名 id 传入下单命令；`web-buyer` 的 `package-info.java` 加 `"analytics :: api"`。
  - `web/web-admin`：新包 `com.yuanyuan.web.admin.analytics`（`ShortLinkAdminController`）。
  - `frontend/buyer-web/src/proxy.ts`（Next 服务端入口）与新文件 `src/lib/attribution.ts`；`src/lib/consent.ts` 只读复用。
  - 集成测试 `app/src/test/java/com/yuanyuan/AnalyticsAttributionIntegrationTest.java`。
- **步骤**：
  1. 表结构（DATETIME(3) UTC，金额 DECIMAL(18,2) + `currency CHAR(3)`）：
     - `ana_touchpoint`：`id`、`anon_id VARCHAR(40)`、`user_id BIGINT NULL`、`occurred_at`、`source VARCHAR(32)`、`medium VARCHAR(32)`、`campaign VARCHAR(64)`、`content VARCHAR(64)`、`short_link_id BIGINT NULL`、`referrer_host VARCHAR(255)`、`landing_type VARCHAR(16)`（HOME / PRODUCT / CATEGORY / CAMPAIGN / OTHER）、`is_direct TINYINT`、`created_at`；索引 `(anon_id, occurred_at)`、`(user_id, occurred_at)`；保留 13 个月（`analytics.touchpoint-purge` 任务按月删）。
     - `ana_short_link`：`id`、`code VARCHAR(10)` 唯一、`target_url VARCHAR(1024)`、`utm JSON`、`variant_id BIGINT NULL`、`campaign_id BIGINT NULL`、`status`（ACTIVE / DISABLED）、`created_by`、`created_at`。
     - `ana_link_click_hourly`：`short_link_id`、`hour DATETIME(3)`、`device_class VARCHAR(16)`、`clicks INT`、`bot_clicks INT`；唯一 `(short_link_id, hour, device_class)`，`INSERT … ON DUPLICATE KEY UPDATE` 累加。不存逐条明细、不存 IP。
     - `ana_order_anon`：`order_no` 主键、`anon_id`、`user_id`、`biz_code`、`paid_at`（归因输入快照，避免反复查交易）。
     - `ana_order_attribution`：`id`、`order_no`、`model`（LAST_NON_DIRECT / FIRST / LINEAR）、`touchpoint_id BIGINT NULL`（无触点时为空，记一行 `source = direct`）、`weight DECIMAL(9,6)`、`revenue DECIMAL(18,2)`、`currency`、`margin DECIMAL(18,2) NULL`（K3 接账本前为空）、`biz_code`；唯一 `(order_no, model, touchpoint_id)`。
  2. `api` 包：`TouchpointApi.record(RecordTouchpointCommand)`（anonId、userId 可空、UTM 五项、referrerHost、landingType、occurredAt；返回是否记录）；`TouchpointApi.mergeToUser(anonId, userId)`；`ShortLinkApi.resolve(code)` 返回 `Optional<ShortLinkTarget>`（targetUrl 已拼好 UTM 与 `utm_id=sl_<code>`）；`ShortLinkApi.recordClick(code, deviceClass, bot, at)`；`ShortLinkAdminApi.create(CreateShortLinkCommand)`（幂等键 requestId）、`list`、`disable`；`AttributionQueryApi.byOrder(orderNo)`。
  3. 同意判定（评审页 B11）：`application/TrackingConsent` 只调 `com.yuanyuan.user.api.ConsentApi.current(subjectType, subjectId)` 取 `ConsentPurpose.ANALYTICS`；`DENIED` / `WITHDRAWN`（含 GPC 写入的退出）时不记录，返回 false。没有记录时的处理见待定 K1-1，按总控决定实现，默认按推荐方案。不另建同意表。
  4. 来源归类 `domain/SourceClassifier`（纯函数）：有 `utm_source` 用 UTM；否则按 referrer 域名归为 `google`/`bing`（medium `organic`）、各社交平台（`social`）、其他（`referral`）、无 referrer（`direct`，`is_direct = 1`）；本站域名的 referrer 视为站内跳转，不产生新触点。UTM 取值小写、长度截断到列宽，非枚举的 `utm_source` 原样保存。
  5. 买家站：`proxy.ts` 在页面请求（非 `/_next`、非 API、非结算与支付路由 `PAYMENT_ROUTES`）上：读第一方 Cookie `yy_aid`（新增，`HttpOnly`、`SameSite=Lax`、30 天，见待定 K1-2），没有则生成；URL 带 UTM 或外站 referrer 时调用 `POST /api/buyer/v1/analytics/touchpoints`（服务端到服务端，超时 300 毫秒，失败不影响页面）。同一 anon 同一来源 30 分钟内只记一次（Redis 键 `ana:tp:<anon>:<hash>`）。
  6. 下单保存匿名 id（评审页 B10）：`web-buyer` 提交下单时从请求 Cookie 读 `yy_aid` 放入 `SubmitOrderCommand.anonId`；`OrderPlacementService` 写子单 `ext_attrs["plat.anon_id"]`（不经 SET_FIELD 白名单，`plat.` 前缀为系统写入，同 `plat.delivery_note`）；不改订单表结构。
  7. 登录合并：订阅 `events.user` 现有登录事件不足以拿到 anon id，改为 `web-buyer` 登录成功后调用 `TouchpointApi.mergeToUser(anonId, userId)`（与 `ConsentApi.mergeVisitor` 同处调用，见 `web/web-buyer/.../site/PrivacyController.java` 的合并写法）：把该 anon 的触点 `user_id` 置为该用户。
  8. 订单归因：`application/OrderAttributionListener` 订阅 `events.trade.OrderPaid`（消费者 `analytics.attribution`，`ConsumedEventGuard` 按 eventId 幂等）：调 `TradeInternalApi.anonIdOf(orderNo)`，写 `ana_order_anon`；取 `paidAt` 前 `analytics.attribution.window`（sys_config，默认 `P30D`）内 anon 或 user 的触点，`domain/AttributionModels`（纯函数）算三种模型：LAST_NON_DIRECT（最后一个非 direct，全是 direct 时取最后一个）、FIRST、LINEAR（平均分配，权重和为 1，金额按 `Money` 分摊、尾差给最后一个）；`revenue` 取 `OrderPaid.itemAmount + discountAmount`（不含运费与税）。功能开关关闭时监听器直接确认消费、不写表。
  9. 短链：`ShortLinkController` `GET /api/buyer/v1/go/{code}`（C1 网关把 `go.` 站点的 `/{code}` 重写到这里，见待定 K1-3）：Redis 缓存映射（`ana:sl:<code>`，10 分钟）；返回 302 `Location` = 目标地址；不建会话、不写 Cookie（显式 `request.getSession(false)`，响应不带 `Set-Cookie`，测试断言）；点击计数在事务提交后异步写（`@Async` 或应用事件），写失败只记告警日志、不影响跳转。码不存在或已停用返回 302 到首页并计 0 次。`/bio` 页（link-in-bio）留给 G4，本卡不做。
  10. 机器人判定 `domain/BotDetector`：UA 命中已知爬虫或预览抓取器（facebookexternalhit、Pinterestbot、Twitterbot、Slackbot、curl 等）计入 `bot_clicks`；设备大类按 UA 粗分 MOBILE / DESKTOP / TABLET / UNKNOWN。
  11. 短链创建防开放跳转：`ShortLinkAdminApi.create` 校验 `target_url` 必须是 `https://` 且主机等于买家站主机（从部署变量 `PUBLIC_BUYER_URL` 取，与 `scripts/lib/deploy-common.sh` 的 `derive_domains` 一致），否则 `ANA_TARGET_NOT_ALLOWED`（资源 key）；码由 6 位 Base62 随机生成，冲突重试。后台接口 `POST /api/admin/v1/analytics/short-links`（`Idempotency-Key`）、`GET .../short-links`、`POST .../short-links/{id}/disable`；权限点新增 `analytics:link`（K3 一并加入菜单）。
  12. 功能开关（`V202612229302__config__analytics_flags.sql`，均为 0）：`analytics.touchpoint`（触点采集）、`analytics.attribution`（订单归因）、`analytics.shortlink`（短链跳转；关闭时跳转仍可用但不计点击——跳转本身不受开关影响，避免帖子链接失效）；sys_config：`analytics.attribution.window = P30D`、`analytics.touchpoint.dedup = PT30M`。
  13. 错误码前缀 `ANA_`（`api/AnalyticsError`），资源 key 写入 `messages.properties`。
- **验收**：
  - `AnalyticsAttributionIntegrationTest`（Testcontainers MySQL + Redis，开关打开）：
    - `utmVisitThenPaidOrderWritesThreeModels`：带 `utm_source=pinterest&utm_medium=social&utm_campaign=bf2026_kitchen&utm_content=pv_8f3a2c` 记触点 → 用同一 anon 下单并支付 → `ana_order_attribution` 恰有 3 行（三种模型各一），`source/medium/campaign/content` 与 UTM 一致，LINEAR 权重和 = 1，`biz_code` 等于订单的 `biz_code`。
    - `shortLinkRedirects302AndCountsClick`：建短链后 `GET /api/buyer/v1/go/{code}` 返回 302、`Location` 含 `utm_id=sl_{code}`，响应无 `Set-Cookie`；`ana_link_click_hourly.clicks = 1`；Pinterestbot UA 再访问一次后 `bot_clicks = 1`、`clicks` 不变。
    - `shortLinkToForeignHostRejected`：目标 `https://evil.example.com/x` 与 `http://` 本站地址都返回 `ANA_TARGET_NOT_ALLOWED`，表里无新行。
    - `optedOutVisitorProducesNoTouchpoint`：先经 `ConsentApi.record` 给该访客写 `ANALYTICS = DENIED`（GPC 来源），再记触点 → 返回 false，`ana_touchpoint` 无该 anon 的行。
    - `replayedOrderPaidIsIdempotent`：同一 `OrderPaid` 投递两次，归因行数不变。
  - 单测：`SourceClassifierTest`、`AttributionModelsTest`（表格覆盖：只有 direct、多个触点、窗口外触点被排除、尾差分配）、`BotDetectorTest`。
  - 前端：`frontend/buyer-web` 新增 `src/lib/attribution.test.ts`：结算与支付路由不调用触点接口；接口超时页面照常渲染；`npm run test -w buyer-web` 与类型检查通过。
  - `python3 scripts/check-table-owners.py` 退出码 0；门禁 14 道全过；dev 全链路演示 `scripts/demo/e2e/gap_flows.py` 结果与改动前一致（下单命令只多一个可空字段）。
- **不做**：link-in-bio 页（G4）；渠道券码（G2/G4）；报表（K3）；PostHog（K2）；按 IP 存明细；把触点同步给任何第三方。
- **并行与冲突**：与 S1、S2、N1 并行。与 S3、N1 都改根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`（只追加）。trade 只有 `CheckoutApi`、`OrderPlacementService`、`TradeInternalApi` 三处，与 S1 改 trade 的位置（解析器入参）不同文件，可并行但后合并者变基。
- **待定**：
  - **K1-1 没有同意记录的访客是否采集触点。** 现象：买家站现有同意层按「先同意后采集」实现，`frontend/buyer-web/src/lib/consent.ts` 的 `effectiveConsent(null, false)` 返回 `analytics: false`（`consent.test.ts` 第 70 行断言）；引流页写的是「已退出追踪的访客不产生触点」（退出制）。按现状实现，大多数没点横幅的访客不会有触点，归因基本失效。方案 A：第一方触点（只存在自己库里，不给第三方）按退出制，只有 DENIED / WITHDRAWN / GPC 才不记；PostHog 等第三方仍按现有先同意制。方案 B：全部按先同意制。推荐 A（与「一期只用第一方分析、作为服务提供商」的设计一致），但这是隐私判断，需在律师清单（主计划「需要你处理的事项」）里加一条确认；确认前代码按 A 实现、由开关 `analytics.touchpoint` 控制，上线前按律师意见决定是否打开。
  - **K1-2 匿名 id 用哪个 Cookie。** 现有 `yy_consent` 里有 `visitorId`，但只在访客做过选择后才有。方案 A：新增 `yy_aid`（30 天，只做归因）；方案 B：复用 `yy_consent.visitorId` 并提前生成。推荐 A：不改同意层的 Cookie 语义；访客做出选择后，`PrivacyController` 调 `ConsentApi.record` 时把 `yy_aid` 一并作为 subjectId 记一份，以便 `TrackingConsent` 用同一个 id 查到退出状态（这一行改动在 K1 内完成）。
  - **K1-3 短链的后端路径要和 C1 对齐。** C1 卡只写了「转发到后端的短链接口」，没定路径。本卡定为 `GET /api/buyer/v1/go/{code}`，C1 在 `domains.conf.template` 的 `go.` 站点用 `rewrite ^/([A-Za-z0-9]{4,10})$ /api/buyer/v1/go/$1 break;`。如果 C1 先合并且用了别的路径，以 C1 为准改本卡。

### K2 漏斗事件（PostHog 接入包）（已完成，PR #100）

- **目标**：漏斗表里的 8 步与变点事件都能送到分析服务，服务端事件不受广告拦截影响、可与数据库对账；分析服务不可用时交易不受影响。
- **前置**：K1、R2（`plugins/` 工程）、R5（TCK 基类与包依赖门禁）。
- **规格**：引流页「交易漏斗分析」（事件表与设计要点：关键事件从服务端发、控制事件量、隐私）、「避坑」（按次计费、追踪与隐私合规）；SPI 规范页「能力提供方的统一外形」「业务包」「SPI 调用规范」（外部调用不放事务内）。
- **改动范围**：
  - 新契约模块 `spi/shop-spi-analytics`（包 `com.yuanyuan.spi.analytics`，只依赖 `shop-spi-base`，见待定 K2-1）；`spi/shop-spi-tck` 增加 `com.yuanyuan.spi.analytics.tck.AnalyticsSinkProviderTck`。
  - 新接入包 `plugins/shop-plugin-analytics-posthog`（包 `com.yuanyuan.plugin.analytics.posthog`；HTTP 用 JDK `java.net.http.HttpClient`，JSON 用包私有依赖，不进平台 classpath）；`plugins/pom.xml` `<modules>`。
  - 本地桩：`deploy/docker/posthog-mock/`（与现有 easypost-mock、paypal-mock 同样的形态，接受 `/batch/` 并把收到的事件存内存、`GET /_received` 返回）；`compose.yaml` 增加 `posthog-mock` 服务（`profile app`）。
  - `modules/analytics`：`application/ServerEventForwarder`、`application/FunnelEventListener`、`api/ServerEventApi`；迁移 `V202612229310__analytics__event_outbox.sql`（`ana_event_outbox`）、`V202612229311__config__analytics_posthog_flags.sql`。
  - `web/web-buyer`：结算、搜索控制器在成功或失败处调用 `ServerEventApi.record`（`trade` 结算确认接口、`catalog` 搜索接口）。
  - `frontend/buyer-web`：`src/lib/analytics.ts` 增加 PostHog 浏览事件（`session_started`、`product_viewed`、`out_of_stock_viewed`）；新组件 `src/components/consent/posthog-loader.tsx`；事件字典 `docs/analytics/events.md`。
  - 契约测试 `modules/analytics/src/test/java/com/yuanyuan/analytics/domain/FunnelEventContractTest.java`；集成测试 `app/src/test/java/com/yuanyuan/AnalyticsFunnelIntegrationTest.java`。
- **步骤**：
  1. 契约：`@SpiContract(capability = "analytics", version = "1.0") interface AnalyticsSinkProvider extends CapabilityProvider`，方法 `CaptureOutcome capture(CallContext ctx, List<AnalyticsEvent> batch)`；`record AnalyticsEvent(String eventId, String name, String distinctId, Instant occurredAt, Map<String, String> properties)`；`sealed interface CaptureOutcome permits Accepted, Rejected(List<String> eventIds, String reason)`；错误用 `SpiException.Kind`（RATE_LIMITED、QUOTA_EXHAUSTED、RETRYABLE、AUTH_FAILED）。能力枚举 `AnalyticsCapability { BATCH_CAPTURE, IDENTIFY }`。
  2. 事件名与属性以引用页表格为准，`domain/FunnelEvents` 用常量与属性白名单定义：`session_started`（landing_type、utm_*、source_class、is_returning）、`product_viewed`（product_id、category_id、price、in_stock、fulfillment_type）、`cart_item_added`（offer_id、product_id、quantity、cart_amount）、`checkout_started`（item_count、amount、logged_in）、`shipping_info_added`（state、freight、tax）、`order_submitted`（payment_method、amount、discount）、`order_paid`（order_no、pay_amount、attributed_source）、`order_shipped` / `order_delivered`（hours_since_paid）、`checkout_error`（error_code）、`payment_failed`（error_code）、`search_no_result`（term_hash）、`out_of_stock_viewed`（product_id）。属性值只允许数字、枚举、内部 id、州；`search_no_result` 只送词的哈希（搜索词可能含个人信息）。
  3. 服务端事件来源（不改交易链路，见待定 K2-2）：`FunnelEventListener` 订阅现有事件并转换——`events.trade.CartItemAdded` → `cart_item_added`；`OrderCreated` → `order_submitted`；`OrderPaid` → `order_paid`（`attributed_source` 取 K1 的 LAST_NON_DIRECT 结果，没有时为 `unknown`）；`events.payment.PayFailed` → `payment_failed`；`events.fulfillment.OrderShipped` / `OrderDelivered` → `order_shipped` / `order_delivered`。没有领域事件的 `checkout_started`、`shipping_info_added`、`checkout_error`、`search_no_result` 由 `web-buyer` 在接口成功或失败后调用 `ServerEventApi.record(name, anonId, userId, properties)`。
  4. 发件箱：所有服务端事件先写 `ana_event_outbox`（`event_id` 唯一、`name`、`distinct_id`、`properties JSON`、`occurred_at`、`status` PENDING / SENT / DROPPED、`attempts`、`next_attempt_at`）；监听器与 `ServerEventApi` 只写本表、不调外部。`distinct_id` 取 userId（`u_<id>`）或 anonId；匿名与用户关联在登录合并时发一条 `$identify`（IDENTIFY 能力有才发）。
  5. 转发任务 `analytics.event-forward`（worker，每分钟，`@SchedulerLock`）：开关 `analytics.posthog` 打开时取 PENDING 每批 ≤ 500 条，经 `SpiInvoker.provider(AnalyticsSinkProvider.class, BizContext.of(根身份 2c))` 发送（运行时负责超时与熔断）；`Accepted` 置 SENT；`RATE_LIMITED` / `RETRYABLE` 指数退避（上限 1 小时）；连续 24 小时失败置 DROPPED 并告警；`QUOTA_EXHAUSTED` 暂停到下个整点。发件箱 SENT 行保留 7 天后清理。
  6. 同意：转发前再查 `TrackingConsent`；对 PostHog（第三方）一律按「已同意分析」才发（与 GA4 同口径，`ConsentStatus.GRANTED`），未同意的事件置 DROPPED，不发送。
  7. PII 守卫 `domain/EventPropertyGuard`：属性键不在白名单丢弃；值命中邮箱、电话、街道地址形态丢弃整条属性并计数指标 `shop.analytics.pii_dropped`；事件名不在白名单拒收。
  8. 接入包：读 `CallContext.credentials()` 取 PostHog 项目 key，`settings()` 取 `host`（缺省 `https://us.i.posthog.com`，本地 `http://posthog-mock:8080`）；`POST {host}/batch/`；清单 `plugin.type=connector`、`plugin.critical=false`；`shop.biz.identities.2c.capabilities.analytics.provider = posthog`；连接名 `posthog-main`，凭证引用 `secret:<env>/posthog/project-key`。TCK 继承 `AnalyticsSinkProviderTck`（描述与能力一致、批量上限、429 映射为 RATE_LIMITED、5xx 映射为 RETRYABLE）。
  9. 前端：`posthog-loader.tsx` 与 `analytics-loader.tsx` 同样的加载条件（已同意分析、不在结算与支付路由、不在私有令牌路由）；用 PostHog 浏览器 SDK 的 npm 包放在 buyer-web（前端依赖，不涉及平台 classpath），关闭自动采集（`autocapture: false`、`capture_pageview: false`），只发上面三个浏览事件；`distinct_id` 用 `yy_aid`（经 `/api/buyer/v1/analytics/aid` 取，HttpOnly Cookie 前端读不到）；会话回放默认关闭（开关 `analytics.posthog.replay`）。
  10. 开关（均 0）：`analytics.posthog`（服务端转发）、`analytics.posthog.browser`（前端加载，经现有公共配置接口下发）、`analytics.posthog.replay`。
- **验收**：
  - `FunnelEventContractTest`：每个事件名与属性键集合等于引流页表格（表格抄成测试里的期望常量）；`order_paid` 的属性里无 `email`、`name`、`phone`、`address*`、`zip`（五位）键；把含邮箱的字符串塞进属性后被 `EventPropertyGuard` 丢弃。
  - `AnalyticsFunnelIntegrationTest`（`posthog-mock` 用 WireMock 替身）：
    - `paidOrderEventsReachSink`：已同意分析的访客加购、结算、下单、支付 → 桩收到 `cart_item_added`、`checkout_started`、`order_submitted`、`order_paid`，`order_paid.attributed_source` 与 K1 归因一致；所有事件的 JSON 里断言不出现测试买家的邮箱、姓名、电话、街道字符串。
    - `sinkDownDoesNotAffectCheckout`：桩返回 503 / 超时 → 下单与支付接口全部成功、耗时不受影响，`ana_event_outbox` 行为 PENDING 且 `attempts` 递增；桩恢复后下一轮转发置 SENT。
    - `noConsentNoThirdParty`：未同意分析的访客下单 → 桩收不到任何事件，发件箱行 DROPPED。
  - `plugins/shop-plugin-analytics-posthog` 的 `PosthogSinkProviderTckTest` 通过；`./mvnw -B -pl plugins/shop-plugin-analytics-posthog -am verify` 通过；`./mvnw -B -pl app dependency:tree | grep -i posthog` 无结果（平台 classpath 不含该包）。
  - 前端：`posthog-loader.test.tsx`：未同意、结算页、支付页都不加载；`npm run test -w buyer-web`、类型检查通过。
  - 待 PostHog 项目到位后复演：dev 配真实项目 key，打开 `analytics.posthog`，走一遍全链路演示，在 PostHog 漏斗里看到 8 步；复演前本卡记「对桩通过」。生产打开还要等律师确认隐私政策披露（主计划「需要你处理的事项」）。
- **不做**：漏斗看板拉取（K3）；A/B 实验；把事件发给广告平台；改 GA4 现有实现。
- **并行与冲突**：与 K3、K4、S3、N2 并行。`plugins/pom.xml` 与 S4、N1 都追加；`frontend/buyer-web/src/lib/analytics.ts` 只本卡改（K3 改支付成功页组件，不碰此文件）；`spi/pom.xml`（如 R 泳道建了聚合）与 S2、N1 追加。
- **待定**：
  - **K2-1 分析服务的契约模块。** SPI 规范页的一期能力清单里没有「分析」，主计划只写了接入包名。推荐新增 `shop-spi-analytics`（提供方，一个端口），并在 SPI 规范页能力清单补一行；备选是把 PostHog 当消息类渠道塞进 `shop-spi-messaging`，语义不符，不推荐。
  - **K2-2 结算开始、填写地址两步没有领域事件。** 引流页写「加购之后的事件经 Modulith 事件异步转发」。现有 `events.trade` 只有 `CartItemAdded`（且游客购物车不发、5 分钟节流）、`OrderCreated`、`OrderPaid`。方案 A：在 trade 新增 `CheckoutStarted`、`ShippingInfoAdded` 事件（改交易模块，属「改动现有链路」）；方案 B：由 web-buyer 在接口返回后调 `ServerEventApi.record` 写分析模块自己的发件箱（同样是服务端发、不受拦截插件影响）。推荐 B，不碰交易事务；游客加购也用 B 补发。
  - **K2-3 GA4 与 PostHog 并存。** 买家站已有 GA4（`frontend/buyer-web/src/lib/analytics.ts`、`analytics-loader.tsx`，用户决定 #5）。推荐两者并存一段时间、口径各自独立；是否下线 GA4 由你在上线后决定。

### K3 支付后问卷与流量分析报表（已完成，PR #90）

- **目标**：买家支付成功后可选答「你从哪里知道我们」；运营在后台按渠道、活动、帖子看点击、访问、订单、销售额与漏斗。
- **前置**：K1。（漏斗部分依赖 K2 的数据；K2 未合并时漏斗卡片显示「未接入」。）
- **规格**：引流页「来源归因」第 5 条（自报来源）与「报表」段、「交易漏斗分析」的「看板」要点；评审页 A4（流量指标统一由分析模块提供）。
- **改动范围**：
  - `modules/analytics`：`ana_order_survey`、`ana_daily_channel_stats` 表（`V202612229320__analytics__survey_daily_stats.sql`）；`api/SurveyApi`、`api/TrafficReportApi`；`application/DailyChannelStatsJob`；`V202612229321__config__analytics_report_flags.sql`。
  - 毛利：`analytics` 的 `allowedDependencies` 加 `"settlement :: api"`（读 `LedgerQueryApi.journalsByBiz`；见待定 K3-1）。
  - `web/web-buyer`：`com.yuanyuan.web.buyer.analytics.SurveyController`（`GET/POST /api/buyer/v1/orders/{orderNo}/source-survey`）。
  - `web/web-admin`：`com.yuanyuan.web.admin.analytics.TrafficReportAdminController`（`/api/admin/v1/analytics/*`）。
  - 权限：`Permissions.ANALYTICS_READ = "analytics:read"`、`ANALYTICS_LINK = "analytics:link"`（K1 定义的码在此登记进 `ALL`）；`PresetRoles` 自营运营（id 2）加两项；迁移 `V202612229322__user__analytics_permissions.sql`。
  - 买家站：支付成功页（`frontend/buyer-web/src/app/` 下支付结果路由，按现有文件放置）新组件 `src/components/survey/source-survey.tsx`；文案进 buyer-web i18n。
  - 管理后台：`frontend/admin-web/src/pages/analytics/TrafficPage.tsx`、`ShortLinksPage.tsx`；`menu.tsx` 新菜单「营销 → 流量分析」「营销 → 短链」；`router.tsx`。
  - 测试：`app/src/test/java/com/yuanyuan/AnalyticsReportIntegrationTest.java`。
- **步骤**：
  1. `ana_order_survey`：`order_no` 主键（每单只答一次）、`user_id`、`answer`（枚举：PINTEREST / INSTAGRAM / FACEBOOK / TIKTOK / GOOGLE / FRIEND / OTHER / SKIPPED）、`other_text VARCHAR(200)`（PII 守卫同 K2，命中邮箱电话即丢弃文本）、`answered_at`。
  2. `SurveyApi.answer(orderNo, userId, answer, otherText)`：只允许订单本人（经 `TradeInternalApi` 查订单买家与已支付状态）；已有行返回 `ANA_SURVEY_ANSWERED`；`SKIPPED` 也落一行，之后不再弹。`SurveyApi.pending(orderNo, userId)` 返回是否应展示。接口带 `Idempotency-Key`。
  3. 买家站组件：单选 + 「跳过」；跳过或提交后本页不再显示；支付成功页在父单下取第一个子单号答题（同一父单只问一次，见待定 K3-2）；开关 `analytics.survey` 关闭时组件不渲染。
  4. 日汇总 `analytics.daily-channel-stats`（worker，每天业务日 America/Los_Angeles 00:30 汇总前一日，当天每小时滚动重算当日）：`ana_daily_channel_stats`（`stat_date`、`source`、`medium`、`campaign`、`content`、`sessions`、`orders`、`revenue`、`margin`、`new_customers`；唯一 `(stat_date, source, medium, campaign, content)`），默认 LAST_NON_DIRECT 模型；`sessions` 取当日触点数；`new_customers` 取 `OrderPaid.isFirstPaidOrderOfAccount`（K1 在 `ana_order_anon` 增列 `first_order TINYINT`，迁移同 K1 的 9301 不可改，故放本卡 9320）。
  5. `TrafficReportApi`：`channels(from, to, model, level)`（level = SOURCE / CAMPAIGN / CONTENT）返回点击（`ana_link_click_hourly` 汇总）、访问、订单、销售额、毛利、新客；`selfReported(from, to)` 与自动归因并排；`funnel(from, to)`：K2 合并且开关 `analytics.posthog` 打开时经分析接入包查询（契约在 K2 的 `AnalyticsSinkProvider` 上加可选端口 `Optional<FunnelQueryPort> funnels()`，桩实现返回固定数据），每天拉一次缓存到 Redis。
  6. 后台页：日期范围、模型切换、层级切换、表格 + 折线；短链页列出 K1 的短链、点击数、复制链接；无 `analytics:read` 的账号菜单不可见、接口 403。
- **验收**：
  - `AnalyticsReportIntegrationTest`：
    - `surveySkippableAndOncePerOrder`：未答时 `pending = true`；`SKIPPED` 后 `pending = false`；再提交返回 `ANA_SURVEY_ANSWERED`；他人订单号返回 403 对应错误码。
    - `reportMatchesAttributionTable`：造 3 个来源 5 笔订单，跑日汇总后 `TrafficReportApi.channels` 每行的订单数与销售额等于对 `ana_order_attribution` 直接 `GROUP BY` 的结果（测试里写同一查询比对）。
    - `noPermissionGets403`：只有客服权限的账号访问 `/api/admin/v1/analytics/channels` 返回 403。
  - 前端：`source-survey.test.tsx`（可跳过、提交后隐藏、开关关闭不渲染）、`TrafficPage.test.tsx`；`npm run test -w buyer-web -w admin-web` 与类型检查通过。
  - 部署到 dev 后按「部署后验页面」：Playwright 打开支付成功页答题一次、后台流量分析页能看到该单。
- **不做**：帖子层级的曝光与互动（G4 拉平台指标后补）；每千次曝光销售额（需要 G 泳道的曝光数）；偏离基线 20% 的告警（漏斗数据稳定一个月后再定阈值）。
- **并行与冲突**：与 K2、K4、S4、S6 并行。`Permissions.java`、`PresetRoles.java`、`menu.tsx`、`router.tsx` 与 S4、S8、N2 冲突（只追加，后合并者变基）。
- **待定**：
  - **K3-1 毛利来源。** 引流页报表要「毛利（接账本）」。账本按凭证记 SELF_COGS（`PostingRules.forShipmentCost`），按订单汇总需要 `LedgerQueryApi.journalsByBiz` 逐单查，成本在发货时才有。推荐：报表毛利列只对已发货订单计算、未发货显示空；不在分析模块重算成本。
  - **K3-2 一个父单多个子单时问卷挂在哪。** 推荐按父单问一次、答案写到父单下每个子单（同一答案多行），报表按子单计数不重复。

### K4 Google Merchant Center 商品 feed

- **目标**：生成并定时刷新 Merchant Center 商品 feed，商品不可售时下一次刷新即标记缺货，链接带约定的 UTM。
- **前置**：K1（UTM 约定与 `utm_id` 规则）。
- **规格**：引流页「各平台发布能力与限制」（Google Merchant Center 行）、「来源归因」第 2 条（Merchant Center 直接用商品页链接 + UTM）、「模块与数据表」；评审页 A7（商品暂停与 feed 联动）、A11（无品牌、无 GTIN 商品的申报）；AI 自动化页「定价与营销」（商品 feed 为规则类）。
- **改动范围**（模块放置见待定 K4-1）：
  - `modules/search`：`application/MerchantFeedService`、`application/MerchantFeedListener`、`domain/MerchantFeedXml`；任务登记在 `application/SearchOpsJobs`；表 `merchant_feed_item`（迁移 `V202612229330__search__merchant_feed.sql`）；`V202612229331__config__merchant_feed_flags.sql`；`api/SearchApi` 加 `merchantFeedFile(String name)`。
  - `web/web-buyer`：`catalog/CatalogController` 增加 `GET /api/buyer/v1/catalog/feeds/{name}`（与现有 sitemap 文件出口同样的白名单读取）。
  - 网关：`deploy/docker/nginx/templates/domains.conf.template` 主站加 `location = /feeds/google-merchant.xml` 回源（与 sitemap 一样；如 C1/C2 正在改同一模板，变基）。
  - 测试：`modules/search/src/test/java/com/yuanyuan/search/domain/MerchantFeedXmlTest.java`、`app/src/test/java/com/yuanyuan/MerchantFeedIntegrationTest.java`；校验用 XSD/规则文件 `modules/search/src/test/resources/merchant-feed/`。
- **步骤**：
  1. 复用 sitemap 的做法（`SitemapListener`、`SitemapService`、`sitemap_entry`、写对象存储、白名单读取，见 `modules/search/CLAUDE.md`）：`merchant_feed_item`（`offer_id` 主键、`product_id`、`availability`、`content_hash`、`excluded_reason`、`updated_at`）由 `MerchantFeedListener` 增量维护，订阅 `events.product.OfferChanged`、`events.product.PriceChanged`、`events.inventory.StockChanged`（消费者 `search.merchant-feed`）。
  2. 生成：任务 `search.merchant-feed-generate`（worker，每 6 小时，sys_config `search.merchant-feed.cron`）与 `search.merchant-feed-reconcile`（每日全量校正）；写对象存储 `feeds/google-merchant.xml`（RSS 2.0 + `g:` 命名空间）。字段：`g:id`（offerId）、`title`、`description`、`link`、`g:image_link`、`g:availability`（in_stock / out_of_stock）、`g:price`（`Money` 格式化为 `12.34 USD`）、`g:brand`、`g:gtin` 或 `g:identifier_exists`、`g:condition`（`ItemCondition`）、`g:google_product_category`（可空）、`g:shipping`（US，按运费模板最低标准运费，取不到不输出）。
  3. 链接：`{PUBLIC_BUYER_URL}/p/{familySlug}-{familyId}?v={productId}&utm_source=google_shopping&utm_medium=feed&utm_campaign=gmc_free_listings`（与 `frontend/buyer-web/src/lib/product-route.ts` 的商品路由一致：路径是款，`v` 是规格即产品 id；不用短链；platform-spi #441、#448 更正）。
  4. 无标识商品（评审页 A11）：无 GTIN 且品牌为空时输出 `g:identifier_exists = no`、`g:brand` 填 sys_config `search.merchant-feed.store-brand`（缺省 `vsmall`）；有 GTIN 时校验位数与校验位，不合法当作无 GTIN。
  5. 排除规则：服务类、虚拟券、凭证类 offer 不进 feed；禁售类目、年龄限制类商品不进 feed（读商品现有合规属性 `Compliance` / `RestrictedType`）；`excluded_reason` 记原因供后台排查。
  6. 不可售联动（评审页 A7）：offer 下架、`OfferStatus` 非在售、或 `StockChanged` 变为无货 → `availability = out_of_stock`；下架超过 30 天从文件移除。
  7. 开关 `search.merchant-feed`（0）；关闭时任务跳过、出口返回 404。
- **验收**：
  - `MerchantFeedXmlTest`：生成的文件通过本地规则校验（必填字段齐全、价格格式、`identifier_exists` 与 GTIN 互斥、链接含 `utm_source=google_shopping&utm_medium=feed`）；无品牌无 GTIN 的商品输出 `identifier_exists = no` 且品牌为店铺品牌。
  - `MerchantFeedIntegrationTest`：上架两个商品生成一次 feed → 两条 `in_stock`；把其中一个下架（经 `OfferSellerApi`）→ 下一次生成该条为 `out_of_stock`；服务券商品不出现在文件中；`GET /api/buyer/v1/catalog/feeds/google-merchant.xml` 返回同一内容。
  - 待 Google Merchant Center 账号到位后复演：在 Merchant Center 后台用「定期抓取」指向 dev/staging 的 feed 地址，记录诊断页的错误与警告数，修正后写入 `docs/handoff.md`。复演前本卡记「本地校验通过」。
- **不做**：Content API 推送（文件抓取足够）；Pinterest 商品目录（G3）；按地区多 feed；排期帖暂停（G4）。
- **并行与冲突**：与 K2、K3、S、N 泳道并行。网关模板与 C1、C2 冲突（若二者未合并，本卡最后合并）。
- **待定**：
  - **K4-1 feed 放在哪个模块。** 引流页把 feed 生成放在 `shop-growth`（G2 才建）；主计划把 K4 排在分析泳道。现有 sitemap 已在 search 模块完成「订阅商品与库存事件 → 增量表 → 定时生成 → 对象存储 → 买家站回源」整条链路，feed 是同一形态。推荐放 search 模块，G 泳道以后把 feed 作为一个发布渠道时只调用 `SearchApi.merchantFeedFile`；需要在引流页「模块与数据表」改一行。

---

## 泳道 S：供应链

### S1 供应商虚拟仓（已完成，PR #61）

- **目标**：库存模块支持仓类型 SUPPLIER：该仓的可售数由外部同步写入、不记库存价值，下单、选仓、运费、时效按现有逻辑走，订单业务身份为 `dropship.self.vsmall.2c`。
- **前置**：A3（`BizIdentityApi.resolve` 已在下单处调用、`trade_order.biz_code` 已存在）。
- **规格**：评审页 B5（供应商虚拟仓）、B6（虚拟仓不记库存价值）、B7（税的发货地址用虚拟仓地址）；供应链页「业务模式与关键决策」（库存行：可售 = min(实库 − 安全水位, 上限)）、「核心流程 2. 库存与成本同步」；SPI 规范页「业务身份规范 → 识别」。
- **改动范围**：
  - `modules/inventory`：`domain/WarehouseType`（新增枚举 SELF_OPERATED / THIRD_PARTY / SELLER_SITE / SUPPLIER；库与契约仍为字符串，同 `WarehouseStatus` 的做法）；`domain/StockBizType` 加 `SUPPLIER_SYNC`；`application/WarehouseAdminService`、`application/StockManageService`、`application/StockValuation`、`application/StockQueryService`；`infrastructure/StockMapper.onHand`；`api/StockApi.WarehouseBrief`（加组件 `String type`）、`api/StockManageApi`（新方法 `syncSupplierAvailable`）、`api/InventoryError`。
  - 迁移：`V202612229201__inventory__supplier_warehouse.sql`（实际 V202612229303，见 platform-spi #300）（`stock` 加列 `ext_available DECIMAL(18,3) NULL`、`ext_synced_at DATETIME(3) NULL`；`warehouse.type` 列注释补 SUPPLIER）；`V202612229202__config__supplier_warehouse_flags.sql`（实际 V202612229304）。
  - `modules/trade`：`application/checkout/OrderPlacementService` 把 `sourceAndLock` 返回的 `WarehouseBrief.type` 作为 `shipNodeType` 传给 `BizIdentityApi.resolve`（A3 写的调用处）。
  - `frontend/admin-web/src/pages/warehouse/WarehousesPage.tsx`：类型下拉加「供应商虚拟仓」。
  - `modules/inventory/CLAUDE.md`；集成测试 `app/src/test/java/com/yuanyuan/SupplierWarehouseIntegrationTest.java`。
- **步骤**：
  1. 建仓：`WarehouseAdminApi.createWarehouse` 接受 `type = SUPPLIER`，要求 `operatorType = PLATFORM`（配送方仍为平台，评审页 B5）、不能设为默认仓（默认仓用于 `OfferChanged` 建 0 库存行，虚拟仓只能经同步建行）、`priority` 缺省 500（选仓规则链平手时排在自营仓之后）；开关 `inventory.supplier-warehouse` 关闭时返回 `INV_SUPPLIER_WAREHOUSE_DISABLED`。
  2. 同步写入：`StockManageApi.syncSupplierAvailable(SyncSupplierStockCommand)`，入参 `(sellerId, warehouseId, offerId, productId, BigDecimal reported, BigDecimal cap, Instant observedAt, String requestId)`；只允许 SUPPLIER 仓（否则 `INV_NOT_SUPPLIER_WAREHOUSE`）。规则：目标可售 `target = max(0, min(reported − safety, cap))`，`safety` 取行上 `safety_stock`；新 `available = max(0, target − locked − committed)`；`observedAt` 早于行上 `ext_synced_at` 的旧报文忽略；无行先建行（同 `StockLedger` 的建行路径）；数量变化经 `StockLedger`（唯一数量变更路径）写 `stock_log` 业务类型 `SUPPLIER_SYNC`、`biz_no = requestId`，照常维护 `in_stock` 并发 `StockChanged` / `StockLow`。调用方是 S3（见待定 S1-1）。
  3. 禁止人工改数：`submitAdjustment` 对 SUPPLIER 仓的 INBOUND / STOCKTAKE / DAMAGE 一律拒绝 `INV_SUPPLIER_WAREHOUSE_MANUAL`；`setSafetyStock` 允许（即安全水位，默认值见步骤 6）。
  4. 不记库存价值（评审页 B6）：`StockMapper.onHand(offerId)` 排除 SUPPLIER 仓（同模块表内 join `warehouse`，允许）；`StockValuation` 对 SUPPLIER 仓的行不发 `StockValueChanged`；出库 SHIP 流水 `unit_cost` 为空（`StockApi.shippedCosts` 返回该行成本为空，结算不出 COGS 凭证，S7 补）；`InventoryTodoCounts` 的 STOCK_COST_MISSING 不统计 SUPPLIER 仓。
  5. 退货：`restore` 的目标仓为 SUPPLIER 仓时拒绝 `INV_SUPPLIER_WAREHOUSE_RESTORE`（直发退货回平台自己的退货地址，供应链页「退货」行；售后选退货入仓时目标仓应是平台仓，见待定 S1-3）。
  6. 安全水位默认值：sys_config `inventory.supplier.safety-default = 5`（件）与 `inventory.supplier.safety-ratio = 0.10`，同步时行上 `safety_stock` 为 0 则取 `max(5, reported × 10%)`（供应链页「库存」行）。
  7. 识别业务身份：`WarehouseBrief` 加 `type`（保留旧签名构造器，旧调用 `type = null`）；下单处把 `type` 传给 `BizIdentityApi.resolve(sellerId, fulfillmentType, shipNodeType)`。拆单规则 `SplitPlanner` 已按 WAREHOUSE 维度拆子单（`modules/trade/.../domain/SplitPlanner.java`），所以一个子单只有一个仓，`SUPPLIER` 仓的子单即为 `dropship.self.vsmall.2c`。
  8. 选仓、运费、时效：不改代码，靠数据——虚拟仓配置服务区域（`warehouse_service_area`）、截单时间、`handling_days`、运费模板（履约 `freight_template` 按仓配置）；税请求的发货地址取 `WarehouseBrief.postalCode/state`（评审页 B7 自然满足）。在测试里用数据证明。
  9. 开关（0）：`inventory.supplier-warehouse`。
- **验收**：
  - `SupplierWarehouseIntegrationTest`（开关打开）：
    - `offerOnlyInSupplierWarehouseCanBeOrdered`：建 SUPPLIER 仓并 `syncSupplierAvailable(reported = 20)`，商品只在该仓有货 → 结算可下单、支付成功；`trade_order.biz_code = 'dropship.self.vsmall.2c'`；同一购物车里另一件自营仓商品拆成另一个子单，`biz_code = 'self.vsmall.2c'`。
    - `supplierWarehouseHasNoStockValue`：同步、锁定、扣减、出库全过程不产生 `StockValueChanged`（用事件发布登记表断言），`offer_cost` 无该 offer 的行，`shippedCosts` 的成本为空。
    - `syncRespectsLockedAndSafety`：`reported = 10`、安全水位 5、已锁 2 → `available = 3`；旧 `observedAt` 的同步被忽略；`reported` 降为 0 时 `StockChanged` 变为无货。
    - `manualAdjustmentRejected`：对虚拟仓提交 INBOUND 返回 `INV_SUPPLIER_WAREHOUSE_MANUAL`。
  - 单测：`StockLevels` / 新增 `SupplierAvailabilityTest`（目标可售公式表格）。
  - 现有测试不改断言：`./mvnw -B -pl modules/inventory -am verify`；dev 上超卖演示 `scripts/demo/e2e/oversell.py` 与全链路 `gap_flows.py` 结果与改动前一致。
- **不做**：供应商库存的拉取与推送（S3）；采购单与直发履约（S3、S6）；成本结转（S7）；前台展示不同的预计送达时间（供应链页待确认项，产品未定）。
- **并行与冲突**：与 K1、S2、N1 并行。`StockApi.java` 只本卡改（S6 只读新字段）。trade 改动只一处，与 K1 的 trade 改动不同方法，后合并者变基。
- **待定**：
  - **S1-1 谁来写虚拟仓的可售数。** 供应链页写「供应链发 `SupplierStockChanged` → 库存模块刷新」，但 `modules/inventory/CLAUDE.md`「禁止事项」写「不监听交易、售后事件改数量；数量只经本模块 api 变更」。方案 A：库存订阅 `SupplierStockChanged` 改数（需要改这条约定）；方案 B：库存提供 `StockManageApi.syncSupplierAvailable`，供应链（S3）在处理库存变化时同步调用（`supply → inventory :: api`），`SupplierStockChanged` 仍照发给其他订阅方。推荐 B：守住现有约定，S1 可在 S3 之前独立验收；需要在供应链页「方向」表改一行。
  - **S1-2 A3 解析器的 `shipNodeType` 取值。** A3 卡写「发货节点类型为供应商仓时为 dropship」，但没写交易从哪里拿仓类型。本卡定为 `WarehouseBrief.type`；若 A3 已用别的来源，以 A3 为准并在此说明。
  - **S1-3 直发订单的退货入仓目标。** 售后退货入仓用原发货仓作为目标仓时会命中虚拟仓。推荐售后在目标仓是 SUPPLIER 时改用卖家默认仓（`is_default = 1`）；这一处改动在 aftersale，超出本卡范围，交总控决定放进 S6 还是单独一张小卡。**决定（2026-11-18）：并入 S6。**

### S2 货源契约与 TCK（已完成，PR #72）

- **目标**：提供与供应商无关的货源契约 `shop-spi-supply` 与契约测试套件，任何接入包实现端口并通过 TCK 即可接入。
- **前置**：R5（`spi/shop-spi-tck` 模块、包依赖门禁）；间接依赖 A1（`shop-spi-base`）。
- **规格**：供应链页「供应商 SPI 设计」（端口表、入口与能力声明、调用上下文、下单可续传协议、支付索赔与事件、错误分类驱动重试、注册与装配）、「通用性验证」、「非功能要求 → 测试」（TCK 覆盖项）；SPI 规范页「SPI 定义规范」「版本与兼容」。
- **改动范围**：新模块 `spi/shop-spi-supply`（artifactId `shop-spi-supply`，包 `com.yuanyuan.spi.supply`，只依赖 `shop-spi-base`，Maven Enforcer 禁止其他依赖）；`spi/shop-spi-tck` 增加包 `com.yuanyuan.spi.supply.tck`；`spi` 聚合 POM 或根 `pom.xml` 的 `<modules>`；`spi/shop-spi-supply/CLAUDE.md`。测试实现 `spi/shop-spi-tck/src/test/java/com/yuanyuan/spi/supply/tck/InMemorySupplierProvider.java`。
- **步骤**：
  1. 入口：`@SpiContract(capability = "supply", version = "1.0") public interface SupplierProvider extends CapabilityProvider`，方法与供应链页代码一致：`SupplyProfile profile()`、`OrderPort orders()`（必须）、`Optional<CatalogPort> catalog()`、`inventory()`、`quotes()`、`payment()`、`tracking()`、`claims()`、`webhooks()`（缺省 `Optional.empty()`）。
  2. 记录与枚举：`SupplyProfile`（capabilities、fulfillmentModes、paymentModes、pushTopics、webhookAckDeadline）；`SupplierCapability`（16 个值，按页面原样）；`FulfillmentMode`（DROPSHIP_TO_CONSUMER、SHIP_TO_WAREHOUSE）；`PaymentMode`（PREPAID_WALLET、PAY_PER_ORDER、CREDIT_TERMS、OFFLINE）；`EventTopic`（PRODUCT、VARIANT、STOCK、ORDER、LOGISTIC、DISPUTE、WALLET）；`SupplierOrderStatus`（SUBMITTING、AWAITING_PAYMENT、ACCEPTED、IN_FULFILLMENT、PARTIALLY_SHIPPED、SHIPPED、DELIVERED、CANCELLED、REJECTED）；`RejectReasonCode`（OUT_OF_STOCK、ADDRESS_UNREACHABLE、PRICE_CHANGED、PRODUCT_DELISTED、OTHER）。
  3. 端口（签名按页面）：`CatalogPort`（categories、search、getProduct）、`InventoryPort.queryStock`、`QuotePort.quoteShipping`、`OrderPort`（submit、get、getBatch、findByExternalRef、默认抛 `SpiException.unsupported` 的 cancel 与 updateAddress）、`PaymentPort`（pay、balance）、`TrackingPort.track`、`ClaimPort`（claimOptions、createClaim、getClaim、cancelClaim、reply）、`WebhookPort`（verify、parse、register、ackBody）。
  4. 标准模型（record，只用 JDK 类型与 `shop-spi-base` 值对象 `Money`、`Quantity`）：`PurchaseOrderRequest`、`PurchaseLine`、`ShipTo`（姓名、电话、地址行、城市、州、邮编、国家；`toString()` 掩码）、`AdapterState`（不透明 JSON 字符串，构造时校验 ≤ 4 KB）、`SubmitOutcome`（密封：InProgress、AwaitingPayment、Accepted、NeedsAction、Rejected）、`SupplierOrderRef`、`SupplierOrderView`（含 `rawStatus`）、`CostBreakdown`、`CancelOutcome`、`AddressOutcome`、`PaymentOutcome`、`WalletBalance`、`ClaimRequest`（`claimNo` 幂等键）、`ClaimView`、`RawWebhook`、`VerifiedMessage`、`SupplierEvent`（密封，11 种，`dedupKey()`、`occurredAt()`）、`SourceProduct`、`SourceVariant`、`StockLevel`、`ShippingQuote`、`TrackingView`。供应商专属字段一律放 `Map<String, String> attributes`。
  5. 加载校验工具 `SupplyProfileValidator`（纯 JDK，运行时与 TCK 共用）：声明了 `CATALOG_SEARCH` 必须 `catalog().isPresent()`，`STOCK_QUERY` ↔ `inventory()`，`FREIGHT_QUOTE` ↔ `quotes()`，`CLAIM_*` ↔ `claims()`，`WALLET_BALANCE` ↔ `payment()`，`pushTopics` 非空 ↔ `webhooks()`；不一致抛 `SpiException`（`Kind.INVALID_REQUEST`，消息写出缺哪个端口）。
  6. TCK（`com.yuanyuan.spi.supply.tck.SupplierProviderTck`，JUnit 5 抽象类，子类提供 `provider()` 与 `CallContext`）：描述与能力一致；同一 `purchaseOrderNo` 重复 `submit` 只产生一个供应商订单（幂等）；`InProgress` 带回 `AdapterState` 后能续传到终态；`submit` 抛 `UNKNOWN_OUTCOME` 后 `findByExternalRef` 能查到或确定没有；未声明能力的可选方法抛 `UNSUPPORTED`；`SupplierEvent.dedupKey` 对同一报文稳定；`AdapterState` 超 4 KB 被拒；错误分类映射（子类提供「如何让实现返回 429 / 5xx / 鉴权失败」的钩子，不支持的钩子用 `Assumptions` 跳过并在报告里列出）。
  7. 版本：契约 1.0；在 `CLAUDE.md` 写明只加不删的兼容规则（新方法带默认实现、新能力加枚举值）。
- **验收**：
  - `./mvnw -B -pl spi/shop-spi-supply,spi/shop-spi-tck -am verify` 通过；`./mvnw -B -pl spi/shop-spi-supply dependency:tree` 只有 `shop-spi-base`（及其依赖的 `shop-common-core`）。
  - `InMemorySupplierProviderTckTest extends SupplierProviderTck` 全部通过（内存实现覆盖 OrderPort、InventoryPort、WebhookPort）。
  - `SupplyProfileValidatorTest`：声明 `CLAIM_REFUND` 不提供 `claims()` 时报错并点名端口。
  - R5 的门禁对契约模块生效：故意加一个 Spring 依赖的夹具构建失败（复用 R5 的夹具方式）。
- **不做**：运行时装配（R1）；供应链核心逻辑（S3）；CJ 的映射（S5）。
- **并行与冲突**：与 K1、S1、N1 并行；与 K2、N1 都改 `spi` 聚合 POM 与 `shop-spi-tck`（不同包，只追加）。

### S3 供应链核心（已完成，PR #86、#88）

- **目标**：新模块 `shop-supply` 管理供应商与连接、货源商品与绑定（键 `offer_id`）、采购单状态机、路由、Webhook 收件箱、对账与异常工单，对外只经 api 与事件。
- **前置**：S2；S1（调用 `StockManageApi.syncSupplierAvailable`）。
- **规格**：供应链页「架构与模块划分」（方向表）、「领域模型与数据表」、「核心流程」1–7（本卡做 2 库存与成本同步、3 采购下单、4 发货与追踪的核心侧、7 对账）、「非功能要求」（限流、可靠性、安全、监控）；评审页 B1（不新增释放事件）、B2（Webhook 路径）、B9（承运商映射表）；SPI 规范页「SPI 调用规范」（选中的提供方落单据、外部调用不在事务内）。
- **改动范围**：
  - 新模块 `modules/supply`（artifactId `supply`，包 `com.yuanyuan.supply`，Modulith id `supply`，`allowedDependencies = {"config :: api", "inventory :: api", "aftersale :: api"}`；不依赖 fulfillment，见待定 S3-1）；根 `pom.xml`、`app/pom.xml`、`ArchitectureRules.MODULE_PACKAGES` 加 `supply`；`modules/supply/CLAUDE.md`。
  - 迁移：`V202612229210__supply__core.sql`（下列全部 `supply_*` 表）、`V202612229211__config__supply_flags.sql`；`db/table-owners.yml` 新增 `supply:` 段。
  - 事件：`events/src/main/java/com/yuanyuan/events/supply/`（`package-info.java` 与下列事件）。
  - `web/web-hook`：新包 `com.yuanyuan.web.hook.supply.SupplyWebhookController`（`POST /webhooks/supply/{providerCode}/{connectionId}`），`web-hook/package-info.java` 的 `allowedDependencies` 加 `"supply :: api"`。
  - 测试：`modules/supply/src/test/java/com/yuanyuan/supply/domain/PurchaseOrderStateMachineTest.java`、`app/src/test/java/com/yuanyuan/SupplyCoreIntegrationTest.java`（用 S2 的内存提供方作为测试包装进运行时）。
- **步骤**：
  1. 表（按供应链页「领域模型与数据表」，均带 `supplier_id`、审计列、`version`）：`supply_supplier`、`supply_connection`、`supply_source_product`、`supply_source_variant`、`supply_cost_history`、`supply_source_stock`、`supply_sku_binding`（唯一 `(offer_id, supplier_id, source_variant_id)`，`warehouse_id` = 虚拟仓）、`supply_purchase_order`（`po_no` 唯一；另加 `delivery_no` 唯一、`order_no`、`fulfillment_no`、`provider_code`、`connection_id`、`biz_code`、`ship_to_enc VARBINARY`（加密，同履约收件信息的加密方式，经 common 的数据密钥）、`address_version`、`status`、`expected_total`、`max_acceptable_total`、`actual_total`、`currency`、`adapter_state JSON`、`attempt`、`next_attempt_at`、`submitted_at`、`promised_ship_by`）、`supply_purchase_order_line`、`supply_supplier_order`、`supply_shipment`、`supply_claim`（S9 才用，本卡只建表）、`supply_wallet_txn`、`supply_inbox`（`dedup_key` 唯一）、`supply_sync_cursor`、`supply_exception`、`supply_category_mapping`、`supply_carrier_mapping`、`supply_cancel_request`（`request_no` 唯一、`po_no`、`delivery_no`、`lines JSON`、`status` PENDING / SUCCEEDED / FAILED，S6 用）。
  2. `api` 包（对外接口，全部幂等）：
     - `SupplierAdminApi`：供应商与连接的增改查、启停（连接凭证只存引用 `credential_ref`、`webhook_secret_ref`）。
     - `SourceCatalogApi`：`search`（经 `CatalogPort`，结果缓存 24 小时）、`importProduct`、`listCandidates`、`approve` / `reject`（`curation_status`）。
     - `BindingApi.bind(BindCommand)`（offerId、supplierId、sourceVariantId、packQty、priority、warehouseId；只由本模块写 `supply_sku_binding`，评审页 A3）、`unbind`、`listByOffer`。
     - `PurchaseOrderApi`（S6 的履约调用方）：`createForDelivery(CreatePurchaseOrderCommand)`（`deliveryNo` 为幂等键；入参 deliveryNo、fulfillmentNo、orderNo、bizCode、warehouseId、lines（itemId、offerId、quantity）、`ShipToDto`、addressVersion、promisedShipBy）→ `PurchaseOrderView`；`requestCancel(CancelCommand)`（requestNo、deliveryNo、lines）→ `CancelDecision`（VOIDED 同步作废 / PENDING 异步 / NOT_FOUND）；`updateShipTo(UpdateShipToCommand)`（changeNo、deliveryNo、新地址、新版本）→ `AddressDecision`（UPDATED / REJECTED_SUBMITTED / VERSION_MISMATCH）；`get(poNo)`、`listByOrder(orderNo)`。
     - `SupplyExceptionApi`：工单列表、认领、处理（重试、换源、关闭）。
     - `SupplyHealthApi`：各连接健康与最近错误、各主题最近收到时间。
  3. 采购单状态机 `domain/PurchaseOrderStatus` 与 `domain/PurchaseOrderTransitions`（纯函数，条件更新 `WHERE status = ? AND version = ?`）。按状态图 `docs/design/images/supply-po-state-machine.jsx` 的 12 条边：PENDING→SUBMITTING（提交）、SUBMITTING→AWAITING_PAYMENT、AWAITING_PAYMENT→ACCEPTED（已付）、ACCEPTED→IN_FULFILLMENT（仓库开始处理）、IN_FULFILLMENT→SHIPPED（可部分发货）、SHIPPED→DELIVERED、PENDING→CANCELLED（作废）、SUBMITTING→NEEDS_ACTION（拦截）、NEEDS_ACTION→SUBMITTING（继续）、NEEDS_ACTION→CANCELLED（删除）、AWAITING_PAYMENT→AWAITING_FUNDS（余额不足）、AWAITING_FUNDS→AWAITING_PAYMENT（充值后重试）。图外补充 5 条（见待定 S3-2）：SUBMITTING→ACCEPTED（提供方无 `PaymentPort` 或已自动付款，人工供应商走这条）、SUBMITTING→REJECTED、AWAITING_PAYMENT→CANCELLED（未付款时取消）、ACCEPTED→CANCELLED 与 IN_FULFILLMENT→CANCELLED（有取消能力或人工拦截成功）。其他迁移一律拒绝。
  4. 提交循环 `application/PurchaseOrderSubmitter`（worker 任务 `supply.po-submit`，每 30 秒扫 `next_attempt_at <= now`，ShedLock）：事务外经 `SpiInvoker.provider(SupplierProvider.class, biz).byCode(po.providerCode)` 调 `orders().submit(ctx, req, state)`；结果开新事务写回：`AdapterState` 每次原样落库；`InProgress` 置 `next_attempt_at = now + retryAfter`；`AwaitingPayment` → 付款（`PaymentPort.pay`，前置校验应付 ≤ `max_acceptable_total`，否则开工单 PRICE_ABOVE_MAX）；`Accepted` → ACCEPTED，写 `supply_supplier_order`，发 `PurchaseOrderAccepted` 与 `SupplierCostIncurred`；`NeedsAction` → NEEDS_ACTION + 工单；`Rejected` → 按 `RejectReasonCode` 换下一个绑定货源（按 priority，生成新采购单号 `po_no-2`，原单 REJECTED），没有可换的发 `PurchaseOrderFailed(reasonCode)`。错误按 `SpiException.Kind`：RETRYABLE 指数退避（上限 1 小时）；RATE_LIMITED 按 retryAfter；QUOTA_EXHAUSTED 只暂停批量同步，提交类不受影响；AUTH_FAILED 连接置异常 + 告警；ACCOUNT_SUSPENDED 连接冻结 + P1 告警 + 换源；INVALID_REQUEST 工单；**UNKNOWN_OUTCOME 不盲重试：先 `findByExternalRef(po_no)`，查到则按查到的状态推进，查不到才重新提交**。
  5. 路由 `domain/SourceRouter`：按 `supply_sku_binding.priority` 选可用货源；同一供应商 + 同一虚拟仓的行合并为一个采购单；`pack_qty` 换算数量；`expected_total` 按 `supply_source_variant.cost_amount` 计算，`max_acceptable_total = expected_total × (1 + supply.po.max-overrun)`（sys_config，默认 0.05）。选中的 `provider_code`、`connection_id` 落采购单，之后查询、取消、对账一律按单据定向。
  6. 收件箱：`SupplyWebhookController` 取原始字节与头 → `SupplyInboxApi.receive(providerCode, connectionId, raw)`：经 `WebhookPort.verify` 验签（失败返回 401 且不落库）→ 写 `supply_inbox`（`dedup_key` 唯一，重复直接返回 200）→ 立即返回 `ackBody()`。消费任务 `supply.inbox-consume`（每 10 秒）调 `parse` 并按事件类型分派：StockChanged → 更新 `supply_source_stock` → 对已绑定 offer 调 `StockManageApi.syncSupplierAvailable`（S1）并发 `SupplierStockChanged`；CostChanged → 写 `supply_cost_history`，涨幅 > `supply.cost.pause-threshold`（默认 0.05）发 `SupplierCostChanged(paused = true)`；ProductDelisted → `SupplierProductDelisted`；OrderStatusChanged / ShipmentUpdated → 推进采购单；Unrecognized → 工单。
  7. 发货侧：发现运单号（Webhook 或对账）→ 写 `supply_shipment` → 用 `supply_carrier_mapping` 把供应商承运商名称映射为平台承运商编码（评审页 B9），映射不上开工单 CARRIER_UNMAPPED 且 `carrierCode` 为空 → 发 `SupplierShipmentCreated`；运单号被替换时保留 `previous_tracking_no` 并再发一次（带 `previousTrackingNo`）；签收发 `SupplierShipmentDelivered`。履约侧的处理在 S6。
  8. 取消与改址（核心侧，S6 调用）：`requestCancel` —— 采购单 PENDING 直接作废返回 VOIDED；SUBMITTING / AWAITING_* 有 `ORDER_CANCEL_BEFORE_PAYMENT` 调 `cancel` 后返回 PENDING；ACCEPTED / IN_FULFILLMENT 有 `ORDER_CANCEL_AFTER_PAYMENT` 调 API，否则开人工拦截工单 CANCEL_INTERCEPT，返回 PENDING；结果确定时发 `PurchaseOrderCancelResolved(requestNo, deliveryNo, lines[itemId, quantity, success])`。`updateShipTo` —— PENDING 直接更新快照；已提交且有 `ADDRESS_UPDATE_AFTER_SUBMIT` 调 `updateAddress`，否则返回 REJECTED_SUBMITTED；`address_version` 不等返回 VERSION_MISMATCH。
  9. 对账任务：`supply.po-reconcile`（每 15 分钟，`getBatch` 拉未终态采购单，补发缺失事件）；`supply.webhook-health`（每小时，主题超过 `supply.webhook.stale-after`（默认 PT6H）未收到则重新 `register` 并告警）；`supply.stock-pull`（按热度分层：近 7 天有销量的每 2 小时、其余每日）；`supply.sla-check`（提交后 2 小时未受理、受理后 24 小时未发货开工单；发货预计超过承诺的，发 `PurchaseOrderDelayed(deliveryNo, newShipBy)` 供 S6 触发延迟通知）。资金对账（余额流水）留给 S9。
  10. 限流与预算：所有供应商调用在 worker 上异步执行；调用量用 `CallBudget` 计量（运行时实现），三档优先级 付款/下单 > 对账 > 同步，预算不足时同步任务让路。
  11. 事件（`events/.../supply/`，全部带 `bizCode`，不含收件人信息）：`SupplierStockChanged`、`SupplierCostChanged`、`SupplierProductDelisted`、`PurchaseOrderAccepted`、`PurchaseOrderFailed`、`PurchaseOrderDelayed`、`PurchaseOrderCancelResolved`、`SupplierShipmentCreated`（deliveryNo、poNo、carrierCode 可空、extCarrierName、trackingNo、previousTrackingNo、lines）、`SupplierShipmentDelivered`、`SupplierCostIncurred`（poNo、deliveryNo、orderNo、actualTotal、lines[itemId, offerId, quantity, unitCost]）、`SupplierClaimSettled`（S9 发，本卡只建类）。登记到 `events/CLAUDE.md` 与「系统交互」§5。
  12. 个人信息：收件人信息只以加密列存采购单，日志与收件箱 payload 经 `PiiLogValueMasker`；Webhook 原始报文超过 64 KB 或含收件人信息的写对象存储 `supply/inbox/<yyyy>/<mm>/<dedup>.json`（S3 键，加密），表里只存键。
  13. 开关（`V202612229211__config__supply_flags.sql`，均 0）：`supply.enabled`（总开关：关闭时任务全部跳过、Webhook 返回 404）、`supply.po.submit`（提交循环）、`supply.sync`（库存与成本同步）；sys_config：`supply.po.max-overrun = 0.05`、`supply.cost.pause-threshold = 0.05`、`supply.webhook.stale-after = PT6H`、`supply.po.retry-max-backoff = PT1H`。
  14. 错误码前缀 `SUP_`（`api/SupplyError`），资源 key 进 `messages.properties`。
- **验收**：
  - `PurchaseOrderStateMachineTest`：参数化覆盖 17 条允许的边（12 条图内 + 5 条补充）各一例成功，且对每个状态枚举所有不允许的目标状态断言被拒（全组合表）。
  - `SupplyCoreIntegrationTest`（内存提供方包装成测试包装进运行时）：
    - `unknownOutcomeQueriesBeforeRetry`：提供方第一次 `submit` 抛 `UNKNOWN_OUTCOME` 但实际已建单 → 核心调用 `findByExternalRef` 一次、不再调 `submit`，采购单进入 ACCEPTED；第二个用例实际未建单 → 查询无结果后重新 `submit` 一次。
    - `duplicateSubmitCreatesOneSupplierOrder`：同一 `deliveryNo` 调两次 `createForDelivery`，并让提交任务并发跑两轮 → `supply_purchase_order` 一行，提供方收到的不同 `purchaseOrderNo` 只有一个，`supply_supplier_order` 一行。
    - `webhookDedupAndVerify`：同一报文推两次只消费一次；验签失败返回 401 且收件箱无行；`/webhooks/supply/{provider}/{connection}` 经 web-hook 可达。
    - `stockWebhookSyncsVirtualWarehouse`：库存报文 → 绑定 offer 的虚拟仓 `available` 按 S1 公式更新，并发出 `SupplierStockChanged`。
    - `rejectedOutOfStockSwitchesSource`：第一货源 `Rejected(OUT_OF_STOCK)` → 生成第二货源采购单；两者都拒 → 发 `PurchaseOrderFailed(OUT_OF_STOCK)`。
    - `unmappedCarrierOpensException`：运单承运商名称无映射 → 开 CARRIER_UNMAPPED 工单，事件 `carrierCode` 为空。
  - `python3 scripts/check-table-owners.py` 退出码 0；Modulith verify 与 ArchUnit 通过（`supply` 不引用任何 `plugins` 类，不依赖 fulfillment）。
- **不做**：人工供应商包（S4）；履约侧接入（S6）；成本入账（S7）；管理后台页面（S8，本卡只提供 api）；CJ（S5）；索赔流程与资金对账（S9）。
- **并行与冲突**：与 K2、K4、N2 并行。与 K1、N1 都改根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java`；`web-hook/package-info.java` 只本卡改。
- **待定**：
  - **S3-1 履约与供应链的依赖方向。** S6 里履约要调用供应链（建采购单、取消、改址），供应链又要把发货结果告诉履约。若两边互相调用 api，Modulith 报循环。推荐：`fulfillment → supply :: api` 单向同步调用；供应链只发事件，履约监听；承运商编码的合法性校验放 web-admin（它可以同时调两边）。
  - **S3-2 状态图缺的边。** 图里没有「提交即受理」（无付款端口的人工供应商、自动付款的供应商）、「被拒绝」与「付款后取消」的边，但供应链页正文与 `SubmitOutcome` 需要它们。推荐按本卡步骤 3 补 5 条边并回写状态图。
  - **S3-3 冷静期由谁计时。** 供应链页写「付款 30 分钟冷静期结束后才下单」。现有冷静期在履约：发货单 `auto_label_at = 支付时间 + 冷静期`（`FulfillCreator` 注释）。推荐沿用履约的计时，S6 的交接任务按 `auto_label_at` 到期才调 `createForDelivery`，供应链不另设冷静期。

### S4 人工供应商（已完成，PR #93）

- **目标**：没有 API 的货源可以用人工供应商接入：采购单出现在后台工作台，运营录入接单与运单号后按标准事件推进，买家看到已发货。
- **前置**：S3。（端到端演示还要 S6；S6 未合并时只验收到采购单 SHIPPED。）
- **规格**：供应链页「通用性验证」（人工供应商列：只实现 Order/Health，其余由后台录入）、「核心流程 3、4」；SPI 规范页「业务包」（包无状态、不建表）。
- **改动范围**：
  - 新接入包 `plugins/shop-plugin-supply-manual`（包 `com.yuanyuan.plugin.supply.manual`，只依赖 `shop-spi-supply`、`shop-spi-base`）；`plugins/pom.xml`；TCK 测试 `ManualSupplierProviderTckTest`。
  - `modules/supply`：`api/ManualFulfillmentApi`（运营录入）与实现 `application/ManualFulfillmentService`。
  - `web/web-admin`：新包 `com.yuanyuan.web.admin.supply.ManualSupplyAdminController`（`/api/admin/v1/supply/manual/*`）；`web-admin/package-info.java` 加 `"supply :: api"`。
  - 权限：`Permissions.SUPPLY_OPERATE = "supply:operate"`；`PresetRoles` 自营运营加；迁移 `V202612229220__user__supply_permissions.sql`。
  - 管理后台：`frontend/admin-web/src/pages/supply/ManualOrdersPage.tsx`；`menu.tsx` 新菜单组「供应链 → 人工采购单」；`router.tsx`。
  - 配置：`shop.biz.identities.dropship.self.vsmall.2c.capabilities.supply.providers: [manual]`（部署配置文件，`app` 的 `application-*.yml`，CJ 在 S5 再加到 `manual` 之前）。
  - 演示脚本 `scripts/demo/platform-spi/supply-manual.py`。
- **步骤**：
  1. 包：`ManualSupplierProvider implements SupplierProvider`；`profile()` 能力只有 `PARTIAL_SHIPMENT`（总控决定：不声明 `ORDER_LOOKUP_BY_EXTERNAL_REF`，见开头「总控决定」），`fulfillmentModes = {DROPSHIP_TO_CONSUMER, SHIP_TO_WAREHOUSE}`，`paymentModes = {OFFLINE}`，`pushTopics` 空；`health` 恒 UP。
  2. 协议：`submit` 第一次返回 `InProgress(state = {"stage":"WAITING_OPERATOR"}, retryAfter = PT15M)`；核心每次续传时把运营录入的结果放在 `CallContext.settings()` 里不合适（配置是身份级），改为核心把「人工录入结果」作为 `AdapterState` 的一部分写回（`ManualFulfillmentService` 录入时在同一事务里更新采购单的 `adapter_state` 并把 `next_attempt_at` 置为现在），包读到 `{"stage":"ACCEPTED_BY_OPERATOR","extOrderId":...}` 时返回 `Accepted`（成本取运营录入的实付）。包本身无状态。
  3. `get` / `getBatch` / `findByExternalRef`：从传入的 `SupplierOrderRef` 与 `AdapterState` 推出视图（`findByExternalRef` 返回 `Optional.empty()` 表示未录入）；`cancel`、`updateAddress` 不实现（默认 UNSUPPORTED，核心走人工工单）。
  4. 录入接口（`ManualFulfillmentApi`，都带 `operatorId`、幂等键 requestId，写审计 `AuditApi`）：`accept(poNo, extOrderId, actualTotal)`；`ship(poNo, extCarrierName, trackingNo, lines)` → 写 `supply_shipment` 并按 S3 步骤 7 发 `SupplierShipmentCreated`；`markDelivered(poNo)`（承运商追踪通常会先到，作为兜底）；`reject(poNo, reasonCode)`。
  5. 后台接口：`GET /api/admin/v1/supply/manual/purchase-orders?status=`（收件信息按 `PiiMasker` 掩码，只有点「查看收件信息」并持有 `supply:operate` 时返回明文并写审计）、`POST .../{poNo}/accept`、`.../{poNo}/ship`、`.../{poNo}/reject`，均带 `Idempotency-Key`。页面：待接单 / 待发货 / 已发货三个页签；录入运单号时承运商下拉来自 `SellerFulfillmentApi.listSellerCarriers()`（web-admin 调用）。
  6. 开关：复用 S3 的 `supply.enabled`；另加 `supply.manual`（`V202612229221__config__supply_manual_flag.sql`，0）。
- **验收**：
  - `ManualSupplierProviderTckTest extends SupplierProviderTck` 通过（错误注入钩子不适用的用例按 TCK 的跳过机制列出）；`./mvnw -B -pl plugins/shop-plugin-supply-manual -am verify` 通过；包产物在 `target/plugin/supply-manual-<版本>/`，镜像里 `ls /app/plugins` 可见。
  - 集成测试 `app/src/test/java/com/yuanyuan/ManualSupplierFlowIntegrationTest`：采购单创建后提交任务把它推到「等待人工」；`accept` 后 ACCEPTED 并发 `SupplierCostIncurred`（金额 = 录入实付）；`ship` 后 SHIPPED 并发 `SupplierShipmentCreated`。
  - dev 演示 `python3 -u scripts/demo/platform-spi/supply-manual.py --fast-label`（S6 合并后）：后台建人工供应商、连接、虚拟仓、绑定 → 买家下单支付 → 冷静期后采购单出现在后台 → 录入接单与运单号 → 买家订单详情显示已发货与追踪信息。结果写 `docs/demos/platform-spi/`。
- **不做**：给供应商发邮件通知（以后加）；CSV 批量导入运单号（以后加）；索赔录入（S9）。
- **并行与冲突**：与 S6、S7、K3、N3 并行。`plugins/pom.xml` 与 K2、N1；`Permissions.java`、`PresetRoles.java`、`menu.tsx`、`router.tsx`、`web-admin/package-info.java` 与 K3、S8、N2（只追加）。S8 会把本卡的页面并入供应链菜单组，先合本卡。

### S6 接入现有履约与逆向

- **目标**：分到供应商虚拟仓的发货单在冷静期结束后自动交给供应链下采购单；取消、改址、发货、签收、缺货延迟与售后索赔都接在现有流程上，不另建一套。
- **前置**：S3、S1、R3（扩展点按 `biz:` 条件匹配）。
- **规格**：评审页 B1（直发 `FulfillmentHandler` 与现有事件对照表）、B8（复用延迟通知）、B9（追踪订阅与承运商映射）；供应链页「架构与模块划分」方向表、「核心流程 3 第 1、8 步」「4. 发货与追踪」「5. 取消与改址」「6. 售后索赔」第 2 步；SPI 规范页配置示例 `extensions: FulfillmentHandler: dropship`。
- **改动范围**：
  - `modules/fulfillment`：
    - 新 `application/DropshipFulfillmentHandler`（实现 `application/FulfillmentHandler`，`@Extension(point = FulfillmentHandler.class, match = "biz:dropship.self.vsmall.2c", priority = 20)`；匹配语法以 R3 合并后为准）。
    - `application/FulfillCreator`：按仓类型给发货单置 `ship_mode = 'SUPPLIER'`。
    - 新 `application/SupplierHandoffService` 与任务 `fulfillment.supplier-handoff`（登记在 `FulfillmentJobs`）。
    - `application/DeliveryControl`（`intercept`、`updateReceiver` 的直发分支）、新 `application/SupplierEventListener`（订阅 `events.supply.*`）、`application/SellerShipService` 的「写包裹 + 出库 + 提交后订阅追踪」逻辑抽成可复用方法供直发调用。
    - `application/DelayService` 增加由采购延迟登记新预计发货日的入口（复用 `SellerFulfillmentApi.registerNewShipBy` 的实现）。
    - `api/FulfillmentApi.UpdateReceiverResult.failReason` 增加取值 `SUPPLIER_SUBMITTED`；`package-info.java` 的 `allowedDependencies` 加 `"supply :: api"`。
  - 迁移：`V202612229230__fulfillment__supplier_handoff.sql`（`delivery_order` 加 `supplier_po_no VARCHAR(40) NULL`、`handoff_at DATETIME(3) NULL`、`handoff_attempts INT NOT NULL DEFAULT 0`；索引 `(ship_mode, status, auto_label_at)`）；`V202612229231__config__supply_handoff_flag.sql`。
  - `modules/supply`：新 `application/AftersaleClaimListener`（订阅 `AftersaleRefunded`、`AftersaleReshipped`，生成索赔草稿）。
  - 测试：`app/src/test/java/com/yuanyuan/DropshipFulfillmentIntegrationTest.java`。
- **步骤**：
  1. 处理器选择：`DropshipFulfillmentHandler.handle` 委托默认实物处理器（`FulfillCreator` 的 `handle` 逻辑）建履约单与发货单，区别只在 `ship_mode = 'SUPPLIER'`、不排自动打单（`auto_label_at` 照常 = 支付时间 + 冷静期，作为交接时间）、不生成拣货指示。判定发货单为直发的依据是 `StockApi.AllocationView.warehouse().type() = SUPPLIER`（S1 新字段），所以即使处理器选择失败落到默认处理器，也能按仓类型置 `ship_mode`（双保险）。现有 `LabelService.autoLabelDue` 只扫 `ship_mode = 'CARRIER'`，不会给直发单买面单。
  2. 交接（评审页 B1「在履约单可发货时调用供应链的 api」）：`fulfillment.supplier-handoff`（worker，每分钟，ShedLock）扫 `ship_mode = 'SUPPLIER' AND status = 'PENDING_LABEL' AND auto_label_at <= now AND supplier_po_no IS NULL AND aftersale_hold IS NULL AND risk_hold = 0 AND dispute_hold IS NULL`；逐张在事务内调 `PurchaseOrderApi.createForDelivery`（幂等键 deliveryNo，供应链只落库，提交在供应链 worker 上异步做），写回 `supplier_po_no`、`handoff_at`；失败 `handoff_attempts + 1`，超过 5 次告警并进入待办。开关 `supply.handoff` 关闭时任务跳过（直发单停在待交接，不会被买面单）。
  3. 取消（替代主计划写的「订阅 `ShipmentCancelRequired`」，见待定 S6-1）：`DeliveryControl.intercept` 遇到 `ship_mode = 'SUPPLIER'` 的发货单——`supplier_po_no` 为空（冷静期内或尚未交接）按现有逻辑同步拦截成功；不为空则调 `PurchaseOrderApi.requestCancel(requestNo = aftersaleNo, deliveryNo, lines)`：返回 VOIDED 同步记拦截成功；返回 PENDING 时 `InterceptResultView.pending = true`、本次不发 `InterceptResult`，在 `intercept` 表记 PENDING；`SupplierEventListener` 收到 `PurchaseOrderCancelResolved` 后按行写拦截结果、发 `InterceptResult`（现有售后 `InterceptFlow` 已支持 `pending`，见 `modules/aftersale/.../InterceptFlow.java` 第 80 行），失败行按 `OUTBOUND` 原因回报。FTC 超期取消（`ShipmentCancelRequired` → 售后建系统未发货仅退款 → `interceptDelivery`）走的是同一路径，因此自动覆盖。
  4. 改址（替代主计划写的「订阅 `OrderAddressChanged`」，见待定 S6-2）：`DeliveryControl.updateReceiver` 对 `ship_mode = 'SUPPLIER'` 的发货单——未交接：照现有逻辑改发货单收件信息（交接时把新地址带给供应链）；已交接：调 `PurchaseOrderApi.updateShipTo(changeNo, deliveryNo, 新地址, 新版本)`，`UPDATED` 视同成功，`REJECTED_SUBMITTED` 返回 `failReason = SUPPLIER_SUBMITTED`（交易据此整单回滚改址，买家看到不可改的提示，资源 key `trade.address.supplierSubmitted`）。前台改址入口的可见性：`checkAddressModifiable` 对已交接且供应商无 `ADDRESS_UPDATE_AFTER_SUBMIT` 能力的发货单返回 false（能力经 `PurchaseOrderApi.get(poNo)` 的视图字段 `addressUpdatable` 取）。
  5. 发货：`SupplierEventListener` 订阅 `SupplierShipmentCreated`（消费者 `fulfillment.supplierShipment`）：`carrierCode` 非空时按包裹出库同一套逻辑推进（写包裹、库存 `ship`、`PackageShipped`、子单重算，复用 `SellerShipService` 抽出的方法；幂等键 deliveryNo + trackingNo），提交后调 `ChannelLogisticsApi.subscribeTracking(provider, carrierCode, trackingNo)`（与 `SellerShipService.afterCommitSubscribe` 相同，失败由轮询兜底）；`previousTrackingNo` 非空时更新包裹运单号并重新订阅；`carrierCode` 为空时只登记待办，不推进（供应链已开工单）。拆单与部分发货按行累计已发数量，全部发出才算 SHIPPED（现有逻辑）。`SupplierShipmentDelivered` 只在追踪 30 天无签收时兜底推进签收。
  6. 缺货与超期（评审页 B8）：`PurchaseOrderFailed(OUT_OF_STOCK)`（没有备用货源）或 `PurchaseOrderDelayed(newShipBy)` → 履约调 `DelayService` 的登记入口登记新预计发货日（`registerNewShipBy` 同一实现，原因 `SUPPLIER_OUT_OF_STOCK` / `SUPPLIER_DELAY`；缺货且无法给出日期时 `newShipBy` 为空，按 sys_config 默认顺延）；随后由现有 `ShipOverdueJob` 发 `ShipmentDelayed` 与 `DelayNoticeSent`，买家回复与二次延迟全部沿用现有流程（`DelayService` 注释所述）。其他 `PurchaseOrderFailed` 原因（地址不可达、商品下架）发货单置待办，由运营在 S8 的异常工单里处理（取消退款走现有售后）。
  7. 售后索赔触发（供应链页「6. 售后索赔」第 2 步）：`AftersaleClaimListener` 订阅 `events.aftersale.AftersaleRefunded` 与 `AftersaleReshipped`（消费者 `supply.claim`）：按 `orderNo` 查本模块采购单，不是直发单直接忽略；`responsibility = SELLER` 且售后原因属供应商责任（破损、错发、丢件、未按时送达；原因取 `AftersaleQueryApi` 的详情，`AftersaleRefunded` 里没有原因码，见待定 S6-3）时写 `supply_claim`（`status = DRAFT`，`claim_no` 幂等键 = aftersaleNo）并开工单「待提交索赔」；`shippedBeforeRefund = false`（发货前取消）不建索赔。提交给供应商与跟踪在 S9。
  8. 指标与日志：交接、取消、改址、发货各一个计数 `shop.fulfillment.dropship{step, outcome, biz}`；日志带 `deliveryNo`、`poNo`，不带收件信息。
  9. 开关（0）：`supply.handoff`。
- **验收**（`DropshipFulfillmentIntegrationTest`，开关全开，用 S4 的人工供应商或 S2 的内存提供方）：
  - `cancelInCoolingCreatesNoPurchaseOrder`：直发单支付后冷静期内买家取消 → 拦截同步成功、退款完成，`supply_purchase_order` 无行。
  - `cancelAfterHandoffInterceptsAndReports`：冷静期后交接、采购单已提交 → 买家申请取消 → `interceptDelivery` 返回 `pending = true`；供应商侧取消成功后收到 `InterceptResult`（行成功）且售后完成退款；另一用例供应商拒绝取消 → `InterceptResult` 行失败、原因 OUTBOUND，售后把该行移出。
  - `addressChangeBeforeHandoffAppliesAfterRejected`：交接前改址成功，交接时采购单收件地址为新地址；交接并提交后再改址返回 `SUPPLIER_SUBMITTED`，交易回滚改址、订单地址不变。
  - `supplierShipmentShipsOrderAndSubscribesTracking`：录入运单号 → 订单状态已发货，买家 `GET /api/buyer/v1/orders/{orderNo}/tracking` 能看到包裹；`easypost-mock` 收到一次 tracker 注册。
  - `supplierFaultRefundCreatesClaim`：签收后买家以「破损」售后退款 → `supply_claim` 一行 `DRAFT`，`claim_no = aftersaleNo`；以「不喜欢」退款 → 无索赔行。
  - `outOfStockTriggersDelayNotice`：唯一货源拒单缺货 → 发货单登记新预计发货日；推进时钟到通知提前量后运行 `ShipOverdueJob` → 发出 `ShipmentDelayed` 与 `DelayNoticeSent`。
  - 现有测试不改断言：`FulfillmentFlowIntegrationTest`、`AftersaleFlowIntegrationTest` 通过；dev 逆向演示 `scripts/demo/e2e/reverse_flows.py` 与 FTC 演示 `scripts/demo/iteration-6/ftc-delay.py` 结果与改动前一致。
- **不做**：索赔提交与跟踪（S9）；换源时的成本差审批（供应链页「缺货时换备用货源」规则，S3 已做路由，审批阈值以后加）；自带面单（二期）；前台展示供应商发货的不同时效（产品未定）。
- **并行与冲突**：与 S4、S7、K3、N3 并行。`modules/fulfillment` 只本卡改；`FulfillmentApi.java` 只加一个 failReason 取值（注释）；`DeliveryControl.java` 与 R3（若 R3 改了扩展点调用处）可能冲突，R3 先合。
- **待定**：
  - **S6-1 `ShipmentCancelRequired` 不是买家取消的入口。** 代码里它是 FTC 延迟超期或买家拒绝延迟时由履约发出、售后订阅的事件（`events/.../fulfillment/ShipmentCancelRequired.java` 注释：「售后建 SYSTEM 的 REFUND_ONLY_UNSHIPPED 并走拦截」）。买家取消、冷静期取消、欺诈预警取消、FTC 取消最终都经 `FulfillmentApi.interceptDelivery` 同步调用，结果用 `InterceptResult` 回报，并已支持异步（`InterceptResultView.pending`，「3PL 等 WMS 回执后发出」）。推荐按本卡步骤 3 在 `interceptDelivery` 里接供应链，供应链不订阅 `ShipmentCancelRequired`；评审页 B1 表、供应链页方向表与主计划 S6 行需要相应改写。
  - **S6-2 `OrderAddressChanged` 不带地址。** 该事件按「事件不得含明文个人信息」只带州与邮编前 3 位（`events/.../trade/OrderAddressChanged.java`），供应链收到后拿不到新地址，且改址成功与否需要在交易改址的同步调用里就知道（`FulfillmentApi.updateReceiver`）。推荐按本卡步骤 4 在 `updateReceiver` 里同步调用供应链，供应链不订阅 `OrderAddressChanged`。
  - **S6-3 售后原因码。** `AftersaleRefunded` 没有原因码（`AftersaleCreated` 有 `reasonCode`）。方案 A：供应链调 `AftersaleQueryApi` 取详情（`supply → aftersale :: api`，已列入 S3 的 `allowedDependencies`）；方案 B：给 `AftersaleRefunded` 加 `reasonCode`（改售后事件）。推荐 A。
  - **S6-4 处理器挂载方式。** SPI 规范页把「自营直发的履约处理」举例为业务包 `shop-biz-<身份>`，但直发处理器要调用供应链 api 与履约内部的建单逻辑，按 R5 的门禁业务包不能依赖平台模块。推荐它留在履约模块、作为挂在 `dropship.self.vsmall.2c` 上的平台默认实现；SPI 规范页的例子相应改为「入驻商家的下单校验」之类的纯计算定制。
  - **S6-5 直发退货入仓目标**（见 S1-3；总控 2026-11-18 决定放在本卡）：改动范围加 `modules/aftersale` 选目标仓一处——目标仓是 SUPPLIER 虚拟仓时改用平台仓（卖家默认仓）；验收加一条集成测试：直发订单退货入仓落到平台仓。

### S7 成本入账（已完成，PR #153；原 PR #150 并入 #153）

> **用户 2026-11-21 决定**：不等会计，按卡内推荐落地（S7-1 单列 `DROPSHIP_COGS`；按采购单实际成本个别计价、发货时确认；预充值记 `SUPPLIER_PREPAID`；索赔应收 `SUPPLIER_CLAIM_RECEIVABLE`），「答复后」部分一并做；上线前建议会计复核。实现与卡的差异见 `docs/design-changes/platform-spi.md` #897–#903。

- **目标**：直发订单发货后按采购单实际成本结转销售成本，索赔赔付入账，账本试算平衡。
- **前置**：S3；**会计答复**（主计划「需要你处理的事项 → 会计」：直发订单按采购单实际成本个别计价是否可行；CJ 预充值的记账方式）。
- **规格**：评审页 B6（直发成本取采购单实际成本 `SupplierCostIncurred`，按单个别计价）、B7（税的关联）；供应链页方向表 `SupplierCostIncurred` / `SupplierClaimSettled` 行、「待确认 → 财务」。
- **改动范围**：
  - `modules/settlement`：`domain/PostingRules`（新科目常量与规则 `forSupplierCost`、`forSupplierClaimSettled`、`forDropshipShipment`）、新 `application/SupplyLedgerListener`；`modules/settlement/CLAUDE.md`。
  - 迁移：`V202612229240__settlement__dropship_cost.sql`（`ledger_supplier_cost` 暂存表：`po_no` 唯一、`delivery_no`、`order_no`、`biz_code`、`amount`、`currency`、`lines JSON`、`posted_journal_id NULL`）；`V202612229241__config__dropship_cost_flag.sql`。
  - 测试：`modules/settlement/src/test/java/com/yuanyuan/settlement/domain/PostingRulesTest.java`（追加用例）、`app/src/test/java/com/yuanyuan/DropshipLedgerIntegrationTest.java`。
- **步骤**：
  1. 新科目（`PostingRules` 常量，名称以会计答复为准）：`SUPPLIER_PREPAID`（供应商预付款，CJ 预充值余额）、`DROPSHIP_COGS`（直发销售成本；会计同意并入 `SELF_COGS` 时改为常量别名）、`SUPPLIER_CLAIM_RECEIVABLE`（索赔应收）。
  2. **答复前可做（开关关闭合并）**：`SupplyLedgerListener` 订阅 `events.supply.SupplierCostIncurred`（消费者 `settlement.supplierCost`，eventId 幂等），只写暂存表 `ledger_supplier_cost`，不出凭证；订阅 `events.fulfillment.PackageShipped`，对 `biz_code = dropship.*` 的包裹（无库存成本的行）在暂存表里标记已发货。规则函数 `forDropshipShipment(cost, shipment)` 与 `forSupplierClaimSettled` 写成纯函数并单测，但只在开关打开时被调用。
  3. **答复后打开**（开关 `settlement.dropship-cost`，`V202612229241`，默认 0）：包裹出库且暂存成本已到（两者先后不定，后到的一方触发）→ 出凭证 COGS / 包裹号：借 `DROPSHIP_COGS`、贷 `SUPPLIER_PREPAID`（预充值模式）或 `PURCHASE_PAYABLE`（账期模式，已有科目），金额 = 该包裹各行 `unitCost × 数量`（拆包时按行分摊，最后一个包裹吃尾差，合计等于采购单实付）；`SupplierClaimSettled` → 借 `SUPPLIER_PREPAID`（退回余额）或 `SUPPLIER_CLAIM_RECEIVABLE`，贷 `DROPSHIP_COGS`（冲减成本）。预充值本身（财务在 CJ 充值）由 S9 的余额流水对账登记，本卡不做。
  4. 打开开关前已暂存的成本：提供一次性补记接口 `SettlementOpsApi.postPendingDropshipCosts(asOf)`（web-admin 调用，审计），按暂存表补出凭证，来源键 `settlement:dropship-backfill:<po_no>` 幂等。
  5. 只记自营（`sellerId = 1`，同 `forShipmentCost` 口径）；凭证 `biz_code` 带订单的业务身份（A6 已加列）。
- **验收**：
  - `PostingRulesTest`：`forDropshipShipment` 一笔两行两包裹，两张凭证合计等于采购单实付、每张借贷平衡；索赔冲减凭证借贷平衡。
  - `DropshipLedgerIntegrationTest`：开关关闭时一笔直发订单发货后只有暂存行、无 COGS 凭证；开关打开后再走一笔 → 成本凭证金额等于采购单 `actual_total`；当日 `LedgerQueryApi.dailySummary(businessDay)` 不抛 `SETTLE_LEDGER_UNBALANCED`；`FinanceReportApi` 的科目余额报表 `balanced = true`。
  - 会计答复前本卡以「开关关闭合并」为完成；答复后按答复改科目名与对方科目（如有出入），打开开关前在 dev 补记一次并核对试算平衡，结果写 `docs/handoff.md`。
- **不做**：供应商余额流水与充值对账（S9）；税务关联判断（会计答复，代码无改动）；转售证书。
- **并行与冲突**：与 S4、S6、S8 并行；`PostingRules.java` 只本卡改。
- **待定**：
  - **S7-1 直发成本科目是否单列。** 推荐单列 `DROPSHIP_COGS`，报表可分开看自营与直发毛利；会计要求合并时只改常量。

### S8 供应链管理后台（已完成，PR #108）

- **目标**：运营在后台完成货源选品与入库、商品绑定、采购单看板、异常工单处理、连接健康查看，按角色权限可见。
- **前置**：S4、S6。
- **规格**：供应链页「架构与模块划分」（web-admin 运营菜单「供应链」行）、「核心流程 1. 选品入库」、「非功能要求 → 监控告警」（看板指标）；管理后台页面清单 `docs/design/02-角色与交互/02-管理后台（一期）`（新增页登记进清单）。
- **改动范围**：
  - `web/web-admin`：包 `com.yuanyuan.web.admin.supply`（`SupplierAdminController` `/api/admin/v1/supply/suppliers`、`SourceCatalogAdminController` `/api/admin/v1/supply/catalog`、`BindingAdminController` `/api/admin/v1/supply/bindings`、`PurchaseOrderAdminController` `/api/admin/v1/supply/purchase-orders`、`SupplyExceptionAdminController` `/api/admin/v1/supply/exceptions`、`CarrierMappingAdminController` `/api/admin/v1/supply/carrier-mappings`、`SupplyHealthAdminController` `/api/admin/v1/supply/health`）。
  - 权限：`Permissions.SUPPLY_READ = "supply:read"`、`SUPPLY_MANAGE = "supply:manage"`（供应商、连接、绑定、映射）、`SUPPLY_OPERATE`（S4 已加）；`PresetRoles`；迁移 `V202612229250__user__supply_admin_permissions.sql`。
  - 管理后台：`frontend/admin-web/src/pages/supply/`（`SuppliersPage.tsx`、`SourceCatalogPage.tsx`、`BindingsPage.tsx`、`PurchaseOrderBoardPage.tsx`、`ExceptionsPage.tsx`、`CarrierMappingsPage.tsx`、`HealthPage.tsx`，S4 的 `ManualOrdersPage.tsx` 并入同一菜单组）；`menu.tsx`、`router.tsx`、`src/dict.ts`（状态枚举中文）；接口变更后 `npm run api:generate`。
  - 走查脚本：`scripts/demo/platform-spi/supply-admin-pages.py`（参照 `scripts/demo/iteration-6/admin-pages.py`）。
- **步骤**：
  1. 供应商与连接：列表、新建、编辑、启停；连接只填凭证引用（Secrets Manager 名），页面不显示也不接收明文密钥；新建供应商时可一键建对应的供应商虚拟仓（调 `WarehouseAdminApi.createWarehouse`，类型 SUPPLIER）。
  2. 货源选品与入库：按关键词与类目搜索（经 `SourceCatalogApi.search`，提示单次消耗与缓存）、加入候选、查看详情与变体、自动校验结果（禁售类目、第三方品牌、重量尺寸、库存阈值、时效、feed 必填项，评审页 A11）、通过 / 驳回；「生成发品草稿」只提交到现有发品协议（listing-md/v1）与审核，不在这里直接建商品。
  3. 绑定：offer ↔ 货源变体、`pack_qty`、优先级、虚拟仓；写入只经 `BindingApi`（评审页 A3）。
  4. 采购单看板：按状态分栏计数（待提交、提交中、待付款、待充值、需人工、已受理、履约中、已发货）；积压指标：待提交积压、待付款积压、付款后 24 小时未发货（供应链页「监控告警」）；详情页显示状态流水、`adapter_state` 的阶段（不显示原文）、关联订单与发货单号；收件信息掩码。
  5. 异常工单：列表（类型、对象、原因码、指派人、SLA 截止）、认领、处理动作（重试、换源、关闭并说明）；动作写审计。
  6. 承运商映射：增改停；保存时校验平台承运商编码存在（web-admin 调 `SellerFulfillmentApi.listSellerCarriers()`）。
  7. 连接健康：每个连接的健康状态、最近错误、调用量与错误率（取 R1 的 `shop.spi.calls` 指标经现有指标查询，取不到则显示「未接入」）、各 Webhook 主题最近收到时间。
  8. 权限：`supply:read` 可看全部只读页；`supply:manage` 可改供应商、连接、绑定、映射；`supply:operate` 可处理采购单与工单；自营运营（id 2）三项全给，财务（id 5）只给 `supply:read`。
- **验收**：
  - web-admin 控制器测试（`web/web-admin/src/test/java/com/yuanyuan/web/admin/supply/SupplyAdminControllerTest`）：只有 `supply:read` 的账号调用修改接口返回 403；收件信息字段在列表返回中为掩码。
  - 前端：每页一个 `*.test.tsx`（渲染、按权限隐藏按钮）、`menu.test.tsx` 补无权限不可见用例；`npm run test -w admin-web` 与类型检查通过。
  - 走查：dev 部署后 `python3 -u scripts/demo/platform-spi/supply-admin-pages.py` 以运营、财务、客服三个预置角色各登录一次，打开 8 个页面：运营全部可操作、财务只读、客服看不到菜单且直接访问返回 403 页；结果写 `docs/demos/platform-spi/`。
- **不做**：索赔与余额页（S9）；CJ 专属的积分预算展示（S5）；选品推荐（X3）；AI 分诊（AI1）。
- **并行与冲突**：与 S7、N3 并行。`menu.tsx`、`router.tsx`、`Permissions.java`、`PresetRoles.java`、`web-admin/package-info.java` 与 K3、S4、N2 冲突（只追加）。

---

## 泳道 N：AI 底座

### N1 AI 模型接入（已完成，PR #84）

- **目标**：平台经契约 `shop-spi-ai` 调用 AI 模型，首个接入包用 Claude 官方 Java SDK；每次调用受月预算约束并留审计记录。
- **前置**：R5（TCK 与包依赖门禁）、R2（`plugins/` 工程）。
- **规格**：AI 自动化页「智能体架构 → 组成」（AI 模型经 SPI 接入、轻任务小模型加批量接口）、「护栏」（审计字段、个人信息默认不发、降级）、「成本」（按角色、技能、业务身份归集，月度总预算，超出即停；提示缓存、批量接口）；评审页 A9（统一用 `CallBudget` 计量）、模块命名表（`channel-ai` → `shop-spi-ai` + `shop-plugin-ai-claude`，预算、审计留平台侧）。
- **改动范围**：
  - 新契约 `spi/shop-spi-ai`（包 `com.yuanyuan.spi.ai`，只依赖 `shop-spi-base`）；`spi/shop-spi-tck` 增加 `com.yuanyuan.spi.ai.tck.AiModelProviderTck`。
  - 新接入包 `plugins/shop-plugin-ai-claude`（包 `com.yuanyuan.plugin.ai.claude`，私有依赖 `com.anthropic:anthropic-java:3.3.0`，随包 `lib/`，不进平台 classpath）；`plugins/pom.xml`。
  - 新模块 `modules/agent`（N1 只建 AI 调用、预算与审计部分；N2 在同一模块加动作网关；见待定 N1-1）：artifactId `agent`，包 `com.yuanyuan.agent`，Modulith id `agent`，`allowedDependencies = {"config :: api"}`；根 `pom.xml`、`app/pom.xml`、`ArchitectureRules.MODULE_PACKAGES`；`modules/agent/CLAUDE.md`。
  - 迁移：`V{领号}__agent__ai_call_budget.sql`（`agt_ai_call`、`agt_ai_budget_month`、`agt_prompt`）；`V{领号}__config__agent_ai_flags.sql`（版本号用 `~/.cache/shop-spi/claim-migration.sh 2` 领取，2026-11-18 起不再按号段取号）；`db/table-owners.yml` 新增 `agent:` 段。
  - 本地桩：`deploy/docker/claude-mock/`（WireMock 映射：`POST /v1/messages` 返回固定结构化 JSON、`POST /v1/messages/batches` 与结果下载）；`compose.yaml` 加服务。
  - 测试：`app/src/test/java/com/yuanyuan/AiModelGatewayIntegrationTest.java`；`plugins/shop-plugin-ai-claude/src/test/java/.../ClaudeAiModelProviderTckTest.java`。
- **步骤**：
  1. 契约：`@SpiContract(capability = "ai", version = "1.0") interface AiModelProvider extends CapabilityProvider`：`CompletionResult complete(CallContext ctx, CompletionRequest req)`；`default Optional<BatchPort> batches()`。模型（record）：`CompletionRequest(String modelTier /* LIGHT / STANDARD */, String systemPrompt, boolean cacheSystemPrompt, List<Message> messages, Optional<String> outputJsonSchema, int maxOutputTokens, String effort)`、`CompletionResult(String model, String text /* 结构化时为 JSON */, Usage usage, String stopReason)`、`Usage(long inputTokens, long outputTokens, long cacheReadTokens, long cacheWriteTokens)`；`BatchPort`：`submit(ctx, List<BatchItem>)`→`batchId`、`poll(ctx, batchId)`→`BatchStatus`、`results(ctx, batchId)`→`List<BatchItemResult>`（按 `customId` 对应，不按顺序）。能力枚举 `AiCapability { STRUCTURED_OUTPUT, PROMPT_CACHE, BATCH }`。拒答（`stopReason = refusal`）不抛异常，作为结果返回，由平台处理。
  2. Claude 接入包：`AnthropicOkHttpClient` 以 `CallContext.credentials()` 取到的 API key 构建（不读进程环境变量）；`settings` 映射模型档位（缺省 `STANDARD → claude-opus-5-5`、`LIGHT → claude-haiku-5-5`，sys_config 可改，见待定 N1-3）、`baseUrl`（本地指向 `claude-mock`）；结构化输出用 `output_config.format`（JSON schema）；系统提示加 `cache_control`；`effort` 映射到 `OutputConfig.Effort`；不发 `temperature`；按 SDK 的类型化异常映射 `SpiException.Kind`（429 → RATE_LIMITED 带 retry-after；5xx 与连接错误 → RETRYABLE；401/403 → AUTH_FAILED；400 → INVALID_REQUEST；读超时 → UNKNOWN_OUTCOME）；默认开启服务端拒答回落（官方「fallbacks」参数，按 SDK 文档写法，实现时以 SDK 示例为准）。
  3. 平台侧网关 `agent.application.AiModelGateway`（平台唯一的 AI 调用入口，其他模块经 `agent.api.AiCompletionApi` 调用）：`AiCompletionApi.complete(AiCallCommand)`，入参 `(BizContext biz, String role, String skill, String promptCode, int promptVersion, Map<String,String> variables, Optional<String> schema, String modelTier)`；步骤：查开关 `agent.ai` → 预算预检 → 渲染提示（`agt_prompt` 取 `prompt_code + version`，提示正文在仓库 `modules/agent/src/main/resources/prompts/<code>/v<n>.md`，迁移只登记版本与哈希）→ 个人信息守卫（变量值命中邮箱、电话、街道地址形态拒绝调用，抛 `AGT_PII_IN_PROMPT`）→ 事务外经 `SpiInvoker.provider(AiModelProvider.class, biz)` 调用 → 记审计 → 结构化输出用 schema 校验，不合法记 `outcome = INVALID_OUTPUT`。
  4. 预算：`agt_ai_budget_month`（`month CHAR(7)`（业务月，America/Los_Angeles）、`scope`（TOTAL / ROLE:<role>）、`limit_usd DECIMAL(18,2)`、`spent_usd DECIMAL(18,6)`、`version`）；月度总额 sys_config `agent.ai.monthly-budget-usd`（缺省 200，AI 自动化页「成本」建议的保守起步值，你确认后改）与角色子预算 `agent.ai.role-budget.<role>`；预检时 `spent + 预估 > limit` 拒绝并抛 `AGT_AI_BUDGET_EXHAUSTED`（资源 key「AI 本月额度已用完」），调用方据此降级；调用后按实际用量条件更新累加（`WHERE version = ?`）。单价表 sys_config `agent.ai.price.<model>.{input,output,cache_read,cache_write}`（每百万 token 美元）。`CallBudget` 的平台实现（R1 提供的接口）在这里接上：AI 能力的 `CallBudget.tryAcquire` 读本表。
  5. 审计 `agt_ai_call`：`id`、`biz_code`、`role`、`skill`、`prompt_code`、`prompt_version`、`model`、`input_hash`（SHA-256，变量渲染后的全文）、`output_hash`、`input_tokens`、`output_tokens`、`cache_read_tokens`、`cost_usd DECIMAL(18,6)`、`outcome`（OK / REFUSED / INVALID_OUTPUT / BUDGET_EXHAUSTED / FAILED）、`error_kind`、`duration_ms`、`created_at`；不存提示与输出原文（只存哈希，原文按需由调用方的业务表保存）；保留 13 个月。
  6. 批量：`AiCompletionApi.submitBatch` 与任务 `agent.ai-batch-poll`（worker，每 5 分钟）；结果按 `customId` 写回调用方提供的回调（事件 `events.agent.AiBatchCompleted`，`events/src/main/java/com/yuanyuan/events/agent/`）。
  7. 开关（0）：`agent.ai`；凭证引用 `secret:<env>/anthropic/api-key`，连接名 `anthropic-main`，`shop.biz.identities.2c.capabilities.ai.provider = claude`。
- **验收**：
  - `ClaudeAiModelProviderTckTest extends AiModelProviderTck`（WireMock 桩，不调真实接口）：描述与能力一致；结构化输出请求体含 JSON schema；系统提示带缓存标记；429 / 500 / 401 / 读超时分别映射为 RATE_LIMITED / RETRYABLE / AUTH_FAILED / UNKNOWN_OUTCOME；批量结果乱序时按 `customId` 对应。
  - `AiModelGatewayIntegrationTest`（桩）：
    - `overBudgetRejected`：把 `agent.ai.monthly-budget-usd` 设为 0.01，第一次调用后累计超额 → 第二次调用抛 `AGT_AI_BUDGET_EXHAUSTED`，桩未收到第二次请求，审计行 `outcome = BUDGET_EXHAUSTED`。
    - `everyCallAudited`：一次成功调用后 `agt_ai_call` 一行，`model`、`prompt_code`、`prompt_version`、`input_hash`、`cost_usd` 非空且费用 = token × 单价。
    - `piiVariableBlocked`：变量里带邮箱 → 抛 `AGT_PII_IN_PROMPT`，桩未收到请求。
    - `flagOffNoCall`：开关关闭时调用返回 `AGT_AI_DISABLED`，不发请求。
  - `./mvnw -B -pl app dependency:tree | grep -i anthropic` 无结果（SDK 只在包的 `lib/`）。
  - 待 Claude API 预算上限确认、生产 key 到位后复演：dev 配真实 key、预算设 5 美元，跑一次结构化输出与一次批量，核对审计费用与控制台用量一致；复演前本卡记「对桩通过」。
- **不做**：动作网关与收件箱（N2）；具体技能与角色的提示词（N3、AI1）；评测样例框架（AI1）；多家模型同时路由。
- **并行与冲突**：与 K1、S1、S2 并行。根 `pom.xml`、`app/pom.xml`、`table-owners.yml`、`ArchitectureRules.java` 与 K1、S3；`plugins/pom.xml` 与 K2、S4；`spi/shop-spi-tck` 与 K2、S2（不同包）。
- **待定**：
  - **N1-1 预算与审计放哪个模块。** 主计划在 N2 才建 `modules/agent`，但 N1 就要求「调用预算与审计」，评审页说预算、审计留在平台侧的 AI 模块。推荐 N1 建 `modules/agent` 只含 AI 调用部分，N2 在同一模块增加动作网关与收件箱。
  - **N1-2 统一预算。** 评审页 A9 要求所有外部服务按能力、包、业务身份统一计量并月度汇总进账本费用科目。本卡只做 AI 一项（读写 `agt_ai_budget_month`）；统一计量表与费用科目建议单开一张卡（放在 R 泳道或 S9 之后），本卡不做。
  - **N1-3 默认模型。** AI 自动化页写「轻任务小模型加批量、重任务大模型」。推荐两档：重任务 `claude-opus-5-5`、轻任务 `claude-haiku-5-5`，模型名放 sys_config，你确认 AI 月预算时一并确认。

### N2 动作网关与收件箱（已完成，PR #92）

- **目标**：所有 AI 写操作都登记成动作，经动作网关按「动作 × 业务身份」的级别与限额执行或进入收件箱；人在后台「待我处理」批准、修改、驳回或一键回滚。
- **前置**：N1、R6（业务身份树查询与后台框架）。
- **规格**：AI 自动化页「自动化分级」（四个级别、升级与降级、影子模式、总开关、配置字段表）、「智能体架构 → 组成」（动作网关、收件箱）、「护栏」（权限、双重校验、提示注入、幂等与回滚、审计）；SPI 规范页「业务身份规范 → 编码与继承」（沿身份树查找）。
- **改动范围**：
  - `modules/agent`：`api/ActionRegistry`、`api/ActionGatewayApi`、`api/InboxApi`、`api/ActionPolicyAdminApi`；`domain/ActionLevel`、`domain/ActionPolicyResolver`、`domain/LimitCheck`；`application/ActionGateway`、`application/InboxService`、`application/ShadowRecorder`；`allowedDependencies` 加 `"config :: api"`（业务身份 `BizIdentityApi` 在 platform-config，A2）、`"product :: api"`（示例动作）。
  - 迁移：`V202612229410__agent__action_gateway.sql`（`agt_action_def`、`agt_action_policy`、`agt_action_run`、`agt_inbox_item`、`agt_action_counter`）；`V202612229411__config__agent_gateway_flags.sql`。
  - 事件：`events/src/main/java/com/yuanyuan/events/agent/`（`ActionExecuted`、`ActionRolledBack`、`InboxItemCreated`）。
  - `web/web-admin`：包 `com.yuanyuan.web.admin.agent`（`InboxAdminController` `/api/admin/v1/agent/inbox`、`ActionPolicyAdminController` `/api/admin/v1/agent/policies`）。
  - 权限：`Permissions.AGENT_INBOX = "agent:inbox"`、`AGENT_POLICY = "agent:policy"`（敏感）；`PresetRoles`；迁移 `V202612229412__user__agent_permissions.sql`。
  - 管理后台：`frontend/admin-web/src/pages/agent/InboxPage.tsx`、`PoliciesPage.tsx`；`menu.tsx` 顶层「待我处理」与「平台配置 → 自动化级别」；`router.tsx`。
  - 示例动作 `product.title.update`（实现放 `modules/agent/src/main/java/com/yuanyuan/agent/application/actions/ProductTitleAction.java`，调用 `product` 模块已有的改标题 api；具体方法名以 `modules/product/.../api/OfferSellerApi` / `ProductSubmissionApi` 为准，开工时确认，找不到合适的写入口即停工上报）。
  - 测试：`modules/agent/src/test/java/com/yuanyuan/agent/domain/ActionPolicyResolverTest.java`、`app/src/test/java/com/yuanyuan/ActionGatewayIntegrationTest.java`。
- **步骤**：
  1. 动作注册：`interface AgentAction<I, O>`（`code()`、`Class<I> inputType()`、`LimitSpec limits()`、`ValidationResult validate(I input, BizContext biz)`（代码重算数字、引用对象必须存在）、`DryRunResult dryRun(I)`、`O execute(I, String idempotencyKey)`、`Optional<RollbackHandle> rollbackHandle(O)`、`void rollback(RollbackHandle)`）；Spring bean 启动时登记进 `agt_action_def`（code、名称、是否可回滚、是否对外可见、风险四问的取值）；`ActionRegistry.get(code)`。
  2. 策略表 `agt_action_policy`：`action_code`、`biz_code`、`level`（L0 / L1 / L2 / L3）、`limits JSON`（单次上限、每日次数、每日金额、幅度范围，按动作定义的键）、`shadow TINYINT`、`changed_by`、`changed_at`、`version`；唯一 `(action_code, biz_code)`。`ActionPolicyResolver.resolve(code, biz)`：沿 `BizIdentity.chain()` 从自身到根逐级找第一条，找不到为 L0；只合并到第一条命中（不跨层合并 limits，见待定 N2-1）。
  3. 网关 `ActionGatewayApi.submit(ActionRequest)`（`actionCode`、`BizContext`、`input JSON`、`source`（ROLE:<role> / USER）、`evidence`（依据文本，存哈希与摘要）、`aiCallId`、`idempotencyKey`）：
     - 幂等：`agt_action_run.idempotency_key` 唯一，重复提交返回首次结果。
     - 校验：`validate` 不通过 → 记 REJECTED，不进收件箱。
     - 总开关：feature_flag `agent.suggest-only` 打开时一律按 L0（只记建议进收件箱，标「总开关」）。
     - L0：只写收件箱条目（类型 SUGGESTION，不可「批准即执行」）。
     - L1：`dryRun` 结果与输入写收件箱（类型 PREPARED），状态 PENDING。
     - L2 / L3：查限额（`agt_action_counter`，按 `(action_code, biz_code, 业务日)` 条件累加次数与金额）；超限 → 降为 L1 进收件箱并标「超限额」；在限额内且 `shadow = 1` → 只记 `agt_action_run.status = SHADOWED`（「如果自动执行会做什么」），同时按 L1 进收件箱供人决定，`ShadowRecorder` 记下人的最终决定用于对比；`shadow = 0` → 执行，记回滚句柄，发 `ActionExecuted`，收件箱写一条已执行通知（可一键回滚）。
     - 读外部文本的任务（提示注入护栏）：`ActionRequest.taintedInput = true` 时不得高于 L1。
  4. 收件箱 `InboxApi`：`list(filter)`、`approve(itemId, operatorId)`、`approveWithEdit(itemId, editedInput, operatorId)`（重新 `validate`）、`reject(itemId, reasonCode, operatorId)`（原因码枚举：WRONG、NOT_NOW、POLICY、OTHER）、`batchApprove(itemIds)`、`rollback(runId, operatorId)`；批准时以条件更新 `WHERE status = 'PENDING' AND version = ?` 防重复执行；采纳率统计用字段 `approved_without_edit`。所有操作写审计 `AuditApi`。
  5. 后台页：「待我处理」列表（动作、对象、依据摘要、预期影响、级别来源），批量批准；已执行的自动动作列表带「撤销」；策略页按动作 × 业务身份树显示生效级别与继承来源（只读显示来源，编辑写 `agt_action_policy`，级别变更需 `agent:policy` 且写审计 `changed_by`）；总开关按钮（改 feature_flag `agent.suggest-only`，二次确认）。
  6. 示例动作 `product.title.update`：输入 `(offerId 或 productId, newTitle, reason)`；`validate` 校验长度、禁用词（N2 只做长度与空值，内容红线检查器在 G1）、商品存在；回滚句柄记旧标题；`limits` 键 `perDay`（每日次数）、`perProductPerWeek`（AI 自动化页「每个商品每周最多一次」）。
  7. 开关（`V202612229411`，均 0）：`agent.gateway`（关闭时 `submit` 返回 `AGT_GATEWAY_DISABLED`）、`agent.suggest-only`（总开关，0 = 不强制）。预置策略：`product.title.update` 在 `self.vsmall.2c` 上 L1（迁移写入）。
- **验收**：
  - `ActionPolicyResolverTest`：`dropship.self.vsmall.2c` 未配置时取 `self.vsmall.2c` 的级别；都没有时为 L0；子身份配置覆盖父身份。
  - `ActionGatewayIntegrationTest`（示例动作改商品标题）：
    - `l1GoesToInboxThenApplies`：L1 提交后商品标题未变、收件箱一条 PENDING；批准后标题已改，`agt_action_run.status = EXECUTED`，重复批准不再执行。
    - `l2WithinLimitAppliesAndRollsBack`：L2、`perDay = 2` → 提交即生效并发 `ActionExecuted`；`rollback` 后标题恢复并发 `ActionRolledBack`。
    - `overLimitFallsBackToInbox`：同日第 3 次提交 → 标题未变，收件箱一条带「超限额」标记。
    - `killSwitchMakesAllSuggestOnly`：打开 `agent.suggest-only` 后 L2 提交 → 不执行，收件箱一条 SUGGESTION。
    - `childIdentityInheritsParentLevel`：只在 `self.vsmall.2c` 配 L2，以 `dropship.self.vsmall.2c` 提交 → 按 L2 执行。
    - `idempotentSubmit`：同一 `idempotencyKey` 提交两次，只有一条 run。
    - `shadowRecordsWithoutExecuting`：L2 + `shadow = 1` → 标题未变，run 为 SHADOWED，收件箱有条目；人批准后 `ShadowRecorder` 记一致。
  - 无 `agent:inbox` 的账号访问收件箱接口 403；前端 `InboxPage.test.tsx`（批量批准、撤销按钮）、`PoliciesPage.test.tsx`（继承来源显示）；`npm run test -w admin-web` 与类型检查通过。
- **不做**：升级提示与自动降级的判定（AI2）；具体业务动作接入（AI1）；手机推送；评测样例。
- **并行与冲突**：与 K2、K4、S3 并行。`Permissions.java`、`PresetRoles.java`、`menu.tsx`、`router.tsx` 与 K3、S4、S8（只追加）。
- **待定**：
  - **N2-1 限额是否沿身份树按键合并。** SPI 规范页的配置合并规则是「按键合并、列表整体替换」，AI 自动化页只说「子身份继承」。推荐级别与限额作为一条策略整体继承（不按键合并），避免出现「级别取子、限额取父」的意外组合；如需按键合并再改 `ActionPolicyResolver`。

### N3 第一批读工具与日报

- **目标**：AI 可用的只读工具覆盖订单、商品、库存、工单、报表，返回前脱敏；每天给运营发一封经营摘要邮件，数字来自报表接口，AI 只写解读。
- **前置**：N2。
- **规格**：AI 自动化页「护栏」（个人信息默认不给模型；双重校验：引用必须可查）、「智能体架构 → 组成」（读工具由各模块 api 的查询接口包装、返回前按字段脱敏；收件箱每天一封摘要邮件）、「财务与运维」（经营日报：数字来自报表接口，AI 只写解读，L2）、「护栏 → 降级」（AI 不可用时规则类照常、AI 类停止）。
- **改动范围**：
  - `modules/agent`：`api/ReadToolRegistry`、`application/tools/`（`OrderReadTool`、`ProductReadTool`、`InventoryReadTool`、`CaseReadTool`、`ReportReadTool`）、`domain/ToolOutputRedactor`、`application/DailyDigestJob`；`allowedDependencies` 加 `"trade :: api"`、`"product :: api"`、`"inventory :: api"`、`"cs :: api"`、`"report :: api"`、`"notification :: api"`、`"user :: api"`（取员工收件人）。
  - 提示词 `modules/agent/src/main/resources/prompts/daily-digest/v1.md`；迁移 `V202612229420__agent__prompt_daily_digest.sql`（`agt_prompt` 登记）、`V202612229421__notification__agent_daily_digest_template.sql`（模板 `AGENT_DAILY_DIGEST`，参照 `V202612228901__notification__break_glass_login.sql`）、`V202612229422__config__agent_digest_flags.sql`。
  - 测试：`modules/agent/src/test/java/com/yuanyuan/agent/domain/ToolOutputRedactorTest.java`、`app/src/test/java/com/yuanyuan/AgentReadToolsIntegrationTest.java`、`app/src/test/java/com/yuanyuan/DailyDigestIntegrationTest.java`。
- **步骤**：
  1. 工具形态：`interface ReadTool<Q, R>`（`name()`、`description()`、JSON schema（入参）、`R run(Q query, BizContext biz)`）；输出 record 只含白名单字段；`ReadToolRegistry.forRole(role)` 返回角色可用的工具（写在代码里，AI 自动化页「权限」）。
  2. 五个工具（包装现有查询 api，只读）：
     - `orders.get` / `orders.search`：经 `com.yuanyuan.trade.api.OpsOrderApi`（订单号、状态、金额、商品行、州、邮编前 3 位、时间线），不返回姓名、电话、邮箱、街道地址。
     - `products.get`：经 `ProductBuyerApi`（标题、类目、价格、品牌、GTIN、状态）。
     - `inventory.get`：经 `StockQueryApi.batchGetStock`（各仓可售、是否有货）。
     - `cases.get` / `cases.search`：经 `com.yuanyuan.cs.api.OpsCaseApi`（类型、状态、优先级、SLA、关联订单号；买家留言正文只返回经 `PiiMasker` 处理后的文本，并标 `tainted = true`，供 N2 的提示注入护栏使用）。
     - `reports.dashboard`：经 `com.yuanyuan.report.api.OpsDashboardApi.metrics(today, sellerId)`。
  3. `ToolOutputRedactor`（所有工具出口统一再过一遍）：按字段名黑名单（name、firstName、lastName、email、phone、line1、line2、address、street、zip5 等）删除，字符串值再按 `PiiMasker` 的邮箱、电话、地址规则掩码；被删除或掩码时计数指标 `shop.agent.tool_redacted{tool}`。
  4. 日报任务 `agent.daily-digest`（worker，业务日 America/Los_Angeles 每天 07:00，ShedLock）：
     - 数字：调 `OpsDashboardApi.metrics(昨天, 1)` 取 GMV、订单数、支付成功率、退款率；加收件箱待处理数（N2）、供应链异常工单数（S3 存在时经 `SupplyExceptionApi`，不存在则省略该段）。数字由代码格式化成表格，不经 AI。
     - 解读：开关 `agent.daily-digest.ai` 打开且 `agent.ai` 可用时，把上述数字（不含任何个人信息）交给 `AiCompletionApi.complete`（role = 财务助理，promptCode `daily-digest`，结构化输出 `{highlights: [..], risks: [..]}`），解读里出现的数字必须能在输入里找到，否则丢弃解读（双重校验）。
     - 降级：AI 关闭、超预算（`AGT_AI_BUDGET_EXHAUSTED`）、失败或校验不过时，邮件只含数字表格并注明「本期未生成解读」（资源 key）。
     - 发送：`NotificationSendApi.sendNow`（`recipientType = ADMIN`，模板 `AGENT_DAILY_DIGEST`，`requestId = digest:<业务日>:<员工 id>`），收件人为持有 `agent:inbox` 权限的员工（经 `StaffDirectoryApi` 取，见待定 N3-1）；收件地址只用于本次发送。
  5. 开关（0）：`agent.daily-digest`、`agent.daily-digest.ai`。
- **验收**：
  - `ToolOutputRedactorTest`：构造含姓名、邮箱、电话、街道的输出，过滤后均不存在；嵌套 JSON 与列表也被处理。
  - `AgentReadToolsIntegrationTest`：用真实测试订单（含完整收件信息）调用五个工具，序列化后的 JSON 断言不含测试买家的姓名、邮箱、电话、街道字符串（逐一 `doesNotContain`），且含订单号、金额、州。
  - `DailyDigestIntegrationTest`：
    - `digestNumbersMatchReportApi`：造数据后跑任务，邮件变量里的 GMV、订单数、支付成功率、退款率与同一时刻调用 `OpsDashboardApi.metrics` 的返回值逐项相等。
    - `aiUnavailableSendsNumbersOnly`：`claude-mock` 返回 503（或 `agent.ai` 关闭）→ 邮件照发，只含数字表格与「未生成解读」，无异常。
    - `aiNumbersMustBeGrounded`：桩返回的解读里含一个输入中没有的数字 → 解读被丢弃。
  - 待 Claude API 到位后复演：dev 打开两个开关看一封真实解读邮件，核对数字与后台工作台一致。
- **不做**：写工具与具体动作（AI1）；周报、月报（AI1）；主动巡检（AI1）；对外部购物智能体的结构化数据。
- **并行与冲突**：与 S4、S6、K3 并行。notification 只加一个模板迁移；`modules/agent` 只 N 泳道改。
- **待定**：
  - **N3-1 日报收件人。** PASSPORT 模式下员工与权限来自 Passport（变更 5-#785）。推荐收件人 = 持有 `agent:inbox` 的员工，经 user 模块 `StaffDirectoryApi` 解析；如你只想发给自己，改为 sys_config `agent.daily-digest.recipients`（员工 id 列表）。

---

## S7 在会计答复前后的分界（汇总）

| 阶段 | 能做到 | 开关 |
|---|---|---|
| 答复前 | 科目常量、规则函数与单测；订阅 `SupplierCostIncurred`、`PackageShipped` 写暂存表；补记接口 | `settlement.dropship-cost = 0`：不出任何直发成本凭证，账本与现状一致 |
| 答复后 | 按答复调整科目名与对方科目；打开开关；补记暂存成本；dev 核对试算平衡 | `settlement.dropship-cost = 1` |
| 答复为「不可个别计价」 | 改为虚拟仓也记库存价值（S1 的 `StockValuation` 排除逻辑去掉，供应商成本作为入库单价），S7 规则作废 | 需重新开卡 |

## 待定清单（汇总）

| 编号 | 卡 | 现象 | 推荐 |
|---|---|---|---|
| K1-1 | K1 | 买家站同意层是先同意制（未选择 = 不采集），引流页是退出制，按现状归因基本失效 | 第一方触点按退出制、第三方按先同意制；加入律师清单确认，确认前开关关闭 |
| K1-2 | K1 | 现有 `yy_consent.visitorId` 只在做过选择后才有 | 新增 `yy_aid` Cookie，同意记录时一并以它为 subjectId 记一份 |
| K1-3 | K1 | C1 没定短链后端路径 | `GET /api/buyer/v1/go/{code}`，C1 重写到此 |
| K2-1 | K2 | SPI 能力清单没有「分析」 | 新增 `shop-spi-analytics`，补 SPI 规范页能力清单 |
| K2-2 | K2 | 结算开始、填写地址没有领域事件；游客加购不发 `CartItemAdded` | web-buyer 调分析模块 `ServerEventApi` 写发件箱，不改交易 |
| K2-3 | K2 | 已有 GA4 | 与 PostHog 并存，上线后你决定是否下线 GA4 |
| K3-1 | K3 | 毛利按单要逐单查账本、发货后才有 | 只对已发货订单显示毛利 |
| K3-2 | K3 | 一个父单多个子单 | 按父单问一次，答案写到每个子单 |
| K4-1 | K4 | 引流页把 feed 放 growth（G2 才建） | 放 search 模块，复用 sitemap 链路，改引流页一行 |
| S1-1 | S1 | 库存约定「数量只经本模块 api 变更」与设计「库存订阅 `SupplierStockChanged`」冲突 | 库存提供 `syncSupplierAvailable`，供应链同步调用 |
| S1-2 | S1 | A3 未写 `shipNodeType` 来源 | 用 `WarehouseBrief.type`（S1 新增） |
| S1-3 | S1/S6 | 直发退货入仓会命中虚拟仓 | 售后改用卖家默认仓；总控 2026-11-18 决定并入 S6 |
| S3-1 | S3 | 履约 ↔ 供应链互调会成环 | `fulfillment → supply :: api` 单向，供应链只发事件 |
| S3-2 | S3 | 状态图缺 5 条边 | 按 S3 步骤 3 补边并回写状态图 |
| S3-3 | S3 | 冷静期计时归属 | 沿用履约 `auto_label_at`，供应链不另计时 |
| S6-1 | S6 | `ShipmentCancelRequired` 是 FTC 取消事件，不是取消入口 | 在 `interceptDelivery` 的异步拦截（`pending`）里接供应链 |
| S6-2 | S6 | `OrderAddressChanged` 不带地址 | 在 `updateReceiver` 里同步调用供应链，新增 failReason `SUPPLIER_SUBMITTED` |
| S6-3 | S6 | `AftersaleRefunded` 无原因码 | 供应链经 `AftersaleQueryApi` 取原因 |
| S6-4 | S6 | 直发处理器不能做成业务包 | 留在履约模块，挂在 `dropship.self.vsmall.2c` 上 |
| S7-1 | S7 | 直发成本科目是否单列 | 单列 `DROPSHIP_COGS`（用户 2026-11-21 决定，已实现） |
| N1-1 | N1 | 预算与审计在 N1 就要，但 agent 模块 N2 才建 | N1 建 `modules/agent` 的 AI 部分 |
| N1-2 | N1 | 评审页 A9 要统一外部服务预算 | 本卡只做 AI；统一计量单开一张卡 |
| N1-3 | N1 | 默认模型 | 重任务 `claude-opus-5-5`、轻任务 `claude-haiku-5-5`，放 sys_config |
| N2-1 | N2 | 限额是否沿身份树按键合并 | 策略整体继承，不按键合并 |
| N3-1 | N3 | 日报收件人 | 持有 `agent:inbox` 的员工 |

需要回写设计文档的（任务完成时记入 `docs/design-changes/platform-spi.md` 并同步主文档）：K1-1（引流页「触点采集」）、K2-1（SPI 规范页能力清单）、K4-1（引流页「模块与数据表」）、S1-1 与 S6-1、S6-2（评审页 B1 表、供应链页方向表）、S3-2（采购单状态图）、S6-4（SPI 规范页业务包举例）；主计划波次 3 表格的 S6 行（订阅事件改为拦截与改址的同步调用）、K2 与 S6 与 N1 的前置。
