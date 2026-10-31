package fixture.modulith.eventcycle.inventory;

import fixture.modulith.eventcycle.product.api.event.OfferChanged;
import org.springframework.modulith.events.ApplicationModuleListener;

/** 库存订阅 OfferChanged(CREATED) 初始化库存行（总纲 §3）。 */
class OfferListener {
    @ApplicationModuleListener
    void on(OfferChanged event) {}
}
