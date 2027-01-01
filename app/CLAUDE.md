# shop-app — 可部署应用

> 规格：工程与交付规范 §1、§5、§10；非功能与安全基线 §5。

## 职责
组装全部模块，打包一个镜像。按 Spring profile 以三种角色运行：
- `web`：处理 /api、/open、/webhooks 请求与提交后的事件监听
- `worker`：定时任务（`@Scheduled` + `@SchedulerLock`）、事件发布登记补投（`EventPublicationMaintenanceJob`：按次数退避；补投到 `shop.events.resubmit-give-up-attempts`（缺省 30，0 = 不放弃）次仍未完成的移到死信表 `event_publication_dead`，后台“定时任务 / 事件死信”手动重投；已完成登记每天按批删除。变更 iteration-5 #822，SQL 在 common 的 `EventDeadLetterStore`，指标 `event_publication_dead`，处置见 docs/runbook/incidents.md“事件被放弃（死信）”）
- `migrate`：执行 Flyway 后退出（部署前一次性任务）
- `local`：本地开发叠加，启动时迁移、可读日志、开启 Swagger UI

## 装配
- `SessionConfiguration`：Spring Session（Redis indexed）按 `RequestPaths.of` 规范化后的路径（解码、去分号参数、合并 //，与处理器匹配一致）选择 Cookie：/api/admin → `SHOP_ADMIN_SID`，其余 → `SHOP_SID`（host-only，不设 Domain：www 与 admin 等子域互不共享，docs/runbook/domains.md）
- `app/id`：雪花 id worker 租约（`id_worker_lease`）
- `app/ops`（迭代 4 切片 3，运维指标；docs/runbook/alerting.md）：`JobScheduleMetrics`（worker 启动后按 `@Scheduled` + `@SchedulerLock` 登记心跳周期）、`EventPublicationMetrics`（worker，事件发布登记积压）、`DependencyHealthMetrics`（db / redis / opensearch 健康检查转 `shop_dependency_up`）、`BusinessEventMetrics`（领域事件计数：下单、关单、支付结果、退款结果，普通同步监听、提交后计数）

## 架构测试（在这里跑，因为只有这里的 classpath 有全部模块）
- `ModularityTest`：Modulith verify（含按总纲 §3 调用矩阵配置的 `allowedDependencies`）+ 反例 fixture
- `ArchitectureRulesTest`：ArchUnit 规则 + 反例 fixture（R5 起含「平台模块不得引用任何包里的类」：`com.yuanyuan.plugin|scene|testplugin` 命名空间，fixture `fixture.arch.trade.application.PluginLeak`，platform-spi #238）
- `EventCycleProbeTest`：证明事件放在发布模块内会形成循环、放在契约库 shop-events 则不会（设计变更 A）
- `AppIntegrationTest`：Testcontainers 集成测试、OpenAPI 与提交版本一致
- `ListingProtocolIntegrationTest`：发品协议的协议层端到端（API Key 签发、轮换与吊销、无 Key / 错 Key / 缺 scope、打回定位、幂等与 revision 冲突、转换端口调用、驳回、审核事件回写、技能包下载与校验和）；类目与转换端口、抓图与转存用本类注册的 @Primary 替身（`ListingPortDoubles`），隔离协议层行为
- `ListingCatalogIntegrationTest`：发品协议接入真实商品数据的全链路，不用替身（MySQL + Redis + MinIO，图片由测试内的本地 HTTP 服务提供）：建类目 / 模板 / 品牌 → 签发 API Key → 多变体 Listing 校验打回 → 进入审核（NEW_PRODUCT 产品提交 + DRAFT offer、图片转存、图文净化）→ 运营驳回 → 新版本沿用草稿 → 产品审核通过按 sellerSku 绑定各自变体并回填 → 真实设价与入库 → publish_intent 自动上架 → PUBLISHED；命中产品库 + 品牌已授权的快速通道与 EDIT_SUGGESTION；未授权品牌经提交记录通过后内容审核联动
- `SearchCmsIntegrationTest`：搜索与 CMS 切片端到端（商品数据源用内存替身，只测搜索语义；OpenSearch 容器 `OpenSearchTestContainer` 为 JVM 内单例、堆 256m，测试默认指向不可达地址，不连本机 dev 的 9200）
- `SearchChainIntegrationTest`：切片 4 全链路，不用替身：后台建类目 / 属性模板 / 前台类目 / 产品 / offer → 审核、设价、入库 → 自动上架 → 事件驱动索引 → 买家搜索按关键词 / 前台类目 / 属性筛到 → 改价后价格更新 → 首次全量重建（部署引导）与后台触发重建 → 下架后移除
- `src/test/resources/spring.properties`：测试上下文只缓存 1 个（各测试类容器配置不同、不复用），避免多套容器耗尽 Docker 内存
- `application-test.yml` 排除 Spring Modulith 的 actuator 端点自动配置 `ApplicationModulesEndpointConfiguration`（platform-spi #891，GATE4）：它在每个上下文启动时把模块结构导出成 JSON；同 JVM 第一次创建 Mockito 内联 mock 后 `Object.equals` 被插桩，这一步从约 0.5 秒涨到 4–5 秒。测试不访问 `/actuator/modulith`，模块边界由 `ModularityTest` 守住；新测试类若用 `@SpringBootTest(properties = "spring.autoconfigure.exclude=…")` 会覆盖这条排除，要把它一并写上
- `SharedMySql`（platform-spi #97）：集成测试的 MySQL 一律用 `SharedMySql.database()`（不要再 `new MySQLContainer(...)`）：同一 JVM 只起一个 MySQL 8.4（tmpfs、关 binlog），每个上下文 / 测试类一个独立库 `shop_<n>`，stop 时删库；查元数据用 `DATABASE()`，不要写死库名 `shop`。模板库（platform-spi #932）：`database()` 给的库从 `shop_template` 复制（同 JVM 第一次要库时在模板库上跑一遍 classpath 的迁移，之后每库按表复制约 0.5 秒，替代每个上下文从空库迁移约 3.4 秒），上下文里的 Flyway 只校验；要从空库迁移或按目标版本迁移的测试用 `SharedMySql.emptyDatabase()`（AppIntegrationTest、MigrateProfileTest、PresetRolesTest、两个回填迁移测试）；`-Dshop.test.mysql.template=false` 关闭
- `SharedContainers`（platform-spi #89）：stripe-mock、Mailpit、easypost-mock、MinIO 一律用 `SharedContainers.stripeMock()` / `mailpit()` / `easyPostMock()` / `minio()`（不要再 `new GenericContainer<>(…)`）：同一 JVM 每种一个容器，句柄 stop 不停共享容器；Mailpit 每个句柄首次 start 清空邮件，按收件人查询；MinIO 每个测试类用自己的 bucket。paypal-mock、要暂停容器的用例仍各自起（#88）
- Redis（platform-spi #388）：新测试类的 Redis 一律 `@Bean DataRedisConnectionDetails redis() { return SharedContainers.redis(); }`（不要再 `@ServiceConnection(name = "redis")` + `new GenericContainer<>("redis:…")`）；用 `@DynamicPropertySource` 的写 `static final SharedContainers.RedisDatabase REDIS = SharedContainers.redis();` 再 `REDIS.register(registry)`。同一 JVM 一个 redis（`--databases 1024`），每次调用分配一个不复用的 database 编号；pub/sub（`shop:cache-evict:*`）不分库，会跨上下文送达。要暂停或改造 Redis 本身的用例（RiskIntegrationTest 的 `CLIENT PAUSE`、RedisManagedMode、RedisSlow / RedisDownAtStartup）才自己起容器。共享容器（含 MySQL、OpenSearch）启动失败重试 3 次、就绪等待 2 分钟
- 手动任务轮询 `ManualJobRunner` 间隔可配（`shop.ops.manual-job-poll.interval` / `initial-delay`，缺省 PT10S / PT15S，platform-spi #98）；经手动执行入口跑任务的测试设 PT1S
- `app/ops/OpsMetricsTest`：心跳周期登记（cron 最大间隔、fixedRate / fixedDelay、占位符、无锁不登记）、事件积压查询与缓存、依赖健康映射（含响应式 Redis）、业务事件计数与提交后计数
- `app/SessionConfigurationTest`：分号参数 / 百分号编码 / 重复斜杠的管理后台路径选 SHOP_ADMIN_SID（2026-11-02 review，edge 组）
- `app/id/LeasedIdGeneratorTest`：发号与健康检查共用停止判定（租约被抢、超过安全窗口未续约）
- `app/MigrateProfileTest`：migrate 角色上下文能启动、执行 Flyway、拒绝发号（领域 Bean 的依赖不能只在 web / worker 下可用）
- `AccountFlowIntegrationTest`：账号切片端到端（真实 HTTP + Cookie）：CSRF、验证码限流与注册、地址、新设备“不是我”、员工 TOTP、默认拒绝、停用即下线；迭代 4 切片 4 追加隐私（买家站运行时设置：法律页面开关默认打开（上线前收尾 C）、法律主体默认值 / 地址热调 / 非法邮箱与超长文本不下发、不下发 XSRF、开关与 GA4 ID 热调、游客 Cookie 同意留证且不变不追加、Sec-GPC 强制退出、游客退出请求无需登录与访问请求须登录、登录买家删除请求 45 天 / 回执邮件 / 幂等、同意合并到账号、我的请求）
- `RiskIntegrationTest`：迭代 2 最小风控（MySQL + Redis）：黑名单命中 / 移除 / 重新激活 / 到期读时判定（IP、CARD、ADDRESS）、频率超限 CHALLENGE → BLOCK、requestId 幂等不重复计数、Redis `CLIENT PAUSE` 下按超时 ALLOW 降级、身份键稳定（同一地址不同写法合并）、SEND_OTP 第 21 次 429 RISK_CHALLENGE_REQUIRED 与邮箱域名 403、SIGN_UP 在消费验证码前判定、管理后台 /api/admin/v1/risk（HTTP，含审计）、判定记录 90 天清理任务；不同用例用不同 IP（X-Forwarded-For）与场景隔离计数
- `TradeFlowIntegrationTest`：迭代 2 切片 4 交易主链路（MySQL + Redis，真实 HTTP + Cookie）：游客加购 → 登录合并 → 购物车操作（截断、换规格、留言）→ 结算会话（改地址、改配送方式、版本冲突、不支持 / 无效操作、优惠码）→ 提交并付款（库存预占、幂等、删除购物车行）→ PaySucceeded → 已支付、库存扣减、OrderPaid、订单确认邮件按父单聚合、税务提交 → 多仓拆单（库存替身开关）→ 价格变化提示与重新支付 → 超时关单（未到期、PAYING 顺延、释放库存）→ 关单后到账（PaidAfterClosed、退款账本、说明邮件）→ 买家取消 → 限购阻断与计数 → 管理后台订单查询与限购。商品与价格用 `TradeTestCatalog` 内存替身，运费 / 税 / 营销 / 支付用本类以 @Primary 注册的 `TradeTestDoubles`（`PendingI2StubsTrade` 在真实实现缺席时用同一批替身让各 @SpringBootTest 启动，合并时删除），计价引擎与风控为真实实现；另覆盖赠品行、预估到手价与购物车小计、卖家视角查询、提交结果查询、付款风控 BLOCK、预占换仓按价格变化处理
  迭代 3 切片 4 追加（Order 20–24）：支付成功同事务建履约单（收件信息、行快照）→ 发货（PackageShipped / OrderShipped）→ SHIPPED 与完成截止、发货转收入凭证借贷平衡与后台收入确认查询 → 签收（行 signed_at、Delivered 文案）→ 物流异常暂停 / 恢复、售后同步暂停 / 恢复、自动完成与 OrderCompleted → 完成后整单退款（refund_status FULL、结算冲收入、税务冲回、幂等）；付款后冷静期取消（OrderCancelRequested、幂等）→ 交付前全额退款关单（结算冲合同负债）→ 关单后到达的发货事件不覆盖；改地址（试算、修改、地址密文、旧版本冲突、差额退款 → 退款账本 TAX、OrderAdjustmentRefunded、ADJUSTMENT 凭证、出库后不可改）；运营强制关单、代改地址、代取消、延后与代为完成（原因必填、审计）；禁止组合巡检（组合 4、重跑幂等）。履约尚未实现的契约方法由 `PendingI3StubsSettleTrade`（BeanPostProcessor 包装 FulfillmentApi）应答，合并切片 1 后删除
  2026-11-02 review 追加：Order 8 关单后到账退款以新事件 id 再投递（监听完成、账本与已退不重复）；Order 25 同一子单两笔退款并发写账本（A 未提交时 B 写入，refunded_amount = 账本合计，回归 RefundLedger 行锁）
  切片 5 追加：税务补算（引擎估算时留 PENDING、恢复后按父单重算记差异并提交、管理后台 /settlement/tax-recalc 报表）、计数校正（两轮确认后修正待付款配额与限购计数、在途变化不修正、保留过期时间）
- `TradeChainIntegrationTest`：迭代 2 退出标准全链路，不用任何替身（MySQL + Redis + stripe-mock v0.206.0 + Mailpit 容器，先断言各协作接口的 Bean 都是真实实现）：后台建两仓（NJ、TX）、两个商品（各自的款）、设价、A 只入 NJ / B 只入 TX、固定运费模板 → 买家 OTP 登录（验证码从 Mailpit 读）、加购、结算（科罗拉多州基础税率降级计税与零售配送费、运费按重量分摊）→ 多仓拆单提交、两仓预占、付款时限 15 分钟 → stripe-mock 收银台（同步确认为固定样例 → FAILED）→ 用 webhook 密钥自签 payment_intent.succeeded → 已支付、两仓扣减、OrderPaid ×2、确认邮件（真实 SMTP）→ 账本经后台接口逐笔核对（父单收款 = 应付；每张子单合同负债 = 商品与运费净额、应交销售税 = 税 + 州规定费用、借贷平衡、待匹配收款抵消为 0）、估算子单不提交税务并登记补算；另一单经 sys_config 把 trade.pay-timeout 调短后由真实的 PayTimeoutCloseJob（worker 角色 Bean，测试按同一类创建实例调用）关单 → 两仓释放、OrderClosed ×2、待付款配额回减、支付单 CLOSED；各模块事件监听全部完成（搜索监听除外，未启动 OpenSearch），计数校正无差异
- `CatalogFlowIntegrationTest` / `PriceFlowIntegrationTest`：商品（类目到上架、自动上架、审核、封禁）与价格（设价、护栏、审批、限时价、快照）各自的端到端（价格与库存用可控替身）
- `ProductChainIntegrationTest`：切片 2 全链路，不用替身：offer → 库存建 0 库存行 → 内容审核 → 设价 → 入库 → 自动上架 → 类目护栏 → 库存列表按标题搜索；切片 5 买家详情（同一上下文、游客无 Cookie）：详情返回价格与可售、no-cache → 后台改价即时生效 → 限时价与 MSRP 划线 → 隐藏价格 → 变体参数与路由判定 → 下架缺货 → 停产 DISCONTINUED → 封禁 410
- `InventoryFlowIntegrationTest`：库存切片端到端：OfferChanged 建 0 库存行（幂等）、管理后台调整单与安全库存（HTTP）、预占 / 扣减 / 出库 / 回补 / 补发 / 释放与幂等、防悬挂、并发预占不超卖
- `MultiWarehouseFreightIntegrationTest`：迭代 2 切片 1 多仓与运费端到端，不用替身：邮编所属州与分区（查表 / 距离退化）→ 管理后台建仓（幂等、编码冲突、配送区域、默认仓不可停用）→ 新仓首次入库建行 → previewSourcing 整单优先、拆仓、按州排除 → sourceAndLock 多仓预占（重放、不足、12 并发不超卖）→ 改派（LOCKED、扣减后改派回原仓、目标仓不足、事件）→ 规则链发布（版本冲突、非法规则）、单笔与历史模拟、选仓日志 → 运费模板与 calculateFreight 多分组（州规则、不配送、加急、多模板、商家配送、停用回退默认）→ estimateDelivery（截单、备货、假日、多仓取最晚）→ 仓库修改（版本冲突）、服务能力、停用 / 启用仓库切换 offer 级有货（StockChanged）→ 日均销量汇总
- `PaymentFlowIntegrationTest`：支付切片端到端（MySQL + Redis + stripe-mock v0.206.0 容器，不连真实 Stripe）：收银台经 stripe-mock（创建 / inspect / 确认 / 查询 / 取消 / 退款）、自签 webhook 推进 PAID 与 PaySucceeded、错误签名 400、重放 DUPLICATE、乱序（succeeded 先于 processing / failed）、金额不一致、账本（COLLECT + 按子单 OrderPaid 借贷平衡、合同负债、后台账本接口）、tryClose 与到账竞态（关单后到账自动退款且不发 PaySucceeded、与 PaidAfterClosed 只退一次、墓碑、OrderClosed 兜底）、重复支付退款、令牌篡改 / 过期、风控 BLOCK / CHALLENGE、失败计数要求人机验证、退款幂等与超额、兜底查询 / 补拉 / 事件重试
- `FulfillmentFlowIntegrationTest`：迭代 3 切片 1 履约（MySQL + Redis + 从 deploy/docker/easypost-mock 构建的模拟服务容器，不连真实 EasyPost；Mailpit 不用，邮件用捕获替身）：fulfill 幂等与冷静期 → 自动打单（worker 任务经 createBean 创建后直接调用）→ 发货中心列表、合并打印 PDF → 扫码出库（库存 SHIP、PackageShipped、OrderShipped、发货邮件）→ 交接单 → 轨迹 webhook（自签 X-Hmac-Signature；揽收、签收、OrderDelivered、重放、错签 400）→ 买家物流接口；打单失败分类（余额不足退避、地址无效 / 缺重量转人工）、改地址重打、人工批量打单覆盖称重、作废与退费回传、费用调整；售后暂停 / 恢复、按行拦截、补发；退货面单首扫与签收（邮编不一致风控）、自寄与运单号冒用、作废退货面单、理赔回填；改地址风控暂停与解除；FTC 延迟（同意、取消、视为同意、须明确同意到期自动取消）；异常 / 恢复、退回发件人与仓库收回、丢件与轮询找回、48 小时告警、作废重试；已付关单取消；商家配送手工发货 / 改运单号 / CSV 导入 / 无揽收检查；发货设置接口
- `PromotionIntegrationTest`：迭代 3 切片 2 营销（MySQL + Redis，真实实现，按 sellerId 隔离场景）：领券幂等与每人限领 → 专题示例的满减 + 券试算分摊（7.27 / 2.73、3.64 / 1.36）→ lock 比对与重放 → 核销 → 部分退款记分摊、整单全额退款返还券与 CouponReturned、统计净优惠；关单释放（券、预算、墓碑）与作废；6 并发 lock 不超预算与 80% 告警；通用码校验 → 提交兑换 → 关单作废回减、我的券兑换幂等、一次性码批次与停用；包邮与运费券二选一；赔付券幂等与 365 天、单张补发与名单批次、付款时按支付方式身份复核；新客券与生命周期（OrderPaid → ACTIVE、新客名额转 USED）
- `TradeChainIntegrationTest` 追加（迭代 3 切片 2）：后台建满减与券模板 → 买家商品页领券 → 结算页自动选券（coupon 组件）→ 提交与 webhook 付款 → 金额明细 ORDER_PROMO / COUPON 来源与出资方、子单折扣与应付、券 USED、预算已用
- `CsFlowIntegrationTest`：迭代 3 切片 5 客服（MySQL + Redis，真实 cs / channel-open / promotion / settlement，不用替身）：/webhooks/support/stub 签名 webhook → 收件箱 → ChannelTicketEvent → 按买家令牌建 CHAT 工单并绑定、提交后回写工单号（support_tool_call_log）；重放 DUPLICATE、错签名 / 过期时间戳 / 无签名 / 未知工具 400；坐席外部回复记首次响应；外部工具侧栏签名请求 200（脱敏、审计 cs:sidebar:tool-view）与无签名 401；关闭会话结案。站内咨询幂等 → 认领 → 内部备注不发 CaseReplied、回复发 → 等待买家 → 买家回复恢复（requestId 幂等）→ 结案 CaseResolved → 评价；系统转客服幂等。赔付主链路：$50 安抚 → 第 2 级（发起人不能审、额度不足）→ 审批 → 营销赔付券（COMP:赔付单号，面额 = 金额）→ CompensationPaid → 结算凭证（借 COMPENSATION_EXPENSE 贷 COMPENSATION_COUPON_LIABILITY；赔付券幂等）→ 买家改人工打款（券作废）→ 财务登记不重发；$250 第 3 级双人复核；$10 第 1 级创建即发；人工打款首次登记发 Paid 且 couponId 为空、凭证贷 PLATFORM_BANK；驳回。转派、重开、关联订单校验、撤回（不发结案事件）、关闭后不能赔付
- `TaxPromotionIntegrationTest`：迭代 2 切片 2（MySQL + Redis + stripe-mock v0.206.0）：开关关闭时按种子州基础税率降级估算、打标与 CO 零售配送费、免税州；运行参数热调税率立即生效、降级关闭即拒绝；开关打开后请求被 stripe-mock 接受、固定响应不一致则降级；commit 落库与幂等；reverse 部分 / 整笔 / 幂等 / 行不符 / 未提交；营销空实现 lock 幂等、release 墓碑后拒绝、getUsage

- `AftersaleFlowIntegrationTest`（迭代 3 切片 3，MySQL + Redis）：订单按交易表结构落库，可退余额经交易真实的 TradeInternalApi；履约 / 营销 / 库存 / 支付用 `AftersaleTestDoubles`（@Primary 包装真实实现）；覆盖未发货仅退款（拦截成功 / 部分失败 / 全部失败 / 待回执与超时）、冷静期取消与运费全退、交易退款账本与关单、退货（预付面单、首扫即退、补验收回补、自寄、签收风控、验收调低、退款失败 / 线下 / 重试）、免退货、撤销作废面单、验收非原物与滥用名单解除、政策外审核（试算四层上限、拒绝、修改重提、追加运费）、INR（自动 / 转客服 / 过早）、丢件选择补发与无货转退款、找回、退回发件人、系统事件与免审资格、赠品扣减与自动验收、代客与强制退款、拒付暂停、超时配置
- `AftersaleChainIntegrationTest`（MySQL + Redis + stripe-mock + Mailpit，真实 HTTP）：冷静期内一键取消 → 售后系统单拦截 → stripe-mock 原路退款 → 子单关闭、库存释放、支付单已退 = 实付，自签 refund.updated 重放不重复；美式退货：政策内自动批准、预付面单、退货签收、后台队列 / 试算 / 验收 → 退款 → 退货入库回补可售；代客创建、拒绝、联系客服、撤销
- `FulfillmentReturnChainIntegrationTest`（迭代 3 退出标准全链路，切片 6；不用替身，先断言各协作接口为真实实现；MySQL + Redis + stripe-mock + Mailpit + easypost-mock 容器）：B 冷静期内一键取消 → 售后拦截（发货单 INTERCEPTED、从未买面单）→ stripe-mock 退款 → 子单 CLOSED / ALL_REFUNDED、库存释放、收入未确认且合同负债冲为 0；A 发货设置冷静期经后台调为 0 → 自动打单任务（easypost-mock 面单）→ 后台扫码出库（SHIP 流水、OrderShipped、合同负债转收入）→ 轨迹 webhook（模拟服务推进 + 自签）签收 → 政策内自动批准退货、预付面单 → 退货揽收（超过首扫即退上限，不退款）→ 退货签收（签收地 = 退货仓）→ 验收可二次销售 → 退款 = 行金额明细之和、回补可售、退款冲收入；C 满减 + 券（范围限定本类商品）→ 部分退货（2 件退 1 件）退款 = 行金额明细 × 1/2 向下取整（独立计算）、优惠组件按比例拆回、营销记已退分摊、券仍 USED、首扫即退后补验收回补；最后钱货互锁巡检零差异、当日分录借贷平衡、事件发布登记无未完成项。每个场景一个新买家（避免退款率风控影响后续场景）
- `DisputeChainIntegrationTest`（迭代 4 切片 2，MySQL + Redis + stripe-mock + Mailpit，真实 HTTP；只把税务 reverse 换成记录代理，其余全部真实实现）：A 未出库拒付（自签 charge.dispute.created 含扣款与拒付费余额交易）→ 拒付单、暂停退款、DISPUTE / FEE 流水 → 发货单 dispute_hold（人工打单 DISPUTE_HOLD、拒付暂停队列）、交易拒付台账与暂停（付款后取消不可用）、凭证 DISPUTE_HOLD / DISPUTE_FEE、运营邮件、重放 DUPLICATE → 后台列表、证据草稿（非法字段 400）、接受拒付同一人复核 403、经 stripe-mock 提交证据（提交后不可改）→ 败诉：dispute_lost_amount、解除暂停、DISPUTE_LOSS + SALES_TAX_PAYABLE 冲回 = 子单税、税务 reverse（拒付号-1，行税额之和 = 子单税）、发货单仍拦截；C 问询（不扣款不发事件）→ 正式拒付 → 欺诈预警（拒付中转人工）→ 胜诉 DISPUTE_REVERSAL、解除发货拦截与交易暂停；E 未出库欺诈预警 → OrderCancelRequested(EARLY_FRAUD_WARNING) → 售后拦截后 stripe-mock 退款、子单关闭；D 已出库欺诈预警 → EFW_MANUAL_REVIEW、重放只处理一次；渠道层 queryDispute / 暂存证据 / acceptDispute 对 stripe-mock 的调用形态；DISPUTE_HOLD 余额为 0、当日分录借贷平衡
- `SecuritySelfCheckIntegrationTest`（迭代 4 切片 2 渗透自查回归，MySQL + Redis + Mailpit；三个 webhook 与工具侧栏密钥配置为空）：空密钥 webhook 一律 400 / 侧栏 401；接口安全头（HTTPS 时 HSTS）；CSRF 豁免只精确匹配侧栏路径；管理员 TOTP 重放 401、预置会话 id 不被采用且登录换新会话、同一邮箱超过 10 次 429；买家越权访问他人地址 / 服务单 / 订单 / 售后 404；以上过程日志无邮箱、电话、街道明文（OutputCapture）。清单与结论见 `docs/security/iteration-4-selfcheck.md`
- `AftersaleFlowIntegrationTest` 追加（迭代 4）：拒付暂停中的售后单收到 DisputeClosed 后解除并重新发起退款

- 迭代 4 切片 1：`report/infrastructure/readonly/ReportReadOnlyIntegrationTest`（MySQL + Redis）：报表只读数据源上 UPDATE / INSERT 失败、服务端会话只读、主数据源可写；按交易 / 支付 / 售后 / 履约 / 结算表结构落库一致与不一致两组订单 → 钱货巡检只命中组合 2、10 且重跑幂等、金额巡检只报不一致父单（COLLECT_FLOW、LEDGER_RECEIPT）且幂等、按州销售税与按日收入的口径与交叉核对（缺账暴露为差额）、账本科目余额与 CSV、对账汇总快照。`FulfillmentReturnChainIntegrationTest` 追加：报表模块巡检与金额巡检零差异、对账汇总零差异、管理后台财务报表交叉核对全部一致、CSV 下载（审计、摘要头）、参数校验 400 / 404、对账接口。`TradeFlowIntegrationTest` 的禁止组合巡检改用报表模块服务与 consistency_diff。`ArchitectureRulesTest` 追加只读数据源两条规则的反例（fixture.arch.trade.infrastructure.SneakyReportReader）

- 迭代 4 上线前收尾 A（变更 iteration-4 #120–#123）：`RiskIntegrationTest#spoofedForwardedHeadersCannotChangeTheClientIp`（伪造左侧 X-Forwarded-For 与 Forwarded 不改变识别的 IP；测试客户端在回环 = 可信代理，单值 X-Forwarded-For 即客户端）；`ListingProtocolIntegrationTest` 追加经可信网关时基址按 X-Forwarded-Host / Proto 推导；`ListingCatalogIntegrationTest#evidenceObjectsArePrivateAndReadableOnlyThroughShortLivedSignedUrls`（MinIO：匿名读凭证 403、商品图片 200、签名 GET 200、旧整桶公开策略被启动时收紧）；`AftersaleFlowIntegrationTest#cancellationBeforeShipmentDoesNotCountTowardsRefundRate`（先冷静期取消再退货仍首扫即退、发货后退款照常计入）、`#forceRefundAboveThresholdNeedsASecondReviewer`（累计超阈值待复核、拆单不绕过、本人不能复核、通过执行、驳回、旧入口拒绝）、`#forceRefundReviewOverHttpIsAuditedAndRejectsSelfReview`（真实 HTTP 两名管理员、403、审计）
- 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #130–#136）：`DisputeChainIntegrationTest` 场景 A 追加用户风控打标（chargeback_risk_event）、举证截止前 3 天提醒（worker 任务经 createBean 调用两次只发一封运营邮件）、生成证据草稿（只补空字段 / 覆盖模式、审计）、败诉后未出库子单取消（发货单 INTERCEPTED、库存回可售与分配 RELEASED、子单 CLOSED / DISPUTE_LOST / refund_status CHARGEBACK、退款账本不动、合同负债冲到 DISPUTE_LOSS 余额为 0、买家详情、该子单巡检零差异）；`RiskIntegrationTest#chargebackHistoryRaisesPaymentRisk`（拒付 + 预警 BLOCK、单次拒付放行加分、同父单只计一次、只影响付款确认、无 userId 不记、重放不重复）；`app/ops/OpsMetricsTest` 追加拒付计数指标
- 全面 review（2026-11-02，reverse 组）：`AftersaleFlowIntegrationTest#concurrentForceRefundsOnOneOrderCannotBypassTheReviewThreshold`（同一订单两笔强制退款并发：第二笔等第一笔提交后读到累计 300 → PENDING，不再双双 AUTO_APPROVED）、`#simultaneousForceRefundsOnAnOrderWithAnExistingAnchorDoNotDeadlock`（已有锚点行时 3 笔同时到达不死锁）、`#forceRefundAcceptsEmptyDescriptionAndReviewRemark`（说明与复核备注为空不再 500）
- 迭代 4 上线前收尾 E（域名配置化，变更 iteration-4 #170–#179）：`AccountFlowIntegrationTest` 买家登录与员工登录的 `Set-Cookie` 均不含 `Domain`（host-only）。网关域名虚拟主机的回归在 `scripts/ops/gateway-domain-check.sh`（Docker，回显上游），推导逻辑单测 `scripts/test_deploy_domains.py`

- 全面 review（2026-11-02，fulfillment 组）：`FulfillmentFlowIntegrationTest#pollingWithoutNewEventsKeepsTheQuietClockForLostDetection`（兜底轮询无新轨迹不刷新 last_track_at，随后判丢件）；`InventoryFlowIntegrationTest#releaseUnshippedFreesOriginalAndReshipAllocationsOfTheSameItem`（拒付败诉释放原单 + 补发同一 item / 仓的未出库数量、一条流水、幂等）
- review 跟进 D（变更 iteration-4 #200–#205）：`FulfillmentFlowIntegrationTest#sellerDeliveryManualShippingAndPickupCheck` 追加发货数量超限 422 `FUL_SHIP_QUANTITY_INVALID` 与小写承运商筛选；`AccountFlowIntegrationTest` 断言注册写入 `user.terms_version`（sys_config site.legal.terms-version）；`TradeFlowIntegrationTest` 断言下单写入 `parent_order.terms_version`；`OpenApiConfiguration` 为分页 size 参数补说明（admin / open 100、买家列表 50）

- review 跟进 C（2026-11-02，变更 iteration-4 #190–#197）：`AccountFlowIntegrationTest#sendNowInsideATransactionSendsOnlyAfterCommitAndOnce`（事务内发信提交后才发、回滚不发不留日志、再调用不重复）；`AftersaleFlowIntegrationTest#labelBoughtWhileTheBuyerCancelsIsVoidedWithoutBlockingTheCancel`（买面单期间撤销不被行锁挡住、回写阶段作废）与 Order 10 追加支付拒绝重试恢复 refund_status；`RiskIntegrationTest#concurrentAssessWithTheSameRequestIdCountsOnce`（8 线程同一 requestId 计数只 +1）；`report/infrastructure/readonly/ReportReadOnlyIntegrationTest#reportRangeQueriesCanUseTheirIndexes`（EXPLAIN possible_keys）、`#salesTaxIsBucketedByLosAngelesBusinessDayAcrossDst`。Semgrep 自定义规则 `.semgrep/`（`semgrep --test .semgrep/<规则>.yml` 自测）
- review 跟进 C 残余风险（变更 iteration-4 #240、#241）：`AftersaleFlowIntegrationTest#concurrentLabelRequestsBuyTheLabelOnlyOnce`（首次购买失败释放占位；两个请求同时查看面单只买一次、另一个返回生成中；未过期占位挡住购买、过期后接管）、`#stuckRefundRetryIsReconciledByTheCompensationJob`（重试占位后进程退出：未超阈值不动、超阈值补调 retryRefund、支付在途不重复、重开后又失败置 FAILED、支付已成功推进到 REFUNDED）

- review 跟进 B 资金正确性（2026-11-02，变更 iteration-4 #180–#188）：`PaymentFlowIntegrationTest` 以 @Primary 注册 `ChannelPaymentOverrides`（默认委托 stripe-mock，用例注入 stripe-mock 无法表达的渠道状态：requires_action、取消时恰好成功、退款错误；记录退款调用时是否仍在事务作用域内）；Order 9 放弃的 3DS（截止前 / 窗口内 PAYING、截止 + 10 分钟取消并关单、requires_payment_method 立即取消、渠道处理中不取消、取消与到账竞态 PaySucceeded 只一次）；Order 10 再次发起支付替换陈旧尝试（含刚提交不打断、取消时成功 / 渠道不可用不新建）；Order 11 调用方事务内 refund / retryRefund 提交后才调渠道、回滚后由兜底补发；Order 12 退款异常（渠道已退不释放额度、兜底不重发、后台列表与处理（不允许动作 400、备注必填、重复处理 409、审计）、退避与超限转人工后重新提交成功、成功后又失败登记且重放只一次）
- 提示文案 I18N（变更 iteration-4 #236）：`MessageResourceGuardTest`——全部 ErrorCode 枚举值在 `i18n/messages.properties` 有条目且英文与 defaultMessage 逐字一致、代码中引用的 key 存在、每个计价警告码有文案、语言文件 key 与占位符一致
- 提示文案 I18N 第二阶段 Y 组（#275、#277）：`ValidationMessageI18nTest`（Bean Validation 字段消息经同一 messageSource、按 Locale 切换）、`MessageResourceDuplicateKeyTest`（资源文件同一 key 只能登记一次）

- 一期收尾切片 U（变更 iteration-4 #300–#325）：`PrivacyRightsIntegrationTest`（人机验证开启，siteverify 指向本类启动的本地桩：一次性邮箱发码挑战与令牌放行、challenge_passed 回写；公开隐私接口限频与退出合并；游客联系表单（挑战、GUEST 工单、加密联系方式、回执不含正文、幂等）；站内信事件写入 / 未读数 / 已读 / 越权；访问请求派发 → 三模块回执 → 自动完成 → 下载导出 / 越权 404；注销 → ACCOUNT_CLOSED → 去标识化 / 会话失效 / 工单匿名化 / 豁免模块保留 / 同邮箱重新注册；法律保留跳过删除、延期一次、驳回与审计；改邮箱两步验证 → 通知原邮箱 → 撤销恢复 / 令牌一次性；合并身份退款风险；worker 任务：到期提醒只发一次且延期后再提醒、用户留存清理（法律保留跳过、同意证据只删被取代的）、客服工单 2 年匿名化（工单保留跳过）、站内信 180 天）；`RiskIntegrationTest#signalsOnlyRecordReasonsWhenHumanVerificationIsOff`；`AccountFlowIntegrationTest` 的登录买家请求改用更正（删除会去标识化账号）

- 迭代 5 切片 5B（变更 iteration-5 #30–#57）：`ReviewFlowIntegrationTest`（MySQL + Redis + MinIO，真实实现）：OrderCompleted → 资格（赠品行不生成、重放不重复）→ 发布 / 同款更新与历史版本 / 追评 → 个人信息进人工队列（1 星与 5 星同结果）、待办计数、不通过与原因 → 激励判定 → 删除；带图（私有 403 → 通过后公开、EXIF 去除、原件删除）、公开接口筛选与排序、投票、举报不自动隐藏、商家回复、隐私删除；邀评每单一封、更新评价模板、退出令牌（真实 HTTP + CSRF）、资格到期。`PrivacyRightsIntegrationTest` 的处理模块追加 product
- 迭代 5 切片 5D（变更 iteration-5 #80–#99）：`ComplaintReportIntegrationTest`（MySQL + Redis；只把交易订单只读接口换成 Mockito 替身，offer 行直接落库）：投诉建单校验（订单归属、订单行、证据键前缀、查重）→ 判定（COMPLAINT_RULING 第 3 级双人复核后发券、offer BANNED、ComplaintRuled、重放与拒绝）；DMCA 公开表单（缺要素 400、IP_NOTICE + 法律保留、回执）→ 下架只记本通知封禁的 offer → 反通知（要素、密文、等待期）→ 未到期 CS_RESTORE_NOT_DUE → 提醒任务只提醒一次 → 恢复只解封本通知的 offer（OFF_SHELF）→ 解除法律保留；起诉后 CS_RESTORE_BLOCKED 与维持；游客违禁举报驳回与限频 429；2 年留存匿名化投诉描述、保留裁决

- 迭代 5 切片 5E：`PayPalFlowIntegrationTest`（MySQL + Redis + 从 deploy/docker/paypal-mock 构建的模拟服务容器，不连真实 PayPal）：收银台选项（金额超出路由上限不展示）→ 落单前建 PayPal 订单（custom_id 为 HMAC、幂等）→ 模拟批准 → startPayment(PAYPAL) → prepare 绑定 → capture → PAID、PaySucceeded 一次、COLLECT 与 FEE（3.98）→ 模拟服务投递记录原样转发 /webhooks/paypal 经 verify-webhook-signature 验签（PUBLISHED / 重放 DUPLICATE / 篡改 400）→ 部分退款按 capture（REFUND 流水、webhook 幂等、超额拒绝）→ 别人的 / 未批准 / 不存在 / 金额不一致（不扣款、尝试作废）/ 已用过的订单拒绝 → 资金来源被拒 FAILED 后重新批准成功（同一付款人身份相同）→ 日对账（Transaction Search 明细与流水 3 行全部对平）→ 正式拒付（暂停退款、DISPUTE 流水）→ 卖家胜诉（解除、DISPUTE_REVERSAL）→ 补拉去重 → 财务报表按支付方式（合计与 CSV）；`ChannelPaymentOverrides` 追加 isReady / clientConfig / 钱包订单委托与 `realFetch`
- 迭代 5 切片 5E：`TradeChainIntegrationTest` Order 6（追加 paypal-mock 容器）：买家真实 HTTP 结算选 PayPal → 收银台选项 → `checkout/sessions/{sid}/paypal-order`（旧 token 409）→ 模拟批准 → submit(PAYPAL) 同步 SUCCEEDED → PAID / WAIT_SHIP、详情“PayPal”→ 付款风控身份写入父单、合并身份按 PAYPAL 规范化登记在 CARD 类；`FulfillmentReturnChainIntegrationTest` 追加按支付方式报表接口与 CSV

## 规则
- 平台 SPI 计划 R1（变更 platform-spi #200–#212）：依赖 `shop-spi-runtime`（`SpiInvoker`、包目录 `shop.spi.plugins-dir` = `SHOP_PLUGINS_DIR`，缺省 `/app/plugins`，健康检查 `spiPlugins`）。`spi/SpiRuntimeIsolationIntegrationTest`（MySQL + Redis）：带 `spi/test-plugins` 的四个包启动——两个包各带 java-semver 不同版本各自返回自己的版本、慢包超时为 `UNKNOWN_OUTCOME` 且其他包同时的调用不受影响、非关键包初始化失败不阻止启动且健康检查显示 FAILED、`dropship.self.vsmall.2c` 取到只绑在 `vsmall.2c` 上的提供方、`shop.spi.calls` 带 plugin 与 biz 标签；另覆盖熔断与未发出标记、调用期间的类加载器与 MDC、包里的业务扩展沿身份链选中。测试包与模板包（R2，platform-spi #215）以 test 范围、`type=zip`、排除全部传递依赖接入，`maven-dependency-plugin` 在 process-test-resources 解压到 `target/test-plugins` 作为测试的 `SHOP_PLUGINS_DIR`，不进 app 的 classpath；zip 在 package 阶段才挂上，所以跑 app 测试用 `verify`（只到 test 阶段的 reactor 构建解析不到）。镜像：`Dockerfile` 把 `plugins/` 下的包收集到 `/app/plugins`（`scripts/collect-plugins.sh`，R2 #217）
- 平台 SPI 计划 M2（变更 platform-spi #880–#889）：客服工具通用桩接入包 `shop-plugin-support-stub` 以 test 范围 zip 解压进 `target/payment-plugins`（与支付、税务接入包、场景包同目录）。`spi/support/SupportToolIntegrationTest`（MySQL + Redis）：新旧 webhook 路径共用收件箱、两条路径上的验签失败、连接不存在、出站经包记 STUBBED、侧栏、停用包后 503；`channel/open/infrastructure/StubSupportProviderTest`（由 channel-open 搬来，断言不变，同名测试替身经真实运行时与接入包）。
- 不在本模块写业务代码；只放装配、角色配置与跨模块的基础设施任务。
- 新定时任务一律加 `@SchedulerLock` 与 `JobHeartbeat.success(job)`，并登记到专题“超时与定时任务”。

## 迭代 5 切片 5C（2026-11-03，变更 iteration-5 #60–#73）
- `ListingProtocolIntegrationTest#mcpServerExposesTheSameProtocolWithPerToolScopes`：MCP 协议级（401 + 质询头、版本协商、202 / 405 / 400 / 403、-32700 / -32601 / -32602、tools/list、逐工具 scope、validate → submit（client_type = MCP）→ status → list → withdraw、入口幂等、版本冲突、限频工具错误、发现文件）
- `AftersaleFlowIntegrationTest#productRecallReachesBuyersAndOpensReturnlessRecallRemedies`：ProductRecallOpened → 交易触达（两轮扫描）→ 售后召回行（未出库自动退款、已出库可领取）→ 站内信 PRODUCT_RECALL → 领取 REFUND / REPLACE / REPAIR → 看板统计
- `CatalogFlowIntegrationTest` 召回段：管理后台发起与结束召回、买家公开公告
- 新定时任务 trade.recall-notice（worker）已由 JobScheduleMetrics 自动登记心跳；演示脚本 `scripts/demo/iteration-5/recall.py`

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `VirtualGoodsChainIntegrationTest`（MySQL + Redis + stripe-mock + Mailpit，真实 HTTP，不用替身）：门店与券 / 凭证商品、凭证导入（去重、批次幂等、库里只有密文）→ 服务券发券（文案、邮件）→ 动态核销码（篡改拒绝）→ 核销台查券、核销幂等、单次上限、撤销、备用码 + 手机后 4 位 → 退剩余次数金额与券次数 → 子单 VIRTUAL_SETTLED；未核销全额退款关单；凭证二次验证查看后完成、已查看转客服；未查看退款作废、池售罄结算阻断、发放失败进异常队列后人工重试；服务券到期自动退款（经反射调 worker 的 VirtualLifecycle）

- 迭代 6 切片 6C（变更 iteration-5 #170–#175）：`FulfillmentReturnChainIntegrationTest` Order 6 FTC 二次延迟全链路（真实售后与 stripe-mock）：登录态首次同意 → 二次通知（截止 = 旧期限、Mailpit 邮件带免登录链接）→ 打开链接只读、伪造 404、旧 seq 令牌 409 → 经链接同意后取消 → 全额退款；不回复 → 截止后 409 → 任务自动取消并全额退款；后台结果与来源

## 波次 1 遗留修复 W1F（变更 iteration-5 #180–#189）
- `AppIntegrationTest#openApiSchemaNamesAreUniqueWithinEachGroup`（`OpenApiSchemaNames` 收集器）：同一分组内同 schema 名的不同 DTO 即失败
- `ComplaintReportIntegrationTest#adminEndpointsEnforcePermissionsOverRealHttp`、留存任务断言证据对象删除（ObjectStorage 用替身）；`VirtualGoodsChainIntegrationTest` 追加超时只告警、过期退款转客服、查券限频（Order 99，放最后）；`AftersaleFlowIntegrationTest` 追加单纯封禁、REPLACE 同意后到 RESHIPPED；`InventoryFlowIntegrationTest` 追加期初权限

## 迭代 6 切片 6A（变更 iteration-5 #120–#139）
- `ServiceAppointmentChainIntegrationTest`（MySQL + Redis + stripe-mock + Mailpit，真实 HTTP）：服务方资质与启用、商品页覆盖 → 送装一体（未选时段阻断、HOLD_SLOT 原地续期、提交续期、付款转预订与自动派单、提货、代录完工、签收与解除 SERVICE_PENDING）→ 未付款关单释放时段 → 签收后预约、改约、24 小时限制、两次爽约 FAILED 自动退服务费 → 买家取消服务 → 主商品退款联动（工单取消、联动单、子单关闭、运费全退）→ 质量问题 redoService 与再次退款 → 60 天未预约取消退费；主商品签收由测试发布 OrderDelivered（本类不起 easypost-mock）

## 波次 3 切片 U1（变更 iteration-5 #200–#213）
- `BuyerAssetIntegrationTest`（MySQL + Redis，真实 HTTP，商品、价格、库存全真实，邮件用捕获替身）：收藏与标灰、上限；最近浏览（同意、合并、200 条、清空、公开卡片）；到货通知（真实盘点触发 StockChanged、按订阅顺序分批、售罄停止、乱序、再到货、一次一封、重新订阅第二封、未同意营销也发、页脚与一键退订、下架不发重新上架继续、退订与重新订阅、撤回营销同意）；隐私导出与注销；留存（法律保留跳过）

## 切片 U3（变更 iteration-5 #240–#241）
- `app/ops/JobCatalog`（worker 启动时登记任务清单，手动执行白名单 MANUAL_ALLOWED）、`JobRunAdvisorConfiguration`（拦截 @SchedulerLock 方法回写运行结果；排在 ShedLock 之内）、`ManualJobRunner`（认领并按同名锁执行手动请求；system.job-run-purge）。**新定时任务要手动执行须加入白名单**
- 测试：`app/ops/ManualJobRunnerTest`（真实 ShedLock 代理：没拿到锁不记录、同锁、SKIPPED、失败类名）；`AdminContentOpsIntegrationTest`（真实 HTTP：任务大盘、帮助中心版本、通知模板与映射、流程查看、MSRP 队列、税务配置、发品指标）

## 波次 2 遗留修复 W2F（变更 iteration-5 #280–#289）
- `AppIntegrationTest#committedOpenApiSpecsAreUpToDate` 比对文本（键序、格式、内容任一漂移都失败）；写出模式与 `generate.mjs` 逐字节相同；`springdoc.writer-with-order-by-keys: true`
- `ServiceAppointmentChainIntegrationTest` 追加 MinIO + easypost-mock，主商品真实签收、改地址、未提货转快递、旧机回收、INCLUDED、换服务方、已完工与部分件数联动、6 个定时任务入口（`createBean(ServiceJobs.class)`）、完工照片上传与隐私、12 个模板内容、弃购

## 验收修复 A（变更 iteration-5 #300–#306）
- 集成测试里的事件记录器一律用 `RecordedAfterCommit`（提交后记录），不要用普通 `@EventListener`：后者在发布方事务提交前收到事件，立刻读库读到旧值
- Redis 测试容器统一带 `--notify-keyspace-events Egx`（应用不再 CONFIG SET）。`RedisManagedMode` / `RedisDownAtStartup` / `RedisSlowAtStartup`（`DelayingTcpProxy`）；`SearchWriteBlockedIntegrationTest`；`notification/application/NotificationRetryIntegrationTest`

## 验收修复 B（变更 iteration-5 #320–#349）
- `app/ops/JobCatalog.MANUAL_DENIED`：不开放手动执行的任务与理由；`app/ops/ScheduledJobGuardTest`（每个 @Scheduled 有唯一锁、上报心跳、有手动决定）、`app/ops/SysConfigSeedGuardTest`（种子 = 代码默认、代码读的键有种子或声明不开放）；`PrivacyRightsIntegrationTest#dataInventoryFieldsAreRealColumns`；`VirtualGoodsChainIntegrationTest` Order 8、9（撤销核销）

## 功能验证 D（变更 iteration-5 #396）
- `notification/application/NotificationMailpitIntegrationTest`（真实 SMTP + Mailpit）：dev 上不能真实触发的通知（TRACKING_NOT_ACTIVATED、PACKAGE_LOST_CHOICE、PAYMENT_ACTION_REQUIRED），模板、占位符、收件人、无敏感信息

## 功能收尾 E（变更 iteration-5 #410–#416）
- `NotificationMailpitIntegrationTest` 追加 CASE_SLA_ESCALATED 发运营邮箱（shop.notification.ops-email）
- `AdminGovernanceHttpIntegrationTest`（MySQL + Redis，真实 HTTP）：队列与时限、规则库、巡检处置、标签退役与批量：权限 403 / 401、参数 400、版本 409、审计
- `TradeChainIntegrationTest` Order 8：换规格保留属性；改必选后购物车提示、CONFIRM 阻断、结算页与购物车补选、值被撤下、整个属性被撤下
- `AftersaleChainIntegrationTest` Order 3：plat.final_sale 的买家资格与申请；`TagsRulesSlaIntegrationTest` Order 13：配送默认值进快照、规则库损坏回退；`ListingCatalogIntegrationTest`：类目必备警示进 spec 与校验器；`FulfillmentFlowIntegrationTest`：作业指引在拆分、改仓、补发时带上；`ServiceAppointmentChainIntegrationTest`：去掉全部服务写库

## 非功能收尾 N（变更 iteration-5 #454）
- `EventListenerExecutionConfiguration`（AsyncConfigurer）：@ApplicationModuleListener 的执行器，SimpleAsyncTaskExecutor 虚拟线程 + `ListenerConcurrencyLimit`，上限 `shop.events.listener-concurrency`（0 = 连接池的一半）
- `EventListenerConcurrencyIntegrationTest`：连接池 4、等连接 250 毫秒，真实监听器峰值不超上限、全部完成；同参数有无上限的超时数对比

## 中国站 C0-1（变更 cn-#3、#5、#19）
- `application.yml`：`shop.biz.site-identity: vsmall.2c` 显式设置；根 `2c` 只留 `scenes`，全部能力绑定在站点身份上（`vsmall.2c`）。测试里覆盖能力绑定写 `shop.biz.identities[vsmall.2c]…`，不要写 `[2c]`
- `app/site/SiteIdentityCheck` + `SiteIdentityStartupCheck`（SmartInitializingSingleton，Flyway 之后、接请求之前，web / worker 都执行）：站点身份已配置、已登记且启用；站点子树内每个启用的可下单身份 payment / logistics / tax 提供方非空且连接可解析；只校验配置、不含 `2b`。测试 `site/SiteIdentityCheckTest`
- `site/SiteBindingsSnapshotTest`：美国站 5 个身份合并后的能力配置基线 `src/test/resources/site/us-effective-config.txt`；改绑定时同步改基线并在 PR 说明

## 中国站 C1-1（变更 cn-#25）
- `site/SiteInitService` + `SiteInitRunner`（profile `site-init`，命令角色，`shop.site-init.*`）：启用本站点子树、停用其他站点与 `disable-roots` 子树、关开关、写站点参数；幂等，审计 SYSTEM / 0
- `site/SiteZoneResidueCheck`（web / worker）：站点时区不是洛杉矶时，配置残留拒绝启动、仓库 / 门店残留记 ERROR
- `application-cn.yml`：中国站站点参数与 `vsshop.2c` 绑定；`scripts/cn/init-site.sh`
- 测试：`site/SiteInitPlanTest`；`cnsite/CnSiteIntegrationTest` 只在 surefire 执行 `cn-site-test`（单独 JVM，`shop.test.cn-site=true`）

## 中国站 C3-1a（变更 cn-#29）
- `site-init` 末尾调 payment `PaymentRouteSiteApi.alignToCurrency(站点币种)`：启用本站币种的支付路由、停用其余，每行记审计 `payment:route:update`；`CnSiteIntegrationTest` 断言 USD 路由停用、CNY 路由启用

## 中国站 C3-1b（变更 cn-#30）
- `application-cn.yml`：`shop.channel.payment.providers` 加 wechatpay；`vsshop.2c` 支付绑定连接 `wechatpay-main`（`WECHATPAY_*` 环境变量与三项 secrets，见 `docs/runbook/cn-wechatpay.md`）
- `app/pom.xml` 三处登记 `shop-plugin-payment-wechatpay`（与 `scripts/ci/change_scope.py` 的 `DEFAULT_LOADED_PLUGINS` 一致）
- `CnSiteIntegrationTest#wechatPayCallbacksAreVerifiedDecryptedAndInboxedOnce`：测试时生成密钥，签名回调进收件箱、重放只记一次、伪造拒收

## 中国站 C3-2（变更 cn-#32）
- `application-cn.yml`：`shop.channel.payment.providers` 加 alipay；`vsshop.2c` 支付绑定连接 `alipay-main`（`ALIPAY_*` 环境变量与两项 secrets，见 `docs/runbook/cn-alipay.md`）
- `app/pom.xml` 三处登记 `shop-plugin-payment-alipay`（与 `scripts/ci/change_scope.py` 一致）；测试桩 `cnsite/AlipayStub`

## 中国站 C3-3a（变更 cn-#33）
- `application-cn.yml`：`shop.channel.logistics.providers: kdniao`；`vsshop.2c` 物流绑定 `kdniao` 连接 `kdniao-sf`（`KDNIAO_*` 环境变量与 secrets，见 `docs/runbook/cn-kdniao.md`）；`app/pom.xml` 三处登记 `shop-plugin-logistics-kdniao`（与 `scripts/ci/change_scope.py` 一致）
- 顺丰（cn-#126）：`shop.channel.logistics.providers: kdniao,sf`，第一个是当前提供方；`vsshop.2c` 加连接 `sf-open`（`SF_*` 与 secrets，见 `docs/runbook/cn-sf.md`）；`app/pom.xml` 三处登记 `shop-plugin-logistics-sf`
- C3-4b（cn-#38）：`application-cn.yml` 的 `vsshop.2c` 绑定 `invoice: [nuonuo]`，连接 `nuonuo-main`（`NUONUO_*` 环境变量与 secrets，见 `docs/runbook/cn-tax-invoice.md`）；`app/pom.xml` 三处登记 `shop-plugin-invoice-nuonuo`（与 `scripts/ci/change_scope.py` 一致）；ArchitectureRules 加「电子发票契约只经 channel-tax 调用」；中国站整链 `nuonuoIssuesAnInvoiceOnceAndQueriesIt`（进程内诺诺桩验签）。

- 事件死信与分批清理（变更 iteration-5 #822）：`app/job/EventPublicationGiveUpTest`（放弃批次与每轮上限、0 = 不放弃、清理按批循环与时间预算）、`app/job/EventDeadLetterIntegrationTest`（MySQL + Redis：到上限的登记移入死信、没到上限与正在投递的不动、重投回登记表且次数为 0、重复重投不重复插入、再次放弃更新同一行、已完成登记与已重投痕迹按批清理）；`app/job/EventPublicationBackoffTest` 构造参数随之更新

## 技术表到期删除（变更 iteration-5 #842）
- `app/job/ConsumedEventRetentionJob`（worker，`events.consumed-retention`）：consumed_event 满 `events.consumed.retention-days`（缺省 30，不低于 7）天分批删除，分批逻辑 common `RetentionPurge`；`JobCatalog.MANUAL_DENIED` 已登记。测试 `app/job/ConsumedEventRetentionJobTest`、`EventDeadLetterIntegrationTest#technicalTablesArePurgedAfterTheirRetention`（同时在 MySQL 上验证 channel_event、supply_inbox 的删除语句）

## 事件登记过期与监听器优雅停机（review 2026-12-21 S4）
- `application.yml` 的 `spring.modulith.events.staleness` 加 `published` / `resubmitted`（缺省 PT15M，`EVENT_STALE_PUBLISHED` / `EVENT_STALE_RESUBMITTED`）；`processing` 缺省 PT10M（`EVENT_STALE_PROCESSING`，慢通道模型调用 + 排队不被运行中补投，iteration-5 #1040）：进程在监听器开跑前退出留下的 PUBLISHED / RESUBMITTED 被标成 FAILED，由 worker 补投（Modulith 2.1 的补投只取 FAILED 或状态为空的登记）
- `EventListenerExecutionConfiguration.ListenerShutdown`（SmartLifecycle，阶段在 Web 服务器停止之后）：停机时缺省通道先跑完排队的监听器（连续两次在跑 + 排队为 0 才算排空）、慢通道排队的不再开跑，再等在跑的结束，共用 `shop.events.shutdown-await`（缺省 PT10S，留在 compose stop_grace_period 45 秒内）；compose 传 `EVENT_STALE_*`
- 停止后再启动（测试框架暂停再启用缓存的上下文）：`ListenerShutdown.start()` 复位各通道的停止标志（`resumeStarting`），否则监听器不再开跑（iteration-5 #1039）
- 测试：`app/job/EventPublicationStalenessIntegrationTest`（MySQL + Redis：停在 PUBLISHED / RESUBMITTED 20 分钟的登记经过期检查与补投后监听器再执行、登记完成）、`app/EventListenerShutdownTest`（含真实装配：关闭上下文时缺省通道排队的也跑完）、common `ListenerConcurrencyLimitTest#stopStartingLetsRunningTasksFinishAndDropsQueuedOnes`

## 同城即时配送接入包（变更 cn-#170）
- `app/pom.xml` 三处登记 `shop-plugin-instant-kdniao`（与 `scripts/ci/change_scope.py` 一致）；绑定与连接 `kdniao-instant-main` 在 `application-cn.yml`；`ArchitectureRules` 两条：契约只经 channel-logistics、`InstantDeliveryApi` 只给 fulfillment
