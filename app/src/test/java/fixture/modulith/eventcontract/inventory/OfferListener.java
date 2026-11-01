package fixture.modulith.eventcontract.inventory;

import fixture.modulith.eventcontract.events.product.OfferChanged;
import org.springframework.modulith.events.ApplicationModuleListener;

/** 库存订阅 OfferChanged，只依赖契约库，不依赖商品模块。 */
class OfferListener {
    @ApplicationModuleListener
    void on(OfferChanged event) {}
}
