package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("cart_item")
public class CartItemRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long userId;
    public Long sellerId;
    public Long productId;
    public Long offerId;
    public Long planId;
    public BigDecimal quantity;
    public Boolean selected;
    /** 清空时要写 NULL（默认更新策略跳过 null，买家去掉全部服务或属性后库里还留着旧值，变更 iteration-5 #413）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public String serviceOfferIds;

    public String serviceKey;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public String extAttrs;

    public String attrKey;
    public BigDecimal addPrice;
    public String currency;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
