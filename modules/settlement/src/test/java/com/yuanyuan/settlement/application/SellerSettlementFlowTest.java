package com.yuanyuan.settlement.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.GiftOutcome;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.trade.AdjustmentSplit;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.trade.OrderPaid.AmountDetailBrief;
import com.yuanyuan.settlement.api.OpsSettlementApi;
import com.yuanyuan.settlement.infrastructure.ClearingMapper;
import com.yuanyuan.settlement.infrastructure.ClearingMapper.EntryRow;
import com.yuanyuan.settlement.infrastructure.ClearingMapper.RuleRow;
import com.yuanyuan.settlement.infrastructure.LedgerMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import com.yuanyuan.trade.api.DisputeLossQueryApi;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 第三方商家从付款到退款的记账与清分（资金与结算 §3、§5 的 109.59 示例；多商家，变更 iteration-5 #1063）。用内存表跑真实的监听器，
 * 每一步都核对：凭证借贷平衡（Journal 保证）、商家待结算余额 = 清分合计。
 */
class SellerSettlementFlowTest {

    static final long SELLER = 9L;
    static final Instant PAID = Instant.parse("2026-12-01T00:00:00Z");

    final List<EntryRow> entries = new ArrayList<>();
    final Map<String, RecognitionRow> rows = new HashMap<>();
    /** 科目 → 借方余额。 */
    final Map<String, BigDecimal> balances = new HashMap<>();

    final ClearingMapper clearingMapper = mock(ClearingMapper.class);
    final RecognitionMapper recognitions = mock(RecognitionMapper.class);
    final LedgerMapper ledgerMapper = mock(LedgerMapper.class);
    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final Clock clock = Clock.fixed(PAID, ZoneOffset.UTC);

    ClearingService clearing;
    LedgerService ledger;
    RevenueLedgerListener listener;

    @BeforeEach
    void setUp() {
        AtomicLong seq = new AtomicLong(1000);
        IdGenerator ids = mock(IdGenerator.class);
        when(ids.nextId()).thenAnswer(i -> seq.incrementAndGet());
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(clearingMapper.effectiveRule(anyLong(), any(), any(), any())).thenReturn(rule("0.1000", "0", true));
        when(clearingMapper.insertEntry(any())).thenAnswer(i -> entries.add(i.getArgument(0)) ? 1 : 0);
        when(clearingMapper.entriesOfOrder(anyString()))
                .thenAnswer(i -> entries.stream()
                        .filter(e -> e.orderNo.equals(i.getArgument(0)))
                        .toList());
        when(clearingMapper.schedule(anyString(), any(), any())).thenAnswer(i -> {
            entries.stream().filter(e -> e.settleAt == null).forEach(e -> e.settleAt = i.getArgument(1));
            return 1;
        });
        when(recognitions.insert(any(), anyLong(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(i -> {
                    RecognitionRow r = new RecognitionRow();
                    r.orderNo = i.getArgument(0);
                    r.sellerId = i.getArgument(1);
                    r.parentOrderNo = i.getArgument(2);
                    r.currency = i.getArgument(3);
                    r.deferredBooked = i.getArgument(4);
                    r.cooperationMode = i.getArgument(7);
                    rows.put(r.orderNo, r);
                    return 1;
                });
        when(recognitions.lock(anyString())).thenAnswer(i -> rows.get((String) i.getArgument(0)));
        when(recognitions.update(any(), any())).thenReturn(1);
        when(ledgerMapper.insertJournalIgnore(anyLong(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(ledgerMapper.insertPosting(anyLong(), any(), any(), any(), any(), any()))
                .thenAnswer(i -> {
                    BigDecimal a = i.getArgument(4);
                    balances.merge(i.getArgument(2), "D".equals(i.getArgument(3)) ? a : a.negate(), BigDecimal::add);
                    return 1;
                });
        clearing = new ClearingService(clearingMapper, ids, key -> Optional.empty(), clock);
        ledger = new LedgerService(ledgerMapper, recognitions, ids, clock, mock(OrderBizCodeQueryApi.class), clearing);
        listener = new RevenueLedgerListener(ledger, recognitions, guard, key -> Optional.empty(), clock, clearing);
    }

    static RuleRow rule(String rate, String minFee, boolean freight) {
        RuleRow r = new RuleRow();
        r.id = 5L;
        r.version = 1;
        r.rate = new BigDecimal(rate);
        r.minFee = new BigDecimal(minFee);
        r.includeFreight = freight;
        return r;
    }

    static AmountDetailBrief d(Long item, String component, String bearer, String amount) {
        return new AmountDetailBrief(item, component, "", bearer, null, Money.usd(amount));
    }

    static OrderLineBrief line(long item, String quantity) {
        return new OrderLineBrief(
                "S1",
                item,
                "GOODS",
                null,
                item + 100,
                item + 200,
                "t",
                null,
                new Quantity(new BigDecimal(quantity)),
                Money.usd("1"),
                Money.usd("1"),
                Map.of());
    }

    static OrderPaid paid(CooperationMode mode, String pay, List<AmountDetailBrief> details) {
        Money zero = Money.zero();
        return new OrderPaid(
                "e-paid",
                "S1",
                PAID,
                "P1",
                1,
                42L,
                SELLER,
                FulfillmentType.values()[0],
                "PAY1",
                "ch_1",
                Money.usd(pay),
                PAID,
                details,
                List.of(line(1, "1"), line(2, "2")),
                zero,
                zero,
                zero,
                zero,
                zero,
                false,
                false,
                false,
                0,
                false,
                mode,
                "self.vsmall.2c");
    }

    /** 设计示例：A 72.73、B 27.27（已扣商家满减），运费 6.99，税 7.60，平台券 5.00，实付 109.59。 */
    static List<AmountDetailBrief> example() {
        return List.of(
                d(1L, "ITEM_PRICE", null, "80.00"),
                d(1L, "ORDER_PROMO", "SELLER", "-7.27"),
                d(1L, "COUPON", "PLATFORM", "-3.64"),
                d(1L, "TAX", null, "5.54"),
                d(2L, "ITEM_PRICE", null, "30.00"),
                d(2L, "ORDER_PROMO", "SELLER", "-2.73"),
                d(2L, "COUPON", "PLATFORM", "-1.36"),
                d(2L, "TAX", null, "2.06"),
                d(null, "FREIGHT", null, "6.99"));
    }

    static RefundSplitBrief split(long item, String component, String bearer, String amount) {
        return new RefundSplitBrief(item, component, "", bearer, Money.usd(amount));
    }

    static AftersaleRefunded refunded(
            String id, String total, String label, String gift, List<GiftOutcome> gifts, RefundSplitBrief... splits) {
        Money zero = Money.zero();
        return new AftersaleRefunded(
                id,
                "A-" + id,
                PAID,
                "A-" + id,
                "S1",
                "P1",
                42L,
                SELLER,
                "R-" + id,
                Money.usd(total),
                zero,
                zero,
                List.of(),
                Money.usd(label),
                Money.usd(gift),
                zero,
                "BUYER",
                true,
                List.of(new RefundedItem(
                        2L, 102L, 202L, "GOODS", new Quantity(BigDecimal.ONE), zero, true, List.of(splits))),
                gifts,
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }

    /** 无理由退 1 个滤网：买家承担 3.00 面单费，实退 10.99。 */
    static AftersaleRefunded exampleRefund(String id) {
        return refunded(
                id,
                "10.99",
                "3.00",
                "0",
                List.of(),
                split(2, "ITEM_PRICE", null, "15.00"),
                split(2, "ORDER_PROMO", "SELLER", "-1.36"),
                split(2, "COUPON", "PLATFORM", "-0.68"),
                split(2, "TAX", null, "1.03"));
    }

    void ship() {
        listener.on(new OrderShipped(
                "e-ship",
                "S1",
                PAID,
                "S1",
                "P1",
                42L,
                SELLER,
                List.of("D1"),
                PAID,
                true,
                DeliveryBy.PLATFORM,
                "self.vsmall.2c"));
    }

    void deliver() {
        listener.on(new OrderDelivered("e-del", "S1", PAID, "S1", "P1", 42L, SELLER, PAID, "self.vsmall.2c", null));
    }

    void assertBalance(String account, String debit) {
        assertThat(balances.getOrDefault(account, BigDecimal.ZERO)).as(account).isEqualByComparingTo(debit);
    }

    BigDecimal entryTotal() {
        return entries.stream().map(e -> e.sellerAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void marketplaceOrderFollowsTheDesignExample() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        assertBalance("BUYER_RECEIPT_SUSPENSE", "109.59");
        assertBalance("MARKETING_EXPENSE", "5.00");
        assertBalance("SALES_TAX_PAYABLE", "-7.60");
        assertBalance("SELLER_PENDING:9", "-96.29");
        assertBalance("COMMISSION_INCOME", "-10.70");
        assertThat(balances).doesNotContainKeys("DEFERRED_REVENUE", "SELF_REVENUE");
        assertThat(entries).extracting(e -> e.commission.toPlainString()).containsExactly("7.27", "2.73", "0.70");

        ship();
        assertThat(balances).doesNotContainKeys("DEFERRED_REVENUE", "SELF_REVENUE", "CONSIGNMENT_COGS");

        listener.on(exampleRefund("r1"));
        // 退 12.28（13.64 − 佣金 1.36），买家付的面单费 3.00 归商家
        assertBalance("SELLER_PENDING:9", "-87.01");
        assertBalance("COMMISSION_INCOME", "-9.34");
        assertBalance("MARKETING_EXPENSE", "4.32");
        assertBalance("SALES_TAX_PAYABLE", "-6.57");
        assertBalance("REFUND_SUSPENSE", "-10.99");
        assertThat(entryTotal()).isEqualByComparingTo("87.01");
    }

    @Test
    void lastRefundReturnsTheRemainingCommission() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        listener.on(exampleRefund("r1"));
        listener.on(refunded(
                "r2",
                "13.98",
                "0",
                "0",
                List.of(),
                split(2, "ITEM_PRICE", null, "15.00"),
                split(2, "ORDER_PROMO", "SELLER", "-1.37"),
                split(2, "COUPON", "PLATFORM", "-0.68"),
                split(2, "TAX", null, "1.03")));
        BigDecimal left = entries.stream()
                .filter(e -> e.itemId == 2L)
                .map(e -> e.commission)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(left).isEqualByComparingTo("0");
        assertThatThrownBy(() -> listener.on(exampleRefund("r3")))
                .hasFieldOrPropertyWithValue("code", "SETTLE_REFUND_EXCEEDS_BOOKED");
    }

    @Test
    void consignmentKeepsRevenueAndBooksSupplierCostWhenRecognized() {
        ledger.on(paid(CooperationMode.CONSIGNMENT, "109.59", example()));
        // 平台是卖家：平台券冲减平台收入，不记营销费用；确认收入前不欠商家
        assertBalance("DEFERRED_REVENUE", "-101.99");
        assertThat(balances).doesNotContainKeys("SELLER_PENDING:9", "MARKETING_EXPENSE", "COMMISSION_INCOME");

        ship();
        assertBalance("SELF_REVENUE", "-101.99");
        assertBalance("CONSIGNMENT_COGS", "96.29");
        assertBalance("SELLER_PENDING:9", "-96.29");

        listener.on(exampleRefund("r1"));
        assertBalance("SELF_REVENUE", "-89.03");
        assertBalance("SELLER_PENDING:9", "-87.01");
        assertBalance("CONSIGNMENT_COGS", "87.01");
        assertThat(entryTotal()).isEqualByComparingTo("87.01");
    }

    @Test
    void consignmentRefundBeforeShippingOnlyBooksTheRemainder() {
        ledger.on(paid(CooperationMode.CONSIGNMENT, "109.59", example()));
        listener.on(exampleRefund("r1"));
        assertThat(balances).doesNotContainKeys("SELLER_PENDING:9");
        ship();
        assertBalance("SELLER_PENDING:9", "-87.01");
        assertBalance("CONSIGNMENT_COGS", "87.01");
    }

    @Test
    void selfOperatedOrderHasNoClearing() {
        ledger.on(paid(CooperationMode.SELF, "109.59", example()));
        ship();
        assertThat(entries).isEmpty();
        assertBalance("SELF_REVENUE", "-101.99");
    }

    @Test
    void missingCommissionRuleFailsInsteadOfChargingNothing() {
        when(clearingMapper.effectiveRule(anyLong(), any(), any(), any())).thenReturn(null);
        assertThatThrownBy(() -> ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example())))
                .hasFieldOrPropertyWithValue("code", "SETTLE_COMMISSION_RULE_MISSING");
        assertThat(balances).isEmpty();
        assertThat(entries).isEmpty();
    }

    @Test
    void minimumFeeIsPerUnitAndNeverExceedsIncome() {
        when(clearingMapper.effectiveRule(anyLong(), any(), any(), any())).thenReturn(rule("0.0100", "2.00", false));
        ledger.on(paid(
                CooperationMode.MARKETPLACE,
                "14.00",
                List.of(
                        d(1L, "ITEM_PRICE", null, "1.50"),
                        d(2L, "ITEM_PRICE", null, "10.00"),
                        d(null, "FREIGHT", null, "2.50"))));
        assertThat(entries).extracting(e -> e.commission.toPlainString()).containsExactly("1.50", "4.00", "0.00");
        listener.on(refunded("r1", "5.00", "0", "0", List.of(), split(2, "ITEM_PRICE", null, "5.00")));
        assertThat(entries.getLast().commission).isEqualByComparingTo("-2.00");
    }

    @Test
    void platformFundedGiftDeductionGoesToThePlatform() {
        ledger.on(paid(
                CooperationMode.MARKETPLACE,
                "20.00",
                List.of(
                        d(2L, "ITEM_PRICE", null, "20.00"),
                        d(1L, "ITEM_PRICE", null, "5.00"),
                        d(1L, "GIFT_PROMO", "PLATFORM", "-5.00"))));
        assertBalance("MARKETING_EXPENSE", "5.00");
        GiftOutcome kept = new GiftOutcome(1L, 101L, new Quantity(BigDecimal.ONE), "DEDUCTED", Money.usd("5.00"));
        listener.on(refunded("r1", "15.00", "0", "5.00", List.of(kept), split(2, "ITEM_PRICE", null, "20.00")));
        assertBalance("MARKETING_EXPENSE", "0");
        // 商家只剩赠品货款 5.00 减佣金 0.50
        assertBalance("SELLER_PENDING:9", "-4.50");
        assertThat(entryTotal()).isEqualByComparingTo("4.50");
    }

    @Test
    void labelFeeAndFreightAdjustmentReduceWhatTheSellerGets() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        listener.on(new ShippingLabelCharged(
                "e-l",
                "PK1",
                PAID,
                "PK1",
                "S1",
                null,
                SELLER,
                "X",
                "PURCHASE",
                Money.usd("5.00"),
                Money.zero(),
                "self.vsmall.2c"));
        assertBalance("SELLER_PENDING:9", "-91.29");
        assertBalance("LOGISTICS_PAYABLE", "-5.00");
        listener.on(new OrderAdjustmentRefunded(
                "e-a",
                "S1",
                PAID,
                "P1",
                SELLER,
                "ADDRESS_CHANGE",
                "AD1",
                "R9",
                List.of(new AdjustmentSplit("FREIGHT", "", null, Money.usd("2.00"))),
                "self.vsmall.2c"));
        assertBalance("SELLER_PENDING:9", "-89.49");
        assertBalance("COMMISSION_INCOME", "-10.50");
        assertThat(entryTotal()).isEqualByComparingTo("89.49");
    }

    @Test
    void releaseTimeIsSevenDaysAfterDeliveryAlsoForLaterEntries() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        assertThat(entries).allMatch(e -> e.settleAt == null);
        deliver();
        listener.on(exampleRefund("r1"));
        assertThat(entries)
                .hasSizeGreaterThan(3)
                .allMatch(e -> LocalDateTime.parse("2026-12-08T00:00:00").equals(e.settleAt));
    }

    @Test
    void disputeLostBeforeShippingTakesBackWhatTheSellerWouldGet() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        new DisputeLedgerListener(ledger, recognitions, mock(DisputeLossQueryApi.class), clock, clearing)
                .on(new OrderClosed(
                        "e-c", "S1", PAID, "P1", 42L, SELLER, "DISPUTE_LOST", true, List.of(), "self.vsmall.2c"));
        assertBalance("SELLER_PENDING:9", "0");
        assertBalance("COMMISSION_INCOME", "0");
        assertBalance("MARKETING_EXPENSE", "0");
        assertBalance("DISPUTE_LOSS", "-101.99");
        assertThat(entryTotal()).isEqualByComparingTo("0");
    }

    /** 已发货后败诉：先整笔记拒付损失，再由商家承担。 */
    List<OpsSettlementApi.DisputeCharge> lostAfterShipping(String amount, String tax) {
        SellerBillMapper bills = mock(SellerBillMapper.class);
        SellerBillMapper.LostDisputeRow d = new SellerBillMapper.LostDisputeRow();
        d.refNo = "DP1";
        d.parentOrderNo = "P1";
        d.lostAmount = new BigDecimal(amount);
        d.currency = "USD";
        when(bills.lockDispute("DP1")).thenReturn(d);
        DisputeLossQueryApi loss = mock(DisputeLossQueryApi.class);
        when(loss.lostParts("DP1", "P1", Money.usd(amount)))
                .thenReturn(List.of(new DisputeLossQueryApi.LostPart("S1", Money.usd(amount), Money.usd(tax))));
        List<OpsSettlementApi.DisputeCharge> out = new DisputeChargeService(
                        bills, recognitions, clearing, ledger, loss, clock)
                .charge("DP1", "not as described", 7);
        verify(bills).releaseHoldByRef(eq("DISPUTE"), eq("DP1"), eq("not as described"), eq(7L), any());
        return out;
    }

    @Test
    void sellerBearsAFullyLostDisputeAfterShipping() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        deliver();
        assertThat(lostAfterShipping("109.59", "7.60")).singleElement().satisfies(c -> {
            assertThat(c.sellerId()).isEqualTo(SELLER);
            assertThat(c.amount()).isEqualTo(Money.usd("96.29"));
        });
        assertBalance("SELLER_PENDING:9", "0");
        assertBalance("COMMISSION_INCOME", "0");
        assertBalance("MARKETING_EXPENSE", "0");
        assertBalance("DISPUTE_LOSS", "-101.99");
        assertThat(entryTotal()).isEqualByComparingTo("0");
    }

    @Test
    void partlyLostDisputeTakesBackTheSameShareOfCommission() {
        ledger.on(paid(CooperationMode.MARKETPLACE, "109.59", example()));
        deliver();
        // 101.99 货款里被扣回一半
        Money charged = lostAfterShipping("51.00", "0.00").getFirst().amount();
        assertThat(charged.amount()).isBetween(new BigDecimal("48.10"), new BigDecimal("48.20"));
        assertThat(balances.get("SELLER_PENDING:9").negate()).isEqualByComparingTo(entryTotal());
        assertThat(entryTotal()).isEqualByComparingTo(new BigDecimal("96.29").subtract(charged.amount()));
    }

    @Test
    void consignmentChargeReducesTheCostOfGoods() {
        ledger.on(paid(CooperationMode.CONSIGNMENT, "109.59", example()));
        deliver();
        lostAfterShipping("109.59", "7.60");
        assertBalance("SELLER_PENDING:9", "0");
        assertBalance("CONSIGNMENT_COGS", "0");
        assertThat(rows.get("S1").costBooked).isEqualByComparingTo("0");
    }

    @Test
    void onlyLostDisputesCanBeCharged() {
        SellerBillMapper bills = mock(SellerBillMapper.class);
        DisputeChargeService s =
                new DisputeChargeService(bills, recognitions, clearing, ledger, mock(DisputeLossQueryApi.class), clock);
        assertThatThrownBy(() -> s.charge("DP1", "r", 7)).hasFieldOrPropertyWithValue("code", "SETTLE_HOLD_NOT_FOUND");
        when(bills.lockDispute("DP1")).thenReturn(new SellerBillMapper.LostDisputeRow());
        assertThatThrownBy(() -> s.charge("DP1", "r", 7))
                .hasFieldOrPropertyWithValue("code", "SETTLE_DISPUTE_NOT_LOST");
    }
}
