package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("offer_price")
public class OfferPriceRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long offerId;
    public Long productId;
    public Long sellerId;
    public String priceType;
    public BigDecimal amount;
    public String currency;
    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public Long priceListId;
    public String evidenceRef;
    public String msrpVerifyStatus;
    public String status;
    public Integer version;
    public Long createdBy;
    public Long approvedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
