package com.yuanyuan.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import com.yuanyuan.settlement.domain.DropshipPostingRules.DropshipCost;
import com.yuanyuan.settlement.domain.DropshipPostingRules.DropshipCostLine;
import com.yuanyuan.settlement.domain.DropshipPostingRules.DropshipPackage;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 直发成本个别计价规则（平台 SPI S7；用户 2026-11-21 决定，platform-spi #897–#899）：一笔两行两包裹，两张凭证合计等于采购单实付、每张借贷平衡；
 * 尾差、拆包顺序、贷方科目按付款方式；索赔冲减借贷平衡，补发 / 驳回不出凭证。
 */
class DropshipPostingRulesTest {

    static final Instant AT = Instant.parse("2026-11-21T10:00:00Z");

    /** 采购单实付 30.00：行 1 两件 × 9.99、行 2 一件 × 10.01，Σ = 29.99，尾差 0.01 记在最后一行（#328）。 */
    static DropshipCost cost(String paymentMode) {
        return new DropshipCost(
                "PO1",
                paymentMode,
                Money.usd("30.00"),
                List.of(
                        new DropshipCostLine(11L, 2, Money.usd("9.99")),
                        new DropshipCostLine(12L, 1, Money.usd("10.01"))));
    }

    static DropshipPackage pkg(String no, Map<Long, BigDecimal> q) {
        return new DropshipPackage(no, AT, q);
    }

    static Money debit(Journal j, String account) {
        return j.postings().stream()
                .filter(p -> p.accountCode().equals(account) && Posting.DEBIT.equals(p.direction()))
                .map(Posting::amount)
                .reduce(Money.usd("0"), Money::plus);
    }

    static Money credit(Journal j, String account) {
        return j.postings().stream()
                .filter(p -> p.accountCode().equals(account) && Posting.CREDIT.equals(p.direction()))
                .map(Posting::amount)
                .reduce(Money.usd("0"), Money::plus);
    }

    @Test
    void lineTotalsCarryTheRoundingTailOnTheLastLine() {
        Map<Long, Money> t = DropshipPostingRules.dropshipLineTotals(cost("PREPAID_WALLET"));
        assertThat(t.get(11L)).isEqualTo(Money.usd("19.98"));
        assertThat(t.get(12L)).isEqualTo(Money.usd("10.02"));
    }

    @Test
    void twoLinesTwoPackagesSumToTheActualTotal() {
        DropshipCost c = cost("PREPAID_WALLET");
        Map<Long, BigDecimal> shipped = new HashMap<>();
        // 包裹 1：行 1 一件 + 行 2 一件
        DropshipPackage p1 = pkg("PK1", Map.of(11L, BigDecimal.ONE, 12L, BigDecimal.ONE));
        Journal j1 = DropshipPostingRules.forDropshipShipment(c, shipped, p1);
        shipped.merge(11L, BigDecimal.ONE, BigDecimal::add);
        shipped.merge(12L, BigDecimal.ONE, BigDecimal::add);
        // 包裹 2：行 1 剩下一件，补齐全部件数
        DropshipPackage p2 = pkg("PK2", Map.of(11L, BigDecimal.ONE));
        Journal j2 = DropshipPostingRules.forDropshipShipment(c, shipped, p2);

        assertThat(j1.bizType()).isEqualTo("COGS");
        assertThat(j1.bizNo()).isEqualTo("PK1");
        assertThat(j1.sourceEventId()).isEqualTo("settlement:dropship-cogs:PK1");
        assertThat(debit(j1, PostingRules.DROPSHIP_COGS)).isEqualTo(Money.usd("20.01")); // 9.99 + 10.02
        assertThat(credit(j1, PostingRules.SUPPLIER_PREPAID)).isEqualTo(Money.usd("20.01"));
        assertThat(debit(j2, PostingRules.DROPSHIP_COGS)).isEqualTo(Money.usd("9.99"));
        assertThat(credit(j2, PostingRules.SUPPLIER_PREPAID)).isEqualTo(Money.usd("9.99"));
        assertThat(debit(j1, PostingRules.DROPSHIP_COGS).plus(debit(j2, PostingRules.DROPSHIP_COGS)))
                .isEqualTo(Money.usd("30.00"));
    }

    @Test
    void anyShippingOrderEndsAtTheActualTotal() {
        // 行 1 三件、实付 10.00（每件 3.33，行总 10.00 含尾差 0.01）：三个包裹各一件 → 3.33、3.34、3.33，合计 10.00
        DropshipCost c = new DropshipCost(
                "PO2", "CREDIT_TERMS", Money.usd("10.00"), List.of(new DropshipCostLine(21L, 3, Money.usd("3.33"))));
        Map<Long, BigDecimal> shipped = new HashMap<>();
        Money sum = Money.usd("0");
        for (int i = 1; i <= 3; i++) {
            Money a = DropshipPostingRules.dropshipPackageAmount(c, shipped, pkg("P" + i, Map.of(21L, BigDecimal.ONE)));
            sum = sum.plus(a);
            shipped.merge(21L, BigDecimal.ONE, BigDecimal::add);
        }
        assertThat(sum).isEqualTo(Money.usd("10.00"));
        // 超发（供应商多报件数）不超过行总成本
        assertThat(DropshipPostingRules.dropshipPackageAmount(c, shipped, pkg("P4", Map.of(21L, BigDecimal.ONE))))
                .isEqualTo(Money.usd("0.00"));
        assertThat(DropshipPostingRules.forDropshipShipment(c, shipped, pkg("P4", Map.of(21L, BigDecimal.ONE))))
                .isNull();
    }

    @Test
    void creditAccountFollowsTheSupplierPaymentMode() {
        Map<Long, BigDecimal> none = Map.of();
        DropshipPackage all = pkg("PK9", Map.of(11L, new BigDecimal("2"), 12L, BigDecimal.ONE));
        Journal prepaid = DropshipPostingRules.forDropshipShipment(cost("PREPAID_WALLET"), none, all);
        assertThat(credit(prepaid, PostingRules.SUPPLIER_PREPAID)).isEqualTo(Money.usd("30.00"));
        for (String mode : new String[] {"CREDIT_TERMS", "OFFLINE", "PAY_PER_ORDER", "", null}) {
            Journal j = DropshipPostingRules.forDropshipShipment(cost(mode), none, all);
            assertThat(credit(j, PostingRules.PURCHASE_PAYABLE)).as(mode).isEqualTo(Money.usd("30.00"));
            assertThat(debit(j, PostingRules.DROPSHIP_COGS)).as(mode).isEqualTo(Money.usd("30.00"));
        }
    }

    @Test
    void linesOutsideThePurchaseOrderAreIgnored() {
        assertThat(DropshipPostingRules.forDropshipShipment(
                        cost("PREPAID_WALLET"), Map.of(), pkg("PKX", Map.of(99L, BigDecimal.ONE))))
                .isNull();
    }

    @Test
    void claimRefundToBalanceOrReceivableReducesDropshipCogs() {
        Journal wallet = DropshipPostingRules.forSupplierClaimSettled(
                "CL1", SupplierClaimSettled.REFUND_TO_BALANCE, Money.usd("12.30"), AT);
        assertThat(wallet.bizType()).isEqualTo("SUPPLIER_CLAIM");
        assertThat(wallet.bizNo()).isEqualTo("CL1");
        assertThat(wallet.sourceEventId()).isEqualTo("settlement:supplier-claim:CL1");
        assertThat(debit(wallet, PostingRules.SUPPLIER_PREPAID)).isEqualTo(Money.usd("12.30"));
        assertThat(credit(wallet, PostingRules.DROPSHIP_COGS)).isEqualTo(Money.usd("12.30"));

        Journal receivable = DropshipPostingRules.forSupplierClaimSettled(
                "CL2", SupplierClaimSettled.RECEIVABLE, Money.usd("5.00"), AT);
        assertThat(debit(receivable, PostingRules.SUPPLIER_CLAIM_RECEIVABLE)).isEqualTo(Money.usd("5.00"));
        assertThat(credit(receivable, PostingRules.DROPSHIP_COGS)).isEqualTo(Money.usd("5.00"));
    }

    @Test
    void reshipRejectedOrZeroClaimPostsNothing() {
        assertThat(DropshipPostingRules.forSupplierClaimSettled("CL3", SupplierClaimSettled.RESHIP, Money.usd("0"), AT))
                .isNull();
        assertThat(DropshipPostingRules.forSupplierClaimSettled(
                        "CL4", SupplierClaimSettled.REJECTED, Money.usd("0"), AT))
                .isNull();
        assertThat(DropshipPostingRules.forSupplierClaimSettled(
                        "CL5", SupplierClaimSettled.REFUND_TO_BALANCE, Money.usd("0"), AT))
                .isNull();
        assertThat(DropshipPostingRules.forSupplierClaimSettled("CL6", "UNKNOWN", Money.usd("3.00"), AT))
                .isNull();
    }

    @Test
    void walletTopUpDebitsPrepaidAndCreditsBank() {
        Journal j = DropshipPostingRules.forSupplierTopUp("cj-main:TXN1", Money.usd("500.00"), AT);
        assertThat(j.bizType()).isEqualTo("SUPPLIER_TOPUP");
        assertThat(j.sourceEventId()).isEqualTo("settlement:supplier-topup:cj-main:TXN1");
        assertThat(debit(j, PostingRules.SUPPLIER_PREPAID)).isEqualTo(Money.usd("500.00"));
        assertThat(credit(j, PostingRules.PLATFORM_BANK)).isEqualTo(Money.usd("500.00"));
        assertThat(DropshipPostingRules.forSupplierTopUp("x", Money.usd("0"), AT))
                .isNull();
    }
}
