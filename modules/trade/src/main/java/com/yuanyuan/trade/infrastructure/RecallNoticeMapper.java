package com.yuanyuan.trade.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 召回触达（recall_notice_task / recall_notice / recall_notice_item，变更 iteration-5 #68）。扫描在交易自有表内 join。
 * 推进在监听器（NOT_SUPPORTED：事务同步仍开启，整个方法共用一个 SqlSession，会命中一级缓存）里多次读同一任务：读方法一律 flushCache。
 */
@Mapper
public interface RecallNoticeMapper {

    /** 任务行（public 字段，列名下划线自动映射）。 */
    class TaskRow {
        public String recallNo;
        public String kind;
        public String productIds;
        public String offerIds;
        public String remedy;
        public String title;
        public String status;
        public Integer scanRound;
        public Long cursorItemId;
        public LocalDateTime rescanAt;
        public Integer closedUnpaid;
        public LocalDateTime lastRunAt;
        public Integer version;
        public LocalDateTime createdAt;
    }

    /** 扫描命中的订单行与所属子单状态。 */
    class ScanRow {
        public Long itemId;
        public String orderNo;
        public Long offerId;
        public Long userId;
        public Long sellerId;
        public String status;
        public String parentOrderNo;
    }

    class NoticeRow {
        public String recallNo;
        public String orderNo;
        public Long userId;
        public Long sellerId;
        public String status;
        public LocalDateTime sentAt;
        /** 子单业务身份（pending 查询从同模块 trade_order 带出，供 OrderRecallRefundRequired；平台 SPI A9，platform-spi #71）。 */
        public String bizCode;
    }

    class ItemRow {
        public Long itemId;
        public String orderNo;
        public Long offerId;
    }

    @Insert("""
            INSERT IGNORE INTO recall_notice_task
              (recall_no, kind, product_ids, offer_ids, remedy, title, status, scan_round, cursor_item_id, rescan_at,
               closed_unpaid, version, created_at, updated_at)
            VALUES (#{recallNo}, #{kind}, #{productIds}, #{offerIds}, #{remedy}, #{title}, 'SCANNING', 1, 0, #{rescanAt}, 0, 0, #{now}, #{now})
            """)
    int insertTask(
            @Param("recallNo") String recallNo,
            @Param("kind") String kind,
            @Param("productIds") String productIds,
            @Param("offerIds") String offerIds,
            @Param("remedy") String remedy,
            @Param("title") String title,
            @Param("rescanAt") LocalDateTime rescanAt,
            @Param("now") LocalDateTime now);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT * FROM recall_notice_task WHERE recall_no = #{recallNo}")
    TaskRow task(@Param("recallNo") String recallNo);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT recall_no FROM recall_notice_task WHERE status <> 'DONE' ORDER BY created_at LIMIT #{limit}")
    List<String> activeTasks(@Param("limit") int limit);

    /** 推进任务（按 version 条件更新，影响 0 行 = 并发推进）。 */
    @Update("""
            UPDATE recall_notice_task
               SET status = #{status}, scan_round = #{scanRound}, cursor_item_id = #{cursor},
                   closed_unpaid = closed_unpaid + #{closedDelta}, last_run_at = #{now}, updated_at = #{now},
                   version = version + 1
             WHERE recall_no = #{recallNo} AND version = #{version}
            """)
    int advance(
            @Param("recallNo") String recallNo,
            @Param("version") int version,
            @Param("status") String status,
            @Param("scanRound") int scanRound,
            @Param("cursor") long cursor,
            @Param("closedDelta") int closedDelta,
            @Param("now") LocalDateTime now);

    /**
     * 按产品或 offer 扫订单行（keyset：item_id 递增）。只扫商品行（GOODS / GIFT），服务行随主商品由售后联动。
     * productIds / offerIds 为空时用 -1 占位（IN 不能为空）。
     */
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            <script>
            SELECT i.item_id, i.order_no, i.offer_id, o.user_id, o.seller_id, o.status, o.parent_order_no
              FROM order_item i JOIN trade_order o ON o.order_no = i.order_no
             WHERE i.item_id &gt; #{cursor}
               AND i.item_type IN ('GOODS', 'GIFT')
               AND (i.product_id IN <foreach collection="productIds" item="p" open="(" separator="," close=")">#{p}</foreach>
                    OR i.offer_id IN <foreach collection="offerIds" item="f" open="(" separator="," close=")">#{f}</foreach>)
             ORDER BY i.item_id
             LIMIT #{limit}
            </script>
            """)
    List<ScanRow> scan(
            @Param("productIds") List<Long> productIds,
            @Param("offerIds") List<Long> offerIds,
            @Param("cursor") long cursor,
            @Param("limit") int limit);

    @Insert("""
            INSERT IGNORE INTO recall_notice (recall_no, order_no, user_id, seller_id, status, created_at)
            VALUES (#{recallNo}, #{orderNo}, #{userId}, #{sellerId}, 'PENDING', #{now})
            """)
    int insertNotice(
            @Param("recallNo") String recallNo,
            @Param("orderNo") String orderNo,
            @Param("userId") long userId,
            @Param("sellerId") long sellerId,
            @Param("now") LocalDateTime now);

    @Insert("""
            INSERT IGNORE INTO recall_notice_item (recall_no, item_id, order_no, offer_id, created_at)
            VALUES (#{recallNo}, #{itemId}, #{orderNo}, #{offerId}, #{now})
            """)
    int insertItem(
            @Param("recallNo") String recallNo,
            @Param("itemId") long itemId,
            @Param("orderNo") String orderNo,
            @Param("offerId") long offerId,
            @Param("now") LocalDateTime now);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            SELECT n.recall_no, n.order_no, n.user_id, n.seller_id, n.status, n.sent_at,
                   COALESCE(o.biz_code, '') AS biz_code
              FROM recall_notice n LEFT JOIN trade_order o ON o.order_no = n.order_no
             WHERE n.recall_no = #{recallNo} AND n.status = 'PENDING' ORDER BY n.order_no LIMIT #{limit}
            """)
    List<NoticeRow> pending(@Param("recallNo") String recallNo, @Param("limit") int limit);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select(
            "SELECT item_id, order_no, offer_id FROM recall_notice_item WHERE recall_no = #{recallNo} AND order_no = #{orderNo}"
                    + " ORDER BY item_id")
    List<ItemRow> items(@Param("recallNo") String recallNo, @Param("orderNo") String orderNo);

    @Update("""
            UPDATE recall_notice SET status = 'SENT', event_id = #{eventId}, sent_at = #{now}
             WHERE recall_no = #{recallNo} AND order_no = #{orderNo} AND status = 'PENDING'
            """)
    int markSent(
            @Param("recallNo") String recallNo,
            @Param("orderNo") String orderNo,
            @Param("eventId") String eventId,
            @Param("now") LocalDateTime now);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT COUNT(*) FROM recall_notice WHERE recall_no = #{recallNo}")
    long countOrders(@Param("recallNo") String recallNo);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT COUNT(*) FROM recall_notice WHERE recall_no = #{recallNo} AND status = 'SENT'")
    long countSent(@Param("recallNo") String recallNo);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT COUNT(DISTINCT user_id) FROM recall_notice WHERE recall_no = #{recallNo} AND status = 'SENT'")
    long countBuyersSent(@Param("recallNo") String recallNo);

    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT COUNT(*) FROM recall_notice_item WHERE recall_no = #{recallNo}")
    long countItems(@Param("recallNo") String recallNo);
}
