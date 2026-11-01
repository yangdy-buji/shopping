package fixture.modulith.eventcycle.product;

import fixture.modulith.eventcycle.inventory.api.StockQuery;

/** 商品 → 库存（只读）：上架前置条件校验（总纲 §3 调用矩阵）。 */
public class ProductService {
    private final StockQuery stock;

    ProductService(StockQuery stock) {
        this.stock = stock;
    }

    boolean canList(long offerId) {
        return stock.available(offerId) > 0;
    }
}
