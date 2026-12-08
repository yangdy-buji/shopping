package com.yuanyuan.web.buyer.aftersale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.common.BizException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AftersaleStatusParamTest {

    @Test
    void acceptsRepeatedAndCommaSeparatedStatuses() {
        assertThat(AftersaleController.statuses(null)).isEmpty();
        assertThat(AftersaleController.statuses(List.of(""))).isEmpty();
        assertThat(AftersaleController.statuses(List.of("REFUNDING,REFUNDED", "REFUNDED", " CLOSED ")))
                .containsExactly(AftersaleStatus.REFUNDING, AftersaleStatus.REFUNDED, AftersaleStatus.CLOSED);
        assertThat(AftersaleController.statuses(Arrays.asList("WAIT_SELLER_AUDIT", null)))
                .containsExactly(AftersaleStatus.WAIT_SELLER_AUDIT);
    }

    @Test
    void unknownStatusIsRejected() {
        assertThatThrownBy(() -> AftersaleController.statuses(List.of("REFUNDED,NOPE")))
                .isInstanceOf(BizException.class);
    }
}
