package com.yuanyuan.plugin.supplymanual;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.PurchaseLine;
import com.yuanyuan.spi.supply.PurchaseOrderRequest;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.SubmitOutcome;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import com.yuanyuan.spi.tck.supply.SupplierProviderTck;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 人工供应商的协议细节（TCK 之外）：各阶段的结果、缺省值、非法状态。 */
class ManualSupplierProviderTest {

    private final ManualSupplierProvider provider = new ManualSupplierProvider();
    private final PurchaseOrderRequest req = new PurchaseOrderRequest(
            "PO123",
            FulfillmentMode.DROPSHIP_TO_CONSUMER,
            SupplierProviderTck.SAMPLE_SHIP_TO,
            1,
            "",
            Optional.empty(),
            List.of(new PurchaseLine("1", "SKU", 3, Money.usd("2.00"), Map.of())),
            Money.usd("6.00"),
            Money.usd("6.30"),
            Optional.empty());

    private SubmitOutcome submit(String json) {
        return provider.orders().submit(TckCallContexts.of(Map.of(), Map.of()), req, AdapterState.of(json));
    }

    @Test
    void declaresOnlyPartialShipmentAndNoPorts() {
        assertThat(provider.profile().capabilities()).containsExactly(SupplierCapability.PARTIAL_SHIPMENT);
        assertThat(provider.payment()).isEmpty();
        assertThat(provider.webhooks()).isEmpty();
        assertThat(provider.catalog()).isEmpty();
        assertThat(provider.inventory()).isEmpty();
    }

    @Test
    void firstSubmitWaitsForTheOperator() {
        SubmitOutcome o = submit("{}");
        assertThat(o).isInstanceOf(SubmitOutcome.InProgress.class);
        assertThat(((SubmitOutcome.InProgress) o).retryAfter()).isEqualTo(Duration.ofMinutes(15));
        assertThat(o.state().json()).isEqualTo("{\"stage\":\"WAITING_OPERATOR\"}");
        assertThat(submit(o.state().json())).isInstanceOf(SubmitOutcome.InProgress.class);
    }

    @Test
    void operatorAcceptanceBecomesAcceptedWithTheEnteredTotal() {
        SubmitOutcome o = submit(
                "{\"stage\":\"ACCEPTED_BY_OPERATOR\",\"extOrderId\":\"SUP-77.a_b\",\"actualTotal\":\"5.75\",\"currency\":\"USD\"}");
        assertThat(o).isInstanceOf(SubmitOutcome.Accepted.class);
        SubmitOutcome.Accepted a = (SubmitOutcome.Accepted) o;
        assertThat(a.refs()).extracting(SupplierOrderRef::supplierOrderId).containsExactly("SUP-77.a_b");
        assertThat(a.refs().getFirst().purchaseOrderNo()).isEqualTo("PO123");
        assertThat(a.cost().total()).isEqualTo(Money.usd("5.75"));
        assertThat(a.cost().lines()).isEmpty();
    }

    @Test
    void acceptanceWithoutDetailsUsesDefaults() {
        SubmitOutcome.Accepted a = (SubmitOutcome.Accepted) submit("{\"stage\":\"ACCEPTED_BY_OPERATOR\"}");
        assertThat(a.refs().getFirst().supplierOrderId()).isEqualTo("MAN-PO123");
        assertThat(a.cost().total()).isEqualTo(Money.usd("6.00"));
    }

    @Test
    void operatorRejectionCarriesTheReason() {
        SubmitOutcome.Rejected r =
                (SubmitOutcome.Rejected) submit("{\"stage\":\"REJECTED_BY_OPERATOR\",\"reasonCode\":\"OUT_OF_STOCK\"}");
        assertThat(r.reason().code()).isEqualTo(RejectReasonCode.OUT_OF_STOCK);
        SubmitOutcome.Rejected other =
                (SubmitOutcome.Rejected) submit("{\"stage\":\"REJECTED_BY_OPERATOR\",\"reasonCode\":\"NOPE\"}");
        assertThat(other.reason().code()).isEqualTo(RejectReasonCode.OTHER);
    }

    @Test
    void unknownOrMalformedStateIsAnInvalidRequest() {
        for (String json : List.of("{\"stage\":\"LOST\"}", "{\"stage\":1}", "{\"stage\":\"A\" \"x\":\"b\"}")) {
            SpiException e = catchThrowableOfType(SpiException.class, () -> submit(json));
            assertThat(e).as(json).isNotNull();
            assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(e.reasonCode()).contains(SupplyReasons.ADAPTER_STATE_INVALID);
        }
    }

    @Test
    void queriesOnlyKnowTheReference() {
        var ctx = TckCallContexts.of(Map.of(), Map.of());
        var view = provider.orders().get(ctx, SupplierOrderRef.of("SUP-1", "PO123"));
        assertThat(view.status()).isEqualTo(SupplierOrderStatus.ACCEPTED);
        assertThat(view.shipments()).isEmpty();
        assertThat(view.cost()).isNull();
        assertThat(provider.orders().getBatch(ctx, List.of(SupplierOrderRef.of("SUP-1", "PO123"))))
                .hasSize(1);
        SpiException e =
                catchThrowableOfType(SpiException.class, () -> provider.orders().findByExternalRef(ctx, "PO123"));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.UNSUPPORTED);
    }
}
