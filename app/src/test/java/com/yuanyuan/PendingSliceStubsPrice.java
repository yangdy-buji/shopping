package com.yuanyuan;

import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.application.price.PricedOfferLookup;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 并行切片的临时测试替身（价格切片）：offer 子域（PricedOfferLookup）与库存（StockQueryApi）的实现在同事的分支上，
 * 本分支用可控替身让所有 @SpringBootTest 能启动。合并后删除本类。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsPrice {

    @Bean
    @ConditionalOnMissingBean(PricedOfferLookup.class)
    PricedOfferStub pricedOfferStub() {
        return new PricedOfferStub();
    }

    @Bean
    @ConditionalOnMissingBean(StockQueryApi.class)
    StockStub stockStub() {
        return new StockStub();
    }

    /** 可预置的 offer 摘要。 */
    public static class PricedOfferStub implements PricedOfferLookup {
        private final Map<Long, PricedOffer> offers = new ConcurrentHashMap<>();

        public void put(PricedOffer offer) {
            offers.put(offer.offerId(), offer);
        }

        @Override
        public Map<Long, PricedOffer> find(Collection<Long> offerIds) {
            Map<Long, PricedOffer> out = new LinkedHashMap<>();
            for (Long id : offerIds) {
                PricedOffer o = offers.get(id);
                if (o != null) {
                    out.put(id, o);
                }
            }
            return out;
        }

        @Override
        public Map<Long, PricedOffer> findByProducts(Collection<Long> productIds) {
            Map<Long, PricedOffer> out = new LinkedHashMap<>();
            offers.values().stream()
                    .filter(o -> o.productId() != null && productIds.contains(o.productId()))
                    .forEach(o -> out.put(o.offerId(), o));
            return out;
        }
    }

    /** 可预置有货状态；未预置的 offer 不在结果中（与服务类 offer 一样只看在售状态）。 */
    public static class StockStub implements StockQueryApi {
        private final Map<Long, Boolean> inStock = new ConcurrentHashMap<>();

        public void put(long offerId, boolean available) {
            inStock.put(offerId, available);
        }

        @Override
        public List<OfferStockView> batchGetStock(List<Long> offerIds) {
            return offerIds.stream()
                    .filter(inStock::containsKey)
                    .map(id -> new OfferStockView(
                            id,
                            0,
                            inStock.get(id) ? BigDecimal.TEN : BigDecimal.ZERO,
                            BigDecimal.ZERO,
                            inStock.get(id),
                            List.of()))
                    .toList();
        }
    }
}
