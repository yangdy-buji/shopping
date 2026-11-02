package com.yuanyuan.trade.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 售后联动的条件更新（迭代 3 切片 3）：付款后取消请求、售后进行中标记、退款账本累加、refund_status、交付前全额退款关单。
 * 状态迁移一律 WHERE 当前状态，影响 0 行即并发冲突或已处理。
 */
@Mapper
public interface AftersaleLedgerMapper {

    /** 付款后取消请求：只在待发货且没有进行中的售后时置售后进行中（防重复提交）。 */
    @Update("UPDATE trade_order SET aftersale_status = 'IN_PROGRESS', version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{no} AND status = 'WAIT_SHIP' AND aftersale_status = 'NONE'")
    int markCancelRequested(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    @Update("UPDATE trade_order SET aftersale_status = #{status}, version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{no} AND aftersale_status <> #{status}")
    int setAftersaleStatus(
            @Param("no") String orderNo, @Param("status") String status, @Param("now") LocalDateTime now);

    @Update("UPDATE order_item SET refunded_amount = refunded_amount + #{amount}, refunded_quantity = refunded_quantity"
            + " + #{quantity}, version = version + 1, updated_at = #{now} WHERE item_id = #{itemId}")
    int addItemRefunded(
            @Param("itemId") long itemId,
            @Param("amount") BigDecimal amount,
            @Param("quantity") BigDecimal quantity,
            @Param("now") LocalDateTime now);

    /** 子单已退累加并重算资金状态（NONE / PARTIAL / FULL，以退款账本合计对子单实付）。 */
    @Update("UPDATE trade_order SET refunded_amount = refunded_amount + #{amount}, refund_status = CASE"
            + " WHEN refunded_amount + #{amount} >= pay_amount THEN 'FULL' WHEN refunded_amount + #{amount} > 0 THEN 'PARTIAL'"
            + " ELSE 'NONE' END, version = version + 1, updated_at = #{now} WHERE order_no = #{no}")
    int addOrderRefunded(
            @Param("no") String orderNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 交付前全部退完：待发货子单转已关闭（ALL_REFUNDED）；交付后全额退款只置 refund_status = FULL。 */
    @Update("UPDATE trade_order SET status = 'CLOSED', stage = 'CLOSED', stage_entered_at = #{now}, closed_at = #{now},"
            + " close_reason = 'ALL_REFUNDED', version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{no} AND status = 'WAIT_SHIP' AND refund_status = 'FULL'")
    int closeRefunded(@Param("no") String orderNo, @Param("now") LocalDateTime now);
}
