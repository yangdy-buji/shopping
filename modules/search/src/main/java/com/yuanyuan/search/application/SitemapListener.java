package com.yuanyuan.search.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.ProductChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * sitemap 增量（设计：按 ProductChanged / OfferChanged 增量维护）。独立的消费者名：与 search.reindex-product 分开去重，
 * 否则同一事件会被另一个监听器的幂等守卫挡掉。只写 sitemap_entry，文件由 worker 定期生成。
 */
@Component
class SitemapListener {

    static final String CONSUMER = "search.sitemap";

    private final ConsumedEventGuard guard;
    private final SitemapService sitemap;

    SitemapListener(ConsumedEventGuard guard, SitemapService sitemap) {
        this.guard = guard;
        this.sitemap = sitemap;
    }

    @ApplicationModuleListener
    void on(ProductChanged event) {
        if (guard.firstTime(event.eventId(), CONSUMER)) {
            sitemap.onProduct(event.productId(), true);
        }
    }

    @ApplicationModuleListener
    void on(OfferChanged event) {
        if (event.productId() != null && guard.firstTime(event.eventId(), CONSUMER)) {
            sitemap.onProduct(event.productId(), false);
        }
    }
}
