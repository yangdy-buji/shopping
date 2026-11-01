package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("order_refund_detail")
public class RefundDetailRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String orderNo;
    public Long itemId;
    public String bizType;
    public String bizNo;
    public String refundNo;
    public String component;
    public String sourceId;
    public String bearer;
    public BigDecimal amount;
    public BigDecimal quantity;
    public String currency;
    public LocalDateTime createdAt;
}
