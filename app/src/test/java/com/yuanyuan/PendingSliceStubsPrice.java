package com.yuanyuan;

import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.application.price.PricedOfferLookup;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 并行切片的临时启动替身（价格切片）：offer 子域（PricedOfferLookup）与库存（StockQueryApi）的实现在同事的分支上，
 * 本分支用空实现让所有 @SpringBootTest 能启动；已有真实实现时不生效。PriceFlowIntegrationTest 自带可控替身，不依赖本类。
 * 合并后删除本类。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsPrice {

    @Bean
    @ConditionalOnMissingBean(PricedOfferLookup.class)
    PricedOfferLookup pendingPricedOfferLookup() {
        return new PricedOfferLookup() {
            @Override
            public Map<Long, PricedOffer> find(Collection<Long> offerIds) {
                return Map.of();
            }

            @Override
            public Map<Long, PricedOffer> findByProducts(Collection<Long> productIds) {
                return Map.of();
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(StockQueryApi.class)
    StockQueryApi pendingStockQueryApi() {
        return offerIds -> List.of();
    }
}
