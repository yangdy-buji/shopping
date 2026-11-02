# 迭代 4：设计变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。决定回写主文档后在此标注。

## 一、已确认的决定

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | 生产环境 | 先写与环境无关的方案：runbook、监控告警、回滚演练、数据初始化在 staging 做实，生产目标定下后只补部署层 | 用户确认（2026-11-02） | 一期实施计划 迭代 4；工程与交付规范 | 待回写 |
| 2 | 告警渠道 | 先接通用 webhook，规则、值班与预案先做；用户提供 Slack / 邮件后验证可达 | 用户确认（2026-11-02） | 非功能与安全基线 | 待回写 |
| 3 | 法律与政策页面 | 按设计起草并标“待律师审阅”，功能开关隐藏、不链接；律师审完替换后开启 | 用户确认（2026-11-02） | 买家端；隐私与合规 | 待回写 |
| 4 | 报表取数 | report 模块开跨模块只读例外（只读查询、白名单表、表归属校验登记例外）；钱货巡检迁 report 并补组合 2、7、8、10 | 用户确认（2026-11-02）；迭代 3 #106 | 总纲 §3 / §11；通知与统计；专题 10 §7 | 待回写 |
| 5 | CMP 与 GA4 | 厂商中立的同意层与 dataLayer，GA4 衡量 ID 为配置默认关闭，遵守 GPC、同意前不加载统计脚本、埋点无个人信息 | 协调人按默认（用户未指定厂商；外部依赖表“GA4 与 CMP 选型”12/11） | 买家端前端架构；隐私与合规 | 待回写 |
| 6 | 压测范围 | 本机做场景脚本、隔离临时环境找瓶颈并修复、防超卖；“压测达标”待类生产环境 | 协调人按默认（本机 12GB 与 dev / staging 共用） | 非功能与安全基线 §压测 | 待回写 |

## 二、实现中的细化与偏差

编号段：前置 #10–#19；切片 1 报表与对账 #20–#39；切片 2 支付加固与安全 #40–#59；切片 3 运维与上线 #60–#79；切片 4 前端合规与质量 #80–#99；切片 5 验收 #100–#119。

### 前置

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 10 | MigrateProfileTest 排除并行替身 | `@TypeExcludeFilters` 排除类名 PendingI*Stubs* 的测试替身 | 迭代 3 PR #43 合并后 main 起不来而 CI 通过：替身被所有 @SpringBootTest 扫描，补上了生产缺失的 Bean | 工程与交付规范 | 待回写 |
| 11 | worker 内存上限 | WORKER_MEM_LIMIT 1024m → 1152m（dev / staging） | 迭代 3 后 worker 常驻约 825 MiB / 1 GiB，压测与新任务会逼近上限 | — | 已决定 |
| 12 | 模块事件监听的死锁重试 | common 新增 `TransientLockRetryInterceptor`，以基础设施角色的 Advisor 织入所有 `@ApplicationModuleListener` 方法，排在异步之后、事务之前：遇死锁或锁等待超时（PessimisticLockingFailureException / SQLTransactionRollbackException）在新事务里最多重试 3 次（50 ms 递增退避加抖动），用尽后照常抛出由 EventPublicationMaintenanceJob 5 分钟后重投；开关 shop.events.listener-retry.enabled | CI 复现：并发处理同一订单的交易监听（售后状态变化与退款 / 履约事件）按不同顺序更新 trade_order 与 order_item 互相死锁，被回滚的一方要等 5 分钟重投；全链路测试偶发失败。去重登记随事务回滚，重试不会重复处理 | 工程与交付规范（事件发布登记） | 待回写 |

### 切片 1 报表与对账

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 20 | 跨模块只读例外的机制 | report 模块内的独立只读连接池 `ReadOnlyDb`（Hikari，readOnly、懒初始化、池 3、查询超时 60 秒；不注册为 DataSource Bean，不影响主数据源与事务）：配置 shop.report.readonly-datasource.*（REPORT_DB_URL / USERNAME / PASSWORD），为空时复用主数据源连接参数，连接一律只读（服务端会话 READ ONLY）；跨模块 SQL 只在 `report.infrastructure.readonly` 包内（`CrossModuleQueries`），白名单 db/readonly-exceptions.yml（19 张表，每张注明用途）；scripts/check-table-owners.py 规则 5：只允许 report 有例外、只读包外仍禁止、只读包内字符串常量不得出现写 / 加锁关键字、白名单表必须是已登记的他模块表（脚本自测 scripts/test_check_table_owners.py 进 CI）；ArchUnit 两条：只有 report 只读包能创建数据源（Hikari / DataSourceBuilder）、只读包只被 report 使用（Modulith 另守住内部包）；集成测试证明只读连接上 UPDATE / INSERT 失败、服务端会话 transaction_read_only = 1、主数据源照常可写 | 用户决定 #4；设计“通知与统计 §7.1”写经结算 / 交易只读 api 取数，总纲 §3 调用矩阵未给 report → settlement / trade / payment，按用户决定改为白名单只读 SQL | 总纲 §3 / §11；通知与统计 §7；工程与交付规范 §2 | 待回写；生产 / staging 只读账号待建（见切片报告） |
| 21 | 财务报表导出方式与口径 | 同步生成 CSV 并直接下载（GET /api/admin/v1/reports/finance/{sales-tax / daily-revenue / ledger-balances}.csv，no-store，响应头 X-Content-SHA256，下载记审计 report:finance:export），不建 report_export_task、不经 S3 预签名与 7 天清理；权限沿用 settlement:read（管理后台 #20“资金与结算”页，财务角色已持有），不新增权限点。口径：州 = 子单收货快照中的州（改地址后为新州）；应税 / 免税按该行（或子单级运费）税额是否大于 0；退款冲回按交易退款账本写入时间的业务日，关单后到账的全额退回不计（从未计入销售）；按日收入与退款以账本为准（入合同负债、转收入、退款冲合同负债 / 收入、退税、现金侧退款），订单侧列商品 / 优惠 / 运费 / 税 / 实付，三项交叉核对（订单实付 ↔ 借 BUYER_RECEIPT_SUSPENSE、订单净额 ↔ 贷 DEFERRED_REVENUE、线上成功退款 ↔ 现金侧借 REFUND_SUSPENSE）；按州税核对 代收 ↔ PAY 贷 SALES_TAX_PAYABLE、冲回 ↔ REFUND / ADJUSTMENT 借 SALES_TAX_PAYABLE；账本科目余额借贷不平时 CSV 导出返回 REPORT_LEDGER_UNBALANCED 并记错误日志（页面禁用下载）。未做：按支付方式拆分（订单侧无支付方式维度，一期只有卡）、每月与 Stripe Tax 报表核对（外部条件：真实测试 key） | 一期单店数据量小，同步生成足够；异步导出需要导出任务表、worker 与对象存储清理任务，收益有限 | 通知与统计 §7.1 | 待回写；请用户复核（口径） |
| 22 | AmountCheckJob 的位置与核对项 | 报表模块任务 report.amount-check（洛杉矶 03:20），经只读例外取交易、支付、结算数据逐笔核对：前一业务日付款的父单 PAY_ORDER_AMOUNT / PAID_AMOUNT / COLLECT_FLOW / LEDGER_RECEIPT / LEDGER_COLLECT；前一业务日成功的退款 REFUND_LEDGER（交易退款账本 − 退货面单费 − 赠品扣减 = 退款单，覆盖 AFTERSALE、PAID_AFTER_CLOSED、ADDRESS_CHANGE）/ REFUND_FLOW / LEDGER_REFUND，DUPLICATE_PAYMENT 单列（退款额 = 被退交易金额、不得退货款交易）；日级 LEDGER_SUSPENSE：BUYER_RECEIPT_SUSPENSE + REFUND_SUSPENSE 合计余额为 0（宽限 10 分钟防跨午夜误报）。差异入 amount_check_diff（报表模块）、错误日志、指标 report.amount-check.diffs / open | 设计放支付模块（“交易提供数据”），但支付不能读交易与账本，交易提供明细需新增 api；按用户决定 #4 放报表模块。两个待匹配科目按合计核对：资金页写“各自日终应为 0”，但关单后到账与重复支付按同页“只经过待匹配科目、自然抵消”只能合计为 0。支付的 reconcile_diff 表尚未建，差异暂不进“支付与退款”待办（TodoCountApi 未接） | 专题 04 §7；支付；资金与结算 §5 / §8 | 待回写；请用户复核 |
| 23 | 钱货巡检迁到报表模块 | 新任务 report.consistency-check（洛杉矶 03:00）与结果表 consistency_diff（设计表名，列与 trade_consistency_diff 相同，迁移复制已有记录）；交易模块的任务、服务、Mapper 与规则删除，trade_consistency_diff 保留（前向兼容：N−1 镜像滚动期间仍可写），确认无回滚需要后另行删除；规则纯函数迁到 report.domain.ConsistencyRules（原测试随迁），补组合 2（按件：未发货仅退款已退件数 + 已出库件数 > 行件数，出库 = 包裹挂交接批次或有揽收且未作废）、9 的支付部分（已退 + 退款中 + 拒付扣回 > 实收）、10（售后 REFUNDED 而退款单缺失或非 SUCCEEDED / OFFLINE_DONE）；候选扩大为当日子单、售后单、发货单或退款单有变化的已付款子单；快照加售后单、相关行与支付交易摘要（无个人信息）；指标改名 report.consistency.*。处置（双人复核）不在本切片 | 用户决定 #4；迭代 3 #106 | 专题 10 §7 | 待回写 |
| 24 | 组合 7、8 的清分事实 | 规则已实现并有单测，取数方传空清分列表：一期只有自营即时到账（settle_account = INTERNAL + INSTANT），结算模块没有清分表（只有账本），“清分 SETTLEABLE”在一期不存在；二期建清分表后在 CrossModuleQueries 补一条只读查询并登记白名单即可生效 | 一期无数据源，避免以账本伪造清分状态 | 专题 10 §3 / §7；资金与结算 §6 | 待回写；请用户确认 |
| 25 | 每日对账差异汇总与连续零差异 | 只读接口 GET /api/admin/v1/reports/reconciliation?businessDay=（缺省前一业务日，settlement:read）与后台“资金与结算 · 每日对账”页；四项 = 钱货巡检差异数、金额差异数、税务补算差异数（order_tax_recalc 当日重算且 diff_amount ≠ 0；仍 PENDING 的不计，staging 未接 Stripe Tax 时永远 PENDING）、事件发布登记超过 5 分钟未完成数（汇总时刻快照）；任务 report.recon-summary（洛杉矶 04:00）写 recon_daily_summary（可重跑覆盖）；连续零差异天数 = 从最近一个已汇总业务日往前逐日连续且四项全为 0 的天数（缺一天即中断）；当天未汇总时接口按当前数据现算并标注 | 上线检查表“staging 连续 5 天零差异” | 一期实施计划 迭代 4；通知与统计 §7 | 待回写 |
| 26 | staging 合成流量 | scripts/ops/synthetic-traffic.py：下单、冷静期取消、退货、满减加券单四个场景，只允许 compose 项目 shop-staging（脚本内固定端口与容器名）；合成目录首次创建后复用（状态文件）并自动补货；每单前只删 pay:fail:* / pay:block:*；工作流 .github/workflows/staging-synthetic.yml（self-hosted runner，每日 15:30 UTC，仓库变量 STAGING_SYNTHETIC_ENABLED = true 才执行定时触发，与 deploy-staging 共用并发组；凭据路径用仓库变量 SYNTHETIC_SECRETS_FILE / SYNTHETIC_TOTP_FILE 配置）；本切片未运行 | 退出标准需要每日有交易数据供巡检 | 一期实施计划 迭代 4 | 待协调人启用 |
| 27 | 事件发布登记的时间比较 | 未完成事件数按 java.sql.Timestamp 参数比较 EVENT_PUBLICATION.publication_date（TIMESTAMP，Modulith 以 Timestamp 写入） | 全链路测试发现 JVM 时区非 UTC 时用 UTC LocalDateTime 比较会偏移数小时，把刚发布的事件算成“超过 5 分钟未完成” | — | 已决定 |
