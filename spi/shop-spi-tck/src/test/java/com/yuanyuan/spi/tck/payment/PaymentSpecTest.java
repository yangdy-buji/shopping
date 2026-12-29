package com.yuanyuan.spi.tck.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.payment.PaymentCapability;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PaymentSpecTest {

    @Test
    void everyPaymentCapabilityMapsToExactlyOnePort() {
        assertThat(PaymentProviderTck.SPEC.capabilities())
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(PaymentCapability.values())
                        .map(Enum::name)
                        .toList());
        assertThat(PaymentProviderTck.SPEC.ports())
                .extracting(p -> p.name())
                .containsExactly(
                        "payments",
                        "refunds",
                        "disputes",
                        "reconciliation",
                        "wallet",
                        "shippingInfo",
                        "sellerPayouts",
                        "splitSettlement",
                        "sellerApplyments");
    }
}
