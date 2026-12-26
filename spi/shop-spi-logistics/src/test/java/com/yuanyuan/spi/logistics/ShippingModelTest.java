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
                        "LABEL",
                        "RETURN_LABEL",
                        "VOID",
                        "TRACKING",
                        "TRACKING_PUSH",
                        "RATE",
                        "ADDRESS",
                        "HANDOVER",
                        "DELIVERY_TIME",
                        "SHIPPING_COST");
        assertThat(TrackStatus.values()).hasSize(7);
        assertThat(VoidStatus.values())
                .extracting(Enum::name)
                .containsExactly("NONE", "SUBMITTED", "REFUNDED", "REJECTED");
    }

    @Test
    void trackingHintKeepsOnlyFourDigitsAndHidesThemInToString() {
        TrackingHint h = TrackingHint.ofPhone("+86 138-0013-8000");
        assertThat(h.phoneLast4()).isEqualTo("8000");
        assertThat(h.toString()).doesNotContain("8000").contains("****");
        assertThat(TrackingHint.ofPhone("123").phoneLast4()).isNull();
        assertThat(TrackingHint.ofPhone(null)).isEqualTo(TrackingHint.NONE);
        assertThat(new TrackingHint("12a4").phoneLast4()).isNull();
        assertThat(new TrackingHint("12345").phoneLast4()).isNull();
    }

    @Test
    void trackingHintOverloadsDelegateByDefault() {
        List<String> calls = new ArrayList<>();
        TrackingPort port = new TrackingPort() {
            @Override
            public void subscribe(com.yuanyuan.spi.CallContext ctx, String carrierCode, String trackingNo) {
                calls.add("subscribe:" + trackingNo);
            }

            @Override
            public List<TrackingEvent> query(com.yuanyuan.spi.CallContext ctx, String carrierCode, String trackingNo) {
                calls.add("query:" + trackingNo);
                return List.of();
            }
        };
        port.subscribe(null, "SF", "SF1", TrackingHint.ofPhone("13800138000"));
        assertThat(port.query(null, "SF", "SF2", TrackingHint.NONE)).isEmpty();
        assertThat(calls).containsExactly("subscribe:SF1", "query:SF2");
    }
}
