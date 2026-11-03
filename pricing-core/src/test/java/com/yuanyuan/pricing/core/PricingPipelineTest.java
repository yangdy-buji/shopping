package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * 用内存步骤跑完整流水线（交易的取价、拆单、营销、运费、税步骤由本测试模拟）：多仓多子单、免税州、降级税与混合、REGULATORY_FEE、尾差分摊、
 * 赠品、券、运费优惠、DISPLAY 截断、SUBMIT 阻断与快照比对。
 */
class PricingPipelineTest {

    static final Instant AT = Instant.parse("2026-11-20T18:00:00Z");
    static final ShipToAddress DENVER = new ShipToAddress("1 Main St", null, "Denver", "CO", "80202", "US");
    static final ShipToAddress PORTLAND = new ShipToAddress("2 Oak Ave", "Apt 3", "Portland", "OR", "97201", "US");

    /** 内存价格表（offerId → 单价）。 */
    final Map<Long, Money> prices = new LinkedHashMap<>(Map.of(
            11L, Money.usd("80.00"),
            12L, Money.usd("15.00"),
            13L, Money.usd("33.33")));

    static PriceLine line(String key, long offerId, int qty, String weight) {
        return new PriceLine(
                key,
                1,
                offerId * 10,
                offerId,
                null,
                ItemType.GOODS,
                null,
                null,
                "IN_STOCK",
                null,
                Quantity.of(qty),
                FulfillmentType.PHYSICAL,
                "txcd_99999999",
                1L,
                weight == null ? null : new BigDecimal(weight),
                null,
                null,
                null,
                0);
    }

    static PriceStep step(int order, boolean fullOnly, Consumer<PriceContext> body) {
        return new PriceStep() {
            @Override
            public int order() {
                return order;
            }

            @Override
            public void apply(PriceContext ctx) {
                body.accept(ctx);
            }

            @Override
            public boolean enabledFor(PricingMode mode) {
                return !fullOnly || mode.full();
            }
        };
    }

    /** 交易 BASE_PRICE：写入有效单价与版本。 */
    PriceStep basePrice() {
        return step(StepOrder.BASE_PRICE, false, ctx -> {
            for (PriceLine l : ctx.lines()) {
                Money p = prices.get(l.offerId());
                ctx.replaceLine(withPrice(l, p, p.amount().compareTo(new BigDecimal("50")) > 0 ? "SALE" : "LIST", 7));
            }
        });
    }

    static PriceLine withPrice(PriceLine l, Money price, String source, long version) {
        return new PriceLine(
                l.lineKey(),
                l.sellerId(),
                l.productId(),
                l.offerId(),
                l.planId(),
                l.itemType(),
                l.parentLineKey(),
                l.serviceMode(),
                l.saleMode(),
                l.giftPromotionId(),
                l.quantity(),
                l.fulfillmentType(),
                l.taxCode(),
                l.freightTemplateId(),
                l.weightLb(),
                price,
                price,
                source,
                version);
    }

    /** 交易 SPLIT：A、B 与赠品从 CA 仓发出（G1），C 从 NJ 仓发出（G2）。 */
    static PriceStep split() {
        return step(
                StepOrder.SPLIT,
                true,
                ctx -> ctx.setGroups(List.of(
                        new SplitGroup(
                                "1-CA",
                                1,
                                FulfillmentType.PHYSICAL,
                                100L,
                                "90001",
                                "CA",
                                DeliveryBy.PLATFORM,
                                "STANDARD",
                                List.of("A", "B")),
                        new SplitGroup(
                                "1-NJ",
                                1,
                                FulfillmentType.PHYSICAL,
                                200L,
                                "07001",
                                "NJ",
                                DeliveryBy.PLATFORM,
                                "STANDARD",
                                List.of("C")))));
    }

    /**
     * 交易 ORDER_PROMOTION：运费按重量分摊到分组（多仓不重复收费），营销 quote（满减 10、券 5、运费券 2、赠品）用 Allocator 分摊。
     */
    static PriceStep promotion() {
        return step(StepOrder.ORDER_PROMOTION, false, ctx -> {
            if (ctx.mode().full()) {
                FreightSplitter.byWeight(Money.usd("12.99"), ctx.groups(), ctx.lines())
                        .forEach(ctx::setGroupFreight);
            }
            List<String> keys = List.of("A", "B", "C");
            List<BigDecimal> items = keys.stream()
                    .map(k -> TaxBases.line(ctx, k).gross().amount())
                    .toList();
            List<Money> promo = Allocator.allocate(Money.usd("10.00"), items);
            List<BigDecimal> afterPromo = new ArrayList<>();
            List<PromotionQuote.LineAllocation> allocations = new ArrayList<>();
            for (int i = 0; i < keys.size(); i++) {
                allocations.add(new PromotionQuote.LineAllocation(
                        keys.get(i), AmountComponent.ORDER_PROMO, "PROMOTION", "88", promo.get(i), "PLATFORM", null));
                afterPromo.add(items.get(i).subtract(promo.get(i).amount()));
            }
            List<Money> coupon = Allocator.allocate(Money.usd("5.00"), afterPromo);
            for (int i = 0; i < keys.size(); i++) {
                allocations.add(new PromotionQuote.LineAllocation(
                        keys.get(i), AmountComponent.COUPON, "COUPON", "c-1", coupon.get(i), "PLATFORM", "MARKETING"));
            }
            List<PromotionQuote.GroupAllocation> freight = ctx.mode().full()
                    ? List.of(
                            new PromotionQuote.GroupAllocation("1-NJ", "COUPON", "c-2", Money.usd("2.00"), "PLATFORM"))
                    : List.of();
            Money total = Money.usd(ctx.mode().full() ? "17.00" : "15.00");
            ctx.setPromotionQuote(new PromotionQuote(
                    allocations,
                    freight,
                    List.of(new PromotionQuote.GiftLine(
                            "gift:7:14", 7, 14, Quantity.of(1), Money.usd("5.00"), List.of("A"), "PLATFORM")),
                    total,
                    "q-1",
                    "digest-1"));
        });
    }

    /** 交易 GIFT：按 giftLines 加赠品行（挂在触发行所在分组）。 */
    static PriceStep gift() {
        return step(StepOrder.GIFT, false, ctx -> {
            for (PromotionQuote.GiftLine g : ctx.promotionQuote().orElseThrow().giftLines()) {
                ctx.addLine(new PriceLine(
                        g.giftLineKey(),
                        1,
                        140,
                        g.offerId(),
                        null,
                        ItemType.GIFT,
                        g.triggerLineKeys().getFirst(),
                        null,
                        "IN_STOCK",
                        g.promotionId(),
                        g.quantity(),
                        FulfillmentType.PHYSICAL,
                        "txcd_99999999",
                        1L,
                        null,
                        g.unitValue(),
                        g.unitValue(),
                        "GIFT",
                        3));
                List<SplitGroup> regrouped = new ArrayList<>();
                for (SplitGroup sg : ctx.groups()) {
                    List<String> lk = new ArrayList<>(sg.lineKeys());
                    if (lk.contains(g.triggerLineKeys().getFirst())) {
                        lk.add(g.giftLineKey());
                    }
                    regrouped.add(new SplitGroup(
                            sg.groupKey(),
                            sg.sellerId(),
                            sg.fulfillmentType(),
                            sg.warehouseId(),
                            sg.shipFromZip(),
                            sg.shipFromState(),
                            sg.deliveryBy(),
                            sg.shippingMethod(),
                            lk));
                }
                ctx.setGroups(regrouped);
            }
        });
    }

    /**
     * 交易 TAX 的模拟：州基础税率（CO 2.9%、OR 0），每个分组按 Σ 应税基数 × 税率 只舍入一次，再用 Allocator 分到行；
     * CO 收零售配送费 0.29（订单一次，落在第一个分组）；G1 视为降级估算，G2 有计算 ID。
     */
    static PriceStep tax(boolean estimateFirstGroup) {
        return step(StepOrder.TAX, true, ctx -> {
            BigDecimal rate = "CO".equals(ctx.shipTo().state()) ? new BigDecimal("0.029") : BigDecimal.ZERO;
            Map<String, Money> byLine = new LinkedHashMap<>();
            List<TaxResult.GroupTax> groups = new ArrayList<>();
            boolean first = true;
            boolean anyEstimated = false;
            for (SplitGroup g : ctx.groups()) {
                List<BigDecimal> nets = new ArrayList<>();
                BigDecimal sum = BigDecimal.ZERO;
                for (String k : g.lineKeys()) {
                    BigDecimal net = TaxBases.line(ctx, k).net().amount();
                    nets.add(net);
                    sum = sum.add(net);
                }
                Money groupTax = Money.usd(sum.multiply(rate).setScale(2, RoundingMode.HALF_UP));
                if (sum.signum() > 0) {
                    List<Money> parts = Allocator.allocate(groupTax, nets);
                    for (int i = 0; i < g.lineKeys().size(); i++) {
                        byLine.put(g.lineKeys().get(i), parts.get(i));
                    }
                }
                boolean estimated = estimateFirstGroup && first;
                anyEstimated |= estimated;
                Map<String, Money> fees =
                        first && rate.signum() > 0 ? Map.of("CO_RETAIL_DELIVERY_FEE", Money.usd("0.29")) : Map.of();
                groups.add(new TaxResult.GroupTax(
                        g.groupKey(), estimated ? null : "taxcalc_" + g.groupKey(), Money.zero(), fees, estimated));
                first = false;
            }
            ctx.setTaxResult(new TaxResult(byLine, groups, anyEstimated));
        });
    }

    DefaultPricingEngine engine(boolean estimate) {
        return DefaultPricingEngine.withLibrarySteps(
                List.of(basePrice(), split(), promotion(), gift(), tax(estimate)), SubmitBlockedException::new);
    }

    static DefaultPriceContext ctx(PricingMode mode, ShipToAddress shipTo) {
        return DefaultPriceContext.builder(mode, Money.USD, AT)
                .buyerId(42L)
                .shipTo(shipTo)
                .lines(List.of(line("A", 11, 1, "10"), line("B", 12, 2, "1"), line("C", 13, 3, "4")))
                .build();
    }

    static Money sumDetails(PriceResult r, java.util.function.Predicate<AmountDetail> p) {
        return r.details().stream().filter(p).map(AmountDetail::amount).reduce(Money.zero(), Money::plus);
    }

    /** 每张子单与父单的恒等式（专题 §4.3）。 */
    static void assertIdentities(PriceResult r) {
        for (PriceResult.LineResult l : r.lines()) {
            assertThat(sumDetails(r, d -> l.lineKey().equals(d.lineKey()))).isEqualTo(l.payAmount());
            assertThat(l.payAmount())
                    .isEqualTo(l.itemAmount().minus(l.discountAmount()).plus(l.taxAmount()));
        }
        Money groupsPay = Money.zero();
        for (PriceResult.GroupResult g : r.groups()) {
            Money linesPay = r.lines().stream()
                    .filter(l -> g.groupKey().equals(l.groupKey()))
                    .map(PriceResult.LineResult::payAmount)
                    .reduce(Money.zero(), Money::plus);
            Money groupLevel =
                    sumDetails(r, d -> d.lineKey() == null && g.groupKey().equals(d.groupKey()));
            assertThat(g.payAmount()).isEqualTo(linesPay.plus(groupLevel));
            assertThat(g.freight()
                            .minus(g.shippingDiscount())
                            .plus(g.freightTax())
                            .isNegative())
                    .isFalse();
            groupsPay = groupsPay.plus(g.payAmount());
        }
        if (!r.groups().isEmpty()) {
            assertThat(r.totals().pay()).isEqualTo(groupsPay);
        }
        assertThat(r.totals().pay()).isEqualTo(sumDetails(r, d -> true));
        assertThat(r.totals().pay())
                .isEqualTo(r.totals()
                        .item()
                        .minus(r.totals().discount())
                        .plus(r.totals().freight())
                        .minus(r.totals().shippingDiscount())
                        .plus(r.totals().tax())
                        .plus(r.totals().regulatoryFee()));
    }

    @Test
    void multiWarehouseConfirmWithMixedEstimatedTaxAndRegulatoryFee() {
        PriceResult r = engine(true).price(ctx(PricingMode.CONFIRM, DENVER));
        assertIdentities(r);

        // 商品：80 + 30 + 99.99 + 赠品 5
        assertThat(r.totals().item()).isEqualTo(Money.usd("214.99"));
        // 满减 10 按 80 : 30 : 99.99 分摊：精确值 3.8097 / 1.4286 / 4.7617，取整后差 2 分，给余数最大的 A、B
        Map<String, Money> orderPromo = new LinkedHashMap<>();
        r.details().stream()
                .filter(d -> d.component() == AmountComponent.ORDER_PROMO)
                .forEach(d -> orderPromo.put(d.lineKey(), d.amount()));
        assertThat(orderPromo)
                .containsExactly(
                        Map.entry("A", Money.usd("-3.81")),
                        Map.entry("B", Money.usd("-1.43")),
                        Map.entry("C", Money.usd("-4.76")));
        assertThat(sumDetails(r, d -> d.component() == AmountComponent.COUPON)).isEqualTo(Money.usd("-5.00"));
        // 赠品：原价入账、等额冲减，实付 0（税基为 0）
        PriceResult.LineResult giftLine = r.lines().stream()
                .filter(l -> l.itemType() == ItemType.GIFT)
                .findFirst()
                .orElseThrow();
        assertThat(giftLine.itemAmount()).isEqualTo(Money.usd("5.00"));
        assertThat(giftLine.payAmount()).isEqualTo(Money.zero());
        assertThat(giftLine.groupKey()).isEqualTo("1-CA");

        // 运费 12.99 按重量 12 : 12 分摊，尾差给第一个分组；G2 运费券 2
        PriceResult.GroupResult ca = r.groups().get(0);
        PriceResult.GroupResult nj = r.groups().get(1);
        assertThat(ca.freight()).isEqualTo(Money.usd("6.50"));
        assertThat(nj.freight()).isEqualTo(Money.usd("6.49"));
        assertThat(nj.shippingDiscount()).isEqualTo(Money.usd("2.00"));
        assertThat(r.totals().freight()).isEqualTo(Money.usd("12.99"));

        // 州规定费用只在第一个分组；不参与优惠，单列
        assertThat(ca.regulatoryFee()).isEqualTo(Money.usd("0.29"));
        assertThat(nj.regulatoryFee()).isEqualTo(Money.zero());
        assertThat(r.totals().regulatoryFee()).isEqualTo(Money.usd("0.29"));
        assertThat(r.details()).anySatisfy(d -> {
            assertThat(d.component()).isEqualTo(AmountComponent.REGULATORY_FEE);
            assertThat(d.sourceId()).isEqualTo("CO_RETAIL_DELIVERY_FEE");
            assertThat(d.lineKey()).isNull();
        });

        // 降级估算：G1 无计算 ID、打标；G2 记入 taxCalculationIds，TAX 明细 sourceId 为计算 ID
        assertThat(r.taxEstimated()).isTrue();
        assertThat(r.taxCalculationIds()).containsExactly(Map.entry("1-NJ", "taxcalc_1-NJ"));
        assertThat(r.warnings())
                .extracting(PriceWarning::code, PriceWarning::lineKey, PriceWarning::blocking)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("TAX_ESTIMATED", "group:1-CA", false));
        assertThat(r.details())
                .filteredOn(d -> d.component() == AmountComponent.TAX && "C".equals(d.lineKey()))
                .allSatisfy(d -> assertThat(d.sourceId()).isEqualTo("taxcalc_1-NJ"));
        assertThat(r.details())
                .filteredOn(d -> d.component() == AmountComponent.TAX && "A".equals(d.lineKey()))
                .allSatisfy(d -> assertThat(d.sourceId()).isEmpty());
        // 每个分组的行税之和 = 分组税（只舍入一次）
        assertThat(ca.tax()).isEqualTo(Money.usd("2.96"));
        assertThat(r.quoteId()).isEqualTo("q-1");
        assertThat(r.promotionVersionDigest()).isEqualTo("digest-1");
        // 行级明细带上了所在分组
        assertThat(r.details())
                .filteredOn(d -> d.lineKey() != null)
                .allSatisfy(d -> assertThat(d.groupKey()).isNotNull());
    }

    @Test
    void submitWithEstimatedTaxIsNotBlocked() {
        // TAX_ESTIMATED 为非阻断警告：降级计税不拒单（迭代 2 决定 #2）
        PriceResult r = engine(true).price(ctx(PricingMode.SUBMIT, DENVER));
        assertIdentities(r);
        assertThat(r.taxEstimated()).isTrue();
        assertThat(r.mode()).isEqualTo(PricingMode.SUBMIT);
    }

    @Test
    void taxExemptStateHasNoTaxOrFees() {
        PriceResult r = engine(false).price(ctx(PricingMode.CONFIRM, PORTLAND));
        assertIdentities(r);
        assertThat(r.totals().tax()).isEqualTo(Money.zero());
        assertThat(r.totals().regulatoryFee()).isEqualTo(Money.zero());
        assertThat(r.details())
                .noneMatch(
                        d -> d.component() == AmountComponent.TAX || d.component() == AmountComponent.REGULATORY_FEE);
        assertThat(r.taxEstimated()).isFalse();
        assertThat(r.taxCalculationIds()).hasSize(2);
        assertThat(r.warnings()).isEmpty();
        // 214.99 − 15（满减 + 券）− 5（赠品冲减）+ 12.99 − 2
        assertThat(r.totals().pay()).isEqualTo(Money.usd("205.98"));
    }

    @Test
    void displayModeStopsAfterCoupon() {
        PriceResult r = engine(false).price(ctx(PricingMode.DISPLAY, null));
        assertIdentities(r);
        assertThat(r.groups()).isEmpty();
        assertThat(r.lines()).allSatisfy(l -> assertThat(l.groupKey()).isNull());
        assertThat(r.totals().freight()).isEqualTo(Money.zero());
        assertThat(r.totals().tax()).isEqualTo(Money.zero());
        assertThat(r.details()).noneMatch(d -> d.lineKey() == null);
        assertThat(r.totals().discount()).isEqualTo(Money.usd("20.00"));
        assertThat(r.taxCalculationIds()).isEmpty();
    }

    @Test
    void submitIsDeterministicAndSnapshotDetectsChanges() {
        PriceResult confirm = engine(false).price(ctx(PricingMode.CONFIRM, DENVER));
        PriceResult submit = engine(false).price(ctx(PricingMode.SUBMIT, DENVER));
        assertThat(submit.details()).isEqualTo(confirm.details());
        assertThat(submit.totals()).isEqualTo(confirm.totals());

        DefaultPriceContext c1 = ctx(PricingMode.CONFIRM, DENVER);
        engine(false).price(c1);
        PriceSnapshot snapshot = PriceSnapshot.from(confirm, TaxBases.inputDigest(c1));
        DefaultPriceContext c2 = ctx(PricingMode.SUBMIT, DENVER);
        PriceSnapshot same = PriceSnapshot.from(engine(false).price(c2), TaxBases.inputDigest(c2));
        assertThat(snapshot.changesTo(same)).isEmpty();
        assertThat(snapshot.samePayAmount(same)).isTrue();
        assertThat(same.taxInputDigest()).isEqualTo(snapshot.taxInputDigest());

        prices.put(12L, Money.usd("16.00"));
        DefaultPriceContext c3 = ctx(PricingMode.SUBMIT, DENVER);
        PriceSnapshot changed = PriceSnapshot.from(engine(false).price(c3), TaxBases.inputDigest(c3));
        assertThat(snapshot.changesTo(changed))
                .contains(PriceSnapshot.ChangeReason.PRICE_CHANGED, PriceSnapshot.ChangeReason.TAX_CHANGED);
        assertThat(snapshot.samePayAmount(changed)).isFalse();
        assertThat(changed.taxInputDigest()).isNotEqualTo(snapshot.taxInputDigest());

        DefaultPriceContext c4 = ctx(PricingMode.SUBMIT, PORTLAND);
        PriceSnapshot moved = PriceSnapshot.from(engine(false).price(c4), TaxBases.inputDigest(c4));
        assertThat(PriceSnapshot.from(engine(false).price(ctx(PricingMode.SUBMIT, DENVER)), null)
                        .changesTo(moved))
                .contains(PriceSnapshot.ChangeReason.TAX_CHANGED);
    }

    @Test
    void submitRejectsBlockingWarnings() {
        PriceStep offerCheck = step(
                StepOrder.OFFER_CHECK,
                false,
                ctx -> ctx.warn(new PriceWarning("OFFER_UNAVAILABLE", "C", "Item unavailable", true)));
        DefaultPricingEngine e = DefaultPricingEngine.withLibrarySteps(
                List.of(offerCheck, basePrice(), split(), promotion(), gift(), tax(false)),
                w -> new IllegalStateException("blocked:" + w.code()));
        assertThatThrownBy(() -> e.price(ctx(PricingMode.SUBMIT, DENVER)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("blocked:OFFER_UNAVAILABLE");
        // CONFIRM 只返回警告
        assertThat(e.price(ctx(PricingMode.CONFIRM, DENVER)).warnings())
                .extracting(PriceWarning::code)
                .contains("OFFER_UNAVAILABLE");
        // 默认异常类型
        DefaultPricingEngine d =
                DefaultPricingEngine.withLibrarySteps(List.of(offerCheck), SubmitBlockedException::new);
        assertThatThrownBy(() -> d.price(ctx(PricingMode.SUBMIT, null)))
                .isInstanceOfSatisfying(
                        SubmitBlockedException.class,
                        ex -> assertThat(ex.warning().lineKey()).isEqualTo("C"));
        assertThatThrownBy(() -> new DefaultPricingEngine(List.of(new SummaryStep(), new SummaryStep())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new DefaultPricingEngine(List.of(offerCheck, new SummaryStep())).steps())
                .extracting(PriceStep::order)
                .containsExactly(3, 90);
    }

    @Test
    void tailCentsLandOnEarliestLinesForEqualWeights() {
        prices.put(11L, Money.usd("1.00"));
        prices.put(12L, Money.usd("0.50"));
        prices.put(13L, Money.usd("0.3333"));
        PriceStep promo = step(StepOrder.ORDER_PROMOTION, false, ctx -> {
            List<Money> p =
                    Allocator.allocate(Money.usd("0.02"), List.of(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
            List<PromotionQuote.LineAllocation> a = new ArrayList<>();
            String[] keys = {"A", "B", "C"};
            for (int i = 0; i < 3; i++) {
                a.add(new PromotionQuote.LineAllocation(
                        keys[i], AmountComponent.ORDER_PROMO, "PROMOTION", null, p.get(i), null, null));
            }
            ctx.setPromotionQuote(new PromotionQuote(a, List.of(), List.of(), Money.usd("0.02"), "q", "d"));
        });
        PriceResult r = DefaultPricingEngine.withLibrarySteps(List.of(basePrice(), promo), SubmitBlockedException::new)
                .price(ctx(PricingMode.CART, null));
        assertIdentities(r);
        assertThat(r.lines())
                .extracting(PriceResult.LineResult::discountAmount)
                .containsExactly(Money.usd("0.01"), Money.usd("0.01"), Money.zero());
        // 0.33 × 3 = 0.99（单价按币种精度入账）
        assertThat(r.lines().get(2).itemAmount()).isEqualTo(Money.usd("0.99"));
        assertThat(r.details())
                .filteredOn(d -> d.component() == AmountComponent.ORDER_PROMO)
                .allSatisfy(d -> assertThat(d.sourceId()).isEmpty());
    }
}
