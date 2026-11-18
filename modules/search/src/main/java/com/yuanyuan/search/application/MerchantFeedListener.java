package com.yuanyuan.search.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.product.ProductChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 商品 feed 增量（平台 SPI 计划 K4；评审页 A7 不可售联动）：独立消费者名 search.merchant-feed，与索引、sitemap 分开去重。
 * 只写 merchant_feed_item，文件由 worker 定期生成；开关关闭时直接返回（不登记 consumed_event、不写表；打开后首次生成与每日校正会补齐）。
 */
@Component
class MerchantFeedListener {

    static final String CONSUMER = "search.merchant-feed";

    private final ConsumedEventGuard guard;
    private final MerchantFeedService feed;

    MerchantFeedListener(ConsumedEventGuard guard, MerchantFeedService feed) {
        this.guard = guard;
        this.feed = feed;
    }

    @ApplicationModuleListener
    void on(ProductChanged event) {
        if (feed.enabled() && guard.firstTime(event.eventId(), CONSUMER)) {
            feed.onProduct(event.productId());
        }
    }

    @ApplicationModuleListener
    void on(OfferChanged event) {
        if (feed.enabled() && guard.firstTime(event.eventId(), CONSUMER)) {
            feed.onOffer(event.offerId());
        }
    }

    @ApplicationModuleListener
    void on(PriceChanged event) {
        if (feed.enabled() && guard.firstTime(event.eventId(), CONSUMER)) {
            feed.onOffer(event.offerId());
        }
    }

    @ApplicationModuleListener
    void on(StockChanged event) {
        if (feed.enabled() && guard.firstTime(event.eventId(), CONSUMER)) {
            feed.onOffer(event.offerId());
        }
    }
}
