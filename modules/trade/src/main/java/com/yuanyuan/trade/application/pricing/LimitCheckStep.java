package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.BuyerIdentity;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.LimitLine;
import com.yuanyuan.trade.application.limit.PurchaseLimitService.LineVerdict;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 5 LIMIT_CHECK：单笔与每人周期限购只校验不计数（计数在提交时由 {@link PurchaseLimitService#reserve} 完成）；同时按可售量给出行的最大可买数量
 * （“查询库存做提示，不预占”）。DISPLAY / CART 跳过（购物车的数量截断由购物车服务完成）。
 */
@Component
public class LimitCheckStep implements PriceStep {

    private final PurchaseLimitService limits;
    private final StockQueryApi stock;

    LimitCheckStep(PurchaseLimitService limits, StockQueryApi stock) {
        this.limits = limits;
        this.stock = stock;
    }

    @Override
    public int order() {
        return StepOrder.LIMIT_CHECK;
    }

    @Override
    public boolean enabledFor(PricingMode mode) {
        return mode.full();
    }

    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        List<LimitLine> lines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = t.facts().offers.get(l.offerId());
            if (l.itemType() == ItemType.GOODS && o != null) {
                lines.add(new LimitLine(
                        l.lineKey(), null, 0, o.sellerId(), o.offerId(), o.productId(), o.categoryId(), l.quantity()));
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        Map<String, LineVerdict> verdicts = limits.check(identity(t), lines, ctx.at());
        Map<Long, BigDecimal> sellable = sellable(lines);
        for (LimitLine l : lines) {
            LineVerdict v = verdicts.get(l.lineKey());
            Quantity max = v == null ? null : v.maxPurchasable();
            BigDecimal avail = sellable.get(l.offerId());
            if (avail != null) {
                Quantity byStock = new Quantity(avail.max(BigDecimal.ZERO).setScale(0, RoundingMode.DOWN));
                max = max == null || byStock.compareTo(max) < 0 ? byStock : max;
                if (byStock.compareTo(l.quantity()) < 0) {
                    ctx.warn(
                            byStock.isZero()
                                    ? PriceWarnings.of(PriceWarnings.OUT_OF_STOCK, l.lineKey())
                                    : PriceWarnings.variant(
                                            PriceWarnings.OUT_OF_STOCK, l.lineKey(), PriceWarnings.V_LIMITED, byStock));
                }
            }
            if (max != null) {
                t.facts().maxPurchasable.put(l.lineKey(), max);
            }
            if (v != null && v.exceeded(l.quantity())) {
                ctx.warn(PriceWarnings.variant(
                        PriceWarnings.LIMIT_EXCEEDED,
                        l.lineKey(),
                        v.perCustomer() ? PriceWarnings.V_PER_CUSTOMER : PriceWarnings.V_PER_ORDER,
                        v.limit(),
                        v.maxPurchasable()));
            }
        }
    }

    private Map<Long, BigDecimal> sellable(List<LimitLine> lines) {
        Map<Long, BigDecimal> out = new HashMap<>();
        List<Long> ids = lines.stream().map(LimitLine::offerId).distinct().toList();
        for (StockQueryApi.OfferStockView v : stock.batchGetStock(ids)) {
            BigDecimal s = BigDecimal.ZERO;
            for (StockQueryApi.WarehouseStockView w : v.byWarehouse()) {
                s = s.add(w.available().subtract(w.safetyStock()).max(BigDecimal.ZERO));
            }
            out.put(v.offerId(), s);
        }
        return out;
    }

    static BuyerIdentity identity(TradePriceContext t) {
        if (t.buyerId() == null) {
            return null;
        }
        String address =
                t.input().receiver() == null ? null : t.input().receiver().normalizedHash();
        String device = t.input().deviceId() == null || t.input().deviceId().isBlank()
                ? null
                : Hashes.sha256Hex(t.input().deviceId());
        return new BuyerIdentity(t.buyerId(), address, device);
    }
}
