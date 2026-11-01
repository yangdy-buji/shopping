package com.yuanyuan.search.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.product.ProductChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 增量同步（搜索与导购“数据同步”）：商品、offer、价格、库存事件都取出 productId 后按产品重建文档。
 * 按 eventId 幂等；写索引失败抛出异常，事件发布登记保持未完成，由 worker 补投。
 */
@Component
class SearchIndexListener {

    static final String CONSUMER = "search.reindex-product";

    private final ConsumedEventGuard guard;
    private final ProductIndexer indexer;

    SearchIndexListener(ConsumedEventGuard guard, ProductIndexer indexer) {
        this.guard = guard;
        this.indexer = indexer;
    }

    @ApplicationModuleListener
    void on(ProductChanged event) {
        reindex(event.eventId(), event.productId());
    }

    @ApplicationModuleListener
    void on(OfferChanged event) {
        // 待审核产品的 offer 还没有 productId，不影响索引
        if (event.productId() != null) {
            reindex(event.eventId(), event.productId());
        }
    }

    @ApplicationModuleListener
    void on(PriceChanged event) {
        reindex(event.eventId(), event.productId());
    }

    @ApplicationModuleListener
    void on(StockChanged event) {
        reindex(event.eventId(), event.productId());
    }

    private void reindex(String eventId, long productId) {
        if (guard.firstTime(eventId, CONSUMER)) {
            indexer.reindex(productId);
        }
    }
}
