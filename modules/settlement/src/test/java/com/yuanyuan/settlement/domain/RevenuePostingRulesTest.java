package com.yuanyuan.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.GiftOutcome;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.trade.AdjustmentSplit;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 迭代 3 记账规则：收入确认、退款拆分（资金与结算 §5 示例的自营口径）、改地址差额、面单费、赔付。 */
class RevenuePostingRulesTest {

    static RefundSplitBrief s(String component, String amount) {
        return new RefundSplitBrief(1L, component, "", "PLATFORM", Money.usd(amount));
    }

    static AftersaleRefunded refunded(
            String total, String label, String gift, List<RefundSplitBrief> splits, List<RefundSplitBrief> freight) {
        return new AftersaleRefunded(
                "e-ref",
                "AS1",
                Instant.EPOCH,
                "AS1",
                "PO1-1",
                "PO1",
                42L,
                1L,
                "RF1",
                Money.usd(total),
                Money.zero(),
                Money.zero(),
                freight,
                Money.usd(label),
                Money.usd(gift),
                Money.zero(),
                "BUYER",
                true,
                List.of(new RefundedItem(
                        1L, 10L, 100L, "GOODS", new Quantity(BigDecimal.ONE), Money.usd("13.99"), true, splits)),
                List.<GiftOutcome>of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }

    static Money amount(Journal j, String account, String direction) {
        return j.postings().stream()
                .filter(p -> p.accountCode().equals(account) && p.direction().equals(direction))
                .map(Posting::amount)
                .reduce(Money.zero(), Money::plus);
    }

    @Test
    void recognitionMovesDeferredToRevenueAndSkipsZero() {
        Journal j = PostingRules.forRecognition("PO1-1", "e1", Instant.EPOCH, Money.usd("96.29"));
        assertThat(j.bizType()).isEqualTo("REVENUE");
        assertThat(amount(j, "DEFERRED_REVENUE", "D")).isEqualTo(Money.usd("96.29"));
        assertThat(amount(j, "SELF_REVENUE", "C")).isEqualTo(Money.usd("96.29"));
        assertThat(PostingRules.forRecognition("PO1-1", "e1", Instant.EPOCH, Money.zero()))
                .isNull();
        assertThat(PostingRules.forRecognition("PO1-1", "e1", Instant.EPOCH, null))
                .isNull();
    }

    /** 设计 §5.5 第 ① 步：退 1 个滤网 13.99，买家承担面单 3.00，实退 10.99；自营券冲减收入，借 SELF_REVENUE 12.96 + 税 1.03。 */
    @Test
    void aftersaleRefundGoldenExampleSelfOperated() {
        AftersaleRefunded e = refunded(
                "10.99",
                "3.00",
                "0",
                List.of(s("ITEM_PRICE", "15.00"), s("ORDER_PROMO", "-1.36"), s("COUPON", "-0.68"), s("TAX", "1.03")),
                List.of());
        PostingRules.RefundBreakdown b = PostingRules.breakdown(e);
        assertThat(b.revenue()).isEqualTo(Money.usd("12.96"));
        assertThat(b.tax()).isEqualTo(Money.usd("1.03"));
        Journal after = PostingRules.forAftersaleRefunded(e, b, true);
        assertThat(amount(after, "SELF_REVENUE", "D")).isEqualTo(Money.usd("12.96"));
        assertThat(amount(after, "SALES_TAX_PAYABLE", "D")).isEqualTo(Money.usd("1.03"));
        assertThat(amount(after, "REFUND_SUSPENSE", "C")).isEqualTo(Money.usd("10.99"));
        assertThat(amount(after, "SELF_LOGISTICS_COST", "C")).isEqualTo(Money.usd("3.00"));
        Journal before = PostingRules.forAftersaleRefunded(e, b, false);
        assertThat(amount(before, "DEFERRED_REVENUE", "D")).isEqualTo(Money.usd("12.96"));
        assertThat(amount(before, "SELF_REVENUE", "D")).isEqualTo(Money.zero());
    }

    /**
     * 赔付券拆分（变更 iteration-4 #360）：同一行营销券 -0.68 冲减收入，赔付券 -2.00（purpose = COMPENSATION）不冲减收入，
     * 而是贷记 COMPENSATION_COUPON_LIABILITY（与付款时借记对称）；收入按不含赔付券的毛额冲减，借贷平衡。
     */
    @Test
    void compensationCouponSplitRestoresLiabilityInsteadOfRevenue() {
        AftersaleRefunded e = refunded(
                "11.35",
                "0",
                "0",
                List.of(
                        s("ITEM_PRICE", "13.00"),
                        s("COUPON", "-0.68"),
                        new RefundSplitBrief(1L, "COUPON", "77", "PLATFORM", Money.usd("-2.00"), "COMPENSATION"),
                        new RefundSplitBrief(1L, "TAX", "", null, Money.usd("1.03"), null)),
                List.of());
        PostingRules.RefundBreakdown b = PostingRules.breakdown(e);
        assertThat(b.revenue()).isEqualTo(Money.usd("12.32"));
        assertThat(b.compensation()).isEqualTo(Money.usd("2.00"));
        Journal j = PostingRules.forAftersaleRefunded(e, b, true);
        assertThat(amount(j, "SELF_REVENUE", "D")).isEqualTo(Money.usd("12.32"));
        assertThat(amount(j, "SALES_TAX_PAYABLE", "D")).isEqualTo(Money.usd("1.03"));
        assertThat(amount(j, "REFUND_SUSPENSE", "C")).isEqualTo(Money.usd("11.35"));
        assertThat(amount(j, "COMPENSATION_COUPON_LIABILITY", "C")).isEqualTo(Money.usd("2.00"));
        // 旧事件（purpose 为空）仍按营销券冲减收入
        AftersaleRefunded legacy = refunded(
                "11.35",
                "0",
                "0",
                List.of(s("ITEM_PRICE", "13.00"), s("COUPON", "-0.68"), s("COUPON", "-2.00"), s("TAX", "1.03")),
                List.of());
        assertThat(PostingRules.breakdown(legacy).revenue()).isEqualTo(Money.usd("10.32"));
        assertThat(PostingRules.breakdown(legacy).compensation()).isEqualTo(Money.zero());
    }

    @Test
    void giftDeductionStaysInRevenueAndFreightSplitsCount() {
        AftersaleRefunded e = refunded(
                "18.00",
                "0",
                "5.00",
                List.of(s("ITEM_PRICE", "20.00"), s("TAX", "1.00")),
                List.of(s("FREIGHT", "1.80"), s("TAX", "0.20")));
        PostingRules.RefundBreakdown b = PostingRules.breakdown(e);
        assertThat(b.tax()).isEqualTo(Money.usd("1.20"));
        assertThat(b.revenue()).isEqualTo(Money.usd("16.80"));
        Journal j = PostingRules.forAftersaleRefunded(e, b, false);
        assertThat(amount(j, "REFUND_SUSPENSE", "C")).isEqualTo(Money.usd("18.00"));
    }

    @Test
    void zeroRefundHasNoJournal() {
        AftersaleRefunded e = refunded("0", "0", "0", List.of(s("ITEM_PRICE", "0"), s("GIFT_PROMO", "0")), null);
        assertThat(PostingRules.forAftersaleRefunded(e, PostingRules.breakdown(e), true))
                .isNull();
    }

    @Test
    void refundTotalMismatchIsRejected() {
        AftersaleRefunded e = refunded("11.00", "3.00", "0", List.of(s("ITEM_PRICE", "13.99")), null);
        assertThatThrownBy(() -> PostingRules.breakdown(e))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "SETTLE_EVENT_AMOUNT_MISMATCH");
    }

    @Test
    void addressChangeAdjustment() {
        OrderAdjustmentRefunded e = new OrderAdjustmentRefunded(
                "e-adj",
                "PO1-1",
                Instant.EPOCH,
                "PO1",
                1L,
                "ADDRESS_CHANGE",
                "AC1",
                "RF2",
                List.of(
                        new AdjustmentSplit("FREIGHT", "", null, Money.usd("3.00")),
                        new AdjustmentSplit("SHIPPING_PROMO", "P1", "SELLER", Money.usd("-1.00")),
                        new AdjustmentSplit("TAX", "calc_1", null, Money.usd("0.40")),
                        new AdjustmentSplit("REGULATORY_FEE", "", null, Money.usd("0.27"))),
                "self.vsmall.2c");
        PostingRules.RefundBreakdown b = PostingRules.breakdown(e);
        Journal j = PostingRules.forAdjustmentRefunded(e, b, false);
        assertThat(j.bizType()).isEqualTo("ADJUSTMENT");
        assertThat(amount(j, "DEFERRED_REVENUE", "D")).isEqualTo(Money.usd("2.00"));
        assertThat(amount(j, "SALES_TAX_PAYABLE", "D")).isEqualTo(Money.usd("0.67"));
        assertThat(amount(j, "REFUND_SUSPENSE", "C")).isEqualTo(Money.usd("2.67"));
        assertThat(amount(PostingRules.forAdjustmentRefunded(e, b, true), "SELF_REVENUE", "D"))
                .isEqualTo(Money.usd("2.00"));
        OrderAdjustmentRefunded empty = new OrderAdjustmentRefunded(
                "e", "PO1-1", Instant.EPOCH, "PO1", 1L, "ADDRESS_CHANGE", "AC", "RF", null, "self.vsmall.2c");
        assertThat(PostingRules.forAdjustmentRefunded(empty, PostingRules.breakdown(empty), false))
                .isNull();
    }

    static ShippingLabelCharged label(String type, String amount, long seller) {
        return new ShippingLabelCharged(
                "e-" + type,
                "PK1",
                Instant.EPOCH,
                "PK1",
                "PO1-1",
                null,
                seller,
                "EASYPOST",
                type,
                Money.usd(amount),
                Money.zero(),
                "self.vsmall.2c");
    }

    @Test
    void shippingLabelCostAndVoidRefund() {
        Journal buy = PostingRules.forShippingLabel(label("PURCHASE", "7.25", 1L));
        assertThat(amount(buy, "SELF_LOGISTICS_COST", "D")).isEqualTo(Money.usd("7.25"));
        assertThat(amount(buy, "LOGISTICS_PAYABLE", "C")).isEqualTo(Money.usd("7.25"));
        Journal voided = PostingRules.forShippingLabel(label("VOID_REFUND", "7.25", 1L));
        assertThat(amount(voided, "SELF_LOGISTICS_COST", "C")).isEqualTo(Money.usd("7.25"));
        assertThat(amount(voided, "LOGISTICS_PAYABLE", "D")).isEqualTo(Money.usd("7.25"));
        Journal adjustDown = PostingRules.forShippingLabel(label("ADJUSTMENT", "-0.50", 1L));
        assertThat(amount(adjustDown, "SELF_LOGISTICS_COST", "C")).isEqualTo(Money.usd("0.50"));
        Journal merchant = PostingRules.forShippingLabel(label("PURCHASE", "5.00", 9L));
        assertThat(amount(merchant, "LOGISTICS_RECEIVABLE:9", "D")).isEqualTo(Money.usd("5.00"));
        assertThat(PostingRules.forShippingLabel(label("PURCHASE", "0", 1L))).isNull();
    }

    static CompensationPaid comp(String bearer, long seller, Long couponId, String method) {
        return new CompensationPaid(
                "e-c",
                "CP1",
                Instant.EPOCH,
                "CP1",
                "CASE",
                "C1",
                "C1",
                null,
                "PO1-1",
                42L,
                seller,
                bearer,
                "SOOTHE",
                Money.usd("20.00"),
                method,
                couponId,
                "self.vsmall.2c");
    }

    @Test
    void compensationCouponAndManualPayout() {
        Journal coupon = PostingRules.forCompensation(comp("PLATFORM", 1L, 77L, "COUPON"));
        assertThat(amount(coupon, "COMPENSATION_EXPENSE", "D")).isEqualTo(Money.usd("20.00"));
        assertThat(amount(coupon, "COMPENSATION_COUPON_LIABILITY", "C")).isEqualTo(Money.usd("20.00"));
        Journal manual = PostingRules.forCompensation(comp("SELLER", 1L, null, "MANUAL"));
        assertThat(amount(manual, "PLATFORM_BANK", "C")).isEqualTo(Money.usd("20.00"));
        Journal merchant = PostingRules.forCompensation(comp("SELLER", 9L, 5L, "COUPON"));
        assertThat(amount(merchant, "COMPENSATION_ADVANCE", "D")).isEqualTo(Money.usd("20.00"));
    }
}
