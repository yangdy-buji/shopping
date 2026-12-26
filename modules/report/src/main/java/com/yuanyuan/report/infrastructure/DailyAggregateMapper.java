package com.yuanyuan.report.infrastructure;

import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 报表模块自有表 report_daily_seller_category / report_daily_buyer（经营汇总，变更 iteration-4 #387；业务身份维度 platform-spi #64）。 */
@Mapper
public interface DailyAggregateMapper {

    /**
     * 按业务身份筛选（平台 SPI A7，platform-spi #64）：选中节点含其子树——编码相同或以 “.节点” 结尾（身份按域名式继承，
     * 如 voucher.self.vsmall.2c 属于 self.vsmall.2c）。编码只含小写字母、数字、连字符与点，没有 LIKE 通配符。
     */
    String BIZ_FILTER = "<if test='biz != null'> AND (biz_code = #{biz} OR biz_code LIKE CONCAT('%.', #{biz}))</if>";

    /** 缺省不含测试单（变更 iteration-5 #1056）。 */
    String TEST_FILTER = "<if test='!includeTest'> AND test_order = 0</if>";

    @Insert(
            "INSERT INTO report_daily_seller_category (biz_date, seller_id, category_id, biz_code, test_order, paid_orders, paid_units,"
                    + " gmv, paid_amount, refund_amount, buyers, currency, updated_at) VALUES (#{day}, #{seller}, #{category},"
                    + " COALESCE(#{biz}, ''), #{test}, #{orders},"
                    + " #{units}, #{gmv}, #{paid}, #{refund}, #{buyers}, #{currency}, #{now}) ON DUPLICATE KEY UPDATE"
                    + " paid_orders = paid_orders + VALUES(paid_orders), paid_units = paid_units + VALUES(paid_units),"
                    + " gmv = gmv + VALUES(gmv), paid_amount = paid_amount + VALUES(paid_amount),"
                    + " refund_amount = refund_amount + VALUES(refund_amount), buyers = buyers + VALUES(buyers),"
                    + " updated_at = VALUES(updated_at)")
    int addIn(
            @Param("day") LocalDate day,
            @Param("seller") long sellerId,
            @Param("category") long categoryId,
            @Param("biz") String bizCode,
            @Param("test") boolean testOrder,
            @Param("orders") int orders,
            @Param("units") BigDecimal units,
            @Param("gmv") BigDecimal gmv,
            @Param("paid") BigDecimal paidAmount,
            @Param("refund") BigDecimal refundAmount,
            @Param("buyers") int buyers,
            @Param("now") LocalDateTime now,
            @Param("currency") String currency);

    /** 币种为站点币种（中国站 CNY，cn-#71；原写死 USD）。 */
    default int add(
            LocalDate day,
            long sellerId,
            long categoryId,
            String bizCode,
            boolean testOrder,
            int orders,
            BigDecimal units,
            BigDecimal gmv,
            BigDecimal paidAmount,
            BigDecimal refundAmount,
            int buyers,
            LocalDateTime now) {
        return addIn(
                day,
                sellerId,
                categoryId,
                bizCode,
                testOrder,
                orders,
                units,
                gmv,
                paidAmount,
                refundAmount,
                buyers,
                now,
                SiteContext.currencyCode());
    }

    /** 首次登记返回 1（当日该商家该业务身份下的新买家）。 */
    @Insert("INSERT IGNORE INTO report_daily_buyer (biz_date, seller_id, biz_code, test_order, user_id, created_at)"
            + " VALUES (#{day}, #{seller}, COALESCE(#{biz}, ''), #{test}, #{user}, #{now})")
    int registerBuyer(
            @Param("day") LocalDate day,
            @Param("seller") long sellerId,
            @Param("biz") String bizCode,
            @Param("test") boolean testOrder,
            @Param("user") long userId,
            @Param("now") LocalDateTime now);

    /** 该买家当天只有后来标为测试单的订单：从普通买家里去掉。 */
    @Delete("DELETE FROM report_daily_buyer WHERE biz_date = #{day} AND seller_id = #{seller}"
            + " AND biz_code = COALESCE(#{biz}, '') AND test_order = 0 AND user_id = #{user}")
    int removeBuyer(
            @Param("day") LocalDate day,
            @Param("seller") long sellerId,
            @Param("biz") String bizCode,
            @Param("user") long userId);

    /** [from, to] 按业务日汇总（可按商家过滤）。 */
    @Select("<script>SELECT biz_date AS bizDate, SUM(paid_orders) AS paidOrders, SUM(paid_units) AS paidUnits,"
            + " SUM(gmv) AS gmv, SUM(paid_amount) AS paidAmount, SUM(refund_amount) AS refundAmount, SUM(buyers) AS buyers"
            + " FROM report_daily_seller_category WHERE biz_date BETWEEN #{from} AND #{to}"
            + "<if test='seller != null'> AND seller_id = #{seller}</if>"
            + BIZ_FILTER
            + TEST_FILTER
            + " GROUP BY biz_date ORDER BY biz_date</script>")
    List<Map<String, Object>> byDay(
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("seller") Long sellerId,
            @Param("biz") String bizCode,
            @Param("includeTest") boolean includeTest);

    /** [from, to] 按类目汇总（下钻），按 GMV 降序。 */
    @Select("<script>SELECT category_id AS categoryId, SUM(paid_orders) AS paidOrders, SUM(paid_units) AS paidUnits,"
            + " SUM(gmv) AS gmv, SUM(paid_amount) AS paidAmount, SUM(refund_amount) AS refundAmount"
            + " FROM report_daily_seller_category WHERE biz_date BETWEEN #{from} AND #{to}"
            + "<if test='seller != null'> AND seller_id = #{seller}</if>"
            + BIZ_FILTER
            + TEST_FILTER
            + " GROUP BY category_id ORDER BY SUM(gmv) DESC LIMIT 50</script>")
    List<Map<String, Object>> byCategory(
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("seller") Long sellerId,
            @Param("biz") String bizCode,
            @Param("includeTest") boolean includeTest);

    /**
     * [from, to] 的买家数：每日去重后按日相加（COUNT(DISTINCT 日, 买家)），与按日 buyers 相加的原口径一致；筛选业务身份时只计
     * 在该身份（含子身份）下付款的买家（平台 SPI A7，platform-spi #64）。
     */
    @Select("<script>SELECT COUNT(DISTINCT biz_date, user_id) FROM report_daily_buyer"
            + " WHERE biz_date BETWEEN #{from} AND #{to}"
            + "<if test='seller != null'> AND seller_id = #{seller}</if>"
            + BIZ_FILTER
            + TEST_FILTER
            + "</script>")
    int countBuyers(
            @Param("from") LocalDate from,
            @Param("to") LocalDate to,
            @Param("seller") Long sellerId,
            @Param("biz") String bizCode,
            @Param("includeTest") boolean includeTest);
}
