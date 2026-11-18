package com.yuanyuan.spi.logistics;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.Address;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 物流契约模型：toString 不泄露个人信息、集合不可变、枚举与平台同值的名字。 */
class ShippingModelTest {

    static final Address ADDR = new Address("1 Main St", "Apt 2", "Austin", "TX", "78701", "US");

    @Test
    void toStringDoesNotLeakPersonalData() {
        String party = new ShippingParty("Jane Doe", "Acme", ADDR, "5125550100", "jane@example.test", true).toString();
        String check = new AddressCheck("Jane Doe", "5125550100", ADDR).toString();
        for (String s : List.of(party, check)) {
            assertThat(s)
                    .doesNotContain("Jane", "5125550100", "jane@", "Main", "Austin", "78701")
                    .contains("TX");
        }
        assertThat(new WebhookRequest(Map.of("x-hmac-signature", "sig"), "{\"secret\":1}".getBytes()).toString())
                .doesNotContain("secret")
                .contains("bytes=12");
    }

    @Test
    void collectionsAreCopied() {
        List<String> services = new ArrayList<>(List.of("UPS_GROUND"));
        ShipmentDraft d = new ShipmentDraft(null, null, null, ShipmentDirection.OUTBOUND, services, null);
        services.clear();
        assertThat(d.candidateServices()).containsExactly("UPS_GROUND");
        assertThat(new ShipmentDraft(null, null, null, null, null, null).candidateServices())
                .isEmpty();
        assertThat(new ShippingNotification(NotificationKind.IGNORED, "e", "t", null, null, null, null, false).events())
                .isEmpty();
        assertThat(new AddressVerification(false, null, false, false, null, null).messages())
                .isEmpty();
    }

    @Test
    void enumsKeepThePlatformNames() {
        assertThat(ShippingCapability.values())
                .extracting(Enum::name)
                .containsExactly(
                        "LABEL", "RETURN_LABEL", "VOID", "TRACKING", "TRACKING_PUSH", "RATE", "ADDRESS", "HANDOVER");
        assertThat(TrackStatus.values()).hasSize(7);
        assertThat(VoidStatus.values())
                .extracting(Enum::name)
                .containsExactly("NONE", "SUBMITTED", "REFUNDED", "REJECTED");
    }
}
