package com.yuanyuan.report.infrastructure.readonly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.report.api.ConsistencyReviewApi;
import com.yuanyuan.report.api.FinanceReportApi;
import com.yuanyuan.report.api.FinanceReportApi.Granularity;
import com.yuanyuan.report.api.InventoryValuationApi;
import com.yuanyuan.report.api.ReconciliationApi;
import com.yuanyuan.report.application.AmountCheckService;
import com.yuanyuan.report.application.ConsistencyCheckService;
import com.yuanyuan.report.application.ReconciliationService;
import com.yuanyuan.report.domain.AmountRules;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.InventoryReconRules;
import com.yuanyuan.settlement.api.InventoryOpeningApi;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 报表模块跨模块只读例外（用户决定 #4；迭代 4 切片 1）：只读连接上写操作失败、只读查询可用；按交易 / 支付 / 售后 / 履约 / 结算表结构直接落库的
 * 一致与不一致两组订单，验证钱货互锁巡检（组合 2、10 及无误报）、金额一致性巡检（逐笔核对与重跑幂等）、财务报表口径与交叉核对、每日对账汇总。
 * 真实链路上的零差异见 FulfillmentReturnChainIntegrationTest。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReportReadOnlyIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    ReadOnlyDb readOnly;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ConsistencyCheckService consistency;

    @Autowired
    AmountCheckService amount;

    @Autowired
    ReconciliationService reconciliation;

    @Autowired
    FinanceReportApi finance;

    @Autowired
    Clock clock;

    @Autowired
    InventoryReconQueries inventoryRecon;

    @Autowired
    InventoryValuationApi valuation;

    @Autowired
    InventoryOpeningApi opening;

    @Autowired
    ConsistencyReviewApi review;

    LocalDate today;
    LocalDateTime now;

    @BeforeAll
    void seed() {
        today = BusinessDay.of(clock.instant());
        // 种子时间取“一分钟前”，但不早于今天业务日的开始：洛杉矶午夜后一分钟内运行时，一分钟前落在前一个业务日，
        // 按 today 查询的巡检与报表会查不到种子数据（门禁 2026-12-06 00:03 PST 曾因此失败）
        java.time.Instant seedAt = clock.instant().minusSeconds(60);
        if (seedAt.isBefore(BusinessDay.start(today))) {
            seedAt = BusinessDay.start(today);
        }
        now = LocalDateTime.ofInstant(seedAt, ZoneOffset.UTC);
        // ---- P1 / S1：已付 30.00（CO，税 2.00），售后退款 R1 = 拆分 12.00 − 退货面单 2.00 = 10.00，全部一致
        parent("P1", "30.00");
        order("S1", "P1", "SHIPPED", "30.00", "12.00", "PARTIAL");
        amountDetail("S1", 101L, "ITEM_PRICE", "28.00");
        amountDetail("S1", 101L, "TAX", "2.00");
        item("S1", 101L, "1");
        payOrder("PAY1", "P1", "30.00", "T1");
        flow("F1", "COLLECT", "30.00", "PAY1", "T1");
        journal(
                "J1",
                "PAY",
                "S1",
                "BUYER_RECEIPT_SUSPENSE:D:30.00",
                "DEFERRED_REVENUE:C:28.00",
                "SALES_TAX_PAYABLE:C:2.00");
        journal("J2", "PAY", "P1", "PLATFORM_CLEARING:STRIPE:D:30.00", "BUYER_RECEIPT_SUSPENSE:C:30.00");
        aftersale("AS1", "S1", "P1", "PAY1", "RETURN_REFUND", "REFUNDED", "R1", "2.00");
        refundDetail("S1", 101L, "AS1", "R1", "ITEM_PRICE", "11.00");
        refundDetail("S1", 101L, "AS1", "R1", "TAX", "1.00");
        refund("R1", "PAY1", "T1", "AFTERSALE", "AS1", "10.00", "SUCCEEDED");
        flow("F2", "REFUND", "10.00", "PAY1", "R1");
        journal("J3", "REFUND", "R1", "REFUND_SUSPENSE:D:10.00", "PLATFORM_CLEARING:STRIPE:C:10.00");
        journal(
                "J4",
                "REFUND",
                "S1",
                "DEFERRED_REVENUE:D:11.00",
                "SALES_TAX_PAYABLE:D:1.00",
                "REFUND_SUSPENSE:C:10.00",
                "SELF_LOGISTICS_COST:C:2.00");
        // ---- P2 / S2：支付单已收 20.00 但无收款流水与账本；未发货仅退款已 REFUNDED 而退款单仍在处理、包裹却已交接出库
        parent("P2", "20.00");
        order("S2", "P2", "WAIT_SHIP", "20.00", "0", "NONE");
        amountDetail("S2", 201L, "ITEM_PRICE", "20.00");
        item("S2", 201L, "1");
        payOrder("PAY2", "P2", "20.00", "T2");
        aftersale("AS2", "S2", "P2", "PAY2", "REFUND_ONLY_UNSHIPPED", "REFUNDED", "R2", "0");
        aftersaleItem("AS2", 201L);
        refund("R2", "PAY2", "T2", "AFTERSALE", "AS2", "20.00", "PROCESSING");
        delivery("D2", "S2", "P2");
        outboundPackage("PK2", "D2", "S2", 201L);
    }

    @Test
    void writesFailOnTheReadOnlyConnection() throws Exception {
        try (Connection c = readOnly.dataSource().getConnection()) {
            assertThat(c.isReadOnly()).isTrue();
        }
        assertThat(readOnly.jdbc()
                        .sql("SELECT COUNT(*) FROM trade_order")
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(2L);
        assertThatThrownBy(() -> readOnly.jdbc()
                        .sql("UPDATE trade_order SET seller_remark = 'x' WHERE order_no = 'S1'")
                        .update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("read-only");
        // 服务端会话也是只读（驱动 setReadOnly 传播为 SET SESSION TRANSACTION READ ONLY），不只靠驱动拦截
        assertThat(readOnly.jdbc()
                        .sql("SELECT @@session.transaction_read_only")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThatThrownBy(() -> readOnly.jdbc()
                        .sql("INSERT INTO recon_daily_summary (business_day, computed_at, updated_at)"
                                + " VALUES ('2000-01-01', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                        .update())
                .isInstanceOf(DataAccessException.class);
        // 主数据源照常可写（只读的是报表的独立连接）
        assertThat(jdbc.sql("UPDATE trade_order SET seller_remark = NULL WHERE order_no = 'S1'")
                        .update())
                .isEqualTo(1);
    }

    @Test
    void consistencyCheckFindsCombinationsTwoAndTenOnly() {
        Map<Integer, Integer> hits = consistency.run(today);
        assertThat(hits).containsOnlyKeys(2, 10);
        assertThat(jdbc.sql("SELECT check_no FROM consistency_diff WHERE order_no = 'S2' ORDER BY check_no")
                        .query(Integer.class)
                        .list())
                .containsExactly(2, 10);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consistency_diff WHERE order_no = 'S1'")
                        .query(Long.class)
                        .single())
                .isZero();
        consistency.run(today);
        // 只数本业务日的（复核用例另有历史业务日的差异行）
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consistency_diff WHERE business_day = ?")
                        .param(today)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        String snapshot = jdbc.sql("SELECT snapshot FROM consistency_diff WHERE order_no = 'S2' AND check_no = 10")
                .query(String.class)
                .single();
        assertThat(snapshot).contains("AS2").contains("PROCESSING").doesNotContain("Main St");
    }

    @Test
    void amountCheckReportsOnlyTheBrokenParent() {
        List<AmountRules.Diff> diffs = amount.run(today);
        assertThat(diffs)
                .extracting(d -> d.checkCode() + "@" + d.parentOrderNo())
                .containsExactlyInAnyOrder("COLLECT_FLOW@P2", "LEDGER_RECEIPT@P2");
        amount.run(today);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM amount_check_diff")
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
    }

    @Test
    void financeReportsAndReconciliation() {
        FinanceReportApi.SalesTaxReport tax = finance.salesTaxByState(today, today, Granularity.DAY);
        FinanceReportApi.SalesTaxRow co = tax.rows().stream()
                .filter(r -> r.state().equals("CO"))
                .findFirst()
                .orElseThrow();
        assertThat(co.taxCollected().toPlainString()).isEqualTo("2.00");
        assertThat(co.taxableSales().toPlainString()).isEqualTo("28.00");
        assertThat(co.taxRefunded().toPlainString()).isEqualTo("1.00");
        assertThat(co.netTax().toPlainString()).isEqualTo("1.00");
        assertThat(tax.checks()).allMatch(FinanceReportApi.CrossCheck::matched);

        FinanceReportApi.DailyRevenueReport revenue = finance.dailyRevenue(today, today);
        assertThat(revenue.rows().get(0).deferredBooked().toPlainString()).isEqualTo("28.00");
        assertThat(revenue.rows().get(0).refundDeferred().toPlainString()).isEqualTo("11.00");
        assertThat(revenue.rows().get(0).deferredClosing().toPlainString()).isEqualTo("17.00");
        // 订单实付 50.00（含 P2）↔ 账本只记了 P1 的 30.00：交叉核对暴露 P2 缺账
        assertThat(revenue.checks().get(0).matched()).isFalse();
        assertThat(revenue.checks().get(0).difference().toPlainString()).isEqualTo("-20.00");
        assertThat(revenue.checks().get(2).matched()).isTrue();

        FinanceReportApi.LedgerBalanceReport ledger = finance.ledgerBalances(today, today);
        assertThat(ledger.balanced()).isTrue();
        assertThat(finance.exportCsv(FinanceReportApi.ReportType.LEDGER_BALANCE, today, today, null)
                        .content())
                .contains("DEFERRED_REVENUE,合同负债,0.00,11.00,28.00,-17.00,USD");

        consistency.run(today);
        amount.run(today);
        ReconciliationApi.DaySummary s = reconciliation.snapshot(today);
        assertThat(s.consistencyDiffs()).isEqualTo(2);
        assertThat(s.amountDiffs()).isEqualTo(2);
        assertThat(s.zeroDiff()).isFalse();
        ReconciliationApi.ReconciliationView v = reconciliation.daily(today);
        assertThat(v.snapshot()).isTrue();
        assertThat(v.zeroDiffStreak()).isZero();
        assertThat(v.amountDiffs()).hasSize(2);
        assertThat(v.consistencyDiffs())
                .extracting(ReconciliationApi.ConsistencyDiffView::checkNo)
                .containsExactly(2, 10);
    }

    /**
     * 报表区间查询的索引（变更 iteration-4 #195）：EXPLAIN 核实各区间条件都有可用索引（看 possible_keys；表很小时优化器可能仍选全表扫描）。
     */
    @Test
    void reportRangeQueriesCanUseTheirIndexes() {
        assertIndexUsable("trade_order", "paid_at", "idx_paid");
        assertIndexUsable("trade_order", "updated_at", "idx_updated");
        assertIndexUsable("parent_order", "paid_at", "idx_paid");
        assertIndexUsable("order_refund_detail", "created_at", "idx_created");
        assertIndexUsable("aftersale_order", "updated_at", "idx_updated");
        assertIndexUsable("delivery_order", "updated_at", "idx_updated");
        assertIndexUsable("order_tax_recalc", "quoted_at", "idx_quoted");
        assertIndexUsable("order_tax_recalc", "paid_at", "idx_paid");
        assertIndexUsable("ledger_journal", "occurred_at", "idx_occurred");
        assertIndexUsable("refund_order", "updated_at", "idx_updated");
        // 真实的按业务日聚合 SQL：派生表 JOIN 之外的整体区间条件让 ledger_journal / trade_order 走范围索引
        CrossModuleQueries.DayBuckets d =
                CrossModuleQueries.dayBuckets(BusinessDay.start(today.minusDays(30)), BusinessDay.end(today));
        Object[] args = d.paramsWith(
                BusinessDay.utc(BusinessDay.start(today.minusDays(30))), BusinessDay.utc(BusinessDay.end(today)));
        assertPlanCanUse(CrossModuleQueries.postingsSql(d), args, "idx_occurred");
        assertPlanCanUse(CrossModuleQueries.taxDayTotalsSql(d), args, "idx_paid");
        // 变更 iteration-5 #858：按业务日聚合后的子单金额、退款税额、补算
        assertPlanCanUse(CrossModuleQueries.orderTotalsSql(d), args, "idx_paid");
        assertPlanCanUse(CrossModuleQueries.taxRefundsSql(d), args, "idx_created");
        assertPlanCanUse(CrossModuleQueries.recalcsSql(d), args, "idx_paid");
    }

    private void assertPlanCanUse(String sql, Object[] args, String index) {
        List<Map<String, Object>> plan =
                jdbc.sql("EXPLAIN " + sql).params(args).query().listOfRows();
        assertThat(plan)
                .as("plan of %s", sql)
                .anySatisfy(row -> assertThat(row.entrySet().stream()
                                .filter(e -> e.getKey().equalsIgnoreCase("possible_keys"))
                                .map(e -> String.valueOf(e.getValue()))
                                .findFirst()
                                .orElse(""))
                        .contains(index));
    }

    private void assertIndexUsable(String table, String column, String index) {
        List<Map<String, Object>> plan = jdbc.sql(
                        "EXPLAIN SELECT * FROM %s WHERE %s >= ? AND %s < ?".formatted(table, column, column))
                .params(now.minusDays(1), now.plusDays(1))
                .query()
                .listOfRows();
        assertThat(plan).as("%s.%s", table, column).isNotEmpty();
        Object keys = plan.getFirst().entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("possible_keys"))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
        assertThat(String.valueOf(keys))
                .as("%s.%s possible_keys", table, column)
                .contains(index);
    }

    /**
     * 按州销售税在 SQL 内按洛杉矶业务日聚合（变更 iteration-4 #195）：2025-11-02 是夏令时结束日（25 小时），
     * 2025-11-03T07:30Z 属于 11-02、08:30Z 属于 11-03；有税行计应税、无税行计免税，子单数去重。
     */
    @Test
    void salesTaxIsBucketedByLosAngelesBusinessDayAcrossDst() {
        orderPaidAt("SDST1", LocalDateTime.parse("2025-11-03T07:30:00"));
        amountDetail("SDST1", 901L, "ITEM_PRICE", "10.00");
        amountDetail("SDST1", 901L, "TAX", "1.00");
        amountDetail("SDST1", 902L, "ITEM_PRICE", "4.00");
        orderPaidAt("SDST2", LocalDateTime.parse("2025-11-03T08:30:00"));
        amountDetail("SDST2", 903L, "ITEM_PRICE", "20.00");
        FinanceReportApi.SalesTaxReport r =
                finance.salesTaxByState(LocalDate.of(2025, 11, 2), LocalDate.of(2025, 11, 3), Granularity.DAY);
        List<FinanceReportApi.SalesTaxRow> wa =
                r.rows().stream().filter(x -> x.state().equals("WA")).toList();
        assertThat(wa).extracting(FinanceReportApi.SalesTaxRow::period).containsExactly("2025-11-02", "2025-11-03");
        assertThat(wa.get(0).orders()).isEqualTo(1);
        assertThat(wa.get(0).taxableSales().toPlainString()).isEqualTo("10.00");
        assertThat(wa.get(0).exemptSales().toPlainString()).isEqualTo("4.00");
        assertThat(wa.get(0).taxCollected().toPlainString()).isEqualTo("1.00");
        assertThat(wa.get(1).orders()).isEqualTo(1);
        assertThat(wa.get(1).exemptSales().toPlainString()).isEqualTo("20.00");
        FinanceReportApi.SalesTaxReport month =
                finance.salesTaxByState(LocalDate.of(2025, 11, 1), LocalDate.of(2025, 11, 30), Granularity.MONTH);
        assertThat(month.rows().stream().filter(x -> x.state().equals("WA")).toList())
                .singleElement()
                .satisfies(x -> assertThat(x.orders()).isEqualTo(2));
    }

    // ---------------------------------------------------------------- UAT 对账修复（变更 iteration-5 #720–#726）
    // 以下用例的数据全部落在 2026-01 至 03 的历史时间、独立的 offer / 仓 id，不进入按“今天”的巡检、金额核对与报表用例

    /** 库存对账“未出库”口径引用履约 api（#722）：送装待服务方提货的发货单计入未发数量，已发货的不计。 */
    @Test
    void inventoryReconCountsProviderPickupDeliveriesAsUnshipped() {
        long offer = 970_001L;
        long wh = 980_001L;
        stockRow(offer, wh, "0", "2");
        deliveryAt("DPP1", "SPP1", wh, "PENDING_PROVIDER_PICKUP");
        deliveryItem("DPP1", 970_011L, offer, "2", "0");
        deliveryAt("DSH1", "SSH1", wh, "SHIPPED");
        deliveryItem("DSH1", 970_012L, offer, "5", "5");

        InventoryReconQueries.Facts f = inventoryRecon.load();

        assertThat(f.unshipped().get(new InventoryReconRules.Key(offer, wh))).isEqualByComparingTo("2");
        assertThat(InventoryReconRules.compare(f.stock(), f.ledger(), f.pendingByOffer(), f.unshipped()))
                .noneMatch(d -> d.type() == InventoryReconRules.CheckType.COMMITTED
                        && d.key().equals(new InventoryReconRules.Key(offer, wh)));
    }

    /**
     * 期初库存估值补记（#726）：账本开始记库存凭证之前、没有凭证的带成本流水按单价（入库 +60、出库 −10）+ 无成本回库按均价（+5）= 55，
     * 与当前差额一致才可补；有别的差异时不一致；补记只记一次，补记后剩余为 0。
     */
    @Test
    void openingValuationIsComputedFromUnpostedMovementsAndPostedOnce() {
        long offer = 970_101L;
        long wh = 980_101L;
        jdbc.sql(
                        "INSERT INTO offer_cost (offer_id, seller_id, avg_unit_cost, qty_basis, updated_at) VALUES (?, 1, 5, 13, ?)")
                .params(offer, LocalDateTime.parse("2026-01-01T00:00:00"))
                .update();
        stockLog(offer, wh, "ADJUST", "ADJ-OLD-1", "12", "0", "5", "2026-01-01T00:00:00");
        stockLog(offer, wh, "SHIP", "PK-OLD-1", "0", "-2", "5", "2026-01-02T00:00:00");
        stockLog(offer, wh, "RESTORE", "AS-OLD-1", "1", "0", null, "2026-01-03T00:00:00");
        // 账本开始后的第一笔：流水早于凭证几百毫秒（与 dev 一致），有凭证就不计入
        stockLog(offer, wh, "ADJUST", "ADJ-NEW-1", "2", "0", "5", "2026-02-01T00:00:00.500");
        journalAt(
                "JINV1",
                "INVENTORY",
                "ADJ-NEW-1",
                LocalDateTime.parse("2026-02-01T00:00:01"),
                "INVENTORY_ASSET:D:10.00",
                "PURCHASE_PAYABLE:C:10.00");
        stockRow(offer, wh, "13", "0");

        InventoryValuationApi.OpeningValuationView v = valuation.openingBackfill();
        assertThat(v.ledgerStart()).isEqualTo(java.time.Instant.parse("2026-02-01T00:00:01Z"));
        assertThat(v.components())
                .extracting(c -> c.kind() + "=" + c.amount().toPlainString())
                .containsExactly("ADJUST=60.00", "RESTORE_UNCOSTED=5.00", "SHIP=-10.00");
        assertThat(v.computed().toPlainString()).isEqualTo("55.00");
        assertThat(v.currentGap().toPlainString()).isEqualTo("55.00");
        assertThat(v.applicable()).isTrue();

        // 账本开始后又有一笔没有凭证的入库（在途或真实差异）：与当前差额不一致，不可补
        stockLog(offer, wh, "ADJUST", "ADJ-X-1", "1", "0", "5", "2026-03-01T00:00:00");
        jdbc.sql("UPDATE stock SET available = available + 1 WHERE offer_id = ? AND warehouse_id = ?")
                .params(offer, wh)
                .update();
        InventoryValuationApi.OpeningValuationView mismatch = valuation.openingBackfill();
        assertThat(mismatch.remaining().toPlainString()).isEqualTo("55.00");
        assertThat(mismatch.currentGap().toPlainString()).isEqualTo("60.00");
        assertThat(mismatch.consistent()).isFalse();
        assertThat(mismatch.applicable()).isFalse();

        // 那一笔的凭证到了：恢复一致
        journalAt(
                "JINV2",
                "INVENTORY",
                "ADJ-X-1",
                LocalDateTime.parse("2026-03-01T00:00:01"),
                "INVENTORY_ASSET:D:5.00",
                "PURCHASE_PAYABLE:C:5.00");
        InventoryValuationApi.OpeningValuationView ready = valuation.openingBackfill();
        assertThat(ready.applicable()).isTrue();

        assertThat(opening.postOpeningValuation(ready.remaining()).outcome())
                .isEqualTo(InventoryOpeningApi.Outcome.POSTED);
        assertThat(opening.postOpeningValuation(ready.remaining()).outcome())
                .isEqualTo(InventoryOpeningApi.Outcome.ALREADY_POSTED);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM ledger_journal WHERE biz_type = 'INVENTORY' AND biz_no = 'OPENING-VALUATION'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        InventoryValuationApi.OpeningValuationView after = valuation.openingBackfill();
        assertThat(after.alreadyPosted().toPlainString()).isEqualTo("55.00");
        assertThat(after.remaining().toPlainString()).isEqualTo("0.00");
        assertThat(after.currentGap().toPlainString()).isEqualTo("0.00");
        assertThat(after.consistent()).isTrue();
        assertThat(after.applicable()).isFalse();
        // 补记凭证本身不改变“账本开始”的时点
        assertThat(after.ledgerStart()).isEqualTo(v.ledgerStart());
    }

    /**
     * 存量巡检差异按现行规则复核（#720、#721）：未核销服务券全额退款后关单不再命中组合 4 → RESOLVED；实物出库后关单仍命中、保持 OPEN；
     * 子单不存在的跳过。
     */
    @Test
    void recheckResolvesUnusedVoucherClosuresOnly() {
        LocalDateTime at = LocalDateTime.parse("2026-01-05T10:00:00");
        closedPaidOrder("SVR1", "VOUCHER", at);
        voucherRefunded("SVR1", 970_201L, at);
        closedPaidOrder("SPR1", "PHYSICAL", at);
        long v1 = diffOpen("SVR1");
        long p1 = diffOpen("SPR1");
        long m1 = diffOpen("S-MISSING-1");

        ConsistencyReviewApi.RecheckResult r =
                review.recheck(new ConsistencyReviewApi.RecheckCommand(4, "UAT E17 rule fix"));

        assertThat(r.resolvedDiffs())
                .extracting(ConsistencyReviewApi.ResolvedDiff::orderNo)
                .containsExactly("SVR1");
        assertThat(r.stillOpen()).isEqualTo(1);
        assertThat(r.skipped()).isEqualTo(1);
        assertThat(diffStatus(v1)).isEqualTo("RESOLVED");
        assertThat(diffStatus(p1)).isEqualTo("OPEN");
        assertThat(diffStatus(m1)).isEqualTo("OPEN");
        // 再执行一次：已关闭的不再出现
        assertThat(review.recheck(new ConsistencyReviewApi.RecheckCommand(4, "again"))
                        .resolvedDiffs())
                .isEmpty();
    }

    void stockRow(long offer, long wh, String available, String committed) {
        LocalDateTime t = LocalDateTime.parse("2026-01-01T00:00:00");
        jdbc.sql("INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed,"
                        + " defective, safety_stock, in_stock, version, created_at, updated_at)"
                        + " VALUES (?, 1, ?, 1, ?, ?, 0, ?, 0, 0, 1, 0, ?, ?)")
                .params(id(), offer, wh, available, committed, t, t)
                .update();
    }

    void stockLog(
            long offer,
            long wh,
            String bizType,
            String bizNo,
            String dAvailable,
            String dCommitted,
            String unitCost,
            String at) {
        LocalDateTime t = LocalDateTime.parse(at);
        jdbc.sql(
                        "INSERT INTO stock_log (id, seller_id, offer_id, item_id, warehouse_id, biz_type, biz_no, delta_available,"
                                + " delta_locked, delta_committed, delta_defective, after_available, after_locked, after_committed,"
                                + " after_defective, unit_cost, operator, created_at)"
                                + " VALUES (?, 1, ?, ?, ?, ?, ?, ?, 0, ?, 0, 0, 0, 0, 0, ?, 'SYSTEM', ?)")
                .params(id(), offer, offer, wh, bizType, bizNo, dAvailable, dCommitted, unitCost, t)
                .update();
    }

    void journalAt(String journalNo, String bizType, String bizNo, LocalDateTime at, String... postings) {
        journal(journalNo, bizType, bizNo, postings);
        jdbc.sql("UPDATE ledger_journal SET occurred_at = ?, created_at = ? WHERE journal_no = ?")
                .params(at, at, journalNo)
                .update();
    }

    void deliveryAt(String no, String order, long wh, String status) {
        LocalDateTime t = LocalDateTime.parse("2026-01-10T00:00:00");
        jdbc.sql("INSERT INTO delivery_order (id, delivery_no, fulfillment_no, order_no, parent_order_no, seller_id,"
                        + " buyer_id, warehouse_id, status, receiver_snapshot, receiver_zip, receiver_state, promised_ship_by,"
                        + " current_ship_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, 7, ?, ?, X'00',"
                        + " '80202', 'CO', ?, ?, ?, ?)")
                .params(id(), no, "F-" + no, order, "P-" + order, wh, status, t, t, t, t)
                .update();
    }

    void deliveryItem(String delivery, long itemId, long offer, String qty, String shipped) {
        jdbc.sql("INSERT INTO delivery_item (id, delivery_no, item_id, offer_id, product_id, item_type, quantity,"
                        + " shipped_quantity) VALUES (?, ?, ?, ?, 1, 'GOODS', ?, ?)")
                .params(id(), delivery, itemId, offer, qty, shipped)
                .update();
    }

    /** 已付款、全额退款（账本 = 实付）、已关闭、出库时间已写的子单（父单同时落库，时间都在历史日）。 */
    void closedPaidOrder(String no, String fulfillmentType, LocalDateTime at) {
        String parent = "P" + no;
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (?, ?, 7, 'CART', 41.16, 41.16, 'PAID', ?, ?, ?, ?, ?)")
                .params(id(), parent, at, at, "tok-" + parent, at, at)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, delivery_by, status, flow_code, order_flow_type, flow_version, stage, stage_entered_at,"
                                + " item_amount, pay_amount, refunded_amount, refund_status, receiver_snapshot, paid_at, outbound_at,"
                                + " created_at, updated_at) VALUES (?, ?, ?, 7, 1, 1, ?, ?, 'PLATFORM', 'CLOSED', ?, ?, 1, 'CLOSED', ?,"
                                + " 41.16, 41.16, 41.16, 'FULL', JSON_OBJECT('state', 'NY'), ?, ?, ?, ?)")
                .params(
                        id(),
                        no,
                        parent,
                        fulfillmentType,
                        "g-" + no,
                        fulfillmentType,
                        fulfillmentType,
                        at,
                        at,
                        at,
                        at,
                        at)
                .update();
        long item = 970_300L + seq;
        jdbc.sql("INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, created_at)"
                        + " VALUES (?, ?, ?, ?, 'ITEM_PRICE', 41.16, ?)")
                .params(id(), parent, no, item, at)
                .update();
        jdbc.sql(
                        "INSERT INTO order_refund_detail (id, order_no, item_id, biz_type, biz_no, refund_no, component, amount,"
                                + " created_at) VALUES (?, ?, ?, 'AFTERSALE', ?, ?, 'ITEM_PRICE', 41.16, ?)")
                .params(id(), no, item, "AS-" + no, "R-" + no, at)
                .update();
    }

    /** 4 次全部退回、未核销的服务券（REFUNDED）。 */
    void voucherRefunded(String order, long itemId, LocalDateTime at) {
        jdbc.sql(
                        "INSERT INTO voucher (id, voucher_no, fulfillment_no, order_no, item_id, unit_seq, buyer_id, seller_id,"
                                + " offer_id, product_id, title, total_uses, refunded_uses, pay_amount, refunded_amount, status,"
                                + " refund_policy, valid_from, valid_to, store_scope, backup_code_hash, backup_code_cipher,"
                                + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, 7, 1, 1, 1, 'Car wash', 4, 4, 41.16, 41.16,"
                                + " 'REFUNDED', 'ANYTIME', ?, ?, JSON_OBJECT('all', true), REPEAT('a', 64), X'00', ?, ?)")
                .params(id(), "V-" + order, "F-" + order, order, itemId, at, at.plusDays(90), at, at)
                .update();
    }

    long diffOpen(String orderNo) {
        long id = id();
        LocalDateTime t = LocalDateTime.parse("2026-01-06T11:00:00");
        jdbc.sql("INSERT INTO consistency_diff (id, business_day, check_no, order_no, snapshot, status, created_at,"
                        + " updated_at) VALUES (?, '2026-01-05', 4, ?, '{}', 'OPEN', ?, ?)")
                .params(id, orderNo, t, t)
                .update();
        return id;
    }

    String diffStatus(long id) {
        return jdbc.sql("SELECT status FROM consistency_diff WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    /** 付款时间指定、州为 WA 的已付款子单（不落父单，不影响按“今天”的巡检与对账用例）。 */
    void orderPaidAt(String no, LocalDateTime paidAt) {
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, delivery_by, status, flow_code, order_flow_type, flow_version, stage, stage_entered_at,"
                                + " item_amount, pay_amount, refunded_amount, refund_status, receiver_snapshot, paid_at, created_at,"
                                + " updated_at) VALUES (?, ?, ?, 7, 1, 1, 'PHYSICAL', ?, 'PLATFORM', 'SHIPPED', 'PHYSICAL_PLATFORM',"
                                + " 'PHYSICAL', 1, 'PAID', ?, 0, 0, 0, 'NONE', JSON_OBJECT('state', 'WA'), ?, ?, ?)")
                .params(id(), no, "PDST-" + no, "g-" + no, paidAt, paidAt, paidAt, paidAt)
                .update();
    }

    // ---------------------------------------------------------------- 按各模块表结构落库（主数据源，测试专用）

    void parent(String no, String pay) {
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (?, ?, 7, 'CART', ?, ?, 'PAID', ?, ?, ?, ?, ?)")
                .params(id(), no, pay, pay, now, now, "tok-" + no, now, now)
                .update();
    }

    void order(String no, String parent, String status, String pay, String refunded, String refundStatus) {
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, delivery_by, status, flow_code, order_flow_type, flow_version, stage, stage_entered_at,"
                                + " item_amount, pay_amount, refunded_amount, refund_status, receiver_snapshot, paid_at, created_at,"
                                + " updated_at) VALUES (?, ?, ?, 7, 1, 1, 'PHYSICAL', ?, 'PLATFORM', ?, 'PHYSICAL_PLATFORM',"
                                + " 'PHYSICAL', 1, 'PAID', ?, ?, ?, ?, ?, JSON_OBJECT('state', 'CO', 'line1', '1 Main St'), ?, ?, ?)")
                .params(id(), no, parent, "g-" + no, status, now, pay, pay, refunded, refundStatus, now, now, now)
                .update();
    }

    void amountDetail(String order, long item, String type, String amount) {
        jdbc.sql("INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, created_at)"
                        + " SELECT ?, parent_order_no, order_no, ?, ?, ?, ? FROM trade_order WHERE order_no = ?")
                .params(id(), item, type, amount, now, order)
                .update();
    }

    void item(String order, long itemId, String qty) {
        jdbc.sql("INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, title, product_snapshot,"
                        + " offer_snapshot, unit_price, regular_price, price_source, price_version, quantity, item_amount,"
                        + " pay_amount, after_sale_policy, created_at, updated_at) VALUES (?, ?, 1, 1, 1, 'Filter', '{}',"
                        + " '{}', 10, 10, 'BASE', 1, ?, 10, 10, '{}', ?, ?)")
                .params(itemId, order, qty, now, now)
                .update();
    }

    void payOrder(String payNo, String parent, String amount, String txn) {
        jdbc.sql(
                        "INSERT INTO pay_order (id, pay_no, parent_order_no, user_id, amount, status, paid_txn_no, paid_amount,"
                                + " expire_at, paid_at, created_at, updated_at) VALUES (?, ?, ?, 7, ?, 'PAID', ?, ?, ?, ?, ?, ?)")
                .params(id(), payNo, parent, amount, txn, amount, now, now, now, now)
                .update();
        jdbc.sql("INSERT INTO pay_transaction (id, txn_no, pay_no, provider, method, amount, status, created_at,"
                        + " updated_at) VALUES (?, ?, ?, 'stripe', 'CARD', ?, 'SUCCEEDED', ?, ?)")
                .params(id(), txn, payNo, amount, now, now)
                .update();
    }

    void flow(String flowNo, String type, String amount, String payNo, String bizNo) {
        jdbc.sql("INSERT INTO pay_flow (id, flow_no, type, direction, amount, provider, channel_ref, pay_no, biz_no,"
                        + " occurred_at, created_at) VALUES (?, ?, ?, ?, ?, 'stripe', ?, ?, ?, ?, ?)")
                .params(
                        id(),
                        flowNo,
                        type,
                        "COLLECT".equals(type) ? 1 : -1,
                        amount,
                        "ch_" + flowNo,
                        payNo,
                        bizNo,
                        now,
                        now)
                .update();
    }

    void journal(String journalNo, String bizType, String bizNo, String... postings) {
        jdbc.sql(
                        "INSERT INTO ledger_journal (id, journal_no, biz_type, biz_no, source_event_id, occurred_at, created_at)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(id(), journalNo, bizType, bizNo, "evt-" + journalNo, now, now)
                .update();
        for (String p : postings) {
            int last = p.lastIndexOf(':');
            int dir = p.lastIndexOf(':', last - 1);
            jdbc.sql(
                            "INSERT INTO ledger_posting (id, journal_no, account_code, direction, amount) VALUES (?, ?, ?, ?, ?)")
                    .params(
                            id(),
                            journalNo,
                            p.substring(0, dir),
                            p.substring(dir + 1, last),
                            new BigDecimal(p.substring(last + 1)))
                    .update();
        }
    }

    void aftersale(
            String no,
            String order,
            String parent,
            String payNo,
            String type,
            String status,
            String refundNo,
            String labelFee) {
        jdbc.sql("INSERT INTO aftersale_order (id, aftersale_no, order_no, parent_order_no, pay_no, user_id, seller_id,"
                        + " initiator, type, reason_code, responsibility, apply_amount, return_label_fee, status, refund_no,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, 7, 1, 'BUYER', ?, 'NO_LONGER_NEEDED', 'BUYER', 0,"
                        + " ?, ?, ?, ?, ?)")
                .params(id(), no, order, parent, payNo, type, labelFee, status, refundNo, now, now)
                .update();
    }

    void aftersaleItem(String no, long itemId) {
        jdbc.sql("INSERT INTO aftersale_item (id, aftersale_no, item_id, offer_id, title, quantity, line_quantity,"
                        + " line_pay_amount, line_refunded_before, max_refundable, apply_amount, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 1, 'Filter', 1, 1, 20, 0, 20, 20, ?, ?)")
                .params(id(), no, itemId, now, now)
                .update();
    }

    void refundDetail(String order, long item, String bizNo, String refundNo, String component, String amount) {
        jdbc.sql(
                        "INSERT INTO order_refund_detail (id, order_no, item_id, biz_type, biz_no, refund_no, component, amount,"
                                + " created_at) VALUES (?, ?, ?, 'AFTERSALE', ?, ?, ?, ?, ?)")
                .params(id(), order, item, bizNo, refundNo, component, amount, now)
                .update();
    }

    void refund(String no, String payNo, String txn, String bizType, String bizNo, String amount, String status) {
        jdbc.sql("INSERT INTO refund_order (id, refund_no, pay_no, txn_no, biz_type, biz_no, amount, provider, status,"
                        + " finished_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 'stripe', ?, ?, ?, ?)")
                .params(
                        id(),
                        no,
                        payNo,
                        txn,
                        bizType,
                        bizNo,
                        amount,
                        status,
                        "SUCCEEDED".equals(status) ? now : null,
                        now,
                        now)
                .update();
    }

    void delivery(String no, String order, String parent) {
        jdbc.sql("INSERT INTO delivery_order (id, delivery_no, fulfillment_no, order_no, parent_order_no, seller_id,"
                        + " buyer_id, warehouse_id, status, receiver_snapshot, receiver_zip, receiver_state, promised_ship_by,"
                        + " current_ship_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, 7, 1, 'SHIPPED', X'00',"
                        + " '80202', 'CO', ?, ?, ?, ?)")
                .params(id(), no, "F-" + no, order, parent, now.plusDays(3), now.plusDays(3), now, now)
                .update();
    }

    void outboundPackage(String no, String delivery, String order, long itemId) {
        jdbc.sql("INSERT INTO `package` (id, package_no, direction, biz_no, order_no, seq, seller_id, status,"
                        + " handover_batch_no, idempotency_key, outbound_at, created_at, updated_at)"
                        + " VALUES (?, ?, 'OUTBOUND', ?, ?, 1, 1, 'OUTBOUND', 'HB1', ?, ?, ?, ?)")
                .params(id(), no, delivery, order, delivery + "#1", now, now, now)
                .update();
        jdbc.sql("INSERT INTO package_item (id, package_no, item_id, quantity) VALUES (?, ?, ?, 1)")
                .params(id(), no, itemId)
                .update();
    }

    long seq = 900_000_000L;

    long id() {
        return ++seq;
    }
}
