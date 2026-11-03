package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 服务券状态与次数守恒、虚拟商品退款金额（迭代 5 切片 5A）。 */
class VirtualDomainTest {

    static final Instant NOW = Instant.parse("2026-11-03T12:00:00Z");

    @Test
    void redeemFreezeRefundAndExpire() {
        VoucherState v = new VoucherState(12, 0, 0, 0, 0, VoucherState.UNUSED);
        v.redeem(2);
        assertThat(v.status()).isEqualTo(VoucherState.PARTIALLY_USED);
        assertThat(v.remaining()).isEqualTo(10);
        v.freeze(10);
        assertThat(v.refunding()).isTrue();
        // 部分冻结后剩余为 0：不能再核销，原因是退款中
        assertThat(v.redeemBlock(null, null, NOW, true, 1, 1)).isEqualTo("refunding");
        v.unfreeze(4);
        assertThat(v.remaining()).isEqualTo(4);
        v.confirmRefund(6);
        assertThat(v.refunded()).isEqualTo(6);
        assertThat(v.status()).isEqualTo(VoucherState.PARTIALLY_USED);
        v.redeem(4);
        assertThat(v.status()).isEqualTo(VoucherState.USED_UP);
        assertThat(v.settled()).isTrue();
        assertThat(v.used() + v.refunded() + v.frozen() + v.expired()).isEqualTo(v.total());
    }

    @Test
    void fullRefundOfAnUnusedVoucherIsRefunded() {
        VoucherState v = new VoucherState(4, 0, 0, 0, 0, VoucherState.UNUSED);
        v.freeze(4);
        v.confirmRefund(4);
        assertThat(v.status()).isEqualTo(VoucherState.REFUNDED);
        assertThat(v.settled()).isTrue();
    }

    @Test
    void reverseRestoresUses() {
        VoucherState v = new VoucherState(2, 0, 0, 0, 0, VoucherState.UNUSED);
        v.redeem(2);
        assertThat(v.status()).isEqualTo(VoucherState.USED_UP);
        v.reverse(1);
        assertThat(v.status()).isEqualTo(VoucherState.PARTIALLY_USED);
        v.reverse(1);
        assertThat(v.status()).isEqualTo(VoucherState.UNUSED);
        assertThatThrownBy(() -> v.reverse(1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void expiryKeepsUsesForAutoRefundOtherwiseVoidsThem() {
        VoucherState auto = new VoucherState(4, 1, 0, 0, 0, VoucherState.PARTIALLY_USED);
        assertThat(auto.expire(true)).isEqualTo(3);
        assertThat(auto.status()).isEqualTo(VoucherState.EXPIRED);
        assertThat(auto.settled()).isFalse(); // 等售后退款
        auto.freeze(3);
        auto.confirmRefund(3);
        assertThat(auto.status()).isEqualTo(VoucherState.EXPIRED);
        assertThat(auto.settled()).isTrue();

        VoucherState forfeit = new VoucherState(4, 1, 0, 0, 0, VoucherState.PARTIALLY_USED);
        assertThat(forfeit.expire(false)).isEqualTo(3);
        assertThat(forfeit.expired()).isEqualTo(3);
        assertThat(forfeit.settled()).isTrue();
    }

    @Test
    void redeemBlocks() {
        Instant from = NOW.minusSeconds(60);
        Instant to = NOW.plusSeconds(3600);
        VoucherState v = new VoucherState(4, 0, 0, 0, 0, VoucherState.UNUSED);
        assertThat(v.redeemBlock(from, to, NOW, true, 1, 2)).isNull();
        assertThat(v.redeemBlock(from, to, NOW, false, 1, 2)).isEqualTo("storeNotEligible");
        assertThat(v.redeemBlock(from, to, NOW, true, 3, 2)).isEqualTo("perRedemption");
        assertThat(v.redeemBlock(from, NOW.minusSeconds(1), NOW, true, 1, 2)).isEqualTo("expired");
        assertThat(v.redeemBlock(NOW.plusSeconds(5), to, NOW, true, 1, 2)).isEqualTo("notStarted");
        VoucherState refunded = new VoucherState(4, 0, 0, 4, 0, VoucherState.REFUNDED);
        assertThat(refunded.redeemBlock(from, to, NOW, true, 1, 2)).isEqualTo("closed");
        VoucherState low = new VoucherState(4, 3, 0, 0, 0, VoucherState.PARTIALLY_USED);
        assertThat(low.redeemBlock(from, to, NOW, true, 2, 2)).isEqualTo("insufficient");
    }

    @Test
    void splitLeavesTheRemainderOnTheLastUnit() {
        assertThat(VirtualRefundMath.split(new BigDecimal("10.00"), 3))
                .containsExactly(new BigDecimal("3.33"), new BigDecimal("3.33"), new BigDecimal("3.34"));
        assertThat(VirtualRefundMath.split(new BigDecimal("10.00"), 1)).containsExactly(new BigDecimal("10.00"));
    }

    @Test
    void voucherRefundIsProportionalAndTheLastRefundRemovesTheTail() {
        BigDecimal pay = new BigDecimal("100.00");
        // 12 次券，退 5 次：floor(100 × 5 / 12) = 41.66
        assertThat(VirtualRefundMath.voucherRefund(pay, BigDecimal.ZERO, 12, 0, 0, 0, 5))
                .isEqualByComparingTo("41.66");
        // 之后用 2 次，再退剩余 5 次：累计 = 100 − floor(100 × 2 / 12) = 83.34，本次 = 83.34 − 41.66 = 41.68
        assertThat(VirtualRefundMath.voucherRefund(pay, new BigDecimal("41.66"), 12, 2, 0, 5, 5))
                .isEqualByComparingTo("41.68");
        // 4 次用 1 次退 3 次：100 − 25 = 75
        assertThat(VirtualRefundMath.voucherRefund(pay, BigDecimal.ZERO, 4, 1, 0, 0, 3))
                .isEqualByComparingTo("75.00");
        // 未用全退 = 实付
        assertThat(VirtualRefundMath.voucherRefund(new BigDecimal("33.33"), BigDecimal.ZERO, 7, 0, 0, 0, 7))
                .isEqualByComparingTo("33.33");
        assertThat(VirtualRefundMath.voucherRefund(pay, BigDecimal.ZERO, 4, 0, 0, 0, 0))
                .isZero();
    }

    @Test
    void credentialRefundMatchesThePerUnitCapOfAftersale() {
        BigDecimal pay = new BigDecimal("10.00");
        assertThat(VirtualRefundMath.credentialRefund(pay, BigDecimal.ZERO, 3, 0, 1))
                .isEqualByComparingTo("3.33");
        // 退完剩余：行实付 − 已退
        assertThat(VirtualRefundMath.credentialRefund(pay, new BigDecimal("3.33"), 3, 1, 2))
                .isEqualByComparingTo("6.67");
        assertThat(VirtualRefundMath.credentialRefund(pay, BigDecimal.ZERO, 3, 0, 3))
                .isEqualByComparingTo("10.00");
        assertThat(List.of(VirtualRefundMath.credentialRefund(pay, BigDecimal.ZERO, 3, 0, 0)))
                .allSatisfy(a -> assertThat(a).isZero());
    }
}
