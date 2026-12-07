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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 增量同步（搜索与导购“数据同步”）：商品、offer、价格、库存事件都取出 productId 后按产品重建文档。
 * 按 eventId 幂等；写索引失败抛出异常，事件发布登记保持未完成，由 worker 补投。
 *
 * <p>监听器不开事务（全局 review H5，变更 iteration-5 #818）：重建要回查数据库再写 OpenSearch，原先整段包在监听器事务里，
 * OpenSearch 慢或不可用时每个在跑的监听器都占着一个数据库连接等网络。现在的顺序是：先查是否消费过 → 事务外重建 →
 * 成功后用一个短事务登记消费。重建是幂等的（按产品整篇重写，external version 防旧数据覆盖新数据），
 * 所以“写成功但登记前进程退出”只会在补投时多重建一次。
 */
@Component
class SearchIndexListener {

    static final String CONSUMER = "search.reindex-product";
    private static final String PRODUCT = "PRODUCT";
    private static final String OFFER = "OFFER";

    private final ConsumedEventGuard guard;
    private final ProductIndexer indexer;
    private final SearchCatalogSource source;
    private final TransactionTemplate tx;

    SearchIndexListener(
            ConsumedEventGuard guard,
            ProductIndexer indexer,
            SearchCatalogSource source,
            PlatformTransactionManager txManager) {
        this.tx = new TransactionTemplate(txManager);
        this.guard = guard;
        this.indexer = indexer;
        this.source = source;
    }

    /** 评分按款汇总：评价发布 / 下线后重建该款全部产品的文档（迭代 5 切片 5B）。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ReviewPublished event) {
        reindexFamily(event.eventId(), event.familyId(), event.productId());
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ReviewRemoved event) {
        reindexFamily(event.eventId(), event.familyId(), event.productId());
    }

    private void reindexFamily(String eventId, long familyId, long productId) {
        once(eventId, () -> {
            java.util.List<Long> ids = source.productIdsOfFamily(familyId);
            for (Long id : ids.isEmpty() ? java.util.List.of(productId) : ids) {
                indexer.reindex(id);
            }
        });
    }

    /** 没消费过才执行；执行成功后登记消费（短事务）。执行抛异常则不登记，事件保持未完成等补投。 */
    private void once(String eventId, Runnable work) {
        if (guard.consumed(eventId, CONSUMER)) {
            return;
        }
        work.run();
        tx.executeWithoutResult(st -> guard.firstTime(eventId, CONSUMER));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ProductChanged event) {
        reindex(event.eventId(), event.productId());
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OfferChanged event) {
        // 待审核产品的 offer 还没有 productId，不影响索引
        if (event.productId() != null) {
            reindex(event.eventId(), event.productId());
        }
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PriceChanged event) {
        reindex(event.eventId(), event.productId());
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(StockChanged event) {
        reindex(event.eventId(), event.productId());
    }

    /**
     * 标签增量（专题“模型扩展与打标”§5，变更 iteration-5 #482）：TAG / UNTAG / EXPIRE 都按产品重建 ext_tags。订单侧标签与搜索无关。
     * OfferChanged(EDITED, tags) 本来也会重建，这里保证产品标等没有 offer 变更时同样生效。
     */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(EntityTagChanged event) {
        if (PRODUCT.equals(event.entityType())) {
            reindex(event.eventId(), Long.parseLong(event.entityId()));
        } else if (OFFER.equals(event.entityType())) {
            once(
                    event.eventId(),
                    () -> source.productIdOfOffer(Long.parseLong(event.entityId()))
                            .ifPresent(indexer::reindex));
        }
    }

    private void reindex(String eventId, long productId) {
        once(eventId, () -> indexer.reindex(productId));
    }
}
