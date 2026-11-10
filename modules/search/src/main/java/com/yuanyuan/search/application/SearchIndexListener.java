package com.yuanyuan.search.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.EntityTagChanged;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.events.product.ReviewPublished;
import com.yuanyuan.events.product.ReviewRemoved;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 增量同步（搜索与导购“数据同步”）：商品、offer、价格、库存事件都取出 productId 后按产品重建文档。
 * 按 eventId 幂等；写索引失败抛出异常，事件发布登记保持未完成，由 worker 补投。
 */
@Component
class SearchIndexListener {

    static final String CONSUMER = "search.reindex-product";
    private static final String PRODUCT = "PRODUCT";
    private static final String OFFER = "OFFER";

    private final ConsumedEventGuard guard;
    private final ProductIndexer indexer;
    private final SearchCatalogSource source;

    SearchIndexListener(ConsumedEventGuard guard, ProductIndexer indexer, SearchCatalogSource source) {
        this.guard = guard;
        this.indexer = indexer;
        this.source = source;
    }

    /** 评分按款汇总：评价发布 / 下线后重建该款全部产品的文档（迭代 5 切片 5B）。 */
    @ApplicationModuleListener
    void on(ReviewPublished event) {
        reindexFamily(event.eventId(), event.familyId(), event.productId());
    }

    @ApplicationModuleListener
    void on(ReviewRemoved event) {
        reindexFamily(event.eventId(), event.familyId(), event.productId());
    }

    private void reindexFamily(String eventId, long familyId, long productId) {
        if (!guard.firstTime(eventId, CONSUMER)) {
            return;
        }
        java.util.List<Long> ids = source.productIdsOfFamily(familyId);
        for (Long id : ids.isEmpty() ? java.util.List.of(productId) : ids) {
            indexer.reindex(id);
        }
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

    /**
     * 标签增量（专题“模型扩展与打标”§5，变更 iteration-5 #482）：TAG / UNTAG / EXPIRE 都按产品重建 ext_tags。订单侧标签与搜索无关。
     * OfferChanged(EDITED, tags) 本来也会重建，这里保证产品标等没有 offer 变更时同样生效。
     */
    @ApplicationModuleListener
    void on(EntityTagChanged event) {
        if (PRODUCT.equals(event.entityType())) {
            reindex(event.eventId(), Long.parseLong(event.entityId()));
        } else if (OFFER.equals(event.entityType())) {
            if (guard.firstTime(event.eventId(), CONSUMER)) {
                source.productIdOfOffer(Long.parseLong(event.entityId())).ifPresent(indexer::reindex);
            }
        }
    }

    private void reindex(String eventId, long productId) {
        if (guard.firstTime(eventId, CONSUMER)) {
            indexer.reindex(productId);
        }
    }
}
