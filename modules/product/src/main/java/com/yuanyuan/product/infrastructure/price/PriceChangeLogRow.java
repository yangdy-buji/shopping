package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("price_change_log")
public class PriceChangeLogRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long offerId;
    public Long productId;
    public String priceType;
    public BigDecimal oldAmount;
    public BigDecimal newAmount;
    public String currency;
    public LocalDateTime effectiveAt;
    public String source;
    public Long requestRef;
    public Long operatorId;
    public String reason;
    public Long priceVersion;
    public LocalDateTime createdAt;
}
