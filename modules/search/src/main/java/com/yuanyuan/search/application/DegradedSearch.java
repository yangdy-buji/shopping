package com.yuanyuan.search.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchApi.SearchResultView;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.domain.ItemDocument;
import com.yuanyuan.search.domain.PromotionScopeFilter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * OpenSearch 不可用时的降级查询（非功能与安全基线 §4，落地 iteration-1 #71）：商品模块按标题词前缀与后台类目给出候选 productId，
 * 再走建索引同一套组装 {@link ProductIndexer#build}，所以 gift_only、不可搜索标签、隐藏价格、无价格的判定与正常搜索一致，不会把隐价商品的价格露出来。
 *
 * <p>不支持分面、相关度与深分页：候选上限 {@link #MAX_CANDIDATES}，同时只放 {@link #MAX_CONCURRENT} 个降级查询，防止把压力转移到 MySQL；
 * 超过并发上限返回 SEARCH_UNAVAILABLE。其余筛选在候选集内存过滤。
 */
@Component
public class DegradedSearch {

    private static final Logger log = LoggerFactory.getLogger(DegradedSearch.class);
    static final int MAX_CANDIDATES = 200;
    static final int MAX_CONCURRENT = 8;

    private final SearchCatalogSource source;
    private final ProductIndexer indexer;
    private final Semaphore permits = new Semaphore(MAX_CONCURRENT);

    public DegradedSearch(SearchCatalogSource source, ProductIndexer indexer) {
        this.source = source;
        this.indexer = indexer;
    }

    SearchResultView search(
            SearchQuery q, String keyword, Collection<Long> backendCategoryIds, Collection<Long> hiddenFamilyIds) {
        return search(q, keyword, backendCategoryIds, hiddenFamilyIds, null);
    }

    /**
     * @param promotion 活动商品筛选（变更 iteration-5 #760）：在候选集内用与 OpenSearch 同一判定过滤；候选仍按关键词与类目取（上限 200），
     *     降级结果本就可能不完整
     */
    SearchResultView search(
            SearchQuery q,
            String keyword,
            Collection<Long> backendCategoryIds,
            Collection<Long> hiddenFamilyIds,
            PromotionScopeFilter promotion) {
        if (!permits.tryAcquire()) {
            throw new BizException(SearchError.SEARCH_UNAVAILABLE);
        }
        try {
            if (backendCategoryIds != null && backendCategoryIds.isEmpty()) {
                return view(q, List.of(), 0);
            }
            List<Long> ids = source.searchCandidates(keyword, backendCategoryIds, MAX_CANDIDATES);
            List<ItemDocument> docs = indexer.build(ids).stream()
                    .filter(d -> matches(d, q))
                    .filter(d -> promotion == null || promotion.matches(d))
                    .filter(d -> hiddenFamilyIds == null || !hiddenFamilyIds.contains(d.familyId()))
                    .toList();
            List<ItemCardView> cards = cards(docs, q.sort());
            int from = (q.page() - 1) * q.size();
            List<ItemCardView> page =
                    from >= cards.size() ? List.of() : cards.subList(from, Math.min(from + q.size(), cards.size()));
            return view(q, page, cards.size());
        } catch (RuntimeException e) {
            log.error("degraded search failed: {}", e.getClass().getSimpleName());
            throw new BizException(SearchError.SEARCH_UNAVAILABLE);
        } finally {
            permits.release();
        }
    }

    private static SearchResultView view(SearchQuery q, List<ItemCardView> items, long total) {
        return new SearchResultView(total, q.page(), q.size(), items, List.of(), false, null, null, true);
    }

    static boolean matches(ItemDocument d, SearchQuery q) {
        if (q.brandIds() != null
                && !q.brandIds().isEmpty()
                && (d.brandId() == null || !q.brandIds().contains(d.brandId()))) {
            return false;
        }
        if (q.minPrice() != null && d.minPrice().compareTo(q.minPrice()) < 0) {
            return false;
        }
        if (q.maxPrice() != null && d.minPrice().compareTo(q.maxPrice()) > 0) {
            return false;
        }
        if (q.inStockOnly() && !d.inStock()) {
            return false;
        }
        if (q.fulfillmentType() != null
                && d.fulfillmentTypes().stream().map(FulfillmentType::name).noneMatch(q.fulfillmentType()::equals)) {
            return false;
        }
        if (q.deliveryBy() != null
                && d.deliveryModes().stream().map(DeliveryBy::name).noneMatch(q.deliveryBy()::equals)) {
            return false;
        }
        if (q.tags() != null && !d.extTags().containsAll(q.tags())) {
            return false;
        }
        if (q.attrFilters() != null) {
            for (Map.Entry<Long, List<Long>> e : q.attrFilters().entrySet()) {
                if (e.getValue() == null || e.getValue().isEmpty()) {
                    continue;
                }
                boolean hit = d.attrs().stream()
                        .anyMatch(a -> a.attrId() == e.getKey()
                                && a.valueId() != null
                                && e.getValue().contains(a.valueId()));
                if (!hit) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 按款折叠（代表变体：有货 → 低价 → product_id，与正常搜索相同），再按请求的排序。 */
    static List<ItemCardView> cards(List<ItemDocument> docs, SortType sort) {
        Comparator<ItemDocument> representative = Comparator.comparing((ItemDocument d) -> !d.inStock())
                .thenComparing(ItemDocument::minPrice)
                .thenComparing(ItemDocument::productId);
        Map<Long, List<ItemDocument>> byFamily = new LinkedHashMap<>();
        docs.forEach(d ->
                byFamily.computeIfAbsent(d.familyId(), k -> new ArrayList<>()).add(d));
        List<Map.Entry<ItemDocument, Integer>> reps = new ArrayList<>();
        byFamily.values()
                .forEach(group ->
                        reps.add(Map.entry(group.stream().min(representative).orElseThrow(), group.size())));
        Comparator<Map.Entry<ItemDocument, Integer>> order = switch (sort == null ? SortType.RELEVANCE : sort) {
            case PRICE_ASC -> Comparator.comparing(e -> e.getKey().minPrice());
            case PRICE_DESC ->
                Comparator.comparing((Map.Entry<ItemDocument, Integer> e) ->
                                e.getKey().minPrice())
                        .reversed();
            case NEWEST ->
                Comparator.comparing(
                                (Map.Entry<ItemDocument, Integer> e) ->
                                        e.getKey().firstOnShelfTime(),
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .reversed();
            case RATING ->
                Comparator.comparing((Map.Entry<ItemDocument, Integer> e) ->
                                Objects.requireNonNullElse(e.getKey().ratingSort(), BigDecimal.ZERO))
                        .reversed();
            case SALES, RELEVANCE ->
                Comparator.comparingLong((Map.Entry<ItemDocument, Integer> e) ->
                                e.getKey().sales())
                        .reversed();
        };
        return reps.stream()
                .sorted(order.thenComparingLong(e -> e.getKey().productId()))
                .map(e -> card(e.getKey(), e.getValue()))
                .toList();
    }

    private static ItemCardView card(ItemDocument d, int variants) {
        boolean hidden = d.priceHidden();
        return new ItemCardView(
                d.productId(),
                d.familyId(),
                d.slug(),
                d.lowestOfferId(),
                d.title(),
                d.mainImage(),
                d.brandName(),
                hidden || d.minPrice() == null ? null : Money.of(d.minPrice(), SiteContext.currency()),
                hidden || d.minStrikePrice() == null ? null : Money.of(d.minStrikePrice(), SiteContext.currency()),
                hidden,
                d.offerCount(),
                variants,
                d.inStock(),
                d.hasInstallService(),
                d.tags() == null ? List.of() : d.tags(),
                d.fulfillmentTypes() == null
                        ? List.of()
                        : d.fulfillmentTypes().stream()
                                .map(FulfillmentType::name)
                                .toList());
    }
}
