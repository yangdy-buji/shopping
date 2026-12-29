package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.settlement.api.OpsSettlementApi;
import com.yuanyuan.settlement.api.OpsSettlementApi.CommissionRuleCommand;
import com.yuanyuan.settlement.api.OpsSettlementApi.CommissionRuleView;
import com.yuanyuan.settlement.api.SellerSettlementApi;
import com.yuanyuan.settlement.api.SellerSettlementApi.BalanceView;
import com.yuanyuan.settlement.api.SellerSettlementApi.BillView;
import com.yuanyuan.settlement.api.SellerSettlementApi.EntryFilter;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/** 商家出账跑在真实数据库上（iteration-5 #1064）：暂停、出账、付款、作废、调账、月度任务、扣点版本与商家之间的隔离。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"worker", "test"})
class SellerBillIntegrationTest {

    static final Instant AT = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    static final AtomicLong SEQ = new AtomicLong(1);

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
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext context;

    @Autowired
    OpsSettlementApi ops;

    @Autowired
    SellerSettlementApi sellers;

    @Autowired
    com.yuanyuan.settlement.api.SellerIncomeApi incomes;

    void entry(long seller, String orderNo, String type, String income, String commission, Instant settleAt) {
        long id = SEQ.incrementAndGet();
        BigDecimal i = new BigDecimal(income);
        BigDecimal c = new BigDecimal(commission);
        jdbc.sql("INSERT INTO settle_entry (id, entry_no, seller_id, order_no, parent_order_no, entry_type, biz_no,"
                        + " source_event_id, seller_income, commission, seller_amount, currency, status, settle_at,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?,"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(
                        id,
                        "SE" + id,
                        seller,
                        orderNo,
                        "P" + orderNo,
                        type,
                        orderNo,
                        "t" + id,
                        i,
                        c,
                        i.subtract(c),
                        SiteContext.currencyCode(),
                        settleAt == null ? null : LocalDateTime.ofInstant(settleAt, ZoneOffset.UTC))
                .update();
    }

    void recognition(long seller, String orderNo) {
        jdbc.sql(
                        "INSERT INTO ledger_revenue_recognition (order_no, seller_id, parent_order_no, currency, deferred_booked,"
                                + " cooperation_mode, version, created_at, updated_at)"
                                + " VALUES (?, ?, ?, ?, 0, 'MARKETPLACE', 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(orderNo, seller, "P" + orderNo, SiteContext.currencyCode())
                .update();
    }

    void publish(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    static AftersaleCreated aftersale(long seller, String no, String orderNo) {
        return new AftersaleCreated(
                "c-" + no,
                no,
                AT,
                no,
                orderNo,
                "P" + orderNo,
                42L,
                seller,
                "REFUND_ONLY",
                "BUYER",
                null,
                "OTHER",
                Money.usd("1.00"),
                List.of(),
                null,
                "self.vsmall.2c");
    }

    static AftersaleClosed closed(String no, String orderNo) {
        return new AftersaleClosed("x-" + no, no, AT, no, orderNo, 42L, "BUYER_CANCEL", "self.vsmall.2c");
    }

    void awaitHolds(long seller, int expected) {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(sellers.holds(seller)).hasSize(expected));
    }

    BigDecimal credit(String account) {
        return jdbc.sql("SELECT COALESCE(SUM(IF(direction = 'C', amount, -amount)), 0) FROM ledger_posting"
                        + " WHERE account_code = ?")
                .param(account)
                .query(BigDecimal.class)
                .single();
    }

    static void amount(Money actual, String expected) {
        assertThat(actual.amount()).isEqualByComparingTo(expected);
    }

    @Test
    void heldOrdersStayOutOfTheBillAndPaymentIsBooked() {
        long seller = 8201;
        long other = 8202;
        Instant due = AT.minus(1, ChronoUnit.DAYS);
        entry(seller, "SB1", "SALE", "100.00", "10.00", due);
        entry(seller, "SB1", "REFUND", "-20.00", "-2.00", due);
        entry(seller, "SB2", "SALE", "50.00", "5.00", due);
        entry(seller, "SB3", "SALE", "30.00", "3.00", AT.plus(3, ChronoUnit.DAYS));
        entry(seller, "SB4", "SALE", "10.00", "1.00", null);
        entry(other, "SB5", "SALE", "70.00", "7.00", due);

        publish(aftersale(seller, "ASB2", "SB2"));
        awaitHolds(seller, 1);
        BalanceView b = sellers.balance(seller);
        amount(b.pending(), "36.00");
        amount(b.held(), "45.00");
        amount(b.due(), "72.00");

        BillView bill = ops.createBill(seller, 7);
        amount(bill.saleAmount(), "100.00");
        amount(bill.refundAmount(), "-20.00");
        amount(bill.commission(), "8.00");
        amount(bill.netAmount(), "72.00");
        assertThat(bill.entryCount()).isEqualTo(2);
        amount(sellers.balance(seller).billed(), "72.00");
        amount(sellers.balance(other).due(), "63.00");
        // 别的商家看不到这张单
        assertThatThrownBy(() -> sellers.bill(other, bill.billNo()))
                .hasFieldOrPropertyWithValue("code", "SETTLE_BILL_NOT_FOUND");
        assertThat(sellers.entries(other, new EntryFilter(null, bill.billNo(), null), new PageQuery(1, 20))
                        .total())
                .isZero();
        assertThatThrownBy(() -> ops.createBill(seller, 7)).hasFieldOrPropertyWithValue("code", "SETTLE_BILL_EMPTY");

        // 出账后又发起售后：不能付款，作废后退回；售后关闭才重新可付
        publish(aftersale(seller, "ASB1", "SB1"));
        awaitHolds(seller, 1); // SB1 已入单，不在待结算的暂停列表里
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(sellers.bill(seller, bill.billNo()).heldOrders())
                                .isEqualTo(1));
        LocalDate today = LocalDate.now(SiteContext.businessZone());
        assertThatThrownBy(() -> ops.payBill(bill.billNo(), today, "BANK-1", 7))
                .hasFieldOrPropertyWithValue("code", "SETTLE_BILL_ON_HOLD");
        assertThat(ops.voidBill(bill.billNo(), "aftersale opened", 7).status()).isEqualTo("VOID");
        amount(sellers.balance(seller).held(), "117.00");

        publish(closed("ASB1", "SB1"));
        publish(closed("ASB2", "SB2"));
        awaitHolds(seller, 0);

        BillView second = ops.createBill(seller, 7);
        amount(second.netAmount(), "117.00");
        BigDecimal bankBefore = credit("PLATFORM_BANK");
        BillView paid = ops.payBill(second.billNo(), today, "BANK-1", 7);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.payReference()).isEqualTo("BANK-1");
        amount(sellers.balance(seller).settled(), "117.00");
        assertThat(credit("SELLER_PENDING:" + seller)).isEqualByComparingTo("-117.00");
        assertThat(credit("PLATFORM_BANK").subtract(bankBefore)).isEqualByComparingTo("117.00");
        assertThatThrownBy(() -> ops.voidBill(second.billNo(), "late", 7))
                .hasFieldOrPropertyWithValue("code", "SETTLE_BILL_STATE");
    }

    @Test
    void releaseArrivingBeforeTheHoldStillWinsAndLostDisputesStayHeld() {
        long seller = 8211;
        Instant due = AT.minus(1, ChronoUnit.DAYS);
        for (String o : List.of("SH1", "SH2")) {
            entry(seller, o, "SALE", "10.00", "1.00", due);
            recognition(seller, o);
        }
        publish(closed("ASH1", "SH1"));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM settle_hold WHERE ref_no = 'ASH1'")
                                .query(Long.class)
                                .single())
                        .isEqualTo(1));
        publish(aftersale(seller, "ASH1", "SH1"));

        publish(new DisputeOpened(
                "do1", "DP1", AT, "DP1", "PAY1", "PSH2", "T1", Money.usd("10.00"), "fraud", AT, 42L, "vsmall.2c"));
        awaitHolds(seller, 1);
        publish(new DisputeClosed(
                "dc1", "DP1", AT, "DP1", "PAY1", "PSH2", "T1", "ACCEPTED", Money.usd("10.00"), "vsmall.2c"));
        // SH1 没有被晚到的建单重新暂停；SH2 接受拒付后仍暂停
        amount(ops.createBill(seller, 7).netAmount(), "9.00");
        assertThat(sellers.holds(seller)).singleElement().satisfies(h -> {
            assertThat(h.holdType()).isEqualTo("DISPUTE");
            assertThat(h.orderNo()).isEqualTo("SH2");
        });
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(sellers.holds(seller))
                        .singleElement()
                        .satisfies(h -> assertThat(h.lost()).isTrue()));
        ops.releaseHold("DISPUTE", "DP1", "platform covers it", 7);
        amount(ops.createBill(seller, 7).netAmount(), "9.00");
        assertThatThrownBy(() -> ops.releaseHold("DISPUTE", "DP1", "again", 7))
                .hasFieldOrPropertyWithValue("code", "SETTLE_HOLD_NOT_FOUND");
    }

    @Test
    void lostDisputeOnAPaidOrderIsStillListedUntilSomeoneDecides() {
        long seller = 8261;
        entry(seller, "SL1", "SALE", "10.00", "1.00", AT.minus(1, ChronoUnit.DAYS));
        recognition(seller, "SL1");
        BillView bill = ops.createBill(seller, 7);
        ops.payBill(bill.billNo(), LocalDate.now(SiteContext.businessZone()), "BANK-9", 7);

        // 败诉比开立先到；开立事件不能把它改回未败诉
        publish(new DisputeClosed(
                "dc2", "DP2", AT, "DP2", "PAY2", "PSL1", "T2", "LOST", Money.usd("10.00"), "vsmall.2c"));
        awaitHolds(seller, 1);
        publish(new DisputeOpened(
                "do2", "DP2", AT, "DP2", "PAY2", "PSL1", "T2", Money.usd("10.00"), "fraud", AT, 42L, "vsmall.2c"));
        assertThat(sellers.holds(seller))
                .singleElement()
                .satisfies(h -> assertThat(h.lost()).isTrue());
        ops.chargeDispute("DP2", "seller did not ship as described", 7);
        assertThat(sellers.holds(seller)).isEmpty();
        assertThatThrownBy(() -> ops.chargeDispute("DP2", "again", 7))
                .hasFieldOrPropertyWithValue("code", "SETTLE_HOLD_NOT_FOUND");
    }

    @Test
    void ordersCompletedWithoutDeliveryStillGetAReleaseTime() {
        long seller = 8221;
        entry(seller, "SC1", "SALE", "10.00", "1.00", null);
        recognition(seller, "SC1");
        Instant completed = AT.minus(8, ChronoUnit.DAYS);
        publish(new OrderCompleted(
                "oc1",
                "SC1",
                completed,
                "PSC1",
                42L,
                seller,
                "AUTO",
                completed,
                null,
                null,
                List.of(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> amount(sellers.balance(seller).due(), "9.00"));
    }

    @Test
    void adjustmentNeedsAnotherReviewerAndNegativeBalancesCarryOver() {
        long seller = 8231;
        entry(seller, "SA1", "SALE", "10.00", "0", AT.minus(1, ChronoUnit.DAYS));
        Money charge = Money.usd("-15.00");
        var a = ops.createAdjustment(seller, charge, "damaged goods", 7);
        assertThatThrownBy(() -> ops.reviewAdjustment(a.adjustmentNo(), true, 7))
                .hasFieldOrPropertyWithValue("code", "SETTLE_REVIEW_REQUIRED");
        assertThat(ops.reviewAdjustment(a.adjustmentNo(), true, 8).status()).isEqualTo("APPROVED");
        assertThatThrownBy(() -> ops.reviewAdjustment(a.adjustmentNo(), false, 8))
                .hasFieldOrPropertyWithValue("code", "SETTLE_ADJUSTMENT_STATE");
        assertThat(credit("SELLER_PENDING:" + seller)).isEqualByComparingTo("-15.00");

        // 净额 −5.00：不出账，清分原样留着，下次有货款时一起抵扣
        assertThatThrownBy(() -> ops.createBill(seller, 7)).hasFieldOrPropertyWithValue("code", "SETTLE_BILL_EMPTY");
        amount(sellers.balance(seller).due(), "-5.00");
        entry(seller, "SA2", "SALE", "20.00", "0", AT.minus(1, ChronoUnit.DAYS));
        BillView bill = ops.createBill(seller, 7);
        amount(bill.adjustment(), "-15.00");
        amount(bill.netAmount(), "15.00");
    }

    @Test
    void monthlyJobBillsLastMonthOnce() {
        long seller = 8241;
        LocalDate first = YearMonth.now(SiteContext.businessZone()).atDay(1);
        Instant cutoff = first.atStartOfDay(SiteContext.businessZone()).toInstant();
        entry(seller, "SM1", "SALE", "10.00", "1.00", cutoff.minusSeconds(1));
        entry(seller, "SM2", "SALE", "20.00", "2.00", cutoff);
        Object job = context.getBean("sellerBillJob");
        ReflectionTestUtils.invokeMethod(job, "run");
        ReflectionTestUtils.invokeMethod(job, "run");
        List<BillView> bills = sellers.bills(seller, null, new PageQuery(1, 20)).items();
        assertThat(bills).singleElement().satisfies(b -> {
            assertThat(b.source()).isEqualTo("MONTHLY");
            assertThat(b.periodEnd()).isEqualTo(first.minusDays(1));
            amount(b.netAmount(), "9.00");
        });
    }

    CommissionRuleCommand rule(String scope, long id, String rate, Instant from) {
        return new CommissionRuleCommand(scope, id, new BigDecimal(rate), null, true, from, 7);
    }

    List<String> states(long scopeId) {
        return ops.commissionRules().stream()
                .filter(r -> r.scopeType().equals("SELLER") && r.scopeId() == scopeId)
                .map(r -> r.version() + ":" + r.state())
                .toList();
    }

    @Test
    void newCommissionVersionsReplaceOldOnesFromTheirEffectiveTime() {
        long seller = 8251;
        ops.saveCommissionRule(rule("SELLER", seller, "0.10", null));
        CommissionRuleView next = ops.saveCommissionRule(
                rule("SELLER", seller, "0.08", Instant.now().plus(1, ChronoUnit.DAYS)));
        assertThat(states(seller)).containsExactly("2:SCHEDULED", "1:CURRENT");
        ops.retireCommissionRule(next.id());
        assertThat(states(seller)).containsExactly("2:ENDED", "1:CURRENT");
        // 撤销待生效的版本后，旧版本不再到期
        assertThat(ops.commissionRules())
                .filteredOn(r -> r.scopeId() == seller && r.version() == 1)
                .singleElement()
                .satisfies(r -> assertThat(r.effectiveTo()).isNull());

        CommissionRuleView platform = ops.saveCommissionRule(rule("PLATFORM", 0, "0.05", null));
        assertThatThrownBy(() -> ops.retireCommissionRule(platform.id()))
                .hasFieldOrPropertyWithValue("code", "SETTLE_COMMISSION_RULE_DEFAULT");
        assertThatThrownBy(() -> ops.saveCommissionRule(rule("SELLER", seller, "1.0", null)))
                .hasFieldOrPropertyWithValue("code", "SETTLE_COMMISSION_RULE_INVALID");
        assertThatThrownBy(() -> ops.saveCommissionRule(rule("SELLER", 1, "0.1", null)))
                .hasFieldOrPropertyWithValue("code", "SETTLE_SELLER_INVALID");
    }

    /** 报送用的季度收入（#1073）：销售与退款按入账日归属；全额退款的订单从净订单数里减，部分退款不减；联营不在内。 */
    @Test
    void incomeCountsMarketplaceSalesRefundsAndFeesInThePeriod() {
        long seller = 990_950L;
        String[] orders = {"SINC1", "SINC2", "SINC3", "SINC4", "SINC5"};
        for (String o : orders) {
            recognition(seller, o);
            entry(seller, o, "SALE", "100.00", "10.00", null);
        }
        // SINC1 部分退款；SINC2 全额退款；SINC3 上一季度付款、本季度全额退款；SINC4 联营；SINC5 下一季度付款
        entry(seller, "SINC1", "REFUND", "-30.00", "-3.00", null);
        entry(seller, "SINC2", "REFUND", "-100.00", "-10.00", null);
        entry(seller, "SINC3", "REFUND", "-100.00", "-10.00", null);
        jdbc.sql("UPDATE settle_entry SET created_at = '2025-05-01 00:00:00' WHERE seller_id = ?")
                .param(seller)
                .update();
        jdbc.sql("UPDATE settle_entry SET created_at = '2025-03-31 23:59:59' WHERE order_no = 'SINC3'"
                        + " AND entry_type = 'SALE'")
                .update();
        jdbc.sql("UPDATE ledger_revenue_recognition SET cooperation_mode = 'CONSIGNMENT' WHERE order_no = 'SINC4'")
                .update();
        jdbc.sql("UPDATE settle_entry SET created_at = '2025-07-01 00:00:00' WHERE order_no = 'SINC5'")
                .update();

        var income = incomes.income(Instant.parse("2025-04-01T00:00:00Z"), Instant.parse("2025-07-01T00:00:00Z"));

        assertThat(income).singleElement().satisfies(i -> {
            assertThat(i.sellerId()).isEqualTo(seller);
            assertThat(i.sales()).isEqualByComparingTo("200.00");
            assertThat(i.refunds()).isEqualByComparingTo("230.00");
            assertThat(i.net()).isEqualByComparingTo("-30.00");
            assertThat(i.platformFees()).isEqualByComparingTo("-3.00");
            assertThat(i.orders()).isZero();
        });
    }
}
