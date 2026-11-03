package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecallMailListenerTest {

    @Test
    void variablesCarryOnlyOrderRecallAndLink() {
        OrderRecallRefundRequired e = new OrderRecallRefundRequired(
                "e1",
                "O1",
                Instant.now(),
                7,
                1,
                List.of(9L),
                List.of(10L),
                "PRODUCT_RECALL",
                "RC1",
                "REPLACE",
                "Heater");
        Map<String, String> v = RecallMailListener.variables(e, "https://www.example.com");
        assertThat(v)
                .containsEntry("orderNo", "O1")
                .containsEntry("recallTitle", "Heater")
                .containsEntry("remedyText", "a free replacement")
                .containsEntry("recallUrl", "https://www.example.com/recalls/RC1")
                .hasSize(5);
        assertThat(RecallMailListener.remedyText("REFUND")).isEqualTo("a full refund");
        assertThat(RecallMailListener.remedyText("REPAIR")).isEqualTo("a free repair");
        assertThat(RecallMailListener.remedyText(null)).isEqualTo("a refund");
    }

    @Test
    void legacyBlockEventHasNoRecallFields() {
        OrderRecallRefundRequired e =
                new OrderRecallRefundRequired("e2", "O2", Instant.now(), 7, 1, List.of(), List.of(), "PRODUCT_BLOCKED");
        assertThat(e.recallNo()).isNull();
        assertThat(e.remedy()).isNull();
    }
}
