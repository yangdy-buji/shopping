package com.yuanyuan;

import com.yuanyuan.common.Money;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 并行切片的临时替身（价格与库存由同事在另外的分支实现）：让所有 @SpringBootTest 能启动，并让商品集成测试控制“有价 / 有货”。
 * 合并价格与库存实现后删除本类。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsCatalog {

    @Bean
    @ConditionalOnMissingBean(PriceQueryApi.class)
    StubPrices stubPriceQueryApi() {
        return new StubPrices();
    }

    @Bean
    @ConditionalOnMissingBean(StockQueryApi.class)
    StubStock stubStockQueryApi() {
        return new StubStock();
    }

    /** 有效价格替身：priced 中的 offer 视为有价（单价 19.99）。 */
    public static class StubPrices implements PriceQueryApi {
        public final Set<Long> priced = ConcurrentHashMap.newKeySet();

        @Override
        public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
            return query.items().stream()
                    .filter(i -> priced.contains(i.offerId()))
                    .map(i -> new EffectivePriceView(
                            i.offerId(),
                            0,
                            Money.usd("19.99"),
                            Money.usd("19.99"),
                            "LIST",
                            1,
                            null,
                            "NONE",
                            null,
                            null))
                    .toList();
        }

        @Override
        public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
            return Map.of();
        }

        @Override
        public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
            return offerIds.stream().distinct().collect(Collectors.toMap(Function.identity(), priced::contains));
        }
    }

    /** 库存替身：inStock 中的 offer 视为有货。 */
    public static class StubStock implements StockQueryApi {
        public final Set<Long> inStock = ConcurrentHashMap.newKeySet();

        @Override
        public List<OfferStockView> batchGetStock(List<Long> offerIds) {
            return offerIds.stream()
                    .map(id -> {
                        boolean has = inStock.contains(id);
                        BigDecimal qty = has ? BigDecimal.TEN : BigDecimal.ZERO;
                        return new OfferStockView(id, 0, qty, BigDecimal.ZERO, has, List.of());
                    })
                    .toList();
        }
    }
}
