package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleStatsApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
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

/**
 * 按 offer 的售后统计（平台 SPI 计划 X4；设计变更 platform-spi #661）。只读本模块的 aftersale_order、aftersale_item。有效售后单 = 不是
 * REJECTED，且不是没有退款成功就关闭的 CLOSED；纠纷 = 申请过平台介入（intervene_status ≠ NONE）或转过客服工单（case_no 非空）。
 */
@Service
class AftersaleStatsService implements AftersaleStatsApi {

    private final JdbcClient jdbc;

    AftersaleStatsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<Long, OfferAftersale> byOffer(Collection<Long> offerIds, Instant from, Instant to) {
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
        Map<Long, OfferAftersale> out = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT i.offer_id,
                               COUNT(DISTINCT a.aftersale_no) AS aftersales,
                               COUNT(DISTINCT CASE WHEN a.type = 'RETURN_REFUND' THEN a.aftersale_no END) AS returns_,
                               COUNT(DISTINCT CASE WHEN a.reason_code = 'NOT_RECEIVED' THEN a.aftersale_no END) AS not_received,
                               COUNT(DISTINCT CASE WHEN a.intervene_status <> 'NONE' OR a.case_no IS NOT NULL
                                                   THEN a.aftersale_no END) AS disputes,
                               COALESCE(SUM(CASE WHEN a.refund_status = 'SUCCEEDED'
                                                 THEN COALESCE(i.inspected_amount, i.approved_amount, 0) END), 0) AS refunded,
                               MAX(i.currency) AS currency
                          FROM aftersale_item i
                          JOIN aftersale_order a ON a.aftersale_no = i.aftersale_no
                         WHERE i.offer_id IN (:ids) AND i.item_type <> 'GIFT'
                           AND a.created_at >= :from AND a.created_at < :to
                           AND a.status <> 'REJECTED'
                           AND NOT (a.status = 'CLOSED' AND COALESCE(a.refund_status, '') <> 'SUCCEEDED')
                         GROUP BY i.offer_id""")
                .param("ids", ids)
                .param("from", LocalDateTime.ofInstant(from, ZoneOffset.UTC))
                .param("to", LocalDateTime.ofInstant(to, ZoneOffset.UTC))
                .query((rs, n) -> Map.entry(
                        rs.getLong("offer_id"),
                        new OfferAftersale(
                                rs.getLong("aftersales"),
                                rs.getLong("returns_"),
                                rs.getLong("not_received"),
                                rs.getLong("disputes"),
                                Money.of(
                                        nz(rs.getBigDecimal("refunded")),
                                        Currency.getInstance(
                                                rs.getString("currency") == null
                                                        ? SiteContext.currencyCode()
                                                        : rs.getString("currency"))))))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
