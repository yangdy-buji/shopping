package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

/** fulfillment_item 行（public 字段，列名下划线自动映射）。 */
@TableName("fulfillment_item")
public class FulfillmentItemRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String fulfillmentNo;
    public Long itemId;
    public Long offerId;
    public Long productId;
    public String itemType;
    public Long parentItemId;
    public BigDecimal quantity;
}
