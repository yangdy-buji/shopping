package com.yuanyuan;

import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 并行切片的临时替身（价格与库存由同事在另外的分支实现）：只为让所有 @SpringBootTest 能启动——一律“无价、无货”。
 * 需要控制有价有货的测试（CatalogFlowIntegrationTest）自带 @Primary 替身，不依赖本类。合并价格与库存实现后删除本类。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsCatalog {

    @Bean
    @ConditionalOnMissingBean(PriceQueryApi.class)
    PriceQueryApi pendingPriceQueryApi() {
        return new PriceQueryApi() {
            @Override
            public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
                return List.of();
            }

            @Override
            public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
                return Map.of();
            }

            @Override
            public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
                return offerIds.stream().distinct().collect(Collectors.toMap(Function.identity(), id -> false));
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(StockQueryApi.class)
    StockQueryApi pendingStockQueryApi() {
        return offerIds -> offerIds.stream()
                .map(id -> new StockQueryApi.OfferStockView(id, 0, BigDecimal.ZERO, BigDecimal.ZERO, false, List.of()))
                .toList();
    }
}
