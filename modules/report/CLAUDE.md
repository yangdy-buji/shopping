# report — 统计报表

> 规格以设计文档为准：`docs/design/01-总纲/12-通知与统计.md`（§7 报表）、`09-资金与结算.md`（账本、对账）、专题 04 §7（金额一致性巡检）、专题 10 §7（钱货互锁巡检）、专题 08（定时任务）。
> 迭代 4 切片 1 实现财务报表、金额与钱货巡检、每日对账汇总；细化与偏差见 `docs/design-changes/iteration-4.md` #20–#27。经营汇总表（report_daily_seller_category）与首页看板尚未实现。

## 职责
统计报表：财务报表与 CSV 导出（按州销售税、按日收入与退款、账本科目余额）、金额一致性巡检（设计 AmountCheckJob）、钱货互锁禁止组合巡检（迁自交易模块）、每日对账差异汇总与连续零差异天数。

## 跨模块只读例外（用户决定 #4；变更 #20）
- 只有本模块可以读其他模块的表，且只能：在 `com.yuanyuan.report.infrastructure.readonly` 包内、用 SELECT、经独立只读数据源 `ReadOnlyDb`、只读 `db/readonly-exceptions.yml` 登记的表（新增表须注明用途并登记设计变更）
- `ReadOnlyDb`：Hikari 连接池（readOnly、懒初始化、池 `REPORT_DB_POOL_SIZE` 默认 3、空闲回收到 0、`max_execution_time` 60 秒），配置 `shop.report.readonly-datasource.url / username / password`（环境变量 `REPORT_DB_URL / REPORT_DB_USERNAME / REPORT_DB_PASSWORD`）；为空时复用主数据源连接参数（dev / test），连接一律只读。不注册为 DataSource Bean
- 守护：`scripts/check-table-owners.py` 规则 5（只读包外禁止、只读包内无写语句、白名单校验；自测 `scripts/test_check_table_owners.py`）、ArchUnit（只有本包能创建数据源、本包只被 report 使用）、Modulith（内部包）、集成测试 `ReportReadOnlyIntegrationTest`（只读连接写失败）
- 自有表（consistency_diff、amount_check_diff、recon_daily_summary）经主数据源 MyBatis `infrastructure/ReportMapper` 读写

## 包结构
- `api`：`FinanceReportApi`（salesTaxByState / dailyRevenue / ledgerBalances / exportCsv）、`ReconciliationApi`（daily）、`ReportError`（REPORT_INVALID_PERIOD、REPORT_LEDGER_UNBALANCED）
- `domain`：纯函数 `ConsistencyRules`（组合 1–12）、`AmountRules`（金额核对项）、`FinanceReports`（报表口径与交叉核对）、`FinanceRows`、`LedgerAccounts`（科目名）、`BusinessDay`、`Csv`
- `application`：`FinanceReportService`、`ConsistencyCheckService`、`AmountCheckService`、`ReconciliationService`、`ReportJobs`（worker）
- `infrastructure`：`ReportMapper`（自有表）；`infrastructure/readonly`：`ReadOnlyDb`、`CrossModuleQueries`（全部跨模块 SQL 的入口）、`ConsistencyQueries`（钱货互锁巡检的候选与事实查询，iteration-5 #890 拆出，入口与 `CANDIDATE_PAGE` 仍在 `CrossModuleQueries`）

## 对外 api
- `FinanceReportApi`：期间为业务日（America/Los_Angeles）[from, to]，最长 366 天；口径见 `FinanceReports` 类注释；CSV 文件名 `{type}_{from}_{to}.csv`、SHA-256；账本借贷不平时导出抛 REPORT_LEDGER_UNBALANCED
- `ReconciliationApi.daily(day)`：四项差异（巡检、金额、税务补算、事件未完成）、是否快照、连续零差异天数与起始日、差异明细（各最多 500 条）、最近 14 天汇总
- 调用方：web-admin `/api/admin/v1/reports`（settlement:read）

## 定时任务（worker，登记在专题 08）
- `report.consistency-check` 洛杉矶 03:00：前一业务日子单 / 售后单 / 发货单 / 退款单有变化的已付款子单 → consistency_diff；指标 report.consistency.violations / report.consistency.open
- `report.amount-check` 洛杉矶 03:20：前一业务日付款父单与成功退款逐笔核对 + 日终待匹配科目 → amount_check_diff；指标 report.amount-check.diffs / report.amount-check.open
- `report.recon-summary` 洛杉矶 04:00：写 recon_daily_summary；指标 report.recon.total-diffs / report.recon.zero-diff-streak

## 测试
- 单测：`domain/ConsistencyRulesTest`（迁自交易，含 2、7、8、9、10）、`domain/AmountRulesTest`、`domain/FinanceReportsTest`（三张报表、交叉核对、借贷不平、CSV 转义）、`application/ReportApplicationTest`（巡检写差异与指标、连续零差异、快照、期间校验与 CSV、任务取前一业务日）、`infrastructure/readonly/ReadOnlyDbTest`
- 集成（app）：`report/infrastructure/readonly/ReportReadOnlyIntegrationTest`（只读连接写失败；按各模块表结构落库的一致 / 不一致订单：组合 2、10、金额差异、报表与对账汇总）；`FulfillmentReturnChainIntegrationTest`（真实链路上巡检、金额巡检零差异，财务报表交叉核对一致、CSV 审计、对账汇总经管理后台接口）；`TradeFlowIntegrationTest#consistencyCheckRecordsForbiddenCombinations`

## 依赖的模块
按总纲 §3 调用矩阵，只能同步调用这些模块的 api 包（`allowedDependencies`，Modulith verify 守护）：config（只读）、user、merchant、channel-messaging。跨模块数据只经上面的只读例外取得，不调用 trade / payment / settlement 的 api。

## 归属的表
登记在 `db/table-owners.yml`（module: report）：consistency_diff、amount_check_diff、recon_daily_summary（V202612211001）。

## 禁止事项
- 只读包之外不访问其他模块的表；只读包内不写任何表、不加锁（不得出现 INSERT / UPDATE / DELETE / FOR UPDATE 等）
- 不访问其他模块的内部包；不得直接访问外部系统；不得调用接口模块（web-*）
- 快照与日志不放个人信息（收货信息只取州）

## 迭代 4 上线前收尾 B（拒付收尾，变更 iteration-4 #135）
- 组合 4：已付款子单关闭时按“退款账本已退 + 拒付扣回（trade_order_dispute 中 LOST / ACCEPTED 的拆分金额）≥ 实付”判定；`ConsistencyRules.Facts` 追加 disputeLost（保留旧构造器），只读白名单登记 trade_order_dispute，巡检快照追加 disputeLost

## review-money（2026-11-02）
- 税务补算差异明细 `CrossModuleQueries.taxRecalcDiffs` 限 `DETAIL_LIMIT` = 500 条；每日汇总改用 `countTaxRecalcDiffs`（COUNT）
- `CrossModuleQueries` 多行 SQL 改为文本块（规范化后 SQL 文本不变）
- 测试 `ReportApplicationTest#summaryCountsAllTaxRecalcDiffsBeyondTheDetailLimit`

## review 跟进 C（2026-11-02，变更 iteration-4 #195）
- `CrossModuleQueries.postings` 与 `taxDayTotals`（取代 taxLines）在 SQL 内按业务日聚合：业务日派生表 `dayBuckets`（边界在 Java 按洛杉矶时区计算，不依赖 MySQL 时区表）JOIN；按州销售税经 `FinanceReports.salesTaxFromTotals`（`salesTax` 行明细入口经 `taxDayTotals` 同口径汇总）
- `consistencyCandidates(from, to, after, limit)` 按子单号游标翻页（`CANDIDATE_PAGE` = 500），`ConsistencyCheckService` 循环取页
- 区间查询用到的归属表索引由各归属模块迁移建立（V202612219101–9103）
- 测试 `infrastructure/readonly/DayBucketsTest`、`ReportApplicationTest#consistencyCandidatesArePagedByOrderNoCursor`；app `ReportReadOnlyIntegrationTest#reportRangeQueriesCanUseTheirIndexes`（EXPLAIN）、`#salesTaxIsBucketedByLosAngelesBusinessDayAcrossDst`

## 一期收尾切片 O（2026-11-03，变更 iteration-4 #383、#386、#387）
- 库存每日对账：`InventoryReconService` + 任务 `report.inventory-recon`（洛杉矶 03:40）；取数 `readonly/InventoryReconQueries`（一个 REPEATABLE READ 只读事务）；规则 `domain/InventoryReconRules`（LEDGER 当日确认，LOCKED / COMMITTED 连续两日确认）；结果表 inventory_recon_diff（`InventoryReconMapper`，V202612222103）；指标 report.inventory.recon.open
- 经营汇总：`DailyAggregateService` 订阅 OrderPaid / AftersaleRefunded（consumed_event report.daily-aggregate）→ report_daily_seller_category / report_daily_buyer（`DailyAggregateMapper`，V202612222104）；分摊规则 `domain/DailyAggregates`；类目与支付单取数 `readonly/DashboardQueries`
- 对外 `OpsDashboardApi.metrics`（工作台：今日 / 近 7 日 GMV、订单数、支付成功率、退款率，逐日与类目下钻）
- `ReportTodoCounts`：CONSISTENCY_DIFF_OPEN、AMOUNT_DIFF_OPEN、INVENTORY_RECON_DIFF
- 只读例外新增：stock、stock_log、delivery_item、product、category
- 测试：`domain/InventoryReconRulesTest`、`domain/DailyAggregatesTest`；app `FulfillmentReturnChainIntegrationTest`（真实链路库存对账零差异、人为差异的确认规则、工作台指标）

## 迭代 5 切片 5A（服务券与数字凭证，变更 iteration-5 #1–#29）
- `ConsistencyRules` 组合 13（虚拟子单关闭却已交付价值或仍有可用权益；全额退款且无进行中售后仍有可用权益）、14（VIRTUAL_SETTLED 完成而权益未到终态；已交付却无发放记录）；组合 5 跳过虚拟完成方式；`Facts.virtual`（`VirtualFact`，22 参构造器保留）
- 只读例外追加 voucher、credential_delivery；巡检候选追加券与凭证有更新的子单
- 测试 `domain/VirtualConsistencyRulesTest`

## 迭代 5 切片 5E（变更 iteration-5 #112，iteration-4 #21 推后项）
- `FinanceReportApi.paymentMethods` / `ReportType.PAYMENT_METHOD`：只读查询 `CrossModuleQueries.payFlowTotals`（pay_flow + pay_order.paid_txn_no 的 pay_transaction.method，派生表后按业务日分桶），纯计算 `FinanceReports.paymentMethods`（收款、退款、手续费净额、拒付净扣回、净额，提现不计）；测试 `domain/FinanceReportsTest#paymentMethodsSplitByDayProviderAndMethod`，SQL 由 app `PayPalFlowIntegrationTest#financeReportSplitsByPaymentMethod` 覆盖

## 用户决定落地 · 切片 D2（2026-11-03，账实核对，变更 iteration-4 #408）
- 库存每日对账追加 VALUATION（键 0 / 0）：INVENTORY_ASSET 余额（ledger_posting）= Σ 自营 (available + locked + committed) × offer_cost.avg_unit_cost，同一只读快照取数（`InventoryReconQueries.Valuation`；只读例外追加 offer_cost）
- 容差 `InventoryReconRules.valuationTolerance` = max(0.01, 0.005 × 计价流水条数 + 0.00005 × Σ 重算次数 × 在手)，向上取 2 位；连续两个业务日才确认（结算异步记账的在途）
- `LedgerAccounts` 补 PURCHASE_PAYABLE / INVENTORY_GAIN_LOSS / OPENING_BALANCE_EQUITY 中文名
- 测试 `domain/InventoryReconRulesTest`（valuation 两例）

## 迭代 6 切片 6A（变更 iteration-5 #134）
- `ConsistencyRules` 组合 15、16、17（`ServiceFact`，23 参构造器保留）；只读例外 service_work_order；测试 `domain/ServiceConsistencyRulesTest`

## 切片 U3（变更 iteration-5 #254）
- `api/TaxNexusApi`（经济关联监控）：`application/TaxNexusService` 复用 `CrossModuleQueries.taxDayTotals`，判定 `domain/TaxNexus`；参数 sys_config tax.nexus.thresholds、tax.registered-states

## 一期剩余功能 G（变更 iteration-5 #541）
- `ReportTodoCounts` 追加 TAX_NEXUS_ATTENTION（接近或达到阈值且未登记的州数，经 TaxNexusApi.monitor）

## UAT 对账修复（2026-11-11，变更 iteration-5 #720–#728）
- 组合 4：`Facts.fulfillmentType`（`FulfillmentType`，旧构造器按实物）；VOUCHER / CREDENTIAL 未交付价值时全额退款关单不算“已出库却关闭”（`ConsistencyRules.virtualClosableAfterIssue`）；测试 `domain/VirtualClosureConsistencyRulesTest`
- `api/ConsistencyReviewApi` + `application/ConsistencyRecheckService`：组合 4 的 OPEN 差异按现行规则复核，不再命中的条件更新 RESOLVED，审计由 web-admin 同事务记录；测试 `application/ConsistencyRecheckServiceTest`
- 依赖追加 fulfillment :: api（只引用 `DeliveryStatus.AWAITING_OUTBOUND`）：`InventoryReconQueries.unshipped` 绑定参数；测试 `infrastructure/readonly/InventoryReconQueriesTest`
- `InventoryReconService.resolveStale`：早于本业务日、本次快照不再出现的 OPEN 差异置 RESOLVED；测试 `application/InventoryReconStaleTest`
- 期初库存估值试算 `api/InventoryValuationApi`（`application/InventoryValuationService`、`domain/OpeningValuation`、`InventoryReconQueries.openingFacts`）；测试 `domain/OpeningValuationTest`
- 错误码 REPORT_RECHECK_UNSUPPORTED、REPORT_OPENING_VALUATION_MISMATCH

## 平台 SPI 计划 A7（变更 platform-spi #64）
- 迁移 V202612229070：report_daily_seller_category、report_daily_buyer 加 `biz_code` 并进主键；来源 OrderPaid / AftersaleRefunded 的 bizCode
- `OpsDashboardApi.metrics(today, sellerId, bizCode)`：按业务身份筛选（含子身份：`biz_code = ? OR LIKE '%.?'`，`DailyAggregateMapper.BIZ_FILTER`）；支付成功率按 pay_order.biz_code 同口径；买家数改读 `countBuyers`（每日去重后相加）
- 存量汇总没有身份（空串），只在不筛选时计入
- 测试 app `BizCodePropagationIntegrationTest#dashboardFiltersByBizIdentitySubtreeAndMetricsCarryTheBizTag`

## 中国站 C0-4（变更 cn-#2、cn-#23）
- `domain.BusinessDay.ZONE` = 站点业务日时区；带 `ZoneId` 的重载只给测试与跨站核对；测试 `domain/BusinessDayZoneTest`（北京时间切日、无夏令时）

## 全局 review 中优先级（变更 iteration-5 #858）
- `CrossModuleQueries.orderTotals` / `refundsPaid` / `taxRefunds` / `recalcs` 在 SQL 内按业务日派生表聚合（每天几行，不再逐单回传）；`OrderTotals.orders`、`RecalcLine.count` 为聚合条数（旧构造器缺省 1），时间字段为业务日起点
- 测试 `domain/FinanceReportsTest#dayAggregatedRowsCountOrdersAndPendingRecalcs`；app `ReportReadOnlyIntegrationTest#reportRangeQueriesCanUseTheirIndexes`（新 SQL 的 EXPLAIN）

## 会员标与测试标（变更 iteration-5 #1056，专题“模型扩展与打标”末节）
- 汇总表 report_daily_seller_category、report_daily_buyer 主键加 `test_order`，测试单分桶累计；`OpsDashboardApi.metrics(…, includeTest)`，其余重载不含测试单
- 测试 `application/DailyAggregateServiceTest`
