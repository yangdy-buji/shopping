package com.yuanyuan.trade.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 迭代 3 切片 4：付款后的状态推进（发货、签收、完成、全额退款关单）、自动完成暂停、付款后取消请求与售后汇总。
 * 状态迁移一律 WHERE 当前状态（专题“交易状态机与钱货一致性”§5），影响 0 行即冲突或已被处理；暂停原因先 INSERT IGNORE 再改冗余标记，避免间隙锁死锁。
 */
@Mapper
public interface OrderProgressMapper {

    // ---------------------------------------------------------------- 发货 / 出库 / 签收

    @Update(
            "UPDATE trade_order SET outbound_at = #{at}, updated_at = #{now} WHERE order_no = #{no} AND outbound_at IS NULL")
    int markOutbound(@Param("no") String orderNo, @Param("at") LocalDateTime at, @Param("now") LocalDateTime now);

    /**
     * WAIT_SHIP → SHIPPED；autoCompleteAt 为空表示不设置（商家配送等首条揽收）。签收事件先到的（自提交货时出库与签收同时发生，cn-#144），
     * 截止时间按签收时间加 afterDeliveredSeconds 封顶，与 {@link #markDelivered} 后到时一致。
     */
    @Update("""
            UPDATE trade_order SET status = 'SHIPPED', stage = 'SHIPPED', stage_entered_at = #{now}, shipped_at = #{at},
            outbound_at = COALESCE(outbound_at, #{at}), auto_complete_at = CASE WHEN delivered_at IS NULL
            THEN #{autoCompleteAt} ELSE LEAST(DATE_ADD(delivered_at, INTERVAL #{afterDeliveredSeconds} SECOND),
            COALESCE(#{autoCompleteAt}, DATE_ADD(delivered_at, INTERVAL #{afterDeliveredSeconds} SECOND))) END,
            version = version + 1, updated_at = #{now} WHERE order_no = #{no} AND status = 'WAIT_SHIP'
            """)
    int markShipped(
            @Param("no") String orderNo,
            @Param("at") LocalDateTime shippedAt,
            @Param("autoCompleteAt") LocalDateTime autoCompleteAt,
            @Param("afterDeliveredSeconds") long afterDeliveredSeconds,
            @Param("now") LocalDateTime now);

    /** 商家配送首条揽收：只在尚未设置截止时间时设置。 */
    @Update("""
            UPDATE trade_order SET auto_complete_at = #{at}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND auto_complete_at IS NULL
            """)
    int setAutoCompleteIfAbsent(
            @Param("no") String orderNo, @Param("at") LocalDateTime at, @Param("now") LocalDateTime now);

    /** 全部签收：delivered_at，截止时间改为 min(当前值, 签收 + T2)（为空时直接设置）。 */
    @Update("""
            UPDATE trade_order SET delivered_at = COALESCE(delivered_at, #{at}),
            auto_complete_at = CASE WHEN status <> 'SHIPPED' THEN auto_complete_at
            WHEN auto_complete_at IS NULL OR auto_complete_at > #{deadline} THEN #{deadline} ELSE auto_complete_at END,
            version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status IN ('WAIT_SHIP', 'SHIPPED', 'COMPLETED')
            """)
    int markDelivered(
            @Param("no") String orderNo,
            @Param("at") LocalDateTime deliveredAt,
            @Param("deadline") LocalDateTime deadline,
            @Param("now") LocalDateTime now);

    @Update({
        "<script>UPDATE order_item SET signed_at = #{at}, updated_at = #{now} WHERE order_no = #{no} AND signed_at IS NULL",
        "<if test='itemIds != null and !itemIds.isEmpty()'> AND item_id IN",
        "<foreach collection='itemIds' item='i' open='(' separator=',' close=')'>#{i}</foreach></if></script>"
    })
    int signItems(
            @Param("no") String orderNo,
            @Param("itemIds") List<Long> itemIds,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 完成

    @Select("""
            SELECT order_no FROM trade_order WHERE status = 'SHIPPED' AND auto_complete_held = 0
            AND auto_complete_at <= #{now} ORDER BY auto_complete_at LIMIT #{limit}
            """)
    List<String> dueAutoComplete(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Update("""
            UPDATE trade_order SET status = 'COMPLETED', stage = 'COMPLETED', stage_entered_at = #{now},
            complete_type = #{type}, completed_at = #{now}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND auto_complete_held = 0 AND auto_complete_at <= #{now}
            """)
    int completeIfDue(@Param("no") String orderNo, @Param("type") String completeType, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE trade_order SET status = 'COMPLETED', stage = 'COMPLETED', stage_entered_at = #{now},
            complete_type = 'OPS', completed_at = #{now}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND auto_complete_held = 0
            """)
    int completeByOps(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    /** 买家确认收货（中国站，C4-1a）：同运营代为完成的条件（已发货、无暂停原因），不看截止时间。 */
    @Update("""
            UPDATE trade_order SET status = 'COMPLETED', stage = 'COMPLETED', stage_entered_at = #{now},
            complete_type = 'BUYER_CONFIRMED', completed_at = #{now}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND auto_complete_held = 0
            """)
    int completeByBuyer(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE trade_order SET auto_complete_at = #{at}, postpone_count = postpone_count + 1, version = version + 1,
            updated_at = #{now} WHERE order_no = #{no} AND status = 'SHIPPED'
            """)
    int postpone(@Param("no") String orderNo, @Param("at") LocalDateTime at, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 自动完成暂停

    @Insert("""
            INSERT IGNORE INTO auto_complete_hold (order_no, reason, biz_no, created_at)
            VALUES (#{no}, #{reason}, #{bizNo}, #{now})
            """)
    int insertHold(
            @Param("no") String orderNo,
            @Param("reason") String reason,
            @Param("bizNo") String bizNo,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE trade_order SET auto_complete_held = 1, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND auto_complete_held = 0
            """)
    int markHeld(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    @Delete("DELETE FROM auto_complete_hold WHERE order_no = #{no} AND reason = #{reason} AND biz_no = #{bizNo}")
    int deleteHold(@Param("no") String orderNo, @Param("reason") String reason, @Param("bizNo") String bizNo);

    @Delete("DELETE FROM auto_complete_hold WHERE order_no = #{no} AND reason = #{reason}")
    int deleteHoldsByReason(@Param("no") String orderNo, @Param("reason") String reason);

    @Select("SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = #{no}")
    int countHolds(@Param("no") String orderNo);

    @Select("SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = #{no} AND reason = #{reason}")
    int countHoldsByReason(@Param("no") String orderNo, @Param("reason") String reason);

    @Select("SELECT reason, biz_no AS bizNo FROM auto_complete_hold WHERE order_no = #{no} ORDER BY created_at")
    List<Map<String, Object>> holdsOf(@Param("no") String orderNo);

    /** 全部解除：恢复计时，截止时间 = max(原值, 当前 + T4)（未设置的保持为空）。 */
    @Update("""
            UPDATE trade_order SET auto_complete_held = 0,
            auto_complete_at = CASE WHEN auto_complete_at IS NULL THEN NULL
            WHEN auto_complete_at < #{floor} THEN #{floor} ELSE auto_complete_at END,
            version = version + 1, updated_at = #{now} WHERE order_no = #{no} AND auto_complete_held = 1
            """)
    int release(@Param("no") String orderNo, @Param("floor") LocalDateTime floor, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 付款后取消请求

    @Update("""
            UPDATE trade_order SET cancel_request_no = #{requestNo}, cancel_requested_at = #{now}, cancel_reason = #{reason},
            version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'WAIT_SHIP' AND outbound_at IS NULL AND cancel_request_no IS NULL
            """)
    int requestCancel(
            @Param("no") String orderNo,
            @Param("requestNo") String requestNo,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    /**
     * 付款后取消没有退款就结束（拦截失败、售后单关闭，cn-#69）：清掉进行中的取消请求号，订单照常履约，签收后可申请退货；
     * 申请时间与原因保留作时间线。只清给定的请求号（并发的新请求不受影响）。
     */
    @Update("""
            UPDATE trade_order SET cancel_request_no = NULL, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND cancel_request_no = #{requestNo}
            """)
    int clearCancelRequest(
            @Param("no") String orderNo, @Param("requestNo") String requestNo, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 售后汇总与全额退款

    @Update({
        "<script>UPDATE order_item SET aftersale_status = #{status}, updated_at = #{now} WHERE order_no = #{no} AND item_id IN",
        "<foreach collection='itemIds' item='i' open='(' separator=',' close=')'>#{i}</foreach></script>"
    })
    int setItemAftersale(
            @Param("no") String orderNo,
            @Param("itemIds") List<Long> itemIds,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    @Update("UPDATE trade_order SET aftersale_status = #{status}, updated_at = #{now} WHERE order_no = #{no}")
    int setOrderAftersale(@Param("no") String orderNo, @Param("status") String status, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE order_item SET refunded_amount = refunded_amount + #{amount}, refunded_quantity = refunded_quantity + #{qty},
            version = version + 1, updated_at = #{now}
            WHERE item_id = #{itemId} AND refunded_amount + #{amount} <= pay_amount AND refunded_quantity + #{qty} <= quantity
            """)
    int addItemRefunded(
            @Param("itemId") long itemId,
            @Param("amount") BigDecimal amount,
            @Param("qty") BigDecimal quantity,
            @Param("now") LocalDateTime now);

    /** 虚拟子单权益到终态即完成（迭代 5 切片 5A）：不看截止时间，有暂停原因时不完成。 */
    @Update("""
            UPDATE trade_order SET status = 'COMPLETED', stage = 'COMPLETED', stage_entered_at = #{now},
            complete_type = #{type}, completed_at = #{now}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND auto_complete_held = 0
            AND fulfillment_type IN ('VOUCHER', 'CREDENTIAL')
            """)
    int completeVirtual(
            @Param("no") String orderNo, @Param("type") String completeType, @Param("now") LocalDateTime now);

    /**
     * 撤销核销后券恢复可用：VIRTUAL_SETTLED 完成的服务券子单退回 SHIPPED（变更 iteration-5 #325）。
     * 只认这一种完成方式；运营代完成、其他完成类型不回退。买家已删除的一并恢复可见（券又能用了，iteration-5 #1057）。
     */
    @Update("""
            UPDATE trade_order SET status = 'SHIPPED', stage = 'SHIPPED', stage_entered_at = #{now},
            complete_type = NULL, completed_at = NULL, buyer_deleted_at = NULL, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'COMPLETED' AND complete_type = 'VIRTUAL_SETTLED'
            AND fulfillment_type = 'VOUCHER'
            """)
    int reopenVirtual(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    /** 服务券子单不按时间自动完成：权益未到终态时清掉被暂停恢复写入的截止时间（迭代 5 切片 5A）。 */
    @Update("""
            UPDATE trade_order SET auto_complete_at = NULL, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND fulfillment_type = 'VOUCHER'
            """)
    int clearAutoComplete(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    /** 虚拟子单交付后、买家获得价值前（券未核销、凭证未查看）全额退款关单（迭代 5 切片 5A）。 */
    @Update("""
            UPDATE trade_order SET status = 'CLOSED', stage = 'CLOSED', stage_entered_at = #{now}, closed_at = #{now},
            close_reason = 'ALL_REFUNDED', version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'SHIPPED' AND fulfillment_type IN ('VOUCHER', 'CREDENTIAL')
            AND refunded_amount >= pay_amount
            """)
    int closeVirtualAllRefunded(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    /** 交付前全额退款关单（WAIT_SHIP 且未出库）。 */
    @Update("""
            UPDATE trade_order SET status = 'CLOSED', stage = 'CLOSED', stage_entered_at = #{now}, closed_at = #{now},
            close_reason = 'ALL_REFUNDED', version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'WAIT_SHIP' AND outbound_at IS NULL AND refunded_amount >= pay_amount
            """)
    int closeAllRefunded(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    /** 拒付败诉 / 接受后取消未出库子单（WAIT_SHIP 且未出库，变更 iteration-4 #130）：refund_status = CHARGEBACK（拒付扣回）；退款账本与 refunded_amount 不变（钱由发卡行退回，不是售后退款）。 */
    @Update("""
            UPDATE trade_order SET status = 'CLOSED', stage = 'CLOSED', stage_entered_at = #{now}, closed_at = #{now},
            close_reason = 'DISPUTE_LOST', refund_status = 'CHARGEBACK', version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND status = 'WAIT_SHIP' AND outbound_at IS NULL
            """)
    int closeDisputeLost(@Param("no") String orderNo, @Param("now") LocalDateTime now);

    /**
     * 退款账本写入前锁住子单行（行已存在，是记录锁而不是间隙锁）：同一子单的多笔退款串行化，
     * 保证“组件累计 ≤ 原值”的校验与 refunded_amount 回写读到彼此已提交的账本（READ COMMITTED 下否则会丢失更新）。
     *
     * <p>锁序约定（review 跟进 C，变更 iteration-4 #192）：同一事务既要改 trade_order 又要改 order_item 时，一律先调用本方法锁子单行，
     * 再写订单行（售后状态变化与售后退款两个监听器原先顺序相反，并发时互相死锁）。
     */
    @Select("SELECT order_no FROM trade_order WHERE order_no = #{no} FOR UPDATE")
    String lockOrder(@Param("no") String orderNo);

    /** 某组件累计已退（带符号）。 */
    @Select("""
            SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE order_no = #{no} AND item_id = #{itemId}
            AND component = #{component} AND source_id = #{sourceId}
            """)
    BigDecimal refundedOf(
            @Param("no") String orderNo,
            @Param("itemId") long itemId,
            @Param("component") String component,
            @Param("sourceId") String sourceId);

    /** 某组件原值（带符号；item_id 为空的子单级组件以 0 查询）。 */
    @Select("""
            SELECT COALESCE(SUM(amount), 0) FROM order_amount_detail WHERE order_no = #{no}
            AND COALESCE(item_id, 0) = #{itemId} AND type = #{component} AND COALESCE(source_id, '') = #{sourceId}
            """)
    BigDecimal originalOf(
            @Param("no") String orderNo,
            @Param("itemId") long itemId,
            @Param("component") String component,
            @Param("sourceId") String sourceId);

    @Select("SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE order_no = #{no}")
    BigDecimal refundedTotal(@Param("no") String orderNo);

    /** 一组子单的退款记录笔数（按业务单号去重；收据版本 = 1 + 笔数，iteration-4 #335）。 */
    @Select("""
            <script>
            SELECT COUNT(DISTINCT biz_no) FROM order_refund_detail WHERE order_no IN
            <foreach collection="nos" item="n" open="(" separator="," close=")">#{n}</foreach>
            </script>
            """)
    int countRefunds(@Param("nos") java.util.List<String> orderNos);

    @Select("SELECT COUNT(*) FROM order_refund_detail WHERE biz_no = #{bizNo} AND order_no = #{no}")
    int countRefundRows(@Param("bizNo") String bizNo, @Param("no") String orderNo);

    /** 子单已退与退款状态以退款账本合计为准（禁止组合 4：refund_status 与账本一致）。 */
    @Update("""
            UPDATE trade_order SET refunded_amount = #{refunded}, refund_status = CASE WHEN #{refunded} >= pay_amount THEN 'FULL'
            WHEN #{refunded} > 0 THEN 'PARTIAL' ELSE 'NONE' END, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND #{refunded} <= pay_amount
            """)
    int syncRefunded(
            @Param("no") String orderNo, @Param("refunded") BigDecimal refunded, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 买家删除订单

    /** 买家删除（只隐藏，不删数据）：终态且没有进行中的售后；已删除的不再更新。拒付由调用方先判定。 */
    @Update("""
            UPDATE trade_order SET buyer_deleted_at = #{now}, version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND user_id = #{userId} AND buyer_deleted_at IS NULL
            AND status IN ('COMPLETED', 'CLOSED') AND aftersale_status <> 'IN_PROGRESS'
            """)
    int markBuyerDeleted(@Param("no") String orderNo, @Param("userId") long userId, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 改地址

    /** 改地址：收货快照与地址版本（条件：版本未变、未出库、待发货），预计送达按新地址重算（为空保持原值）。 */
    @Update("""
            UPDATE trade_order SET receiver_snapshot = #{receiver}, address_version = #{toVersion},
            promised_delivery_from = COALESCE(#{from}, promised_delivery_from),
            promised_delivery_to = COALESCE(#{to}, promised_delivery_to), version = version + 1, updated_at = #{now}
            WHERE order_no = #{no} AND address_version = #{fromVersion} AND status = 'WAIT_SHIP' AND outbound_at IS NULL
            """)
    int changeReceiver(
            @Param("no") String orderNo,
            @Param("receiver") String receiverJson,
            @Param("fromVersion") int fromVersion,
            @Param("toVersion") int toVersion,
            @Param("from") java.time.LocalDate promisedFrom,
            @Param("to") java.time.LocalDate promisedTo,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE parent_order SET address_change_count = address_change_count + 1, version = version + 1, updated_at = #{now}
            WHERE parent_order_no = #{no} AND address_change_count = #{expected}
            """)
    int bumpAddressChangeCount(
            @Param("no") String parentOrderNo, @Param("expected") int expected, @Param("now") LocalDateTime now);
}
