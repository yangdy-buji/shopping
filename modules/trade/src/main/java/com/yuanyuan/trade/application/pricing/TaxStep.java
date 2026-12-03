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
 *
 * <p>为什么按分组：部分州按发货地（origin-based）计税，同一父单的不同发货仓税率可能不同，子单也是税务交易（commit / reverse）的单位
 * （06-交易“拆单”WAREHOUSE 维度说明）。税基在 30–56 全部优惠与运费落账之后计算，所以是“优惠后金额”；运费是否计税由引擎按州规则判断。
 *
 * <p>复用：结算会话内每次计算都把摘要与结果存入计价快照（CheckoutSnapshot），下一次计算（含 SUBMIT）摘要一致就直接复用，
 * 只改赠品、时段、配送备注等不影响税基的操作不会重复调用 Stripe Tax（06-交易“结算页刷新”税务缓存；“提交订单”第 2 步）。
 * 降级估算时由 channel-tax 按备用税率表给出结果，支付后由税务补算任务 trade.tax-recalc 重算（变更 iteration-2 #101）。
 * DISPLAY / CART 不执行；未选地址或无分组时跳过（不产生税）。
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
        boolean nothingTaxable = true;
        for (SplitGroup g : ctx.groups()) {
            List<TaxProvider.TaxLine> lines = new ArrayList<>();
            for (String key : g.lineKeys()) {
                PriceLine l = ctx.line(key).orElseThrow();
                // 约定：amount 为原价、discount 为分摊优惠，引擎按 amount − discount 计税；赠品原价与 100% 折扣（GIFT_PROMO）同样由明细给出
                TaxBases.LineBase base = TaxBases.line(ctx, key);
                lines.add(new TaxProvider.TaxLine(key, l.quantity(), base.gross(), base.discount(), l.taxCode()));
                nothingTaxable &= !base.net().isPositive();
            }
            TaxProvider.TaxAddress from = g.shipFromZip() == null
                    ? null
                    : new TaxProvider.TaxAddress(null, null, null, g.shipFromState(), g.shipFromZip(), "US");
            Money freightBase = TaxBases.freight(ctx, g.groupKey());
            nothingTaxable &= !freightBase.isPositive();
            groups.add(new TaxProvider.TaxGroup(g.groupKey(), from, lines, freightBase));
        }
        String inputDigest = TaxBases.inputDigest(ctx);
        t.facts().taxInputDigest = inputDigest;
        TradePricingInput.TaxReuse reuse = t.input().reusableTax();
        TaxResult result;
        // 摘要覆盖收货地址、各行税基与税码、分组发货地与运费，任一变化都会重新调用引擎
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
        // 税基全为 0（如券抵扣全部商品且免运费的零元单）且没有州规定费用时，税额确定为 0、付款后也不会再变，不提示“税为估算”（变更 iteration-5 #783）
        if (result.estimated() && !(nothingTaxable && noRegulatoryFees(result))) {
            ctx.warn(PriceWarnings.of(PriceWarnings.TAX_ESTIMATED, null));
        }
    }

    static boolean noRegulatoryFees(TaxResult r) {
        return r.groups().stream()
                .allMatch(g -> g.regulatoryFees() == null
                        || g.regulatoryFees().values().stream().noneMatch(Money::isPositive));
    }

    static TaxProvider.TaxAddress address(ShipToAddress a) {
        return new TaxProvider.TaxAddress(
                a.line1(), a.line2(), a.city(), a.state(), a.zip(), a.country() == null ? "US" : a.country());
    }

    /**
     * 渠道税务结果 → pricing-core TaxResult：行税（按 lineKey）、分组运费税、州规定费用、各分组 calculationId（提交后 commit 用）与降级标记；
     * 价内含税（中国站 cn-#37）另带各行与运费的价内税额与税率（不计入应付，下单时写订单行与子单）。
     */
    static TaxResult map(TaxProvider.TaxQuote q) {
        Map<String, Money> byLine = new LinkedHashMap<>();
        Map<String, TaxResult.IncludedTax> included = new LinkedHashMap<>();
        List<TaxResult.GroupTax> groups = new ArrayList<>();
        for (TaxProvider.GroupTax g : q.groups()) {
            if (g.taxByLine() != null) {
                byLine.putAll(g.taxByLine());
            }
            TaxProvider.Inclusive inc = g.inclusive();
            TaxResult.IncludedTax freight = null;
            if (inc != null) {
                inc.taxByLine().forEach((ref, tax) -> {
                    java.math.BigDecimal rate = inc.rateByLine().get(ref);
                    if (rate != null) {
                        included.put(ref, new TaxResult.IncludedTax(tax, rate));
                    }
                });
                if (inc.freightRate() != null && inc.freightTax() != null) {
                    freight = new TaxResult.IncludedTax(inc.freightTax(), inc.freightRate());
                }
            }
            groups.add(new TaxResult.GroupTax(
                    g.groupKey(),
                    g.calculationId(),
                    g.freightTax(),
                    g.regulatoryFees() == null ? Map.of() : g.regulatoryFees(),
                    g.estimated(),
                    freight));
        }
        return new TaxResult(byLine, groups, q.estimated(), included);
    }
}
