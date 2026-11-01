package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 主键 (offer_id, biz_date)；写入走 {@link PriceDailyMapper#upsert}。 */
@TableName("price_daily")
public class PriceDailyRow {
    public Long offerId;
    public LocalDate bizDate;
    public Long productId;
    public BigDecimal effectivePrice;
    public BigDecimal regularPrice;
    public String currency;
    public Boolean onSale;
    public Boolean onShelf;
    public BigDecimal unitsSold;
    public LocalDateTime createdAt;
}
