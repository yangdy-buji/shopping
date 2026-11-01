package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.pricing.core.TaxBases;
import com.yuanyuan.pricing.core.TaxResult;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 60 TAX：按分组（子单，发货地不同）调渠道 TaxProvider.quote（变更 #12、#13）：计税基数取自已落账的明细（shop-pricing-core TaxBases：
 * 行原价与优惠、子单运费扣运费优惠）。计税输入摘要（TaxBases.inputDigest）与上次计算一致时复用其结果与 calculationId、不调外部引擎；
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
        TaxProvider.TaxAddress to = address(ctx.shipTo());
        List<TaxProvider.TaxGroup> groups = new ArrayList<>();
        for (SplitGroup g : ctx.groups()) {
            List<TaxProvider.TaxLine> lines = new ArrayList<>();
            for (String key : g.lineKeys()) {
                PriceLine l = ctx.line(key).orElseThrow();
                // 约定：amount 为原价、discount 为分摊优惠，引擎按 amount − discount 计税；赠品原价与 100% 折扣（GIFT_PROMO）同样由明细给出
                TaxBases.LineBase base = TaxBases.line(ctx, key);
                lines.add(new TaxProvider.TaxLine(key, l.quantity(), base.gross(), base.discount(), l.taxCode()));
            }
            TaxProvider.TaxAddress from = g.shipFromZip() == null
                    ? null
                    : new TaxProvider.TaxAddress(null, null, null, g.shipFromState(), g.shipFromZip(), "US");
            groups.add(new TaxProvider.TaxGroup(g.groupKey(), from, lines, TaxBases.freight(ctx, g.groupKey())));
        }
        String inputDigest = TaxBases.inputDigest(ctx);
        t.facts().taxInputDigest = inputDigest;
        TradePricingInput.TaxReuse reuse = t.input().reusableTax();
        TaxResult result;
        if (reuse != null && inputDigest.equals(reuse.inputDigest()) && reuse.result() != null) {
            result = reuse.result();
        } else {
            TaxProvider.TaxQuote q = tax.quote(new TaxProvider.TaxRequest(
                    ctx.mode() == PricingMode.SUBMIT ? "SUBMIT" : "CONFIRM",
                    ctx.currency().getCurrencyCode(),
                    to,
                    groups));
            result = map(q);
        }
        t.facts().taxResultForReuse = result;
        ctx.setTaxResult(result);
        if (result.estimated()) {
            ctx.warn(PriceWarnings.of(
                    PriceWarnings.TAX_ESTIMATED, null, "Sales tax is estimated and may be finalized after payment."));
        }
    }

    static TaxProvider.TaxAddress address(ShipToAddress a) {
        return new TaxProvider.TaxAddress(
                a.line1(), a.line2(), a.city(), a.state(), a.zip(), a.country() == null ? "US" : a.country());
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
