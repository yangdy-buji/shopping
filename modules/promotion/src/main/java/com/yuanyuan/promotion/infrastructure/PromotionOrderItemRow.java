package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** promotion_order_item 行。 */
@TableName("promotion_order_item")
public class PromotionOrderItemRow {
    @TableId(type = IdType.INPUT)
    public Long itemId;

    public String parentOrderNo;
    public String orderNo;
    public String itemType;
    public BigDecimal quantity;
    public BigDecimal refundedQty;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
