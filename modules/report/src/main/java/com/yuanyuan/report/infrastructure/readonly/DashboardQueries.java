package com.yuanyuan.report.infrastructure.readonly;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 工作台经营指标的跨模块只读取数（变更 iteration-4 #387）：product.category_id（经营汇总按类目归集）、category.name（类目下钻展示）、pay_order（支付成功率）。
 * 登记在 db/readonly-exceptions.yml；只取 id 与计数，不含个人信息。
 */
@Component
public class DashboardQueries {

    private final JdbcClient jdbc;

    DashboardQueries(ReadOnlyDb db) {
        this.jdbc = db.jdbc();
    }

    /** 产品 id → 后台类目 id；查不到的不在结果中。 */
    public Map<Long, Long> categoriesOf(Collection<Long> productIds) {
        Map<Long, Long> out = new HashMap<>();
        if (productIds == null || productIds.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT id, category_id FROM product WHERE id IN (:ids)")
                .param("ids", productIds)
                .query(rs -> {
                    out.put(rs.getLong("id"), rs.getLong("category_id"));
                });
        return out;
    }

    /** 后台类目 id → 名称（工作台类目下钻展示）。 */
    public Map<Long, String> categoryNames(Collection<Long> categoryIds) {
        Map<Long, String> out = new HashMap<>();
        if (categoryIds == null || categoryIds.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT id, name FROM category WHERE id IN (:ids)")
                .param("ids", categoryIds)
                .query(rs -> {
                    out.put(rs.getLong("id"), rs.getString("name"));
                });
        return out;
    }

    /** [from, to) 内创建的买家支付单数与已支付数（支付成功率 = 已支付 / 创建）。 */
    public long[] payOrderCounts(Instant from, Instant to) {
        return payOrderCounts(from, to, null, false);
    }

    /**
     * @param bizCode 为空不筛选；否则只计该业务身份及其子身份的支付单（pay_order.biz_code 是父单级身份，平台 SPI A4；
     *     筛选口径同经营汇总，平台 SPI A7，platform-spi #64）
     * @param includeTest 是否含测试单（父单标签 plat.test）
     */
    public long[] payOrderCounts(Instant from, Instant to, String bizCode, boolean includeTest) {
        LocalDateTime f = LocalDateTime.ofInstant(from, ZoneOffset.UTC);
        LocalDateTime t = LocalDateTime.ofInstant(to, ZoneOffset.UTC);
        String base = """
                SELECT COUNT(*) AS total, COALESCE(SUM(CASE WHEN status = 'PAID' THEN 1 ELSE 0 END), 0) AS paid
                FROM pay_order WHERE payer_type = 'BUYER' AND created_at >= ? AND created_at < ?""";
        if (!includeTest) {
            base += """
                     AND NOT EXISTS (SELECT 1 FROM parent_order p WHERE p.parent_order_no = pay_order.parent_order_no
                                      AND JSON_CONTAINS_PATH(p.tags, 'one', '$."plat.test"'))""";
        }
        var spec = bizCode == null
                ? jdbc.sql(base).params(f, t)
                : jdbc.sql(base + " AND (biz_code = ? OR biz_code LIKE CONCAT('%.', ?))")
                        .params(f, t, bizCode, bizCode);
        return spec.query((rs, n) -> new long[] {rs.getLong("total"), rs.getLong("paid")})
                .single();
    }
}
