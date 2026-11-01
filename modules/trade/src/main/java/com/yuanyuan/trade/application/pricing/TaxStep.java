package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.pricing.core.TaxResult;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 60 TAX：按分组（子单，发货地不同）调渠道 TaxProvider.quote（变更 #12、#13）：行的应税基数 = 原价 − 分摊优惠（赠品传原价与 100% 折扣），
 * 运费基数 = 基础运费 − 运费优惠。同一会话“收货地址 + 应税行金额 + 发货地”摘要不变时复用上次结果、不调外部引擎；
 * 降级估算（estimated）不拒单，订单打标 tax_estimated 并给出 TAX_ESTIMATED 提示。结果写入上下文，TAX / REGULATORY_FEE 落账由纯计算步骤完成。
 */
@Component
public class TaxStep implements PriceStep {

    private final TaxProvider tax;

    TaxStep(TaxProvider tax) {
        this.tax = tax;
    }

    @Override
    public int order() {
        return StepOrder.TAX;
    }

    @Override
    public boolean enabledFor(PricingMode mode) {
        return mode.full();
    }

    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        if (ctx.shipTo() == null || ctx.groups().isEmpty()) {
            return;
        }
        Map<String, Money> discounts = new HashMap<>();
        Map<String, Money> shipDiscounts = new HashMap<>();
        Money zero = Money.zero(ctx.currency());
        ctx.promotionQuote().ifPresent(q -> {
            for (PromotionQuote.LineAllocation a : q.lineAllocations()) {
                discounts.merge(a.lineKey(), a.amount(), Money::plus);
            }
            for (PromotionQuote.GroupAllocation g : q.freightAllocations()) {
                shipDiscounts.merge(g.groupKey(), g.amount(), Money::plus);
            }
        });
        TaxProvider.TaxAddress to = address(ctx.shipTo());
        List<TaxProvider.TaxGroup> groups = new ArrayList<>();
        StringBuilder digest = new StringBuilder(to.state() + "|" + to.zip() + "|" + to.city() + "|" + to.line1());
        for (SplitGroup g : ctx.groups()) {
            List<TaxProvider.TaxLine> lines = new ArrayList<>();
            for (String key : g.lineKeys()) {
                PriceLine l = ctx.line(key).orElseThrow();
                Money item = l.unitPrice() == null ? zero : l.unitPrice().times(l.quantity().value());
                Money discount = discounts.getOrDefault(key, zero);
                boolean gift = l.itemType() == ItemType.GIFT;
                Money amount = gift ? item : item.minus(discount).max(zero);
                lines.add(new TaxProvider.TaxLine(key, l.quantity(), amount, gift ? item : discount, l.taxCode()));
                digest.append('|').append(key).append('=').append(amount.toPlainString()).append('/').append(l.taxCode());
            }
            Money freight = ctx.groupFreights().getOrDefault(g.groupKey(), zero)
                    .minus(shipDiscounts.getOrDefault(g.groupKey(), zero))
                    .max(zero);
            TaxProvider.TaxAddress from = g.shipFromZip() == null
                    ? null
                    : new TaxProvider.TaxAddress(null, null, null, g.shipFromState(), g.shipFromZip(), "US");
            groups.add(new TaxProvider.TaxGroup(g.groupKey(), from, lines, freight));
            digest.append("|G").append(g.groupKey()).append('@').append(g.shipFromZip()).append('+').append(freight.toPlainString());
        }
        String inputDigest = Hashes.sha256Hex(digest.toString());
        t.facts().taxInputDigest = inputDigest;
        TradePricingInput.TaxReuse reuse = t.input().reusableTax();
        TaxResult result;
        if (reuse != null && inputDigest.equals(reuse.inputDigest()) && reuse.result() != null) {
            result = reuse.result();
        } else {
            TaxProvider.TaxQuote q = tax.quote(new TaxProvider.TaxRequest(
                    ctx.mode() == PricingMode.SUBMIT ? "SUBMIT" : "CONFIRM", ctx.currency().getCurrencyCode(), to, groups));
            result = map(q);
        }
        t.facts().taxResultForReuse = result;
        ctx.setTaxResult(result);
        if (result.estimated()) {
            ctx.warn(PriceWarnings.of(PriceWarnings.TAX_ESTIMATED, null, "Sales tax is estimated and may be finalized after payment."));
        }
    }

    static TaxProvider.TaxAddress address(ShipToAddress a) {
        return new TaxProvider.TaxAddress(a.line1(), a.line2(), a.city(), a.state(), a.zip(), a.country() == null ? "US" : a.country());
    }

    static TaxResult map(TaxProvider.TaxQuote q) {
        Map<String, Money> byLine = new LinkedHashMap<>();
        List<TaxResult.GroupTax> groups = new ArrayList<>();
        for (TaxProvider.GroupTax g : q.groups()) {
            if (g.taxByLine() != null) {
                byLine.putAll(g.taxByLine());
            }
            groups.add(new TaxResult.GroupTax(
                    g.groupKey(),
                    g.calculationId(),
                    g.freightTax(),
                    g.regulatoryFees() == null ? Map.of() : g.regulatoryFees(),
                    g.estimated()));
        }
        return new TaxResult(byLine, groups, q.estimated());
    }
}
