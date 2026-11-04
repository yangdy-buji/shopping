package com.yuanyuan.product.application.offer;

import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.user.api.StockAlertProductSource;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 到货通知发送前的商品信息（用户模块的依赖倒置接口，切片 U1，变更 iteration-5 #204）：当前标题、地址，以及这个 offer 现在能不能买。 */
@Component
class StockAlertProductAdapter implements StockAlertProductSource {

    private final ProductBuyerApi products;
    private final OfferMapper offers;

    StockAlertProductAdapter(ProductBuyerApi products, OfferMapper offers) {
        this.products = products;
        this.offers = offers;
    }

    @Override
    public Optional<AlertProduct> find(long offerId, long productId) {
        return products.batchGetCards(List.of(productId)).stream().findFirst().map(card -> {
            OfferRow offer = offers.selectById(offerId);
            boolean offerOnSale = offer != null
                    && OfferStatus.ON_SHELF.name().equals(offer.status)
                    && !Boolean.TRUE.equals(offer.giftOnly);
            return new AlertProduct(card.title(), card.url(), offerOnSale && card.status() == ProductStatus.ACTIVE);
        });
    }
}
