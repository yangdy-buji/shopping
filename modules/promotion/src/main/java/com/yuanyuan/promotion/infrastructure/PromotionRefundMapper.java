package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 退款判定：父单订单行（OrderPaid 写入）与 onRefund 幂等。 */
@Mapper
public interface PromotionRefundMapper extends BaseMapper<PromotionOrderItemRow> {

    @Insert("INSERT IGNORE INTO promotion_order_item (item_id, parent_order_no, order_no, item_type, quantity,"
            + " refunded_qty, created_at, updated_at) VALUES (#{itemId}, #{parent}, #{orderNo}, #{type}, #{qty}, 0,"
            + " #{now}, #{now})")
    int insertItem(
            @Param("itemId") long itemId,
            @Param("parent") String parentOrderNo,
            @Param("orderNo") String orderNo,
            @Param("type") String itemType,
            @Param("qty") BigDecimal quantity,
            @Param("now") LocalDateTime now);

    @Update("UPDATE promotion_order_item SET refunded_qty = LEAST(quantity, refunded_qty + #{qty}), updated_at = #{now}"
            + " WHERE item_id = #{itemId}")
    int addRefunded(@Param("itemId") long itemId, @Param("qty") BigDecimal qty, @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM promotion_order_item WHERE parent_order_no = #{parent} AND item_type = 'GOODS'"
            + " AND refunded_qty < quantity")
    int remainingGoods(@Param("parent") String parentOrderNo);

    @Select("SELECT COUNT(*) FROM promotion_order_item WHERE parent_order_no = #{parent} AND item_type = 'GOODS'")
    int goodsCount(@Param("parent") String parentOrderNo);

    @Insert("INSERT IGNORE INTO promotion_refund (aftersale_no, parent_order_no, whole_refunded, created_at)"
            + " VALUES (#{no}, #{parent}, #{whole}, #{now})")
    int insertRefund(
            @Param("no") String aftersaleNo,
            @Param("parent") String parentOrderNo,
            @Param("whole") boolean whole,
            @Param("now") LocalDateTime now);
}
