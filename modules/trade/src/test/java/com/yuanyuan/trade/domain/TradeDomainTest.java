package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.CountDimension;
import com.yuanyuan.trade.api.LimitScope;
import com.yuanyuan.trade.api.LimitWindow;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TradeDomainTest {

    // ---------------------------------------------------------------- 拆单

    static SplitPlanner.SplitLine line(
            String key, ItemType type, String parent, long seller, FulfillmentType ft, DeliveryBy by, Long wh) {
        return new SplitPlanner.SplitLine(
                key, type, parent, seller, ft, by, wh, wh == null ? null : "9462" + wh, wh == null ? null : "CA");
    }

    @Test
    void splitBySellerFulfillmentDeliveryAndWarehouse() {
        List<SplitGroup> groups = SplitPlanner.split(
                List.of(
                        line("a", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 1L),
                        line("b", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 2L),
                        line("c", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 1L),
                        line("v", ItemType.GOODS, null, 1, FulfillmentType.VOUCHER, null, null),
                        line("svc", ItemType.SERVICE, "a", 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, null),
                        line("gift-same", ItemType.GIFT, "a", 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 1L),
                        line("gift-other", ItemType.GIFT, "c", 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 3L)),
                Map.of(),
                10);
        assertThat(groups).hasSize(4);
        SplitGroup wh1 = groups.stream()
                .filter(g -> g.lineKeys().contains("a"))
                .findFirst()
                .orElseThrow();
        assertThat(wh1.lineKeys()).containsExactly("a", "c", "svc", "gift-same");
        assertThat(wh1.shippingMethod()).isEqualTo("STANDARD");
        assertThat(wh1.shipFromZip()).isEqualTo("94621");
        SplitGroup voucher = groups.stream()
                .filter(g -> g.lineKeys().contains("v"))
                .findFirst()
                .orElseThrow();
        assertThat(voucher.shippingMethod()).isNull();
        assertThat(voucher.warehouseId()).isNull();
        assertThat(groups.stream()
                        .filter(g -> g.lineKeys().equals(List.of("gift-other")))
                        .count())
                .isEqualTo(1);

        // 同输入的分组键稳定；选择的配送方式按分组键生效，非法值恢复标准
        List<SplitGroup> again = SplitPlanner.split(
                List.of(line("a", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 1L)),
                Map.of(wh1.groupKey(), "EXPEDITED"),
                10);
        assertThat(again.getFirst().groupKey()).isEqualTo(wh1.groupKey());
        assertThat(again.getFirst().shippingMethod()).isEqualTo("EXPEDITED");
        assertThat(SplitPlanner.split(
                                List.of(line(
                                        "a",
                                        ItemType.GOODS,
                                        null,
                                        1,
                                        FulfillmentType.PHYSICAL,
                                        DeliveryBy.PLATFORM,
                                        1L)),
                                Map.of(wh1.groupKey(), "OVERNIGHT"),
                                10)
                        .getFirst()
                        .shippingMethod())
                .isEqualTo("STANDARD");
    }

    @Test
    void chinaSiteOffersStandardShippingOnly() {
        assertThat(SplitPlanner.physicalMethods(true)).containsExactly("STANDARD");
        assertThat(SplitPlanner.physicalMethods(false)).containsExactly("STANDARD", "EXPEDITED");
    }

    @Test
    void splitRejectsTooManyGroups() {
        assertThatThrownBy(() -> SplitPlanner.split(
                        List.of(
                                line("a", ItemType.GOODS, null, 1, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 1L),
                                line("b", ItemType.GOODS, null, 2, FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM, 1L)),
                        Map.of(),
                        1))
                .isInstanceOf(SplitPlanner.SplitInvariantException.class);
    }

    // ---------------------------------------------------------------- 单号与行键

    @Test
    void keysAreStable() {
        assertThat(TradeKeys.serviceKey(List.of())).isEmpty();
        assertThat(TradeKeys.serviceKey(List.of(3L, 1L)))
                .isEqualTo(TradeKeys.serviceKey(List.of(1L, 3L)))
                .hasSize(16);
        assertThat(TradeKeys.attrKey(Map.of())).isEmpty();
        assertThat(TradeKeys.attrKey(Map.of("b", "2", "a", "1"))).hasSize(16);
        assertThat(TradeKeys.guestLineKey(7, null, "", "")).isEqualTo("7-0--");
        assertThat(TradeKeys.buyNowLineKey(7, 2L, "s", "a")).isEqualTo("bn-7-2-s-a");
    }

    /** 单号 13 个字符，随机段补零；数字段 12 位，不会被个人信息掩码当成卡号或电话。 */
    @Test
    void orderNumbersAreShortAndSurvivePiiMasking() {
        LocalDate day = LocalDate.of(2026, 12, 26);
        assertThat(TradeKeys.orderNo(day, 483_915)).isEqualTo("S261226483915");
        assertThat(TradeKeys.parentOrderNo(day, 7)).isEqualTo("P261226000007");
        assertThat(PiiMasker.scrub("order S261226483915 paid")).isEqualTo("order S261226483915 paid");
        assertThatThrownBy(() -> TradeKeys.orderNo(day, TradeKeys.ORDER_NO_RANDOM_BOUND))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- 限购规则

    @Test
    void limitWindowsAndCoverage() {
        Instant at = Instant.parse("2026-11-03T06:00:00Z"); // 洛杉矶 11-02
        LimitRule day = rule(LimitScope.OFFER, 7001, LimitWindow.DAY, null, null);
        assertThat(day.windowKey(at)).isEqualTo("2026-11-02");
        assertThat(rule(LimitScope.GLOBAL, 0, LimitWindow.WEEK, null, null).windowKey(at))
                .isEqualTo("2026-W45");
        assertThat(rule(LimitScope.GLOBAL, 0, LimitWindow.MONTH, null, null).windowKey(at))
                .isEqualTo("2026-11");
        assertThat(rule(LimitScope.GLOBAL, 0, LimitWindow.ACTIVITY, null, null).windowKey(at))
                .isEqualTo("ACT-9");
        assertThat(rule(LimitScope.GLOBAL, 0, LimitWindow.LIFETIME, null, null).windowKey(at))
                .isEqualTo("ALL");
        assertThat(rule(LimitScope.GLOBAL, 0, null, null, null).windowKey(at)).isEqualTo("ALL");

        assertThat(day.covers(1, 7001, 1, 1)).isTrue();
        assertThat(day.covers(1, 7002, 1, 1)).isFalse();
        assertThat(day.covers(2, 7001, 1, 1)).isFalse();
        assertThat(rule(LimitScope.GLOBAL, 0, null, null, null).covers(2, 1, 1, 1))
                .isTrue();
        assertThat(rule(LimitScope.PRODUCT, 5, null, null, null).covers(1, 1, 5, 1))
                .isTrue();
        assertThat(rule(LimitScope.CATEGORY, 9, null, null, null).covers(1, 1, 5, 9))
                .isTrue();

        LimitRule activity = rule(LimitScope.OFFER, 1, LimitWindow.ACTIVITY, at, at.plusSeconds(60));
        assertThat(activity.activeAt(at)).isTrue();
        assertThat(activity.activeAt(at.minusSeconds(1))).isFalse();
        assertThat(activity.activeAt(at.plusSeconds(60))).isFalse();
        assertThat(day.counts()).isTrue();
    }

    static LimitRule rule(LimitScope scope, long scopeId, LimitWindow window, Instant start, Instant end) {
        return new LimitRule(
                9,
                1,
                scope,
                scopeId,
                Quantity.of(10),
                Quantity.of(2),
                window,
                EnumSet.allOf(CountDimension.class),
                false,
                false,
                start,
                end,
                0);
    }

    // ---------------------------------------------------------------- 可执行操作

    @Test
    void actionPolicyPayCancelAndLogistics() {
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy();
        Instant deadline = Instant.parse("2026-11-01T10:15:00Z");
        var waitPay = DefaultOrderActionPolicy.context(FulfillmentType.PHYSICAL, OrderStatus.WAIT_PAY, deadline);
        assertThat(policy.compute(waitPay, Viewer.BUYER, deadline.minusSeconds(60)))
                .extracting(ActionView::code, ActionView::enabled)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("CANCEL", true),
                        org.assertj.core.groups.Tuple.tuple("PAY", true));
        ActionView expired = policy.evaluate(OrderActionCodes.PAY, waitPay, Viewer.BUYER, deadline.plusSeconds(1));
        assertThat(expired.enabled()).isFalse();
        assertThat(expired.deadline()).isEqualTo(deadline);
        assertThat(policy.evaluate(OrderActionCodes.CANCEL, waitPay, Viewer.BUYER, deadline.plusSeconds(1))
                        .enabled())
                .isTrue();
        assertThat(policy.evaluate(OrderActionCodes.PAY, waitPay, Viewer.OPS, deadline)
                        .enabled())
                .isFalse();

        var shipped = DefaultOrderActionPolicy.context(FulfillmentType.PHYSICAL, OrderStatus.SHIPPED, deadline);
        assertThat(policy.evaluate(OrderActionCodes.VIEW_LOGISTICS, shipped, Viewer.BUYER, deadline)
                        .reason())
                .isEqualTo("Tracking isn't available yet.");
        // 已关闭：可删除（iteration-5 #1057）、可再次购买；未付款的没有收据（iteration-4 #335）
        assertThat(policy.compute(
                        DefaultOrderActionPolicy.context(FulfillmentType.PHYSICAL, OrderStatus.CLOSED, deadline),
                        Viewer.BUYER,
                        deadline))
                .extracting(ActionView::code, ActionView::enabled)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(OrderActionCodes.DELETE, true),
                        org.assertj.core.groups.Tuple.tuple(OrderActionCodes.DOWNLOAD_RECEIPT, false),
                        org.assertj.core.groups.Tuple.tuple(OrderActionCodes.REBUY, true));
        var paidFacts = new DefaultOrderActionPolicy.OrderFacts(
                FulfillmentType.PHYSICAL, OrderStatus.COMPLETED, deadline, 0, 1, true, null, false, false, false, true);
        assertThat(policy.evaluate(
                                OrderActionCodes.DOWNLOAD_RECEIPT,
                                DefaultOrderActionPolicy.context(paidFacts),
                                Viewer.BUYER,
                                deadline)
                        .enabled())
                .isTrue();
        assertThatThrownBy(() -> policy.check(
                        OrderActionCodes.CANCEL,
                        DefaultOrderActionPolicy.context(FulfillmentType.PHYSICAL, OrderStatus.WAIT_SHIP, deadline),
                        Viewer.BUYER,
                        deadline))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "TRADE_ACTION_NOT_ALLOWED");
        policy.check(OrderActionCodes.CANCEL, waitPay, Viewer.BUYER, deadline);
    }

    @Test
    void builtinFlowTexts() {
        assertThat(BuiltinFlow.orderFlowType(FulfillmentType.PHYSICAL, DeliveryBy.SELLER))
                .isEqualTo("PHYSICAL_SELLER");
        assertThat(BuiltinFlow.orderFlowType(FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM))
                .isEqualTo("PHYSICAL_PLATFORM");
        assertThat(BuiltinFlow.orderFlowType(FulfillmentType.VOUCHER, null)).isEqualTo("VOUCHER");
        assertThat(BuiltinFlow.orderFlowType(null, null)).isEqualTo("PHYSICAL_PLATFORM");
        for (OrderStatus s : OrderStatus.values()) {
            assertThat(BuiltinFlow.buyerStatusText(s)).isNotBlank();
            assertThat(BuiltinFlow.opsStatusText(s)).isNotBlank();
            assertThat(BuiltinFlow.stageOf(s)).isEqualTo(s.name());
        }
    }

    @Test
    void virtualFlowsShowCodesInsteadOfLogistics() {
        assertThat(BuiltinFlow.buyerStatusText(OrderStatus.SHIPPED, FulfillmentType.VOUCHER))
                .isEqualTo("Ready to use");
        assertThat(BuiltinFlow.buyerStatusText(OrderStatus.SHIPPED, FulfillmentType.CREDENTIAL))
                .isEqualTo("Code issued");
        assertThat(BuiltinFlow.buyerStatusText(OrderStatus.COMPLETED, FulfillmentType.VOUCHER))
                .isEqualTo("Completed");
        assertThat(BuiltinFlow.buyerStatusText(OrderStatus.SHIPPED, FulfillmentType.PHYSICAL))
                .isEqualTo("Shipped");
        var shipped = BuiltinFlow.stageActions(OrderStatus.SHIPPED, FulfillmentType.VOUCHER);
        assertThat(shipped.get(Viewer.BUYER))
                .contains(OrderActionCodes.VIEW_CODE)
                .doesNotContain(OrderActionCodes.VIEW_LOGISTICS);
        assertThat(BuiltinFlow.stageActions(OrderStatus.WAIT_SHIP, FulfillmentType.CREDENTIAL)
                        .get(Viewer.BUYER))
                .doesNotContain(OrderActionCodes.MODIFY_ADDRESS)
                .contains(OrderActionCodes.CANCEL_AFTER_PAY);
        assertThat(BuiltinFlow.stageActions(OrderStatus.COMPLETED, FulfillmentType.VOUCHER)
                        .get(Viewer.BUYER))
                .contains(OrderActionCodes.VIEW_CODE);
        assertThat(BuiltinFlow.stageActions(OrderStatus.SHIPPED, FulfillmentType.PHYSICAL))
                .isEqualTo(BuiltinFlow.stageActions(OrderStatus.SHIPPED));
    }

    @Test
    void warningsBlockingTable() {
        assertThat(PriceWarnings.isBlocking(PriceWarnings.LIMIT_EXCEEDED)).isTrue();
        assertThat(PriceWarnings.isBlocking(PriceWarnings.GIFT_UNAVAILABLE)).isFalse();
        assertThat(PriceWarnings.isBlocking(PriceWarnings.OUT_OF_STOCK)).isFalse();
        assertThat(PriceWarnings.firstBlocking(List.of(
                        PriceWarnings.of(PriceWarnings.TAX_ESTIMATED, null),
                        PriceWarnings.of(PriceWarnings.SHIP_RESTRICTED, "l"))))
                .get()
                .extracting("code")
                .isEqualTo("SHIP_RESTRICTED");
    }

    // ---------------------------------------------------------------- 计价上下文

    @Test
    void priceContextAssemblesFromDetails() {
        PriceLine l = new PriceLine(
                "L1",
                1,
                2,
                3,
                null,
                ItemType.GOODS,
                null,
                null,
                "IN_STOCK",
                null,
                Quantity.of(2),
                FulfillmentType.PHYSICAL,
                "P",
                null,
                null,
                Money.usd("10.00"),
                Money.usd("12.00"),
                "LIST",
                1);
        TradePriceContext ctx =
                new TradePriceContext(PricingMode.CONFIRM, 1L, null, Money.USD, Instant.EPOCH, List.of(l), null);
        assertThat(ctx.input()).isNotNull();
        ctx.setGroups(List.of(new SplitGroup(
                "G1", 1, FulfillmentType.PHYSICAL, 1L, "94621", "CA", DeliveryBy.PLATFORM, "STANDARD", List.of("L1"))));
        ctx.setGroupFreight("G1", Money.usd("5.99"));
        ctx.addDetail(
                new AmountDetail("L1", null, AmountComponent.ITEM_PRICE, Money.usd("20.00"), null, null, "", null));
        ctx.addDetail(new AmountDetail("L1", null, AmountComponent.TAX, Money.usd("1.45"), null, null, "", null));
        ctx.addDetail(new AmountDetail(null, "G1", AmountComponent.FREIGHT, Money.usd("5.99"), null, null, "", null));
        ctx.warn(PriceWarnings.of(PriceWarnings.TAX_ESTIMATED, null));
        ctx.warn(PriceWarnings.literal(PriceWarnings.TAX_ESTIMATED, null, "dup"));
        PriceResult r = ctx.toResult();
        assertThat(r.totals().pay()).isEqualTo(Money.usd("27.44"));
        assertThat(r.warnings()).hasSize(1);
        assertThat(ctx.groupOf("L1")).isPresent();
        assertThat(ctx.groupFreights()).containsKey("G1");
        ctx.removeLine("L1");
        assertThat(ctx.lines()).isEmpty();
        assertThatThrownBy(() -> ctx.replaceLine(l)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TradePriceContext.trade(null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void checkoutSessionInputIsImmutable() {
        CheckoutSession.LineInput li =
                new CheckoutSession.LineInput("L1", 7, null, Quantity.ONE, List.of(), Map.of(), 101L);
        CheckoutSession.Input in = new CheckoutSession.Input(
                List.of(li), 1L, Map.of(), com.yuanyuan.trade.api.CouponMode.AUTO, List.of(), Map.of(), Map.of());
        CheckoutSession.Input next = in.withShipping("G1", "EXPEDITED")
                .withAddress(2L)
                .withPromoCodes(List.of("A"))
                .withLines(List.of(li.withQuantity(Quantity.of(3)).withOffer(8)));
        assertThat(in.shippingByGroup()).isEmpty();
        assertThat(next.shippingByGroup()).containsEntry("G1", "EXPEDITED");
        assertThat(next.line("L1"))
                .get()
                .extracting(CheckoutSession.LineInput::offerId)
                .isEqualTo(8L);
        assertThat(next.mutableLines()).hasSize(1);
        CheckoutSession s = new CheckoutSession(
                "sid",
                1,
                com.yuanyuan.trade.api.CheckoutSource.BUY_NOW,
                null,
                1,
                in,
                null,
                null,
                Instant.EPOCH,
                Instant.EPOCH);
        assertThat(s.withInput(next, 2).version()).isEqualTo(2);
        assertThat(s.withToken("t", Instant.EPOCH).currentToken()).isEqualTo("t");
    }
}
