package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 付款后“已付”标记不被 submit 的写回覆盖（全局 review H3：覆盖后下一轮会再次发起付款）。 */
class PaidMarkerTest {

    @Test
    void submitAfterPaymentKeepsThePaidMarker() {
        assertThat(PurchaseOrderSubmitter.paid("AWAITING_PAYMENT", "PAID")).isTrue();
        // null = 条件更新里不改 last_action
        assertThat(PurchaseOrderSubmitter.actionAfterSubmit("AWAITING_PAYMENT", "PAID"))
                .isNull();
    }

    @Test
    void submitBeforePaymentRecordsSubmit() {
        assertThat(PurchaseOrderSubmitter.actionAfterSubmit("SUBMITTING", "START"))
                .isEqualTo("SUBMIT");
        assertThat(PurchaseOrderSubmitter.actionAfterSubmit("AWAITING_PAYMENT", "FUNDS_RETRY"))
                .isEqualTo("SUBMIT");
        // PAID 只在待付款状态下才是“已付”
        assertThat(PurchaseOrderSubmitter.paid("SUBMITTING", "PAID")).isFalse();
    }
}
