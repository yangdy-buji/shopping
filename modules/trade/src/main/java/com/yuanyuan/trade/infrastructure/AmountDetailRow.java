package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("order_amount_detail")
public class AmountDetailRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String parentOrderNo;
    public String orderNo;
    public Long itemId;
    public String type;
    public BigDecimal amount;
    public String currency;
    public String bearer;
    public String purpose;
    public String sourceType;
    public String sourceId;
    public LocalDateTime createdAt;
}
