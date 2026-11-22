package com.yuanyuan.supply.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 余额流水对账（平台 SPI S9，platform-spi #907）：采购实付 vs 扣款、索赔赔付 vs 退款、流水无对应单据。 */
class WalletReconcilerTest {

    static WalletRecon.Txn pay(String id, String amount, String order) {
        return new WalletRecon.Txn(id, "ORDER_PAYMENT", new BigDecimal(amount), order, "");
    }

    @Test
    void matchedPaymentHasNoDiffAndMismatchIsReported() {
        WalletRecon.Po ok = new WalletRecon.Po("PO1", Set.of("PO1", "CJ1"), new BigDecimal("30.00"));
        WalletRecon.Po off = new WalletRecon.Po("PO2", Set.of("PO2", "CJ2"), new BigDecimal("30.00"));
        WalletRecon.Po unpaid = new WalletRecon.Po("PO3", Set.of("PO3", "CJ3"), new BigDecimal("12.00"));
        List<WalletRecon.Txn> txns = List.of(pay("T1", "-30.00", "CJ1"), pay("T2", "-29.00", "CJ2"));
        List<WalletRecon.Diff> diffs = WalletRecon.diff(
                List.of(ok, off, unpaid),
                List.of(),
                txns,
                Set.of("PO1", "CJ1", "PO2", "CJ2", "PO3", "CJ3"),
                Set.of(),
                txns);
        assertThat(diffs)
                .containsExactlyInAnyOrder(
                        new WalletRecon.Diff(
                                WalletRecon.AMOUNT_MISMATCH,
                                "PO",
                                "PO2",
                                new BigDecimal("30.00"),
                                new BigDecimal("29.00")),
                        new WalletRecon.Diff(
                                WalletRecon.PO_UNPAID, "PO", "PO3", new BigDecimal("12.00"), BigDecimal.ZERO));
    }

    @Test
    void splitOrderPaymentsAreSummedAcrossSupplierOrderIds() {
        WalletRecon.Po split = new WalletRecon.Po("PO4", Set.of("PO4", "CJ4A", "CJ4B"), new BigDecimal("20.00"));
        List<WalletRecon.Txn> txns = List.of(pay("T4A", "-12.00", "CJ4A"), pay("T4B", "-8.00", "CJ4B"));
        assertThat(WalletRecon.diff(List.of(split), List.of(), txns, Set.of("PO4", "CJ4A", "CJ4B"), Set.of(), txns))
                .isEmpty();
    }

    @Test
    void claimRefundMustArriveAsClaimRefundTxn() {
        WalletRecon.Claim c = new WalletRecon.Claim("AS1", Set.of("AS1", "DSP1"), new BigDecimal("12.30"));
        WalletRecon.Txn refund = new WalletRecon.Txn("T5", "CLAIM_REFUND", new BigDecimal("12.30"), "CJ1", "DSP1");
        assertThat(WalletRecon.diff(
                        List.of(), List.of(c), List.of(refund), Set.of("CJ1"), Set.of("AS1", "DSP1"), List.of(refund)))
                .isEmpty();
        assertThat(WalletRecon.diff(List.of(), List.of(c), List.of(), Set.of(), Set.of("AS1", "DSP1"), List.of()))
                .singleElement()
                .satisfies(d -> assertThat(d.type()).isEqualTo(WalletRecon.CLAIM_UNREFUNDED));
    }

    @Test
    void walletOnlyTxnsAreFlaggedOnce() {
        WalletRecon.Txn manual = pay("T6", "-7.50", "CJ-NOWHERE");
        WalletRecon.Txn topUp = new WalletRecon.Txn("T7", "RECHARGE", new BigDecimal("500.00"), "", "");
        assertThat(WalletRecon.diff(
                        List.of(), List.of(), List.of(manual, manual, topUp), Set.of("CJ1"), Set.of(), List.of()))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.type()).isEqualTo(WalletRecon.WALLET_ONLY);
                    assertThat(d.refId()).isEqualTo("T6");
                    assertThat(d.actual()).isEqualByComparingTo("-7.50");
                });
    }
}
