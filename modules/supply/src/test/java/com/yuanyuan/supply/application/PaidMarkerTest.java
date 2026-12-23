package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * “已付”判定（全局 review H3、iteration-5 #1043）：以 paid_at 为准，last_action 被付款后的写回改掉也不影响；迁移后仍在跑的旧版本只写
 * last_action = PAID，待付款状态下也算已付。
 */
class PaidMarkerTest {

    static final Instant T = Instant.parse("2026-12-22T00:00:00Z");

    @Test
    void paidAtDecidesRegardlessOfLastAction() {
        for (String action : new String[] {"PAID", "NEEDS_ACTION", "SUBMIT", "PAID_HOLD", null}) {
            assertThat(PurchaseOrderWriter.paid("AWAITING_PAYMENT", action, T)).isTrue();
        }
        assertThat(PurchaseOrderWriter.paid("ACCEPTED", "ACCEPTED", T)).isTrue();
    }

    @Test
    void legacyPaidMarkerCountsOnlyWhileAwaitingPayment() {
        assertThat(PurchaseOrderWriter.paid("AWAITING_PAYMENT", "PAID", null)).isTrue();
        assertThat(PurchaseOrderWriter.paid("SUBMITTING", "PAID", null)).isFalse();
        assertThat(PurchaseOrderWriter.paid("AWAITING_PAYMENT", "SUBMIT", null)).isFalse();
        assertThat(PurchaseOrderWriter.paid("AWAITING_PAYMENT", "FUNDS_RETRY", null))
                .isFalse();
    }
}
