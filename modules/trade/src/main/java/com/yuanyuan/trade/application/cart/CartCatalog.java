package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.pricing.OfferAudience;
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
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 购物车读取的商品事实（加购只校验，不占库存、不锁券、不计限购）：offer 快照、当前有效价、可售量与限购上限，
 * 判定行是否失效（下架 / 不可售 / 无有效价 / 缺货）与最大可买数量。
 *
 * <p>口径与结算计价一致：商品状态判定复用 OfferCheckStep.verdict，可售量 = Σ各仓 (available − safetyStock)（与 LimitCheckStep 相同），
 * 有效价按单件、走价格模块缓存（bypassCache = false，购物车 p95 目标 300ms，06-交易“购物车刷新”）。全部为只读查询。
 */
@Component
public class CartCatalog {

    private final OfferInternalApi offers;
    private final PriceQueryApi prices;
    private final StockQueryApi stock;
    private final PurchaseLimitService limits;
    private final Clock clock;
    private final OfferAudience audience;

    CartCatalog(
            OfferInternalApi offers,
            PriceQueryApi prices,
            StockQueryApi stock,
            PurchaseLimitService limits,
            Clock clock,
            OfferAudience audience) {
        this.audience = audience;
        this.offers = offers;
        this.prices = prices;
        this.stock = stock;
        this.limits = limits;
        this.clock = clock;
    }

    /**
     * 一批 offer 的事实。
     *
     * @param denied 限定受众而当前用户不能买的 offer（{@link OfferAudience}），按不可售处理
     */
    public record Facts(
            Instant at,
            Map<Long, OfferSnapshotView> offers,
            Map<Long, EffectivePriceView> prices,
            Map<Long, BigDecimal> sellable,
            Set<Long> denied) {

        Facts(
                Instant at,
                Map<Long, OfferSnapshotView> offers,
                Map<Long, EffectivePriceView> prices,
                Map<Long, BigDecimal> sellable) {
            this(at, offers, prices, sellable, Set.of());
        }

        /**
         * 失效原因码（PriceWarnings 码）；有效为空。优先级：快照不存在 → 商品状态 / gift_only / 预售 → 无有效价 → 实物缺货。
         * 限购已满不在这里判定（需要行数量与买家身份），由 CartViews 补充为 LIMIT_EXCEEDED。
         */
        public String invalidReason(long offerId) {
            OfferSnapshotView o = offers.get(offerId);
            if (o == null || denied.contains(offerId)) {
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

    /** 批量读取一批 offer 的快照、单件有效价与可售量（每批 200 个，对齐商品 / 价格接口上限）；计价时刻取当前时钟。userId 未登录为空。 */
    public Facts load(Collection<Long> offerIds, Long userId) {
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
        return new Facts(at, snaps, eff, sellable, audience.denied(userId, snaps.values()));
    }

    /**
     * 限购上限（登录用户含每人周期限购，游客只有单笔上限）：lineKey → 最大可买数量。
     * 购物车只按账号维度查（地址、设备未知），结算与提交时再按账号 + 地址 + 设备完整校验；只读，不加计数。
     */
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

    /** 购物车行可选服务的当前价（展示用；已下单金额以计价流水线为准）。 */
    Map<Long, com.yuanyuan.common.Money> servicePrices(Facts facts) {
        List<PriceQueryApi.OfferQty> q = facts.offers().values().stream()
                .filter(o -> o.services() != null)
                .flatMap(o -> o.services().stream())
                .map(com.yuanyuan.product.api.OfferServiceView::serviceOfferId)
                .distinct()
                .map(id -> new PriceQueryApi.OfferQty(id, com.yuanyuan.common.Quantity.ONE))
                .toList();
        Map<Long, com.yuanyuan.common.Money> out = new java.util.HashMap<>();
        if (!q.isEmpty()) {
            prices.getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(q, clock.instant(), null, "WEB", false))
                    .forEach(v -> out.put(v.offerId(), v.unitPrice()));
        }
        return out;
    }
}
