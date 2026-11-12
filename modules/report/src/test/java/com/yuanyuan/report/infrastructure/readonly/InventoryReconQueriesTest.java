package com.yuanyuan.report.infrastructure.readonly;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.DeliveryStatus;
import org.junit.jupiter.api.Test;

/** 库存对账“未出库”口径引用履约 api 的状态集合（UAT E18，变更 iteration-5 #722）。 */
class InventoryReconQueriesTest {

    @Test
    void unshippedStatusesComeFromTheFulfillmentApi() {
        assertThat(InventoryReconQueries.UNSHIPPED_STATUSES)
                .containsExactlyInAnyOrderElementsOf(DeliveryStatus.awaitingOutboundNames())
                .contains(DeliveryStatus.PENDING_PROVIDER_PICKUP.name())
                .doesNotContain(
                        DeliveryStatus.SHIPPED.name(),
                        DeliveryStatus.DELIVERED.name(),
                        DeliveryStatus.INTERCEPTED.name(),
                        DeliveryStatus.CANCELLED.name());
    }

    @Test
    void sqlBindsTheStatusesInsteadOfListingLiterals() {
        assertThat(InventoryReconQueries.UNSHIPPED_SQL).contains("d.status IN (:statuses)");
        for (DeliveryStatus s : DeliveryStatus.values()) {
            assertThat(InventoryReconQueries.UNSHIPPED_SQL).doesNotContain("'" + s.name() + "'");
        }
    }
}
