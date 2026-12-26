package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.ProductSalesQueryApi;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 按 offer 的销量与销售额（平台 SPI 计划 X4；设计变更 platform-spi #661）。只读本模块的 order_item、trade_order、trade_order_dispute。 */
@Service
class ProductSalesQueryService implements ProductSalesQueryApi {

    private final JdbcClient jdbc;

    ProductSalesQueryService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<Long, OfferSales> salesByOffer(Collection<Long> offerIds, Instant from, Instant to) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        if (offerIds.size() > MAX_OFFERS
                || from == null
                || to == null
                || !from.isBefore(to)
                || Duration.between(from, to).compareTo(Duration.ofDays(MAX_DAYS)) > 0) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<Long> ids = offerIds.stream().distinct().toList();
        Map<Long, OfferSales> out = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT i.offer_id,
                               COUNT(DISTINCT i.order_no) AS orders,
                               COALESCE(SUM(i.quantity), 0) AS units,
                               COALESCE(SUM(i.item_amount), 0) AS revenue,
                               COALESCE(SUM(i.discount_amount), 0) AS discount,
                               COALESCE(SUM(i.refunded_amount), 0) AS refunded,
                               COUNT(DISTINCT CASE WHEN EXISTS (SELECT 1 FROM trade_order_dispute d WHERE d.order_no = o.order_no)
                                                   THEN o.order_no END) AS chargebacks,
                               MAX(i.currency) AS currency
                          FROM order_item i
                          JOIN trade_order o ON o.order_no = i.order_no
                         WHERE i.offer_id IN (:ids) AND i.item_type <> 'GIFT'
                           AND (o.tags IS NULL OR NOT JSON_CONTAINS_PATH(o.tags, 'one', '$."plat.test"'))
                           AND o.paid_at IS NOT NULL AND o.paid_at >= :from AND o.paid_at < :to
                         GROUP BY i.offer_id""")
                .param("ids", ids)
                .param("from", LocalDateTime.ofInstant(from, ZoneOffset.UTC))
                .param("to", LocalDateTime.ofInstant(to, ZoneOffset.UTC))
                .query((rs, n) -> {
                    String cur =
                            rs.getString("currency") == null ? SiteContext.currencyCode() : rs.getString("currency");
                    return Map.entry(
                            rs.getLong("offer_id"),
                            new OfferSales(
                                    rs.getLong("orders"),
                                    rs.getBigDecimal("units").longValue(),
                                    money(rs.getBigDecimal("revenue"), cur),
                                    money(rs.getBigDecimal("discount"), cur),
                                    money(rs.getBigDecimal("refunded"), cur),
                                    rs.getLong("chargebacks")));
                })
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    private static Money money(BigDecimal v, String currency) {
        return Money.of(v == null ? BigDecimal.ZERO : v, Currency.getInstance(currency));
    }
}
