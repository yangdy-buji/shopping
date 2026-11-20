package com.yuanyuan.plugin.supplycj;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.supply.SupplierOrderStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 供应链页「状态映射」表的每一行。 */
class CjStatusMappingTest {

    @ParameterizedTest
    @CsvSource({
        "CREATED,,false,SUBMITTING",
        "IN_CART,,false,SUBMITTING",
        "UNPAID,,false,AWAITING_PAYMENT",
        "UNSHIPPED,PENDING,false,ACCEPTED",
        "UNSHIPPED,PROCESSING,false,IN_FULFILLMENT",
        "UNSHIPPED,,false,ACCEPTED",
        "PENDING,,false,ACCEPTED",
        "PROCESSING,,false,IN_FULFILLMENT",
        "SHIPPED,,false,SHIPPED",
        "SHIPPED,,true,PARTIALLY_SHIPPED",
        "DELIVERED,,false,DELIVERED",
        "CANCELLED,,false,CANCELLED",
        "CLOSED,,false,CANCELLED",
        "OTHER,,false,ACCEPTED",
        "unshipped,processing,false,IN_FULFILLMENT"
    })
    void mapsEveryRow(String status, String sub, boolean partial, SupplierOrderStatus expected) {
        assertThat(CjStatusMapping.map(status, sub, partial)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "CANCELLED,,true,CANCELLED;afterPay=true",
        "CLOSED,,false,CLOSED",
        "UNSHIPPED,PENDING,true,UNSHIPPED:PENDING",
        ",,false,UNKNOWN"
    })
    void rawStatusKeepsTheOriginalAndFlagsCancellationsAfterPayment(
            String status, String sub, boolean paid, String expected) {
        assertThat(CjStatusMapping.raw(status, sub, paid)).isEqualTo(expected);
    }
}
