package com.yuanyuan;

import com.yuanyuan.common.CursorPage;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.search.application.SearchCatalogSource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 并行切片的临时替身（切片 4 搜索与 CMS）：商品 / 价格 / 库存的实现由切片 2 提供，合并前让所有 @SpringBootTest 能启动。
 * 合并后由主代码中的实现替代（@ConditionalOnMissingBean），届时删除本类。搜索集成测试另有自己的 @Primary 替身，不依赖这里。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsSearch {

    @Bean
    @ConditionalOnMissingBean
    SearchCatalogSource pendingSearchCatalogSource() {
        return new SearchCatalogSource() {
            @Override
            public List<ProductForIndex> getProductsForIndex(java.util.Collection<Long> productIds) {
                return List.of();
            }

            @Override
            public CursorPage<Long> listIndexableProductIds(String cursor, int limit) {
                return new CursorPage<>(List.of(), null);
            }

            @Override
            public List<FrontendCategory> frontendCategories() {
                return List.of();
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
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
                return Map.of();
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    StockQueryApi pendingStockQueryApi() {
        return offerIds -> List.of();
    }
}
