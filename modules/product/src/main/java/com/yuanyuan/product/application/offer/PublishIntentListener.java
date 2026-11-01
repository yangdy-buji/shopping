package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.PriceChanged;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * publish_intent 自动上架：设价（PriceChanged）、入库（StockChanged 变为有货）后，前置条件一满足即上架。
 * 监听器自带新事务，按 eventId 去重（consumed_event）。
 */
@Component
class PublishIntentListener {

    private final OfferShelfService shelf;
    private final ConsumedEventGuard guard;

    PublishIntentListener(OfferShelfService shelf, ConsumedEventGuard guard) {
        this.shelf = shelf;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(PriceChanged event) {
        if (!guard.firstTime(event.eventId(), "product.publishIntent.price")) {
            return;
        }
        shelf.tryAutoPublish(event.offerId());
    }

    @ApplicationModuleListener
    void on(StockChanged event) {
        if (!event.inStock() || !guard.firstTime(event.eventId(), "product.publishIntent.stock")) {
            return;
        }
        shelf.tryAutoPublish(event.offerId());
    }
}
