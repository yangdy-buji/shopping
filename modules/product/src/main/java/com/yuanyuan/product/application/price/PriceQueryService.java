package com.yuanyuan.product.application.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import com.yuanyuan.product.domain.price.EffectivePrice;
import com.yuanyuan.product.domain.price.EffectivePriceResolver;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.ReferencePrice;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 取价（价格模型“有效价格的计算”）：按请求时刻现算，窗口按 at 判断。
 * 一期不做本地缓存（多实例下 PriceChanged 只在发布实例内投递，缓存会读到旧价；正确优先，见 CLAUDE.md），bypassCache 不影响结果。
 * 没有有效价的 offer 不出现在 getEffectivePrices 结果中；unitPricePerMeasure 需要产品净含量，PricedOffer 尚未提供，暂为空。
 */
@Service
@Transactional(readOnly = true)
class PriceQueryService implements PriceQueryApi {

    private final PriceStore store;
    private final PricedOffers offers;
    private final Clock clock;

    PriceQueryService(PriceStore store, PricedOffers offers, Clock clock) {
        this.store = store;
        this.offers = offers;
        this.clock = clock;
    }

    @Override
    public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
        if (query.items() == null || query.items().isEmpty()) {
            return List.of();
        }
        if (query.items().size() > PriceChangeService.MAX_ITEMS) {
            throw new BizException(PriceError.PRICE_TOO_MANY_ITEMS);
        }
        Instant at = query.at() == null ? clock.instant() : query.at();
        List<Long> ids =
                query.items().stream().map(OfferQty::offerId).distinct().toList();
        Map<Long, EffectivePrice> resolved = resolve(ids, at);
        List<EffectivePriceView> out = new ArrayList<>();
        for (Long id : ids) {
            EffectivePrice p = resolved.get(id);
            if (p != null) {
                out.add(view(p));
            }
        }
        return out;
    }

    @Override
    public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
        Map<Long, ProductPriceSummaryView> out = new LinkedHashMap<>();
        if (productIds == null || productIds.isEmpty()) {
            return out;
        }
        List<PricedOffer> onSale = offers.findByProducts(productIds).values().stream()
                .filter(o -> PricedOffers.ON_SHELF.equals(o.status()) && !o.giftOnly() && o.productId() != null)
                .toList();
        Map<Long, EffectivePrice> resolved =
                resolve(onSale.stream().map(PricedOffer::offerId).toList(), clock.instant());
        for (Long productId : productIds) {
            List<EffectivePrice> ps = onSale.stream()
                    .filter(o -> o.productId().equals(productId))
                    .map(o -> resolved.get(o.offerId()))
                    .filter(java.util.Objects::nonNull)
                    .toList();
            if (ps.isEmpty()) {
                continue;
            }
            EffectivePrice lowest = ps.getFirst();
            Money max = lowest.unitPrice();
            Money minStrike = null;
            for (EffectivePrice p : ps) {
                if (p.unitPrice().lessThan(lowest.unitPrice())
                        || p.unitPrice().compareTo(lowest.unitPrice()) == 0 && p.offerId() < lowest.offerId()) {
                    lowest = p;
                }
                max = max.max(p.unitPrice());
                if (p.strikePrice() != null) {
                    minStrike = minStrike == null ? p.strikePrice() : minStrike.min(p.strikePrice());
                }
            }
            out.put(
                    productId,
                    new ProductPriceSummaryView(
                            productId, lowest.unitPrice(), max, minStrike, lowest.offerId(), ps.size()));
        }
        return out;
    }

    @Override
    public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
        Map<Long, Boolean> out = new LinkedHashMap<>();
        if (offerIds == null || offerIds.isEmpty()) {
            return out;
        }
        Instant t = at == null ? clock.instant() : at;
        Map<Long, List<PriceLine>> lines = store.lines(offerIds, t);
        for (Long id : offerIds) {
            out.put(id, EffectivePriceResolver.hasEffectivePrice(lines.getOrDefault(id, List.of()), t));
        }
        return out;
    }

    /** 批量现算有效价；没有有效价的 offer 不在结果中。 */
    Map<Long, EffectivePrice> resolve(Collection<Long> offerIds, Instant at) {
        Map<Long, EffectivePrice> out = new LinkedHashMap<>();
        if (offerIds.isEmpty()) {
            return out;
        }
        Map<Long, List<OfferPriceRow>> rows = store.rows(offerIds, at);
        Map<Long, ReferencePrice> refs = store.references(rows.keySet());
        Map<Long, Long> versions = store.versions(rows.keySet());
        rows.forEach((offerId, rs) -> {
            Optional<EffectivePrice> p = EffectivePriceResolver.resolve(
                    offerId,
                    rs.getFirst().productId,
                    PriceStore.toLines(rs),
                    refs.get(offerId),
                    versions.getOrDefault(offerId, 0L),
                    at);
            p.ifPresent(v -> out.put(offerId, v));
        });
        return out;
    }

    private static EffectivePriceView view(EffectivePrice p) {
        return new EffectivePriceView(
                p.offerId(),
                p.productId(),
                p.unitPrice(),
                p.regularPrice(),
                p.source().code(),
                p.priceVersion(),
                p.strikePrice(),
                p.strikeType().code(),
                p.saleEndsAt(),
                null);
    }
}
