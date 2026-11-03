package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.trade.api.PriceCalcApi.DeliveryPreviewView;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 详情页按邮编预计送达（iteration-4 #334）：非实物不需配送、配送限制、无仓、无模板、商家配送按备货天数。 */
class DeliveryPreviewServiceTest {

    OfferInternalApi offers = mock(OfferInternalApi.class);
    StockApi stock = mock(StockApi.class);
    ShippingZoneQueryApi zones = mock(ShippingZoneQueryApi.class);
    FulfillmentApi fulfillment = mock(FulfillmentApi.class);
    OfferSnapshotView offer = mock(OfferSnapshotView.class);
    DeliveryPreviewService service;

    static final StockApi.WarehouseBrief OAK =
            new StockApi.WarehouseBrief(1L, "OAK1", "94621", "CA", "America/Los_Angeles", LocalTime.of(14, 0), 1);

    @BeforeEach
    void setUp() {
        service = new DeliveryPreviewService(
                offers, stock, zones, fulfillment, Clock.fixed(Instant.parse("2026-11-03T10:00:00Z"), ZoneOffset.UTC));
        when(offers.batchGetOfferSnapshot(List.of(7L))).thenReturn(List.of(offer));
        when(offer.offerId()).thenReturn(7L);
        when(offer.sellerId()).thenReturn(1L);
        when(offer.fulfillmentType()).thenReturn(FulfillmentType.PHYSICAL);
        when(offer.deliveryModes()).thenReturn(List.of(DeliveryBy.PLATFORM));
        when(zones.stateOfZip("94105")).thenReturn("CA");
        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(new StockApi.PreviewAllocation(7L, 1L, true)), List.of(OAK), true, false, false));
        when(fulfillment.calculateFreight(any()))
                .thenReturn(List.of(new FulfillmentApi.FreightQuote("dp", 1L, true, Money.usd("5.99"), null)));
        when(fulfillment.estimateDelivery(any()))
                .thenReturn(new FulfillmentApi.DeliveryEstimate(
                        LocalDate.of(2026, 11, 4), LocalDate.of(2026, 11, 6), LocalDate.of(2026, 11, 8), true));
    }

    @Test
    void physicalOfferGetsAWindowFromThePreviewedWarehouse() {
        DeliveryPreviewView v = service.preview(7L, "94105", Quantity.ONE);
        assertThat(v.shippable()).isTrue();
        assertThat(v.deliverable()).isTrue();
        assertThat(v.earliest()).isEqualTo(LocalDate.of(2026, 11, 6));
        assertThat(v.latest()).isEqualTo(LocalDate.of(2026, 11, 8));
        assertThat(v.beforeCutoff()).isTrue();
    }

    @Test
    void virtualOfferNeedsNoShipping() {
        when(offer.fulfillmentType()).thenReturn(FulfillmentType.VOUCHER);
        DeliveryPreviewView v = service.preview(7L, "94105", Quantity.ONE);
        assertThat(v.shippable()).isFalse();
        verify(stock, never()).previewSourcing(any());
    }

    @Test
    void blockedStateMilitaryNoWarehouseAndNoTemplateAreUndeliverable() {
        when(offer.shipRestriction()).thenReturn(new ShipRestriction(Set.of("CA"), false, false, null));
        DeliveryPreviewView restricted = service.preview(7L, "94105", Quantity.ONE);
        assertThat(restricted.deliverable()).isFalse();
        assertThat(restricted.reasonCode()).isEqualTo("SHIP_RESTRICTED");
        assertThat(restricted.reason()).isEqualTo("This item can't be shipped to this address.");

        when(offer.shipRestriction()).thenReturn(null);
        when(zones.stateOfZip("09001")).thenReturn("AE");
        assertThat(service.preview(7L, "09001", Quantity.ONE).reasonKey())
                .isEqualTo("price.warning.SHIP_RESTRICTED.military");

        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(new StockApi.PreviewAllocation(7L, null, false)), List.of(), false, false, false));
        DeliveryPreviewView noStock = service.preview(7L, "94105", Quantity.ONE);
        assertThat(noStock.reasonCode()).isEqualTo("UNDELIVERABLE");

        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(new StockApi.PreviewAllocation(7L, 1L, true)), List.of(OAK), true, false, false));
        when(fulfillment.calculateFreight(any()))
                .thenReturn(List.of(FulfillmentApi.FreightQuote.undeliverable(
                        "dp",
                        1L,
                        FulfillmentApi.UndeliverableReason.REGION_RESTRICTED,
                        FulfillmentApi.UndeliverableReason.REGION_RESTRICTED.text("CA"))));
        DeliveryPreviewView region = service.preview(7L, "94105", Quantity.ONE);
        assertThat(region.deliverable()).isFalse();
        assertThat(region.reasonKey()).isEqualTo("price.warning.UNDELIVERABLE.region");
        assertThat(region.reasonArgs()).containsExactly("CA");
    }

    @Test
    void sellerDeliveryUsesTheOfferHandlingDays() {
        when(offer.deliveryModes()).thenReturn(List.of(DeliveryBy.SELLER));
        when(offer.handlingDays()).thenReturn(4);
        service.preview(7L, "94105", Quantity.of(2));
        ArgumentCaptor<FulfillmentApi.EstimateDeliveryQuery> q =
                ArgumentCaptor.forClass(FulfillmentApi.EstimateDeliveryQuery.class);
        verify(fulfillment).estimateDelivery(q.capture());
        assertThat(q.getValue().warehouses().getFirst().handlingDays()).isEqualTo(4);
        assertThat(q.getValue().serviceLevel()).isEqualTo("STANDARD");
    }
}
