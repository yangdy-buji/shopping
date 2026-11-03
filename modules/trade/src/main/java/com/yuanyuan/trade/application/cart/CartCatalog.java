package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.pricing.OfferCheckStep;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 购物车读取的商品事实（加购只校验，不占库存、不锁券、不计限购）：offer 快照、当前有效价、可售量与限购上限，
 * 判定行是否失效（下架 / 不可售 / 无有效价 / 缺货）与最大可买数量。
 */
@Component
public class CartCatalog {

    private final OfferInternalApi offers;
    private final PriceQueryApi prices;
    private final StockQueryApi stock;
    private final PurchaseLimitService limits;
    private final Clock clock;

    CartCatalog(
            OfferInternalApi offers,
            PriceQueryApi prices,
            StockQueryApi stock,
            PurchaseLimitService limits,
            Clock clock) {
        this.offers = offers;
        this.prices = prices;
        this.stock = stock;
        this.limits = limits;
        this.clock = clock;
    }

    /** 一批 offer 的事实。 */
    public record Facts(
            Instant at,
            Map<Long, OfferSnapshotView> offers,
            Map<Long, EffectivePriceView> prices,
            Map<Long, BigDecimal> sellable) {

        public String invalidReason(long offerId) {
            OfferSnapshotView o = offers.get(offerId);
            if (o == null) {
                return PriceWarnings.OFFER_UNAVAILABLE;
            }
            String v = OfferCheckStep.verdict(o, null);
            if (v != null) {
                return v;
            }
            if (!prices.containsKey(offerId)) {
                return PriceWarnings.OFFER_UNAVAILABLE;
            }
            if (o.fulfillmentType() == FulfillmentType.PHYSICAL
                    && stockOf(offerId).signum() <= 0) {
                return PriceWarnings.OUT_OF_STOCK;
            }
            return null;
        }

        /** 可售量（取整）；非实物不限（返回 null）。 */
        public Quantity stockCap(long offerId) {
            OfferSnapshotView o = offers.get(offerId);
            if (o == null || o.fulfillmentType() != FulfillmentType.PHYSICAL) {
                return null;
            }
            return new Quantity(stockOf(offerId).max(BigDecimal.ZERO).setScale(0, RoundingMode.DOWN));
        }

        private BigDecimal stockOf(long offerId) {
            return sellable.getOrDefault(offerId, BigDecimal.ZERO);
        }
    }

    public Facts load(Collection<Long> offerIds) {
        Instant at = clock.instant();
        List<Long> ids = offerIds.stream().distinct().toList();
        Map<Long, OfferSnapshotView> snaps = new HashMap<>();
        Map<Long, EffectivePriceView> eff = new HashMap<>();
        Map<Long, BigDecimal> sellable = new HashMap<>();
        if (!ids.isEmpty()) {
            for (int i = 0; i < ids.size(); i += 200) {
                List<Long> chunk = ids.subList(i, Math.min(ids.size(), i + 200));
                offers.batchGetOfferSnapshot(chunk).forEach(v -> snaps.put(v.offerId(), v));
                List<PriceQueryApi.OfferQty> q = new ArrayList<>();
                chunk.forEach(id -> q.add(new PriceQueryApi.OfferQty(id, Quantity.ONE)));
                prices.getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(q, at, null, "WEB", false))
                        .forEach(v -> eff.put(v.offerId(), v));
                for (StockQueryApi.OfferStockView v : stock.batchGetStock(chunk)) {
                    BigDecimal s = BigDecimal.ZERO;
                    for (StockQueryApi.WarehouseStockView w : v.byWarehouse()) {
                        s = s.add(w.available().subtract(w.safetyStock()).max(BigDecimal.ZERO));
                    }
                    sellable.put(v.offerId(), s);
                }
            }
        }
        return new Facts(at, snaps, eff, sellable);
    }

    /** 限购上限（登录用户含每人周期限购，游客只有单笔上限）：lineKey → 最大可买数量。 */
    public Map<String, PurchaseLimitService.LineVerdict> limits(Long userId, List<CartModel.Line> lines, Facts facts) {
        List<PurchaseLimitService.LimitLine> in = new ArrayList<>();
        for (CartModel.Line l : lines) {
            OfferSnapshotView o = facts.offers().get(l.offerId);
            if (o != null) {
                in.add(new PurchaseLimitService.LimitLine(
                        l.lineKey, null, 0, o.sellerId(), o.offerId(), o.productId(), o.categoryId(), l.quantity));
            }
        }
        if (in.isEmpty()) {
            return Map.of();
        }
        PurchaseLimitService.BuyerIdentity who =
                userId == null ? null : new PurchaseLimitService.BuyerIdentity(userId, null, null);
        return limits.check(who, in, facts.at());
    }
}
