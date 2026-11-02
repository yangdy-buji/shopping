# shop-app — 可部署应用

> 规格：工程与交付规范 §1、§5、§10；非功能与安全基线 §5。

## 职责
组装全部模块，打包一个镜像。按 Spring profile 以三种角色运行：
- `web`：处理 /api、/open、/webhooks 请求与提交后的事件监听
- `worker`：定时任务（`@Scheduled` + `@SchedulerLock`）、事件发布登记补投（`EventPublicationMaintenanceJob`）
- `migrate`：执行 Flyway 后退出（部署前一次性任务）
- `local`：本地开发叠加，启动时迁移、可读日志、开启 Swagger UI

## 装配
- `SessionConfiguration`：Spring Session（Redis indexed）按路径选择 Cookie：/api/admin → `SHOP_ADMIN_SID`，其余 → `SHOP_SID`
- `app/id`：雪花 id worker 租约（`id_worker_lease`）
- `app/ops`（迭代 4 切片 3，运维指标；docs/runbook/alerting.md）：`JobScheduleMetrics`（worker 启动后按 `@Scheduled` + `@SchedulerLock` 登记心跳周期）、`EventPublicationMetrics`（worker，事件发布登记积压）、`DependencyHealthMetrics`（db / redis / opensearch 健康检查转 `shop_dependency_up`）、`BusinessEventMetrics`（领域事件计数：下单、关单、支付结果、退款结果，普通同步监听、提交后计数）

## 架构测试（在这里跑，因为只有这里的 classpath 有全部模块）
- `ModularityTest`：Modulith verify（含按总纲 §3 调用矩阵配置的 `allowedDependencies`）+ 反例 fixture
- `ArchitectureRulesTest`：ArchUnit 规则 + 反例 fixture
- `EventCycleProbeTest`：证明事件放在发布模块内会形成循环、放在契约库 shop-events 则不会（设计变更 A）
- `AppIntegrationTest`：Testcontainers 集成测试、OpenAPI 与提交版本一致
- `ListingProtocolIntegrationTest`：发品协议的协议层端到端（API Key 签发、轮换与吊销、无 Key / 错 Key / 缺 scope、打回定位、幂等与 revision 冲突、转换端口调用、驳回、审核事件回写、技能包下载与校验和）；类目与转换端口、抓图与转存用本类注册的 @Primary 替身（`ListingPortDoubles`），隔离协议层行为
- `ListingCatalogIntegrationTest`：发品协议接入真实商品数据的全链路，不用替身（MySQL + Redis + MinIO，图片由测试内的本地 HTTP 服务提供）：建类目 / 模板 / 品牌 → 签发 API Key → 多变体 Listing 校验打回 → 进入审核（NEW_PRODUCT 产品提交 + DRAFT offer、图片转存、图文净化）→ 运营驳回 → 新版本沿用草稿 → 产品审核通过按 sellerSku 绑定各自变体并回填 → 真实设价与入库 → publish_intent 自动上架 → PUBLISHED；命中产品库 + 品牌已授权的快速通道与 EDIT_SUGGESTION；未授权品牌经提交记录通过后内容审核联动
- `SearchCmsIntegrationTest`：搜索与 CMS 切片端到端（商品数据源用内存替身，只测搜索语义；OpenSearch 容器 `OpenSearchTestContainer` 为 JVM 内单例、堆 256m，测试默认指向不可达地址，不连本机 dev 的 9200）
- `SearchChainIntegrationTest`：切片 4 全链路，不用替身：后台建类目 / 属性模板 / 前台类目 / 产品 / offer → 审核、设价、入库 → 自动上架 → 事件驱动索引 → 买家搜索按关键词 / 前台类目 / 属性筛到 → 改价后价格更新 → 首次全量重建（部署引导）与后台触发重建 → 下架后移除
- `src/test/resources/spring.properties`：测试上下文只缓存 1 个（各测试类容器配置不同、不复用），避免多套容器耗尽 Docker 内存
- `app/ops/OpsMetricsTest`：心跳周期登记（cron 最大间隔、fixedRate / fixedDelay、占位符、无锁不登记）、事件积压查询与缓存、依赖健康映射（含响应式 Redis）、业务事件计数与提交后计数
- `app/MigrateProfileTest`：migrate 角色上下文能启动、执行 Flyway、拒绝发号（领域 Bean 的依赖不能只在 web / worker 下可用）
- `AccountFlowIntegrationTest`：账号切片端到端（真实 HTTP + Cookie）：CSRF、验证码限流与注册、地址、新设备“不是我”、员工 TOTP、默认拒绝、停用即下线；迭代 4 切片 4 追加隐私（买家站运行时设置：法律页面开关默认打开（上线前收尾 C）、法律主体默认值 / 地址热调 / 非法邮箱与超长文本不下发、不下发 XSRF、开关与 GA4 ID 热调、游客 Cookie 同意留证且不变不追加、Sec-GPC 强制退出、游客退出请求无需登录与访问请求须登录、登录买家删除请求 45 天 / 回执邮件 / 幂等、同意合并到账号、我的请求）
- `RiskIntegrationTest`：迭代 2 最小风控（MySQL + Redis）：黑名单命中 / 移除 / 重新激活 / 到期读时判定（IP、CARD、ADDRESS）、频率超限 CHALLENGE → BLOCK、requestId 幂等不重复计数、Redis `CLIENT PAUSE` 下按超时 ALLOW 降级、身份键稳定（同一地址不同写法合并）、SEND_OTP 第 21 次 429 RISK_CHALLENGE_REQUIRED 与邮箱域名 403、SIGN_UP 在消费验证码前判定、管理后台 /api/admin/v1/risk（HTTP，含审计）、判定记录 90 天清理任务；不同用例用不同 IP（X-Forwarded-For）与场景隔离计数
- `TradeFlowIntegrationTest`：迭代 2 切片 4 交易主链路（MySQL + Redis，真实 HTTP + Cookie）：游客加购 → 登录合并 → 购物车操作（截断、换规格、留言）→ 结算会话（改地址、改配送方式、版本冲突、不支持 / 无效操作、优惠码）→ 提交并付款（库存预占、幂等、删除购物车行）→ PaySucceeded → 已支付、库存扣减、OrderPaid、订单确认邮件按父单聚合、税务提交 → 多仓拆单（库存替身开关）→ 价格变化提示与重新支付 → 超时关单（未到期、PAYING 顺延、释放库存）→ 关单后到账（PaidAfterClosed、退款账本、说明邮件）→ 买家取消 → 限购阻断与计数 → 管理后台订单查询与限购。商品与价格用 `TradeTestCatalog` 内存替身，运费 / 税 / 营销 / 支付用本类以 @Primary 注册的 `TradeTestDoubles`（`PendingI2StubsTrade` 在真实实现缺席时用同一批替身让各 @SpringBootTest 启动，合并时删除），计价引擎与风控为真实实现；另覆盖赠品行、预估到手价与购物车小计、卖家视角查询、提交结果查询、付款风控 BLOCK、预占换仓按价格变化处理
  迭代 3 切片 4 追加（Order 20–24）：支付成功同事务建履约单（收件信息、行快照）→ 发货（PackageShipped / OrderShipped）→ SHIPPED 与完成截止、发货转收入凭证借贷平衡与后台收入确认查询 → 签收（行 signed_at、Delivered 文案）→ 物流异常暂停 / 恢复、售后同步暂停 / 恢复、自动完成与 OrderCompleted → 完成后整单退款（refund_status FULL、结算冲收入、税务冲回、幂等）；付款后冷静期取消（OrderCancelRequested、幂等）→ 交付前全额退款关单（结算冲合同负债）→ 关单后到达的发货事件不覆盖；改地址（试算、修改、地址密文、旧版本冲突、差额退款 → 退款账本 TAX、OrderAdjustmentRefunded、ADJUSTMENT 凭证、出库后不可改）；运营强制关单、代改地址、代取消、延后与代为完成（原因必填、审计）；禁止组合巡检（组合 4、重跑幂等）。履约尚未实现的契约方法由 `PendingI3StubsSettleTrade`（BeanPostProcessor 包装 FulfillmentApi）应答，合并切片 1 后删除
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

- 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #130–#136）：`DisputeChainIntegrationTest` 场景 A 追加用户风控打标（chargeback_risk_event）、举证截止前 3 天提醒（worker 任务经 createBean 调用两次只发一封运营邮件）、生成证据草稿（只补空字段 / 覆盖模式、审计）、败诉后未出库子单取消（发货单 INTERCEPTED、库存回可售与分配 RELEASED、子单 CLOSED / DISPUTE_LOST / refund_status CHARGEBACK、退款账本不动、合同负债冲到 DISPUTE_LOSS 余额为 0、买家详情、该子单巡检零差异）；`RiskIntegrationTest#chargebackHistoryRaisesPaymentRisk`（拒付 + 预警 BLOCK、单次拒付放行加分、同父单只计一次、只影响付款确认、无 userId 不记、重放不重复）；`app/ops/OpsMetricsTest` 追加拒付计数指标

## 规则
- 不在本模块写业务代码；只放装配、角色配置与跨模块的基础设施任务。
- 新定时任务一律加 `@SchedulerLock` 与 `JobHeartbeat.success(job)`，并登记到专题“超时与定时任务”。
