package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.trade.domain.SplitPlanner;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * 赠品归组（iteration-4 #280）：主商品仓没有赠品、库存把赠品另选仓时，计价就把赠品单独成组（与提交时 sourceAndLock 的实际分配一致），
 * 不再一律并入主商品分组；同仓时仍并入主商品分组；预演仓按行记录。
 */
class GiftStepTest {

    static final StockApi.WarehouseBrief OAK =
            new StockApi.WarehouseBrief(1L, "OAK1", "94621", "CA", "America/Los_Angeles", LocalTime.of(14, 0), 1);
    static final StockApi.WarehouseBrief NJ =
            new StockApi.WarehouseBrief(2L, "EWR1", "07114", "NJ", "America/New_York", LocalTime.of(14, 0), 1);

    final StockApi stock = mock(StockApi.class);
    final FulfillmentApi fulfillment = mock(FulfillmentApi.class);
    final OfferInternalApi offers = mock(OfferInternalApi.class);
    final SysConfig config = key -> Optional.empty();
    final GiftStep step = new GiftStep(offers, stock, fulfillment, config);

    static PriceLine goods(String key, long offerId) {
        return new PriceLine(
                key,
                1L,
                offerId + 1000,
                offerId,
                null,
                ItemType.GOODS,
                null,
                null,
                null,
                null,
                Quantity.ONE,
                FulfillmentType.PHYSICAL,
                null,
                null,
                null,
                Money.usd("20.00"),
                Money.usd("20.00"),
                "LIST",
                1);
    }

    TradePriceContext context() {
        TradePriceContext ctx = new TradePriceContext(
                PricingMode.CONFIRM,
                1L,
                new ShipToAddress("1 Main St", null, "San Francisco", "CA", "94105", "US"),
                Money.USD,
                Instant.EPOCH,
                List.of(goods("L1", 10L)),
                null);
        // SPLIT（20）的结果：主商品在奥克兰仓
        ctx.facts().warehouses.put(OAK.id(), OAK);
        ctx.facts().previewWarehouse.put("L1", OAK.id());
        SplitGroup main = SplitPlanner.split(SplitStep.splitLines(ctx, ctx.facts()), java.util.Map.of(), 10)
                .getFirst();
        ctx.setGroups(List.of(main));
        ctx.setPromotionQuote(new PromotionQuote(
                List.of(),
                List.of(),
                List.of(new PromotionQuote.GiftLine(
                        "gift:9:20", 9L, 20L, Quantity.ONE, Money.usd("5.00"), List.of("L1"), "PLATFORM")),
                Money.zero(),
                "q",
                "v"));
        when(offers.batchGetOfferSnapshot(any())).thenReturn(List.of());
        return ctx;
    }

    /** 到店自提（cn-#144）：赠品只在门店发货点预演，与主商品同组，分组仍是自提。 */
    @Test
    void giftIsPickedUpFromTheStoreWarehouse() {
        TradePriceContext ctx = context();
        ctx.facts().pickup = new com.yuanyuan.trade.domain.TradePricingFacts.Pickup(
                new com.yuanyuan.fulfillment.api.PickupApi.PickupStore(
                        7L,
                        "Store",
                        "1 Main St",
                        "Oakland",
                        "CA",
                        null,
                        null,
                        "94601",
                        null,
                        java.util.Map.of(),
                        java.util.Map.of(),
                        List.of(),
                        OAK.id(),
                        Instant.EPOCH,
                        true,
                        Money.usd("500.00"),
                        null,
                        null,
                        null),
                true,
                null,
                List.of());
        ctx.setGroups(SplitPlanner.split(SplitStep.splitLines(ctx, ctx.facts()), java.util.Map.of(), 10));
        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(
                                new StockApi.PreviewAllocation(10L, OAK.id(), true),
                                new StockApi.PreviewAllocation(20L, OAK.id(), true)),
                        List.of(OAK),
                        true,
                        true,
                        false));

        step.apply(ctx);

        org.mockito.ArgumentCaptor<StockApi.PreviewSourcingQuery> q =
                org.mockito.ArgumentCaptor.forClass(StockApi.PreviewSourcingQuery.class);
        org.mockito.Mockito.verify(stock).previewSourcing(q.capture());
        assertThat(q.getValue().fixedWarehouseId()).isEqualTo(OAK.id());
        assertThat(ctx.groups()).singleElement().satisfies(g -> {
            assertThat(g.shippingMethod()).isEqualTo(SplitPlanner.PICKUP);
            assertThat(g.lineKeys()).hasSize(2);
        });
    }

    @Test
    void giftInAnotherWarehouseGetsItsOwnGroup() {
        TradePriceContext ctx = context();
        String mainKey = ctx.groups().getFirst().groupKey();
        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(
                                new StockApi.PreviewAllocation(10L, OAK.id(), true),
                                new StockApi.PreviewAllocation(20L, NJ.id(), true)),
                        List.of(OAK, NJ),
                        true,
                        true,
                        false));

        step.apply(ctx);

        // 预演请求与 sourceAndLock 同形：商品行在前，赠品行带主商品 offer
        ArgumentCaptor<StockApi.PreviewSourcingQuery> q = ArgumentCaptor.forClass(StockApi.PreviewSourcingQuery.class);
        Mockito.verify(stock).previewSourcing(q.capture());
        assertThat(q.getValue().lines())
                .containsExactly(
                        new StockApi.PreviewLine(10L, Quantity.ONE, null),
                        new StockApi.PreviewLine(20L, Quantity.ONE, 10L));
        assertThat(ctx.groups()).hasSize(2);
        assertThat(ctx.groups().getFirst().groupKey()).isEqualTo(mainKey);
        assertThat(ctx.groups().getFirst().lineKeys()).containsExactly("L1");
        SplitGroup gift = ctx.groups().get(1);
        assertThat(gift.lineKeys()).containsExactly("gift:9:20");
        assertThat(gift.warehouseId()).isEqualTo(NJ.id());
        assertThat(gift.deliveryBy()).isEqualTo(DeliveryBy.PLATFORM);
        assertThat(gift.shippingMethod()).isEqualTo(SplitPlanner.STANDARD);
        assertThat(ctx.facts().shippingOptions.get(gift.groupKey())).containsExactly(SplitPlanner.STANDARD);
        assertThat(ctx.facts().previewWarehouse).containsEntry("gift:9:20", NJ.id());
        assertThat(ctx.facts().previewWarehouse).containsEntry("L1", OAK.id());
    }

    @Test
    void giftInTheMainWarehouseFollowsMainGroup() {
        TradePriceContext ctx = context();
        String mainKey = ctx.groups().getFirst().groupKey();
        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(
                                new StockApi.PreviewAllocation(10L, OAK.id(), true),
                                new StockApi.PreviewAllocation(20L, OAK.id(), true)),
                        List.of(OAK),
                        true,
                        false,
                        false));

        step.apply(ctx);

        assertThat(ctx.groups()).hasSize(1);
        assertThat(ctx.groups().getFirst().groupKey()).isEqualTo(mainKey);
        assertThat(ctx.groups().getFirst().lineKeys()).containsExactly("L1", "gift:9:20");
    }

    @Test
    void undeliverableGiftStaysWithMainGroup() {
        TradePriceContext ctx = context();
        when(stock.previewSourcing(any()))
                .thenReturn(new StockApi.PreviewSourcingResult(
                        List.of(
                                new StockApi.PreviewAllocation(10L, OAK.id(), true),
                                new StockApi.PreviewAllocation(20L, null, false)),
                        List.of(OAK),
                        false,
                        false,
                        false));

        step.apply(ctx);

        // 赠品无仓（提交时按“送完即止”放弃）：不建无仓分组，跟随主商品
        assertThat(ctx.groups()).hasSize(1);
        assertThat(ctx.groups().getFirst().lineKeys()).containsExactly("L1", "gift:9:20");
    }

    @Test
    void cartModeOnlyAddsTheGiftLine() {
        TradePriceContext ctx = new TradePriceContext(
                PricingMode.CART, 1L, null, Money.USD, Instant.EPOCH, List.of(goods("L1", 10L)), null);
        ctx.setPromotionQuote(new PromotionQuote(
                List.of(),
                List.of(),
                List.of(new PromotionQuote.GiftLine(
                        "gift:9:20", 9L, 20L, Quantity.ONE, Money.usd("5.00"), List.of("L1"), "PLATFORM")),
                Money.zero(),
                "q",
                "v"));
        when(offers.batchGetOfferSnapshot(any())).thenReturn(List.of());

        step.apply(ctx);

        assertThat(ctx.line("gift:9:20")).isPresent();
        assertThat(ctx.groups()).isEmpty();
        Mockito.verifyNoInteractions(stock);
    }

    @Test
    void sameOfferOnTwoLinesKeepsItsOwnPreviewWarehouse() {
        TradePriceContext ctx = new TradePriceContext(
                PricingMode.CONFIRM,
                1L,
                null,
                Money.USD,
                Instant.EPOCH,
                List.of(goods("L1", 10L), goods("L2", 10L)),
                null);
        SplitStep.recordPreview(
                ctx.facts(),
                List.copyOf(ctx.lines()),
                new StockApi.PreviewSourcingResult(
                        List.of(
                                new StockApi.PreviewAllocation(10L, OAK.id(), true),
                                new StockApi.PreviewAllocation(10L, NJ.id(), true)),
                        List.of(OAK, NJ),
                        true,
                        true,
                        false));
        // 按行记录：同一 offer 的两行分到不同仓时各自保留（原先按 offerId 记录，后一行覆盖前一行）
        assertThat(ctx.facts().previewWarehouse).containsEntry("L1", OAK.id()).containsEntry("L2", NJ.id());
    }
}
