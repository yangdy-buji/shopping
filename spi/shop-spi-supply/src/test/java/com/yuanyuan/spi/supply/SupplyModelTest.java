package com.yuanyuan.spi.supply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SupplyModelTest {

    static final ShipTo SHIP_TO = new ShipTo(
            "Jane Buyer",
            "+1 415 555 0100",
            "jane@example.test",
            "1 Market St",
            "Apt 9",
            "San Francisco",
            "CA",
            "94105",
            "US");

    @Test
    void shipToAndWebhooksDoNotLeakPersonalData() {
        assertThat(SHIP_TO.toString())
                .contains("CA", "US", "941")
                .doesNotContain("Jane", "555", "jane@", "Market", "Apt", "94105", "San Francisco");
        byte[] body = "{\"name\":\"Jane Buyer\"}".getBytes(StandardCharsets.UTF_8);
        RawWebhook raw = new RawWebhook(Map.of("x-sig", "abc"), body, Instant.EPOCH);
        assertThat(raw.toString()).doesNotContain("Jane");
        body[2] = 'X';
        assertThat(new String(raw.body(), StandardCharsets.UTF_8))
                .contains("name")
                .doesNotContain("X");
        raw.body()[0] = 'Z';
        assertThat(raw.body()[0]).isEqualTo((byte) '{');
    }

    @Test
    void invalidModelsFailAsInvalidRequestsNotUnknownOutcomes() {
        assertThatThrownBy(() -> new SubmitOutcome.Accepted(
                        AdapterState.EMPTY, List.of(), CostBreakdown.totalOnly(Money.usd("1"))))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
                    assertThat(e.reasonCode()).contains(SupplyReasons.MODEL_INVALID);
                });
        assertThatThrownBy(() -> new PurchaseLine("1", "V1", 0, Money.usd("1"), null))
                .isInstanceOf(SpiException.class);
        assertThatThrownBy(() -> new SubmitOutcome.InProgress(AdapterState.EMPTY, Duration.ofSeconds(-1)))
                .isInstanceOf(SpiException.class);
    }

    @Test
    void costBreakdownSumsOneCurrency() {
        CostBreakdown c = new CostBreakdown(Money.usd("10.00"), Money.usd("3.50"), null, Money.usd("0.20"), List.of());
        assertThat(c.total()).isEqualTo(Money.usd("13.70"));
        // 一期 Money 只支持 USD（common-core），人民币成本等引入多币种时再测混币种
    }

    @Test
    void requestDefaultsOptionalsAndCopiesLists() {
        PurchaseOrderRequest r = new PurchaseOrderRequest(
                "PO1",
                FulfillmentMode.DROPSHIP_TO_CONSUMER,
                SHIP_TO,
                1,
                "CN",
                null,
                new java.util.ArrayList<>(List.of(new PurchaseLine("1", "V1", 2, Money.usd("3.00"), Map.of()))),
                Money.usd("6.00"),
                Money.usd("6.30"),
                null);
        assertThat(r.preferredShippingOption()).isEqualTo(Optional.empty());
        assertThat(r.ownLabel()).isEmpty();
        assertThatThrownBy(() -> r.lines().add(r.lines().getFirst())).isInstanceOf(UnsupportedOperationException.class);
        assertThat(r.withShipTo(SHIP_TO, 2).addressVersion()).isEqualTo(2);
    }

    @Test
    void sealedTypesCoverTheDesignedVariants() {
        assertThat(SubmitOutcome.class.getPermittedSubclasses()).hasSize(5);
        assertThat(SupplierEvent.class.getPermittedSubclasses()).hasSize(11);
        assertThat(SupplierCapability.values()).hasSize(16);
        assertThat(new SubmitOutcome.InProgress(AdapterState.EMPTY, Duration.ZERO).settled())
                .isFalse();
        assertThat(new SubmitOutcome.Rejected(AdapterState.EMPTY, RejectReason.of(RejectReasonCode.OUT_OF_STOCK))
                        .settled())
                .isTrue();
    }

    @Test
    void contractAnnotationNamesTheArtifact() {
        com.yuanyuan.spi.SpiContract c = SupplierProvider.class.getAnnotation(com.yuanyuan.spi.SpiContract.class);
        assertThat(c.capability()).isEqualTo("supply");
        assertThat(c.version()).isEqualTo("1.0");
    }
}
