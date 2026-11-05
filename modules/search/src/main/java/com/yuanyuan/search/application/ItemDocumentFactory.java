package com.yuanyuan.search.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.api.PriceQueryApi.ProductPriceSummaryView;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.ItemDocument;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 可索引判定与文档组装（纯函数）。不进索引的情况（返回空 → 删除文档）：
 * 产品不存在或非 ACTIVE（RETIRED / BLOCKED 等）；服务类产品；没有“在售、非 gift_only、可搜索”的 offer；没有有效价格。
 */
public final class ItemDocumentFactory {

    static final String ACTIVE = "ACTIVE";
    static final String SERVICE = "SERVICE";
    private static final int MIN_REVIEWS_FOR_RATING = 5;

    private ItemDocumentFactory() {}

    /**
     * 联想词源“商品标题分词”：completion 只能从输入开头匹配，所以追加从标题第 2 个词起的片段（最多 4 个词、最多 6 段），
     * 输入 "mug" 也能联想到 "Steel Mug 20oz" 的 "Mug 20oz"。太短的词（小于 3 个字符）不作片段开头。
     */
    static List<String> titleTails(String title) {
        if (title == null || title.isBlank()) {
            return List.of();
        }
        String[] words = title.strip().split("\\s+");
        List<String> out = new ArrayList<>();
        for (int i = 1; i < words.length && out.size() < 6; i++) {
            if (words[i].length() >= 3) {
                out.add(String.join(" ", java.util.Arrays.copyOfRange(words, i, Math.min(i + 4, words.length))));
            }
        }
        return out;
    }

    public static List<OfferForIndex> eligibleOffers(ProductForIndex p) {
        if (p == null || !ACTIVE.equals(p.status()) || SERVICE.equals(p.productType()) || p.offers() == null) {
            return List.of();
        }
        return p.offers().stream().filter(o -> !o.giftOnly() && o.searchable()).toList();
    }

    /**
     * @param stock offerId → 库存汇总；缺失的 offer 视为无货
     */
    public static Optional<ItemDocument> build(
            ProductForIndex p, ProductPriceSummaryView price, Map<Long, OfferStockView> stock, CategoryTree tree) {
        return build(p, price, stock, tree, null);
    }

    /** @param rating 款级评分（评价按款汇总，迭代 5 切片 5B）；为空表示没有评价 */
    public static Optional<ItemDocument> build(
            ProductForIndex p,
            ProductPriceSummaryView price,
            Map<Long, OfferStockView> stock,
            CategoryTree tree,
            SearchCatalogSource.Rating rating) {
        return build(p, price, stock, tree, rating, Map.of());
    }

    /** @param sales offer 近 30 天净销量；文档取该产品可索引 offer 之和（变更 iteration-5 #339） */
    public static Optional<ItemDocument> build(
            ProductForIndex p,
            ProductPriceSummaryView price,
            Map<Long, OfferStockView> stock,
            CategoryTree tree,
            SearchCatalogSource.Rating rating,
            Map<Long, Long> sales) {
        List<OfferForIndex> offers = eligibleOffers(p);
        if (offers.isEmpty() || price == null || price.minPrice() == null) {
            return Optional.empty();
        }
        boolean inStock = offers.stream().map(o -> stock.get(o.offerId())).anyMatch(s -> s != null && s.inStock());
        OfferForIndex representative = offers.stream()
                .filter(o -> o.offerId() == price.lowestOfferId())
                .findFirst()
                .orElse(offers.getFirst());
        Instant firstOnShelf = offers.stream()
                .map(OfferForIndex::firstOnShelfAt)
                .filter(Objects::nonNull)
                .min(Instant::compareTo)
                .orElse(null);
        List<ItemDocument.Attr> attrs = p.searchableAttrs() == null
                ? List.of()
                : p.searchableAttrs().stream()
                        .map(a -> new ItemDocument.Attr(a.attrId(), a.attrName(), a.valueId(), a.value(), a.numValue()))
                        .toList();
        List<String> suggest = new ArrayList<>();
        addIfText(suggest, p.title());
        addIfText(suggest, p.brandName());
        suggest.addAll(titleTails(p.title()));
        int reviewCount = rating == null ? 0 : rating.count();
        BigDecimal ratingAvg = rating == null || rating.count() == 0 ? null : rating.average();
        return Optional.of(new ItemDocument(
                p.productId(),
                p.familyId(),
                p.title(),
                p.gtin(),
                p.modelNumber(),
                p.brandId(),
                p.brandName(),
                p.categoryPath() == null ? List.of() : List.copyOf(p.categoryPath()),
                tree.frontendIdsFor(p.categoryPath()),
                attrs,
                amount(price.minPrice()),
                amount(price.maxPrice() == null ? price.minPrice() : price.maxPrice()),
                amount(price.minStrike()),
                price.offerCount() > 0 ? price.offerCount() : offers.size(),
                distinct(offers.stream().map(OfferForIndex::sellerId).toList()),
                price.lowestOfferId() > 0 ? price.lowestOfferId() : representative.offerId(),
                inStock,
                distinct(offers.stream()
                        .map(OfferForIndex::fulfillmentType)
                        .filter(Objects::nonNull)
                        .toList()),
                offers.stream().anyMatch(OfferForIndex::hasInstallService),
                distinct(offers.stream()
                        .flatMap(o -> o.deliveryModes() == null
                                ? java.util.stream.Stream.<DeliveryBy>empty()
                                : o.deliveryModes().stream())
                        .toList()),
                offers.stream()
                        .mapToLong(o -> sales.getOrDefault(o.offerId(), 0L))
                        .sum(),
                ratingAvg,
                reviewCount,
                ratingSort(ratingAvg, reviewCount),
                List.of(),
                extTags(offers),
                representative.priceHidden(),
                p.slug(),
                p.bulletPoints() == null ? List.of() : List.copyOf(p.bulletPoints()),
                p.mainImage(),
                firstOnShelf,
                suggest));
    }

    /** 可索引 offer 的标签并集（快照已含产品标，排序保证文档确定）。按标签筛选时再按定义决定买家能用哪些。 */
    private static List<String> extTags(List<OfferForIndex> offers) {
        return offers.stream()
                .flatMap(o -> o.tags() == null ? java.util.stream.Stream.<String>empty() : o.tags().stream())
                .distinct()
                .sorted()
                .toList();
    }

    static BigDecimal ratingSort(BigDecimal ratingAvg, int reviewCount) {
        return ratingAvg == null || reviewCount < MIN_REVIEWS_FOR_RATING ? BigDecimal.ZERO : ratingAvg;
    }

    private static BigDecimal amount(Money m) {
        return m == null ? null : m.amount();
    }

    private static <T> List<T> distinct(List<T> values) {
        Set<T> set = new LinkedHashSet<>(values);
        return List.copyOf(set);
    }

    private static void addIfText(List<String> out, String s) {
        if (s != null && !s.isBlank()) {
            out.add(s.trim());
        }
    }
}
