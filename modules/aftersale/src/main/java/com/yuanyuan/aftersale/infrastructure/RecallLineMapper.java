package com.yuanyuan.aftersale.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 召回类售后资格 aftersale_recall_line（变更 iteration-5 #69、#70）。 */
@Mapper
public interface RecallLineMapper {

    /** 行（含关联售后单的状态，同模块表 join）。 */
    class LineRow {
        public String recallNo;
        public Long itemId;
        public String orderNo;
        public Long userId;
        public String remedy;
        public String recallTitle;
        public String itemTitle;
        public String status;
        public String aftersaleNo;
        public String aftersaleStatus;
        public String caseNo;
        public String claimedRemedy;
        public LocalDateTime claimedAt;
        public Integer version;
        public LocalDateTime createdAt;
    }

    class StatsRow {
        public Long lineCount;
        public Long eligibleLines;
        public Long autoRefundLines;
        public Long claimedLines;
        public Long completedLines;
        public Long buyers;
    }

    @Insert("""
            INSERT IGNORE INTO aftersale_recall_line
              (recall_no, item_id, order_no, user_id, remedy, recall_title, item_title, status, aftersale_no, version,
               created_at, updated_at)
            VALUES (#{recallNo}, #{itemId}, #{orderNo}, #{userId}, #{remedy}, #{recallTitle}, #{itemTitle}, #{status},
                    #{aftersaleNo}, 0, #{now}, #{now})
            """)
    int insert(
            @Param("recallNo") String recallNo,
            @Param("itemId") long itemId,
            @Param("orderNo") String orderNo,
            @Param("userId") long userId,
            @Param("remedy") String remedy,
            @Param("recallTitle") String recallTitle,
            @Param("itemTitle") String itemTitle,
            @Param("status") String status,
            @Param("aftersaleNo") String aftersaleNo,
            @Param("now") LocalDateTime now);

    String SELECT = """
            SELECT l.recall_no, l.item_id, l.order_no, l.user_id, l.remedy, l.recall_title, l.item_title, l.status,
                   l.aftersale_no, o.status AS aftersale_status, l.case_no, l.claimed_remedy, l.claimed_at, l.version,
                   l.created_at
              FROM aftersale_recall_line l LEFT JOIN aftersale_order o ON o.aftersale_no = l.aftersale_no
            """;

    @Select("<script>" + SELECT
            + " WHERE l.user_id = #{userId}<if test='recallNo != null'> AND l.recall_no = #{recallNo}</if>"
            + " ORDER BY l.created_at DESC, l.item_id LIMIT 100</script>")
    List<LineRow> byUser(@Param("userId") long userId, @Param("recallNo") String recallNo);

    @Select(SELECT + " WHERE l.recall_no = #{recallNo} AND l.item_id = #{itemId}")
    LineRow find(@Param("recallNo") String recallNo, @Param("itemId") long itemId);

    /** 领取：ELIGIBLE → CLAIMED（version 条件更新）。 */
    @Update("""
            UPDATE aftersale_recall_line
               SET status = 'CLAIMED', claimed_remedy = #{remedy}, aftersale_no = #{aftersaleNo}, case_no = #{caseNo},
                   claimed_at = #{now}, updated_at = #{now}, version = version + 1
             WHERE recall_no = #{recallNo} AND item_id = #{itemId} AND status = 'ELIGIBLE' AND version = #{version}
            """)
    int claim(
            @Param("recallNo") String recallNo,
            @Param("itemId") long itemId,
            @Param("version") int version,
            @Param("remedy") String remedy,
            @Param("aftersaleNo") String aftersaleNo,
            @Param("caseNo") String caseNo,
            @Param("now") LocalDateTime now);

    /** 未出库行的系统退款单号。 */
    @Update("""
            <script>
            UPDATE aftersale_recall_line SET aftersale_no = #{aftersaleNo}, updated_at = #{now}, version = version + 1
             WHERE recall_no = #{recallNo} AND status = 'AUTO_REFUND' AND item_id IN
             <foreach collection="itemIds" item="i" open="(" separator="," close=")">#{i}</foreach>
            </script>
            """)
    int attachAftersale(
            @Param("recallNo") String recallNo,
            @Param("itemIds") List<Long> itemIds,
            @Param("aftersaleNo") String aftersaleNo,
            @Param("now") LocalDateTime now);

    /** 完成：已退款 / 已补发的售后单，或 REPAIR 已转客服。 */
    @Select("""
            SELECT COUNT(*) AS line_count,
                   COALESCE(SUM(l.status IN ('ELIGIBLE', 'CLAIMED')), 0) AS eligible_lines,
                   COALESCE(SUM(l.status = 'AUTO_REFUND'), 0) AS auto_refund_lines,
                   COALESCE(SUM(l.status = 'CLAIMED'), 0) AS claimed_lines,
                   COALESCE(SUM(o.status IN ('REFUNDED', 'RESHIPPED') OR (l.status = 'CLAIMED' AND l.case_no IS NOT NULL)), 0)
                     AS completed_lines,
                   COUNT(DISTINCT l.user_id) AS buyers
              FROM aftersale_recall_line l LEFT JOIN aftersale_order o ON o.aftersale_no = l.aftersale_no
             WHERE l.recall_no = #{recallNo}
            """)
    StatsRow stats(@Param("recallNo") String recallNo);
}
