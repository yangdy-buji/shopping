package fixture.modulith.eventcontract.product;

import fixture.modulith.eventcontract.events.product.OfferChanged;
import fixture.modulith.eventcontract.inventory.api.StockQuery;
import org.springframework.context.ApplicationEventPublisher;

/** 商品 → 库存（只读）做上架校验，同时发布 OfferChanged；事件定义在契约库中。 */
public class ProductService {
    private final StockQuery stock;
    private final ApplicationEventPublisher events;

    ProductService(StockQuery stock, ApplicationEventPublisher events) {
        this.stock = stock;
        this.events = events;
    }

    boolean list(long offerId) {
        if (stock.available(offerId) <= 0) {
            return false;
        }
        events.publishEvent(new OfferChanged(offerId));
        return true;
    }
}
