package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.PriceCalcApi.ShippingPreviewLine;
import com.yuanyuan.trade.api.PriceCalcApi.ShippingPreviewView;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 详情页与购物车按收货省份试算运费与送达（cn-#99）：同卖家合并计费、多卖家相加、不可配送给原因、非实物不计。 */
class ShippingPreviewServiceTest {

    static final String ZHEJIANG = "330000";
    static final StockApi.WarehouseBrief HANGZHOU =
            new StockApi.WarehouseBrief(1L, "HZ1", "310000", "浙江省", "Asia/Shanghai", LocalTime.of(16, 0), 1);

    final OfferInternalApi offers = mock(OfferInternalApi.class);
    final StockApi stock = mock(StockApi.class);
    final FulfillmentApi fulfillment = mock(FulfillmentApi.class);
    final ShippingPreviewService service = new ShippingPreviewService(
            offers, stock, fulfillment, Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC));

    static OfferSnapshotView offer(long id, long seller, FulfillmentType type) {
        OfferSnapshotView o = mock(OfferSnapshotView.class);
        when(o.offerId()).thenReturn(id);
        when(o.sellerId()).thenReturn(seller);
        when(o.fulfillmentType()).thenReturn(type);
        when(o.deliveryModes()).thenReturn(List.of(DeliveryBy.PLATFORM));
        return o;
    }

    static ShippingPreviewLine line(long offerId, int quantity) {
        return new ShippingPreviewLine(offerId, Quantity.of(quantity));
    }

    @BeforeEach
    void setUp() {
        OfferSnapshotView cup = offer(7L, 1L, FulfillmentType.PHYSICAL);
        OfferSnapshotView towel = offer(8L, 1L, FulfillmentType.PHYSICAL);
        OfferSnapshotView lamp = offer(9L, 2L, FulfillmentType.PHYSICAL);
        OfferSnapshotView voucher = offer(10L, 1L, FulfillmentType.VOUCHER);
        when(offers.batchGetOfferSnapshot(any())).thenReturn(List.of(cup, towel, lamp, voucher));
        when(stock.previewSourcing(any())).thenAnswer(call -> {
            StockApi.PreviewSourcingQuery q = call.getArgument(0);
            return new StockApi.PreviewSourcingResult(
                    q.lines().stream()
                            .map(l -> new StockApi.PreviewAllocation(l.offerId(), 1L, true))
                            .toList(),
                    List.of(HANGZHOU),
                    true,
                    false,
                    false);
        });
        when(fulfillment.calculateFreight(any())).thenAnswer(call -> {
            List<FulfillmentApi.FreightQuery> queries = call.getArgument(0);
            return queries.stream()
                    .map(q ->
                            new FulfillmentApi.FreightQuote(q.queryKey(), q.sellerId(), true, Money.usd("8.00"), null))
                    .toList();
        });
        when(fulfillment.estimateDelivery(any()))
                .thenReturn(new FulfillmentApi.DeliveryEstimate(
                        LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 26), true));
    }

    @Test
    void oneSellersItemsShareOneFreightCharge() {
        ShippingPreviewView v = service.preview(List.of(line(7L, 2), line(8L, 1), line(10L, 1)), ZHEJIANG);
        assertThat(v.deliverable()).isTrue();
        assertThat(v.freight()).isEqualTo(Money.usd("8.00"));
        assertThat(v.earliest()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(v.latest()).isEqualTo(LocalDate.of(2026, 12, 26));
        assertThat(v.beforeCutoff()).isTrue();

        ArgumentCaptor<List<FulfillmentApi.FreightQuery>> freight = ArgumentCaptor.captor();
        verify(fulfillment).calculateFreight(freight.capture());
        assertThat(freight.getValue()).singleElement().satisfies(q -> {
            assertThat(q.shipToRegionCode()).isEqualTo(ZHEJIANG);
            assertThat(q.lines())
                    .extracting(FulfillmentApi.FreightLine::offerId)
                    .containsExactly(7L, 8L);
        });
        ArgumentCaptor<FulfillmentApi.EstimateDeliveryQuery> eta = ArgumentCaptor.captor();
        verify(fulfillment).estimateDelivery(eta.capture());
        assertThat(eta.getValue().shipToRegionCode()).isEqualTo(ZHEJIANG);
        assertThat(eta.getValue().warehouses()).hasSize(2);
    }

    @Test
    void eachSellerIsChargedSeparately() {
        assertThat(service.preview(List.of(line(7L, 1), line(9L, 1)), ZHEJIANG).freight())
                .isEqualTo(Money.usd("16.00"));
    }

    @Test
    void sellerDeliveryUsesTheOffersOwnHandlingDays() {
        OfferSnapshotView own = offer(11L, 2L, FulfillmentType.PHYSICAL);
        when(own.deliveryModes()).thenReturn(List.of(DeliveryBy.SELLER));
        when(own.handlingDays()).thenReturn(3);
        when(offers.batchGetOfferSnapshot(any())).thenReturn(List.of(own));
        service.preview(List.of(line(11L, 1)), ZHEJIANG);
        ArgumentCaptor<FulfillmentApi.EstimateDeliveryQuery> eta = ArgumentCaptor.captor();
        verify(fulfillment).estimateDelivery(eta.capture());
        assertThat(eta.getValue().warehouses())
                .singleElement()
                .satisfies(w -> assertThat(w.handlingDays()).isEqualTo(3));
    }

    @Test
    void virtualItemsNeedNoShipping() {
        ShippingPreviewView v = service.preview(List.of(line(10L, 1)), ZHEJIANG);
        assertThat(v.shippable()).isFalse();
        assertThat(v.freight()).isNull();
        verify(stock, never()).previewSourcing(any());
    }

    @Test
    void unavailableOfferNoWarehouseAndRestrictedRegionGiveAReason() {
        ShippingPreviewView gone = service.preview(List.of(line(99L, 1)), ZHEJIANG);
        assertThat(gone.deliverable()).isFalse();
        assertThat(gone.reasonCode()).isEqualTo("OFFER_UNAVAILABLE");

        // setUp 用 thenAnswer 打桩，改桩用 doReturn，不触发原应答
        doReturn(List.of(FulfillmentApi.FreightQuote.undeliverable(
                        "1:PLATFORM",
                        1L,
                        FulfillmentApi.UndeliverableReason.REGION_RESTRICTED,
                        FulfillmentApi.UndeliverableReason.REGION_RESTRICTED.text(null))))
                .when(fulfillment)
                .calculateFreight(any());
        ShippingPreviewView restricted = service.preview(List.of(line(7L, 1)), "540000");
        assertThat(restricted.deliverable()).isFalse();
        assertThat(restricted.freight()).isNull();
        assertThat(restricted.reasonCode()).isEqualTo("UNDELIVERABLE");

        doReturn(new StockApi.PreviewSourcingResult(
                        List.of(new StockApi.PreviewAllocation(7L, null, false)), List.of(), false, false, false))
                .when(stock)
                .previewSourcing(any());
        assertThat(service.preview(List.of(line(7L, 1)), ZHEJIANG).reasonKey())
                .isEqualTo("price.warning.UNDELIVERABLE");
    }
}
