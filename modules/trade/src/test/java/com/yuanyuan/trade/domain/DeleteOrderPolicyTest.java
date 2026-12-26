package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 买家删除订单的判定（iteration-5 #1057）：只在已完成、已取消时出现；售后或拒付处理中不可用。 */
class DeleteOrderPolicyTest {

    private static Optional<ActionView> delete(OrderStatus status, boolean openAftersale, boolean dispute) {
        return new DefaultOrderActionPolicy()
                        .compute(
                                DefaultOrderActionPolicy.context(new DefaultOrderActionPolicy.OrderFacts(
                                        FulfillmentType.PHYSICAL,
                                        status,
                                        null,
                                        0,
                                        1,
                                        false,
                                        null,
                                        false,
                                        openAftersale,
                                        dispute)),
                                Viewer.BUYER,
                                Instant.EPOCH)
                        .stream()
                        .filter(a -> a.code().equals(OrderActionCodes.DELETE))
                        .findFirst();
    }

    @Test
    void completedAndClosedOrdersCanBeDeleted() {
        assertThat(delete(OrderStatus.COMPLETED, false, false))
                .hasValueSatisfying(a -> assertThat(a.enabled()).isTrue());
        assertThat(delete(OrderStatus.CLOSED, false, false))
                .hasValueSatisfying(a -> assertThat(a.enabled()).isTrue());
    }

    @Test
    void activeOrdersHaveNoDeleteAction() {
        assertThat(delete(OrderStatus.WAIT_PAY, false, false)).isEmpty();
        assertThat(delete(OrderStatus.WAIT_SHIP, false, false)).isEmpty();
        assertThat(delete(OrderStatus.SHIPPED, false, false)).isEmpty();
    }

    @Test
    void openAftersaleOrDisputeBlocksDelete() {
        assertThat(delete(OrderStatus.COMPLETED, true, false)).hasValueSatisfying(a -> {
            assertThat(a.enabled()).isFalse();
            assertThat(a.reasonText().key()).isEqualTo("TRADE_ACTION_NOT_ALLOWED.deleteAftersaleOpen");
        });
        assertThat(delete(OrderStatus.COMPLETED, false, true)).hasValueSatisfying(a -> {
            assertThat(a.enabled()).isFalse();
            assertThat(a.reasonText().key()).isEqualTo("TRADE_ACTION_NOT_ALLOWED.disputeHold");
        });
    }
}
