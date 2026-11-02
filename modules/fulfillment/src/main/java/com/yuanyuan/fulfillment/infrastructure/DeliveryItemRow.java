package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

/** delivery_item 行（public 字段，列名下划线自动映射）。 */
@TableName("delivery_item")
public class DeliveryItemRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String deliveryNo;
    public Long itemId;
    public Long offerId;
    public Long productId;
    public String itemType;
    public String title;
    public BigDecimal quantity;
    public BigDecimal shippedQuantity;
    public BigDecimal interceptedQuantity;
    public BigDecimal weightLb;
    public String hazmatClass;
    public BigDecimal payAmount;
    public String currency;
}
