package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy.OrderActionContext;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 买家确认收货的判定（中国站 §5.11 第 3 条，C4-1a，cn-#40）。站点白名单由中国站集成测试覆盖，这里在美国站口径下验证。 */
class ConfirmReceiptPolicyTest {

    private static final Instant AUTO_AT = Instant.parse("2026-12-20T00:00:00Z");

    private static OrderActionContext ctx(OrderStatus status, boolean held) {
        return new OrderActionContext(
                status,
                BuiltinFlow.FLOW_CODE,
                status.name(),
                Map.of(Viewer.BUYER, Set.of(OrderActionCodes.CONFIRM_RECEIPT)),
                FulfillmentType.PHYSICAL,
                0,
                1,
                false,
                true,
                null,
                AUTO_AT,
                held,
                null,
                held,
                true,
                List.of(),
                null);
    }

    private static ActionView eval(OrderStatus status, boolean held) {
        return new DefaultOrderActionPolicy()
                .evaluate(OrderActionCodes.CONFIRM_RECEIPT, ctx(status, held), Viewer.BUYER, Instant.EPOCH);
    }

    @Test
    void shippedWithoutHoldCanConfirmAndShowsAutoConfirmTime() {
        ActionView v = eval(OrderStatus.SHIPPED, false);
        assertThat(v.enabled()).isTrue();
        assertThat(v.deadline()).isEqualTo(AUTO_AT);
    }

    @Test
    void holdOrOtherStatusBlocksConfirm() {
        assertThat(eval(OrderStatus.SHIPPED, true).enabled()).isFalse();
        assertThat(eval(OrderStatus.SHIPPED, true).reasonText().key())
                .isEqualTo("TRADE_ACTION_NOT_ALLOWED.receiptHeld");
        assertThat(eval(OrderStatus.WAIT_SHIP, false).enabled()).isFalse();
        assertThat(eval(OrderStatus.COMPLETED, false).reasonText().key())
                .isEqualTo("TRADE_ACTION_NOT_ALLOWED.receiptShippedOnly");
    }

    @Test
    void usSiteWhitelistHasNoConfirmReceipt() {
        for (FulfillmentType t : FulfillmentType.values()) {
            assertThat(BuiltinFlow.stageActions(OrderStatus.SHIPPED, t).getOrDefault(Viewer.BUYER, Set.of()))
                    .doesNotContain(OrderActionCodes.CONFIRM_RECEIPT);
        }
    }
}
