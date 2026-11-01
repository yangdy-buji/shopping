package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.TaxResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 交易的计价上下文（pricing-core {@link PriceContext} 的实现）：除通用事实外携带交易输入（{@link TradePricingInput}：收货地址快照、
 * offer 快照、按分组选择的配送方式、优惠码、可复用的税务结果等），交易实现的步骤经 {@link #trade(PriceContext)} 读取。
 *
 * <p>{@link #toResult()} 只按明细（{@link AmountDetail}）汇总：行明细之和 = 行实付；子单实付 = Σ 行实付 + 子单运费、运费优惠、运费税与州规定费用；
 * 父单应付 = Σ 子单实付（专题“价格与金额一致性”§4.3）。明细由落账步骤写入（纯计算步骤归 shop-pricing-core，变更 #10）。
 */
public final class TradePriceContext implements PriceContext {

    private static final Set<AmountComponent> LINE_DISCOUNTS =
            EnumSet.of(AmountComponent.ORDER_PROMO, AmountComponent.COUPON, AmountComponent.GIFT_PROMO, AmountComponent.ITEM_PROMO);

    private final PricingMode mode;
    private final Long buyerId;
    private final ShipToAddress shipTo;
    private final Currency currency;
    private final Instant at;
    private final TradePricingInput input;
    private final TradePricingFacts facts = new TradePricingFacts();
    private final LinkedHashMap<String, PriceLine> lines = new LinkedHashMap<>();
    private List<SplitGroup> groups = List.of();
    private final LinkedHashMap<String, Money> groupFreights = new LinkedHashMap<>();
    private PromotionQuote promotionQuote;
    private TaxResult taxResult;
    private final List<AmountDetail> details = new ArrayList<>();
    private final List<PriceWarning> warnings = new ArrayList<>();

    public TradePriceContext(
            PricingMode mode,
            Long buyerId,
            ShipToAddress shipTo,
            Currency currency,
            Instant at,
            List<PriceLine> initialLines,
            TradePricingInput input) {
        this.mode = mode;
        this.buyerId = buyerId;
        this.shipTo = shipTo;
        this.currency = currency;
        this.at = at;
        this.input = input == null ? TradePricingInput.empty() : input;
        initialLines.forEach(l -> lines.put(l.lineKey(), l));
    }

    /** 交易步骤取交易输入；上下文不是交易实现时抛 IllegalStateException（程序缺陷）。 */
    public static TradePriceContext trade(PriceContext ctx) {
        if (ctx instanceof TradePriceContext t) {
            return t;
        }
        throw new IllegalStateException("trade price steps require TradePriceContext");
    }

    public TradePricingInput input() {
        return input;
    }

    public TradePricingFacts facts() {
        return facts;
    }

    @Override
    public PricingMode mode() {
        return mode;
    }

    @Override
    public Long buyerId() {
        return buyerId;
    }

    @Override
    public ShipToAddress shipTo() {
        return shipTo;
    }

    @Override
    public Currency currency() {
        return currency;
    }

    @Override
    public Instant at() {
        return at;
    }

    @Override
    public List<PriceLine> lines() {
        return List.copyOf(lines.values());
    }

    @Override
    public Optional<PriceLine> line(String lineKey) {
        return Optional.ofNullable(lines.get(lineKey));
    }

    @Override
    public void addLine(PriceLine line) {
        lines.put(line.lineKey(), line);
    }

    @Override
    public void replaceLine(PriceLine line) {
        if (!lines.containsKey(line.lineKey())) {
            throw new IllegalArgumentException("unknown line " + line.lineKey());
        }
        lines.put(line.lineKey(), line);
    }

    /** 移除行（如赠品送完、不可售行在购物车模式下不参与小计）。 */
    public void removeLine(String lineKey) {
        lines.remove(lineKey);
    }

    @Override
    public List<SplitGroup> groups() {
        return groups;
    }

    @Override
    public void setGroups(List<SplitGroup> groups) {
        this.groups = List.copyOf(groups);
    }

    @Override
    public void setGroupFreight(String groupKey, Money freight) {
        groupFreights.put(groupKey, freight);
    }

    @Override
    public Map<String, Money> groupFreights() {
        return Collections.unmodifiableMap(groupFreights);
    }

    @Override
    public void setPromotionQuote(PromotionQuote quote) {
        this.promotionQuote = quote;
    }

    @Override
    public Optional<PromotionQuote> promotionQuote() {
        return Optional.ofNullable(promotionQuote);
    }

    @Override
    public void setTaxResult(TaxResult tax) {
        this.taxResult = tax;
    }

    @Override
    public Optional<TaxResult> taxResult() {
        return Optional.ofNullable(taxResult);
    }

    @Override
    public void addDetail(AmountDetail detail) {
        details.add(detail);
    }

    @Override
    public List<AmountDetail> details() {
        return List.copyOf(details);
    }

    @Override
    public void warn(PriceWarning warning) {
        boolean dup = warnings.stream()
                .anyMatch(w -> w.code().equals(warning.code()) && Objects.equals(w.lineKey(), warning.lineKey()));
        if (!dup) {
            warnings.add(warning);
        }
    }

    @Override
    public List<PriceWarning> warnings() {
        return List.copyOf(warnings);
    }

    /** 某行所在分组（未拆单时为空）。 */
    public Optional<SplitGroup> groupOf(String lineKey) {
        return groups.stream().filter(g -> g.lineKeys().contains(lineKey)).findFirst();
    }

    @Override
    public PriceResult toResult() {
        Money zero = Money.zero(currency);
        Map<String, String> lineGroup = new HashMap<>();
        for (SplitGroup g : groups) {
            g.lineKeys().forEach(k -> lineGroup.put(k, g.groupKey()));
        }
        List<PriceResult.LineResult> lineResults = new ArrayList<>();
        for (PriceLine l : lines.values()) {
            Money item = sum(l.lineKey(), null, EnumSet.of(AmountComponent.ITEM_PRICE));
            Money discount = sum(l.lineKey(), null, LINE_DISCOUNTS).negate();
            Money tax = sum(l.lineKey(), null, EnumSet.of(AmountComponent.TAX));
            lineResults.add(new PriceResult.LineResult(
                    l.lineKey(),
                    l.itemType(),
                    l.parentLineKey(),
                    lineGroup.get(l.lineKey()),
                    l.offerId(),
                    l.productId(),
                    l.unitPrice() == null ? zero : l.unitPrice(),
                    l.regularPrice() == null ? zero : l.regularPrice(),
                    l.priceSource(),
                    l.priceVersion(),
                    item,
                    discount,
                    tax,
                    item.minus(discount).plus(tax)));
        }
        List<PriceResult.GroupResult> groupResults = new ArrayList<>();
        for (SplitGroup g : groups) {
            Money item = zero;
            Money discount = zero;
            Money lineTax = zero;
            Money linePay = zero;
            for (PriceResult.LineResult lr : lineResults) {
                if (g.groupKey().equals(lr.groupKey())) {
                    item = item.plus(lr.itemAmount());
                    discount = discount.plus(lr.discountAmount());
                    lineTax = lineTax.plus(lr.taxAmount());
                    linePay = linePay.plus(lr.payAmount());
                }
            }
            Money freight = sum(null, g.groupKey(), EnumSet.of(AmountComponent.FREIGHT));
            Money shipDiscount = sum(null, g.groupKey(), EnumSet.of(AmountComponent.SHIPPING_PROMO)).negate();
            Money freightTax = sum(null, g.groupKey(), EnumSet.of(AmountComponent.TAX));
            Money regFee = sum(null, g.groupKey(), EnumSet.of(AmountComponent.REGULATORY_FEE));
            groupResults.add(new PriceResult.GroupResult(
                    g.groupKey(),
                    g.sellerId(),
                    item,
                    discount,
                    freight,
                    shipDiscount,
                    freightTax,
                    regFee,
                    lineTax.plus(freightTax),
                    linePay.plus(freight).minus(shipDiscount).plus(freightTax).plus(regFee)));
        }
        Money tItem = zero;
        Money tDiscount = zero;
        Money tTax = zero;
        Money tPay = zero;
        for (PriceResult.LineResult lr : lineResults) {
            tItem = tItem.plus(lr.itemAmount());
            tDiscount = tDiscount.plus(lr.discountAmount());
            tTax = tTax.plus(lr.taxAmount());
            tPay = tPay.plus(lr.payAmount());
        }
        Money tFreight = zero;
        Money tShip = zero;
        Money tReg = zero;
        for (PriceResult.GroupResult gr : groupResults) {
            tFreight = tFreight.plus(gr.freight());
            tShip = tShip.plus(gr.shippingDiscount());
            tTax = tTax.plus(gr.freightTax());
            tReg = tReg.plus(gr.regulatoryFee());
            tPay = tPay.plus(gr.freight()).minus(gr.shippingDiscount()).plus(gr.freightTax()).plus(gr.regulatoryFee());
        }
        Map<String, String> calcIds = new LinkedHashMap<>();
        boolean estimated = false;
        if (taxResult != null) {
            estimated = taxResult.estimated();
            for (TaxResult.GroupTax gt : taxResult.groups()) {
                if (gt.calculationId() != null && !gt.calculationId().isBlank()) {
                    calcIds.put(gt.groupKey(), gt.calculationId());
                }
            }
        }
        return new PriceResult(
                mode,
                List.copyOf(lineResults),
                List.copyOf(groupResults),
                new PriceResult.Totals(tItem, tDiscount, tFreight, tShip, tTax, tReg, tPay),
                List.copyOf(details),
                List.copyOf(warnings),
                Map.copyOf(calcIds),
                estimated,
                promotionQuote == null ? null : promotionQuote.quoteId(),
                promotionQuote == null ? null : promotionQuote.promotionVersionDigest());
    }

    private Money sum(String lineKey, String groupKey, Set<AmountComponent> components) {
        Money total = Money.zero(currency);
        for (AmountDetail d : details) {
            if (!components.contains(d.component())) {
                continue;
            }
            if (lineKey != null && lineKey.equals(d.lineKey())) {
                total = total.plus(d.amount());
            } else if (lineKey == null && d.lineKey() == null && groupKey != null && groupKey.equals(d.groupKey())) {
                total = total.plus(d.amount());
            }
        }
        return total;
    }
}
