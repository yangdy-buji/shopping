package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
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
    public String serviceOfferIds;
    public String serviceKey;
    public String extAttrs;
    public String attrKey;
    public BigDecimal addPrice;
    public String currency;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
