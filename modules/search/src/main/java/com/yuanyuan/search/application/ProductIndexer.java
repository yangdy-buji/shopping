package com.yuanyuan.search.application;

import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.ProductPriceSummaryView;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.ItemDocument;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 按产品重建索引文档：所有事件都归并到这一个动作（不使用事件体中的数据，从根上避免乱序）。
 * 回查商品数据源、PriceQueryApi.getProductPriceSummaries 与 StockQueryApi.batchGetStock 后整篇重写；不可索引则删除。
 */
@Component
public class ProductIndexer {

    private final SearchCatalogSource source;
    private final PriceQueryApi prices;
    private final StockQueryApi stocks;
    private final CategoryCache categories;
    private final ItemIndexStore store;
    private final Clock clock;
    private final SearchMetrics metrics;

    public ProductIndexer(
            SearchCatalogSource source,
            PriceQueryApi prices,
            StockQueryApi stocks,
            CategoryCache categories,
            ItemIndexStore store,
            Clock clock,
            SearchMetrics metrics) {
        this.source = source;
        this.prices = prices;
        this.stocks = stocks;
        this.categories = categories;
        this.store = store;
        this.clock = clock;
        this.metrics = metrics;
    }

    /** 重建一个产品的文档（写到全部物理索引）。 */
    public void reindex(long productId) {
        // external version 取回查开始时刻：较早回查到的旧数据不能覆盖较新的写入
        long version = clock.millis();
        Optional<ItemDocument> doc = build(List.of(productId)).stream()
                .filter(d -> d.productId() == productId)
                .findFirst();
        try {
            store.put(productId, doc.orElse(null), version);
        } catch (RuntimeException e) {
            // 磁盘水位时 OpenSearch 回 403：异常照常抛出（事件保持未完成，补投重试），这里只留下可告警的计数
            metrics.indexWriteFailed(SearchMetrics.WRITE_INCREMENTAL);
            throw e;
        }
    }

    /** 批量组装可索引的文档（全量重建与单个重建共用）；不可索引的产品不在结果中。 */
    public List<ItemDocument> build(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        List<ProductForIndex> products = source.getProductsForIndex(productIds);
        List<Long> candidates = new ArrayList<>();
        List<Long> offerIds = new ArrayList<>();
        for (ProductForIndex p : products) {
            List<OfferForIndex> offers = ItemDocumentFactory.eligibleOffers(p);
            if (!offers.isEmpty()) {
                candidates.add(p.productId());
                offers.forEach(o -> offerIds.add(o.offerId()));
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        Map<Long, ProductPriceSummaryView> summaries = prices.getProductPriceSummaries(candidates);
        Map<Long, OfferStockView> stock = new HashMap<>();
        for (OfferStockView s : stocks.batchGetStock(offerIds)) {
            stock.put(s.offerId(), s);
        }
        CategoryTree tree = categories.tree();
        Map<Long, SearchCatalogSource.Rating> ratings = source.ratings(products.stream()
                .filter(p -> candidates.contains(p.productId()))
                .map(ProductForIndex::familyId)
                .distinct()
                .toList());
        Map<Long, Long> sales = source.recentSales(offerIds);
        List<ItemDocument> docs = new ArrayList<>();
        for (ProductForIndex p : products) {
            if (candidates.contains(p.productId())) {
                ItemDocumentFactory.build(
                                p, summaries.get(p.productId()), stock, tree, ratings.get(p.familyId()), sales)
                        .ifPresent(docs::add);
            }
        }
        return docs;
    }
}
