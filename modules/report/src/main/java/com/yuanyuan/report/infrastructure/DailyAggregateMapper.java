package com.yuanyuan.report.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 报表模块自有表 report_daily_seller_category / report_daily_buyer（经营汇总，变更 iteration-4 #387）。 */
@Mapper
public interface DailyAggregateMapper {

    @Insert("INSERT INTO report_daily_seller_category (biz_date, seller_id, category_id, paid_orders, paid_units, gmv,"
            + " paid_amount, refund_amount, buyers, currency, updated_at) VALUES (#{day}, #{seller}, #{category}, #{orders},"
            + " #{units}, #{gmv}, #{paid}, #{refund}, #{buyers}, 'USD', #{now}) ON DUPLICATE KEY UPDATE"
            + " paid_orders = paid_orders + VALUES(paid_orders), paid_units = paid_units + VALUES(paid_units),"
            + " gmv = gmv + VALUES(gmv), paid_amount = paid_amount + VALUES(paid_amount),"
            + " refund_amount = refund_amount + VALUES(refund_amount), buyers = buyers + VALUES(buyers),"
            + " updated_at = VALUES(updated_at)")
    int add(
            @Param("day") LocalDate day,
            @Param("seller") long sellerId,
            @Param("category") long categoryId,
            @Param("orders") int orders,
            @Param("units") BigDecimal units,
            @Param("gmv") BigDecimal gmv,
            @Param("paid") BigDecimal paidAmount,
            @Param("refund") BigDecimal refundAmount,
            @Param("buyers") int buyers,
            @Param("now") LocalDateTime now);

    /** 首次登记返回 1（当日该商家的新买家）。 */
    @Insert("INSERT IGNORE INTO report_daily_buyer (biz_date, seller_id, user_id, created_at)"
            + " VALUES (#{day}, #{seller}, #{user}, #{now})")
    int registerBuyer(
            @Param("day") LocalDate day,
            @Param("seller") long sellerId,
            @Param("user") long userId,
            @Param("now") LocalDateTime now);

    /** [from, to] 按业务日汇总（可按商家过滤）。 */
    @Select("<script>SELECT biz_date AS bizDate, SUM(paid_orders) AS paidOrders, SUM(paid_units) AS paidUnits,"
            + " SUM(gmv) AS gmv, SUM(paid_amount) AS paidAmount, SUM(refund_amount) AS refundAmount, SUM(buyers) AS buyers"
            + " FROM report_daily_seller_category WHERE biz_date BETWEEN #{from} AND #{to}"
            + "<if test='seller != null'> AND seller_id = #{seller}</if>"
            + " GROUP BY biz_date ORDER BY biz_date</script>")
    List<Map<String, Object>> byDay(
            @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("seller") Long sellerId);

    /** [from, to] 按类目汇总（下钻），按 GMV 降序。 */
    @Select("<script>SELECT category_id AS categoryId, SUM(paid_orders) AS paidOrders, SUM(paid_units) AS paidUnits,"
            + " SUM(gmv) AS gmv, SUM(paid_amount) AS paidAmount, SUM(refund_amount) AS refundAmount"
            + " FROM report_daily_seller_category WHERE biz_date BETWEEN #{from} AND #{to}"
            + "<if test='seller != null'> AND seller_id = #{seller}</if>"
            + " GROUP BY category_id ORDER BY SUM(gmv) DESC LIMIT 50</script>")
    List<Map<String, Object>> byCategory(
            @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("seller") Long sellerId);
}
