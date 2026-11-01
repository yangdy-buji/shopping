package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("offer_reference_price")
public class OfferReferencePriceRow {
    @TableId(type = IdType.INPUT)
    public Long offerId;

    public Long productId;
    public BigDecimal wasPrice;
    public Integer wasDays;

    @TableField("sale_days_90")
    public Integer saleDays90;

    public Boolean wasEligible;
    public BigDecimal msrp;
    public String currency;
    public LocalDateTime computedAt;
}
