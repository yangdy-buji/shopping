package com.yuanyuan.report.infrastructure;

import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 报表模块自有表（主数据源）：consistency_diff、amount_check_diff、recon_daily_summary。跨模块只读查询不在这里，见 readonly 包。 */
@Mapper
public interface ReportMapper {

    // ---------------------------------------------------------------- consistency_diff

    @Insert("INSERT IGNORE INTO consistency_diff (id, business_day, check_no, order_no, snapshot, status, created_at,"
            + " updated_at) VALUES (#{id}, #{day}, #{checkNo}, #{orderNo}, #{snapshot}, 'OPEN', #{now}, #{now})")
    int insertConsistency(
            @Param("id") long id,
            @Param("day") LocalDate day,
            @Param("checkNo") int checkNo,
            @Param("orderNo") String orderNo,
            @Param("snapshot") String snapshot,
            @Param("now") LocalDateTime now);

    /** 某组合的 OPEN 差异（复核用，按 id 升序，最多 limit 条）。 */
    @Select("SELECT id, business_day AS businessDay, check_no AS checkNo, order_no AS orderNo FROM consistency_diff"
            + " WHERE status = 'OPEN' AND check_no = #{checkNo} ORDER BY id LIMIT #{limit}")
    List<OpenDiffRow> openConsistency(@Param("checkNo") int checkNo, @Param("limit") long limit);

    /** 复核后关闭：只改仍为 OPEN 的行，返回 0 表示已被并发处置。 */
    @Update("UPDATE consistency_diff SET status = 'RESOLVED', updated_at = #{now} WHERE id = #{id} AND status = 'OPEN'")
    int resolveConsistency(@Param("id") long id, @Param("now") LocalDateTime now);

    @Select("SELECT check_no AS checkNo, COUNT(*) AS n FROM consistency_diff WHERE status = 'OPEN' GROUP BY check_no")
    List<Map<String, Object>> consistencyOpenCounts();

    @Select("SELECT * FROM consistency_diff WHERE business_day = #{day} ORDER BY check_no, order_no LIMIT 500")
    List<ConsistencyDiffRow> consistencyOf(@Param("day") LocalDate day);

    @Select("SELECT COUNT(*) FROM consistency_diff WHERE business_day = #{day}")
    int countConsistency(@Param("day") LocalDate day);

    // ---------------------------------------------------------------- amount_check_diff

    @Insert(
            "INSERT IGNORE INTO amount_check_diff (id, business_day, check_code, parent_order_no, ref_no, expected, actual,"
                    + " diff_amount, currency, status, created_at, updated_at) VALUES (#{id}, #{day}, #{code}, #{parent}, #{ref},"
                    + " #{expected}, #{actual}, #{diff}, #{currency}, 'OPEN', #{now}, #{now})")
    int insertAmountIn(
            @Param("id") long id,
            @Param("day") LocalDate day,
            @Param("code") String code,
            @Param("parent") String parentOrderNo,
            @Param("ref") String refNo,
            @Param("expected") BigDecimal expected,
            @Param("actual") BigDecimal actual,
            @Param("diff") BigDecimal diff,
            @Param("now") LocalDateTime now,
            @Param("currency") String currency);

    /** 币种为站点币种（中国站 CNY，cn-#71；原写死 USD）。 */
    default int insertAmount(
            long id,
            LocalDate day,
            String code,
            String parentOrderNo,
            String refNo,
            BigDecimal expected,
            BigDecimal actual,
            BigDecimal diff,
            LocalDateTime now) {
        return insertAmountIn(
                id, day, code, parentOrderNo, refNo, expected, actual, diff, now, SiteContext.currencyCode());
    }

    @Select("SELECT COUNT(*) FROM amount_check_diff WHERE status = 'OPEN'")
    long amountOpenCount();

    @Select("SELECT * FROM amount_check_diff WHERE business_day = #{day} ORDER BY check_code, parent_order_no, ref_no"
            + " LIMIT 500")
    List<AmountDiffRow> amountOf(@Param("day") LocalDate day);

    @Select("SELECT COUNT(*) FROM amount_check_diff WHERE business_day = #{day}")
    int countAmount(@Param("day") LocalDate day);

    // ---------------------------------------------------------------- recon_daily_summary

    @Insert("INSERT INTO recon_daily_summary (business_day, consistency_diffs, amount_diffs, tax_recalc_diffs,"
            + " events_incomplete, total_diffs, zero_diff, computed_at, updated_at) VALUES (#{s.businessDay},"
            + " #{s.consistencyDiffs}, #{s.amountDiffs}, #{s.taxRecalcDiffs}, #{s.eventsIncomplete}, #{s.totalDiffs},"
            + " #{s.zeroDiff}, #{s.computedAt}, #{s.computedAt}) ON DUPLICATE KEY UPDATE"
            + " consistency_diffs = VALUES(consistency_diffs), amount_diffs = VALUES(amount_diffs),"
            + " tax_recalc_diffs = VALUES(tax_recalc_diffs), events_incomplete = VALUES(events_incomplete),"
            + " total_diffs = VALUES(total_diffs), zero_diff = VALUES(zero_diff), computed_at = VALUES(computed_at),"
            + " updated_at = VALUES(updated_at)")
    int upsertSummary(@Param("s") SummaryRow s);

    @Select("SELECT * FROM recon_daily_summary WHERE business_day = #{day}")
    SummaryRow summaryOf(@Param("day") LocalDate day);

    @Select("SELECT * FROM recon_daily_summary WHERE business_day <= #{day} ORDER BY business_day DESC LIMIT #{limit}")
    List<SummaryRow> summariesUpTo(@Param("day") LocalDate day, @Param("limit") int limit);

    class OpenDiffRow {
        public long id;
        public LocalDate businessDay;
        public int checkNo;
        public String orderNo;
    }

    class ConsistencyDiffRow {
        public Long id;
        public LocalDate businessDay;
        public Integer checkNo;
        public String orderNo;
        public String snapshot;
        public String status;
        public LocalDateTime createdAt;
    }

    class AmountDiffRow {
        public Long id;
        public LocalDate businessDay;
        public String checkCode;
        public String parentOrderNo;
        public String refNo;
        public BigDecimal expected;
        public BigDecimal actual;
        public BigDecimal diffAmount;
        public String status;
        public LocalDateTime createdAt;
    }

    class SummaryRow {
        public LocalDate businessDay;
        public int consistencyDiffs;
        public int amountDiffs;
        public int taxRecalcDiffs;
        public int eventsIncomplete;
        public int totalDiffs;
        public boolean zeroDiff;
        public LocalDateTime computedAt;
    }
}
