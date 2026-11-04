package com.yuanyuan.common.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class FulfillmentEnumsTest {

    @Test
    void parseIgnoresCaseAndRejectsUnknown() {
        assertThat(FulfillmentType.parse(" physical ")).contains(FulfillmentType.PHYSICAL);
        assertThat(FulfillmentType.parse("Voucher")).contains(FulfillmentType.VOUCHER);
        assertThat(FulfillmentType.parse("ON_SITE_SERVICE")).isEmpty();
        assertThat(FulfillmentType.parse(" ")).isEmpty();
        assertThat(FulfillmentType.parse(null)).isEmpty();
        assertThat(DeliveryBy.parse("seller")).contains(DeliveryBy.SELLER);
        assertThat(DeliveryBy.parse("CARRIER")).isEmpty();
    }

    @Test
    void defaultsKeepHistoricalSemantics() {
        assertThat(FulfillmentType.orPhysical(null)).isEqualTo(FulfillmentType.PHYSICAL);
        assertThat(FulfillmentType.orPhysical(FulfillmentType.VOUCHER)).isEqualTo(FulfillmentType.VOUCHER);
        assertThat(DeliveryBy.orPlatform(null)).isEqualTo(DeliveryBy.PLATFORM);
        assertThat(DeliveryBy.fromModes(null)).isEqualTo(DeliveryBy.PLATFORM);
        assertThat(DeliveryBy.fromModes(List.of())).isEqualTo(DeliveryBy.PLATFORM);
        assertThat(DeliveryBy.fromModes(Arrays.asList((DeliveryBy) null))).isEqualTo(DeliveryBy.PLATFORM);
        assertThat(DeliveryBy.fromModes(List.of(DeliveryBy.SELLER, DeliveryBy.PLATFORM)))
                .isEqualTo(DeliveryBy.SELLER);
    }

    @Test
    void namesKeepDeclarationOrder() {
        assertThat(FulfillmentType.names()).containsExactly("PHYSICAL", "VOUCHER", "CREDENTIAL", "SERVICE_APPOINTMENT");
        assertThat(DeliveryBy.names()).containsExactly("PLATFORM", "SELLER");
    }
}
